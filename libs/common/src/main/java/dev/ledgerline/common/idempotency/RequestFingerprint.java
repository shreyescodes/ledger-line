package dev.ledgerline.common.idempotency;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * A SHA-256 of what a request asks for. Stored next to its idempotency key, it tells a genuine
 * retry from a key reused for something else.
 */
public final class RequestFingerprint {

    private static final int LENGTH = 32;

    private final byte[] sha256;

    private RequestFingerprint(byte[] sha256) {
        if (sha256.length != LENGTH) {
            throw new IllegalArgumentException("a SHA-256 is " + LENGTH + " bytes, got " + sha256.length);
        }
        this.sha256 = sha256.clone();
    }

    /**
     * Fingerprints a request.
     *
     * @param operation what is being done to what, e.g. {@code POST /v1/transfers}
     * @param payload the request body in a canonical form, so equal requests give equal bytes
     */
    public static RequestFingerprint of(String operation, byte[] payload) {
        byte[] name = operation.getBytes(StandardCharsets.UTF_8);
        MessageDigest digest = newSha256();
        // The length prefix keeps "ab" + "c" apart from "a" + "bc".
        digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(name.length).array());
        digest.update(name);
        digest.update(payload);
        return new RequestFingerprint(digest.digest());
    }

    public static RequestFingerprint ofBytes(byte[] sha256) {
        return new RequestFingerprint(sha256);
    }

    public byte[] toBytes() {
        return sha256.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RequestFingerprint that && Arrays.equals(sha256, that.sha256);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(sha256);
    }

    @Override
    public String toString() {
        return HexFormat.of().formatHex(sha256);
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every Java platform must provide SHA-256", e);
        }
    }
}
