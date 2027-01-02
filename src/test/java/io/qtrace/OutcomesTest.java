package io.qtrace;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OutcomesTest {

    @AfterEach
    void clean() { Outcomes.clear(); }

    @Test
    void withoutAModuleNothingHappens() {
        assertDoesNotThrow(() -> Outcomes.report(Outcome.done("Stamp", "Image stamped", "a.svs")));
    }

    @Test
    void aFailingListenerNeitherStopsTheOperationNorTheOthers() {
        List<Outcome> seen = new ArrayList<>();
        Outcomes.register("core", o -> { throw new IllegalStateException("window gone"); });
        Outcomes.register("welcome", seen::add);   // FREE modules: always entitled, whatever this machine is served
        Outcome o = Outcome.failed("Zip", "The zip could not be written", "disk full");
        assertDoesNotThrow(() -> Outcomes.report(o));
        assertEquals(List.of(o), seen);
    }

    @Test
    void aModuleRegisteredTwiceIsToldOnce() {
        List<String> seen = new ArrayList<>();
        Outcomes.register("core", o -> seen.add("old"));
        Outcomes.register("core", o -> seen.add("new"));
        Outcomes.report(Outcome.done("Stamp", "Image stamped", null));
        assertEquals(List.of("new"), seen);
    }

    @Test
    void aMissingDetailIsEmptyNotNull() {
        assertEquals("", Outcome.done("Stamp", "Image stamped", null).detail());
    }
}
