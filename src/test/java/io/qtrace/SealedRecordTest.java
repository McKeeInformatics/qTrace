package io.qtrace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.qtrace.chain.Hashing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Where an encrypted record lies and how it is sealed at the stamp (encrypt.md, lot E2). */
class SealedRecordTest {

    /** A stand-in for age: a real age header, then the bytes reversed. Never a real cipher. */
    static final RecordSealing FAKE = new RecordSealing() {
        @Override public byte[] seal(byte[] plain) {
            byte[] h = SealedRecord.AGE_HEADER.getBytes(StandardCharsets.US_ASCII);
            byte[] out = new byte[h.length + plain.length];
            System.arraycopy(h, 0, out, 0, h.length);
            for (int i = 0; i < plain.length; i++) out[h.length + i] = plain[plain.length - 1 - i];
            return out;
        }
        @Override public int recipients() { return 2; }
    };

    @TempDir Path dir;

    @Test
    void storedNamesAreOpaqueAndSayNoMoreThanThePublicManifest() {
        assertEquals("thumbnail.age", SealedRecord.storedName("thumbnail", 1));
        assertEquals("annotations.age", SealedRecord.storedName("geojson", 1));
        assertEquals("classifier-2.age", SealedRecord.storedName("classifier", 2));
        assertEquals("object-classifier-1.age", SealedRecord.storedName("object-classifier", 1));
        assertEquals("import-1.age", SealedRecord.storedName("import", 1));
        assertThrows(IllegalArgumentException.class, () -> SealedRecord.storedName("classifier", 0));
        assertThrows(IllegalArgumentException.class, () -> SealedRecord.storedName("session", 1));
    }

    @Test
    void theSealedRecordLiesBesideItsCertificate() {
        Path cert = dir.resolve("certs/qtc_X.qtcert");
        assertEquals(dir.resolve("certs/qtc_X.sealed"), SealedRecord.dirOf(cert));
        assertEquals(dir.resolve("certs/qtc_X.sealed/session.age"), SealedRecord.sessionOf(cert));
        assertEquals(dir.resolve("certs/qtc_X.sealed/record.qtrace.age"), SealedRecord.qtraceOf(cert));
    }

    @Test
    void anAgeFileIsToldByItsFirstLine() throws IOException {
        assertTrue(SealedRecord.isAge(FAKE.seal("x".getBytes())));
        assertFalse(SealedRecord.isAge("{\"sessions\":[]}".getBytes()));
        assertFalse(SealedRecord.isAge((byte[]) null));
        Path f = Files.write(dir.resolve("f.age"), FAKE.seal(new byte[0]));
        assertTrue(SealedRecord.isAge(f));
        assertFalse(SealedRecord.isAge(dir.resolve("absent")));
        assertThrows(EncryptedRecordException.class, () -> SealedRecord.refuseIfEncrypted(FAKE.seal("{}".getBytes())));
        assertDoesNotThrow(() -> SealedRecord.refuseIfEncrypted("{}".getBytes()));
    }

    @Test
    void theRefusalSaysToInstallEncryptWhenItIsMissing() {
        assertEquals(QTraceI18n.t("record.encrypted.noModule"), new EncryptedRecordException().getMessage());
    }

    static JsonObject cert(String sessionEncoding) {
        JsonObject session = new JsonObject();
        session.addProperty("role", "session");
        session.addProperty("ref", "session");
        session.addProperty("encoding", sessionEncoding);
        JsonArray files = new JsonArray();
        files.add(session);
        JsonObject signed = new JsonObject();
        signed.add("files", files);
        JsonObject cert = new JsonObject();
        cert.addProperty("qtcert_version", "1.2");
        cert.add("signed", signed);
        return cert;
    }

    @Test
    void aCertificateSaysItsRecordIsEncryptedByItsSessionEntry() throws IOException {
        assertTrue(SealedRecord.isEncrypted(cert("age-v1")));
        assertFalse(SealedRecord.isEncrypted(cert("identity")));
        assertFalse(SealedRecord.isEncrypted(new JsonObject()), "a 1.0 / 1.1 certificate is never encrypted");
        Path f = Files.writeString(dir.resolve("qtc_A.qtcert"), cert("age-v1").toString());
        assertTrue(SealedRecord.isEncrypted(f));
        assertFalse(SealedRecord.isEncrypted(Files.writeString(dir.resolve("bad.qtcert"), "not json")));
        assertFalse(SealedRecord.isEncrypted((Path) null));
    }

    @Test
    void aQtraceThatNamesAnEncryptedCertificateIsAnEncryptedRecord() throws IOException {
        Path enc = Files.writeString(dir.resolve("qtc_E.qtcert"), cert("age-v1").toString());
        Path clear = Files.writeString(dir.resolve("qtc_C.qtcert"), cert("identity").toString());
        assertFalse(SealedRecord.namesEncryptedRecord(qtrace(clear)));
        assertTrue(SealedRecord.namesEncryptedRecord(qtrace(clear, enc)));
        assertFalse(SealedRecord.namesEncryptedRecord(JsonParser.parseString("{\"sessions\":[{}]}").getAsJsonObject()));
        assertFalse(SealedRecord.namesEncryptedRecord(null));
    }

    private static JsonObject qtrace(Path... certs) {
        JsonArray sessions = new JsonArray();
        for (Path c : certs) {
            JsonObject f = new JsonObject();
            f.addProperty("type", "cert");
            f.addProperty("path", c.toString());
            JsonArray ext = new JsonArray();
            ext.add(f);
            JsonObject s = new JsonObject();
            s.add("external_files", ext);
            sessions.add(s);
        }
        JsonObject root = new JsonObject();
        root.add("sessions", sessions);
        return root;
    }

    @Test
    void sealingGivesEveryFileAnOpaqueNameItsCiphertextAndKeepsWhatItIsInClear() throws IOException {
        Path thumb = Files.write(dir.resolve("thumbnail.jpg"), new byte[]{1, 2, 3});
        List<RecordFile> plain = List.of(
            RecordFile.file("thumbnail", "thumbnail.jpg", "image/jpeg", thumb),
            RecordFile.bytes("classifier", "Tumor stroma (patient 12).json", "application/json", "{\"a\":1}".getBytes()),
            RecordFile.bytes("classifier", "Stroma.json", "application/json", "{}".getBytes()));
        RecordEncryption enc = new RecordEncryption(FAKE);

        List<RecordFile> sealed = enc.seal(plain);

        assertEquals(List.of("thumbnail.age", "classifier-1.age", "classifier-2.age"), sealed.stream().map(RecordFile::name).toList());
        for (RecordFile f : sealed) {
            assertEquals(RecordFile.AGE_V1, f.encoding());
            assertTrue(SealedRecord.isAge(f.read()));
        }
        assertEquals(List.of("thumbnail", "classifier", "classifier"), sealed.stream().map(RecordFile::role).toList());
        assertEquals(new RecordEncryption.Plain("Tumor stroma (patient 12).json", Hashing.sha256Hex("{\"a\":1}".getBytes()), 7),
            enc.plainOf("classifier-1.age"));
        assertNull(enc.plainOf("thumbnail.jpg"), "a real name is never a stored one");
        assertEquals(2, enc.recipients());
        assertThrows(IllegalArgumentException.class, () -> new RecordEncryption(FAKE).seal(sealed), "sealed twice");
    }

    @Test
    void theSealedRecordIsWrittenWholeBesideTheCertificateAndNeverOverwritten() throws IOException {
        RecordEncryption enc = new RecordEncryption(FAKE);
        List<RecordFile> sealed = enc.seal(List.of(RecordFile.bytes("geojson", "annotations.geojson", "application/geo+json", "{}".getBytes())));
        Path cert = Files.createDirectories(dir.resolve("certs")).resolve("qtc_B.qtcert");
        assertThrows(IllegalStateException.class, () -> enc.writeBeside(cert), "the session is part of it");
        byte[] session = enc.sealSession("{\"format\":\"qtsession/1\"}".getBytes());

        enc.writeBeside(cert);

        Path d = SealedRecord.dirOf(cert);
        assertArrayEquals(session, Files.readAllBytes(d.resolve("session.age")));
        assertArrayEquals(sealed.get(0).read(), Files.readAllBytes(d.resolve("annotations.age")));
        try (var s = Files.list(cert.getParent())) {
            assertEquals(List.of("qtc_B.sealed"), s.map(p -> p.getFileName().toString()).toList(), "no temporary folder left");
        }
        assertThrows(IOException.class, () -> enc.writeBeside(cert));

        Path qtrace = Files.writeString(dir.resolve("slide.qtrace"), "{\"sessions\":[]}");
        enc.sealQtrace(cert, qtrace);
        byte[] q = Files.readAllBytes(SealedRecord.qtraceOf(cert));
        assertArrayEquals(FAKE.seal(Files.readAllBytes(qtrace)), q);
        assertThrows(IOException.class, () -> enc.sealQtrace(dir.resolve("certs/qtc_none.qtcert"), qtrace));
    }

    @Test
    void aSealingThatDoesNotGiveAnAgeFileWritesNothing() {
        RecordSealing clear = new RecordSealing() {
            @Override public byte[] seal(byte[] plain) { return plain; }
            @Override public int recipients() { return 1; }
        };
        RecordEncryption enc = new RecordEncryption(clear);
        assertThrows(IOException.class, () -> enc.seal(List.of(RecordFile.bytes("import", "a.tsv", "text/plain", "x".getBytes()))));
        assertThrows(IOException.class, () -> enc.sealSession("{}".getBytes()));
        assertThrows(IllegalArgumentException.class, () -> new RecordEncryption(null));
    }
}
