import es.ulpgc.bigdata.core.domain.book.BookId;
import es.ulpgc.bigdata.core.domain.book.BookSplitter;
import es.ulpgc.bigdata.core.domain.book.RawBook;
import es.ulpgc.bigdata.core.domain.text.Tokenizer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The postings each book gives the index (DR-10): its distinct terms, counted with the code the
 * indexer runs (BookSplitter, then Tokenizer.standard() on the body, as IndexBook does). Run it with
 * the worker jar on the class path, from the repository root:
 *
 *     java -cp apps/worker/target/worker.jar benchmarks/indexing/cluster/CountTerms.java <folder>
 *
 * Prints {@code book_id<TAB>terms<TAB>body_chars} for every pg<id>.txt of the folder, sorted by id. A
 * book the splitter rejects has -1 terms: the ingestion would send it to FAILED.
 */
public final class CountTerms {

    private static final Pattern FILE = Pattern.compile("pg(\\d+)\\.txt");

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("usage: CountTerms <folder of pg<id>.txt>");
            System.exit(2);
        }
        Tokenizer tokenizer = Tokenizer.standard();
        List<Path> files;
        try (Stream<Path> listing = Files.list(Path.of(args[0]))) {
            files = listing.filter(p -> FILE.matcher(p.getFileName().toString()).matches())
                    .sorted((a, b) -> Long.compare(id(a), id(b))).toList();
        }
        StringBuilder out = new StringBuilder();
        for (Path file : files) {
            int id = (int) id(file);
            Optional<RawBook> book = BookSplitter.split(new BookId(id), Files.readString(file, StandardCharsets.UTF_8));
            int terms = book.map(b -> tokenizer.uniqueTerms(b.body()).size()).orElse(-1);
            int chars = book.map(b -> b.body().length()).orElse(-1);
            out.append(id).append('\t').append(terms).append('\t').append(chars).append('\n');
        }
        System.out.print(out);
    }

    private static long id(Path file) {
        Matcher m = FILE.matcher(file.getFileName().toString());
        if (!m.matches()) {
            throw new IllegalArgumentException(file.toString());
        }
        return Long.parseLong(m.group(1));
    }
}
