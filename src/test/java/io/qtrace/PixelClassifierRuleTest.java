package io.qtrace;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A thresholder (Classify > Pixel classification > Create thresholder) is a pixel classifier whose whole rule is a
 * channel, a smoothing and a value. The record must keep the value: a Materials & Methods that says "a fibronectin
 * threshold was applied" without the number cannot be reproduced.
 *
 * The file is a real one, written by QuPath 0.7.0's own classes the way its thresholder dialog builds it
 * (buildImageDataOp(channel) + sequential(gaussianBlur(sigma), threshold(value)) + createClassifier).
 */
class PixelClassifierRuleTest {

    private static String resource(String name) throws IOException {
        try (InputStream in = PixelClassifierRuleTest.class.getResourceAsStream(name)) {
            assertNotNull(in, name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void thresholder_keepsItsValueChannelSmoothingAndClasses() throws IOException {
        JsonObject t = PixelClassifierRule.threshold(resource("thresholder-qupath-0.7.0.json"));

        assertNotNull(t);
        assertEquals("constant", t.get("method").getAsString());
        assertEquals(1, t.getAsJsonArray("values").size());
        assertEquals(25.5, t.getAsJsonArray("values").get(0).getAsDouble(), 1e-12);
        assertEquals("TRITC", t.get("channel").getAsString());
        JsonObject pre = t.getAsJsonObject("prefilter");
        assertEquals("gaussian", pre.get("op").getAsString());
        assertEquals(2.0, pre.get("sigma").getAsDouble(), 1e-12);
        assertFalse(t.has("below"), "below the threshold: no class (QuPath writes an empty label)");
        assertEquals("Stroma", t.get("above").getAsString());
    }

    @Test
    void thresholder_classesComeFromItsClassificationLabels() throws IOException {
        var classes = PixelClassifierRule.classes(resource("thresholder-qupath-0.7.0.json"));

        assertEquals(1, classes.size());
        assertEquals("Stroma", classes.get(0).getAsString());
    }

    @Test
    void capture_namesAThresholderAndKeepsItsClasses() throws IOException {
        // before: type "Unknown" and no classes, the thresholder has neither a model nor outputChannels
        var meta = ActionLogger.parseClassifierMeta(resource("thresholder-qupath-0.7.0.json"));

        assertEquals("Threshold", meta.type());
        assertEquals("Stroma", meta.classes().get(0).getAsString());
        assertEquals("TRITC", meta.channels().get(0).getAsString());
        assertEquals(2.0, meta.scales().get(0).getAsDouble(), 1e-12);
    }

    @Test
    void thresholdWithoutSmoothing_hasNoPrefilter() {
        String json = """
            {"metadata": {"classificationLabels": {"0": {"name": "Negative"}, "1": {"name": "Positive"}}},
             "op": {"type": "data.op.channels", "colorTransforms": [{"channelName": "DAPI"}],
                    "op": {"type": "op.core.sequential", "ops": [{"type": "op.threshold.constant", "thresholds": [12.0]}]}}}
            """;

        JsonObject t = PixelClassifierRule.threshold(json);

        assertNotNull(t);
        assertFalse(t.has("prefilter"));
        assertEquals("Negative", t.get("below").getAsString());
        assertEquals("Positive", t.get("above").getAsString());
    }

    @Test
    void severalThresholds_keepEveryValueAndClassInOrder() {
        String json = """
            {"metadata": {"classificationLabels": {"0": {"name": "Low"}, "1": {"name": "Mid"}, "2": {"name": "High"}}},
             "op": {"type": "data.op.channels", "colorTransforms": [{"channelName": "Ki67"}],
                    "op": {"type": "op.core.sequential", "ops": [{"type": "op.threshold.constant", "thresholds": [10.0, 50.0]}]}}}
            """;

        JsonObject t = PixelClassifierRule.threshold(json);

        assertEquals(2, t.getAsJsonArray("values").size());
        assertEquals(3, t.getAsJsonArray("labels").size());
        assertEquals("High", t.getAsJsonArray("labels").get(2).getAsString());
    }

    @Test
    void trainedClassifier_hasNoThreshold() {
        String json = """
            {"pixel_classifier_type": "OpenCVPixelClassifier",
             "op": {"type": "data.op.channels", "colorTransforms": [{"channelName": "DAPI"}],
                    "op": {"type": "op.core.sequential", "ops": [
                      {"type": "op.filters.multiscale", "features": ["GAUSSIAN"], "sigmaX": 1.0, "sigmaY": 1.0},
                      {"type": "op.ml.opencv-statmodel", "model": {"class": "ANN_MLP"}}]}}}
            """;

        assertNull(PixelClassifierRule.threshold(json));
    }

    @Test
    void unreadableFile_givesNoThreshold() {
        assertNull(PixelClassifierRule.threshold("not json"));
        assertNull(PixelClassifierRule.threshold(null));
        assertTrue(PixelClassifierRule.classes("not json").isEmpty());
    }
}
