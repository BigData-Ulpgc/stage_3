package es.ulpgc.bigdata.worker.search;

import com.hazelcast.client.HazelcastClient;
import com.hazelcast.client.config.ClientConfig;
import com.hazelcast.core.HazelcastInstance;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.gridfs.GridFSBuckets;
import com.mongodb.client.model.ReplaceOptions;
import es.ulpgc.bigdata.adapters.searchhazelcast.HazelcastIndexReader;
import es.ulpgc.bigdata.adapters.searchlocal.GridFsArtifactStore;
import es.ulpgc.bigdata.core.domain.Digests;
import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookMetadata;
import es.ulpgc.bigdata.core.domain.book.YearSource;
import es.ulpgc.bigdata.core.domain.cluster.NodeId;
import es.ulpgc.bigdata.core.domain.index.IndexArtifact;
import es.ulpgc.bigdata.core.domain.index.IndexedBook;
import es.ulpgc.bigdata.core.domain.index.Manifest;
import org.bson.Document;
import org.bson.types.ObjectId;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

/**
 * An index made up, in the formats of docs/index-formats.md, to try the search and the deployment
 * before the indexing is finished. It is NOT the publisher: it has no token and must never run on a
 * cluster with real data (it refuses if something else published there).
 *
 * <pre>
 *   mvn -B -q -pl apps/worker -am install -DskipTests
 *   MONGO_URI=... HZ_MEMBERS=... HZ_CLUSTER_NAME=... mvn -q -pl apps/worker exec:java \
 *       -Dexec.mainClass=es.ulpgc.bigdata.worker.search.DemoIndex -Dexec.classpathScope=test -Dexec.args="200"
 * </pre>
 *
 * The argument is the number of books; each run publishes one version more, for both designs.
 */
public final class DemoIndex {

    private static final String PUBLISHER = "demo-index";
    private static final String[] COMMON = {"whale", "river", "sea", "monster", "captain"};

    private DemoIndex() {
    }

    /** The same books for the same number: the first n of one sequence. */
    static List<IndexedBook> books(int n) {
        Random random = new Random(42);
        String[] languages = {"en", "en", "en", "fr", "es", null};
        List<IndexedBook> books = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            Set<String> terms = new TreeSet<>();
            for (String word : COMMON) {
                if (random.nextInt(3) == 0) {
                    terms.add(word);
                }
            }
            for (int t = 0; t < 30; t++) {
                terms.add("word" + (int) Math.abs(random.nextGaussian() * 200));
            }
            Integer year = random.nextInt(8) == 0 ? null : 1990 + random.nextInt(30);
            books.add(new IndexedBook(new BookMetadata(new BookId(i * 3), "Demo \"book\" " + i,
                    random.nextInt(10) == 0 ? null : "Author " + random.nextInt(20),
                    languages[random.nextInt(languages.length)], year, year == null ? null : YearSource.RELEASE_DATE,
                    year == null ? null : "May 1, " + year), terms));
        }
        return books;
    }

    static Map<String, SortedSet<Integer>> postings(List<IndexedBook> books) {
        Map<String, SortedSet<Integer>> postings = new TreeMap<>();
        books.forEach(b -> b.terms().forEach(t ->
                postings.computeIfAbsent(t, k -> new TreeSet<>()).add(b.id().value())));
        return postings;
    }

    static Manifest manifest(long version, List<IndexedBook> books, IndexArtifact artifact) {
        return Manifest.published(version, books.stream().map(IndexedBook::id).toList(), 1, new NodeId(PUBLISHER),
                Instant.now(), Optional.of(artifact));
    }

    /** Design A. */
    static byte[] artifact(long version, List<IndexedBook> books) {
        Map<String, SortedSet<Integer>> postings = postings(books);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (Writer out = new OutputStreamWriter(new GZIPOutputStream(bytes), StandardCharsets.UTF_8)) {
            out.write(new Document("format", 1).append("version", version).append("books", books.size())
                    .append("terms", postings.size()).toJson() + "\n");
            for (IndexedBook book : books) {
                BookMetadata m = book.metadata();
                out.write(new Document("id", m.id().value()).append("title", m.title()).append("author", m.author())
                        .append("language", m.language()).append("year", m.year())
                        .append("year_source", m.yearSource() == null ? null : m.yearSource().key())
                        .append("release_date", m.releaseDate()).toJson() + "\n");
            }
            for (var entry : postings.entrySet()) {
                out.write(entry.getKey() + "\t" + entry.getValue().stream().map(String::valueOf)
                        .collect(Collectors.joining(" ")) + "\n");
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /** Design B. */
    static void fill(HazelcastInstance hazelcast, List<IndexedBook> books) {
        hazelcast.<Integer, BookMetadata>getMap(HazelcastIndexReader.BOOKS).putAll(books.stream()
                .collect(Collectors.toMap(b -> b.id().value(), IndexedBook::metadata)));
        hazelcast.<String, int[]>getMap(HazelcastIndexReader.POSTINGS).putAll(postings(books).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,
                        e -> e.getValue().stream().mapToInt(Integer::intValue).toArray())));
    }

    public static void main(String[] args) {
        List<IndexedBook> books = books(args.length > 0 ? Integer.parseInt(args[0]) : 200);
        Map<String, String> env = System.getenv();
        try (MongoClient mongo = MongoClients.create(env.getOrDefault("MONGO_URI", "mongodb://localhost:27017"))) {
            MongoDatabase database = mongo.getDatabase(env.getOrDefault("MONGO_DATABASE", "search_engine"));
            var manifests = database.getCollection("index_manifests");
            if (manifests.countDocuments(new Document("published_by", new Document("$ne", PUBLISHER))) > 0) {
                System.err.println("there is a real index in " + database.getName() + ": nothing was done");
                System.exit(1);
            }
            if (env.containsKey("HZ_MEMBERS")) {
                ClientConfig config = new ClientConfig()
                        .setClusterName(env.getOrDefault("HZ_CLUSTER_NAME", "search-engine"));
                config.getNetworkConfig().addAddress(env.get("HZ_MEMBERS").split(","));
                HazelcastInstance hazelcast = HazelcastClient.newHazelcastClient(config);
                fill(hazelcast, books);
                hazelcast.shutdown();
            }
            Document last = manifests.find().sort(new Document("_id", -1)).first();
            long version = last == null ? 1 : ((Number) last.get("_id")).longValue() + 1;
            byte[] bytes = artifact(version, books);
            ObjectId file = GridFSBuckets.create(database, GridFsArtifactStore.BUCKET)
                    .uploadFromStream("v" + version, new ByteArrayInputStream(bytes));
            Manifest manifest = manifest(version, books,
                    new IndexArtifact(file.toHexString(), Digests.sha256(bytes), bytes.length));
            manifests.insertOne(new Document("_id", version)
                    .append("books", manifest.books().stream().map(BookId::value).toList())
                    .append("books_digest", manifest.booksDigest()).append("token", 1L)
                    .append("artifact", new Document("file_id", file)
                            .append("sha256", manifest.artifact().orElseThrow().sha256())
                            .append("bytes", (long) bytes.length))
                    .append("published_by", PUBLISHER).append("published_at", Date.from(manifest.publishedAt())));
            database.getCollection("index_meta").replaceOne(new Document("_id", "CURRENT"),
                    new Document("_id", "CURRENT").append("version", version).append("token", 1L),
                    new ReplaceOptions().upsert(true));
            System.out.println("published version " + version + ": " + books.size() + " books, "
                    + manifest.booksDigest());
        }
    }
}
