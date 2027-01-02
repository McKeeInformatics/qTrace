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

    /** What qtrace.ca holds of an upload that stopped before its end: the certificate, and no session. */
    @Test
    void anUnfinishedUploadIsSaidRatherThanAMissingRecord() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            x.sendResponseHeaders(x.getRequestURI().getPath().endsWith("/qtcert") ? 200 : 404, -1);
            x.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> QTraceReplayEngine.openEncrypted(base, "qtc_X", null, new byte[0], null))
                .hasMessage(RecordSource.UNFINISHED_UPLOAD);
        } finally {
            server.stop(0);
        }
    }
}
