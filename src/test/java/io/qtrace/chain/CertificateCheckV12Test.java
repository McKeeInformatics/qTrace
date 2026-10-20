package io.qtrace.chain;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.qtrace.ProvenanceDiff.Finding;
import io.qtrace.StampIntegrity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 1.2 certificate in a QuPath case folder (docs/architecture/certificate-v1.2.md section 4):
 * the .qtcert is the public proof, the stamped session lives in the .qtsession next to it, and is
 * the reference only once its bytes are the ones the certificate signs. Uses the v1.2 vectors
 * (tools/cert-vectors/v1.2/generate.py): no producer writes v1.2 yet.
 */
class CertificateCheckV12Test {

    private static final Path V12 = Path.of("..", "tools", "cert-vectors", "v1.2");
    private static final String CERT_ID = "qtc_01KB3Z8Q4M7V2J6T9R1X5N0C8D";

    @TempDir Path exportDir;
    private Path certs, qtsession;
    private JsonObject root, session;

    @BeforeEach
    void stampedCase() throws Exception {
        Path caseDir = exportDir.resolve("case_proj_p.qpproj");       // case_id "proj/p.qpproj"
        certs = Files.createDirectories(caseDir.resolve("certs"));
        Path cert = Files.copy(V12.resolve("record/certs/" + CERT_ID + ".qtcert"), certs.resolve(CERT_ID + ".qtcert"));
        // The parent (the real 1.1 certificate) and the chain, as the stamp leaves them.
        Path parent = Files.copy(V12.resolve("record/certs/qtc_01M38J1YN8NTB04GQND40R7VX1.qtcert"),
            certs.resolve("qtc_01M38J1YN8NTB04GQND40R7VX1.qtcert"));
        Files.copy(V12.resolve("record/chain.jsonl"), caseDir.resolve("chain.jsonl"));
        qtsession = Files.copy(V12.resolve("record/records/" + CERT_ID + "/" + CERT_ID + ".qtsession"),
            certs.resolve(CERT_ID + ".qtsession"));
        assertTrue(Files.exists(parent));

        // The .qtrace: its stamped session is the sealed one, and references the certificate.
        session = JsonParser.parseString(Files.readString(qtsession)).getAsJsonObject().getAsJsonObject("session");
        JsonObject ref = new JsonObject();
        ref.addProperty("type", "cert");
        ref.addProperty("filename", CERT_ID + ".qtcert");
        ref.addProperty("sha256", Hashing.sha256Hex(cert));
        JsonArray files = new JsonArray();
        files.add(ref);
        session.add("external_files", files);
        JsonArray sessions = new JsonArray();
        sessions.add(session);
        root = new JsonObject();
        root.add("sessions", sessions);
    }

    private List<Finding> check() {
        return CertificateCheck.check(root, exportDir);
    }

    @Test
    void intactCertificateAndSealedSessionYieldNoFinding() {
        assertEquals(List.of(), check());
    }

    @Test
    void aMissingSealedSessionIsReported() throws Exception {
        Files.delete(qtsession);
        List<Finding> f = check();
        assertEquals(1, f.size(), f.toString());
        assertTrue(f.get(0).subject().endsWith(".qtsession") && f.get(0).current().contains("missing"), f.toString());
    }

    @Test
    void anEditedSealedSessionIsReported() throws Exception {
        Files.copy(V12.resolve("content/session-edited.qtsession"), qtsession, StandardCopyOption.REPLACE_EXISTING);
        List<Finding> f = check();
        assertEquals(1, f.size(), f.toString());
        assertTrue(f.get(0).current().contains("SHA-256"), f.toString());
    }

    @Test
    void aTamperedProofIsAnInvalidSignature() throws Exception {
        Path cert = certs.resolve(CERT_ID + ".qtcert");
        Files.copy(V12.resolve("tampered/cert-v1.2-scope-edited.qtcert"), cert, StandardCopyOption.REPLACE_EXISTING);
        List<Finding> f = check();
        assertTrue(f.stream().anyMatch(x -> x.subject().endsWith("signature") && x.current().equals("INVALID")), f.toString());
    }

    @Test
    void aFutureVersionAsksForAnUpdate() throws Exception {
        Path cert = certs.resolve(CERT_ID + ".qtcert");
        Files.copy(V12.resolve("unsupported/cert-v1.3.qtcert"), cert, StandardCopyOption.REPLACE_EXISTING);
        List<Finding> f = check();
        assertTrue(f.stream().anyMatch(x -> x.current().contains("update qTrace")), f.toString());
        assertTrue(f.stream().noneMatch(x -> x.current().equals("INVALID")), f.toString());
    }

    @Test
    void theStampedSessionIsReadFromTheSealedSession() {
        JsonObject payload = StampIntegrity.findCertPayload(root, exportDir);
        assertNotNull(payload);
        assertEquals("s-2", payload.get("session_id").getAsString());
        assertEquals(3, payload.getAsJsonArray("steps").size());
    }

    @Test
    void aSealedSessionThatIsNotTheSignedOneIsNoReference() throws Exception {
        Files.copy(V12.resolve("content/session-edited.qtsession"), qtsession, StandardCopyOption.REPLACE_EXISTING);
        assertNull(StampIntegrity.findCertPayload(root, exportDir));
    }

    @Test
    void theSessionIsFoundWithoutTheTraceNamingItsCertificate() {
        session.remove("external_files");
        JsonObject payload = StampIntegrity.findCertPayload(root, exportDir);
        assertNotNull(payload);
        assertEquals("s-2", payload.get("session_id").getAsString());
    }

    @Test
    void theUntouchedTraceIsIntact() {
        JsonObject payload = StampIntegrity.findCertPayload(root, exportDir);
        assertEquals(StampIntegrity.State.UNSIGNED, StampIntegrity.check(root, null, payload, exportDir, null));
    }

    @Test
    void anEditedStepIsTraceEdited() {
        session.getAsJsonArray("steps").get(0).getAsJsonObject().getAsJsonObject("parameters").addProperty("tile", 256.0);
        JsonObject payload = StampIntegrity.findCertPayload(root, exportDir);
        assertEquals(StampIntegrity.State.TRACE_EDITED, StampIntegrity.check(root, null, payload, exportDir, null));
    }
}
