package io.qtrace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Every change of an image's display is recorded, whatever made it (Brightness & contrast,
 * the 1-9 keys, a script, Auto), and a slider drag is one change, not hundreds.
 */
class DisplayCaptureTest {

    private final List<DisplaySettingsRecord> records = new ArrayList<>();
    private DisplayCapture capture;

    private static DisplaySettingsRecord shown(float cd3Max, boolean foxp3, double gamma, int second) {
        return new DisplaySettingsRecord(List.of(
                new DisplaySettingsRecord.ChannelSetting("CD3", 0x00FF00, 0f, cd3Max, true),
                new DisplaySettingsRecord.ChannelSetting("FoxP3", 0xFF0000, 0f, 3000f, foxp3)),
            gamma, false, false, Instant.parse("2026-12-09T10:00:00Z").plusSeconds(second));
    }

    @BeforeEach
    void openImage() {
        capture = new DisplayCapture(records);
        capture.baseline(shown(3000f, true, 1.0, 0));
    }

    @Test
    void aChangeIsRecorded() {
        assertEquals(DisplayCapture.Result.ADDED, capture.changed(shown(1400f, true, 1.0, 10)));
        assertEquals(1, records.size());
        assertEquals(1400f, records.get(0).channels.get(0).maxDisplay());
    }

    @Test
    void whatTheImageShowsWhenOpenedIsNotAChange() {
        assertEquals(DisplayCapture.Result.NONE, capture.changed(shown(3000f, true, 1.0, 10)));
        assertEquals(0, records.size());
    }

    @Test
    void aSliderDragIsOneChangeKeepingItsLastPosition() {
        capture.changed(shown(2800f, true, 1.0, 10));
        assertEquals(DisplayCapture.Result.UPDATED, capture.changed(shown(2000f, true, 1.0, 11)));
        assertEquals(DisplayCapture.Result.UPDATED, capture.changed(shown(1400f, true, 1.0, 12)));
        assertEquals(1, records.size());
        assertEquals(1400f, records.get(0).channels.get(0).maxDisplay());
    }

    @Test
    void aPauseOfMoreThanTheBurstStartsANewChange() {
        capture.changed(shown(1400f, true, 1.0, 10));
        assertEquals(DisplayCapture.Result.ADDED, capture.changed(shown(1400f, false, 1.0, 20)));
        assertEquals(2, records.size());
    }

    @Test
    void draggingBackToWhereItWasRecordsNothing() {
        capture.changed(shown(2000f, true, 1.0, 10));
        assertEquals(DisplayCapture.Result.REMOVED, capture.changed(shown(3000f, true, 1.0, 11)));
        assertEquals(0, records.size());
    }

    @Test
    void theGammaAloneIsAChange() {
        assertEquals(DisplayCapture.Result.ADDED, capture.changed(shown(3000f, true, 0.8, 10)));
    }

    @Test
    void aRecordListEmptiedByAResetStartsAfresh() {
        capture.changed(shown(1400f, true, 1.0, 10));
        records.clear();
        assertEquals(DisplayCapture.Result.ADDED, capture.changed(shown(1300f, true, 1.0, 11)));
        assertEquals(1, records.size());
    }

    @Test
    void aChangeMadeWhileCapturePausedMovesTheReferenceOnly() {
        capture.baseline(shown(1400f, true, 1.0, 10)); // what the logger does while paused
        assertEquals(DisplayCapture.Result.NONE, capture.changed(shown(1400f, true, 1.0, 20)));
        assertSame(0, records.size());
    }

    @Test
    void itKnowsWhatTheImageLastShowed_evenOnceAnotherImageIsInTheViewer() {
        assertEquals(3000f, capture.current().channels.get(0).maxDisplay());
        capture.changed(shown(1400f, true, 1.0, 10));
        assertEquals(1400f, capture.current().channels.get(0).maxDisplay());
        capture.changed(shown(1400f, true, 0.8, 20));
        assertEquals(0.8, capture.current().gamma);
    }
}
