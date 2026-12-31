package io.qtrace.player;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** The classifiers of an encrypted record, once decrypted, reach the replay as a clear record's do (lot E3). */
class OpenedRecordFilesTest {

    @TempDir Path dir;

    @Test
    void eachFileHasTheNameTheReplayLooksFor() throws Exception {
        QTraceReplayEngine.Opened o = new QTraceReplayEngine.Opened("qtc_X", "{}", true,
            Map.of("classifier", Map.of("Tumour stroma.json", new byte[]{1}), "object-classifier", Map.of("Rule@abcdef012345.json", new byte[]{2})),
            Map.of("classifier", Map.of("Gone.json", "not in the workspace"), "object-classifier", Map.of()));
        QTraceReplayEngine.DownloadResult pixel = QTraceReplayEngine.writeOpened(o, "classifier", ".json", dir);
        assertEquals(List.of("Tumour stroma"), pixel.succeeded());
        assertEquals(Map.of("Gone", "not in the workspace"), pixel.failed());
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(dir.resolve("Tumour stroma.json")));
        assertEquals(List.of("Rule@abcdef012345.json"), QTraceReplayEngine.writeOpened(o, "object-classifier", "", dir).succeeded());
    }
}
