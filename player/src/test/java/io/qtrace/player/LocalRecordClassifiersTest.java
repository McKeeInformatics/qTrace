package io.qtrace.player;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** A .qtrace received with its {@code .qtrace.files/} folder (Export zip) replays from those classifier files. */
class LocalRecordClassifiersTest {

    @TempDir Path tmp;

    private static final String RECORD =
        "{\"sessions\":[{\"pixel_classifiers\":[{\"name\":\"tissue\"}]}]}";

    @Test
    void theCliEmbedsTheClassifierFoundBesideALocalRecord() throws Exception {
        Path qtrace = Files.writeString(tmp.resolve("slide.qtrace"), RECORD);
        Files.createDirectories(tmp.resolve("slide.qtrace.files"));
        Files.writeString(tmp.resolve("slide.qtrace.files/tissue.json"), "{\"v\":1}");
        Path out = tmp.resolve("replay.groovy");

        QTraceReplayCLI.main(new String[] {qtrace.toString(), "--out", out.toString()});

        String b64 = java.util.Base64.getEncoder().encodeToString("{\"v\":1}".getBytes());
        assertTrue(Files.readString(out).contains(b64), "the replay script restores the classifier");
    }

    @Test
    void pixelClassifiersAreReadFromTheirCategoryFolder() throws Exception {
        Path qtrace = Files.writeString(tmp.resolve("slide.qtrace"), RECORD);
        Path dir = Files.createDirectories(tmp.resolve("slide.qtrace.files/classifiers/pixel_classifiers"));
        Files.writeString(dir.resolve("tissue.json"), "{\"v\":2}");

        var result = WorkflowSource.copyClassifiers(qtrace.toString(), java.util.List.of("tissue"), tmp.resolve("out"));

        assertEquals(java.util.List.of("tissue"), result.succeeded());
        assertEquals("{\"v\":2}", Files.readString(tmp.resolve("out/tissue.json")));
    }

    @Test
    void objectClassifiersAreReadFromTheirCategoryFolder() throws Exception {
        String sha = java.util.HexFormat.of().formatHex(
            java.security.MessageDigest.getInstance("SHA-256").digest("oc".getBytes()));
        String record = "{\"sessions\":[{\"object_classifiers\":[{\"name\":\"cd8\",\"classifier_file\":\"cd8.json\",\"sha256\":\"" + sha + "\"}]}]}";
        Path qtrace = Files.writeString(tmp.resolve("slide.qtrace"), record);
        Path dir = Files.createDirectories(tmp.resolve("slide.qtrace.files/classifiers/object_classifiers"));
        Files.writeString(dir.resolve("cd8.json"), "oc");

        var result = ObjectClassifierReplay.prepare(qtrace.toString(), record, tmp.resolve("out"));

        assertTrue(Files.isRegularFile(tmp.resolve("out/object_classifiers/cd8.json")), result.toString());
    }

    @Test
    void aLocalRecordWithItsFolderKeepsItsClassifiersBesideIt() throws Exception {
        Path qtrace = Files.writeString(tmp.resolve("slide.qtrace"), RECORD);
        assertFalse(WorkflowSource.keepsClassifiersBeside(qtrace.toString(), RECORD));
        Files.createDirectories(tmp.resolve("slide.qtrace.files"));
        assertTrue(WorkflowSource.keepsClassifiersBeside(qtrace.toString(), RECORD));
        assertFalse(WorkflowSource.keepsClassifiersBeside("qtc_01ABC", RECORD));
    }
}
