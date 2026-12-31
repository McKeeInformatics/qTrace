package io.qtrace;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** QuPath's own step when an image opens is not the analyst's work: no "wasn't stamped" for it. */
class FirstOpenStepTest {

    @Test
    void theImageTypeQuPathSetsRightAfterOpening() {
        assertTrue(FirstOpenStep.is("Set image type", false, 400));
        assertTrue(FirstOpenStep.is("Set image type", false, 25_000), "QuPath's 'Prompt' dialog answered");
    }

    @Test
    void anImageTypeTheAnalystChangesIsWork() {
        assertFalse(FirstOpenStep.is("Set image type", true, 400), "after other work of the session");
        assertFalse(FirstOpenStep.is("Set image type", false, 120_000), "long after opening");
    }

    @Test
    void anyOtherStepIsWork() {
        assertFalse(FirstOpenStep.is("Cell detection", false, 100));
        assertFalse(FirstOpenStep.is(null, false, 100));
    }
}
