package io.qtrace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * How many objects a trained object classifier learned from. QuPath does not write it in the classifier file; its
 * "Train object classifier" dialog says it in its log at every training ("Random trees classifier trained with 318
 * samples and 12 features (40 ms)"). qTrace reads that line, and gives the count to the classifier saved next.
 */
class ObjectClassifierTrainingTest {

    private static final String TRAINED = "{} classifier trained with {} samples and {} features ({} ms)";
    private static final String IMAGES = "Creating training data from {} images";

    @BeforeEach
    void reset() { ObjectClassifierTraining.clear(); }

    private static JsonObject trainedContent(int nMeasurements, String... preprocessing) {
        JsonObject c = new JsonObject();
        c.addProperty("kind", "trained");
        JsonArray m = new JsonArray();
        for (int i = 0; i < nMeasurements; i++) m.add("Cell: M" + i + " mean");
        c.add("measurements", m);
        JsonArray p = new JsonArray();
        for (String s : preprocessing) p.add(s);
        c.add("preprocessing", p);
        return c;
    }

    private static JsonObject record(JsonObject content) {
        JsonObject rec = new JsonObject();
        rec.addProperty("name", "RF-Ki67");
        rec.add("content", content);
        return rec;
    }

    @Test
    void theDialogsLogLine_givesSamplesFeaturesAndModel() {
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 318, 12, 40L});

        JsonObject t = ObjectClassifierTraining.take(record(trainedContent(12)));

        assertNotNull(t);
        assertEquals(318, t.get("samples").getAsInt());
        assertEquals(12, t.get("features").getAsInt());
        assertEquals("Random trees", t.get("model").getAsString());
        assertFalse(t.has("images"), "the dialog said nothing about other images: nothing guessed");
    }

    @Test
    void trainingOnSeveralImages_saysHowMany() {
        ObjectClassifierTraining.onLog(IMAGES, new Object[] {3});
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 900, 4, 10L});

        JsonObject t = ObjectClassifierTraining.take(record(trainedContent(4)));

        assertEquals(3, t.get("images").getAsInt());
    }

    @Test
    void theLastTraining_isTheOneSaved() {
        // the dialog trains again at every change of its settings: what Save writes is the last one
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 100, 12, 10L});
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 318, 12, 12L});

        assertEquals(318, ObjectClassifierTraining.take(record(trainedContent(12))).get("samples").getAsInt());
    }

    @Test
    void aTraining_goesToOneSaveOnly() {
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 318, 12, 12L});
        ObjectClassifierTraining.take(record(trainedContent(12)));

        assertNull(ObjectClassifierTraining.take(record(trainedContent(12))),
            "a classifier saved later without a new training (by a script, say) is not given the old count");
    }

    @Test
    void featureCountThatDoesNotMatch_isNotGiven() {
        // a classifier saved by a script on 5 measurements while the dialog had trained on 12: not the same classifier
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 318, 12, 12L});

        assertNull(ObjectClassifierTraining.take(record(trainedContent(5))));
    }

    @Test
    void reducedFeatures_cannotBeCompared_soTheCountIsKept() {
        // PCA (feature reduction) trains on fewer features than measurements
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 318, 3, 12L});

        assertEquals(318, ObjectClassifierTraining.take(record(trainedContent(12, "normalization", "pca"))).get("samples").getAsInt());
    }

    @Test
    void thresholdClassifier_isNeverGivenATrainingCount() {
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees", 318, 12, 12L});
        JsonObject threshold = new JsonObject();
        threshold.addProperty("kind", "threshold");

        assertNull(ObjectClassifierTraining.take(record(threshold)));
    }

    @Test
    void otherLogLines_areIgnored() {
        ObjectClassifierTraining.onLog("Classifier saved to project as {}", new Object[] {"RF-Ki67"});
        ObjectClassifierTraining.onLog(TRAINED, new Object[] {"Random trees"});   // malformed

        assertNull(ObjectClassifierTraining.take(record(trainedContent(12))));
    }
}
