package io.qtrace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The files of a record as the stamp hands them to the certificate (QTracePlugin.buildCertificate):
 * the same files, names and bytes the Upload module sends, so that its manifest can copy the
 * certificate's entries (docs/architecture/certificate-v1.2.md 5.3, upload-manifest.md 3).
 */
class RecordFileTest {

    @TempDir Path dir;

    private static ClassifierRecord classifier(String name, String json) {
        return new ClassifierRecord(name, json, "0".repeat(64), Instant.EPOCH, "u", "img", "PIXEL", "CLASSIFICATION",
            1.0, null, null, null, null, null, 0, null, List.of(), null);
    }

    private static ImportedObjectFileRecord imported(String companion, String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        return new ImportedObjectFileRecord("orig-" + companion, companion, "/abs/" + companion, b, "0".repeat(64),
            1, Instant.EPOCH, "u", "", List.of());
    }

    @Test
    void theRecordsFilesInTheCertificatesOrderWithTheNamesTheWorkspaceGivesThem() throws Exception {
        Path thumb = Files.write(dir.resolve("img.thumbnail.jpg"), new byte[]{1, 2, 3});
        Path geo = Files.writeString(dir.resolve("img_annotations.geojson"), "{}");
        Path oc = Files.writeString(dir.resolve("Positive@0123456789ab.json"), "{\"o\":3}");
        List<RecordFile> files = RecordFile.of(thumb, geo,
            List.of(classifier("Tumor", "{\"a\":1}"), classifier("Stroma", "{\"b\":2}")),
            List.of(new ObjectClassifierFiles.PushFile("Positive", "Positive@0123456789ab.json", "0".repeat(64), oc)),
            List.of(imported("img.import_1.tsv", "core\tx\n")));

        assertEquals(List.of("thumbnail", "geojson", "classifier", "classifier", "object-classifier", "import"),
            files.stream().map(RecordFile::role).toList());
        assertEquals(List.of("thumbnail.jpg", "annotations.geojson", "Tumor.json", "Stroma.json", "Positive@0123456789ab.json", "img.import_1.tsv"),
            files.stream().map(RecordFile::name).toList());
        assertEquals(List.of("image/jpeg", "application/geo+json", "application/json", "application/json",
            "application/json", "application/octet-stream"), files.stream().map(RecordFile::contentType).toList());
        assertEquals(List.of("identity"), files.stream().map(RecordFile::encoding).distinct().toList());
        assertArrayEquals(new byte[]{1, 2, 3}, files.get(0).read());
        assertArrayEquals("{\"a\":1}".getBytes(StandardCharsets.UTF_8), files.get(2).read());
        assertArrayEquals("{\"o\":3}".getBytes(StandardCharsets.UTF_8), files.get(4).read());
        assertArrayEquals("core\tx\n".getBytes(StandardCharsets.UTF_8), files.get(5).read());
    }

    @Test
    void twoClassifiersOfOneNameAreOneFileTheLastOneAsTheWorkspaceKeepsIt() throws Exception {
        List<RecordFile> files = RecordFile.of(null, null,
            List.of(classifier("A", "old"), classifier("B", "b"), classifier("A", "new")), List.of(), List.of());
        assertEquals(List.of("B.json", "A.json"), files.stream().map(RecordFile::name).toList());
        assertArrayEquals("new".getBytes(StandardCharsets.UTF_8), files.get(1).read());
    }

    @Test
    void anImportsAttachmentsAreFilesOfTheRecordToo() {
        ImportedObjectFileRecord shp = new ImportedObjectFileRecord("roi.shp", "img.import_1.shp", "/abs/roi.shp",
            new byte[]{9}, "0".repeat(64), 1, Instant.EPOCH, "u", "",
            List.of(new ImportAttachment("roi.dbf", "img.import_1.dbf", "0".repeat(64), new byte[]{8})));
        assertEquals(List.of("img.import_1.shp", "img.import_1.dbf"),
            RecordFile.of(null, null, List.of(), List.of(), List.of(shp)).stream().map(RecordFile::name).toList());
    }

    @Test
    void aFileHasOneRoleOfTheCertificateOneSourceAndAKnownEncoding() {
        assertThrows(IllegalArgumentException.class, () -> RecordFile.bytes("qtrace", "x", "application/json", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> RecordFile.bytes("session", "x", "application/json", new byte[0]));
        assertThrows(IllegalArgumentException.class,
            () -> new RecordFile("thumbnail", "t.jpg", "image/jpeg", "gzip", null, new byte[0]));
        assertThrows(IllegalArgumentException.class,
            () -> new RecordFile("thumbnail", "t.jpg", "image/jpeg", RecordFile.IDENTITY, dir, new byte[0]));
        assertThrows(IllegalArgumentException.class,
            () -> new RecordFile("thumbnail", "t.jpg", "image/jpeg", RecordFile.IDENTITY, null, null));
        // Stored encrypted (the Encrypt module): the bytes given are the stored ones.
        assertEquals(RecordFile.AGE_V1,
            new RecordFile("thumbnail", "thumbnail.jpg.age", "image/jpeg", RecordFile.AGE_V1, null, new byte[]{1}).encoding());
    }
}
