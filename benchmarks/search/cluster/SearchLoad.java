import java.io.BufferedWriter;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;

/**
 * Search requests against the gateway, one CSV line per request. It only measures: the Python
 * scripts next to it turn the lines into results. No dependencies, Java 17:
 *
 * <pre>
 *   java SearchLoad.java expected --url http://gw:8080 --out expected.tsv
 *   java SearchLoad.java load     --url http://gw:8080 --clients 16 --warmup 15 --window 30 --out requests.csv
 *   java SearchLoad.java watch    --url http://gw:8080 --rate 20 --seconds 300 --out watch.csv
 * </pre>
 *
 * <ul>
 *   <li><b>load</b> (DP-08) is a closed loop: each client sends, waits for the answer and sends
 *       again. When the system saturates the clients wait, so these latencies are lower than those
 *       of users who arrive at their own pace.
 *   <li><b>watch</b> (DP-09) is an open loop: {@code rate} requests a second, whatever happens, so
 *       an outage does not slow down its own measurement. Every line is written at once.
 *   <li>With {@code --expected}, an answer of the same index (snapshot digest) and other results is
 *       {@code wrong}. An answer older than one already received before it was sent is {@code stale}.
 * </ul>
 *
 * Outcomes: ok, wrong, stale, http_error, timeout, connection_error, and not_sent (watch only:
 * 1000 requests were already waiting).
 */
public class SearchLoad {

    private static final String HEADER = "sent_at,client,query,outcome,status,backend,version,digest,latency_ms";
    private static final int MAX_WAITING = 1_000;

    private final HttpClient http;
    private final List<String> queries;
    private final List<URI> uris = new ArrayList<>();
    private final Duration timeout;
    /** snapshot digest and query -> results. */
    private final Map<String, String> expected = new HashMap<>();
    /** The newest version that an answer already received had. */
    private final AtomicLong newest = new AtomicLong(-1);

    private SearchLoad(Map<String, String> options) throws IOException {
        String url = options.getOrDefault("url", "http://localhost:8080");
        timeout = Duration.ofSeconds(number(options, "timeout", 10));
        http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
        queries = Files.readAllLines(Path.of(options.getOrDefault("queries", "shared/queries.txt"))).stream()
                .map(String::strip).filter(q -> !q.isEmpty() && !q.startsWith("#")).toList();
        for (String q : queries) {
            uris.add(URI.create(url + "/api/search?q=" + URLEncoder.encode(q, StandardCharsets.UTF_8)));
        }
        if (options.containsKey("expected")) {
            for (String line : Files.readAllLines(Path.of(options.get("expected")))) {
                String[] f = line.split("\t");
                expected.put(f[0] + "\t" + f[1], f[3]);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new HashMap<>();
        for (int i = 1; i < args.length; i += 2) {
            if (!args[i].startsWith("--") || i + 1 == args.length) {
                throw new IllegalArgumentException("expected --name value, got " + args[i]);
            }
            options.put(args[i].substring(2), args[i + 1]);
        }
        if (args.length == 0 || !options.containsKey("out")) {
            throw new IllegalArgumentException("usage: SearchLoad.java expected|load|watch --out <file> [--name value]...");
        }
        Path out = Path.of(options.get("out")).toAbsolutePath();
        Files.createDirectories(out.getParent());
        SearchLoad load = new SearchLoad(options);
        switch (args[0]) {
            case "expected" -> load.writeExpected(out);
            case "load" -> load.closedLoop(out, number(options, "clients", 1), number(options, "warmup", 15),
                    number(options, "window", 30));
            case "watch" -> load.openLoop(out, number(options, "rate", 20), number(options, "seconds", 0));
            default -> throw new IllegalArgumentException("unknown command " + args[0]);
        }
        System.exit(0);
    }

    // --- expected ----------------------------------------------------------------------------

    /** One line per query: snapshot digest, query, total, hash of the answer. */
    private void writeExpected(Path out) throws Exception {
        StringBuilder lines = new StringBuilder();
        long found = 0;
        for (int q = 0; q < queries.size(); q++) {
            HttpResponse<String> answer = http.send(request(q), HttpResponse.BodyHandlers.ofString());
            if (answer.statusCode() != 200) {
                throw new IllegalStateException(uris.get(q) + " answered " + answer.statusCode() + " " + answer.body());
            }
            String total = answer.body().replaceFirst("(?s).*?\"total\"\\s*:\\s*(\\d+).*", "$1");
            found += Long.parseLong(total);
            lines.append(String.join("\t", header(answer, "X-Snapshot-Digest"), queries.get(q), total,
                    results(answer.body()))).append('\n');
        }
        if (found == 0) {
            throw new IllegalStateException("no query finds any book: the load would measure nothing");
        }
        Files.writeString(out, lines);
    }

    /** The hash of what the answer says, without the number of the version: a republish of the same books is the same. */
    static String results(String body) {
        try {
            byte[] text = body.replaceFirst("\"index_version\"\\s*:\\s*\\d+,?", "").getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text), 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // --- load --------------------------------------------------------------------------------

    private void closedLoop(Path out, int clients, int warmup, int window) throws Exception {
        long from = System.nanoTime() + warmup * 1_000_000_000L;
        long to = from + window * 1_000_000_000L;
        ConcurrentLinkedQueue<List<String>> lines = new ConcurrentLinkedQueue<>();
        List<Thread> threads = new ArrayList<>();
        for (int c = 0; c < clients; c++) {
            int client = c;
            Thread thread = new Thread(() -> {
                Random random = new Random(1_000L + client);
                List<String> mine = new ArrayList<>();
                while (System.nanoTime() < to) {
                    String line = ask(client, random.nextInt(queries.size()));
                    long now = System.nanoTime();
                    if (now >= from && now < to) {
                        mine.add(line);             // the requests that end inside the window
                    }
                    if (!line.contains(",200,")) {
                        LockSupport.parkNanos(10_000_000);      // a refused connection fails at once: do not spin
                    }
                }
                lines.add(mine);
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        try (BufferedWriter writer = Files.newBufferedWriter(out)) {
            writer.write(HEADER + "\n");
            for (List<String> mine : lines) {
                for (String line : mine) {
                    writer.write(line + "\n");
                }
            }
        }
    }

    // --- watch -------------------------------------------------------------------------------

    /** @param seconds 0 until it is stopped */
    private void openLoop(Path out, int rate, int seconds) throws IOException {
        ExecutorService pool = Executors.newCachedThreadPool();
        Semaphore waiting = new Semaphore(MAX_WAITING);
        BufferedWriter writer = Files.newBufferedWriter(out);
        writeNow(writer, HEADER);
        Random random = new Random(1_000);
        long start = System.nanoTime();
        for (long n = 0; seconds == 0 || n < (long) seconds * rate; n++) {
            long due = start + n * 1_000_000_000L / rate;
            for (long now; (now = System.nanoTime()) < due; ) {
                LockSupport.parkNanos(due - now);
            }
            int q = random.nextInt(queries.size());
            if (!waiting.tryAcquire()) {
                writeNow(writer, Instant.now() + ",0," + quoted(queries.get(q)) + ",not_sent,,,,,");
                continue;
            }
            pool.execute(() -> {
                try {
                    writeNow(writer, ask(0, q));
                } finally {
                    waiting.release();
                }
            });
        }
        waiting.acquireUninterruptibly(MAX_WAITING);        // the last answers
        writer.close();
    }

    private static synchronized void writeNow(BufferedWriter writer, String line) {
        try {
            writer.write(line + "\n");
            writer.flush();
        } catch (IOException e) {
            System.err.println("cannot write: " + e);
            System.exit(1);
        }
    }

    // --- one request -------------------------------------------------------------------------

    private String ask(int client, int query) {
        long newestBefore = newest.get();
        Instant at = Instant.now();
        long sent = System.nanoTime();
        String outcome;
        String rest = ",,,";
        try {
            HttpResponse<String> answer = http.send(request(query), HttpResponse.BodyHandlers.ofString());
            String version = header(answer, "X-Index-Version");
            String digest = header(answer, "X-Snapshot-Digest");
            outcome = judge(query, answer, version, digest, newestBefore);
            rest = answer.statusCode() + "," + header(answer, "X-Served-By") + "," + version + "," + digest;
        } catch (HttpTimeoutException e) {
            outcome = "timeout";
        } catch (IOException e) {
            outcome = "connection_error";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            outcome = "connection_error";
        }
        return at + "," + client + "," + quoted(queries.get(query)) + "," + outcome + "," + rest + ","
                + String.format(java.util.Locale.ROOT, "%.3f", (System.nanoTime() - sent) / 1e6);
    }

    private String judge(int query, HttpResponse<String> answer, String version, String digest, long newestBefore) {
        if (answer.statusCode() != 200) {
            return "http_error";
        }
        String right = expected.get(digest + "\t" + queries.get(query));
        if (right != null && !right.equals(results(answer.body()))) {
            return "wrong";
        }
        long served = version.matches("\\d+") ? Long.parseLong(version) : -1;
        newest.accumulateAndGet(served, Math::max);
        return served < newestBefore ? "stale" : "ok";
    }

    private HttpRequest request(int query) {
        return HttpRequest.newBuilder(uris.get(query)).timeout(timeout).GET().build();
    }

    private static String header(HttpResponse<?> answer, String name) {
        return answer.headers().firstValue(name).orElse("");
    }

    private static String quoted(String text) {
        return text.contains(",") || text.contains("\"") ? '"' + text.replace("\"", "\"\"") + '"' : text;
    }

    private static int number(Map<String, String> options, String name, int byDefault) {
        int value = Integer.parseInt(options.getOrDefault(name, Integer.toString(byDefault)));
        if (value < 0) {
            throw new IllegalArgumentException("--" + name + " must not be negative");
        }
        return value;
    }
}
