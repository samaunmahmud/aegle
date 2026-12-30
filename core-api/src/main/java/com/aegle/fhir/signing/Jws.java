package com.aegle.fhir.signing;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.ECKey;
import java.security.interfaces.RSAKey;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A detached JSON Web Signature over a report's canonical bytes.
 *
 * <p>Detached, in the sense of RFC 7515 appendix F: what is stored is
 * {@code header..signature}, with the payload left out of the middle. The payload is the bundle
 * itself, which the reader already has, and repeating it inside its own signature would double
 * the size of every report and invite the two copies to disagree.
 *
 * <p>Hand-rolled on the JDK rather than pulling in a JOSE library, because the whole of what is
 * needed is three base64url segments and one signature, and a clinical system is better off with
 * one fewer dependency in the path that proves a report was not altered.
 *
 * <p>The piece worth knowing about is the ECDSA encoding. Java's {@code SHA256withECDSA} produces
 * a DER sequence of two integers, variable length, sometimes with a leading zero byte to keep a
 * value positive. JWS does not want that: ES256 is a fixed 64 bytes, r and s each padded to 32.
 * Handing the DER straight to a JWS reader produces a signature that every other implementation
 * rejects, and it fails in a way that looks like a wrong key. Both directions are converted here.
 *
 * <p>Pure: no Spring, no I/O, no clock.
 */
public final class Jws {

    private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder URL_DECODER = Base64.getUrlDecoder();

    /** ES256's fixed half-width: P-256's order is 256 bits, so r and s are 32 bytes each. */
    private static final int P256_HALF = 32;

    private Jws() {
    }

    /** The JWS algorithm a key can sign with, and the JCA name that does it. */
    public enum Algorithm {
        ES256("ES256", "SHA256withECDSA"),
        RS256("RS256", "SHA256withRSA");

        public final String jws;
        public final String jca;

        Algorithm(String jws, String jca) {
            this.jws = jws;
            this.jca = jca;
        }
    }

    /**
     * Which algorithm this key signs with.
     *
     * <p>Taken from the key rather than from configuration. A hospital supplies a key, not an
     * algorithm name, and letting the two be set separately only creates a way for them to
     * disagree.
     */
    public static Algorithm algorithmFor(java.security.Key key) {
        if (key instanceof ECKey ec) {
            int bits = ec.getParams().getOrder().bitLength();
            if (bits != 256) {
                throw new IllegalArgumentException(
                        "Only P-256 is supported for signing; this key's curve is " + bits + "-bit.");
            }
            return Algorithm.ES256;
        }
        if (key instanceof RSAKey rsa) {
            int bits = rsa.getModulus().bitLength();
            if (bits < 2048) {
                throw new IllegalArgumentException(
                        "An RSA signing key has to be at least 2048 bits; this one is " + bits + ".");
            }
            return Algorithm.RS256;
        }
        throw new IllegalArgumentException(
                "A report can be signed with an EC P-256 or an RSA key, not a " + key.getAlgorithm() + " one.");
    }

    /**
     * Signs {@code payload}, returning {@code header..signature}.
     *
     * @param keyId what the hospital calls this key, so a reader with several can pick the right
     *              one. Written as the JWS {@code kid}; null leaves it out.
     */
    public static String sign(byte[] payload, PrivateKey key, String keyId) throws GeneralSecurityException {
        Algorithm algorithm = algorithmFor(key);
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", algorithm.jws);
        // b64:false with crit would be the other way to do a detached payload (RFC 7797). The
        // plain appendix-F form is used instead because it needs nothing of the reader beyond
        // base64url, and this signature has to be checkable by whatever a hospital already runs.
        header.put("typ", "JOSE");
        if (keyId != null && !keyId.isBlank()) {
            header.put("kid", keyId);
        }
        String encodedHeader = URL.encodeToString(Canonical.bytes(header));
        String signingInput = encodedHeader + "." + URL.encodeToString(payload);

        Signature signer = Signature.getInstance(algorithm.jca);
        signer.initSign(key);
        signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        byte[] raw = signer.sign();
        byte[] jwsSignature = algorithm == Algorithm.ES256 ? derToConcat(raw) : raw;

        return encodedHeader + ".." + URL.encodeToString(jwsSignature);
    }

    /**
     * Whether {@code detached} really is this payload signed by the holder of {@code key}.
     *
     * <p>Returns false rather than throwing for anything malformed. A caller checking a signature
     * is asking one question, and a torn-off segment or stray base64 is the same answer as a
     * forged one: this did not verify.
     */
    public static boolean verify(String detached, byte[] payload, PublicKey key) {
        try {
            String[] parts = detached.split("\\.", -1);
            if (parts.length != 3 || !parts[1].isEmpty() || parts[0].isEmpty() || parts[2].isEmpty()) {
                return false;
            }
            Algorithm algorithm = algorithmFor(key);
            String signingInput = parts[0] + "." + URL.encodeToString(payload);
            byte[] given = URL_DECODER.decode(parts[2]);
            byte[] forJca = algorithm == Algorithm.ES256 ? concatToDer(given) : given;

            Signature verifier = Signature.getInstance(algorithm.jca);
            verifier.initVerify(key);
            verifier.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return verifier.verify(forJca);
        } catch (GeneralSecurityException | RuntimeException cannotVerify) {
            return false;
        }
    }

    /** The JWS header, for reading {@code kid} and {@code alg} before choosing a key. */
    public static String headerJson(String detached) {
        String[] parts = detached.split("\\.", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("That is not a detached JWS.");
        }
        return new String(URL_DECODER.decode(parts[0]), StandardCharsets.UTF_8);
    }

    // --- ECDSA: DER from the JDK, fixed-width for JWS -------------------------------------------

    /** DER {@code SEQUENCE { INTEGER r, INTEGER s }} to the 64 bytes ES256 wants. */
    public static byte[] derToConcat(byte[] der) {
        if (der.length < 8 || der[0] != 0x30) {
            throw new IllegalArgumentException("Not a DER ECDSA signature.");
        }
        int index = der[1] == (byte) 0x81 ? 3 : 2;
        if (der[index] != 0x02) {
            throw new IllegalArgumentException("Not a DER ECDSA signature.");
        }
        int rLength = der[index + 1];
        BigInteger r = new BigInteger(java.util.Arrays.copyOfRange(der, index + 2, index + 2 + rLength));
        int sStart = index + 2 + rLength;
        if (der[sStart] != 0x02) {
            throw new IllegalArgumentException("Not a DER ECDSA signature.");
        }
        int sLength = der[sStart + 1];
        BigInteger s = new BigInteger(java.util.Arrays.copyOfRange(der, sStart + 2, sStart + 2 + sLength));

        byte[] out = new byte[P256_HALF * 2];
        writeFixed(r, out, 0);
        writeFixed(s, out, P256_HALF);
        return out;
    }

    /** The 64 bytes of an ES256 signature back into the DER the JDK verifies. */
    public static byte[] concatToDer(byte[] concat) {
        if (concat.length != P256_HALF * 2) {
            throw new IllegalArgumentException("An ES256 signature is " + (P256_HALF * 2) + " bytes.");
        }
        BigInteger r = new BigInteger(1, java.util.Arrays.copyOfRange(concat, 0, P256_HALF));
        BigInteger s = new BigInteger(1, java.util.Arrays.copyOfRange(concat, P256_HALF, concat.length));
        byte[] rBytes = r.toByteArray();
        byte[] sBytes = s.toByteArray();

        int length = 2 + rBytes.length + 2 + sBytes.length;
        byte[] out = new byte[(length >= 0x80 ? 3 : 2) + length];
        int at = 0;
        out[at++] = 0x30;
        if (length >= 0x80) {
            out[at++] = (byte) 0x81;
        }
        out[at++] = (byte) length;
        out[at++] = 0x02;
        out[at++] = (byte) rBytes.length;
        System.arraycopy(rBytes, 0, out, at, rBytes.length);
        at += rBytes.length;
        out[at++] = 0x02;
        out[at++] = (byte) sBytes.length;
        System.arraycopy(sBytes, 0, out, at, sBytes.length);
        return out;
    }

    /**
     * Writes an unsigned big-endian value into a fixed 32-byte slot.
     *
     * <p>BigInteger.toByteArray adds a leading zero when the top bit is set, so that a positive
     * number is not read as negative. That byte is DER's business, not JWS's, and leaving it in
     * produces a 65-byte signature other implementations reject.
     */
    private static void writeFixed(BigInteger value, byte[] out, int offset) {
        byte[] bytes = value.toByteArray();
        int from = 0;
        int length = bytes.length;
        if (length > P256_HALF) {
            from = length - P256_HALF;
            length = P256_HALF;
        }
        System.arraycopy(bytes, from, out, offset + P256_HALF - length, length);
    }
}
