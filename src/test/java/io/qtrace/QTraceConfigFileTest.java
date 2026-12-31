package io.qtrace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ~/.qTrace/config.json holds the licence path: written whole or not at all, and never lost because it could not be read. */
class QTraceConfigFileTest {

    @TempDir Path dir;

    @Test
    void savedThenLoaded_keepsTheLicencePath() throws Exception {
        Path f = dir.resolve("config.json");
        QTraceConfig cfg = QTraceConfig.loadFrom(f);
        cfg.setLicensePath("/home/u/.qTrace/qtrace.qtlicense");
        cfg.saveTo(f);
        assertEquals("/home/u/.qTrace/qtrace.qtlicense", QTraceConfig.loadFrom(f).getLicensePath());
    }

    @Test
    void anUnreadableConfig_isSetAside_soTheNextSaveDoesNotEraseIt() throws Exception {
        Path f = dir.resolve("config.json");
        String cut = "{\"licensePath\":\"/home/u/.qTrace/qtrace.qtlicense\",\"exportD";
        Files.writeString(f, cut);

        QTraceConfig cfg = QTraceConfig.loadFrom(f);
        assertNotNull(cfg);
        cfg.saveTo(f);

        List<Path> all;
        try (Stream<Path> s = Files.list(dir)) { all = s.toList(); }
        assertEquals(2, all.size(), all.toString());
        assertTrue(all.stream().anyMatch(p -> { try { return Files.readString(p).equals(cut); } catch (Exception e) { return false; } }));
        assertFalse(all.stream().anyMatch(p -> p.getFileName().toString().endsWith(".tmp")));
    }
}
