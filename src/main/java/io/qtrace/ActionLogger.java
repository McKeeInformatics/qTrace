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
 *
 */

package io.qtrace;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.event.EventHandler;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.function.Consumer;
import qupath.lib.color.ColorMaps;
import qupath.lib.images.servers.AffineTransformImageServer;
import java.awt.geom.AffineTransform;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.gui.prefs.PathPrefs;
import qupath.lib.images.ImageData;
import qupath.lib.io.GsonTools;
import qupath.lib.io.PathIO;
import qupath.lib.objects.PathObject;
import qupath.lib.objects.hierarchy.events.PathObjectHierarchyEvent;
import qupath.lib.objects.hierarchy.events.PathObjectHierarchyListener;
import qupath.lib.objects.hierarchy.events.PathObjectSelectionListener;
import qupath.lib.plugins.workflow.DefaultScriptableWorkflowStep;
import qupath.lib.plugins.workflow.ScriptableWorkflowStep;
import qupath.lib.plugins.workflow.Workflow;
import qupath.lib.plugins.workflow.WorkflowListener;
import qupath.lib.plugins.workflow.WorkflowStep;
import qupath.lib.projects.ProjectImageEntry;

import java.awt.image.BufferedImage;
import java.io.*;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Phase 2 — Records every QuPath WorkflowStep as structured JSON.
 *
 * Lifecycle:
 *   attach(imageData)  — called by QTraceController on image open
 *   detach()           — called on image close / panel reset
 *
 * Outputs consumed by Phase 3 (MetaScriptGenerator):
 *   getCapturedSteps()       — ordered list of serialized WorkflowStep JSON
 *   getImageHash()           — SHA-256 of the source image file
 *   getCurrentImageData()    — live ImageData reference
 *   exportManualAnnotations  — GeoJSON file for manual corrections
 */
public class ActionLogger implements WorkflowListener {

    private final QuPathGUI qupath;
    private QTracePanel panel;
    private Runnable onHashReady;

    /** Called once the background SHA-256 of the current image finishes (see computeHashAsync). */
    public void setOnHashReady(Runnable r) { this.onHashReady = r; }

    // Live draft autosave: nudged whenever the captured state changes, so the draft is
    // written within seconds. Not exhaustive by design — the autosave safety net compares
    // the whole state every 30 s and catches anything not notified here.
    private volatile Runnable onChanged;
    public void setOnChanged(Runnable r) { this.onChanged = r; }
    private void notifyChanged() {
        Runnable r = onChanged;
        if (r != null) r.run();
    }

    private final List<JsonObject> capturedSteps = new ArrayList<>();
    private int lastKnownStepCount = 0;
    private int manualAnnotationCount = 0;

    private volatile String  imageHash     = null;
    private volatile boolean scriptRunning = false;
    private volatile long    attachTime    = 0;

    private ImageData<BufferedImage> currentImageData = null;

    // Pixel classifier provenance (Phase 7) ──────────────────────────────────
    private final Map<String, ClassifierRecord> knownClassifiers = new ConcurrentHashMap<>();
    private volatile Thread watcherThread    = null;
    private volatile Thread objClassifierWatcherThread = null;
    /** Reads of object classifier files in progress, by name: a later change to the file re-arms its read. */
    private final Map<String, Future<?>> objClassifierPending = new ConcurrentHashMap<>();
    private ExecutorService objClassifierReader;
    private final List<JsonObject>     knownObjectClassifiers = new ArrayList<>();
    /** The last file read for each object classifier name, to tell a new rule from the same rule saved again. */
    private final Map<String, byte[]> lastObjectClassifierRaw = new HashMap<>();

    private static final java.util.regex.Pattern CLASSIFIER_NAME_PATTERN =
        java.util.regex.Pattern.compile("^\\d{8}-[A-Z0-9]+-\\w+-.*$");

    // Imported object files (File > Import objects from file) ──────────────────
    private final Map<String, ImportedObjectFileRecord> knownImportedFiles = new ConcurrentHashMap<>();
    // Set true for the duration of a hooked import, so the hierarchyListener's ADDED handler
    // doesn't also capture each incoming object individually as a "Manual annotation" — the
    // import gets its own single, correctly-labeled step via recordFileImport() instead.
    private volatile boolean importInProgress = false;
    private int importCounter = 0; // disambiguates companion filenames across imports in one session

    // Above this many project images, the per-save hierarchy scan (PC-MultiImage) is
    // skipped for performance — the confirmation dialog still opens with nothing pre-checked.
    private static final int TRAINING_SCAN_LIMIT = 150;

    // Alignment provenance (v0.5.19 / v0.5.20) ──────────────────────────────
    private volatile AlignmentRecord currentAlignment       = null;
    private volatile Thread          alignmentWatcherThread = null;

    // Measurement maps provenance ───────────────────────────────────────────
    // "Measurement maps" (Analyze/View > Measurement maps) is a pure live-display action —
    // QuPath never pushes anything to the history workflow for it — so, like Warpy alignment,
    // it's watched by polling for its Stage rather than via the WorkflowListener mechanism.
    private volatile Thread                    measurementMapWatcherThread = null;
    private volatile boolean                   measurementMapHooked        = false;
    private final List<MeasurementMapRecord>   measurementMapRecords       = new ArrayList<>();

    // Display settings provenance ────────────────────────────────────────────
    // A pure live-display action with no workflow entry, whatever makes it: Brightness &
    // contrast, the 1-9 keys, Auto, a script. QuPath saves an image's display into its
    // ImageData at each change: that property, the gamma preference and the grayscale/invert
    // switches are listened to, and DisplayCapture turns the events into records (a slider
    // drag is one). Every field has a public ImageDisplay scripting equivalent, so
    // QTraceReplayEngine turns each record into a real replay step.
    private final List<DisplaySettingsRecord>  displaySettingsRecords       = new ArrayList<>();
    private volatile ImageData<BufferedImage>  displayWatched               = null;
    private volatile DisplayCapture            displayCapture               = null;
    private final List<qupath.lib.display.ImageDisplay> displaysHooked      = new ArrayList<>();
    private Instant                            lastMissedDisplayChange      = null;
    private final java.beans.PropertyChangeListener displayPropertyListener = evt -> {
        if (DISPLAY_PROPERTY.equals(evt.getPropertyName())) onFx(this::displayChanged);
    };
    // A script or the replay may flip these off the JavaFX thread: the capture runs on it, always.
    private final javafx.beans.value.ChangeListener<Object> displaySwitchListener = (v, o, n) -> onFx(this::displayChanged);

    // ── Class list (Annotations tab > class panel) — see ClassListRecord ──────────
    private final List<ClassListRecord>        classListRecords             = new ArrayList<>();
    private List<ClassListRecord.Entry>        classListBaseline            = List.of();
    private Object                             classListProject             = null; // the project the baseline is of
    private boolean                            classListHooked              = false;
    private boolean                            classListStarted             = false;
    // Looked at on the next FX pulse, not inside the change: opening a project replaces the whole
    // list, and by then getProject() says so whichever of the two was set first.
    private final javafx.collections.ListChangeListener<qupath.lib.objects.classes.PathClass> classListListener =
        change -> Platform.runLater(this::classListChanged);

    // Cell intensity classifications ─────────────────────────────────────────
    private final Map<String, CellIntensityRecord> cellIntensityRecords = new LinkedHashMap<>();

    // Replay recording — see markReplayStart()/beginReplayStep()/endReplayStep(). Null
    // replayStepIndex = no replay instruction running, workflow captured live as usual.
    private JsonObject       replayedFrom     = null;
    private volatile Integer replayStepIndex  = null;

    // Pre-existing step count — set once at attach(), used by the panel to
    // distinguish history captured retroactively from new steps in this session.
    private int preExistingStepCount = 0;

    // Warpy extension support (v0.5.20 / v0.5.21) ────────────────────────────
    private volatile TextArea             warpyHookedTextArea    = null;
    private volatile Thread               warpyFileWatcherThread = null;
    // Button hooks — capture fires only on Save/Create/Update/Copy click
    private final List<Button>              warpyHookedButtons = new ArrayList<>();
    private       EventHandler<ActionEvent> warpyButtonHandler = null; // set in constructor

    // Manual annotation dedup — UUID → index in capturedSteps
    private final Map<UUID, Integer> annotationStepIndex = new HashMap<>();
    // Belt-and-suspenders dedup for the SAME purpose, keyed by the 8-hex UUID suffix embedded
    // in each fragment's "_obj_<suffix>" variable name, maintained ONLY inside workflowUpdated()
    // — see the comment there for why annotationStepIndex alone isn't reliable during a fast
    // drag (many CHANGE_OTHER events per second, e.g. moving a rectangle/ellipse).
    private final Map<String, Integer> manualAnnotationLatestIndex = new HashMap<>();
    // Annotations edited after a later step used them: suffix -> the earlier steps kept in force (the creation, and any edit
    // a step used), so the replay creates the object before what runs on it. Cleared with the capture.
    private final Map<String, List<Integer>> keptAnnotationSteps = new HashMap<>();
    private static final java.util.regex.Pattern OBJ_VAR_SUFFIX =
        java.util.regex.Pattern.compile("_obj_([0-9a-f]{8})");
    // Debounce for manual annotation geometry edits: a click-drag move/resize fires one
    // CHANGE_OTHER hierarchy event per intermediate frame (up to 200+ for one drag). Capturing
    // on every event made "steps captured" climb by the same amount live, even though the
    // manualAnnotationLatestIndex dedup above already retired all but the last one at export
    // time. This coalesces a whole drag gesture into a single capture, fired ~ANNOTATION_MOVE_DEBOUNCE_MS
    // after the last event for that object — same polling-thread pattern as scheduleDetectionBatch().
    private final Map<UUID, Long> annotationMoveLastEventTime  = new ConcurrentHashMap<>();
    private final Set<UUID>       annotationMoveDebouncePending = ConcurrentHashMap.newKeySet();
    private static final long     ANNOTATION_MOVE_DEBOUNCE_MS  = 400;
    // UUIDs of annotations that already existed when qTrace attached — never re-capture these
    private final Set<UUID> snapshotAnnotationIds = new HashSet<>();
    // Script fragments of deleted annotations — filtered out by MetaScriptGenerator
    private final Set<String> deletedFragments = new HashSet<>();

    // Detection correction audit ──────────────────────────────────────────────
    private final List<JsonObject> manualDetectionCorrections = new ArrayList<>();
    private final List<JsonObject> pendingRemovedDetections   = new ArrayList<>();
    private final List<JsonObject> pendingAddedDetections     = new ArrayList<>();

    // Annotation correction audit — same justification prompt as detections,
    // e.g. for regions manually deleted after a pixel classifier run.
    private final List<JsonObject> manualAnnotationCorrections = new ArrayList<>();
    private final List<JsonObject> pendingRemovedAnnotations   = new ArrayList<>();
    private volatile boolean       annotationBatchPending      = false;
    private volatile long          lastAnnotationEventTime     = 0;
    private final List<JsonObject> lastSelectedAnnotations     = new ArrayList<>();
    private volatile boolean       detectionBatchPending      = false;
    private volatile long          lastDetectionEventTime     = 0;
    private static final long      DETECTION_BATCH_WINDOW_MS  = 400;
    // Snapshot of selected detections — updated by the selection listener so that
    // OTHER_STRUCTURE_CHANGE (the event QuPath 0.7 fires for confirmed multi-deletion)
    // can identify which detections were just removed even though changed() is empty.
    private final List<JsonObject>        lastSelectedDetections = new ArrayList<>();
    private PathObjectSelectionListener   selectionListener      = null;
    // Whether the current selection was set by a recorded command (selectAnnotations(),
    // resetSelection()…): false once the user selects by hand. A command that runs on the
    // selection is then given the objects it ran on (SelectionScope) — QuPath records none.
    private volatile boolean              selectionSetByScript   = false;

    // The session's capture pauses — declared before the listener that reads them.
    private CapturePauses pauses = new CapturePauses();

    // Undo / Redo (docs/architecture/undo-redo.md, "Design"): one number per QuPath action, and
    // which of them QuPath's own undo stack leaves in force - read from it (UndoLine), never from a key.
    private volatile ActionHistory history = new ActionHistory();
    // Every change to the capture, never going back: what the "already stamped" reminder compares.
    private final CaptureChanges changes = new CaptureChanges();
    private final java.util.concurrent.atomic.AtomicBoolean undoFollowPending = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean undoFollowed = true;
    // The action an annotation's capture goes to: a hand edit (FX thread) opens one of its own, so two
    // drawings within the 400 ms debounce are two actions; a command's (off the FX thread) is the command's.
    private final Map<UUID, Long> annotationActionOf = new ConcurrentHashMap<>();
    // Added (not edited): a command's step captured in its action means the command made it.
    private final Set<UUID> annotationAdded = ConcurrentHashMap.newKeySet();
    // The drawing opened in this FX pulse: a command adding an annotation on the FX thread writes its step in the same call.
    private volatile long pulseDrawing;
    // The action a hand edit's debounced step is captured for (set around its addStep, FX thread).
    private volatile Long captureInto;
    // The action a correction batch's first removal happened in (its step, "Delete selected objects", is captured in it).
    private volatile long detectionBatchAction, annotationBatchAction;
    // The bench (tools/undo-repro) drives a copy of QuPath 0.7.0's manager instead of the running QuPath's.
    private static volatile Object undoManagerForTest;

    private final PathObjectHierarchyListener hierarchyListener = event -> {
        // Every snapshot QuPath takes, and every Undo / Redo, comes with a hierarchy event.
        scheduleFollowUndo();
        // Off the FX thread, a command is running (no hand tool works there): never part of a drawing.
        leaveDrawingOffFx();
        var type      = event.getEventType();
        boolean ready = System.currentTimeMillis() - attachTime >= 800;
        if (!ready) return;

        Collection<PathObject> changed = event.getChangedObjects();

        // Capture paused: nothing is recorded, what is done is counted and declared (CapturePauses).
        // Annotations always; detections only removed by hand — a command's own are its step's.
        if (pauses.isPaused()) {
            if (!scriptRunning && type != PathObjectHierarchyEvent.HierarchyEventType.OTHER_STRUCTURE_CHANGE) {
                int annotations = 0, detections = 0;
                for (PathObject o : changed) {
                    if (o.isAnnotation()) annotations++;
                    else if (o.isDetection() && type == PathObjectHierarchyEvent.HierarchyEventType.REMOVED) detections++;
                }
                pauses.missedChange("annotation", annotations);
                pauses.missedChange("detection removed", detections);
            }
            return;
        }

        // New manual annotation drawn — skipped during a hooked file import, which is
        // captured as a single "Import objects from file" step by recordFileImport() instead.
        if (type == PathObjectHierarchyEvent.HierarchyEventType.ADDED && !scriptRunning && !importInProgress) {
            for (PathObject obj : changed) {
                if (!obj.isAnnotation()) continue;
                annotationAdded.add(obj.getID());
                scheduleAnnotationCapture(obj);
            }
        }

        // Annotation deleted — remove it from the meta-script
        if (type == PathObjectHierarchyEvent.HierarchyEventType.REMOVED) {
            for (PathObject obj : changed) {
                if (obj.isAnnotation()) onAnnotationRemoved(obj.getID(), obj.getROI() != null ? obj.getROI().getRoiName() : "Object");
            }
            if (!knownClassifiers.isEmpty()) checkTrainingIntegrity(changed);
        }

        // Annotation properties changed (name, class, color, description, locked)
        if (type == PathObjectHierarchyEvent.HierarchyEventType.OTHER_STRUCTURE_CHANGE && !scriptRunning) {
            for (PathObject obj : changed) {
                if (obj.isAnnotation()) scheduleAnnotationCapture(obj);
            }
            if (!knownClassifiers.isEmpty()) checkTrainingIntegrity(changed);
        }

        // Annotation geometry modified (vertex moved, reshaped) or class reassigned
        if ((type == PathObjectHierarchyEvent.HierarchyEventType.CHANGE_OTHER
          || type == PathObjectHierarchyEvent.HierarchyEventType.CHANGE_CLASSIFICATION)
          && !scriptRunning) {
            for (PathObject obj : changed) {
                if (obj.isAnnotation()) scheduleAnnotationCapture(obj);
            }
        }

        // Manual detection deletion — two cases depending on QuPath version/count:
        // (a) REMOVED with detections in changed[] — direct deletion, no confirmation dialog
        // (b) OTHER_STRUCTURE_CHANGE with changed[]empty — QuPath 0.7 fires this for bulk
        //     deletion via the confirmation dialog; we identify deleted objects by comparing
        //     the lastSelectedDetections snapshot (taken before the dialog) with the hierarchy.
        if (type == PathObjectHierarchyEvent.HierarchyEventType.REMOVED && !scriptRunning) {
            boolean any = false;
            for (PathObject obj : changed) {
                if (obj.isDetection()) { pendingRemovedDetections.add(serializeDetectionEvent(obj)); any = true; }
            }
            if (any) scheduleDetectionBatch();
        }

        if (type == PathObjectHierarchyEvent.HierarchyEventType.OTHER_STRUCTURE_CHANGE
                && !scriptRunning && changed.isEmpty() && !lastSelectedDetections.isEmpty()) {
            Set<String> remaining = currentImageData.getHierarchy().getDetectionObjects()
                .stream().map(o -> o.getID().toString()).collect(Collectors.toSet());
            List<JsonObject> deleted = lastSelectedDetections.stream()
                .filter(j -> !remaining.contains(j.get("uuid").getAsString()))
                .collect(Collectors.toList());
            lastSelectedDetections.clear();
            if (!deleted.isEmpty()) {
                pendingRemovedDetections.addAll(deleted);
                scheduleDetectionBatch();
            }
        }

        // Split fragments arriving in the same 400 ms window as a manual deletion
        if (type == PathObjectHierarchyEvent.HierarchyEventType.ADDED && !scriptRunning
                && !pendingRemovedDetections.isEmpty()) {
            boolean any = false;
            for (PathObject obj : changed) {
                if (obj.isDetection()) { pendingAddedDetections.add(serializeDetectionEvent(obj)); any = true; }
            }
            if (any) scheduleDetectionBatch();
        }

        // Manual annotation deletion — justification prompt, same two cases as detections
        // above (e.g. regions manually cleaned up after a pixel classifier "Create objects" run).
        if (type == PathObjectHierarchyEvent.HierarchyEventType.REMOVED && !scriptRunning) {
            boolean any = false;
            for (PathObject obj : changed) {
                if (obj.isAnnotation()) { pendingRemovedAnnotations.add(serializeDetectionEvent(obj)); any = true; }
            }
            if (any) scheduleAnnotationBatch();
        }

        if (type == PathObjectHierarchyEvent.HierarchyEventType.OTHER_STRUCTURE_CHANGE
                && !scriptRunning && changed.isEmpty() && !lastSelectedAnnotations.isEmpty()) {
            Set<String> remaining = currentImageData.getHierarchy().getAnnotationObjects()
                .stream().map(o -> o.getID().toString()).collect(Collectors.toSet());
            List<JsonObject> deleted = lastSelectedAnnotations.stream()
                .filter(j -> !remaining.contains(j.get("uuid").getAsString()))
                .collect(Collectors.toList());
            lastSelectedAnnotations.clear();
            if (!deleted.isEmpty()) {
                // QuPath 0.7 reports a confirmed deletion without the objects: the annotation's step goes as on REMOVED.
                for (JsonObject j : deleted)
                    onAnnotationRemoved(UUID.fromString(j.get("uuid").getAsString()), j.has("roi_type") ? j.get("roi_type").getAsString() : "Object");
                pendingRemovedAnnotations.addAll(deleted);
                scheduleAnnotationBatch();
            }
        }
    };

    // ── Capture pause: a declared gap (CapturePauses, the session's capture_pauses) ──

    /** A new session's pauses: empty, or one opening now when capture is paused. */
    private CapturePauses freshPauses() {
        boolean wasPaused = pauses.isPaused();
        CapturePauses fresh = new CapturePauses();
        if (wasPaused) fresh.pause(Instant.now());
        return fresh;
    }

    public boolean isCapturePaused() { return pauses.isPaused(); }

    /**
     * QuPath is starting: capture runs (Settings › Autosave, "Start recording automatically",
     * on by default) or qTrace opens paused - the same declared pause as one made by hand, which
     * every session opened meanwhile declares, until the record button resumes it.
     */
    public void applyStartupSetting(boolean recordAtStartup) {
        if (recordAtStartup || pauses.isPaused()) return;
        pauses.pause(Instant.now());
        ActivityLog.add("Capture paused at startup (Settings › Autosave: start recording automatically is off) - click the record button to resume.");
        CaptureEvents.captured(CaptureEvents.PAUSE, "Capture paused at startup", null);
        if (panel != null) panel.setRecordingActive(false);
    }

    /**
     * Pauses capture (nothing done meanwhile is recorded; it is counted and the record declares
     * the pause) or resumes it. FX thread.
     */
    public void setCapturePaused(boolean paused) {
        if (paused == pauses.isPaused()) return;
        history.dropOpen();
        if (paused) {
            pauses.pause(Instant.now());
            ActivityLog.add("Capture paused — what is done now is not recorded; the record will say so.");
            CaptureEvents.captured(CaptureEvents.PAUSE, "Capture paused", null);
        } else {
            int missed = pauses.missedInLast();
            pauses.resume(Instant.now());
            // What was made during the pause is the image's state now, not something to capture later.
            if (currentImageData != null)
                currentImageData.getHierarchy().getAnnotationObjects().forEach(o -> {
                    if (!annotationStepIndex.containsKey(o.getID())) snapshotAnnotationIds.add(o.getID());
                });
            String text = "Capture resumed" + (missed == 0 ? "" : " · " + missed + (missed == 1 ? " action" : " actions") + " not captured");
            ActivityLog.add(text);
            CaptureEvents.captured(CaptureEvents.RESUME, text, null);
        }
        if (panel != null) panel.setRecordingActive(currentImageData != null && !pauses.isPaused());
        notifyChanged();
    }

    /**
     * A script run from the editor ended: its step, recorded when it started, gets its compute time.
     * The views are told (CaptureEvents.DURATION).
     */
    public void scriptEnded(Instant since) {
        Long ms = durationMs(since, Instant.now());
        if (ms == null) return;
        for (int i = capturedSteps.size() - 1; i >= 0; i--) {
            JsonObject st = capturedSteps.get(i);
            if (!st.has("command") || !st.get("command").getAsString().startsWith("Script: ")) continue;
            if (st.has("duration_ms")) return; // already timed: not this run's
            st.addProperty("duration_ms", ms);
            JsonObject said = new JsonObject();
            said.add("timestamp", st.get("timestamp"));
            said.add("command", st.get("command"));
            said.addProperty("duration_ms", ms);
            CaptureEvents.captured(CaptureEvents.DURATION, st.get("command").getAsString(), said);
            notifyChanged();
            return;
        }
    }

    // ── Undo / Redo: following QuPath's own undo stack (docs/architecture/undo-redo.md) ──

    /** The bench's stand-in for QuPath's UndoRedoManager (tools/undo-repro); null: the running QuPath's. */
    static void useUndoManager(Object manager) { undoManagerForTest = manager; }

    private Object undoManager() {
        Object m = undoManagerForTest;
        if (m != null) return m;
        return qupath != null ? qupath.getUndoRedoManager() : null;
    }

    /** The viewer showing the recorded image (QuPath keeps one undo stack per viewer); null when none shows it. */
    private Object viewerOf(ImageData<BufferedImage> imageData) {
        if (qupath == null) return null;
        for (var v : qupath.getAllViewers()) if (v.getImageData() == imageData) return v;
        return null;
    }

    /** Once per FX pulse, after QuPath's own listener took its snapshot or restored one. */
    private void scheduleFollowUndo() {
        if (qupath == null) return;
        if (!undoFollowPending.compareAndSet(false, true)) return;
        Platform.runLater(() -> { undoFollowPending.set(false); followUndo(true); });
    }

    /**
     * Reads QuPath's undo line and tells what its Undo / Redo did to the captured actions.
     * @param claim false at attach: what QuPath holds then is the image as found
     */
    private void followUndo(boolean claim) {
        ImageData<BufferedImage> data = currentImageData;
        if (data == null || !undoFollowed) return;
        Object manager = undoManager(), viewer = viewerOf(data);
        if (qupath != null && viewer == null) return; // no viewer shows the image: no stack of its own to follow
        // Off the FX thread (a plugin's step captured) only the new snapshots are claimed; what an
        // Undo did is decided on the FX thread, which also reads the records it marks.
        boolean fx = qupath == null || Platform.isFxApplicationThread();
        if (!fx) scheduleFollowUndo();
        List<CaptureEvents.ActionChange> changes = history.follow(() -> {
            UndoLine.Line l = UndoLine.read(manager, viewer);
            // No stack while QuPath says it can undo: a read caught mid-change, not undo switched off.
            if (l != null && l.position() < 0 && UndoLine.canUndo(manager)) return UndoLine.Line.UNSURE;
            return l;
        }, claim && !pauses.isPaused(), fx);
        if (changes == null) {
            undoFollowed = false;
            if (qupath != null) ActivityLog.add("WARNING: QuPath's undo stack cannot be read - an Undo will not show in the record.");
            return;
        }
        if (changes.isEmpty()) return;
        this.changes.bump();
        for (CaptureEvents.ActionChange c : changes) ActivityLog.add("Undo / Redo - action" + (c.actions().size() > 1 ? "s " : " ") + c.actions() + " " + c.change());
        refreshManualAnnotationCount();
        if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
        CaptureEvents.changed(changes);
        notifyChanged();
    }

    /** The action a capture belongs to: the one under way, its snapshots up to now included. */
    private long captureAction() {
        followUndo(true);
        Long into = captureInto;
        long action = into != null ? history.capturedIn(into) : history.captured(pulseDrawing);
        scheduleSeal();
        return action;
    }

    /** Next pulse: what is captured until then (the two steps of setImageType) is the same action; a running script stays one. */
    private void scheduleSeal() {
        ActionHistory h = history;
        if (qupath == null) { if (!scriptRunning) h.seal(); return; }
        Platform.runLater(() -> { if (!scriptRunning) h.seal(); });
    }

    /** The pauses the session declares; empty when there was none. */
    public com.google.gson.JsonArray getCapturePauses() { return pauses.toJson(); }

    /** How many things done during this session's pauses the trace does not hold. */
    public int getUncapturedCount() { return pauses.missedTotal(); }

    public int getPauseCount() { return pauses.count(); }

    public void setPanel(QTracePanel p) { this.panel = p; }

    public ActionLogger(QuPathGUI qupath, QTracePanel panel) {
        this.qupath = qupath;
        this.panel  = panel;
        this.warpyButtonHandler = event -> Platform.runLater(() -> {
            String btnText = (event.getSource() instanceof Button b) ? b.getText() : "?";
            ActivityLog.add("[Alignment/Warpy] Button '" + btnText + "' clicked — capturing matrix...");
            if (warpyHookedTextArea != null)
                onWarpySaveClicked(warpyHookedTextArea.getText());
            else
                ActivityLog.add("[Alignment/Warpy] WARNING: no TextArea found — matrix not captured.");
        });
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    /** Attach to a new image — resets all captured state. */
    public void attach(ImageData<BufferedImage> imageData) {
        detach();
        if (imageData == null) return;
        // Each session declares its own pauses; one still on goes on into the new session.
        pauses = freshPauses();

        currentImageData    = imageData;
        lastKnownStepCount  = imageData.getHistoryWorkflow().size();
        imageHash           = null;
        attachTime          = System.currentTimeMillis();
        // A selection that predates the recording was not set by a recorded command.
        selectionSetByScript = false;

        // Snapshot existing annotations — ADDED events for these UUIDs are always ignored.
        snapshotAnnotationIds.clear();
        imageData.getHierarchy().getAnnotationObjects()
            .forEach(o -> snapshotAnnotationIds.add(o.getID()));

        // Retroactively populate capturedSteps with the full workflow history so that
        // MetaScriptGenerator has the complete picture from the beginning, not just
        // steps added after qTrace opened.
        List<WorkflowStep> existing = imageData.getHistoryWorkflow().getSteps();
        history = new ActionHistory();
        // A "Run for project" left its step and what the script did: this session's work, not a prior contributor's.
        JsonObject[] runOf = projectRunSteps(existing);
        int runSteps = 0;
        for (int i = 0; i < existing.size(); i++) {
            JsonObject json = serializeStep(existing.get(i), i, runOf[i] == null);   // pre-tracking: prior contributor
            if (runOf[i] != null) { decorateRunStep(json, existing.get(i), runOf[i]); runSteps++; }
            history.hold(history.standalone(), json);                    // done before: QuPath cannot undo it
            capturedSteps.add(json);
        }
        preExistingStepCount = existing.size() - runSteps;
        undoFollowed = true;
        followUndo(false); // what QuPath's stack holds now is the image as found, no action's

        imageData.getHistoryWorkflow().addWorkflowListener(this);
        imageData.getHierarchy().addListener(hierarchyListener);
        selectionListener = (selected, deselected, allSelected) -> {
            selectionSetByScript = false;
            lastSelectedDetections.clear();
            lastSelectedAnnotations.clear();
            if (allSelected != null)
                for (PathObject obj : allSelected) {
                    if (obj.isDetection()) lastSelectedDetections.add(serializeDetectionEvent(obj));
                    else if (obj.isAnnotation()) lastSelectedAnnotations.add(serializeDetectionEvent(obj));
                }
        };
        imageData.getHierarchy().getSelectionModel().addPathObjectSelectionListener(selectionListener);
        // Headless (no QuPathGUI — e.g. unit tests): workflow capture only, no GUI watchers.
        boolean gui = qupath != null;
        if (gui) startClassifierWatcher();
        if (gui) startObjectClassifierWatcher();

        // Retroactively detect classifiers and cell intensity steps from existing workflow.
        for (WorkflowStep step : existing) {
            if (step instanceof ScriptableWorkflowStep s) {
                detectClassifierFromScript(s.getScript());
                detectCellIntensityFromScript(s.getScript());
            }
        }

        if (gui) {
            startWarpyFileWatcher();
            snapshotAlignment();
            startAlignmentWatcher();
            startMeasurementMapWatcher();
            startDisplaySettingsWatcher(imageData);
            startClassListWatcher();
        }

        refreshManualAnnotationCount();
        if (panel != null) panel.setRecordingActive(!pauses.isPaused());
        if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
        if (panel != null) panel.setRecordReady(!capturedSteps.isEmpty());
        ActivityLog.add("Recording started — " + serverName(imageData));
        CaptureEvents.captured(CaptureEvents.IMAGE, serverName(imageData), null);

        computeHashAsync(imageData);
    }

    /** Detach and reset. */
    public boolean isAttached() { return currentImageData != null; }

    public void detach() {
        stopAlignmentWatcher();
        stopWarpyFileWatcher();
        unhookWarpyPane();
        currentAlignment = null;
        stopMeasurementMapWatcher();
        measurementMapHooked = false;
        measurementMapRecords.clear();
        stopDisplaySettingsWatcher();
        displaySettingsRecords.clear();
        stopClassListWatcher();
        classListRecords.clear();
        stopClassifierWatcher();
        stopObjectClassifierWatcher();
        knownClassifiers.clear();
        knownObjectClassifiers.clear();
        lastObjectClassifierRaw.clear();
        cellIntensityRecords.clear();
        knownImportedFiles.clear();
        importCounter = 0;
        if (currentImageData != null) {
            currentImageData.getHierarchy().removeListener(hierarchyListener);
            currentImageData.getHistoryWorkflow().removeWorkflowListener(this);
            if (selectionListener != null)
                currentImageData.getHierarchy().getSelectionModel()
                    .removePathObjectSelectionListener(selectionListener);
        }
        selectionListener = null;
        lastSelectedDetections.clear();
        lastSelectedAnnotations.clear();
        currentImageData      = null;
        imageHash             = null;
        replayedFrom          = null;
        replayStepIndex       = null;
        lastKnownStepCount    = 0;
        manualAnnotationCount = 0;
        capturedSteps.clear();
        history = new ActionHistory();
        annotationActionOf.clear();
        annotationAdded.clear();
        annotationStepIndex.clear();
        manualAnnotationLatestIndex.clear();
        keptAnnotationSteps.clear();
        annotationMoveDebouncePending.clear();
        annotationMoveLastEventTime.clear();
        snapshotAnnotationIds.clear();
        deletedFragments.clear();
        manualDetectionCorrections.clear();
        pendingRemovedDetections.clear();
        pendingAddedDetections.clear();
        detectionBatchPending = false;
        manualAnnotationCorrections.clear();
        pendingRemovedAnnotations.clear();
        annotationBatchPending = false;

        if (panel != null) panel.setRecordingActive(false);
        if (panel != null) panel.setRecordReady(false);
        if (panel != null) panel.updateStepCount(0, 0, 0);
    }

    // ── WorkflowListener ─────────────────────────────────────────────────────

    @Override
    public void workflowUpdated(Workflow workflow) {
        // A replay instruction is running: its workflow entries are reconciled first (exactly
        // one per OK instruction, none otherwise) and captured by endReplayStep().
        if (replayStepIndex != null) return;
        // QuPath replaces, rather than adds, a selection command repeated at once: no new step,
        // but the selection is still the one it records.
        if (workflow.getLastStep() instanceof ScriptableWorkflowStep last
                && SelectionScope.setsSelection(last.getScript())) selectionSetByScript = true;
        // A command run by hand: its start is not known to qTrace, so neither is its compute time.
        captureNewSteps(workflow.getSteps(), null, null);
    }

    /** The compute time of a step, from the start of what made it; null when its start is unknown. */
    static Long durationMs(Instant since, Instant now) {
        if (since == null || now == null || now.isBefore(since)) return null;
        return now.toEpochMilli() - since.toEpochMilli();
    }

    /** @param since when what made these steps started (its compute time ends now); null: not known */
    private void captureNewSteps(List<WorkflowStep> steps, Integer replayedStep, Instant since) {
        int newSize = steps.size();
        if (newSize <= lastKnownStepCount) return;
        if (pauses.isPaused()) {
            // Not in the trace: named and counted in the pause the record declares.
            for (int i = lastKnownStepCount; i < newSize; i++) pauses.missedStep(steps.get(i).getName());
            lastKnownStepCount = newSize;
            notifyChanged(); // the draft keeps the pause's count
            return;
        }

        for (int i = lastKnownStepCount; i < newSize; i++) {
            WorkflowStep step = steps.get(i);
            JsonObject json   = serializeStep(step, i);
            if (replayedStep != null) json.addProperty("replayed_step", replayedStep);
            scopeToSelection(json);
            // The compute time goes to the last step of the batch: the one that took it.
            Long duration = i == newSize - 1 ? durationMs(since, Instant.now()) : null;
            if (duration != null) json.addProperty("duration_ms", duration);
            String kind = CaptureEvents.kindOfStep(step.getName());
            long action = captureAction();
            if (!CaptureEvents.ANNOTATION.equals(kind)) history.command(action);
            // Asked before the step joins the capture: did the session have work of its own?
            boolean firstOpen = FirstOpenStep.is(step.getName(), hasNewSteps(), System.currentTimeMillis() - attachTime);
            history.hold(action, json);
            capturedSteps.add(json);
            if (firstOpen) {
                // QuPath's own step as the image opens: in the trace, not the analyst's work.
                json.addProperty("first_open", true);
                preExistingStepCount++;
            } else {
                changes.bump();
            }
            // A step that runs an object classifier is listed under its name; the recorded command stays QuPath's.
            String title = ObjectClassifierContent.stepTitle(step.getName(),
                step instanceof ScriptableWorkflowStep ss ? ss.getScript() : null);
            ActivityLog.add("Step " + (i + 1) + " captured: " + title);
            CaptureEvents.captured(kind, title, json, action); // whole: a view may make a workflow of it
            if (step instanceof ScriptableWorkflowStep s) {
                detectClassifierFromScript(s.getScript());
                detectCellIntensityFromScript(s.getScript());
            }
            retirePreviousManualAnnotationStep(json, capturedSteps.size() - 1, action);
        }
        lastKnownStepCount = newSize;
        // Detection correction batches are already guarded by !scriptRunning in hierarchyListener,
        // so scripted workflow steps cannot generate false REMOVED events. No cancellation needed.

        refreshManualAnnotationCount();

        if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
        if (panel != null) panel.setRecordReady(!capturedSteps.isEmpty());
        notifyChanged();
    }

    /**
     * A command QuPath ran on a selection made by hand (the pixel classifier's "Current
     * selection"…) records nothing of it: its fragment first selects the same objects again, and
     * the step names them ({@code selection}). See {@link SelectionScope}.
     */
    private void scopeToSelection(JsonObject json) {
        if (!json.has("script_fragment") || json.get("script_fragment").isJsonNull()) return;
        String script = json.get("script_fragment").getAsString();
        if (SelectionScope.setsSelection(script)) { selectionSetByScript = true; return; }
        if (SelectionScope.isScoped(script)) {
            // A replayed instruction: it selects its objects itself, and the step names them again.
            List<SelectionScope.Target> again = SelectionScope.targetsOf(script);
            if (!again.isEmpty()) json.add("selection", SelectionScope.toJson(again));
            return;
        }
        if (selectionSetByScript || !SelectionScope.dependsOnSelection(script)) return;
        List<SelectionScope.Target> targets = selectionTargets(script);
        if (targets.isEmpty()) return;
        json.addProperty("script_fragment", SelectionScope.scoped(script, targets));
        json.add("selection", SelectionScope.toJson(targets));
    }

    /** Above this much geometry (WKT characters), a selection is found again by its IDs only. */
    private static final int SELECTION_WKT_MAX = 200_000;

    /** The objects selected when {@code script} ran — the parents of what it selected, for SELECT_NEW. */
    private List<SelectionScope.Target> selectionTargets(String script) {
        if (currentImageData == null) return List.of();
        Collection<PathObject> selected = currentImageData.getHierarchy().getSelectionModel().getSelectedObjects();
        java.util.stream.Stream<PathObject> objs = selected.stream();
        if (script.contains("\"SELECT_NEW\"")) objs = objs.map(PathObject::getParent).filter(java.util.Objects::nonNull);
        List<PathObject> list = objs.filter(o -> !o.isRootObject()).distinct().toList();
        List<String> wkts = new ArrayList<>();
        long total = 0;
        for (PathObject o : list) {
            String w = o.hasROI() ? o.getROI().getGeometry().toText() : null;
            wkts.add(w);
            total += w == null ? 0 : w.length();
        }
        boolean byGeometry = total <= SELECTION_WKT_MAX;
        List<SelectionScope.Target> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            PathObject o = list.get(i);
            out.add(new SelectionScope.Target(o.getID().toString(),
                o.hasROI() ? o.getROI().getRoiName() : null,
                o.getName(),
                o.getPathClass() == null ? null : o.getPathClass().toString(),
                byGeometry ? wkts.get(i) : null));
        }
        return out;
    }

    // ── Run for project (ProjectRun) ─────────────────────────────────────────

    /**
     * For each step of {@code history}: the run it belongs to (its {@code batch} object, plus the marker's
     * facts under private keys), or null. A run's step and the steps its script added after it belong to it.
     */
    private static JsonObject[] projectRunSteps(List<WorkflowStep> history) {
        JsonObject[] of = new JsonObject[history.size()];
        for (int i = 0; i < history.size(); i++) {
            var marker = ProjectRun.Marker.of(history.get(i));
            if (marker.isEmpty()) continue;
            ProjectRun.Marker m = marker.get();
            JsonObject batch = new JsonObject();
            batch.addProperty("run_id", m.runId());
            if (m.project() != null) batch.addProperty("project", m.project());
            batch.addProperty("position", m.position());
            batch.addProperty("size", m.size());
            int last = Math.min(history.size() - 1, i + m.steps());
            for (int j = i; j <= last; j++) {
                JsonObject facts = new JsonObject();
                facts.add("batch", batch);
                facts.addProperty("marker", j == i);
                Instant at = j == i ? m.started() : m.finished();
                if (at != null) facts.addProperty("timestamp", at.toString());
                if (j == i) {
                    Long ms = durationMs(m.started(), m.finished());
                    if (ms != null) facts.addProperty("duration_ms", ms);
                    if (m.status() == ProjectRun.Status.FAILED) {
                        facts.addProperty("status", "failed");
                        if (m.error() != null) facts.addProperty("error", m.error());
                    }
                }
                of[j] = facts;
            }
            i = last;
        }
        return of;
    }

    /** A run's step as the trace keeps it: the run's time, its {@code batch}, its outcome; its facts said once. */
    private void decorateRunStep(JsonObject json, WorkflowStep step, JsonObject facts) {
        json.add("batch", facts.get("batch").deepCopy());
        if (facts.has("timestamp")) json.add("timestamp", facts.get("timestamp"));
        if (facts.has("duration_ms")) json.add("duration_ms", facts.get("duration_ms"));
        if (facts.has("status")) json.add("status", facts.get("status"));
        if (facts.has("error")) json.add("error", facts.get("error"));
        if (facts.get("marker").getAsBoolean() && json.has("parameters")) {
            JsonObject params = json.getAsJsonObject("parameters");
            for (String k : new ArrayList<>(params.keySet())) if (ProjectRun.Marker.isFact(k)) params.remove(k);
        }
    }

    /**
     * Steps of a "Run for project" that an earlier session of this image's .qtrace already lists (stamped or
     * not) are inherited history from then on, as any step recorded before: the run is not this session's again.
     */
    public void inheritRecordedRuns(JsonObject qtraceRoot) {
        if (qtraceRoot == null) return;
        Set<String> recorded = new HashSet<>();
        for (JsonObject session : ReplaySkip.sessions(qtraceRoot))
            for (JsonObject step : ReplaySkip.steps(session)) {
                String id = runIdOf(step);
                if (id != null) recorded.add(id);
            }
        if (recorded.isEmpty()) return;
        int changed = 0;
        for (JsonObject step : capturedSteps) {
            String id = runIdOf(step);
            if (id == null || !recorded.contains(id) || step.has("pre_tracking")) continue;
            step.addProperty("pre_tracking", true);
            changed++;
        }
        if (changed == 0) return;
        preExistingStepCount += changed;
        if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
    }

    private static String runIdOf(JsonObject step) {
        if (step == null || !step.has("batch") || !step.get("batch").isJsonObject()) return null;
        JsonObject b = step.getAsJsonObject("batch");
        return b.has("run_id") && !b.get("run_id").isJsonNull() ? b.get("run_id").getAsString() : null;
    }

    // ── Serialization ────────────────────────────────────────────────────────

    private JsonObject serializeStep(WorkflowStep step, int order) {
        return serializeStep(step, order, false);
    }

    /**
     * Serializes one workflow step. When {@code preTracking} is true the step was
     * already present in QuPath's workflow history when qTrace attached (i.e. done by a
     * prior contributor before tracking started) — it is flagged so the commit graph can
     * show it as inherited state rather than attribute it to the current committer.
     */
    private JsonObject serializeStep(WorkflowStep step, int order, boolean preTracking) {
        JsonObject json = new JsonObject();
        json.addProperty("order",         order);
        json.addProperty("command",       step.getName());
        json.addProperty("timestamp",     Instant.now().toString());
        json.addProperty("is_scriptable", step instanceof ScriptableWorkflowStep);
        if (preTracking) json.addProperty("pre_tracking", true);

        if (step instanceof ScriptableWorkflowStep s) {
            json.addProperty("script_fragment", s.getScript());
        }

        JsonObject params = new JsonObject();
        Map<String, ?> paramMap = step.getParameterMap();
        if (paramMap != null) paramMap.forEach((k, v) -> params.addProperty(k, String.valueOf(v)));
        json.add("parameters", params);

        return json;
    }

    // ── SHA-256 (background thread — image can be several GB) ────────────────

    private void computeHashAsync(ImageData<BufferedImage> imageData) {
        Thread t = new Thread(() -> {
            try {
                var uris = imageData.getServer().getURIs();
                if (uris.isEmpty()) {
                    ActivityLog.add("WARNING: image has no file URI — hash skipped.");
                    return;
                }
                File file = new File(uris.iterator().next().getPath());
                if (!file.exists()) {
                    ActivityLog.add("WARNING: image file not found on disk — hash skipped.");
                    return;
                }
                imageHash = io.qtrace.chain.Hashing.sha256Hex(file.toPath());
                ActivityLog.add("SHA-256: " + imageHash.substring(0, 16) + "...");
                if (onHashReady != null) onHashReady.run();
            } catch (Exception e) {
                ActivityLog.add("WARNING: hash error — " + e.getMessage());
            }
        }, "qtrace-hash");
        t.setDaemon(true);
        t.start();
    }

    // ── GeoJSON export of manual annotations ─────────────────────────────────

    /**
     * Exports all annotation objects to a .geojson file.
     * Called by MetaScriptGenerator (Phase 3) before generating the replay script.
     *
     * @param outputDir directory where the .geojson file will be written
     * @return filename of the generated file, or null if no annotations
     */
    public String exportManualAnnotations(Path outputDir) throws IOException {
        if (currentImageData == null) return null;

        Collection<PathObject> annotations =
            currentImageData.getHierarchy().getAnnotationObjects();

        if (annotations.isEmpty()) return null;

        String base = serverName(currentImageData).replaceAll("[^a-zA-Z0-9_-]", "_");
        File out = outputDir.resolve(base + "_annotations.geojson").toFile();

        PathIO.exportObjectsAsGeoJSON(out, annotations);

        ActivityLog.add("Annotations exported: " + annotations.size()
                + " objects → " + out.getName());
        return out.getName();
    }

    // ── Annotation fragment builder ───────────────────────────────────────────

    /**
     * Builds the self-contained Groovy fragment that recreates {@code obj}
     * with ALL its current properties: geometry, name, class, color,
     * description (metadata), and locked state.
     * Variable suffix = first 8 hex chars of UUID → no collision in flat Groovy scope.
     */
    private String buildAnnotationFragment(UUID uuid, PathObject obj) {
        String varSuffix = uuid.toString().replace("-", "").substring(0, 8);
        String roiName   = (obj.getROI() != null) ? obj.getROI().getRoiName() : "Object";
        String geoJson   = GsonTools.getInstance(false).toJson(obj);
        String b64       = Base64.getEncoder().encodeToString(
                               geoJson.getBytes(StandardCharsets.UTF_8));
        return "// Replay manual annotation: " + roiName + "\n" +
               "def _b_"   + varSuffix + " = java.util.Base64.getDecoder().decode(\"" + b64 + "\")\n" +
               "def _obj_" + varSuffix + " = qupath.lib.io.GsonTools.getInstance(false)" +
                   ".fromJson(new String(_b_" + varSuffix + ", \"UTF-8\"), qupath.lib.objects.PathObject)\n" +
               "if (_obj_" + varSuffix + " != null) addObject(_obj_" + varSuffix + ")";
    }

    /**
     * The fragment for an annotation edited after a step used it: the object already exists at that point of the
     * replay (its creation step stays in force), so this replaces it by ID with the settled geometry instead of
     * adding a second object with the same ID. Children (the detections inside) are kept and re-attached.
     */
    private String buildAnnotationEditFragment(UUID uuid, PathObject obj) {
        String varSuffix = uuid.toString().replace("-", "").substring(0, 8);
        String roiName   = (obj.getROI() != null) ? obj.getROI().getRoiName() : "Object";
        String b64       = Base64.getEncoder().encodeToString(
                               GsonTools.getInstance(false).toJson(obj).getBytes(StandardCharsets.UTF_8));
        return "// Replay manual annotation edit: " + roiName + "\n" +
               "def _b_"   + varSuffix + " = java.util.Base64.getDecoder().decode(\"" + b64 + "\")\n" +
               "def _obj_" + varSuffix + " = qupath.lib.io.GsonTools.getInstance(false)" +
                   ".fromJson(new String(_b_" + varSuffix + ", \"UTF-8\"), qupath.lib.objects.PathObject)\n" +
               "if (_obj_" + varSuffix + " != null) {\n" +
               "  def _old_" + varSuffix + " = getAnnotationObjects().find { it.getID() == _obj_" + varSuffix + ".getID() }\n" +
               "  if (_old_" + varSuffix + " != null) removeObject(_old_" + varSuffix + ", true)\n" +
               "  addObject(_obj_" + varSuffix + ")\n" +
               "}";
    }

    /**
     * Whether a step in force, captured after the step at {@code idx}, names the object ({@code suffix}: the 8 hex
     * characters of its ID, which a selection carries in full). The steps of the object itself do not count.
     */
    private boolean usedSince(int idx, String suffix) {
        for (int i = idx + 1; i < capturedSteps.size(); i++) {
            JsonObject st = capturedSteps.get(i);
            if (!QTraceExporter.inForce(st) || !st.has("script_fragment") || st.get("script_fragment").isJsonNull()) continue;
            String frag = st.get("script_fragment").getAsString();
            if (frag.contains("_obj_" + suffix)) continue;
            if (frag.contains(suffix)) return true;
        }
        return false;
    }

    // ── Debounced entry point for all manual annotation capture ────────────────

    /**
     * Coalesces repeated hierarchy events for the same annotation (a click-drag move fires one
     * CHANGE_OTHER per intermediate frame) into a single capture, taken once the object has been
     * quiet for {@link #ANNOTATION_MOVE_DEBOUNCE_MS}. Reads the object's CURRENT state at fire
     * time (not whatever it was when this was scheduled), so the single resulting step always
     * reflects the final settled position — never an intermediate one.
     */
    private void scheduleAnnotationCapture(PathObject obj) {
        UUID uuid = obj.getID();
        annotationActionOf.computeIfAbsent(uuid, k -> annotationEventAction());
        annotationMoveLastEventTime.put(uuid, System.currentTimeMillis());
        if (!annotationMoveDebouncePending.add(uuid)) return; // already debouncing this object

        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Long last = annotationMoveLastEventTime.get(uuid);
                    if (last == null) return; // cancelled — e.g. the annotation was deleted
                    if (System.currentTimeMillis() - last >= ANNOTATION_MOVE_DEBOUNCE_MS) break;
                    Thread.sleep(50);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            Platform.runLater(() -> {
                if (!annotationMoveDebouncePending.remove(uuid)) return; // cancelled just before we ran
                annotationMoveLastEventTime.remove(uuid);
                captureSettledAnnotation(obj);
            });
        }, "qtrace-annotation-debounce");
        t.setDaemon(true);
        t.start();
    }

    private void leaveDrawingOffFx() {
        if (qupath != null && !Platform.isFxApplicationThread()) history.beyondDrawing();
    }

    /** The action of an annotation's first event in a debounce: a hand edit's own on the FX thread, the command's otherwise. */
    private long annotationEventAction() {
        if (qupath == null || !Platform.isFxApplicationThread()) return history.current();
        long n = history.drawing();
        pulseDrawing = n;
        Platform.runLater(() -> { if (pulseDrawing == n) pulseDrawing = 0; });
        return n;
    }

    private void captureSettledAnnotation(PathObject obj) {
        UUID uuid = obj.getID();
        Long action = annotationActionOf.remove(uuid);
        boolean added = annotationAdded.remove(uuid);
        if (added && action != null && history.hasCommand(action) && !annotationStepIndex.containsKey(uuid)) {
            // Added during an action a command's step was captured for (Expand annotations, Create
            // objects…): the command's own result, replayed by it - not a drawing to replay again.
            snapshotAnnotationIds.add(uuid);
            return;
        }
        captureInto = action;
        try {
            if (annotationStepIndex.containsKey(uuid)) {
                refreshAnnotationCapture(obj);
            } else if (snapshotAnnotationIds.contains(uuid)) {
                snapshotAnnotationIds.remove(uuid);
                captureManualAnnotation(obj);
            } else {
                captureManualAnnotation(obj);
            }
        } finally {
            captureInto = null;
        }
    }

    // ── captureManualAnnotation ───────────────────────────────────────────────

    private void captureManualAnnotation(PathObject obj) {
        if (currentImageData == null) return;
        try {
            UUID uuid = obj.getID();
            if (snapshotAnnotationIds.contains(uuid)) return;

            // Persist author attribution on the PathObject (protected API, accessed via reflection)
            ActionLogger.storeAnnotationMeta(obj, "qtrace.author",      QTraceController.currentContributor());
            ActionLogger.storeAnnotationMeta(obj, "qtrace.captured_at", Instant.now().toString());

            String roiName  = (obj.getROI() != null) ? obj.getROI().getRoiName() : "Object";
            String fragment = buildAnnotationFragment(uuid, obj);

            Integer existingIdx = annotationStepIndex.get(uuid);
            if (existingIdx != null) {
                // Same UUID re-added without prior REMOVED — retire old, inject fresh
                retireStep(existingIdx);
            }
            var step = new DefaultScriptableWorkflowStep("Manual annotation: " + roiName, fragment);
            currentImageData.getHistoryWorkflow().addStep(step);
            // workflowUpdated() fires synchronously → new entry appended to capturedSteps
            annotationStepIndex.put(uuid, capturedSteps.size() - 1);
        } catch (Exception e) {
            ActivityLog.add("WARNING: could not capture annotation — " + e.getMessage());
        }
    }

    // ── Property update (name / class / color / description / locked) ─────────

    private void refreshAnnotationCapture(PathObject obj) {
        UUID uuid = obj.getID();
        if (snapshotAnnotationIds.contains(uuid)) return;
        Integer idx = annotationStepIndex.get(uuid);
        if (idx == null) return;
        try {
            // A step captured since used this annotation: its creation stays in force, so the replay has the
            // object when that step runs, and this edit becomes a later step that replaces it by ID.
            String suffix = uuid.toString().replace("-", "").substring(0, 8);
            boolean used = usedSince(idx, suffix);
            boolean editForm = used || !keptAnnotationSteps.getOrDefault(suffix, List.of()).isEmpty();
            // The step on record is either the plain creation or an edit that replaces it by ID, and an annotation a
            // step used but never touched is still on its plain creation: "nothing changed" is the annotation matching
            // whichever of the two forms is on record, or every event (and the Stamp's refresh) would add a step.
            String plainFrag = buildAnnotationFragment(uuid, obj);
            String editFrag  = buildAnnotationEditFragment(uuid, obj);
            JsonObject existing = capturedSteps.get(idx);
            String oldFrag  = existing.has("script_fragment")
                ? existing.get("script_fragment").getAsString() : null;
            String recorded = AnnotationFragments.withoutLock(oldFrag);
            if (AnnotationFragments.withoutLock(plainFrag).equals(recorded) || AnnotationFragments.withoutLock(editFrag).equals(recorded)) return; // nothing changed
            String newFrag = editForm ? editFrag : plainFrag;

            if (used) keptAnnotationSteps.computeIfAbsent(suffix, k -> new ArrayList<>()).add(idx);
            else retireStep(idx);
            String roiName = (obj.getROI() != null) ? obj.getROI().getRoiName() : "Object";
            var step = new DefaultScriptableWorkflowStep("Manual annotation: " + roiName, newFrag);
            currentImageData.getHistoryWorkflow().addStep(step);
            annotationStepIndex.put(uuid, capturedSteps.size() - 1);
            ActivityLog.add("Annotation updated: " + roiName);
        } catch (Exception e) {
            ActivityLog.add("WARNING: annotation refresh failed — " + e.getMessage());
        }
    }

    // ── Deletion ──────────────────────────────────────────────────────────────

    private void onAnnotationRemoved(UUID uuid, String roiName) {
        annotationMoveDebouncePending.remove(uuid);
        annotationMoveLastEventTime.remove(uuid);
        if (snapshotAnnotationIds.contains(uuid)) return;
        Integer idx = annotationStepIndex.remove(uuid);
        if (idx == null) return;
        String suffix = uuid.toString().replace("-", "").substring(0, 8);
        List<Integer> kept = List.copyOf(keptAnnotationSteps.getOrDefault(suffix, List.of()));
        long action = history.beyondDrawing(); // a deletion is not part of a drawing still debouncing
        if (!kept.isEmpty() || usedSince(idx, suffix)) {
            // A step used it (a cell detection run inside it, then the scaffold deleted, its cells kept): its
            // creation stays in the record, or the replay has nothing for that step to run on. The deletion
            // replays as QuPath recorded it ("Delete selected objects").
            history.supersede(action,
                () -> { annotationStepIndex.put(uuid, idx); refreshManualAnnotationCount(); },
                () -> { annotationStepIndex.remove(uuid); refreshManualAnnotationCount(); });
            ActivityLog.add("Annotation deleted: " + roiName + " (kept in the meta-script: a step used it)");
            CaptureEvents.captured(CaptureEvents.ANNOTATION, "Annotation deleted: " + roiName, null, action);
            refreshManualAnnotationCount();
            if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
            return;
        }
        retireStep(idx);
        // The steps kept in force for a step that used it go with it
        kept.forEach(this::retireStep);
        history.supersede(action,
            () -> { unretireStep(idx); kept.forEach(this::unretireStep); annotationStepIndex.put(uuid, idx); refreshManualAnnotationCount(); },
            () -> { retireStep(idx); kept.forEach(this::retireStep); annotationStepIndex.remove(uuid); refreshManualAnnotationCount(); });
        ActivityLog.add("Annotation deleted: " + roiName + " (removed from meta-script)");
        CaptureEvents.captured(CaptureEvents.ANNOTATION, "Annotation deleted: " + roiName, null, action);
        refreshManualAnnotationCount();
        if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
    }

    // ── Retire helper ─────────────────────────────────────────────────────────

    private void retireStep(int idx) {
        JsonObject j = capturedSteps.get(idx);
        j.addProperty("deleted", true);
        if (j.has("script_fragment") && !j.get("script_fragment").isJsonNull()) {
            deletedFragments.add(j.get("script_fragment").getAsString());
        }
        notifyChanged();
    }

    /** The action that retired it was undone in QuPath: the step is in force again. */
    private void unretireStep(int idx) {
        if (idx < 0 || idx >= capturedSteps.size()) return;
        JsonObject j = capturedSteps.get(idx);
        j.remove("deleted");
        if (j.has("script_fragment") && !j.get("script_fragment").isJsonNull()) {
            deletedFragments.remove(j.get("script_fragment").getAsString());
        }
        notifyChanged();
    }

    /**
     * Retires the previous captured step for the same annotation (if any), keeping only the
     * latest geometry/position per object active for export — same intent as the
     * {@code retireStep(existingIdx)} calls in {@link #captureManualAnnotation}/
     * {@link #refreshAnnotationCapture}, but driven from here instead, where it's actually safe.
     *
     * Those two methods read {@code annotationStepIndex.get(uuid)} — set by a PREVIOUS call to
     * {@code capturedSteps.size() - 1} — and reuse that value later. That's fine when calls are
     * spaced out, but during a fast click-and-drag (a rectangle/ellipse fires a CHANGE_OTHER
     * hierarchy event per intermediate frame — up to 200+ for one drag), reentrant/overlapping
     * calls can leave that bookkeeping pointing at a stale index, and every retirement attempt
     * then either targets the wrong entry or silently retires nothing. The exported `.qtrace`
     * ends up with every intermediate drag position still marked active, and replay recreates
     * the object once per frame instead of just at its final position.
     *
     * This runs inline in the loop that's the single place `capturedSteps` actually grows, so
     * "index of the step we just added" is never in question — no cross-call timing to get
     * wrong. Keyed by the 8-hex suffix already embedded in the fragment's `_obj_<suffix>`
     * variable name (see {@code buildAnnotationFragment}) rather than the full UUID, since that's
     * all a fragment exposes without re-parsing its embedded GeoJSON.
     */
    private void retirePreviousManualAnnotationStep(JsonObject json, int newIdx, long action) {
        if (!json.has("script_fragment") || json.get("script_fragment").isJsonNull()) return;
        java.util.regex.Matcher m = OBJ_VAR_SUFFIX.matcher(json.get("script_fragment").getAsString());
        if (!m.find()) return;
        String suffix = m.group(1);
        Integer prevIdx = manualAnnotationLatestIndex.put(suffix, newIdx);
        if (prevIdx == null) return;
        List<Integer> kept = keptAnnotationSteps.get(suffix);
        if (kept != null && kept.contains(prevIdx)) return; // a later step used it: it stays in force
        // Same object, new fragment: it stays out of the replay if its author took it out.
        ReplaySkip.copy(capturedSteps.get(prevIdx), json);
        retireStep(prevIdx);
        // Undone in QuPath (the move, the edit): the object is back where the previous step put it.
        int prev = prevIdx;
        history.supersede(action,
            () -> { unretireStep(prev); manualAnnotationLatestIndex.put(suffix, prev);
                    annotationStepIndex.replaceAll((u, i) -> i == newIdx ? prev : i); },
            () -> { retireStep(prev); manualAnnotationLatestIndex.put(suffix, newIdx);
                    annotationStepIndex.replaceAll((u, i) -> i == prev ? newIdx : i); });
    }

    // ── Manual annotation counter ─────────────────────────────────────────────

    private void refreshManualAnnotationCount() {
        // Only count annotations drawn *after* qTrace attached — those in annotationStepIndex.
        // Pre-existing annotations (snapshotAnnotationIds) are never tracked here.
        // Those whose step is in force: one QuPath's Undo took back is not in the record.
        manualAnnotationCount = (int) annotationStepIndex.values().stream()
            .filter(i -> i >= 0 && i < capturedSteps.size() && QTraceExporter.inForce(capturedSteps.get(i))).count();
    }

    // ── Getters (consumed by Phase 3) ────────────────────────────────────────

    public List<JsonObject> getCapturedSteps()            { return Collections.unmodifiableList(capturedSteps); }
    public int              getPreExistingStepCount()     { return preExistingStepCount; }
    public String           getImageHash()                { return imageHash; }
    public ImageData<BufferedImage> getCurrentImageData() { return currentImageData; }
    public int              getManualAnnotationCount()    { return manualAnnotationCount; }
    public boolean          hasSteps()                    { return !capturedSteps.isEmpty(); }
    public boolean          hasNewSteps()                 { return getStepCount() > preExistingStepCount; }
    /** The steps the panel counts and the stamp reminder compares: those QuPath's Undo has not taken back. */
    public int              getStepCount()                { return QTraceExporter.countStepsNotUndone(capturedSteps); }
    /** How many changes the capture went through, never going back: equal at two moments means nothing changed between. */
    public long             getChangeCount()              { return changes.now(); }
    public QuPathGUI        getQuPath()                   { return qupath; }
    /** A script run from the editor is one action, whatever it writes: sealed when it ends. */
    public void setScriptRunning(boolean b) {
        if (b) history.seal();
        scriptRunning = b;
        if (!b) scheduleSeal();
    }

    /** False when QuPath's undo stack could not be read: the record then never says an action was undone. */
    public boolean isUndoFollowed() { return undoFollowed; }
    public Set<UUID>        getSessionAnnotationIds()     { return Collections.unmodifiableSet(annotationStepIndex.keySet()); }

    // ── Replay recording (driven by the Compliance Player's ReplayRecorder) ─────

    /** Source of the replay applied to this image (its .qtrace name/hash/id), or null outside a replay. */
    public JsonObject getReplayedFrom() { return replayedFrom; }

    /**
     * Marks the start of a replay on the attached image. Unless {@code keepHistory} (the image
     * had saved data, or was already open with possibly unsaved work), everything captured so
     * far is left out of the exported session ({@code replay_excluded}): on a never-opened
     * image those are QuPath's own first-open steps (e.g. "Set image type"), not instructions.
     */
    public void markReplayStart(JsonObject replayedFrom, boolean keepHistory) {
        this.replayedFrom = replayedFrom;
        CaptureEvents.captured(CaptureEvents.REPLAY, CaptureEvents.replayText(replayedFrom), replayedFrom);
        if (keepHistory) return;
        for (JsonObject step : capturedSteps) step.addProperty("replay_excluded", true);
    }

    /**
     * Takes an instruction out of the replay, or puts it back — it stays in the trace either
     * way ({@link ReplaySkip}). True when the capture changed. FX thread.
     */
    public boolean setReplaySkip(String fragment, boolean skip) {
        int changed = ReplaySkip.set(capturedSteps, fragment, skip,
            QTraceController.currentContributor(), Instant.now());
        if (changed > 0) notifyChanged();
        return changed > 0;
    }

    /** Carries over the replay choices already recorded in this image's .qtrace (QuPath's history has none). */
    public void inheritReplaySkip(JsonObject qtraceRoot) {
        ReplaySkip.inherit(capturedSteps, qtraceRoot);
    }

    /**
     * Defers workflow capture while replay instruction {@code sourceIndex} runs; its objects
     * are also not captured as manual annotations (same guard as a running script).
     */
    private String replayKind; // what the running replay instruction is, for CaptureEvents.started

    public void beginReplayStep(int sourceIndex) {
        beginReplayStep(sourceIndex, null);
    }

    /** @param command the replayed instruction's title, so a view shows what is running; null for setup */
    public void beginReplayStep(int sourceIndex, String command) {
        history.seal(); // each replayed instruction is an action of its own
        scriptRunning   = true;
        replayStepIndex = sourceIndex;
        replayKind      = CaptureEvents.kindOfStep(command);
        CaptureEvents.started(replayKind, command != null ? command : "Preparing the replay");
    }

    /** Captures what the instruction left in the workflow, tagged {@code replayed_step}. */
    public void endReplayStep() {
        Integer idx = replayStepIndex;
        replayStepIndex = null;
        scriptRunning   = false;
        Instant since = replayKind != null ? CaptureEvents.runningSince(replayKind) : null;
        if (replayKind != null) CaptureEvents.finished(replayKind);
        replayKind = null;
        if (currentImageData == null || idx == null) return;
        List<WorkflowStep> steps = currentImageData.getHistoryWorkflow().getSteps();
        // A failed instruction's partial entries were removed — never index past the end.
        if (lastKnownStepCount > steps.size()) lastKnownStepCount = steps.size();
        captureNewSteps(steps, idx, since);
    }

    public Set<String> getDeletedFragments() {
        return Collections.unmodifiableSet(deletedFragments);
    }

    public List<JsonObject> getManualDetectionCorrections() {
        return Collections.unmodifiableList(manualDetectionCorrections);
    }

    public List<JsonObject> getManualAnnotationCorrections() {
        return Collections.unmodifiableList(manualAnnotationCorrections);
    }

    // ── Detection correction tracking ─────────────────────────────────────────

    private void scheduleDetectionBatch() {
        lastDetectionEventTime = System.currentTimeMillis();
        if (detectionBatchPending) return;
        detectionBatchAction = history.beyondDrawing();
        detectionBatchPending = true;
        Thread t = new Thread(() -> {
            try {
                while (System.currentTimeMillis() - lastDetectionEventTime < DETECTION_BATCH_WINDOW_MS)
                    Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            Platform.runLater(this::processDetectionBatch);
        }, "qtrace-detection-batch");
        t.setDaemon(true);
        t.start();
    }

    private void processDetectionBatch() {
        detectionBatchPending = false;
        if (pendingRemovedDetections.isEmpty()) {
            pendingAddedDetections.clear();
            return;
        }
        List<JsonObject> removed = new ArrayList<>(pendingRemovedDetections);
        List<JsonObject> added   = new ArrayList<>(pendingAddedDetections);
        pendingRemovedDetections.clear();
        pendingAddedDetections.clear();

        String type   = added.isEmpty() ? "deletion" : "split";
        String author = QTraceController.currentContributor();
        long action   = detectionBatchAction;

        if (QTraceConfig.get().isPromptDetectionNote()) {
            showDetectionNoteDialog(type, removed.size(), added.size(),
                note -> recordDetectionCorrection(type, removed, added, author, note, action));
        } else {
            recordDetectionCorrection(type, removed, added, author, "", action);
        }
    }

    private void recordDetectionCorrection(String type, List<JsonObject> removed,
                                            List<JsonObject> added, String author, String note, long action) {
        JsonObject record = new JsonObject();
        record.addProperty("type",      type);
        record.addProperty("timestamp", Instant.now().toString());
        record.addProperty("author",    author);
        record.addProperty("n_deleted", removed.size());
        record.addProperty("n_created", added.size());
        if (note != null && !note.isBlank()) record.addProperty("note", note);

        JsonArray deletedArr = new JsonArray();
        removed.forEach(deletedArr::add);
        record.add("deleted", deletedArr);

        if (!added.isEmpty()) {
            JsonArray addedArr = new JsonArray();
            added.forEach(addedArr::add);
            record.add("created", addedArr);
        }

        history.hold(action, record);
        changes.bump();
        manualDetectionCorrections.add(record);
        scheduleSeal();
        notifyChanged();
        if (panel != null) panel.setRecordReady(true);

        String msg = type.equals("split")
            ? "Detection split: " + removed.size() + " → " + added.size() + " fragment(s)"
            : "Detection" + (removed.size() > 1 ? "s" : "") + " deleted: " + removed.size();
        if (note != null && !note.isBlank()) msg += " — " + note;
        ActivityLog.add(msg);
        CaptureEvents.captured(CaptureEvents.CORRECTION, msg, CaptureEvents.scalars(record), action);
    }

    // ── Annotation correction tracking ──────────────────────────────────────

    private void scheduleAnnotationBatch() {
        lastAnnotationEventTime = System.currentTimeMillis();
        if (annotationBatchPending) return;
        annotationBatchAction = history.beyondDrawing();
        annotationBatchPending = true;
        Thread t = new Thread(() -> {
            try {
                while (System.currentTimeMillis() - lastAnnotationEventTime < DETECTION_BATCH_WINDOW_MS)
                    Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            Platform.runLater(this::processAnnotationBatch);
        }, "qtrace-annotation-batch");
        t.setDaemon(true);
        t.start();
    }

    private void processAnnotationBatch() {
        annotationBatchPending = false;
        if (pendingRemovedAnnotations.isEmpty()) return;

        List<JsonObject> removed = new ArrayList<>(pendingRemovedAnnotations);
        pendingRemovedAnnotations.clear();

        String author = QTraceController.currentContributor();
        long action   = annotationBatchAction;

        if (QTraceConfig.get().isPromptDetectionNote()) {
            String heading = removed.size() + " annotation" + (removed.size() > 1 ? "s" : "") + " manually deleted";
            showCorrectionNoteDialog("qTrace — Annotation correction", heading,
                note -> recordAnnotationCorrection(removed, author, note, action));
        } else {
            recordAnnotationCorrection(removed, author, "", action);
        }
    }

    private void recordAnnotationCorrection(List<JsonObject> removed, String author, String note, long action) {
        JsonObject record = new JsonObject();
        record.addProperty("type",      "deletion");
        record.addProperty("timestamp", Instant.now().toString());
        record.addProperty("author",    author);
        record.addProperty("n_deleted", removed.size());
        if (note != null && !note.isBlank()) record.addProperty("note", note);

        JsonArray deletedArr = new JsonArray();
        removed.forEach(deletedArr::add);
        record.add("deleted", deletedArr);

        history.hold(action, record);
        changes.bump();
        manualAnnotationCorrections.add(record);
        scheduleSeal();
        notifyChanged();
        if (panel != null) panel.setRecordReady(true);

        String msg = "Annotation" + (removed.size() > 1 ? "s" : "") + " deleted: " + removed.size();
        if (note != null && !note.isBlank()) msg += " — " + note;
        ActivityLog.add(msg);
        CaptureEvents.captured(CaptureEvents.CORRECTION, msg, CaptureEvents.scalars(record), action);
    }

    private void showDetectionNoteDialog(String type, int nDeleted, int nAdded,
                                          Consumer<String> onDone) {
        String heading = type.equals("split")
            ? nDeleted + " detection" + (nDeleted > 1 ? "s" : "") + " split into "
                + nAdded + " fragment" + (nAdded > 1 ? "s" : "")
            : nDeleted + " detection" + (nDeleted > 1 ? "s" : "") + " manually deleted";

        showCorrectionNoteDialog("qTrace — Detection correction", heading, onDone);
    }

    private void showCorrectionNoteDialog(String dialogTitle, String heading, Consumer<String> onDone) {
        Stage dlg = new Stage();
        dlg.initOwner(qupath.getStage());
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle(dialogTitle);
        dlg.setResizable(false);

        Label headLbl = new Label(heading);
        Theme.text(headLbl, "-qt-text-main");
        headLbl.setFont(Font.font("System", FontWeight.BOLD, 13));

        Label promptLbl = new Label("Note (optional) — e.g. \"merged artifact, two clearly distinct nuclei\"");
        Theme.text(promptLbl, "-qt-text-sub");
        promptLbl.setFont(Font.font("System", 11));
        promptLbl.setWrapText(true);

        TextField noteFld = new TextField();
        noteFld.setPromptText("Add a justification…");
        noteFld.setPrefWidth(380);
        noteFld.setStyle(
            "-fx-background-color: -qt-bg-surface;"
          + "-fx-text-fill: -qt-text-main;"
          + "-fx-prompt-text-fill: -qt-text-muted;"
          + "-fx-border-color: -qt-border;"
          + "-fx-border-radius: 4;"
          + "-fx-background-radius: 4;"
        );

        Button btnSave = new Button("Save");
        btnSave.setFont(Font.font("System", FontWeight.BOLD, 12));
        btnSave.setPadding(new Insets(5, 16, 5, 16));
        btnSave.setStyle(
            "-fx-background-color: -qt-blue;"
          + "-fx-text-fill: -qt-bg-base;"
          + "-fx-background-radius: 6;"
          + "-fx-cursor: hand;"
        );

        Button btnSkip = new Button("Skip");
        btnSkip.setFont(Font.font("System", 12));
        Theme.text(btnSkip, "-qt-text-sub");
        btnSkip.setStyle("-fx-background-color: transparent; -fx-cursor: hand; -fx-border-color: transparent;");

        HBox btnRow = new HBox(8, btnSkip, btnSave);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(10, headLbl, promptLbl, noteFld, btnRow);
        root.setPadding(new Insets(20));
        root.setStyle("-fx-background-color: -qt-bg-base;");
        root.setPrefWidth(420);

        btnSave.setOnAction(e -> { dlg.close(); onDone.accept(noteFld.getText().strip()); });
        btnSkip.setOnAction(e -> { dlg.close(); onDone.accept(""); });
        noteFld.setOnAction(e -> { dlg.close(); onDone.accept(noteFld.getText().strip()); });

        dlg.setScene(new Scene(root));
        dlg.showAndWait();
    }

    private JsonObject serializeDetectionEvent(PathObject obj) {
        JsonObject j = new JsonObject();
        j.addProperty("uuid",  obj.getID().toString());
        j.addProperty("name",  obj.getName() != null ? obj.getName() : "");
        j.addProperty("class", obj.getPathClass() != null ? obj.getPathClass().getName() : "(unclassified)");
        var roi = obj.getROI();
        if (roi != null) {
            j.addProperty("roi_type",     roi.getRoiName());
            j.addProperty("centroid_x",   roi.getCentroidX());
            j.addProperty("centroid_y",   roi.getCentroidY());
            j.addProperty("bounds_x",     roi.getBoundsX());
            j.addProperty("bounds_y",     roi.getBoundsY());
            j.addProperty("bounds_width",  roi.getBoundsWidth());
            j.addProperty("bounds_height", roi.getBoundsHeight());
        }
        return j;
    }

    /**
     * Re-serializes every tracked annotation with its CURRENT state (name, class,
     * color, description, locked) and updates capturedSteps if anything changed.
     *
     * Called by QTraceController just before MetaScriptGenerator runs.
     * This is a pull-based fallback for QuPath UI actions that don't consistently
     * fire OTHER_STRUCTURE_CHANGE (e.g. setting name, description, color via panel).
     */
    /**
     * Full reset: a plain {@link #resetCapture()} plus everything it leaves behind, so the past
     * cannot come back. QuPath's own history workflow of the image (what {@link #attach} re-imports
     * as "prior contributor" steps) is emptied, and so is the classifier, import, class-list,
     * display and measurement-map memory, the pending corrections and the replay origin.
     */
    public void fullReset() {
        if (currentImageData == null) return;
        var history = currentImageData.getHistoryWorkflow();
        history.removeWorkflowListener(this); // emptying it is not something the user did
        history.clear();
        history.addWorkflowListener(this);

        knownClassifiers.clear();
        knownObjectClassifiers.clear();
        lastObjectClassifierRaw.clear();
        knownImportedFiles.clear();
        importCounter = 0;
        measurementMapRecords.clear();
        displaySettingsRecords.clear();
        classListRecords.clear();
        manualDetectionCorrections.clear();
        pendingRemovedDetections.clear();
        pendingAddedDetections.clear();
        manualAnnotationCorrections.clear();
        pendingRemovedAnnotations.clear();
        replayedFrom    = null;
        replayStepIndex = null;
        resetCapture();
    }

    /**
     * Clears all captured history and restarts tracking from the current workflow
     * position. All annotations currently in the hierarchy become "pre-existing"
     * (they will not be re-captured as new). The classifier watcher keeps running.
     */
    public void resetCapture() {
        if (currentImageData == null) return;
        pauses = freshPauses();

        capturedSteps.clear();
        history.forget(); // an Undo after Reset changes nothing recorded
        annotationActionOf.clear();
        annotationAdded.clear();
        annotationStepIndex.clear();
        manualAnnotationLatestIndex.clear();
        keptAnnotationSteps.clear();
        annotationMoveDebouncePending.clear();
        annotationMoveLastEventTime.clear();
        deletedFragments.clear();
        cellIntensityRecords.clear();
        preExistingStepCount  = 0;
        manualAnnotationCount = 0;

        // Promote all current annotations to "pre-existing" so they are not re-captured
        snapshotAnnotationIds.clear();
        currentImageData.getHierarchy().getAnnotationObjects()
            .forEach(o -> snapshotAnnotationIds.add(o.getID()));

        // Track only steps added from this point forward
        lastKnownStepCount = currentImageData.getHistoryWorkflow().size();

        if (panel != null) panel.updateStepCount(0, 0, 0);
        if (panel != null) panel.setRecordReady(false);
        ActivityLog.add("— Reset — history cleared. Tracking from this point forward.");
        CaptureEvents.forgetRecent();
        CaptureEvents.captured(CaptureEvents.RESET, "Reset — tracking from this point forward", null);
        notifyChanged();
    }

    // ── Live draft (autosave / crash recovery) ───────────────────────────────

    /**
     * Deep copy of everything needed to resume this capture — written to the live draft.
     * Must run on the JavaFX thread (where the capture state is mutated); the copy can then
     * be serialized on any thread.
     */
    public io.qtrace.draft.CaptureState snapshotState() {
        var s = new io.qtrace.draft.CaptureState();
        capturedSteps.forEach(j -> s.capturedSteps.add(j.deepCopy()));
        s.annotationStepIndex.putAll(annotationStepIndex);
        s.manualAnnotationLatestIndex.putAll(manualAnnotationLatestIndex);
        s.snapshotAnnotationIds.addAll(snapshotAnnotationIds);
        s.deletedFragments.addAll(deletedFragments);
        manualDetectionCorrections.forEach(j -> s.manualDetectionCorrections.add(j.deepCopy()));
        pendingRemovedDetections.forEach(j -> s.pendingRemovedDetections.add(j.deepCopy()));
        pendingAddedDetections.forEach(j -> s.pendingAddedDetections.add(j.deepCopy()));
        manualAnnotationCorrections.forEach(j -> s.manualAnnotationCorrections.add(j.deepCopy()));
        pendingRemovedAnnotations.forEach(j -> s.pendingRemovedAnnotations.add(j.deepCopy()));
        s.knownClassifiers.putAll(knownClassifiers);
        knownObjectClassifiers.forEach(j -> s.knownObjectClassifiers.add(j.deepCopy()));
        s.knownImportedFiles.putAll(knownImportedFiles);
        s.currentAlignment = currentAlignment;
        s.measurementMapRecords.addAll(measurementMapRecords);
        s.displaySettingsRecords.addAll(displaySettingsRecords);
        s.classListRecords.addAll(classListRecords);
        s.cellIntensityRecords.putAll(cellIntensityRecords);
        s.replayedFrom          = replayedFrom != null ? replayedFrom.deepCopy() : null;
        s.lastKnownStepCount    = lastKnownStepCount;
        s.preExistingStepCount  = preExistingStepCount;
        s.manualAnnotationCount = manualAnnotationCount;
        s.importCounter         = importCounter;
        s.imageHash             = imageHash;
        s.capturePauses         = pauses.isEmpty() ? null : pauses.toJson();
        return s;
    }

    /**
     * Resumes a capture from a draft after a crash. Called right after {@link #attach} on the
     * restored image, it replaces what attach() captured retroactively with the exact
     * pre-crash state; watchers and listeners set up by attach() keep running.
     */
    public void restoreState(io.qtrace.draft.CaptureState s) {
        if (currentImageData == null) return;
        pauses = CapturePauses.fromJson(s.capturePauses);
        capturedSteps.clear();
        capturedSteps.addAll(s.capturedSteps);
        annotationStepIndex.clear();
        annotationStepIndex.putAll(s.annotationStepIndex);
        manualAnnotationLatestIndex.clear();
        keptAnnotationSteps.clear();
        manualAnnotationLatestIndex.putAll(s.manualAnnotationLatestIndex);
        snapshotAnnotationIds.clear();
        snapshotAnnotationIds.addAll(s.snapshotAnnotationIds);
        deletedFragments.clear();
        deletedFragments.addAll(s.deletedFragments);
        manualDetectionCorrections.clear();
        manualDetectionCorrections.addAll(s.manualDetectionCorrections);
        pendingRemovedDetections.clear();
        pendingRemovedDetections.addAll(s.pendingRemovedDetections);
        pendingAddedDetections.clear();
        pendingAddedDetections.addAll(s.pendingAddedDetections);
        manualAnnotationCorrections.clear();
        manualAnnotationCorrections.addAll(s.manualAnnotationCorrections);
        pendingRemovedAnnotations.clear();
        pendingRemovedAnnotations.addAll(s.pendingRemovedAnnotations);
        knownClassifiers.clear();
        knownClassifiers.putAll(s.knownClassifiers);
        knownObjectClassifiers.clear();
        lastObjectClassifierRaw.clear();
        knownObjectClassifiers.addAll(s.knownObjectClassifiers);
        knownImportedFiles.clear();
        knownImportedFiles.putAll(s.knownImportedFiles);
        if (s.currentAlignment != null) currentAlignment = s.currentAlignment;
        measurementMapRecords.clear();
        measurementMapRecords.addAll(s.measurementMapRecords);
        displaySettingsRecords.clear();
        displaySettingsRecords.addAll(s.displaySettingsRecords);
        classListRecords.clear();
        classListRecords.addAll(s.classListRecords);
        cellIntensityRecords.clear();
        cellIntensityRecords.putAll(s.cellIntensityRecords);
        replayedFrom          = s.replayedFrom;
        // QuPath's undo stack did not survive the crash: what was undone can never be redone.
        List<JsonObject> held = new ArrayList<>(capturedSteps);
        held.addAll(manualDetectionCorrections);
        held.addAll(manualAnnotationCorrections);
        history.restore(held);
        // The restored image's workflow is the one the draft was taken with, so the step
        // cursor lines up; clamp in case the snapshot is older than the state.
        lastKnownStepCount    = Math.min(s.lastKnownStepCount, currentImageData.getHistoryWorkflow().size());
        preExistingStepCount  = s.preExistingStepCount;
        manualAnnotationCount = s.manualAnnotationCount;
        importCounter         = s.importCounter;
        if (imageHash == null && s.imageHash != null) imageHash = s.imageHash;

        if (panel != null) panel.updateStepCount(getStepCount(), preExistingStepCount, manualAnnotationCount);
        if (panel != null) panel.setRecordReady(!capturedSteps.isEmpty());
        ActivityLog.add("Capture restored from the live draft — " + capturedSteps.size() + " steps.");
    }

    public void refreshAllAnnotationCaptures() {
        if (currentImageData == null || annotationStepIndex.isEmpty()) return;
        for (UUID uuid : new ArrayList<>(annotationStepIndex.keySet())) {
            currentImageData.getHierarchy().getAnnotationObjects().stream()
                .filter(a -> a.getID().equals(uuid))
                .findFirst()
                .ifPresent(this::refreshAnnotationCapture);
        }
    }

    public Map<String, ClassifierRecord> getKnownClassifiers() {
        return Collections.unmodifiableMap(knownClassifiers);
    }

    // ── Imported object files (File > Import objects from file) ────────────────

    /** Toggled around the hooked import call so the generic ADDED handler doesn't
     *  also capture each incoming object as a separate "Manual annotation". */
    public void setImportInProgress(boolean inProgress) { this.importInProgress = inProgress; }

    public Map<String, ImportedObjectFileRecord> getImportedFiles() {
        return Collections.unmodifiableMap(knownImportedFiles);
    }

    /**
     * Records a completed "Import objects from file" event: caches the file's bytes
     * (so a later cloud push doesn't depend on the original path still existing),
     * and adds a single scriptable step to the workflow history so it flows through
     * the normal capturedSteps pipeline like any other step.
     */
    public void recordFileImport(java.io.File file, int objectCount, ImportContext declared) {
        if (currentImageData == null || file == null) return;
        if (pauses.isPaused()) { pauses.missedChange("file import", 1); return; }
        try {
            byte[] rawBytes = Files.readAllBytes(file.toPath());
            String sha256   = computeSha256Bytes(rawBytes);
            String user     = QTraceController.currentContributor();

            importCounter++;
            String imageBase = currentImageData.getServer().getMetadata().getName()
                .replaceAll("[^a-zA-Z0-9._-]", "_");
            String origExt = file.getName().contains(".")
                ? file.getName().substring(file.getName().lastIndexOf('.'))
                : "";
            String companionFilename = imageBase + ".import_" + importCounter + origExt;

            List<ImportAttachment> attachments = new ArrayList<>();
            for (java.io.File gen : declared.generatorFiles()) {
                byte[] genBytes = Files.readAllBytes(gen.toPath());
                attachments.add(new ImportAttachment(gen.getName(),
                    ImportAttachment.companionFilename(companionFilename, attachments.size() + 1, gen.getName()),
                    computeSha256Bytes(genBytes), genBytes));
            }

            ImportedObjectFileRecord record = new ImportedObjectFileRecord(
                file.getName(), companionFilename, file.getAbsolutePath(),
                rawBytes, sha256, objectCount, Instant.now(), user, declared.context(), attachments);
            knownImportedFiles.put(companionFilename, record);
            notifyChanged();

            String contextComment = declared.context().lines()
                .map(l -> "// Context: " + l + "\n").collect(Collectors.joining());
            String fragment =
                "// Replay: import objects from file (" + record.name + ")\n" + contextComment +
                "def _srcDir_" + importCounter + " = (binding.hasVariable('_qtraceSourceDir')) ? binding.getVariable('_qtraceSourceDir') : null\n" +
                "def _importFile_" + importCounter + " = _srcDir_" + importCounter
                    + " ? new File(_srcDir_" + importCounter + " as String, \"" + companionFilename + "\") : null\n" +
                "if (_importFile_" + importCounter + " != null && _importFile_" + importCounter + ".exists()) {\n" +
                "    def _importedObjs_" + importCounter + " = qupath.lib.io.PathIO.readObjects(_importFile_" + importCounter + ")\n" +
                "    addObjects(_importedObjs_" + importCounter + ")\n" +
                "    println \"Imported \" + _importedObjs_" + importCounter + ".size() + \" objects from " + companionFilename + "\"\n" +
                "} else {\n" +
                "    println \"WARNING: import companion file not found for replay: " + companionFilename + "\"\n" +
                "}";

            var step = new DefaultScriptableWorkflowStep("Import objects from file: " + record.name, fragment);
            currentImageData.getHistoryWorkflow().addStep(step);

            if (panel != null) {
                ActivityLog.add("[Import] " + record.name + " — " + objectCount + " object(s), sha256 "
                    + sha256.substring(0, 16) + "..." + (attachments.isEmpty() ? ""
                        : ", " + attachments.size() + " generator file(s)"));
            }
        } catch (Exception e) {
            ActivityLog.add("WARNING: could not capture file import — " + e.getMessage());
        }
    }

    public List<JsonObject> getKnownObjectClassifiers() {
        return Collections.unmodifiableList(knownObjectClassifiers);
    }

    /** Worst-case ClassifierFidelity across all known classifiers. HIGH if none. */
    public ClassifierFidelity computeClassifierFidelity() {
        return knownClassifiers.values().stream()
            .map(ClassifierRecord::fidelity)
            .reduce(ClassifierFidelity.HIGH, ClassifierFidelity::worst);
    }

    // ── Alignment watcher (v0.5.19 / v0.5.20) ────────────────────────────────

    /** Called on attach() and every 500 ms by the watcher — must run on JavaFX thread. */
    private void snapshotAlignment() {
        if (currentImageData == null) return;
        var server = currentImageData.getServer();

        // ── Path A: QuPath built-in AffineTransformImageServer ────────────────
        if (server instanceof AffineTransformImageServer ats) {
            AffineTransform at = ats.getTransform();
            double[] matrix = new double[6];
            at.getMatrix(matrix);
            if (currentAlignment != null
                    && "AffineServer".equals(currentAlignment.captureSource)
                    && Arrays.equals(matrix, currentAlignment.matrix)) return;

            String movingName = server.getMetadata().getName();
            String movingUri  = "";
            String refName    = "(wrapped server name not available)";
            String refUri     = "";
            try {
                var getWrapped = ats.getClass().getSuperclass()
                    .getDeclaredMethod("getWrappedServer");
                getWrapped.setAccessible(true);
                @SuppressWarnings("unchecked")
                var wrapped = (qupath.lib.images.servers.ImageServer<java.awt.image.BufferedImage>)
                    getWrapped.invoke(ats);
                refName  = wrapped.getMetadata().getName();
                refUri   = wrapped.getURIs().isEmpty() ? ""
                    : wrapped.getURIs().iterator().next().toString();
                var uris = currentImageData.getServer().getURIs();
                if (!uris.isEmpty()) movingUri = uris.iterator().next().toString();
            } catch (Exception ignored) {}

            currentAlignment = new AlignmentRecord(
                Instant.now(), QTraceController.currentContributor(),
                "AffineServer", "AffineTransform2D",
                matrix, "java_affine",
                imageHash != null ? imageHash : "(pending)",
                movingName, movingUri,
                refName, refUri,
                null, null, null);
            ActivityLog.add("[Alignment] AffineServer detected — moving: " + movingName);
            ActivityLog.add("[Alignment] Matrix: " + Arrays.toString(matrix));
            CaptureEvents.captured(CaptureEvents.ALIGNMENT, "Alignment captured — moving: " + movingName,
                CaptureEvents.matrix(matrix), history.standalone());
            if (panel != null) panel.setRecordReady(true);
            return;
        }

        // ── If server changed away from AffineServer, clear that record ───────
        if (currentAlignment != null && "AffineServer".equals(currentAlignment.captureSource)) {
            currentAlignment = null;
            ActivityLog.add("[Alignment] AffineServer transform removed.");
        }

        // ── Path B: try to hook the Warpy Save/Create/Update buttons ─────────
        if (warpyHookedButtons.isEmpty()) {
            scanForWarpyWindow();
        } else {
            // Verify the Warpy window is still showing; if not, reset the hook
            boolean warpyOpen = Window.getWindows().stream()
                .filter(w -> w instanceof Stage)
                .map(w -> (Stage) w)
                .anyMatch(s -> s.isShowing()
                    && s.getTitle() != null
                    && s.getTitle().toLowerCase().contains("warpy"));
            if (!warpyOpen) {
                unhookWarpyPane();
                ActivityLog.add("[Alignment/Warpy] Dialog closed — hook released.");
            }
        }
    }

    private void startAlignmentWatcher() {
        if (alignmentWatcherThread != null && alignmentWatcherThread.isAlive()) return;
        alignmentWatcherThread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(500);
                    Platform.runLater(this::snapshotAlignment);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "qtrace-alignment-watcher");
        alignmentWatcherThread.setDaemon(true);
        alignmentWatcherThread.start();
    }

    private void stopAlignmentWatcher() {
        if (alignmentWatcherThread != null) {
            alignmentWatcherThread.interrupt();
            alignmentWatcherThread = null;
        }
    }

    public AlignmentRecord getAlignmentRecord() { return currentAlignment; }

    // ── Measurement maps hook ────────────────────────────────────────────────
    // "Measurement maps" (Analyze/View > Measurement maps, Commands.createMeasurementMapDialog)
    // is a pure live-display action — QuPath never pushes anything to the history workflow for
    // it, so like Warpy alignment above, it's watched by polling for its Stage rather than via
    // the WorkflowListener mechanism. Never part of the replay script — provenance only.

    private volatile ListView<String>             measurementMapListView  = null;
    private volatile ComboBox<ColorMaps.ColorMap> measurementMapComboBox  = null;
    private final List<Slider>                    measurementMapSliders  = new ArrayList<>();

    public List<MeasurementMapRecord> getMeasurementMapRecords() {
        return Collections.unmodifiableList(measurementMapRecords);
    }

    private void startMeasurementMapWatcher() {
        if (measurementMapWatcherThread != null && measurementMapWatcherThread.isAlive()) return;
        measurementMapWatcherThread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(500);
                    Platform.runLater(this::scanForMeasurementMapWindow);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "qtrace-measurementmap-watcher");
        measurementMapWatcherThread.setDaemon(true);
        measurementMapWatcherThread.start();
    }

    private void stopMeasurementMapWatcher() {
        if (measurementMapWatcherThread != null) {
            measurementMapWatcherThread.interrupt();
            measurementMapWatcherThread = null;
        }
    }

    /**
     * Scans open JavaFX windows for QuPath's built-in "Measurement maps" dialog
     * (Commands.createMeasurementMapDialog) and locates its controls by scene-graph
     * traversal — MeasurementMapPane's fields (listMeasurements, sliderMin, sliderMax,
     * comboMapper) are private and not part of qTrace's own API, so this deliberately walks
     * the JavaFX Node tree by control type instead of importing that class. Teardown mirrors
     * the Warpy hook above: poll-based, driven by Stage.isShowing() rather than setOnHidden.
     * Wrapped defensively — if QuPath's internals ever change shape, this must never crash
     * the extension, only skip the capture.
     */
    private void scanForMeasurementMapWindow() {
        try {
            if (!measurementMapHooked) {
                for (var window : Window.getWindows()) {
                    if (!(window instanceof Stage stage)) continue;
                    if (!"Measurement maps".equals(stage.getTitle()) || !stage.isShowing()) continue;
                    if (stage.getScene() == null) continue;

                    measurementMapListView = findListView(stage.getScene().getRoot());
                    measurementMapComboBox = findColorMapCombo(stage.getScene().getRoot());
                    measurementMapSliders.clear();
                    findSliders(stage.getScene().getRoot(), measurementMapSliders);

                    if (measurementMapListView != null) {
                        measurementMapHooked = true;
                        ActivityLog.add("[MeasurementMap] Dialog detected — watching for selection.");
                    }
                    return;
                }
            } else {
                boolean stillOpen = Window.getWindows().stream()
                    .filter(w -> w instanceof Stage)
                    .map(w -> (Stage) w)
                    .anyMatch(s -> s.isShowing() && "Measurement maps".equals(s.getTitle()));
                if (!stillOpen) {
                    snapshotMeasurementMapState("Dialog closed");
                    measurementMapListView = null;
                    measurementMapComboBox = null;
                    measurementMapSliders.clear();
                    measurementMapHooked = false;
                }
            }
        } catch (Exception e) {
            ActivityLog.add("[MeasurementMap] WARNING: watcher error — " + e.getMessage());
            measurementMapHooked = false;
        }
    }

    /** Recursively searches a scene node for the first ListView (the measurement name list). */
    @SuppressWarnings("unchecked")
    private ListView<String> findListView(Node node) {
        if (node instanceof ListView<?> lv) return (ListView<String>) lv;
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                ListView<String> found = findListView(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Recursively searches a scene node for the first ComboBox (the colormap picker). */
    @SuppressWarnings("unchecked")
    private ComboBox<ColorMaps.ColorMap> findColorMapCombo(Node node) {
        if (node instanceof ComboBox<?> cb) return (ComboBox<ColorMaps.ColorMap>) cb;
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                ComboBox<ColorMaps.ColorMap> found = findColorMapCombo(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    /**
     * Collects every Slider in the scene, in traversal (declaration/layout) order.
     * MeasurementMapPane declares and lays out sliderMin before sliderMax, so by convention
     * here: first Slider found = min, second = max. Risk: if a future QuPath version reorders
     * them in the pane, this silently swaps min/max — there is no other way to identify them
     * since they aren't exposed by any public API.
     */
    private void findSliders(Node node, List<Slider> out) {
        if (node instanceof Slider s) out.add(s);
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable())
                findSliders(child, out);
        }
    }

    /** Snapshots the dialog's current selection into a MeasurementMapRecord, unless nothing was ever selected. */
    private void snapshotMeasurementMapState(String reason) {
        try {
            if (measurementMapListView == null) return;
            String measurement = measurementMapListView.getSelectionModel().getSelectedItem();
            if (measurement == null || measurement.isBlank()) return; // opened but nothing chosen
            String colormap = "(unknown)";
            if (measurementMapComboBox != null && measurementMapComboBox.getValue() != null)
                colormap = measurementMapComboBox.getValue().getName();
            double min = measurementMapSliders.size() > 0 ? measurementMapSliders.get(0).getValue() : Double.NaN;
            double max = measurementMapSliders.size() > 1 ? measurementMapSliders.get(1).getValue() : Double.NaN;
            if (pauses.isPaused()) { pauses.missedChange("measurement map", 1); return; }
            measurementMapRecords.add(new MeasurementMapRecord(measurement, colormap, min, max, Instant.now()));
            notifyChanged();
            ActivityLog.add("[MeasurementMap] " + reason + " — measurement: " + measurement
                + ", colormap: " + colormap + ", range: [" + min + ", " + max + "]");
            CaptureEvents.captured(CaptureEvents.DISPLAY, "Measurement map: " + measurement + " · " + colormap, null, history.standalone());
        } catch (Exception e) {
            ActivityLog.add("[MeasurementMap] WARNING: could not capture state — " + e.getMessage());
        }
    }

    // ── Class list ───────────────────────────────────────────────────────────────

    public List<ClassListRecord> getClassListRecords() {
        return Collections.unmodifiableList(classListRecords);
    }

    /** FX thread or not: the list is only read and listened to on the FX thread. */
    private void startClassListWatcher() {
        classListStarted = true;
        Platform.runLater(() -> {
            if (classListHooked) return;
            classListBaseline = classListSnapshot();
            classListProject = qupath.getProject();
            qupath.getAvailablePathClasses().addListener(classListListener);
            classListHooked = true;
        });
    }

    private void stopClassListWatcher() {
        // Never started without QuPath's window (headless replay, tests): no FX toolkit to ask.
        if (!classListStarted) return;
        classListStarted = false;
        Platform.runLater(() -> {
            qupath.getAvailablePathClasses().removeListener(classListListener);
            classListHooked = false;
        });
    }

    /** The class panel as it is now, without its "None" entry. */
    private List<ClassListRecord.Entry> classListSnapshot() {
        List<ClassListRecord.Entry> out = new ArrayList<>();
        for (qupath.lib.objects.classes.PathClass pc : qupath.getAvailablePathClasses()) {
            if (pc == null || pc.getName() == null) continue;
            out.add(new ClassListRecord.Entry(pc.toString(), pc.getColor()));
        }
        return out;
    }

    /** Records what the user changed in the class panel since the last look. FX thread. */
    private void classListChanged() {
        if (!classListHooked) return;
        try {
            List<ClassListRecord.Entry> now = classListSnapshot();
            // Another project (or none) was opened: its classes are not something the user did.
            if (qupath.getProject() != classListProject) {
                classListProject = qupath.getProject();
                classListBaseline = now;
                return;
            }
            List<ClassListRecord> changes = ClassListRecord.diff(classListBaseline, now, Instant.now());
            classListBaseline = now;
            if (pauses.isPaused()) { pauses.missedChange("class list", changes.size()); return; }
            for (ClassListRecord c : changes) {
                classListRecords.add(c);
                ActivityLog.add("[Classes] " + (ClassListRecord.ADD.equals(c.action) ? "Added — " : "Removed — ") + c.name);
                CaptureEvents.captured(CaptureEvents.DISPLAY,
                    (ClassListRecord.ADD.equals(c.action) ? "Class added: " : "Class removed: ") + c.name, null, history.standalone());
            }
        } catch (Exception e) {
            ActivityLog.add("[Classes] WARNING: could not read the class list — " + e.getMessage());
        }
    }

    public List<DisplaySettingsRecord> getDisplaySettingsRecords() {
        return Collections.unmodifiableList(displaySettingsRecords);
    }

    /** The key QuPath saves an image's display under in its ImageData ({@code ImageDisplay}'s class name). */
    static final String DISPLAY_PROPERTY = "qupath.lib.display.ImageDisplay";

    /** Listens to the recorded image's display from now on; what it shows once opened is the baseline. */
    private void startDisplaySettingsWatcher(ImageData<BufferedImage> imageData) {
        stopDisplaySettingsWatcher();
        DisplayCapture capture = new DisplayCapture(displaySettingsRecords);
        displayCapture = capture;
        displayWatched = imageData;
        imageData.addPropertyChangeListener(displayPropertyListener);
        // After QuPath has set the viewer's display for this image (its own saved one, or the
        // previous image's carried over by "Apply to similar images"): not something the user did.
        Platform.runLater(() -> {
            if (displayWatched != imageData) return;
            PathPrefs.viewerGammaProperty().addListener(displaySwitchListener);
            for (var v : qupath.getAllViewers()) {
                var d = v.getImageDisplay();
                if (d == null) continue;
                d.useGrayscaleLutProperty().addListener(displaySwitchListener);
                d.useInvertedBackgroundProperty().addListener(displaySwitchListener);
                displaysHooked.add(d);
            }
            capture.baseline(readDisplaySettings(imageData));
        });
    }

    private void stopDisplaySettingsWatcher() {
        ImageData<BufferedImage> watched = displayWatched;
        if (watched != null) watched.removePropertyChangeListener(displayPropertyListener);
        displayWatched = null;
        displayCapture = null;
        lastMissedDisplayChange = null;
        if (qupath == null) return;
        Platform.runLater(() -> {
            PathPrefs.viewerGammaProperty().removeListener(displaySwitchListener);
            for (var d : displaysHooked) {
                d.useGrayscaleLutProperty().removeListener(displaySwitchListener);
                d.useInvertedBackgroundProperty().removeListener(displaySwitchListener);
            }
            displaysHooked.clear();
        });
    }

    /** The recorded image's display just changed. FX thread. */
    /** True while a display is put on the image as found, not as this person's change. */
    private boolean displayAsFound;

    /**
     * Puts a display on the image that is not this person's change: what the image shows as it
     * opens (the Views module applying a chosen or followed view). Nothing is recorded; the display
     * becomes the baseline later changes are compared with. FX thread.
     */
    public void applyDisplayAsFound(Runnable apply) {
        displayAsFound = true;
        try {
            apply.run();
        } finally {
            displayAsFound = false;
        }
        ImageData<BufferedImage> image = displayWatched;
        DisplayCapture capture = displayCapture;
        DisplaySettingsRecord now = image != null && capture != null ? readDisplaySettings(image) : null;
        if (now != null) capture.baseline(now);
    }

    private void displayChanged() {
        ImageData<BufferedImage> image = displayWatched;
        DisplayCapture capture = displayCapture;
        if (image == null || capture == null || displayAsFound) return;
        try {
            DisplaySettingsRecord now = readDisplaySettings(image);
            if (now == null) return; // no viewer shows it
            if (pauses.isPaused()) {
                // A drag is one missed change, not hundreds.
                if (lastMissedDisplayChange == null
                        || Duration.between(lastMissedDisplayChange, now.timestamp).compareTo(DisplayCapture.BURST) >= 0)
                    pauses.missedChange("display settings", 1);
                lastMissedDisplayChange = now.timestamp;
                capture.baseline(now);
                return;
            }
            switch (capture.changed(now)) {
                case ADDED -> {
                    notifyChanged();
                    ActivityLog.add("[DisplaySettings] Changed - " + now.channels.size()
                        + " channel(s), gamma " + now.gamma);
                    CaptureEvents.captured(CaptureEvents.DISPLAY, "Display settings: " + now.channels.size()
                        + " channel(s), gamma " + now.gamma, null, history.standalone());
                }
                case UPDATED -> notifyChanged();
                case REMOVED -> {
                    notifyChanged();
                    ActivityLog.add("[DisplaySettings] Back to where it was - not recorded");
                }
                case NONE -> { }
            }
        } catch (Exception e) {
            ActivityLog.add("[DisplaySettings] WARNING: could not capture state — " + e.getMessage());
        }
    }

    /** The display of the image being recorded: as a viewer shows it now, else as it last showed it; null if unknown. */
    public DisplaySettingsRecord currentDisplaySettings() {
        ImageData<BufferedImage> image = currentImageData;
        // The viewers are read on the JavaFX thread only; elsewhere, what the capture last saw.
        DisplaySettingsRecord shown = image != null && Platform.isFxApplicationThread() ? readDisplaySettings(image) : null;
        if (shown != null) return shown;
        // Another image is already in the viewer (a session committed on switching images):
        // what this one showed last, as the capture knows it.
        DisplayCapture capture = displayCapture;
        return capture != null ? capture.current() : null;
    }

    /** {@code imageData}'s display as the viewer showing it has it, or null (no viewer, no channel). */
    private DisplaySettingsRecord readDisplaySettings(ImageData<BufferedImage> imageData) {
        if (qupath == null || imageData == null) return null;
        for (var viewer : qupath.getAllViewers()) {
            if (viewer.getImageData() != imageData) continue;
            var display = viewer.getImageDisplay();
            if (display == null) return null;
            List<DisplaySettingsRecord.ChannelSetting> channels = new ArrayList<>();
            var selected = display.selectedChannels();
            for (var ci : display.availableChannels()) {
                channels.add(new DisplaySettingsRecord.ChannelSetting(
                    ci.getName(), ci.getColor(), ci.getMinDisplay(), ci.getMaxDisplay(),
                    selected.contains(ci)));
            }
            if (channels.isEmpty()) return null;
            return new DisplaySettingsRecord(channels, viewer.getGamma(), display.useGrayscaleLuts(),
                display.useInvertedBackground(), Instant.now());
        }
        return null;
    }

    /** Runs on the FX thread: QuPath saves the display from a script's thread too. */
    private static void onFx(Runnable r) {
        if (Platform.isFxApplicationThread()) r.run(); else Platform.runLater(r);
    }

    // ── Warpy button hook (v0.5.21) ───────────────────────────────────────────

    /** Scans open JavaFX windows for the Warpy dialog and hooks its Save/Create/Update buttons. */
    private void scanForWarpyWindow() {
        for (var window : Window.getWindows()) {
            if (!(window instanceof Stage stage)) continue;
            String title = stage.getTitle();
            if (title != null && title.toLowerCase().contains("warpy") && stage.isShowing()) {
                if (stage.getScene() != null) {
                    // Find the TextArea (for reading value at save time)
                    warpyHookedTextArea = findWarpyTextArea(stage.getScene().getRoot());
                    // Hook the Save/Create/Update buttons
                    hookButtonsInScene(stage.getScene().getRoot());
                    if (!warpyHookedButtons.isEmpty()) {
                        ActivityLog.add("[Alignment/Warpy] Hooked " + warpyHookedButtons.size()
                            + " button(s) — capture fires on Save/Create/Update.");
                        return;
                    }
                }
            }
        }
    }

    /** Recursively searches a scene node for the first TextArea (any content — validated at capture time). */
    private TextArea findWarpyTextArea(Node node) {
        if (node instanceof TextArea ta) return ta;
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                TextArea found = findWarpyTextArea(child);
                if (found != null) return found;
            }
        }
        return null;
    }

    /** Recursively finds buttons matching Save / Create / Update / Apply and hooks them. */
    private void hookButtonsInScene(Node node) {
        if (node instanceof Button btn) {
            String t = btn.getText();
            if (t != null) {
                String lower = t.toLowerCase();
                if (lower.contains("save") || lower.contains("create")
                        || lower.contains("update") || lower.contains("apply")
                        || lower.contains("copy")) {
                    btn.addEventHandler(ActionEvent.ACTION, warpyButtonHandler);
                    warpyHookedButtons.add(btn);
                    ActivityLog.add("[Alignment/Warpy]   + hooked: '" + t + "'");
                }
            }
        }
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable())
                hookButtonsInScene(child);
        }
    }

    private void unhookWarpyPane() {
        for (Button btn : warpyHookedButtons)
            btn.removeEventHandler(ActionEvent.ACTION, warpyButtonHandler);
        warpyHookedButtons.clear();
        warpyHookedTextArea = null;
    }

    /** Called when the user clicks Save / Create / Update in the Warpy dialog. */
    private void onWarpySaveClicked(String text) {
        double[] matrix = parseWarpyMatrixText(text);
        if (matrix == null) return;
        if (pauses.isPaused()) { pauses.missedChange("alignment", 1); return; }
        if (currentAlignment != null
                && "WarpyTextArea".equals(currentAlignment.captureSource)
                && Arrays.equals(matrix, currentAlignment.matrix)) return;

        String movingName = "(unknown)";
        String movingUri  = "";
        if (currentImageData != null) {
            movingName = currentImageData.getServer().getMetadata().getName();
            var uris = currentImageData.getServer().getURIs();
            if (!uris.isEmpty()) movingUri = uris.iterator().next().toString();
        }

        currentAlignment = new AlignmentRecord(
            Instant.now(), QTraceController.currentContributor(),
            "WarpyTextArea", "WarpyAffine",
            matrix, "imglib2_rowmajor",
            imageHash != null ? imageHash : "(pending)",
            movingName, movingUri,
            "(reference image — see QuPath project)", "",
            null, null, null);
        ActivityLog.add("[Alignment/Warpy] Matrix captured — moving: " + movingName);
        CaptureEvents.captured(CaptureEvents.ALIGNMENT, "Warpy alignment captured — moving: " + movingName,
            CaptureEvents.matrix(matrix), history.standalone());
        if (panel != null) panel.setRecordReady(true);
    }

    /** Parses the 6-value matrix text shown in the Warpy dialog.
     *  Format: "NaN, -0.000, 47.17\n0.000, NaN, -61.15" — NaN at diagonal → 1.0. */
    private static double[] parseWarpyMatrixText(String text) {
        if (text == null || text.isBlank()) return null;
        String[] tokens = text.trim()
            .replaceAll("[\\r\\n]+", ",")
            .split("[,\\s]+");
        List<String> vals = new ArrayList<>();
        for (String t : tokens) { String s = t.trim(); if (!s.isEmpty()) vals.add(s); }
        if (vals.size() != 6) return null;
        double[] m = new double[6];
        for (int i = 0; i < 6; i++) {
            if (vals.get(i).equalsIgnoreCase("NaN")) {
                m[i] = (i == 0 || i == 4) ? 1.0 : 0.0;
            } else {
                try { m[i] = Double.parseDouble(vals.get(i)); }
                catch (NumberFormatException e) { return null; }
            }
        }
        return m;
    }

    /** Returns true if the text looks like a 2D affine matrix: exactly 6 number-or-NaN tokens. */
    private static boolean looksLikeAffineText(String text) {
        if (text == null || text.isBlank()) return false;
        String[] tokens = text.trim()
            .replaceAll("[\\r\\n]+", ",")
            .split("[,\\s]+");
        int count = 0;
        for (String t : tokens) {
            String s = t.trim();
            if (s.isEmpty()) continue;
            if (!s.equalsIgnoreCase("NaN")) {
                try { Double.parseDouble(s); }
                catch (NumberFormatException e) { return false; }
            }
            count++;
        }
        return count == 6;
    }

    // ── Warpy transform file watcher ─────────────────────────────────────────

    private void startWarpyFileWatcher() {
        var project = qupath.getProject();
        if (project == null || project.getPath() == null) return;
        Path watchDir = project.getPath().getParent();
        if (warpyFileWatcherThread != null && warpyFileWatcherThread.isAlive()) return;

        warpyFileWatcherThread = new Thread(() -> {
            try (WatchService ws = FileSystems.getDefault().newWatchService()) {
                watchDir.register(ws,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
                while (!Thread.currentThread().isInterrupted()) {
                    WatchKey key = ws.poll(500, TimeUnit.MILLISECONDS);
                    if (key == null) continue;
                    for (WatchEvent<?> ev : key.pollEvents()) {
                        if (ev.kind() == StandardWatchEventKinds.OVERFLOW) continue;
                        @SuppressWarnings("unchecked")
                        Path changed = watchDir.resolve(((WatchEvent<Path>) ev).context());
                        String fname = changed.getFileName().toString();
                        if (fname.matches("transform_\\d+_\\d+\\.json")) {
                            Thread.sleep(300);
                            Platform.runLater(() -> onWarpyTransformFile(changed));
                        }
                    }
                    if (!key.reset()) break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Platform.runLater(() -> { ActivityLog.add("[Warpy file watcher error] " + e.getMessage()); });
            }
        }, "qtrace-warpy-file-watcher");
        warpyFileWatcherThread.setDaemon(true);
        warpyFileWatcherThread.start();
    }

    private void stopWarpyFileWatcher() {
        if (warpyFileWatcherThread != null) {
            warpyFileWatcherThread.interrupt();
            warpyFileWatcherThread = null;
        }
    }

    /** Invoked on FX thread when a transform_TARGET_SOURCE.json file is written by Warpy. */
    private void onWarpyTransformFile(Path transformFile) {
        if (pauses.isPaused()) { pauses.missedChange("alignment", 1); return; }
        try {
            String fname = transformFile.getFileName().toString();
            java.util.regex.Matcher mat = java.util.regex.Pattern
                .compile("transform_(\\d+)_(\\d+)\\.json").matcher(fname);
            if (!mat.matches()) return;
            String targetId = mat.group(1);
            String sourceId = mat.group(2);

            String json = Files.readString(transformFile);
            double[] matrix = extractWarpyMatrixFromJson(json);
            if (matrix == null) {
                ActivityLog.add("[Warpy] Could not parse matrix from " + fname);
                return;
            }

            if (currentAlignment != null
                    && "WarpyFile".equals(currentAlignment.captureSource)
                    && Arrays.equals(matrix, currentAlignment.matrix)) return;

            // Resolve image names by looking up project entries
            String sourceName = "Image-" + sourceId;
            String sourceUri  = "";
            String targetName = "Image-" + targetId;
            String targetUri  = "";
            try {
                var proj = qupath.getProject();
                if (proj != null) {
                    var images = proj.getImageList();
                    for (int i = 0; i < images.size(); i++) {
                        var entry = images.get(i);
                        // Warpy "Image ID" is typically the list index (0-based)
                        if (String.valueOf(i).equals(sourceId)
                                || String.valueOf(entry.getID()).equals(sourceId)) {
                            sourceName = entry.getImageName();
                        }
                        if (String.valueOf(i).equals(targetId)
                                || String.valueOf(entry.getID()).equals(targetId)) {
                            targetName = entry.getImageName();
                        }
                    }
                }
            } catch (Exception ignored) {}

            currentAlignment = new AlignmentRecord(
                Instant.now(), QTraceController.currentContributor(),
                "WarpyFile", "WarpyAffine",
                matrix, "imglib2_rowmajor",
                imageHash != null ? imageHash : "(pending)",
                sourceName, sourceUri,
                targetName, targetUri,
                fname, sourceId, targetId);
            ActivityLog.add("[Alignment/Warpy] File: " + fname);
            ActivityLog.add("  Source: " + sourceName + "  →  Target: " + targetName);
            CaptureEvents.captured(CaptureEvents.ALIGNMENT, "Warpy alignment: " + sourceName + " → " + targetName,
                CaptureEvents.matrix(matrix), history.standalone());
            if (panel != null) panel.setRecordReady(true);
        } catch (Exception e) {
            ActivityLog.add("[Warpy file parse error] " + e.getMessage());
        }
    }

    /** Extracts a 6-element flat or 2×3 nested numeric array from a Warpy transform JSON. */
    private static double[] extractWarpyMatrixFromJson(String json) {
        try { return findSixElementMatrix(JsonParser.parseString(json)); }
        catch (Exception e) { return null; }
    }

    private static double[] findSixElementMatrix(JsonElement el) {
        if (el.isJsonArray()) {
            var arr = el.getAsJsonArray();
            // Flat 6-element array
            if (arr.size() == 6) {
                double[] m = new double[6];
                for (int i = 0; i < 6; i++) {
                    if (!arr.get(i).isJsonPrimitive()) return null;
                    double v = arr.get(i).getAsDouble();
                    m[i] = Double.isNaN(v) ? ((i == 0 || i == 4) ? 1.0 : 0.0) : v;
                }
                return m;
            }
            // Nested 2×3 array
            if (arr.size() == 2 && arr.get(0).isJsonArray() && arr.get(1).isJsonArray()) {
                var r0 = arr.get(0).getAsJsonArray();
                var r1 = arr.get(1).getAsJsonArray();
                if (r0.size() == 3 && r1.size() == 3) {
                    double[] m = new double[6];
                    for (int c = 0; c < 3; c++) {
                        double v0 = r0.get(c).getAsDouble();
                        double v1 = r1.get(c).getAsDouble();
                        m[c]     = Double.isNaN(v0) ? ((c == 0) ? 1.0 : 0.0) : v0;
                        m[c + 3] = Double.isNaN(v1) ? ((c == 1) ? 1.0 : 0.0) : v1;
                    }
                    return m;
                }
            }
            // Recurse into array elements
            for (var elem : arr) {
                double[] found = findSixElementMatrix(elem);
                if (found != null) return found;
            }
        } else if (el.isJsonObject()) {
            for (var entry : el.getAsJsonObject().entrySet()) {
                double[] found = findSixElementMatrix(entry.getValue());
                if (found != null) return found;
            }
        }
        return null;
    }

    public Map<String, CellIntensityRecord> getCellIntensityRecords() {
        return Collections.unmodifiableMap(cellIntensityRecords);
    }

    // ── Cell intensity classification detection ──────────────────────────────

    /**
     * Parses a workflow step script for a {@code setCellIntensityClassifications(...)} call
     * and records the measurement name + threshold values (1–3).
     * Last Apply per measurement name wins (map is keyed by measurement).
     */
    private void detectCellIntensityFromScript(String script) {
        if (script == null || script.isBlank()) return;
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("setCellIntensityClassifications\\s*\\(\\s*\"([^\"]+)\"\\s*,([^)]+)\\)")
            .matcher(script);
        if (!m.find()) return;
        String measurement = m.group(1);
        String[] parts = m.group(2).split(",");
        List<Double> values = new ArrayList<>();
        for (String part : parts) {
            try { values.add(Double.parseDouble(part.trim())); }
            catch (NumberFormatException ignored) {}
        }
        if (values.isEmpty()) return;
        double[] thresholds = new double[values.size()];
        for (int i = 0; i < values.size(); i++) thresholds[i] = values.get(i);
        cellIntensityRecords.put(measurement, new CellIntensityRecord(
            measurement, thresholds, Instant.now(),
            QTraceController.currentContributor()));
        ActivityLog.add("[Cell intensity] '" + measurement + "' → " + Arrays.toString(thresholds));
        notifyChanged();
    }

    // ── Classifier detection from workflow steps (PC-Load) ──────────────────

    /**
     * Scans a Groovy script fragment for string literals that match a classifier
     * JSON file in the project's pixel_classifiers directory.
     * Covers the "Load pixel classifier" dialog workflow (no file-write event fires).
     */
    private static final java.util.regex.Pattern QUOTED = java.util.regex.Pattern.compile("([\"'])([^\"'\r\n]{1,80})\\1");

    /**
     * The quoted strings of a script that can be a classifier's file name, in order, once each. Groovy quotes
     * them with ' or ". Only plain file-name-like candidates: no path separators, no unresolved interpolation
     * (${...}), no character invalid in a file name on Windows/macOS/Linux (colon, wildcards, control chars) -
     * such a candidate cannot be a classifier and would throw InvalidPathException out of Path.resolve().
     */
    static List<String> quotedNames(String script) {
        List<String> out = new ArrayList<>();
        if (script == null) return out;
        java.util.regex.Matcher m = QUOTED.matcher(script);
        while (m.find()) {
            String candidate = m.group(2);
            if (candidate.matches("[A-Za-z0-9 _.\\-]{1,80}") && !out.contains(candidate)) out.add(candidate);
        }
        return out;
    }

    private void detectClassifierFromScript(String script) {
        if (script == null || script.isBlank() || qupath == null) return;
        var project = qupath.getProject();
        if (project == null || project.getPath() == null) return;

        Path classifierDir = project.getPath().getParent()
            .resolve("classifiers").resolve("pixel_classifiers");
        if (!Files.exists(classifierDir)) return;

        for (String candidate : quotedNames(script)) {
            Path classifierFile;
            try {
                classifierFile = classifierDir.resolve(candidate + ".json");
            } catch (InvalidPathException e) {
                continue;
            }
            if (Files.exists(classifierFile) && !knownClassifiers.containsKey(candidate)) {
                ActivityLog.add("[PC load] '" + candidate + "' detected in workflow step — loading.");
                loadClassifierFromDisk(classifierFile, candidate);
            }
        }
    }

    /**
     * Registers an already-existing classifier file as a ClassifierRecord.
     * Used when the classifier was loaded (not trained) in the current session.
     * Skips training GeoJSON export (no training data available here).
     */
    private void loadClassifierFromDisk(Path classifierFile, String name) {
        try {
            byte[] rawBytes = Files.readAllBytes(classifierFile);
            String json     = new String(rawBytes, StandardCharsets.UTF_8);
            String sha256   = computeSha256Bytes(rawBytes);

            ClassifierRecord existing = knownClassifiers.get(name);
            if (existing != null && sha256.equals(existing.sha256)) return;

            ClassifierMeta meta  = parseClassifierMeta(json);
            String user          = QTraceController.currentContributor();
            String imgAtSave     = (imageHash != null) ? imageHash : "(pending)";

            ClassifierRecord record = new ClassifierRecord(
                name, json, sha256, Instant.now(),
                user, imgAtSave,
                meta.type(), meta.outputType(), meta.resolutionUm(),
                meta.features(), meta.channels(), meta.scales(),
                meta.classes(), meta.localNormType(), meta.localNormScale(),
                meta.advancedParams(),
                List.of(), ""
            );
            record.loadedOnly = true;
            knownClassifiers.put(name, record);
            notifyChanged();

            ActivityLog.add("[Pixel classifier loaded] " + name);
            CaptureEvents.captured(CaptureEvents.CLASSIFIER, "Pixel classifier loaded: " + name,
                CaptureEvents.classifier(name, sha256), history.standalone());
            ActivityLog.add("  type   : " + meta.type() + " / " + meta.outputType());
            ActivityLog.add("  sha256 : " + sha256.substring(0, 16) + "...");

            // Git commit + TPC JSON for provenance
            try {
                Path dest = QTraceConfig.get().outputClassifierDir()
                    .resolve("classifiers").resolve(name + ".json");
                Files.createDirectories(dest.getParent());
                Files.writeString(dest, json);
                record.gitHash = ProjectHistory.commitFile(dest, QTraceConfig.get().outputClassifierDir(),
                    "QTrace classifier loaded: " + name
                        + " (user=" + user + ", sha=" + sha256.substring(0, 8) + ")", QTraceController.currentIdentity());
                ActivityLog.add("  git    : " + record.gitHash);
            } catch (Exception e) {
                ActivityLog.add("  WARNING: classifier Git commit failed — " + e.getMessage());
            }

            writeTpcJson(record);
            if (panel != null) panel.setRecordReady(true);

        } catch (Exception e) {
            ActivityLog.add("Classifier load error: " + e.getMessage());
        }
    }

    // ── Pixel classifier watcher (PC-2 / PC-3) ──────────────────────────────

    private void startClassifierWatcher() {
        if (watcherThread != null && watcherThread.isAlive()) return;
        var project = qupath.getProject();
        if (project == null || project.getPath() == null) {
            ActivityLog.add("[PC watcher] no project open — classifier tracking disabled.");
            return;
        }

        Path watchDir = project.getPath().getParent()
            .resolve("classifiers").resolve("pixel_classifiers");
        try {
            Files.createDirectories(watchDir);
        } catch (IOException e) {
            ActivityLog.add("[PC watcher] cannot create classifier dir: " + e.getMessage());
            return;
        }

        watcherThread = new Thread(() -> {
            try (WatchService ws = FileSystems.getDefault().newWatchService()) {
                watchDir.register(ws,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
                while (!Thread.currentThread().isInterrupted()) {
                    WatchKey key = ws.poll(500, TimeUnit.MILLISECONDS);
                    if (key == null) continue;
                    for (WatchEvent<?> ev : key.pollEvents()) {
                        if (ev.kind() == StandardWatchEventKinds.OVERFLOW) continue;
                        @SuppressWarnings("unchecked")
                        Path changed = watchDir.resolve(((WatchEvent<Path>) ev).context());
                        if (changed.toString().endsWith(".json")) {
                            Thread.sleep(300); // let the OS finish writing
                            Platform.runLater(() -> onClassifierSaved(changed));
                        }
                    }
                    if (!key.reset()) break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Platform.runLater(() -> { ActivityLog.add("[PC watcher error] " + e.getMessage()); });
            }
        }, "qtrace-classifier-watcher");
        watcherThread.setDaemon(true);
        watcherThread.start();
        ActivityLog.add("[PC watcher] watching " + watchDir.getFileName());
    }

    private void stopClassifierWatcher() {
        if (watcherThread != null) {
            watcherThread.interrupt();
            watcherThread = null;
        }
    }

    // ── Object classifier name watcher ───────────────────────────────────────

    private void startObjectClassifierWatcher() {
        if (objClassifierWatcherThread != null && objClassifierWatcherThread.isAlive()) return;
        var project = qupath.getProject();
        if (project == null) return;
        Path watchDir = project.getPath().getParent()
            .resolve("classifiers").resolve("object_classifiers");
        try {
            Files.createDirectories(watchDir);
        } catch (Exception e) {
            ActivityLog.add("[OC watcher] cannot create dir: " + e.getMessage());
            return;
        }
        objClassifierWatcherThread = new Thread(() -> {
            try (WatchService ws = FileSystems.getDefault().newWatchService()) {
                watchDir.register(ws,
                    StandardWatchEventKinds.ENTRY_CREATE,
                    StandardWatchEventKinds.ENTRY_MODIFY);
                while (!Thread.currentThread().isInterrupted()) {
                    WatchKey key = ws.poll(500, TimeUnit.MILLISECONDS);
                    if (key == null) continue;
                    for (WatchEvent<?> ev : key.pollEvents()) {
                        if (ev.kind() == StandardWatchEventKinds.OVERFLOW) continue;
                        @SuppressWarnings("unchecked")
                        Path changed = watchDir.resolve(((WatchEvent<Path>) ev).context());
                        if (changed.toString().endsWith(".json")) scheduleObjectClassifierRead(changed);
                    }
                    if (!key.reset()) break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                Platform.runLater(() -> { ActivityLog.add("[OC watcher error] " + e.getMessage()); });
            }
        }, "qtrace-object-classifier-watcher");
        objClassifierWatcherThread.setDaemon(true);
        objClassifierWatcherThread.start();
    }

    private void stopObjectClassifierWatcher() {
        if (objClassifierWatcherThread != null) {
            objClassifierWatcherThread.interrupt();
            objClassifierWatcherThread = null;
        }
        objClassifierPending.values().forEach(f -> f.cancel(true));
        objClassifierPending.clear();
    }

    /**
     * QuPath writes a classifier straight into its file, so a big model can be half on disk when the folder watcher
     * fires. The file is read only once it has stopped changing and is one complete JSON object; a later change to the
     * same file cancels the read in progress and starts it again.
     */
    private void scheduleObjectClassifierRead(Path file) {
        String name = file.getFileName().toString().replaceAll("\\.json$", "");
        synchronized (objClassifierPending) {
            if (objClassifierReader == null) objClassifierReader = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "qtrace-object-classifier-reader");
                t.setDaemon(true);
                return t;
            });
            Future<?> previous = objClassifierPending.get(name);
            if (previous != null) previous.cancel(true);
            objClassifierPending.put(name, objClassifierReader.submit(() -> {
                try {
                    byte[] raw = StableFile.awaitJson(file, 300, 30_000);
                    if (raw == null) {
                        if (Files.exists(file)) Platform.runLater(() -> ActivityLog.add("[Object classifier] " + name
                            + ": the file never became a complete JSON classifier - not recorded"));
                        return;
                    }
                    Platform.runLater(() -> onObjectClassifierSaved(file, raw));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();   // a later change re-armed the read
                }
            }));
        }
    }

    /**
     * A replay found in the project the very classifier file its record holds, and wrote nothing (the Player's creation
     * step). The new trace must hold it all the same, or a replay of that trace would lack it: recorded as restored
     * by the replay, {@code found_in_project}. Called from the replay's script, on its own thread.
     */
    public void objectClassifierFoundByReplay(Path classifierFile) throws java.io.IOException {
        fromReplay(classifierFile, null, true);
    }

    /**
     * A replay wrote the classifier file its record holds ({@code replaced}: the name it kept the project's different
     * file under, or null). Recorded now, not when the folder watcher gets to it: the replay's trace is written as soon
     * as its last instruction ends, and must hold the file. Called from the replay's script, on its own thread; the
     * watcher's later read finds it known and adds nothing.
     */
    public void objectClassifierRestoredByReplay(Path classifierFile, String replaced) throws java.io.IOException {
        fromReplay(classifierFile, replaced, false);
    }

    private void fromReplay(Path classifierFile, String replaced, boolean foundInProject) throws java.io.IOException {
        byte[] raw = Files.readAllBytes(classifierFile);
        String name = classifierFile.getFileName().toString().replaceAll("\\.json$", "");
        ObjectClassifierRestores.expect(name, io.qtrace.chain.Hashing.sha256Hex(raw), replaced);
        // Queued before the replay's own "step done": recorded before the run's trace is written
        Platform.runLater(() -> onObjectClassifierSaved(classifierFile, raw, foundInProject));
    }

    private void onObjectClassifierSaved(Path classifierFile, byte[] raw) {
        onObjectClassifierSaved(classifierFile, raw, false);
    }

    private void onObjectClassifierSaved(Path classifierFile, byte[] raw, boolean foundInProject) {
        String name = classifierFile.getFileName().toString().replaceAll("\\.json$", "");
        if (pauses.isPaused()) { pauses.missedChange("object classifier", 1); return; }

        boolean nameValid = CLASSIFIER_NAME_PATTERN.matcher(name).matches();
        String user = QTraceController.currentContributor();

        // What the classifier is (measurement, threshold, classes, components...) and a fingerprint + copy of its
        // file, so the Player can replay with exactly this classifier.
        JsonObject rec = ObjectClassifierFiles.record(name, raw, Instant.now(), user, nameValid);
        // Saved again with the same content: nothing new to record.
        for (JsonObject known : knownObjectClassifiers)
            if (name.equals(known.get("name").getAsString()) && known.has("sha256")
                    && known.get("sha256").equals(rec.get("sha256"))) return;
        ObjectClassifierFiles.keepCopy(ObjectClassifierFiles.copiesDir(), rec, raw);
        // A replay putting its recorded file back is not the user saving a classifier: kept in the record (so the
        // replay's own trace stays replayable), without a "saved" event or a naming alert.
        ObjectClassifierRestores.Restore restore = ObjectClassifierRestores.claim(name, rec.get("sha256").getAsString());
        boolean restored = restore != null;
        if (restored) rec.addProperty("restored_by_replay", true);
        if (restored && foundInProject) rec.addProperty("found_in_project", true);
        if (restored && restore.replaced() != null) rec.addProperty("replaced_project_file", restore.replaced());
        byte[] previous = lastObjectClassifierRaw.put(name, raw);
        boolean sameRule = !restored && previous != null && ObjectClassifierFiles.sameRule(previous, raw);
        if (sameRule)
            for (JsonObject known : knownObjectClassifiers)
                if (name.equals(known.get("name").getAsString())) {
                    ObjectClassifierFiles.keepSaveTime(rec, known);
                    if (known.has("training")) rec.add("training", known.get("training").deepCopy());   // Save then Apply: same training
                }
        // How many objects the dialog trained it on (its log line): only for a classifier the user saved
        if (!restored && !sameRule) {
            JsonObject training = ObjectClassifierTraining.take(rec);
            if (training != null) rec.add("training", training);
        }
        knownObjectClassifiers.removeIf(o -> name.equals(o.get("name").getAsString()));
        knownObjectClassifiers.add(rec);
        notifyChanged();
        // Save then Apply writes the file twice: QuPath changes only its save time. The record follows the file on
        // disk (so the Player's fingerprint check holds) but the rule was already announced.
        if (!restored && previous != null && ObjectClassifierFiles.sameRule(previous, raw)) return;
        if (restored) {
            // Not a save of the user's: no naming alert. Told all the same - the Logbook shows what goes into the record,
            // and a project file the replay replaced is never replaced silently.
            ActivityLog.add("[" + ObjectClassifierFiles.eventText(rec).replaceFirst(": ", "] "));
            CaptureEvents.captured(CaptureEvents.CLASSIFIER, ObjectClassifierFiles.eventText(rec), rec, history.standalone());
            return;
        }
        ActivityLog.add("[" + ObjectClassifierFiles.eventText(rec).replaceFirst(": ", "] ")
            + (nameValid ? "" : "  ⚠ name does not match naming policy"));
        CaptureEvents.captured(CaptureEvents.CLASSIFIER, ObjectClassifierFiles.eventText(rec), rec, history.standalone());

        if (!nameValid) {
            ActivityLog.add("  Expected : YYYYMMDD-SGI-ClassType-[...]");
            ActivityLog.add("  Example  : 20260525-SGI-Neuron-v1");
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.initOwner(qupath.getStage());
            alert.setTitle("qTrace — Classifier Name Warning");
            alert.setHeaderText("Invalid classifier name format");
            alert.setContentText(
                "The classifier \"" + name + "\" does not match the required naming convention.\n\n"
                + "Expected format:  YYYYMMDD-SGI-ClassType-[...]\n"
                + "Example:          20260525-SGI-Neuron-v1\n\n"
                + "Please rename the classifier and save again.");
            alert.showAndWait();
        }
    }

    // ── onClassifierSaved : attribution + snapshot (PC-3) ───────────────────

    private void onClassifierSaved(Path classifierFile) {
        if (currentImageData == null) return;
        if (System.currentTimeMillis() - attachTime < 2000) return; // anti-rebond
        if (pauses.isPaused()) { pauses.missedChange("pixel classifier", 1); return; }

        try {
            String name    = classifierFile.getFileName().toString().replaceAll("\\.json$", "");
            byte[] rawBytes = Files.readAllBytes(classifierFile);
            String json    = new String(rawBytes, StandardCharsets.UTF_8);
            String sha256  = computeSha256Bytes(rawBytes);

            // Skip if this exact version is already recorded
            ClassifierRecord existing = knownClassifiers.get(name);
            if (existing != null && sha256.equals(existing.sha256)) return;

            // Parse metadata
            ClassifierMeta meta = parseClassifierMeta(json);

            // Attribution
            String user      = QTraceController.currentContributor();
            String imgAtSave = (imageHash != null) ? imageHash : "(pending)";

            // Training annotation snapshot — all annotations present at save time.
            // We don't filter on PathClass here: QuPath may assign the class internally
            // to the classifier dialog without updating the hierarchy PathClass field.
            List<PathObject> training = new ArrayList<>(
                currentImageData.getHierarchy().getAnnotationObjects());
            List<UUID>   trainingIds  = training.stream().map(PathObject::getID).collect(Collectors.toList());
            String       trainHash    = hashAnnotationSet(training);

            ClassifierRecord record = new ClassifierRecord(
                name, json, sha256, Instant.now(),
                user, imgAtSave,
                meta.type(), meta.outputType(), meta.resolutionUm(),
                meta.features(), meta.channels(), meta.scales(),
                meta.classes(), meta.localNormType(), meta.localNormScale(),
                meta.advancedParams(),
                trainingIds, trainHash
            );
            knownClassifiers.put(name, record);
            notifyChanged();

            // ── Log ─────────────────────────────────────────────────────────
            ActivityLog.add("[Pixel classifier saved] " + name);
            CaptureEvents.captured(CaptureEvents.CLASSIFIER, "Pixel classifier saved: " + name,
                CaptureEvents.classifier(name, sha256), history.standalone());
            ActivityLog.add("  user      : " + user);
            ActivityLog.add("  image SHA : " + (imageHash != null ? imageHash.substring(0,16) + "..." : "(pending)"));
            ActivityLog.add("  type      : " + meta.type() + " / " + meta.outputType());
            ActivityLog.add("  training  : " + training.size() + " region(s)");
            ActivityLog.add("  sha256    : " + sha256.substring(0, 16) + "...");

            // ── Resolve training image scope, then finish the save (PC-MultiImage) ──
            String currentImageName = serverName(currentImageData);
            resolveTrainingImages(record, currentImageName, resolvedImages ->
                finishClassifierSave(record, training, name, user, resolvedImages));

        } catch (Exception e) {
            ActivityLog.add("Classifier capture error: " + e.getMessage());
        }
    }

    // ── Training image scope (PC-MultiImage) ─────────────────────────────────
    //
    // A pixel classifier can be trained on annotations spread across several project
    // images (the "Pixel classifier training images" dialog in QuPath). QuPath does not
    // expose which images were selected through any public API or event — the selection
    // lives in a private field of an internal, transient UI class with no stable hook.
    //
    // Compliance rule: we never guess silently. We only record "current image only"
    // without asking when it is actually certain (single-image project, or no other
    // image in the project holds any annotation at all). The moment another image has
    // ANY annotation, the user must confirm the training set explicitly — a matching
    // PathClass only pre-checks the box, it never substitutes for confirmation.

    private void resolveTrainingImages(ClassifierRecord record, String currentImageName,
                                        Consumer<List<String>> onResolved) {
        var project = qupath.getProject();
        if (project == null) {
            onResolved.accept(List.of(currentImageName));
            return;
        }

        List<ProjectImageEntry<BufferedImage>> entries;
        try {
            entries = new ArrayList<>(project.getImageList());
        } catch (Exception e) {
            onResolved.accept(List.of(currentImageName));
            return;
        }

        if (entries.size() <= 1) {
            onResolved.accept(List.of(currentImageName));
            return;
        }

        Set<String> classNames = new HashSet<>();
        if (record.classes != null)
            for (JsonElement el : record.classes) classNames.add(el.getAsString());

        // Hierarchy-only read (annotations/detections geometry) — no pixel data touched,
        // so this stays cheap even for large slides. Off the FX thread regardless.
        Thread scanThread = new Thread(() -> {
            List<ProjectImageEntry<BufferedImage>> otherWithAnnotations = new ArrayList<>();
            List<ProjectImageEntry<BufferedImage>> candidates = new ArrayList<>();
            boolean scanLimited = entries.size() > TRAINING_SCAN_LIMIT;

            if (!scanLimited) {
                for (ProjectImageEntry<BufferedImage> entry : entries) {
                    if (currentImageName.equals(entry.getImageName())) continue;
                    if (!entry.hasImageData()) continue;
                    try {
                        Collection<PathObject> anns = entry.readHierarchy().getAnnotationObjects();
                        if (anns.isEmpty()) continue;
                        otherWithAnnotations.add(entry);
                        boolean matches = anns.stream().anyMatch(a ->
                            a.getPathClass() != null && classNames.contains(a.getPathClass().getName()));
                        if (matches) candidates.add(entry);
                    } catch (Exception e) {
                        String imgName = entry.getImageName();
                        Platform.runLater(() -> ActivityLog.add(
                            "  WARNING: could not scan '" + imgName + "' for training images — " + e.getMessage()));
                    }
                }
            }

            boolean needsConfirmation = scanLimited || !otherWithAnnotations.isEmpty();

            Platform.runLater(() -> {
                if (!needsConfirmation) {
                    onResolved.accept(List.of(currentImageName));
                    return;
                }
                ActivityLog.add(scanLimited
                    ? "  training images: project too large for auto-scan (" + entries.size()
                        + " images) — confirmation required"
                    : "  training images: other project images contain annotations — confirmation required");
                showTrainingImagesConfirmDialog(record.name, currentImageName, entries, candidates, onResolved);
            });
        }, "qtrace-training-image-scan");
        scanThread.setDaemon(true);
        scanThread.start();
    }

    private void showTrainingImagesConfirmDialog(String classifierName, String currentImageName,
            List<ProjectImageEntry<BufferedImage>> entries,
            List<ProjectImageEntry<BufferedImage>> candidates,
            Consumer<List<String>> onResolved) {

        Stage dlg = new Stage();
        dlg.initOwner(qupath.getStage());
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle("qTrace — Confirm training images");
        dlg.setResizable(true);

        Label headLbl = new Label("Confirm images used to train \"" + classifierName + "\"");
        Theme.text(headLbl, "-qt-text-main");
        headLbl.setFont(Font.font("System", FontWeight.BOLD, 13));

        Label promptLbl = new Label(
            "qTrace found annotations in other project images. Confirm every image that "
          + "contributed to this classifier's training set — an incomplete list makes the "
          + "provenance record inaccurate. Pre-checked boxes are only a suggestion.");
        Theme.text(promptLbl, "-qt-text-sub");
        promptLbl.setFont(Font.font("System", 11));
        promptLbl.setWrapText(true);
        promptLbl.setMaxWidth(420);

        Set<String> candidateNames = candidates.stream()
            .map(ProjectImageEntry::getImageName).collect(Collectors.toSet());

        VBox listBox = new VBox(4);
        Map<String, CheckBox> checkboxes = new LinkedHashMap<>();

        CheckBox currentCb = new CheckBox(currentImageName + "  (active image — certain)");
        currentCb.setSelected(true);
        currentCb.setDisable(true);
        currentCb.setStyle("-fx-text-fill: -qt-green; -fx-font-size: 11;");
        listBox.getChildren().add(currentCb);

        for (ProjectImageEntry<BufferedImage> entry : entries) {
            String imgName = entry.getImageName();
            if (imgName.equals(currentImageName)) continue;
            boolean isCandidate = candidateNames.contains(imgName);
            CheckBox cb = new CheckBox(imgName + (isCandidate ? "  (matching annotations found)" : ""));
            cb.setSelected(isCandidate);
            cb.setStyle("-fx-text-fill:" + (isCandidate ? "-qt-yellow" : "-qt-text-sub") + "; -fx-font-size: 11;");
            checkboxes.put(imgName, cb);
            listBox.getChildren().add(cb);
        }

        ScrollPane scroll = new ScrollPane(listBox);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);
        scroll.setStyle("-fx-background: -qt-bg-surface; -fx-background-color: -qt-bg-surface;");

        Button btnSelectAll = new Button("Select All");
        btnSelectAll.setFont(Font.font("System", 11));
        Theme.text(btnSelectAll, "-qt-text-sub");
        btnSelectAll.setStyle("-fx-background-color: transparent; -fx-cursor: hand; -fx-border-color: -qt-border; -fx-border-radius: 4;");
        btnSelectAll.setOnAction(e -> checkboxes.values().forEach(cb -> cb.setSelected(true)));

        Button btnUnselectAll = new Button("Unselect All");
        btnUnselectAll.setFont(Font.font("System", 11));
        Theme.text(btnUnselectAll, "-qt-text-sub");
        btnUnselectAll.setStyle("-fx-background-color: transparent; -fx-cursor: hand; -fx-border-color: -qt-border; -fx-border-radius: 4;");
        btnUnselectAll.setOnAction(e -> checkboxes.values().forEach(cb -> cb.setSelected(false)));

        HBox selectRow = new HBox(8, btnSelectAll, btnUnselectAll);
        selectRow.setAlignment(Pos.CENTER_LEFT);

        TextField filterFld = new TextField();
        filterFld.setPromptText("Filter image names…");
        filterFld.setFont(Font.font("System", 11));
        filterFld.setStyle(
            "-fx-background-color: -qt-bg-surface;"
          + "-fx-text-fill: -qt-text-main;"
          + "-fx-prompt-text-fill: -qt-text-muted;"
          + "-fx-background-radius: 4;"
          + "-fx-border-color: -qt-border;"
          + "-fx-border-radius: 4;"
        );
        filterFld.textProperty().addListener((obs, oldVal, newVal) -> {
            String needle = newVal == null ? "" : newVal.trim().toLowerCase();
            checkboxes.forEach((imgName, cb) -> {
                boolean visible = needle.isEmpty() || imgName.toLowerCase().contains(needle);
                cb.setManaged(visible);
                cb.setVisible(visible);
            });
        });

        Button btnImportList = new Button("Import list");
        btnImportList.setFont(Font.font("System", 11));
        Theme.text(btnImportList, "-qt-text-sub");
        btnImportList.setStyle("-fx-background-color: transparent; -fx-cursor: hand; -fx-border-color: -qt-border; -fx-border-radius: 4;");
        btnImportList.setOnAction(e -> {
            javafx.stage.FileChooser fc = new javafx.stage.FileChooser();
            fc.setTitle("Import training image list (CSV)");
            fc.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter("CSV", "*.csv"));
            File file = fc.showOpenDialog(dlg);
            if (file == null) return;

            Set<String> imported = new LinkedHashSet<>();
            try {
                for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                    for (String token : line.split(",")) {
                        String name = token.trim();
                        if (!name.isEmpty()) imported.add(name);
                    }
                }
            } catch (IOException ex) {
                Alert alert = new Alert(Alert.AlertType.ERROR, "Could not read CSV file:\n" + ex.getMessage());
                alert.initOwner(dlg);
                alert.showAndWait();
                return;
            }

            Set<String> importedLower = new HashSet<>();
            for (String name : imported) importedLower.add(name.toLowerCase());

            int matched = 0;
            for (Map.Entry<String, CheckBox> entry : checkboxes.entrySet()) {
                boolean shouldSelect = importedLower.contains(entry.getKey().toLowerCase());
                entry.getValue().setSelected(shouldSelect);
                if (shouldSelect) matched++;
            }

            int unmatched = imported.size() - matched;
            ActivityLog.add("  training images: imported list from " + file.getName()
                + " (" + matched + " matched" + (unmatched > 0 ? ", " + unmatched + " not found" : "") + ")");
            if (unmatched > 0) {
                Alert alert = new Alert(Alert.AlertType.WARNING,
                    unmatched + " image name(s) from the CSV were not found in this project and were ignored.");
                alert.initOwner(dlg);
                alert.showAndWait();
            }
        });

        HBox filterRow = new HBox(8, filterFld, btnImportList);
        filterRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(filterFld, Priority.ALWAYS);

        Button btnConfirm = new Button("Confirm");
        btnConfirm.setFont(Font.font("System", FontWeight.BOLD, 12));
        btnConfirm.setPadding(new Insets(5, 16, 5, 16));
        btnConfirm.setStyle(
            "-fx-background-color: -qt-blue;"
          + "-fx-text-fill: -qt-bg-base;"
          + "-fx-background-radius: 6;"
          + "-fx-cursor: hand;"
        );

        HBox btnRow = new HBox(btnConfirm);
        btnRow.setAlignment(Pos.CENTER_RIGHT);

        VBox root = new VBox(10, headLbl, promptLbl, selectRow, filterRow, scroll, btnRow);
        root.setPadding(new Insets(20));
        root.setStyle("-fx-background-color: -qt-bg-base;");
        root.setPrefWidth(460);
        root.setPrefHeight(480);

        btnConfirm.setOnAction(e -> {
            List<String> selected = new ArrayList<>();
            selected.add(currentImageName);
            checkboxes.forEach((imgName, cb) -> { if (cb.isSelected()) selected.add(imgName); });
            dlg.close();
            onResolved.accept(selected);
        });

        Scene scene = new Scene(root, 460, 480);
        dlg.setScene(scene);
        dlg.setMinWidth(380);
        dlg.setMinHeight(320);
        dlg.showAndWait();
    }

    private void finishClassifierSave(ClassifierRecord record, List<PathObject> training,
                                       String name, String user, List<String> trainingImages) {
        record.trainingImages = trainingImages;
        if (panel != null && trainingImages.size() > 1)
            ActivityLog.add("  training images: " + String.join(", ", trainingImages));

        // ── Export training GeoJSON (PC-4) ───────────────────────────────
        Path trainingDir    = QTraceConfig.get().outputTrainingDir();
        Path classifierDir  = QTraceConfig.get().outputClassifierDir();
        try {
            if (!training.isEmpty()) {
                String geoFname = exportTrainingAnnotations(name, training, trainingDir);
                record.trainingGeojsonFile = geoFname;
                ActivityLog.add("  training GeoJSON: " + geoFname);
            }
        } catch (Exception e) {
            ActivityLog.add("  WARNING: training GeoJSON export failed — " + e.getMessage());
        }

        // ── Git commit classifier file (PC-5) ────────────────────────────
        try {
            Path dest = classifierDir.resolve("classifiers").resolve(name + ".json");
            Files.createDirectories(dest.getParent());
            Files.writeString(dest, record.jsonContent);
            record.gitHash = ProjectHistory.commitFile(dest, classifierDir,
                "QTrace classifier: " + name
                + " (user=" + user + ", img=" + record.sha256.substring(0,8) + ")", QTraceController.currentIdentity());
            ActivityLog.add("  git       : " + record.gitHash);
        } catch (Exception e) {
            ActivityLog.add("  WARNING: classifier Git commit failed — " + e.getMessage());
        }

        // ── TPC JSON (PC-TPC) ────────────────────────────────────────────
        writeTpcJson(record);

        // ── Enable Generate button — classifier data alone is worth exporting ─
        if (panel != null) panel.setRecordReady(true);
    }

    // ── TPC JSON writer (PC-TPC) ─────────────────────────────────────────────

    private void writeTpcJson(ClassifierRecord record) {
        try {
            String imageName = serverName(currentImageData);
            String tsShort   = java.time.format.DateTimeFormatter
                .ofPattern("yyyyMMdd_HHmmss")
                .withZone(java.time.ZoneOffset.UTC)
                .format(Instant.now());
            String safeName  = imageName.replaceAll("[^a-zA-Z0-9._-]", "_");
            String filename  = "TPC-" + safeName + "-" + tsShort + ".json";

            Path outDir = QTraceConfig.get().outputTrainingDir();
            Files.createDirectories(outDir);

            com.google.gson.Gson gson = new com.google.gson.GsonBuilder()
                .setPrettyPrinting().disableHtmlEscaping().create();
            JsonObject root = new JsonObject();
            root.addProperty("qtrace_version",            QTraceController.VERSION);
            root.addProperty("generated_at",              Instant.now().toString());
            root.addProperty("classifier_name",           record.name);
            root.addProperty("classifier_type",           record.classifierType);
            root.addProperty("output_type",               record.outputType != null ? record.outputType : "Classification");
            root.addProperty("resolution_um",             record.resolutionUm);
            root.add("features",                          record.features);
            root.addProperty("n_channels",                record.channels.size());
            root.add("channels",                          record.channels);
            root.add("scales",                            record.scales);
            root.addProperty("local_normalization",       record.localNormType != null ? record.localNormType : "");
            root.addProperty("local_normalization_scale", record.localNormScale);
            root.add("advanced_params",                   record.advancedParams);
            root.add("classes",                           record.classes);
            root.addProperty("training_annotation_count", record.trainingAnnotationIds.size());
            root.addProperty("training_geojson",          record.trainingGeojsonFile != null ? record.trainingGeojsonFile : "");
            root.addProperty("training_annotation_hash",  record.trainingAnnotationHash);
            JsonArray trainingImagesArr = new JsonArray();
            record.trainingImages.forEach(trainingImagesArr::add);
            root.add("training_images",                   trainingImagesArr);
            root.addProperty("image_name",                imageName);
            root.addProperty("image_sha256",              record.imageHashAtSave != null ? record.imageHashAtSave : "");
            root.addProperty("classifier_sha256",         record.sha256);
            root.addProperty("saved_by",                  record.savedByUser);
            root.addProperty("saved_at",                  record.savedAt.toString());

            // Embed the trained model as a nested JSON object
            try {
                root.add("classifier_json",
                    JsonParser.parseString(record.jsonContent).getAsJsonObject());
            } catch (Exception ignored) {
                root.addProperty("classifier_json_b64",
                    Base64.getEncoder().encodeToString(
                        record.jsonContent.getBytes(StandardCharsets.UTF_8)));
            }

            Files.writeString(outDir.resolve(filename), gson.toJson(root));
            record.tpcFilePath = filename;
            ActivityLog.add("  TPC JSON    : " + filename);

        } catch (Exception e) {
            ActivityLog.add("  WARNING: TPC JSON write failed — " + e.getMessage());
        }
    }

    // ── Integrity check (PC-Integrity) ───────────────────────────────────────

    private void checkTrainingIntegrity(Collection<PathObject> changedObjects) {
        Set<UUID> changedIds = changedObjects.stream()
            .map(PathObject::getID)
            .collect(Collectors.toSet());

        for (ClassifierRecord record : knownClassifiers.values()) {
            if (record.modifiedAfterTraining) continue;
            boolean affected = record.trainingAnnotationIds.stream().anyMatch(changedIds::contains);
            if (affected) {
                record.modifiedAfterTraining = true;
                notifyChanged();
                ActivityLog.add("⚠ INTEGRITY: training data for '" + record.name
                    + "' modified after save → Classifier_Fidelity = DEGRADED");
            }
        }
    }

    // ── Training annotation export (PC-4) ────────────────────────────────────

    private String exportTrainingAnnotations(String classifierName,
                                              Collection<PathObject> annotations,
                                              Path outputDir) throws IOException {
        Files.createDirectories(outputDir);
        String base  = serverName(currentImageData).replaceAll("[^a-zA-Z0-9_-]", "_");
        String fname = base + "_training_" + classifierName + ".geojson";
        PathIO.exportObjectsAsGeoJSON(outputDir.resolve(fname).toFile(), annotations);
        return fname;
    }

    // ── Classifier JSON parser ───────────────────────────────────────────────

    record ClassifierMeta(String type, String outputType, double resolutionUm,
                                   JsonArray features, JsonArray channels, JsonArray scales,
                                   JsonArray classes, String localNormType, double localNormScale,
                                   JsonObject advancedParams) {}

    /** Mutable collector threaded through {@link #collectFromOpTree}. */
    private static class OpTreeCollector {
        final JsonArray features = new JsonArray();
        final JsonArray channels = new JsonArray();
        final JsonArray scales   = new JsonArray();
        String  modelType      = null;
        String  localNormType  = null;
        double  localNormScale = 0.0;
        boolean channelsDone   = false;
        boolean scalesDone     = false;
        boolean normDone       = false;
    }

    static ClassifierMeta parseClassifierMeta(String json) {
        String          type       = "Unknown";
        String          outputType = "Classification";
        double          resUm      = 0.0;
        JsonArray       classes    = new JsonArray();
        OpTreeCollector c          = new OpTreeCollector();
        try {
            var root = JsonParser.parseString(json).getAsJsonObject();

            // ── Classifier type ────────────────────────────────────────────────
            // QuPath 0.7.x: "pixel_classifier_type"; older: "classifierType"
            if (root.has("pixel_classifier_type"))
                type = root.get("pixel_classifier_type").getAsString();
            else if (root.has("classifierType"))
                type = root.get("classifierType").getAsString();

            // ── Output type ────────────────────────────────────────────────────
            if (root.has("outputType"))
                outputType = root.get("outputType").getAsString();

            // ── Metadata block ─────────────────────────────────────────────────
            if (root.has("metadata")) {
                var meta = root.getAsJsonObject("metadata");
                if (meta.has("outputType"))
                    outputType = meta.get("outputType").getAsString();

                // Classes: QuPath 0.7.x → "outputChannels" [{name, color}]
                if (meta.has("outputChannels")) {
                    for (var el : meta.getAsJsonArray("outputChannels")) {
                        if (el.isJsonObject() && el.getAsJsonObject().has("name"))
                            classes.add(el.getAsJsonObject().get("name").getAsString());
                    }
                } else if (meta.has("classNames")) {
                    meta.getAsJsonArray("classNames").forEach(classes::add);
                }

                // Resolution: QuPath 0.7.x → {pixelWidth: {value, unit}}
                if (meta.has("inputResolution")) {
                    var res = meta.getAsJsonObject("inputResolution");
                    if (res.has("pixelWidth")) {
                        var pw = res.get("pixelWidth");
                        if (pw.isJsonObject() && pw.getAsJsonObject().has("value"))
                            resUm = pw.getAsJsonObject().get("value").getAsDouble();
                        else if (pw.isJsonPrimitive())
                            resUm = pw.getAsDouble();
                    } else if (res.has("pixelWidthMicrons")) {
                        resUm = res.get("pixelWidthMicrons").getAsDouble();
                    }
                }
            }

            // ── Op tree: features, channels, scales, norm, model type ─────────
            if (root.has("op"))
                collectFromOpTree(root.getAsJsonObject("op"), c);
            if (c.modelType != null) type = c.modelType;

            // ── Fallback: older "feature_calculator" format ────────────────────
            if (c.features.isEmpty() && root.has("feature_calculator")) {
                var fc = root.getAsJsonObject("feature_calculator");
                if (fc.has("features")) fc.getAsJsonArray("features").forEach(c.features::add);
                if (fc.has("channels")) fc.getAsJsonArray("channels").forEach(c.channels::add);
                if (fc.has("scales"))   fc.getAsJsonArray("scales").forEach(c.scales::add);
            }

        } catch (Exception ignored) {}
        // A thresholder ("Create thresholder") has no model and no outputChannels: its type is its rule, its classes
        // are its classificationLabels.
        if (PixelClassifierRule.threshold(json) != null) type = "Threshold";
        if (classes.isEmpty()) classes = PixelClassifierRule.classes(json);
        JsonObject adv = new JsonObject();
        try { adv = extractAdvancedParams(JsonParser.parseString(json).getAsJsonObject()); }
        catch (Exception ignored) {}
        return new ClassifierMeta(type, outputType, resUm,
                                   c.features, c.channels, c.scales,
                                   classes, c.localNormType, c.localNormScale, adv);
    }

    /**
     * Extracts Advanced Options parameters by searching the full classifier JSON tree.
     * Uses a tolerant recursive lookup so the code is robust to QuPath version changes —
     * if a key moves between versions, it is still found wherever it ends up.
     *
     * Canonical output keys (snake_case) → possible JSON key names tried in order:
     *   num_threads          → nThreads, numThreads, numberOfThreads
     *   max_samples          → maxSamples, maximumSamples, maxTrainingSamples
     *   rng_seed             → seed, rngSeed, randomSeed
     *   reweight_samples     → reweightSamples, reweightTrainingSamples
     *   feature_normalization→ normalization, featureNormalization
     *   feature_reduction    → featureReduction, reduction, dimensionReduction
     *   pca_retained_variance→ pcaRetainedVariance, pcaVariance, pcaComponents
     *   boundary_strategy    → boundaryStrategy, annotationBoundaryStrategy
     *   boundary_thickness   → boundaryThickness, annotationBoundaryThickness
     */
    private static JsonObject extractAdvancedParams(JsonObject root) {
        JsonObject out = new JsonObject();

        Object[][] params = {
            {"num_threads",           new String[]{"nThreads",        "numThreads",           "numberOfThreads"}},
            {"max_samples",           new String[]{"maxSamples",       "maximumSamples",        "maxTrainingSamples"}},
            {"rng_seed",              new String[]{"seed",             "rngSeed",               "randomSeed"}},
            {"reweight_samples",      new String[]{"reweightSamples",  "reweightTrainingSamples"}},
            {"feature_normalization", new String[]{"featureNormalization", "normalization"}},
            {"feature_reduction",     new String[]{"featureReduction", "reduction",             "dimensionReduction"}},
            {"pca_retained_variance", new String[]{"pcaRetainedVariance","pcaVariance",         "pcaComponents"}},
            {"boundary_strategy",     new String[]{"boundaryStrategy", "annotationBoundaryStrategy"}},
            {"boundary_thickness",    new String[]{"boundaryThickness","annotationBoundaryThickness"}},
            // Model architecture — serialized in classifier JSON under statmodel.opencv_ml_ann_mlp
            {"train_method",          new String[]{"train_method"}},
            {"train_iterations",      new String[]{"iterations"}},
            {"train_epsilon",         new String[]{"epsilon"}},
            {"activation_function",   new String[]{"activation_function"}},
            {"layer_sizes",           new String[]{"layer_sizes"}},
            {"input_features_n",      new String[]{"inputLength"}},
        };

        for (Object[] param : params) {
            String outKey = (String) param[0];
            for (String key : (String[]) param[1]) {
                JsonElement found = findInTree(root, key);
                if (found != null) { out.add(outKey, found); break; }
            }
        }
        return out;
    }

    /** Depth-first search for {@code key} anywhere in the JSON tree (objects and arrays). */
    private static JsonElement findInTree(JsonObject node, String key) {
        if (node.has(key)) return node.get(key);
        for (var entry : node.entrySet()) {
            JsonElement val = entry.getValue();
            if (val.isJsonObject()) {
                JsonElement found = findInTree(val.getAsJsonObject(), key);
                if (found != null) return found;
            } else if (val.isJsonArray()) {
                for (var el : val.getAsJsonArray()) {
                    if (el.isJsonObject()) {
                        JsonElement found = findInTree(el.getAsJsonObject(), key);
                        if (found != null) return found;
                    }
                }
            }
        }
        return null;
    }

    /** Recursively walks the QuPath classifier "op" tree; populates the collector. */
    private static void collectFromOpTree(JsonObject node, OpTreeCollector c) {
        // Feature type names (e.g. ["Mean", "Std dev"])
        if (node.has("features") && node.get("features").isJsonArray())
            node.getAsJsonArray("features").forEach(c.features::add);

        // Input channels — QuPath 0.7.x: colorTransforms[].channelName at data.op.channels nodes
        if (!c.channelsDone && node.has("colorTransforms") && node.get("colorTransforms").isJsonArray()) {
            for (var el : node.getAsJsonArray("colorTransforms")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("channelName"))
                    c.channels.add(el.getAsJsonObject().get("channelName").getAsString());
            }
            if (!c.channels.isEmpty()) c.channelsDone = true;
        }
        // Input channels fallback — older QuPath format with channels array
        if (!c.channelsDone && node.has("channels") && node.get("channels").isJsonArray()) {
            node.getAsJsonArray("channels").forEach(c.channels::add);
            if (!c.channels.isEmpty()) c.channelsDone = true;
        }

        // Gaussian scales — QuPath 0.7.x: sigmaX on op.filters.multiscale nodes (collect all unique values)
        if (node.has("sigmaX") && node.get("sigmaX").isJsonPrimitive()) {
            double sigma = node.get("sigmaX").getAsDouble();
            boolean dup = false;
            for (var el : c.scales)
                if (el.isJsonPrimitive() && Math.abs(el.getAsDouble() - sigma) < 1e-9) { dup = true; break; }
            if (!dup) c.scales.add(sigma);
        }

        // Model class name (e.g. "ANN_MLP") — first found wins
        if (c.modelType == null && node.has("model") && node.get("model").isJsonObject()) {
            var model = node.getAsJsonObject("model");
            if (model.has("class")) c.modelType = model.get("class").getAsString();
        }

        // Local normalization — detect by "type" or dedicated fields
        if (!c.normDone && node.has("type")) {
            String nodeType = node.get("type").getAsString().toLowerCase();
            if (nodeType.contains("normaliz")) {
                c.localNormType = node.get("type").getAsString();
                // sub-field may refine the type name
                for (String k : new String[]{"normalizeType", "normType", "normalization"})
                    if (node.has(k) && node.get(k).isJsonPrimitive())
                        c.localNormType = node.get(k).getAsString();
                // radius / scale
                for (String k : new String[]{"scale", "radius", "localNormalizationRadius"})
                    if (node.has(k) && node.get(k).isJsonPrimitive())
                        { c.localNormScale = node.get(k).getAsDouble(); break; }
                c.normDone = true;
            }
        }

        // Recurse into single "op" child
        if (node.has("op") && node.get("op").isJsonObject())
            collectFromOpTree(node.getAsJsonObject("op"), c);

        // Recurse into "ops" array
        if (node.has("ops") && node.get("ops").isJsonArray())
            for (var el : node.getAsJsonArray("ops"))
                if (el.isJsonObject())
                    collectFromOpTree(el.getAsJsonObject(), c);
    }

    // ── Training annotation hash ─────────────────────────────────────────────

    private String hashAnnotationSet(Collection<PathObject> annotations) {
        try {
            String combined = annotations.stream()
                .filter(o -> o.getPathClass() != null)
                .sorted(Comparator.comparing(o -> o.getID().toString()))
                .map(o -> o.getID() + ":" + o.getPathClass().getName())
                .collect(Collectors.joining(","));
            return computeSha256Bytes(combined.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return "";
        }
    }

    // ── Generic SHA-256 ──────────────────────────────────────────────────────

    private static String computeSha256Bytes(byte[] bytes) {
        return io.qtrace.chain.Hashing.sha256Hex(bytes);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String serverName(ImageData<BufferedImage> d) {
        // No server: headless ImageData (unit tests) — attach() logs unconditionally now.
        return d.getServer() != null ? d.getServer().getMetadata().getName() : "(no image server)";
    }

    // PathObject.storeMetadataValue / retrieveMetadataValue are protected — access via reflection
    static void storeAnnotationMeta(PathObject obj, String key, String value) {
        try {
            var m = PathObject.class.getDeclaredMethod("storeMetadataValue", String.class, String.class);
            m.setAccessible(true);
            m.invoke(obj, key, value);
        } catch (Exception ignored) {}
    }

    static String retrieveAnnotationMeta(PathObject obj, String key) {
        try {
            var m = PathObject.class.getDeclaredMethod("retrieveMetadataValue", String.class);
            m.setAccessible(true);
            Object val = m.invoke(obj, key);
            return val != null ? val.toString() : null;
        } catch (Exception ignored) { return null; }
    }
}
