package io.qtrace.chain;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared certificate vectors (tools/cert-vectors/): on every file, the same detected format
 * and the same verdict as the portal's verifier (web/lib/qtrace-signature.ts) and qtrace-verify;
 * the same content verdict on every v1.2 record; CanonicalJson against the RFC 8785 reference
 * library's flat-map vectors, and Jcs, the case commitment and the Merkle root against theirs.
 */
class CertVectorsTest {

    private static final Path VECTORS = Path.of("..", "tools", "cert-vectors");

    private static JsonObject read(String rel) throws Exception {
        return JsonParser.parseString(Files.readString(VECTORS.resolve(rel))).getAsJsonObject();
    }

    private static List<JsonObject> cases() throws Exception {
        return StreamSupport.stream(read("cases.json").getAsJsonArray("cases").spliterator(), false)
            .map(JsonElement::getAsJsonObject).toList();
    }

    private static String formatName(CertificateCheck.Format f) {
        return switch (f) {
            case V1_0 -> "1.0";
            case V1_1 -> "1.1";
            case V1_2 -> "1.2";
            case LEGACY_1 -> "legacy/1";
            case UNSUPPORTED -> "unsupported";
        };
    }

    @TestFactory
    List<DynamicTest> sameFormatAndVerdictAsEveryVerifier() throws Exception {
        return cases().stream().map(c -> DynamicTest.dynamicTest(c.get("file").getAsString(), () -> {
            JsonObject doc = read(c.get("file").getAsString());
            assertEquals(c.get("format").getAsString(), formatName(CertificateCheck.format(doc)));
            assertEquals(c.get("verdict").getAsString(), CertificateCheck.verify(doc).name().toLowerCase(),
                c.get("why").getAsString());
        })).toList();
    }

    @Test
    void everyFormatAndVerdictIsCovered() throws Exception {
        Set<String> formats = new HashSet<>(), verdicts = new HashSet<>();
        for (JsonObject c : cases()) {
            formats.add(c.get("format").getAsString());
            verdicts.add(c.get("verdict").getAsString());
        }
        assertEquals(Set.of("1.0", "1.1", "1.2", "legacy/1", "unsupported"), formats);
        assertEquals(Set.of("valid", "invalid", "unsupported"), verdicts);
    }

    @TestFactory
    List<DynamicTest> canonicalJsonIsRfc8785OnFlatMaps() throws Exception {
        return StreamSupport.stream(read("jcs/flat-maps.json").getAsJsonArray("vectors").spliterator(), false)
            .map(JsonElement::getAsJsonObject)
            .map(v -> DynamicTest.dynamicTest(v.get("name").getAsString(), () -> {
                Map<String, String> input = new LinkedHashMap<>();
                for (var e : v.getAsJsonObject("input").entrySet())
                    input.put(e.getKey(), e.getValue().isJsonNull() ? null : e.getValue().getAsString());
                assertEquals(v.get("canonical").getAsString(), CanonicalJson.of(input));
            })).toList();
    }

    private static List<JsonObject> vectors(String rel, String key) throws Exception {
        return StreamSupport.stream(read(rel).getAsJsonArray(key).spliterator(), false)
            .map(JsonElement::getAsJsonObject).toList();
    }

    @TestFactory
    List<DynamicTest> jcsIsRfc8785OnAnyValue() throws Exception {
        return vectors("jcs/values.json", "vectors").stream().map(v -> DynamicTest.dynamicTest(v.get("name").getAsString(),
            () -> assertEquals(v.get("canonical").getAsString(), Jcs.of(JsonParser.parseString(v.get("text").getAsString())))))
            .toList();
    }

    @TestFactory
    List<DynamicTest> caseCommitment() throws Exception {
        return vectors("v1.2/case-commitment.json", "vectors").stream().map(v -> DynamicTest.dynamicTest(v.get("name").getAsString(),
            () -> assertEquals(v.get("commitment").getAsString(),
                CertificateV12.caseCommitment(v.get("case_salt").getAsString(), v.get("case_id").getAsString()))))
            .toList();
    }

    @TestFactory
    List<DynamicTest> aSaltThatIsNot32BytesInCanonicalBase64urlOpensNothing() throws Exception {
        return vectors("v1.2/case-commitment.json", "invalid_salts").stream().map(v -> DynamicTest.dynamicTest(v.get("why").getAsString(),
            () -> assertNull(CertificateV12.caseCommitment(v.get("case_salt").getAsString(), "S23-01234")))).toList();
    }

    @TestFactory
    List<DynamicTest> merkleRootIsRfc6962OverJcsLeaves() throws Exception {
        return vectors("v1.2/merkle.json", "vectors").stream().map(v -> DynamicTest.dynamicTest(v.get("name").getAsString(),
            () -> assertEquals(v.get("root").getAsString(),
                CertificateV12.merkleRoot(JsonParser.parseString(v.get("steps").getAsString()).getAsJsonArray()))))
            .toList();
    }

    @TestFactory
    List<DynamicTest> sameContentVerdictAsEveryVerifier() throws Exception {
        return vectors("v1.2/cases.json", "contents").stream().map(c -> DynamicTest.dynamicTest(c.get("name").getAsString(), () -> {
            JsonObject cert = read(c.get("certificate").getAsString());
            byte[] session = c.get("qtsession").isJsonNull() ? null : Files.readAllBytes(VECTORS.resolve(c.get("qtsession").getAsString()));
            Map<String, byte[]> files = new LinkedHashMap<>();
            for (var e : c.getAsJsonObject("files").entrySet())
                files.put(e.getKey(), Files.readAllBytes(VECTORS.resolve(e.getValue().getAsString())));
            CertificateV12.ContentCheck result = CertificateV12.checkContent(cert, session, files);
            assertEquals(c.get("verdict").getAsString(), result.verdict(), c.get("why").getAsString());
            List<String> problems = result.problems().stream().map(p -> p.ref() + " " + p.code()).toList();
            List<String> expected = StreamSupport.stream(c.getAsJsonArray("problems").spliterator(), false)
                .map(e -> e.getAsJsonObject().get("ref").getAsString() + " " + e.getAsJsonObject().get("code").getAsString()).toList();
            assertEquals(expected, problems);
        })).toList();
    }

    @Test
    void theOneMeaningOfA12SignatureIsTheSpecs() throws Exception {
        JsonObject signing = read("v1.2/record/certs/qtc_01KB3Z8Q4M7V2J6T9R1X5N0C8D.qtcert").getAsJsonObject("signed").getAsJsonObject("signing");
        assertEquals(signing.get("meaning").getAsString(), CertificateV12.SIGNING_MEANING);
        assertEquals(signing.get("meaning_id").getAsString(), CertificateV12.SIGNING_MEANING_ID);
    }

    @Test
    void aReformattedCertificateIsValidButNotCanonical() throws Exception {
        byte[] raw = Files.readAllBytes(VECTORS.resolve("v1.2/tampered/cert-v1.2-reformatted.qtcert"));
        CertificateV12.Check check = CertificateV12.check(JsonParser.parseString(new String(raw, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject(), raw);
        assertTrue(check.valid());
        assertEquals(Boolean.FALSE, check.canonical());
        raw = Files.readAllBytes(VECTORS.resolve("v1.2/record/certs/qtc_01KB3Z8Q4M7V2J6T9R1X5N0C8D.qtcert"));
        assertEquals(Boolean.TRUE, CertificateV12.check(JsonParser.parseString(new String(raw, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject(), raw).canonical());
    }
}
