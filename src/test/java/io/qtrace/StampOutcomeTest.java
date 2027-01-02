package io.qtrace;

import io.qtrace.Outcome.Kind;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class StampOutcomeTest {

    @Test
    void aBasicStampNeedsNoCertificateToBeDone() {
        Outcome o = StampOutcome.written("slide.svs", null, false, false, null, null);
        assertEquals(Kind.DONE, o.kind());
        assertEquals("slide.svs", o.detail());
    }

    @Test
    void aRecordThatWasNotWrittenIsAFailureWithItsReason() {
        Outcome o = StampOutcome.written("slide.svs", "Disk full", true, false, null, null);
        assertEquals(Kind.FAILED, o.kind());
        assertEquals("slide.svs\nDisk full", o.detail());
    }

    @Test
    void aCertifiedStampWithoutItsCertificateIsNeverAnnouncedAsDone() {
        assertEquals(Kind.PARTIAL, StampOutcome.written("s", null, true, false, "no key", null).kind());
        assertEquals(Kind.PARTIAL, StampOutcome.written("s", null, true, false, null, null).kind());
        assertEquals(Kind.DONE, StampOutcome.written("s", null, true, true, null, null).kind());
    }

    @Test
    void aRecordLeftInClearIsPartial() {
        assertEquals(Kind.PARTIAL, StampOutcome.written("s", null, true, true, null, "no recipient").kind());
    }

    @Test
    void aBatchSaysHowManyWereStamped() {
        assertEquals(Kind.DONE, StampOutcome.batch(20, 20, "x.groovy").kind());
        Outcome some = StampOutcome.batch(18, 20, "x.groovy");
        assertEquals(Kind.PARTIAL, some.kind());
        assertTrue(some.title().contains("18") && some.title().contains("20"), some.title());
        assertEquals(Kind.FAILED, StampOutcome.batch(0, 20, "x.groovy").kind());
    }

    @Test
    void everyTextExistsInBothLanguages() throws Exception {
        for (String file : new String[] {"messages", "messages_fr"}) {
            Properties p = new Properties();
            try (var in = new InputStreamReader(getClass().getResourceAsStream("i18n/" + file + ".properties"), StandardCharsets.UTF_8)) {
                p.load(in);
            }
            for (String k : new String[] {"stamp.done", "stamp.failed", "stamp.noCertificate", "stamp.notEncrypted",
                    "stamp.nothing", "stamp.batch", "stamp.why.noSteps", "stamp.why.changed",
                    "replay.done", "replay.partial", "replay.failed", "replay.stopped", "replay.notOpened",
                    "replay.why.step", "replay.count", "replay.count.images", "replay.count.failed",
                    "zip.done", "zip.partial", "zip.failed", "zip.missing", "zip.why.noRecord",
                    "close", "why.denied", "why.notFound",
                    "upload.done", "upload.failed", "upload.why.noAnswer", "upload.why.nothing", "upload.why.noChain", "import.done", "import.partial", "import.failed", "import.count",
                    "report.done", "report.failed", "report.saved", "report.notSaved", "report.why.digest", "report.why.noAnswer", "reset.done", "reset.failed", "csv.done", "csv.failed", "csv.rows"})
                assertNotNull(p.getProperty("outcome." + k), file + ": outcome." + k);
        }
    }
}
