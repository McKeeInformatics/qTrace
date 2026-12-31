package io.qtrace;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import qupath.lib.images.ImageData;
import qupath.lib.plugins.workflow.DefaultScriptableWorkflowStep;

/**
 * Settings › Autosave › "Start recording automatically when QuPath opens": on (the default),
 * capture runs from the start; off, qTrace opens paused - a declared pause, exactly like one
 * made by hand, until the record button resumes it.
 */
class StartupRecordingTest {

    private static void command(ImageData<BufferedImage> data, String name) {
        data.getHistoryWorkflow().addStep(new DefaultScriptableWorkflowStep(name, "print '" + name + "'"));
    }

    @Test
    void onByDefault_captureRunsFromTheStart() {
        ActionLogger logger = new ActionLogger(null, null);
        logger.applyStartupSetting(true);
        assertFalse(logger.isCapturePaused());

        ImageData<BufferedImage> data = new ImageData<>(null);
        logger.attach(data);
        command(data, "Cell detection");
        assertEquals(1, logger.getCapturedSteps().size());
        assertEquals(0, logger.getPauseCount());
    }

    @Test
    void off_qTraceOpensPaused_andTheFirstImagesSessionDeclaresThePause() {
        ActionLogger logger = new ActionLogger(null, null);
        logger.applyStartupSetting(false);
        assertTrue(logger.isCapturePaused(), "paused before any image is open");

        ImageData<BufferedImage> data = new ImageData<>(null);
        logger.attach(data);
        assertTrue(logger.isCapturePaused(), "the first image opens paused");
        command(data, "Cell detection");
        assertTrue(logger.getCapturedSteps().isEmpty(), "nothing is recorded while paused");
        assertEquals(1, logger.getUncapturedCount(), "but it is counted");

        JsonArray pauses = logger.getCapturePauses();
        assertEquals(1, pauses.size(), "the session declares the pause");
        JsonObject p = pauses.get(0).getAsJsonObject();
        assertTrue(p.get("resumed_at").isJsonNull(), "still paused");
        assertEquals("Cell detection", p.getAsJsonArray("uncaptured_commands").get(0).getAsString());
    }

    @Test
    void off_theRecordButtonResumes_likeAPauseMadeByHand() {
        ActionLogger logger = new ActionLogger(null, null);
        logger.applyStartupSetting(false);
        ImageData<BufferedImage> data = new ImageData<>(null);
        logger.attach(data);

        logger.setCapturePaused(false);
        assertFalse(logger.isCapturePaused());
        command(data, "Cell detection");
        assertEquals(1, logger.getCapturedSteps().size());
        assertFalse(logger.getCapturePauses().get(0).getAsJsonObject().get("resumed_at").isJsonNull());
    }

    @Test
    void off_aPauseStillOnGoesOnToTheNextImage() {
        ActionLogger logger = new ActionLogger(null, null);
        logger.applyStartupSetting(false);
        logger.attach(new ImageData<>(null));
        ImageData<BufferedImage> next = new ImageData<>(null);
        logger.attach(next);
        assertTrue(logger.isCapturePaused());
        assertEquals(1, logger.getPauseCount(), "the new session declares its own pause");
    }
}
