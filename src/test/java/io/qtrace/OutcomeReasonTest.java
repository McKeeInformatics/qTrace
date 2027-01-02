package io.qtrace;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Java's file errors say only a path: the message has to say what is wrong with it. */
class OutcomeReasonTest {

    @Test
    void aProtectedFolderIsNamedNotItsTemporaryFile() {
        String folder = Path.of("data", "trace").toString();
        String why = Outcome.reason(new AccessDeniedException(Path.of("data", "trace", ".a.qtrace.1f.tmp").toString()));
        assertEquals(QTraceI18n.f("outcome.why.denied", folder), why);
        assertTrue(why.contains(folder) && !why.contains(".tmp"), why);
    }

    @Test
    void aMissingFileIsSaidMissing() {
        assertEquals(QTraceI18n.f("outcome.why.notFound", "a.qtrace"), Outcome.reason(new NoSuchFileException("a.qtrace")));
    }

    @Test
    void theRealCauseIsFoundUnderItsWrappers() {
        assertEquals("No space left", Outcome.reason(new RuntimeException(new UncheckedIOException(new IOException("No space left")))));
        assertEquals("NullPointerException", Outcome.reason(new NullPointerException()));
    }
}
