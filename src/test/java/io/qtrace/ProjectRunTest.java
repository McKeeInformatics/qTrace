package io.qtrace;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.script.ScriptException;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import qupath.lib.images.ImageData;
import qupath.lib.plugins.workflow.DefaultScriptableWorkflowStep;
import qupath.lib.plugins.workflow.WorkflowStep;
import qupath.lib.scripting.ScriptParameters;
import qupath.lib.scripting.languages.ExecutableLanguage;
import qupath.lib.scripting.languages.ScriptLanguage;

/**
 * "Run for project" from QuPath's Script Editor: each image of the run gets, in its own history, the step
 * a simple Run puts there ("Script: name", the whole script) with the run's facts; when the image is opened
 * that step and what the script did are this session's work, a failure stays a failure.
 */
class ProjectRunTest {

    static final String SCRIPT = "createFullImageAnnotation(true)\nrunPlugin('x', '{}')";

    /** A language that adds what the script's commands would add to the image's history, or fails. */
    static final class FakeGroovy extends ScriptLanguage implements ExecutableLanguage {
        final boolean fail;
        final List<ImageData<?>> ran = new ArrayList<>();
        FakeGroovy(boolean fail) { super("Groovy", List.of(".groovy")); this.fail = fail; }
        @Override public Object execute(ScriptParameters params) throws ScriptException {
            ImageData<?> data = params.getImageData();
            ran.add(data);
            data.getHistoryWorkflow().addStep(new DefaultScriptableWorkflowStep("Cell detection", "runPlugin('x', '{}')"));
            if (fail) throw new ScriptException("harness failure");
            return "done";
        }
    }

    private static ImageData<BufferedImage> image() { return new ImageData<>(null); }

    private static ScriptParameters params(ImageData<BufferedImage> data, int index, int size) {
        return ScriptParameters.builder().setScript(SCRIPT).setImageData(data).setBatchIndex(index).setBatchSize(size).build();
    }

    private static ProjectRun run() {
        return new ProjectRun("run-1", "batch_cells.groovy", "study", true);
    }

    @Test
    void eachImageGetsTheScriptStepBeforeWhatTheScriptDid() throws Exception {
        var data = image();
        var lang = new ProjectRunLanguage(new FakeGroovy(false), run());
        assertEquals("done", lang.execute(params(data, 1, 3)));

        List<WorkflowStep> steps = data.getHistoryWorkflow().getSteps();
        assertEquals(List.of("Script: batch_cells.groovy", "Cell detection"), steps.stream().map(WorkflowStep::getName).toList());
        assertEquals(SCRIPT, ((DefaultScriptableWorkflowStep) steps.get(0)).getScript());
        ProjectRun.Marker m = ProjectRun.Marker.of(steps.get(0)).orElseThrow();
        assertEquals("run-1", m.runId());
        assertEquals(ProjectRun.Status.OK, m.status());
        assertEquals(1, m.steps(), "the steps the script added after the marker");
        assertEquals(2, m.position(), "1-based place in the run");
        assertEquals(3, m.size());
        assertEquals("study", m.project());
        assertNull(m.error());
        assertFalse(m.finished().isBefore(m.started()));
    }

    @Test
    void aFailedImageIsMarkedFailedAndQuPathStillSeesTheError() {
        var data = image();
        var run = run();
        var lang = new ProjectRunLanguage(new FakeGroovy(true), run);
        ScriptException thrown = assertThrows(ScriptException.class, () -> lang.execute(params(data, 0, 3)));
        assertTrue(thrown.getMessage().contains("harness failure"));

        ProjectRun.Marker m = ProjectRun.Marker.of(data.getHistoryWorkflow().getSteps().get(0)).orElseThrow();
        assertEquals(ProjectRun.Status.FAILED, m.status());
        assertTrue(m.error().contains("harness failure"));
        assertEquals(1, m.steps(), "what ran before the failure stays the run's");
        assertEquals(1, run.results().size());
        assertEquals(ProjectRun.Status.FAILED, run.results().get(0).status());
    }

    @Test
    void theRunRemembersEveryImageInOrder() throws Exception {
        var run = run();
        var lang = new ProjectRunLanguage(new FakeGroovy(false), run);
        lang.execute(params(image(), 0, 2));
        lang.execute(params(image(), 1, 2));
        assertEquals(2, run.results().size());
        assertTrue(run.results().stream().allMatch(r -> r.status() == ProjectRun.Status.OK));
    }

    @Test
    void theWrapperLooksLikeTheLanguageItWraps() {
        var lang = new ProjectRunLanguage(new FakeGroovy(false), run());
        assertEquals("Groovy", lang.getName());
        assertEquals(java.util.Set.of(".groovy"), lang.getExtensions());
    }

    @Test
    void aStepQuPathOrTheUserAddedIsNoMarker() {
        assertTrue(ProjectRun.Marker.of(new DefaultScriptableWorkflowStep("Script: x.groovy", "print 1")).isEmpty(),
            "a simple Run's step carries no run");
        assertTrue(ProjectRun.Marker.of(new DefaultScriptableWorkflowStep("Cell detection", Map.of("a", "b"), "x")).isEmpty());
    }

    // ── When the image is opened ──────────────────────────────────────────────

    private static ImageData<BufferedImage> imageAfterRun(boolean fail) throws Exception {
        var data = image();
        data.getHistoryWorkflow().addStep(new DefaultScriptableWorkflowStep("Old step", "print 'old'"));
        var lang = new ProjectRunLanguage(new FakeGroovy(fail), run());
        try { lang.execute(params(data, 0, 3)); } catch (ScriptException ignored) {}
        return data;
    }

    @Test
    void openedAfterTheRunItsStepsAreThisSessionsWork() throws Exception {
        var logger = new ActionLogger(null, null);
        logger.attach(imageAfterRun(false));
        List<JsonObject> steps = logger.getCapturedSteps();
        assertEquals(3, steps.size());
        assertTrue(steps.get(0).has("pre_tracking"), "older history stays inherited");
        assertFalse(steps.get(1).has("pre_tracking"));
        assertFalse(steps.get(2).has("pre_tracking"));
        assertEquals(1, logger.getPreExistingStepCount());
        assertTrue(logger.hasNewSteps(), "work to stamp");

        JsonObject script = steps.get(1);
        assertEquals("Script: batch_cells.groovy", script.get("command").getAsString());
        assertEquals(SCRIPT, script.get("script_fragment").getAsString());
        JsonObject batch = script.getAsJsonObject("batch");
        assertEquals("run-1", batch.get("run_id").getAsString());
        assertEquals(1, batch.get("position").getAsInt());
        assertEquals(3, batch.get("size").getAsInt());
        assertEquals("study", batch.get("project").getAsString());
        assertTrue(script.has("duration_ms"));
        Instant at = Instant.parse(script.get("timestamp").getAsString());
        assertTrue(at.isBefore(Instant.now().plusSeconds(1)));
        assertFalse(script.has("status"), "a step that ran is not flagged");
        assertEquals("run-1", steps.get(2).getAsJsonObject("batch").get("run_id").getAsString(),
            "what the script did belongs to the run too");
        assertFalse(script.getAsJsonObject("parameters").has("qtrace_run"), "the run's facts are said once, in batch");
    }

    @Test
    void aFailureIsAFailureInTheTrace() throws Exception {
        var logger = new ActionLogger(null, null);
        logger.attach(imageAfterRun(true));
        JsonObject script = logger.getCapturedSteps().get(1);
        assertEquals("failed", script.get("status").getAsString());
        assertTrue(script.get("error").getAsString().contains("harness failure"));
    }

    @Test
    void aRunAnEarlierSessionRecordedIsInheritedHistory() throws Exception {
        var logger = new ActionLogger(null, null);
        logger.attach(imageAfterRun(false));
        JsonObject root = new JsonObject();
        JsonArray sessions = new JsonArray();
        JsonObject session = new JsonObject();
        JsonArray recorded = new JsonArray();
        for (JsonObject s : logger.getCapturedSteps()) recorded.add(s.deepCopy());
        session.add("steps", recorded);
        sessions.add(session);
        root.add("sessions", sessions);

        logger.attach(imageAfterRun(false));
        logger.inheritRecordedRuns(root);
        assertTrue(logger.getCapturedSteps().stream().allMatch(s -> s.has("pre_tracking")));
        assertEquals(3, logger.getPreExistingStepCount());
        assertFalse(logger.hasNewSteps());
    }

    @Test
    void aRunNoSessionRecordedStaysNew() throws Exception {
        var logger = new ActionLogger(null, null);
        logger.attach(imageAfterRun(false));
        logger.inheritRecordedRuns(new JsonObject());
        assertTrue(logger.hasNewSteps());
    }

    // ── Stamp each image ─────────────────────────────────────────────────────

    @Test
    void onlyAnImageThatRanWithoutErrorIsStamped() {
        assertNull(ProjectRun.whyNotStamped(ProjectRun.Status.OK, true));
        assertEquals("the script failed on it", ProjectRun.whyNotStamped(ProjectRun.Status.FAILED, true));
        assertEquals("nothing was recorded on it", ProjectRun.whyNotStamped(ProjectRun.Status.OK, false));
    }

    @Test
    void theStampIsOfferedForTwoImagesOrMoreThatAreSaved() {
        assertTrue(ProjectRun.offersStamp(2, true));
        assertFalse(ProjectRun.offersStamp(1, true), "one image: the user stamps it as usual");
        assertFalse(ProjectRun.offersStamp(5, false), "Run for project (without saving) leaves nothing to stamp");
    }

    @Test
    void theOpenImagesUnsavedChangesAreNamedBeforeTheStampsAndSavedOnlyWhenTheRunLeftItOut() {
        // nothing unsaved: nothing to say, nothing to save
        assertEquals(ProjectRun.OpenChanges.NONE, ProjectRun.openChanges(false, false));
        assertEquals(ProjectRun.OpenChanges.NONE, ProjectRun.openChanges(false, true));
        assertNull(ProjectRun.OpenChanges.NONE.notice("slide4.png"));
        // left out of the run: its changes are the user's, QuPath asks when the stamps move away, or qTrace saves them
        var out = ProjectRun.openChanges(true, false);
        assertEquals(ProjectRun.OpenChanges.SAVE_OFFERED, out);
        assertTrue(out.offersSave());
        assertTrue(out.notice("slide4.png").contains("slide4.png"));
        assertTrue(out.notice("slide4.png").contains("unsaved changes"));
        assertTrue(out.notice("slide4.png").contains("Save changes"), "it names QuPath's question");
        // in the run: QuPath read it from disk and ignored them; saving that stale copy would overwrite the run
        var in = ProjectRun.openChanges(true, true);
        assertEquals(ProjectRun.OpenChanges.DROPPED, in);
        assertFalse(in.offersSave());
        assertTrue(in.notice("slide1.png").contains("slide1.png"));
        assertTrue(in.notice("slide1.png").contains("unsaved changes"));
    }
}
