package io.qtrace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** A file qTrace keeps (a .qtrace, the config) is replaced whole or not at all, and an unreadable one is never lost. */
class AtomicFilesTest {

    @TempDir Path dir;

    private List<String> names() throws Exception {
        try (Stream<Path> s = Files.list(dir)) { return s.map(p -> p.getFileName().toString()).sorted().toList(); }
    }

    @Test
    void writesANewFile_andLeavesNoTemporaryFileBehind() throws Exception {
        Path f = dir.resolve("slide.qtrace");
        AtomicFiles.writeString(f, "{\"sessions\":[]}");
        assertEquals("{\"sessions\":[]}", Files.readString(f));
        assertEquals(List.of("slide.qtrace"), names());
    }

    @Test
    void replacesAnExistingFile() throws Exception {
        Path f = dir.resolve("slide.qtrace");
        Files.writeString(f, "old");
        AtomicFiles.writeString(f, "new");
        assertEquals("new", Files.readString(f));
        assertEquals(List.of("slide.qtrace"), names());
    }

    @Test
    void createsTheFoldersItNeeds() throws Exception {
        Path f = dir.resolve("a/b/config.json");
        AtomicFiles.writeString(f, "{}");
        assertEquals("{}", Files.readString(f));
    }

    @Test
    void keepsThePermissionsOfTheFileItReplaces() throws Exception {
        assumeTrue(dir.getFileSystem().supportedFileAttributeViews().contains("posix"));
        Path f = dir.resolve("shared.qtrace");
        Files.writeString(f, "old");
        Set<PosixFilePermission> groupReadable = PosixFilePermissions.fromString("rw-rw-r--");
        Files.setPosixFilePermissions(f, groupReadable);
        AtomicFiles.writeString(f, "new");
        assertEquals(groupReadable, Files.getPosixFilePermissions(f));
    }

    @Test
    void aFailedWriteLeavesTheOldFileWhole() throws Exception {
        Path f = dir.resolve("slide.qtrace");
        Files.writeString(f, "the history");
        // The target is a folder now: the move fails, as a full disk or a lost share would
        Path blocked = dir.resolve("blocked");
        Files.createDirectories(blocked.resolve("child"));
        try { AtomicFiles.writeString(blocked, "x"); } catch (Exception expected) { }
        assertEquals("the history", Files.readString(f));
        assertFalse(names().stream().anyMatch(n -> n.endsWith(".tmp")), names().toString());
    }

    @Test
    void setAside_keepsTheBytesUnderANameNoReaderTakesForARecord() throws Exception {
        Path f = dir.resolve("slide.png.qtrace");
        Files.writeString(f, "{\"sessions\":[{\"cut");
        Path kept = AtomicFiles.setAside(f);
        assertFalse(Files.exists(f));
        assertEquals("{\"sessions\":[{\"cut", Files.readString(kept));
        assertTrue(kept.getFileName().toString().startsWith("slide.png.qtrace.unreadable-"), kept.toString());
        assertFalse(kept.getFileName().toString().endsWith(".qtrace"));
    }

    @Test
    void setAside_twiceInTheSameSecond_keepsBoth() throws Exception {
        Path f = dir.resolve("slide.qtrace");
        Files.writeString(f, "one");
        Path first = AtomicFiles.setAside(f);
        Files.writeString(f, "two");
        Path second = AtomicFiles.setAside(f);
        assertNotEquals(first, second);
        assertEquals("one", Files.readString(first));
        assertEquals("two", Files.readString(second));
    }
}
