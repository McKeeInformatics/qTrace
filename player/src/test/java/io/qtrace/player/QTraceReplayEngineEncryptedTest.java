package io.qtrace.player;

import io.qtrace.EncryptedRecordException;
import io.qtrace.SealedRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** An encrypted record (age v1) is refused with the sentence to show, not as JSON that does not parse (encrypt.md, E2). */
class QTraceReplayEngineEncryptedTest {

    @TempDir Path dir;

    @Test
    void anEncryptedRecordIsRefusedWithTheSentenceToShow() throws Exception {
        Path f = Files.writeString(dir.resolve("record.qtrace.age"), SealedRecord.AGE_HEADER + "-> X25519 abc\n");
        EncryptedRecordException e = assertThrows(EncryptedRecordException.class, () -> QTraceReplayEngine.downloadQtrace(f.toString()));
        assertTrue(e.getMessage().contains("Encrypt"), e.getMessage());
    }

    @Test
    void aClearRecordIsReadAsBefore() throws Exception {
        Path f = Files.writeString(dir.resolve("slide.qtrace"), "{\"sessions\":[]}");
        assertEquals("{\"sessions\":[]}", QTraceReplayEngine.downloadQtrace(f.toString()));
    }
}
