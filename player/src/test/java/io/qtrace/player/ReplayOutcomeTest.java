package io.qtrace.player;

import io.qtrace.Outcome;
import io.qtrace.Outcome.Kind;
import io.qtrace.player.MiniPlayerStatus.Phase;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReplayOutcomeTest {

    private static MiniPlayerStatus status(Phase p, String error, int step, int images, int applied, int failed, int skipped) {
        return new MiniPlayerStatus(p, "slide", 12, step, null, 1, images, error, applied, failed, skipped, 0);
    }

    @Test
    void onlyAnEndIsAnnounced() {
        for (Phase p : new Phase[] {Phase.EMPTY, Phase.LOADING, Phase.READY, Phase.RUNNING, Phase.PAUSED})
            assertNull(ReplayOutcome.of(status(p, null, 3, 1, 3, 0, 0)), p.name());
    }

    @Test
    void everyStepAppliedIsDone() {
        Outcome o = ReplayOutcome.of(status(Phase.DONE, null, 12, 1, 12, 0, 0));
        assertEquals(Kind.DONE, o.kind());
        assertTrue(o.detail().contains("12"), o.detail());
    }

    @Test
    void stepsTheUserUncheckedAreNotAFailure() {
        assertEquals(Kind.DONE, ReplayOutcome.of(status(Phase.DONE, null, 12, 1, 9, 0, 3)).kind());
    }

    @Test
    void aFailedStepIsNeverAnnouncedAsDone() {
        assertEquals(Kind.PARTIAL, ReplayOutcome.of(status(Phase.DONE, null, 12, 2, 23, 1, 0)).kind());
        assertEquals(Kind.FAILED, ReplayOutcome.of(status(Phase.DONE, null, 12, 1, 0, 1, 0)).kind());
    }

    @Test
    void aStopSaysWhereAndWhy() {
        Outcome o = ReplayOutcome.of(status(Phase.FAILED, "No such classifier", 7, 1, 6, 1, 0));
        assertEquals(Kind.FAILED, o.kind());
        assertTrue(o.title().contains("7") && o.title().contains("12"), o.title());
        assertTrue(o.detail().endsWith("No such classifier"), o.detail());
    }
}
