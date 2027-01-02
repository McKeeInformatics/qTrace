package io.qtrace;

import io.qtrace.Outcome.Kind;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UploadOutcomeTest {

    @Test
    void anAddressMeansTheRecordWasSent() {
        Outcome o = UploadOutcome.of("slide.qtrace", "https://www.qtrace.ca/bundle/qtb_1");
        assertEquals(Kind.DONE, o.kind());
        assertEquals("slide.qtrace", o.detail());
    }

    @Test
    void aRefusalIsAFailureWithItsReasonAlone() {
        Outcome o = UploadOutcome.of("slide.qtrace", "ERROR:Not signed in");
        assertEquals(Kind.FAILED, o.kind());
        assertEquals("slide.qtrace\nNot signed in", o.detail());
    }

    @Test
    void noAnswerIsAFailureToo() {
        assertEquals(Kind.FAILED, UploadOutcome.of("slide.qtrace", null).kind());
    }

    @Test
    void whatTheUserCancelledIsNotAnnounced() {
        assertNull(UploadOutcome.of("slide.qtrace", "ERROR:Upload cancelled. Nothing was sent."));
    }
}
