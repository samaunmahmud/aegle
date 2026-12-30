package com.aegle.fhir.signing;

import jakarta.annotation.PostConstruct;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Signs an exported report with the hospital's key, and checks a signature on one coming back.
 *
 * <p>Until now a report's {@code Provenance.signature} said who verified it and when, in the shape
 * a receiving system expects, but carried no signature over the bytes. That records an intention.
 * It does not let anyone downstream tell an altered report from an unaltered one, which is the
 * thing a signature is for.
 *
 * <h2>Aegle does not own the key</h2>
 *
 * <p>The key is read from wherever the hospital puts it and is never generated here. A key this
 * service made up would prove only that this service had signed something — the same assurance the
 * database already gives, dressed as cryptography. Where no key is configured, reports go out
 * exactly as before, unsigned and saying so, because a report that merely looks signed is worse
 * than one that plainly is not.
 *
 * <p>The private key is never logged, never exported, and never leaves this object.
 *
 * <h2>Signing a document that contains its own signature</h2>
 *
 * <p>The signature lives inside the bundle it signs, so it cannot be part of what is signed. The
 * bundle is signed with {@code data} and {@code sigFormat} absent and they are written in
 * afterwards; verification takes them back out and checks what is left. Both sides go through
 * {@link Canonical}, so the comparison survives a reader that reorders the members or respaces
 * the JSON, which is the normal life of a FHIR resource.
 */
@Service
public class ReportSigner {

    private static final Logger log = LoggerFactory.getLogger(ReportSigner.class);

    /** RFC 7515's media type, which is what {@code Signature.sigFormat} should name for a JWS. */
    public static final String JOSE = "application/jose";

    private final String privateKeyPath;
    private final String publicKeyPath;
    private final String keyId;

    private PrivateKey privateKey;
    private PublicKey publicKey;

    public ReportSigner(@Value("${aegle.report-signing.private-key:}") String privateKeyPath,
                        @Value("${aegle.report-signing.public-key:}") String publicKeyPath,
                        @Value("${aegle.report-signing.key-id:}") String keyId) {
        this.privateKeyPath = privateKeyPath;
        this.publicKeyPath = publicKeyPath;
        this.keyId = keyId;
    }

    @PostConstruct
    void load() {
        if (privateKeyPath == null || privateKeyPath.isBlank()) {
            log.info("No report signing key configured: exported reports will carry the verification record "
                    + "without a cryptographic signature.");
            return;
        }
        try {
            byte[] der = read(privateKeyPath);
            privateKey = keyFactoryFor(der, true);
            publicKey = publicKeyPath == null || publicKeyPath.isBlank() ? null
                    : keyFactoryForPublic(read(publicKeyPath));
            // Fail loudly here rather than on the first export: a key that cannot sign is a
            // configuration mistake, and finding out when a clinician exports a report means
            // finding out in front of a patient.
            Jws.algorithmFor(privateKey);
            log.info("Report signing is on, using {}.", Jws.algorithmFor(privateKey).jws);
        } catch (Exception cannotLoad) {
            throw new IllegalStateException(
                    "aegle.report-signing.private-key is set but could not be loaded as a PKCS#8 DER key: "
                            + cannotLoad.getMessage(), cannotLoad);
        }
    }

    private static byte[] read(String path) throws Exception {
        byte[] raw = Files.readAllBytes(Path.of(path));
        String text = new String(raw, StandardCharsets.UTF_8);
        if (!text.contains("-----BEGIN")) {
            return raw;
        }
        String base64 = text.replaceAll("-----[A-Z ]+-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(base64);
    }

    private static PrivateKey keyFactoryFor(byte[] der, boolean unused) throws Exception {
        PKCS8EncodedKeySpec spec = new PKCS8EncodedKeySpec(der);
        for (String algorithm : List.of("EC", "RSA")) {
            try {
                return KeyFactory.getInstance(algorithm).generatePrivate(spec);
            } catch (Exception wrongType) {
                // try the next one
            }
        }
        throw new IllegalArgumentException("not an EC or RSA PKCS#8 key");
    }

    private static PublicKey keyFactoryForPublic(byte[] der) throws Exception {
        X509EncodedKeySpec spec = new X509EncodedKeySpec(der);
        for (String algorithm : List.of("EC", "RSA")) {
            try {
                return KeyFactory.getInstance(algorithm).generatePublic(spec);
            } catch (Exception wrongType) {
                // try the next one
            }
        }
        throw new IllegalArgumentException("not an EC or RSA public key");
    }

    /** Whether a key is configured, so callers can say so rather than imply a signature exists. */
    public boolean canSign() {
        return privateKey != null;
    }

    /**
     * Writes a detached JWS into the bundle's {@code Provenance.signature}, if a key is configured.
     *
     * <p>Returns the bundle either way. An export that cannot be signed is still a valid export;
     * what it must not do is pretend.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> sign(Map<String, Object> bundle) {
        if (!canSign()) {
            return bundle;
        }
        Optional<Map<String, Object>> slot = signatureSlot(bundle);
        if (slot.isEmpty()) {
            // No verified review, so no Provenance, so nothing claims to be signed. Nothing to do.
            return bundle;
        }
        Map<String, Object> signature = slot.get();
        signature.remove("data");
        signature.remove("sigFormat");
        try {
            String detached = Jws.sign(Canonical.bytes(bundle), privateKey, keyId);
            signature.put("sigFormat", JOSE);
            signature.put("data", Base64.getEncoder().encodeToString(detached.getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception cannotSign) {
            // Export the report unsigned rather than deny a clinician their report. The absence of
            // a signature is itself the honest signal, and it is logged for whoever owns the key.
            log.error("Could not sign the exported report; it goes out unsigned.", cannotSign);
            signature.remove("sigFormat");
            signature.remove("data");
        }
        return bundle;
    }

    /** What a check of an incoming bundle found. */
    public record Checked(boolean signed, boolean valid, String reason, String keyId, String algorithm) {

        public static Checked unsigned() {
            return new Checked(false, false, "The bundle carries no signature over its bytes.", null, null);
        }
    }

    /**
     * Checks a bundle against the configured public key.
     *
     * <p>Needs the public half to be configured: checking a signature with the private key Aegle
     * signs with would only ever confirm that Aegle signed it, which proves nothing to anyone who
     * does not already trust Aegle.
     */
    @SuppressWarnings("unchecked")
    public Checked check(Map<String, Object> bundle) {
        Optional<Map<String, Object>> slot = signatureSlot(bundle);
        if (slot.isEmpty() || !(slot.get().get("data") instanceof String encoded)) {
            return Checked.unsigned();
        }
        if (publicKey == null) {
            return new Checked(true, false,
                    "No public key is configured, so the signature cannot be checked here.", null, null);
        }
        Map<String, Object> signature = slot.get();
        Object sigFormat = signature.get("sigFormat");
        if (!JOSE.equals(sigFormat)) {
            return new Checked(true, false, "The signature is not " + JOSE + ".", null, null);
        }
        String detached;
        try {
            detached = new String(Base64.getDecoder().decode(encoded), StandardCharsets.US_ASCII);
        } catch (IllegalArgumentException notBase64) {
            return new Checked(true, false, "The signature is not base64.", null, null);
        }
        // Take the signature back out before checking, exactly as it was before signing.
        Object keptFormat = signature.remove("sigFormat");
        Object keptData = signature.remove("data");
        boolean valid;
        try {
            valid = Jws.verify(detached, Canonical.bytes(bundle), publicKey);
        } catch (RuntimeException cannotCanonicalise) {
            valid = false;
        } finally {
            signature.put("sigFormat", keptFormat);
            signature.put("data", keptData);
        }
        String header = valid ? Jws.headerJson(detached) : null;
        return new Checked(true, valid,
                valid ? "The report has not changed since it was signed."
                      : "The signature does not match these bytes.",
                header == null ? null : between(header, "\"kid\":\"", "\""),
                header == null ? null : between(header, "\"alg\":\"", "\""));
    }

    private static String between(String text, String start, String end) {
        int from = text.indexOf(start);
        if (from < 0) {
            return null;
        }
        from += start.length();
        int to = text.indexOf(end, from);
        return to < 0 ? null : text.substring(from, to);
    }

    /** The first {@code signature} on the bundle's {@code Provenance}, if there is one. */
    @SuppressWarnings("unchecked")
    private static Optional<Map<String, Object>> signatureSlot(Map<String, Object> bundle) {
        Object entries = bundle.get("entry");
        if (!(entries instanceof List<?> list)) {
            return Optional.empty();
        }
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> entry)) {
                continue;
            }
            Object resource = entry.get("resource");
            if (resource instanceof Map<?, ?> map && "Provenance".equals(map.get("resourceType"))
                    && map.get("signature") instanceof List<?> signatures && !signatures.isEmpty()
                    && signatures.get(0) instanceof Map<?, ?> first) {
                return Optional.of(mutable((Map<String, Object>) first, (Map<String, Object>) map));
            }
        }
        return Optional.empty();
    }

    /**
     * The builder hands back immutable maps, so the signature slot is swapped for one that can be
     * written to. Done here rather than in the builder: the builder's job is to describe a report,
     * and a map it cannot change is the right thing for it to produce.
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> mutable(Map<String, Object> signature, Map<String, Object> provenance) {
        Map<String, Object> writable = new LinkedHashMap<>(signature);
        List<Object> signatures = new ArrayList<>((List<Object>) provenance.get("signature"));
        signatures.set(0, writable);
        provenance.put("signature", signatures);
        return writable;
    }
}
