package es.ulpgc.bigdata.core.domain.text;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The tokenizer of the common contract (stage_1 shared/SPEC.md, section 5), identical in Java,
 * Python and C:
 *
 * <ol>
 *   <li>The text is traversed character by character.</li>
 *   <li>A-Z becomes a-z; a-z and 0-9 are part of the token.</li>
 *   <li>Any other character (space, punctuation, apostrophe, non-ASCII) is a separator.</li>
 *   <li>Tokens of length &lt; 2 are discarded.</li>
 *   <li>Stopwords are discarded.</li>
 * </ol>
 *
 * It does not use {@code toLowerCase()} or {@code Character.isLetter()}: both follow Unicode rules
 * that C cannot reproduce byte by byte, and the first one depends on the default locale.
 *
 * <p>Stage 2's {@code common/datamart/index/Tokenizer}, migrated unchanged (DR-05). It lives in the
 * domain because indexing and search MUST tokenize exactly the same: otherwise a query term would
 * never match the term stored in the index. The search use case gets it as
 * {@code QueryTokenizer} ({@code tokenizer::uniqueTerms}). Immutable, so one instance can be
 * shared by every thread.
 */
public final class Tokenizer {

    static final int MIN_LENGTH = 2;

    /** Copy of stage_1/shared/stopwords.txt, packaged next to this class. */
    static final String STANDARD_STOPWORDS = "stopwords.txt";

    private final Set<String> stopwords;

    public Tokenizer(Set<String> stopwords) {
        this.stopwords = Set.copyOf(Objects.requireNonNull(stopwords, "stopwords"));
    }

    /**
     * Loads a stopwords file: one per line; empty lines and those starting with '#' are ignored.
     */
    public static Tokenizer fromStopwordsFile(Path file) {
        try {
            return new Tokenizer(parseStopwords(Files.readAllLines(file, StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the stopwords of " + file, e);
        }
    }

    /**
     * The tokenizer of the whole system: indexing builds the index with it and search parses the
     * query with it. The stopwords travel inside core-domain instead of being a file each worker
     * reads from its own path, so two roles cannot end up with different lists.
     */
    public static Tokenizer standard() {
        try (InputStream in = Tokenizer.class.getResourceAsStream(STANDARD_STOPWORDS)) {
            if (in == null) {
                throw new IllegalStateException(STANDARD_STOPWORDS + " is not on the classpath next to "
                        + Tokenizer.class.getName());
            }
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return new Tokenizer(parseStopwords(content.lines().toList()));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read the stopwords " + STANDARD_STOPWORDS, e);
        }
    }

    private static Set<String> parseStopwords(List<String> lines) {
        Set<String> words = new LinkedHashSet<>();
        for (String line : lines) {
            String word = line.strip();
            if (!word.isEmpty() && !word.startsWith("#")) {
                words.add(word);
            }
        }
        return words;
    }

    /** All the tokens, in order and with repetitions: "Boat, BOAT!" -> [boat, boat]. */
    public List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        forEachToken(text, tokens::add);
        return Collections.unmodifiableList(tokens);
    }

    /**
     * Each term only once, in the order in which it first appears: "Boat, BOAT!" -> [boat]. It is
     * what each book contributes to the index, and the terms a query looks up.
     */
    public Set<String> uniqueTerms(String text) {
        Set<String> terms = new LinkedHashSet<>();
        forEachToken(text, terms::add);
        return Collections.unmodifiableSet(terms);   // Set.copyOf would lose the order
    }

    /** The tokenizer's only loop; tokenize and uniqueTerms only change where it is stored. */
    private void forEachToken(String text, Consumer<String> sink) {
        Objects.requireNonNull(text, "text");
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                current.append((char) (c + ('a' - 'A')));     // ASCII uppercase -> lowercase
            } else if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                current.append(c);
            } else {
                emit(current, sink);                          // separator: closes the token
            }
        }
        emit(current, sink);                                  // the text may end in the middle of a token
    }

    /** Emits the accumulated token if it passes the filters, and empties the accumulator. */
    private void emit(StringBuilder current, Consumer<String> sink) {
        if (current.length() >= MIN_LENGTH) {
            String token = current.toString();
            if (!stopwords.contains(token)) {
                sink.accept(token);
            }
        }
        current.setLength(0);
    }
}
