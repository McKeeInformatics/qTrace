/*
 * qTrace — QuPath workflow provenance extension
 * Copyright (C) 2026 Romain Tourte
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package io.qtrace;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import qupath.lib.plugins.workflow.DefaultScriptableWorkflowStep;
import qupath.lib.plugins.workflow.Workflow;
import qupath.lib.plugins.workflow.WorkflowStep;
import qupath.lib.projects.ProjectImageEntry;

/**
 * One "Run for project" of QuPath's Script Editor, as qTrace records it.
 * <p>
 * QuPath opens each image of the run from disk, runs the script on it away from the viewer, then saves it;
 * nothing of the script reaches the image's history, only what its commands log themselves. So each image
 * gets, before the script runs, the step a simple Run puts in the open image's history ("Script: name",
 * the whole script), its parameters carrying the run's facts ({@link Marker}); QuPath saves it with the
 * image. When the image is opened, that step and the ones the script added are this session's work
 * ({@link ActionLogger#attach}), to check and stamp. Never written by qTrace's own classes into
 * the .qpdata: a QuPath step, readable without qTrace.
 */
public final class ProjectRun {

    public enum Status { OK, FAILED }

    /** What one image of the run came to. */
    public record Result(ProjectImageEntry<?> entry, String imageName, Status status, String error) {}

    static final String RUN = "qtrace_run", STATUS = "qtrace_status", ERROR = "qtrace_error", STEPS = "qtrace_steps",
        POSITION = "qtrace_position", SIZE = "qtrace_size", PROJECT = "qtrace_project",
        STARTED = "qtrace_started", FINISHED = "qtrace_finished";
    private static final int ERROR_MAX = 500;

    private final String runId;
    private final String scriptName;
    private final String project;
    private final boolean saves;
    private final List<Result> results = Collections.synchronizedList(new ArrayList<>());
    private volatile BatchStampDialog.BatchStamp stamp;

    /**
     * @param scriptName the editor tab's name, as a simple Run names its step
     * @param project    the project's name, or null
     * @param saves      "Run for project" (true) or "Run for project (without saving)"
     */
    public ProjectRun(String runId, String scriptName, String project, boolean saves) {
        this.runId = runId;
        this.scriptName = scriptName == null || scriptName.isBlank() ? "Untitled" : scriptName;
        this.project = project;
        this.saves = saves;
    }

    public String runId()      { return runId; }
    public String scriptName() { return scriptName; }
    public boolean saves()     { return saves; }
    /** What each image the run ends well on is stamped with ("Stamp each image"), or null: none stamped. */
    public BatchStampDialog.BatchStamp stamp() { return stamp; }
    void stampWith(BatchStampDialog.BatchStamp stamp) { this.stamp = stamp; }
    /** The images done so far, in the run's order. */
    public List<Result> results() { synchronized (results) { return List.copyOf(results); } }

    /** The step's name: the one a simple Run gives the script. */
    String stepName() { return "Script: " + scriptName; }

    /** Puts the run's step into {@code workflow} before the script runs on that image; its facts are completed by {@link #finish}. */
    DefaultScriptableWorkflowStep start(Workflow workflow, String script, int index, int size, Instant started) {
        var step = new DefaultScriptableWorkflowStep(stepName(), facts(Status.OK, null, 0, index, size, started, started), script);
        workflow.addStep(step);
        return step;
    }

    /**
     * Once the script has run (or failed) on that image: its step gets the outcome and the number of steps
     * the script added after it, in place. The image's result is remembered for the stamp.
     */
    void finish(Workflow workflow, DefaultScriptableWorkflowStep started, String script, int index, int size,
                Instant startedAt, Instant finishedAt, Throwable failure, ProjectImageEntry<?> entry, String imageName) {
        List<WorkflowStep> steps = new ArrayList<>(workflow.getSteps());
        int at = -1;
        for (int i = steps.size() - 1; i >= 0; i--) if (steps.get(i) == started) { at = i; break; }
        Status status = failure == null ? Status.OK : Status.FAILED;
        String error = failure == null ? null : message(failure);
        if (at >= 0) {
            int added = steps.size() - at - 1;
            steps.set(at, new DefaultScriptableWorkflowStep(stepName(),
                facts(status, error, added, index, size, startedAt, finishedAt), script));
            workflow.clear();
            workflow.addSteps(steps);
        }
        results.add(new Result(entry, imageName, status, error));
    }

    private Map<String, String> facts(Status status, String error, int steps, int index, int size, Instant started, Instant finished) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(RUN, runId);
        if (project != null) m.put(PROJECT, project);
        m.put(POSITION, String.valueOf(index + 1));
        m.put(SIZE, String.valueOf(size));
        m.put(STATUS, status.name().toLowerCase());
        if (error != null) m.put(ERROR, error);
        m.put(STEPS, String.valueOf(steps));
        m.put(STARTED, started.toString());
        m.put(FINISHED, finished.toString());
        return m;
    }

    private static String message(Throwable t) {
        String m = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        return m.length() > ERROR_MAX ? m.substring(0, ERROR_MAX) + "…" : m;
    }

    /** Why a run's image is not stamped by "Stamp each image", or null when it is. */
    public static String whyNotStamped(Status status, boolean recorded) {
        if (status == Status.FAILED) return "the script failed on it";
        if (!recorded) return "nothing was recorded on it";
        return null;
    }

    /** "Stamp each image" is offered as the Player offers it: two images or more, and only when the run saves them. */
    public static boolean offersStamp(int size, boolean saves) {
        return saves && size >= 2;
    }

    /**
     * The image open in the viewer when "Stamp each image" is asked, and what becomes of its unsaved changes:
     * the stamps open each image in turn, and QuPath asks "Save changes?" when they leave it.
     */
    public enum OpenChanges {
        /** Nothing unsaved: the stamps leave it as it is. */
        NONE,
        /** Left out of the run: its changes are the user's own; QuPath asks, unless qTrace is told to save them first. */
        SAVE_OFFERED,
        /** In the run: QuPath read it from disk and ignored its changes; that stale copy is dropped, never saved over the run. */
        DROPPED;

        /** The check box under the question that saves the changes before the stamps begin. */
        public boolean offersSave() { return this == SAVE_OFFERED; }

        /** What the question says about it, or null when there is nothing to say. */
        public String notice(String imageName) {
            return switch (this) {
                case NONE -> null;
                case SAVE_OFFERED -> imageName + " is open with unsaved changes. When qTrace moves to the first image to"
                    + " stamp, QuPath asks \"Save changes?\" - unless they are saved first.";
                case DROPPED -> imageName + " is open with unsaved changes. The run read it from disk and ignored them,"
                    + " as QuPath said; qTrace drops them when it moves to the first image to stamp, so the script's"
                    + " result is kept.";
            };
        }
    }

    /** @param changed the open image has unsaved changes  @param inRun it is one of the run's images */
    public static OpenChanges openChanges(boolean changed, boolean inRun) {
        if (!changed) return OpenChanges.NONE;
        return inRun ? OpenChanges.DROPPED : OpenChanges.SAVE_OFFERED;
    }

    /** A run's step, read back from an image's history. */
    public record Marker(String runId, Status status, String error, int steps, int position, int size,
                         String project, Instant started, Instant finished) {

        /** Empty for any step that is not a run's (a simple Run's, QuPath's own). */
        public static Optional<Marker> of(WorkflowStep step) {
            Map<String, ?> p = step == null ? null : step.getParameterMap();
            if (p == null || !(p.get(RUN) instanceof String id) || id.isBlank()) return Optional.empty();
            try {
                return Optional.of(new Marker(id,
                    "failed".equals(str(p, STATUS)) ? Status.FAILED : Status.OK,
                    str(p, ERROR), integer(p, STEPS), integer(p, POSITION), integer(p, SIZE), str(p, PROJECT),
                    instant(p, STARTED), instant(p, FINISHED)));
            } catch (RuntimeException e) {
                return Optional.empty();   // not readable as ours: QuPath's step, left as it is
            }
        }

        private static String str(Map<String, ?> p, String k) { Object v = p.get(k); return v == null ? null : String.valueOf(v); }
        private static int integer(Map<String, ?> p, String k) { String v = str(p, k); return v == null ? 0 : Integer.parseInt(v); }
        private static Instant instant(Map<String, ?> p, String k) { String v = str(p, k); return v == null ? null : Instant.parse(v); }

        /** Whether a step parameter is one of the run's facts (said once, in the step's {@code batch}). */
        static boolean isFact(String key) { return key != null && key.startsWith("qtrace_"); }
    }
}
