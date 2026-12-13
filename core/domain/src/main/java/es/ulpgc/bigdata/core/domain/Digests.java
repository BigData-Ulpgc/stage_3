package es.ulpgc.bigdata.core.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The one way the project writes a checksum: {@code "sha256:" + 64 lowercase hex digits}. Books
 * (StoredBook), manifests (books_digest) and the design A artifact use it, so the reconciler and
 * the readiness checks compare strings, never algorithms.
 */
public final class Digests {

    public static final String PREFIX = "sha256:";

    private Digests() {
    }

    public static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256(byte[] bytes) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            return PREFIX + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }

    /** Is it a digest written by this class? */
    public static boolean isSha256(String digest) {
        return digest != null && digest.matches("sha256:[0-9a-f]{64}");
    }
}
