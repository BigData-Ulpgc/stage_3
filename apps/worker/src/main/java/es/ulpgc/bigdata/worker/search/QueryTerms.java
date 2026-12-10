package es.ulpgc.bigdata.worker.search;

import es.ulpgc.bigdata.core.application.search.QueryTokenizer;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The rules of the Stage 2 tokenizer (shared/SPEC.md, section 5): ASCII letters and digits in lower
 * case, at least 2 characters, no stopwords. TEMPORARY: DR-05 moves the tokenizer to core/domain;
 * then this class and query-stopwords.txt are deleted and the worker passes
 * {@code tokenizer::uniqueTerms}. Until then, changing one without the other breaks the search.
 */
final class QueryTerms implements QueryTokenizer {

    private final Set<String> stopwords;

    QueryTerms() {
        try (InputStream in = Objects.requireNonNull(QueryTerms.class.getResourceAsStream("/query-stopwords.txt"))) {
            stopwords = new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().map(String::strip)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#")).collect(Collectors.toUnmodifiableSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public Set<String> uniqueTerms(String text) {
        Set<String> terms = new LinkedHashSet<>();
        StringBuilder token = new StringBuilder();
        for (int i = 0; i <= text.length(); i++) {
            char c = i < text.length() ? text.charAt(i) : ' ';
            if (c >= 'A' && c <= 'Z') {
                token.append((char) (c + 32));
            } else if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9') {
                token.append(c);
            } else {
                if (token.length() >= 2 && !stopwords.contains(token.toString())) {
                    terms.add(token.toString());
                }
                token.setLength(0);
            }
        }
        return terms;
    }
}
