package com.aegle.unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.aegle.fhir.signing.Canonical;
import com.aegle.fhir.signing.Jws;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import java.util.stream.Stream;

/**
 * The signature on an exported report.
 *
 * <p>The signatures in the fixture were made by an independent Python implementation, so this is
 * a check that the two agree rather than that the Java agrees with itself. Only public keys are
 * in the repository; the round-trip tests make their own keys as they run.
 */
class ReportSigningTest {

    private static JsonNode fixture() throws Exception {
        try (var file = ReportSigningTest.class.getResourceAsStream("/report-signing-example.json")) {
            return new ObjectMapper().readTree(file);
        }
    }

    private static Object plain(JsonNode node) {
        if (node.isObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            node.fields().forEachRemaining(e -> map.put(e.getKey(), plain(e.getValue())));
            return map;
        }
        if (node.isArray()) {
            List<Object> list = new ArrayList<>();
            node.forEach(item -> list.add(plain(item)));
            return list;
        }
        if (node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.booleanValue();
        }
        if (node.isIntegralNumber()) {
            return node.longValue();
        }
        if (node.isNumber()) {
            return node.doubleValue();
        }
        return node.textValue();
    }

    private static PublicKey publicKey(String base64Der, String algorithm) throws Exception {
        return KeyFactory.getInstance(algorithm)
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64Der)));
    }

    @TestFactory
    Stream<DynamicTest> theCanonicalFormMatchesTheReferenceImplementation() throws Exception {
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : fixture().get("canonicalCases")) {
            tests.add(DynamicTest.dynamicTest(one.get("what").asText(), () ->
                    assertThat(Canonical.text(plain(one.get("value"))))
                            .isEqualTo(one.get("expected").asText())));
        }
        return tests.stream();
    }

    @Test
    void theWholeBundleCanonicalisesTheSameWayInBothImplementations() throws Exception {
        JsonNode fixture = fixture();

        assertThat(Canonical.text(plain(fixture.get("bundle"))))
                .isEqualTo(fixture.get("canonicalBundle").asText());
    }

    @TestFactory
    Stream<DynamicTest> everySignatureInTheFixtureVerifies() throws Exception {
        JsonNode fixture = fixture();
        byte[] payload = fixture.get("canonicalBundle").asText().getBytes(StandardCharsets.UTF_8);
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode one : fixture.get("signatures")) {
            String algorithm = one.get("algorithm").asText();
            tests.add(DynamicTest.dynamicTest(algorithm + " made elsewhere is accepted here", () -> {
                PublicKey key = publicKey(one.get("publicKeyDer").asText(),
                        algorithm.equals("ES256") ? "EC" : "RSA");

                assertThat(Jws.verify(one.get("detachedJws").asText(), payload, key)).isTrue();
            }));
            tests.add(DynamicTest.dynamicTest(algorithm + " is rejected when a byte changes", () -> {
                PublicKey key = publicKey(one.get("publicKeyDer").asText(),
                        algorithm.equals("ES256") ? "EC" : "RSA");
                byte[] altered = payload.clone();
                altered[altered.length / 2] ^= 1;

                assertThat(Jws.verify(one.get("detachedJws").asText(), altered, key)).isFalse();
            }));
        }
        return tests.stream();
    }

    private static KeyPair ecKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    @Test
    void whatThisSignsItCanCheck() throws Exception {
        KeyPair keys = ecKey();
        byte[] payload = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

        String jws = Jws.sign(payload, keys.getPrivate(), "ward-key-1");

        assertThat(jws.split("\\.", -1)[1]).as("the payload segment is empty in a detached JWS").isEmpty();
        assertThat(Jws.headerJson(jws)).contains("\"ES256\"").contains("ward-key-1");
        assertThat(Jws.verify(jws, payload, keys.getPublic())).isTrue();
    }

    @Test
    void anotherKeyDoesNotVerify() throws Exception {
        KeyPair mine = ecKey();
        KeyPair theirs = ecKey();
        byte[] payload = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

        String jws = Jws.sign(payload, mine.getPrivate(), null);

        assertThat(Jws.verify(jws, payload, theirs.getPublic())).isFalse();
    }

    /**
     * The ECDSA encoding is where a hand-written JWS usually goes wrong: the JDK emits DER, JWS
     * wants a fixed 64 bytes. Getting it wrong produces a signature every other implementation
     * rejects, and the failure looks exactly like a wrong key.
     */
    @Test
    void anEs256SignatureIsAlwaysSixtyFourBytes() throws Exception {
        KeyPair keys = ecKey();
        Base64.Decoder decoder = Base64.getUrlDecoder();

        for (int i = 0; i < 200; i++) {
            String jws = Jws.sign(("{\"n\":" + i + "}").getBytes(StandardCharsets.UTF_8), keys.getPrivate(), null);
            byte[] signature = decoder.decode(jws.split("\\.", -1)[2]);

            assertThat(signature).as("attempt %d", i).hasSize(64);
            assertThat(Jws.verify(jws, ("{\"n\":" + i + "}").getBytes(StandardCharsets.UTF_8), keys.getPublic()))
                    .as("attempt %d", i).isTrue();
        }
    }

    @Test
    void theDerConversionSurvivesAShortComponent() {
        // r or s with leading zero bytes is the case a naive conversion truncates or misaligns.
        byte[] concat = new byte[64];
        concat[31] = 1;   // r = 1
        concat[63] = 2;   // s = 2

        assertThat(Jws.derToConcat(Jws.concatToDer(concat))).isEqualTo(concat);
    }

    @Test
    void aTornSignatureIsNotAnError() throws Exception {
        KeyPair keys = ecKey();
        byte[] payload = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

        // Anything malformed answers the caller's question -- this did not verify -- rather than
        // throwing something they have to catch at every call site.
        assertThat(Jws.verify("not-a-jws", payload, keys.getPublic())).isFalse();
        assertThat(Jws.verify("a.b.c", payload, keys.getPublic())).isFalse();
        assertThat(Jws.verify("..", payload, keys.getPublic())).isFalse();
        assertThat(Jws.verify("", payload, keys.getPublic())).isFalse();
    }

    @Test
    void aNumberWithNoAgreedTextIsRefusedRatherThanGuessedAt() {
        assertThatThrownBy(() -> Canonical.text(Map.of("v", 1.0 / 3)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("decimal places");
        assertThatThrownBy(() -> Canonical.text(Map.of("v", Double.NaN)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Canonical.text(Map.of("v", Double.POSITIVE_INFINITY)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aLargeWholeNumberKeepsItsPlainForm() {
        // stripTrailingZeros turns 100.0 into 1E+2, whose exponent form must not reach the bytes.
        assertThat(Canonical.text(Map.of("v", 100.0))).isEqualTo("{\"v\":100}");
        assertThat(Canonical.text(Map.of("v", 1000000.0))).isEqualTo("{\"v\":1000000}");
    }
}
