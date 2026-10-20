package io.qtrace.chain;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * What QuPath reads in a certificate besides its verification - its image and instant (to find the
 * certificate of the open image), its stamped session and case (to restore a stamp) - read the same
 * way from a 1.0/1.1 certificate (top-level fields, embedded session) and from a 1.2 one (signed.*,
 * sealed session next to it).
 */
class CertificateFactsTest {

    private static final Path VECTORS = Path.of("..", "tools", "cert-vectors");
    private static final String V12_ID = "qtc_01KB3Z8Q4M7V2J6T9R1X5N0C8D";
    private static final Path V12_CERT = VECTORS.resolve("v1.2/record/certs/" + V12_ID + ".qtcert");
    private static final Path V12_SESSION = VECTORS.resolve("v1.2/record/records/" + V12_ID + "/" + V12_ID + ".qtsession");

    @TempDir Path dir;

    private static JsonObject json(Path p) throws Exception {
        return JsonParser.parseString(Files.readString(p)).getAsJsonObject();
    }

    @Test
    void aV11CertificateIsReadFromItsTopLevelFields() throws Exception {
        Path cert = VECTORS.resolve("certificates/cert-v1.1.qtcert");
        JsonObject doc = json(cert);
        CertificateFacts.Summary s = CertificateFacts.summary(doc);
        assertEquals(doc.getAsJsonObject("subject").get("image_sha256").getAsString(), s.imageSha256());
        assertEquals(Instant.parse(doc.get("issued_at").getAsString()), s.issuedAt());

        CertificateFacts.Stamped st = CertificateFacts.stamped(cert);
        assertEquals("proj/p.qpproj", st.caseId());
        assertEquals("s-1", st.session().get("session_id").getAsString());
    }

    @Test
    void aV12CertificateIsReadFromWhatItSignsAndItsSealedSession() throws Exception {
        JsonObject doc = json(V12_CERT);
        CertificateFacts.Summary s = CertificateFacts.summary(doc);
        assertEquals(doc.getAsJsonObject("signed").getAsJsonObject("subject").get("image_sha256").getAsString(), s.imageSha256());
        assertEquals(Instant.parse("2026-11-03T14:22:05.123456Z"), s.issuedAt());

        Path certs = Files.createDirectories(dir.resolve("certs"));
        Path cert = Files.copy(V12_CERT, certs.resolve(V12_ID + ".qtcert"));
        assertNull(CertificateFacts.stamped(cert), "no sealed session next to it: nothing stamped to read");

        Files.copy(V12_SESSION, certs.resolve(V12_ID + ".qtsession"));
        CertificateFacts.Stamped st = CertificateFacts.stamped(cert);
        assertEquals("proj/p.qpproj", st.caseId());
        assertEquals("s-2", st.session().get("session_id").getAsString());
        assertEquals("2-Finished", st.session().getAsJsonObject("validation").get("statusLabel").getAsString());
    }

    @Test
    void aSealedSessionThatIsNotTheSignedOneIsNotRead() throws Exception {
        Path certs = Files.createDirectories(dir.resolve("certs"));
        Path cert = Files.copy(V12_CERT, certs.resolve(V12_ID + ".qtcert"));
        Files.copy(VECTORS.resolve("v1.2/content/session-edited.qtsession"), certs.resolve(V12_ID + ".qtsession"));
        assertNull(CertificateFacts.stamped(cert));
    }

    @Test
    void anUnknownFormatSaysNothing() throws Exception {
        assertNull(CertificateFacts.summary(json(VECTORS.resolve("v1.2/unsupported/cert-v1.3.qtcert"))));
        assertNull(CertificateFacts.summary(json(VECTORS.resolve("proofs/cert-v1.1.proof.json"))), "a public proof is not a stamp's certificate");
    }
}
