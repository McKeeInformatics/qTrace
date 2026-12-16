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
    void aLocalRecordWithItsFolderKeepsItsClassifiersBesideIt() throws Exception {
        Path qtrace = Files.writeString(tmp.resolve("slide.qtrace"), RECORD);
        assertFalse(WorkflowSource.keepsClassifiersBeside(qtrace.toString(), RECORD));
        Files.createDirectories(tmp.resolve("slide.qtrace.files"));
        assertTrue(WorkflowSource.keepsClassifiersBeside(qtrace.toString(), RECORD));
        assertFalse(WorkflowSource.keepsClassifiersBeside("qtc_01ABC", RECORD));
    }
}
