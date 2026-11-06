package io.qtrace.chain;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An encrypted record keeps its sealed session in clear on the workstation (encrypt.md, lot E2):
 * that working copy is checked by what the certificate signs of its content, since only the
 * ciphertext's hash is signed (decision Q6).
 */
class CertificateWorkingCopyTest {

    private static final Path V12 = Path.of("..", "tools", "cert-vectors", "v1.2");
    private static final String CERT_ID = "qtc_01KB3Z8Q4M7V2J6T9R1X5N0C8D";

    /** The record vector's certificate with its session entry turned into an encrypted one. */
    private static JsonObject encryptedCert() throws Exception {
        JsonObject cert = JsonParser.parseString(Files.readString(V12.resolve("record/certs/" + CERT_ID + ".qtcert"))).getAsJsonObject();
        for (JsonElement e : cert.getAsJsonObject("signed").getAsJsonArray("files")) {
            JsonObject f = e.getAsJsonObject();
            if (!"session".equals(f.get("ref").getAsString())) continue;
            f.addProperty("encoding", "age-v1");
            f.remove("sha256Plain");
            f.remove("sizePlain");
            f.addProperty("sha256Stored", "ab".repeat(32));
        }
        return cert;
    }

    private static byte[] clear() throws Exception {
        return Files.readAllBytes(V12.resolve("record/records/" + CERT_ID + "/" + CERT_ID + ".qtsession"));
    }

    @Test
    void theClearWorkingCopyOfAnEncryptedSessionReadsAsTheSealedSession() throws Exception {
        JsonObject cert = encryptedCert();
        assertTrue(CertificateV12.sessionEncrypted(cert));
        CertificateV12.ContentCheck c = CertificateV12.checkWorkingCopy(cert, clear());
        assertEquals(java.util.List.of(), c.problems());
        assertNotNull(c.qtsession());
        assertEquals("proj/p.qpproj", c.qtsession().get("case_id").getAsString());
        assertNull(CertificateV12.checkContent(cert, clear(), java.util.Map.of()).qtsession(),
            "its hash is not the signed one: checkContent alone would not read it");
    }

    @Test
    void anEditedWorkingCopyIsAProblem() throws Exception {
        CertificateV12.ContentCheck c = CertificateV12.checkWorkingCopy(encryptedCert(),
            Files.readAllBytes(V12.resolve("content/session-edited.qtsession")));
        assertEquals(1, c.problems().size(), c.problems().toString());
        assertNull(c.qtsession());
        assertEquals("format", CertificateV12.checkWorkingCopy(encryptedCert(), "nope".getBytes()).problems().get(0).code());
        assertEquals(java.util.List.of("session"), CertificateV12.checkWorkingCopy(encryptedCert(), null).absent());
    }

    @Test
    void aSessionStoredAsItIsIsCheckedByItsHashAsBefore() throws Exception {
        JsonObject cert = JsonParser.parseString(Files.readString(V12.resolve("record/certs/" + CERT_ID + ".qtcert"))).getAsJsonObject();
        assertFalse(CertificateV12.sessionEncrypted(cert));
        assertNotNull(CertificateV12.checkWorkingCopy(cert, clear()).qtsession());
        assertFalse(CertificateV12.checkWorkingCopy(cert, Files.readAllBytes(V12.resolve("content/session-edited.qtsession")))
            .problems().isEmpty());
    }
}
