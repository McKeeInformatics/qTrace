package io.qtrace;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a commit starts from: the image's .qtrace as it is on disk. One it can't read is set aside, never written over. */
class QTraceExporterExistingRecordTest {

    @TempDir Path dir;

    private List<Path> files() throws Exception {
        try (Stream<Path> s = Files.list(dir)) { return s.sorted().toList(); }
    }

    @Test
    void noFile_nothingToExtend() throws Exception {
        assertNull(QTraceExporter.readExisting(dir.resolve("slide.qtrace")));
    }

    @Test
    void aReadableRecord_isExtended() throws Exception {
        Path f = dir.resolve("slide.qtrace");
        Files.writeString(f, "{\"sessions\":[{\"session_id\":\"s1\"}]}");
        JsonObject root = QTraceExporter.readExisting(f);
        assertNotNull(root);
        assertEquals(1, root.getAsJsonArray("sessions").size());
        assertEquals(List.of(f), files());
    }

    @Test
    void aRecordCutShort_isSetAside_withItsBytes_andTheUserIsTold() throws Exception {
        Path f = dir.resolve("slide.png.qtrace");
        String cut = "{\"sessions\":[{\"session_id\":\"s1\"},{\"session_";
        Files.writeString(f, cut);
        ActivityLog.resetForTests();

        assertNull(QTraceExporter.readExisting(f));

        assertFalse(Files.exists(f), "the cut file must not stay where the next write would replace it");
        List<Path> left = files();
        assertEquals(1, left.size());
        assertEquals(cut, Files.readString(left.get(0)));
        List<String> said = ActivityLog.lines();
        assertTrue(said.stream().anyMatch(l -> l.contains("slide.png.qtrace") && l.contains(left.get(0).getFileName().toString())), said.toString());
    }

    @Test
    void jsonThatIsNoRecord_isSetAsideToo() throws Exception {
        Path f = dir.resolve("slide.qtrace");
        Files.writeString(f, "{\"something\":\"else\"}");
        assertNull(QTraceExporter.readExisting(f));
        assertFalse(Files.exists(f));
        assertEquals(1, files().size());
    }
}
