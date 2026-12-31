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

import com.google.gson.*;
import qupath.lib.images.ImageData;
import qupath.lib.images.servers.ImageChannel;
import qupath.lib.images.servers.PixelCalibration;
import qupath.lib.io.GsonTools;
import qupath.lib.objects.PathObject;
import qupath.lib.plugins.workflow.WorkflowStep;
import qupath.lib.roi.interfaces.ROI;

import java.awt.image.BufferedImage;
import java.io.FileWriter;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Writes the incremental .qtrace JSON passport (format 2.0).
 *
 * Structure:
 *   root.qtrace_format = "2.0"
 *   root.image         — written once on first export, never overwritten
 *                        (its pixel_calibration = the pixel size at that first export,
 *                        its channel_list = the image's channels by name at that first export)
 *   root.sessions[]    — one entry appended per export
 *
 * Each session captures the full provenance for that user/machine/timestamp:
 *   steps, alignment, pixel_classifiers, cell_intensity_classifications,
 *   annotations (with per-author breakdown), validation stamp, git hash,
 *   and image_calibration: the pixel size in force at that export (QuPath lets it be
 *   changed by hand, and every µm measurement after the change depends on it),
 *   and image_channels: the image's channels as named at that export (the Image tab renames them).
 */
public class QTraceExporter {

    /** Views the session being built points at, written beside the trace folder by {@link #export}. */
    private final List<DisplayView> pendingViews = new ArrayList<>();


    private static final Gson GSON = new GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create();

    @SuppressWarnings("unused")
    private static final DateTimeFormatter ISO =
        DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC);

    private final ActionLogger    logger;
    private final ValidationStamp stamp;
    private       String           gitParent  = null;   // last commit of this .qtrace, set by export()
    private       JsonArray        extensions = null;
    private       String           sessionId  = null;
    private       String           basicRecordId = null;
    private       boolean          certifiedStamp = false;

    public QTraceExporter(ActionLogger logger, ValidationStamp stamp) {
        this.logger  = logger;
        this.stamp   = stamp;
    }

    public void setExtensions(JsonArray extensions) {
        this.extensions = extensions;
    }

    /**
     * The session is a basic record ({@link BasicRecord}): its stamp produces no certificate.
     * Written as a {@code record} object beside the stamp; null (the default) writes nothing.
     */
    public void setBasicRecordId(String id) {
        this.basicRecordId = id;
    }

    /**
     * The stamp comes with a certificate. When the .qtrace's latest stamp was a basic record,
     * the new session then declares the record it certifies ({@code restamped_from}, see
     * {@link BasicRecord#restampedFrom}). False (the default) never writes it.
     */
    public void setCertifiedStamp(boolean certified) {
        this.certifiedStamp = certified;
    }

    /** Reuses the live draft's session id, so a session keeps one id from first autosave to commit. */
    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /** The .qtrace of the image named {@code imageName} in {@code dir}: what {@link #export} writes, what readers open. */
    public static Path fileFor(Path dir, String imageName) {
        return dir.resolve(imageName.replaceAll("[^a-zA-Z0-9._-]", "_") + ".qtrace");
    }

    /**
     * Appends a session to the existing .qtrace, or creates it if absent.
     * @return absolute path of the .qtrace file
     */
    public Path export(Path outputDir) throws IOException {
        ImageData<BufferedImage> imageData = logger.getCurrentImageData();
        if (imageData == null) throw new IllegalStateException("No active image.");

        String imageName = imageData.getServer().getMetadata().getName();
        Files.createDirectories(outputDir);
        Path   outFile = fileFor(outputDir, imageName);

        // The commit this .qtrace was last recorded in: each session points back at the history
        // it extends (a commit can't carry its own hash).
        Path project = QTraceConfig.currentProjectDir();
        gitParent = project != null ? new ProjectHistory(project).lastCommitTouching(outFile) : null;

        JsonObject root = readExisting(outFile);
        if (root == null) root = buildFreshRoot(imageData);

        completeImageHash(root, logger.getImageHash());
        pendingViews.clear();
        JsonObject session = buildSession(imageData, outputDir, imageName, root);

        // DAG v1: chain this commit to the previous one (last existing session_id).
        JsonArray existingSessions = root.getAsJsonArray("sessions");
        if (existingSessions.size() > 0) {
            JsonObject prev = existingSessions.get(existingSessions.size() - 1).getAsJsonObject();
            if (prev.has("session_id"))
                session.addProperty("parent_session_id", prev.get("session_id").getAsString());
        }
        existingSessions.add(session);

        // Write or preserve workflow status
        if (stamp != null && stamp.statusLabel() != null) {
            root.addProperty("status_index", stamp.statusIndex());
            root.addProperty("status",       stamp.statusLabel());
        }

        AtomicFiles.writeString(outFile, GSON.toJson(root));
        writeViews(DisplayView.dirFor(outputDir), session);
        return outFile;
    }

    /** The views the session points at, each in its own file (already there: left as it is). */
    private void writeViews(Path viewsDir, JsonObject session) {
        String sid = session.has("session_id") ? session.get("session_id").getAsString() : null;
        for (DisplayView v : pendingViews) {
            try {
                v.writeTo(viewsDir, QTraceController.currentContributor(), sid);
            } catch (IOException e) {
                ActivityLog.add("[Views] WARNING: could not write " + v.id() + " - " + e.getMessage());
            }
        }
        pendingViews.clear();
    }

    /**
     * The record a commit extends: the image's .qtrace as it is on disk, or null when there is none to extend.
     * One that can't be read (cut short by an interrupted write, damaged, not a record) is set aside with its
     * bytes, never written over, and the activity log says where it went: the history stays recoverable.
     */
    static JsonObject readExisting(Path outFile) throws IOException {
        if (!Files.exists(outFile)) return null;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(outFile)).getAsJsonObject();
            if (root.has("sessions") && root.get("sessions").isJsonArray()) return root;
        } catch (Exception unreadable) {
            // set aside below
        }
        Path kept = AtomicFiles.setAside(outFile);
        String message = QTraceI18n.f("export.unreadableSetAside", outFile.getFileName(), kept.getFileName());
        System.err.println("[qTrace] " + message);
        ActivityLog.add(message);
        return null;
    }

    /**
     * Records a companion file produced <em>after</em> {@link #export} already wrote the
     * .qtrace — the thumbnail, .qtcert, and master CSV are only known once export() has
     * returned (thumbnail/cert generation reads the just-written file; the CSV path is
     * shared across images). Patches an {@code external_files[]} array onto the last
     * session of the given .qtrace file. Silently does nothing if the file or its last
     * session can't be found — a missing manifest entry is preferable to breaking the
     * export the user is already looking at.
     *
     * @param type one of "thumbnail", "cert", "csv" — see QTraceDashboard#externalFileIcon
     *             for the icons a Dashboard consumer maps these to
     */
    public static void appendExternalFile(Path qtraceFile, String type, Path resolvedFile) {
        if (qtraceFile == null || resolvedFile == null || !Files.isRegularFile(resolvedFile)) return;
        try {
            JsonObject root = JsonParser.parseString(Files.readString(qtraceFile)).getAsJsonObject();
            JsonArray sessions = root.has("sessions") && root.get("sessions").isJsonArray()
                ? root.getAsJsonArray("sessions") : null;
            if (sessions == null || sessions.size() == 0) return;
            JsonObject lastSession = sessions.get(sessions.size() - 1).getAsJsonObject();

            JsonArray manifest = lastSession.has("external_files") && lastSession.get("external_files").isJsonArray()
                ? lastSession.getAsJsonArray("external_files") : new JsonArray();

            String filename = resolvedFile.getFileName().toString();
            // Replace any existing entry for the same (type, filename) rather than duplicate —
            // e.g. a file written again under the same name.
            JsonArray kept = new JsonArray();
            for (var el : manifest) {
                JsonObject f = el.getAsJsonObject();
                boolean sameEntry = type.equals(str(f, "type")) && filename.equals(str(f, "filename"));
                if (!sameEntry) kept.add(f);
            }
            manifest = kept;

            JsonObject entry = new JsonObject();
            entry.addProperty("type",       type);
            entry.addProperty("filename",   filename);
            entry.addProperty("path",       resolvedFile.toAbsolutePath().toString());
            entry.addProperty("size_bytes", Files.size(resolvedFile));
            entry.addProperty("sha256",     sha256Of(resolvedFile));
            manifest.add(entry);

            lastSession.add("external_files", manifest);
            AtomicFiles.writeString(qtraceFile, GSON.toJson(root));
        } catch (Exception ignored) {
            // Best-effort — the .qtrace itself was already written successfully.
        }
    }

    private static String str(JsonObject obj, String key) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : null;
    }

    private static String sha256Of(Path file) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(Files.readAllBytes(file));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Appends one row to master_validation_log.csv. */
    public Path appendToMasterCsv(Path outputDir) throws IOException {
        Path csvPath = outputDir.resolve("master_validation_log.csv");
        boolean isNew = !Files.exists(csvPath);

        Map<String, ClassifierRecord> classifiers = logger.getKnownClassifiers();
        String clfNames  = classifiers.values().stream().map(c -> c.name).collect(Collectors.joining("|"));
        String clfTypes  = classifiers.values().stream().map(c -> c.classifierType).collect(Collectors.joining("|"));
        String clfHashes = classifiers.values().stream()
            .map(c -> c.sha256.length() >= 16 ? c.sha256.substring(0, 16) : c.sha256)
            .collect(Collectors.joining("|"));
        String nTraining = classifiers.values().stream()
            .map(c -> String.valueOf(c.trainingAnnotationIds.size()))
            .collect(Collectors.joining("|"));
        String fidelity  = stamp != null ? stamp.classifierFidelity() : "N/A";

        ImageData<BufferedImage> imageData = logger.getCurrentImageData();
        String imageName = imageData != null
            ? imageData.getServer().getMetadata().getName() : "(unknown)";

        StringBuilder sb = new StringBuilder();
        if (isNew) {
            sb.append("image_name,generated,qtrace_version,git_hash,user,machine,validated_by,")
              .append("validation_timestamp,scope,confidence,classifier_fidelity,")
              .append("classifier_names,classifier_types,classifier_sha256,n_training_regions,notes\n");
        }
        sb.append(csv(imageName)).append(",")
          .append(Instant.now()).append(",")
          .append(QTraceController.VERSION).append(",")
          .append(csv(gitParent != null ? gitParent : "")).append(",")
          .append(csv(System.getProperty("user.name", "unknown"))).append(",")
          .append(csv(getHostname())).append(",")
          .append(stamp != null ? csv(stamp.validator())  : "").append(",")
          .append(stamp != null ? stamp.timestamp()       : "").append(",")
          .append(stamp != null ? csv(stamp.scope())      : "").append(",")
          .append(stamp != null ? csv(stamp.confidence()) : "").append(",")
          .append(csv(fidelity)).append(",")
          .append(csv(clfNames)).append(",")
          .append(csv(clfTypes)).append(",")
          .append(csv(clfHashes)).append(",")
          .append(csv(nTraining)).append(",")
          .append(stamp != null ? csv(stamp.notes()) : "").append("\n");

        Files.createDirectories(outputDir);
        try (FileWriter fw = new FileWriter(csvPath.toFile(), !isNew)) {
            fw.write(sb.toString());
        }
        return csvPath;
    }

    // ── Root document ─────────────────────────────────────────────────────────

    /**
     * Fills in the image hash the first export did not know yet (computed in the background on a
     * big slide): the views of every later session are made with it. Never replaces a known one.
     */
    static void completeImageHash(JsonObject root, String hash) {
        if (hash == null || root == null || !root.has("image") || !root.get("image").isJsonObject()) return;
        JsonObject image = root.getAsJsonObject("image");
        if (!image.has("sha256") || image.get("sha256").isJsonNull()) image.addProperty("sha256", hash);
    }

    private JsonObject buildFreshRoot(ImageData<BufferedImage> imageData) {
        JsonObject root = new JsonObject();
        root.addProperty("qtrace_format", "2.0");

        JsonObject image = new JsonObject();
        image.addProperty("name",     imageData.getServer().getMetadata().getName());
        image.addProperty("sha256",   logger.getImageHash());
        image.addProperty("type",     imageData.getImageType().toString());
        image.addProperty("width",    imageData.getServer().getWidth());
        image.addProperty("height",   imageData.getServer().getHeight());
        image.addProperty("channels", imageData.getServer().nChannels());
        image.add("pixel_calibration", pixelCalibrationOf(imageData));
        image.add("channel_list", channelList(imageData.getServer().getMetadata().getChannels()));
        var uris = imageData.getServer().getURIs();
        if (!uris.isEmpty()) image.addProperty("uri", uris.iterator().next().toString());
        root.add("image", image);

        root.add("sessions", new JsonArray());
        return root;
    }

    // ── Session builder ───────────────────────────────────────────────────────

    private JsonObject buildSession(ImageData<BufferedImage> imageData,
                                     Path outputDir, String imageName, JsonObject existingRoot) throws IOException {
        JsonObject session = new JsonObject();

        session.addProperty("session_id",     sessionId != null ? sessionId : UUID.randomUUID().toString());
        // Authoritative contributor (one commit = one author): Compliance license → config → OS login.
        session.addProperty("user",           QTraceController.currentContributor());
        session.addProperty("os_user",        System.getProperty("user.name", "unknown"));  // forensic
        session.addProperty("machine",        getHostname());
        session.addProperty("branch",         "main");  // DAG v1: single linear branch
        session.addProperty("qtrace_version", QTraceController.VERSION);
        session.addProperty("exported_at",    Instant.now().toString());
        try {
            session.addProperty("qupath_version", qupath.lib.common.GeneralTools.getVersion());
        } catch (Exception ignored) {
            session.addProperty("qupath_version", "(unknown)");
        }
        session.add("image_calibration", pixelCalibrationOf(imageData));
        session.add("image_channels", channelList(imageData.getServer().getMetadata().getChannels()));

        // Validation stamp
        if (stamp != null) {
            JsonObject val = new JsonObject();
            val.addProperty("validator",           stamp.validator());
            val.addProperty("timestamp",           stamp.timestamp().toString());
            val.addProperty("scope",               stamp.scope());
            val.addProperty("confidence",          stamp.confidence());
            val.addProperty("notes",               stamp.notes());
            val.addProperty("classifier_fidelity", stamp.classifierFidelity());
            if (stamp.signature()      != null) val.addProperty("signature",       stamp.signature());
            if (stamp.validatorKeyPub() != null) val.addProperty("validatorKeyPub", stamp.validatorKeyPub());
            if (stamp.imageHash()       != null) val.addProperty("imageHash",       stamp.imageHash());
            if (stamp.qpdataSha256()    != null) val.addProperty("qpdata_sha256",   stamp.qpdataSha256());
            if (stamp.caseId()          != null && !stamp.caseId().isBlank())
                                                 val.addProperty("case_id",         stamp.caseId());
            if (stamp.statusLabel()     != null) val.addProperty("statusLabel",     stamp.statusLabel());
            val.addProperty("signing_meaning", ValidationStamp.SIGNING_MEANING);
            session.add("validation", val);
        } else {
            session.add("validation", JsonNull.INSTANCE);
        }
        // Explicit so readers never have to infer it (see StampIntegrity.isStamped).
        session.addProperty("validation_state", stamp != null ? "stamped" : "unstamped");
        // A stamp that produced no certificate: the record's id and the nature of its identity,
        // beside the stamp and never inside it (the stamp's signed payload does not change).
        if (stamp != null && basicRecordId != null) session.add("record", BasicRecord.block(basicRecordId));
        // A certified stamp over a basic one (re-stamp): the session names the record it certifies.
        String restampedFrom = stamp != null ? BasicRecord.restampedFrom(existingRoot, certifiedStamp) : null;
        if (restampedFrom != null) session.add("restamped_from", BasicRecord.restampedFromBlock(restampedFrom));

        // Workflow steps
        List<WorkflowStep> rawSteps = imageData.getHistoryWorkflow().getSteps();
        JsonArray stepsArr = new JsonArray();
        List<JsonObject> sessionSteps = selectSessionSteps(logger.getCapturedSteps());
        // A stamp answers for the image's whole history, not only for this session.
        if (stamp != null) sessionSteps = withEarlierWork(existingRoot, sessionSteps, logger.getCapturedSteps());
        for (JsonObject captured : sessionSteps) stepsArr.add(captured.deepCopy()); // the capture's own objects change on an Undo
        session.addProperty("steps_raw",         rawSteps.size());
        session.addProperty("steps_captured",     stepsArr.size());
        session.addProperty("manual_annotations", logger.getManualAnnotationCount());
        session.add("steps", stepsArr);
        // Done, then undone in QuPath: kept apart, so no reader of steps[] replays it (undo-redo.md).
        JsonArray undoneArr = undoneSteps(logger.getCapturedSteps());
        if (undoneArr.size() > 0) session.add("undone_steps", undoneArr);
        if (!logger.isUndoFollowed()) session.addProperty("undo_tracking", "unavailable");
        // This session came from replaying another .qtrace — keep the link to its source.
        if (logger.getReplayedFrom() != null) session.add("replayed_from", logger.getReplayedFrom().deepCopy());
        // A declared gap: when capture was paused and what the trace does not hold because of it.
        if (logger.getPauseCount() > 0) session.add("capture_pauses", logger.getCapturePauses());

        // Contributions: categorized summary of this commit's actions, attributed to its
        // single author. Pre-tracking steps (prior contributor's inherited state) excluded.
        session.add("contributions", buildContributions(stepsArr));

        // Git — only when this .qtrace already has history (never a null placeholder)
        JsonObject git = gitBlock(gitParent);
        if (git != null) session.add("git", git);

        // Project context
        JsonObject projectObj = new JsonObject();
        try {
            var qupath  = logger.getQuPath();
            var project = qupath.getProject();
            if (project != null) {
                projectObj.addProperty("name", project.getName());
                if (project.getPath() != null)
                    projectObj.addProperty("path", project.getPath().toAbsolutePath().toString());
                JsonArray imgList = new JsonArray();
                for (var entry : project.getImageList()) imgList.add(entry.getImageName());
                projectObj.add("images", imgList);
                projectObj.addProperty("image_count", imgList.size());
            } else {
                projectObj.addProperty("name", "(no project)");
                projectObj.add("images", new JsonArray());
                projectObj.addProperty("image_count", 0);
            }
        } catch (Exception ex) {
            projectObj.addProperty("error", ex.getMessage());
        }
        session.add("project", projectObj);

        // Alignment
        session.add("alignment", buildAlignmentObject(logger.getAlignmentRecord()));

        // Pixel classifiers
        session.add("pixel_classifiers", buildClassifiersArray());

        // Object classifiers
        session.add("object_classifiers", buildObjectClassifiersArray(outputDir, imageName));

        // Imported object files (File > Import objects from file) — writes each companion
        // file into outputDir next to the .qtrace, same call site as ThumbnailGenerator.
        session.add("imported_object_files", buildImportedFilesArray(outputDir));

        // Cell intensity classifications
        session.add("cell_intensity_classifications", buildCellIntensityArray());

        // Measurement maps (Analyze/View > Measurement maps) — display-only, never scriptable:
        // QuPath never pushes anything to the history workflow for this dialog, so this is
        // provenance-only and is never part of the replay script (see MeasurementMapRecord).
        JsonArray measurementMapsArr = buildMeasurementMapsArray();
        session.add("measurement_maps", measurementMapsArr);
        session.addProperty("measurement_maps_count", measurementMapsArr.size());

        // Brightness & contrast (View > Brightness/contrast) — scriptable, replayed as real
        // steps by QTraceReplayEngine (see DisplaySettingsRecord).
        JsonArray displaySettingsArr = buildDisplaySettingsArray();
        session.add("display_settings", displaySettingsArr);
        session.addProperty("display_settings_count", displaySettingsArr.size());
        // The view the image is in as the session is committed: at a stamp, the validated view.
        DisplaySettingsRecord shown = logger.currentDisplaySettings();
        if (shown != null) {
            DisplayView view = DisplayView.of(shown, logger.getImageHash());
            pendingViews.add(view);
            session.add("view", viewBlock(view, stamp != null));
        }

        // Class panel (Add/Remove > Add class, Remove class, Populate from…) — scriptable,
        // replayed as real steps by QTraceReplayEngine (see ClassListRecord).
        JsonArray classListArr = buildClassListArray();
        session.add("class_list", classListArr);
        session.addProperty("class_list_count", classListArr.size());

        // Annotations with per-author attribution
        session.add("annotations", buildAnnotationsObject(imageData, outputDir, imageName));

        // Detections are too many to list, but their count + fingerprint let a verifier tell
        // whether the stamped detections are still the ones in the .qpdata.
        session.add("detections", buildDetectionsObject(imageData));

        // Manual detection corrections (audit-only — not replayable)
        session.add("manual_detection_corrections", buildDetectionCorrectionsArray());

        // Manual annotation corrections (audit-only — not replayable)
        session.add("manual_annotation_corrections", buildAnnotationCorrectionsArray());

        // Loaded QuPath extensions at export time
        if (extensions != null && extensions.size() > 0)
            session.add("extensions", extensions);

        return session;
    }

    /**
     * The captured steps that belong in a session's {@code steps[]} - those in force: deleted ones
     * dropped, those QuPath's Undo took back ({@code undo}, see ActionHistory), and those a replay
     * left out ({@code replay_excluded}, see ActionLogger#markReplayStart).
     */
    public static List<JsonObject> selectSessionSteps(List<JsonObject> captured) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonObject step : captured) {
            if (!inForce(step) || flag(step, "replay_excluded")) continue;
            out.add(step);
        }
        return out;
    }

    /** Neither retired ({@code deleted}) nor undone in QuPath ({@code undo}): what the hierarchy holds. */
    public static boolean inForce(JsonObject step) {
        return !flag(step, "deleted") && !step.has("undo");
    }

    /** How many steps QuPath's Undo has not taken back ({@code undo} marks the others): what the panel counts. */
    public static int countStepsNotUndone(List<JsonObject> steps) {
        int n = 0; // by index: called from the FX thread while a plugin thread may append
        for (int i = 0; i < steps.size(); i++) if (!steps.get(i).has("undo")) n++;
        return n;
    }

    /**
     * The session's {@code undone_steps[]}: what was done, then undone in QuPath (undone, or
     * abandoned once a new change ended the Redo), each with its {@code undo}. Provenance only -
     * readers of {@code steps[]} never see these, nothing replays them.
     */
    public static JsonArray undoneSteps(List<JsonObject> captured) {
        JsonArray out = new JsonArray();
        for (JsonObject step : captured) {
            if (step.has("undo") && !flag(step, "replay_excluded")) out.add(step.deepCopy());
        }
        return out;
    }

    private static boolean flag(JsonObject o, String key) {
        return o.has(key) && o.get(key).getAsBoolean();
    }

    /** {@link #withEarlierWork(JsonObject, List, List)} when the session's steps are the whole capture. */
    public static List<JsonObject> withEarlierWork(JsonObject root, List<JsonObject> live) {
        return withEarlierWork(root, live, live);
    }

    /**
     * The steps of a session about to be stamped, completed with the work of every earlier
     * session of the image: each stamp is cumulative, so its certificate replays the whole
     * image on its own, whatever came before it — stamped or not. QuPath's history only brings
     * earlier work back when the image was saved; whatever it did not is copied in here, marked
     * {@code carried_from} (the id of the session that did it), after the steps already in the
     * history and before the ones of this session.
     *
     * Only what each session did itself is carried (not what it inherited from QuPath's
     * history), and nothing the capture already holds ({@code captured}: all of it, deleted
     * steps included, those QuPath's Undo took back excluded).
     */
    public static List<JsonObject> withEarlierWork(JsonObject root, List<JsonObject> live, List<JsonObject> captured) {
        java.util.Set<String> held = new java.util.HashSet<>();
        // Not what QuPath's Undo took back: that is not the image's, the earlier session's work still is.
        for (JsonObject step : captured) if (!step.has("undo")) held.add(stepKey(step));

        LinkedHashMap<String, JsonObject> carried = new LinkedHashMap<>();
        List<JsonObject> sessions = ReplaySkip.sessions(root);
        for (JsonObject session : sessions) {
            String sid = session.has("session_id") && !session.get("session_id").isJsonNull()
                ? session.get("session_id").getAsString() : "";
            for (JsonObject step : ReplaySkip.steps(session)) {
                String key = stepKey(step);
                if (flag(step, "pre_tracking") || held.contains(key)) continue;
                JsonObject copy = step.deepCopy();
                if (!copy.has("carried_from")) copy.addProperty("carried_from", sid);   // else: already carried once
                carried.remove(key);          // done again later: the last occurrence stands
                carried.put(key, copy);
            }
        }
        if (carried.isEmpty()) return live;

        int inherited = 0;
        while (inherited < live.size() && flag(live.get(inherited), "pre_tracking")) inherited++;
        List<JsonObject> out = new ArrayList<>(live.subList(0, inherited));
        out.addAll(carried.values());
        out.addAll(live.subList(inherited, live.size()));
        return out;
    }

    /** Same instruction, same key: its script, or for a step without one its command and parameters. */
    private static String stepKey(JsonObject step) {
        String fragment = ReplaySkip.fragment(step);
        if (fragment != null) return fragment;
        return (step.has("command") ? step.get("command").getAsString() : "") + "|"
             + (step.has("parameters") ? step.get("parameters").toString() : "");
    }

    /**
     * Categorized summary of a commit's actions, attributed to its single author.
     * Pre-tracking steps (inherited from a prior contributor) are excluded so the
     * graph node shows only what this contributor actually did.
     */
    private JsonObject buildContributions(JsonArray stepsArr) {
        JsonObject contrib = new JsonObject();
        contrib.addProperty("contributor", QTraceController.currentContributor());
        Map<String, Integer> actions = new LinkedHashMap<>();
        for (JsonElement el : stepsArr) {
            JsonObject step = el.getAsJsonObject();
            if (step.has("pre_tracking") && step.get("pre_tracking").getAsBoolean()) continue;
            if (step.has("carried_from")) continue;   // counted in the unstamped session that did it
            String cmd = step.has("command") ? step.get("command").getAsString() : "";
            actions.merge(categorizeAction(cmd), 1, Integer::sum);
        }
        JsonObject actionsObj = new JsonObject();
        actions.forEach(actionsObj::addProperty);
        contrib.add("actions", actionsObj);
        return contrib;
    }

    /** Maps a QuPath workflow command name to a coarse action category for the graph. */
    private static String categorizeAction(String command) {
        String c = (command == null ? "" : command.toLowerCase());
        if (c.startsWith("manual annotation") || c.contains("annotation")) return "annotation";
        if (c.contains("pixel") && c.contains("classif"))                  return "pixel classification";
        if (c.contains("cell") && c.contains("detection"))                 return "cell detection";
        if (c.contains("classif"))                                         return "classification";
        if (c.contains("segment"))                                         return "segmentation";
        if (c.contains("align") || c.contains("warpy"))                    return "alignment";
        if (c.contains("threshold"))                                       return "thresholding";
        if (c.contains("image type"))                                      return "setup";
        return (command == null || command.isBlank()) ? "other" : command;
    }

    // ── Section builders ──────────────────────────────────────────────────────

    private JsonObject buildAlignmentObject(AlignmentRecord align) {
        JsonObject alignObj = new JsonObject();
        if (align != null) {
            alignObj.addProperty("applied",              true);
            alignObj.addProperty("capture_source",       align.captureSource);
            alignObj.addProperty("detected_at",          align.detectedAt.toString());
            alignObj.addProperty("detected_by",          align.detectedBy);
            alignObj.addProperty("transform_type",       align.transformType);
            alignObj.addProperty("matrix_layout",        align.matrixLayout);
            alignObj.addProperty("moving_image_hash",    align.movingImageHash);
            alignObj.addProperty("moving_image_name",    align.movingImageName);
            alignObj.addProperty("moving_image_uri",     align.movingImageUri);
            alignObj.addProperty("reference_image_name", align.referenceImageName);
            alignObj.addProperty("reference_image_uri",  align.referenceImageUri);
            JsonArray matrixArr = new JsonArray();
            for (double v : align.matrix) matrixArr.add(v);
            alignObj.add("matrix", matrixArr);
            alignObj.addProperty("scale_x",     align.scaleX());
            alignObj.addProperty("scale_y",     align.scaleY());
            alignObj.addProperty("translate_x", align.translateX());
            alignObj.addProperty("translate_y", align.translateY());
            alignObj.addProperty("shear_x",     align.shearX());
            alignObj.addProperty("shear_y",     align.shearY());
            if (align.warpyFile != null) {
                alignObj.addProperty("warpy_file",      align.warpyFile);
                alignObj.addProperty("warpy_source_id", align.warpySourceId);
                alignObj.addProperty("warpy_target_id", align.warpyTargetId);
            }
            if ("AffineServer".equals(align.captureSource)) {
                alignObj.addProperty("landmarks_note",
                    "Landmarks are transient in QuPath — not stored post-Apply. " +
                    "Place Point annotations before alignment for a visual audit trail.");
            }
        } else {
            alignObj.addProperty("applied", false);
        }
        return alignObj;
    }

    private JsonArray buildClassifiersArray() {
        JsonArray arr = new JsonArray();
        for (ClassifierRecord clf : logger.getKnownClassifiers().values()) arr.add(classifierJson(clf));
        return arr;
    }

    static JsonObject classifierJson(ClassifierRecord clf) {
        JsonObject co = new JsonObject();
        co.addProperty("name",                    clf.name);
        co.addProperty("saved_at",                clf.savedAt.toString());
        co.addProperty("saved_by_user",           clf.savedByUser);
        String imgShort = (clf.imageHashAtSave != null && clf.imageHashAtSave.length() >= 16)
            ? clf.imageHashAtSave.substring(0, 16) + "..." : clf.imageHashAtSave;
        co.addProperty("image_sha256_at_save",    imgShort);
        co.addProperty("sha256",                  clf.sha256);
        co.addProperty("git_hash",                clf.gitHash);
        co.addProperty("classifier_type",         clf.classifierType);
        co.addProperty("output_type",             clf.outputType);
        co.addProperty("resolution_um",           clf.resolutionUm);
        co.add("features",                        clf.features);
        co.addProperty("n_channels",              clf.channels.size());
        co.add("channels",                        clf.channels);
        co.add("scales",                          clf.scales);
        co.addProperty("local_normalization",       clf.localNormType  != null ? clf.localNormType  : "");
        co.addProperty("local_normalization_scale", clf.localNormScale);
        co.add("advanced_params",                   clf.advancedParams);
        co.add("classes",                           clf.classes);
        co.addProperty("n_training_regions",      clf.trainingAnnotationIds.size());
        JsonObject threshold = PixelClassifierRule.threshold(clf.jsonContent);   // a thresholder: its value, channel, smoothing
        if (threshold != null) co.add("threshold", threshold);
        JsonArray trainingImagesArr = new JsonArray();
        clf.trainingImages.forEach(trainingImagesArr::add);
        co.add("training_images",                 trainingImagesArr);
        co.addProperty("training_geojson",        clf.trainingGeojsonFile);
        co.addProperty("tpc_file",                clf.tpcFilePath);
        co.addProperty("fidelity",                clf.fidelity().name());
        co.addProperty("modified_after_training", clf.modifiedAfterTraining);
        if (clf.appliedAtStepOrder >= 0) co.addProperty("applied_at_step", clf.appliedAtStepOrder);
        if (clf.objectsCreated     >= 0) co.addProperty("objects_created",  clf.objectsCreated);
        if (clf.loadedOnly) co.addProperty("loaded", true);   // absent = trained or saved here
        return co;
    }

    /**
     * Each saved object classifier: its name and who saved it (as ever), what it is (measurement, threshold,
     * classes, components...), its fingerprint, and a copy of its file in {@code <file>.qtrace.files/object_classifiers/}
     * that the Player replays with.
     */
    private JsonArray buildObjectClassifiersArray(Path outputDir, String imageName) {
        JsonArray arr = new JsonArray();
        for (JsonObject obj : logger.getKnownObjectClassifiers()) arr.add(obj);
        ObjectClassifierFiles.exportCompanions(arr, ObjectClassifierFiles.copiesDir(), fileFor(outputDir, imageName));
        return arr;
    }

    /**
     * Writes each imported file's cached bytes out as a companion file next to the
     * .qtrace (same call site/convention as ThumbnailGenerator writing the thumbnail),
     * and records its metadata. Replay resolves the companion file by name only —
     * see ActionLogger.recordFileImport() for the fragment that reads it back.
     */
    private JsonArray buildImportedFilesArray(Path outputDir) {
        JsonArray arr = new JsonArray();
        for (ImportedObjectFileRecord rec : logger.getImportedFiles().values()) {
            try {
                for (ImportedObjectFileRecord.Companion c : rec.companions())
                    Files.write(outputDir.resolve(c.filename()), c.content());
            } catch (IOException e) {
                continue; // skip metadata entry too — a dangling reference is worse than an omission
            }
            JsonObject io = new JsonObject();
            io.addProperty("original_filename", rec.name);
            io.addProperty("companion_file",    rec.companionFilename);
            io.addProperty("source_path",       rec.sourcePath);
            io.addProperty("sha256",            rec.sha256);
            io.addProperty("n_objects",         rec.objectCount);
            io.addProperty("imported_at",       rec.importedAt.toString());
            io.addProperty("imported_by",       rec.importedByUser);
            io.addProperty("context",           rec.context);
            JsonArray generators = new JsonArray();
            for (ImportAttachment a : rec.attachments()) {
                JsonObject g = new JsonObject();
                g.addProperty("original_filename", a.name);
                g.addProperty("companion_file",    a.companionFilename);
                g.addProperty("sha256",            a.sha256);
                g.addProperty("size_bytes",        a.content.length);
                generators.add(g);
            }
            io.add("generator_files", generators);
            arr.add(io);
        }
        return arr;
    }

    private JsonArray buildCellIntensityArray() {
        JsonArray arr = new JsonArray();
        for (CellIntensityRecord cic : logger.getCellIntensityRecords().values()) {
            JsonObject cio = new JsonObject();
            cio.addProperty("measurement", cic.measurement);
            if (cic.thresholds.length >= 1) cio.addProperty("threshold_1plus", cic.thresholds[0]);
            if (cic.thresholds.length >= 2) cio.addProperty("threshold_2plus", cic.thresholds[1]);
            if (cic.thresholds.length >= 3) cio.addProperty("threshold_3plus", cic.thresholds[2]);
            JsonArray tArr = new JsonArray();
            for (double t : cic.thresholds) tArr.add(t);
            cio.add("thresholds",  tArr);
            cio.addProperty("applied_at", cic.appliedAt.toString());
            cio.addProperty("applied_by", cic.appliedBy);
            arr.add(cio);
        }
        return arr;
    }

    /**
     * Measurement maps (Analyze/View > Measurement maps) — display-only, never replayed.
     * {@code scriptable} is always false: QuPath never pushes anything to the history
     * workflow for this dialog (see MeasurementMapRecord), so a non-empty array here only
     * ever surfaces as the "N measurement map view(s) not replayed" replay-script warning.
     */
    private JsonArray buildMeasurementMapsArray() {
        JsonArray arr = new JsonArray();
        for (MeasurementMapRecord mm : logger.getMeasurementMapRecords()) {
            JsonObject mo = new JsonObject();
            mo.addProperty("measurement",  mm.measurementName);
            mo.addProperty("colormap",     mm.colormapName);
            mo.addProperty("range_min",    mm.rangeMin);
            mo.addProperty("range_max",    mm.rangeMax);
            mo.addProperty("timestamp",    mm.timestamp.toString());
            mo.addProperty("scriptable",   false);
            arr.add(mo);
        }
        return arr;
    }

    /** Changes to the class panel, in the order they were made — see ClassListRecord. */
    private JsonArray buildClassListArray() {
        JsonArray arr = new JsonArray();
        for (ClassListRecord c : logger.getClassListRecords()) {
            JsonObject co = new JsonObject();
            co.addProperty("action", c.action);
            co.addProperty("name", c.name);
            if (c.colorRgb != null) co.addProperty("color_rgb", c.colorRgb);
            co.addProperty("timestamp", c.timestamp.toString());
            co.addProperty("scriptable", true);
            arr.add(co);
        }
        return arr;
    }

    /**
     * The session's {@code display_settings[]}: each change as the Player replays it, and the id of
     * the {@link DisplayView} it is (the view's own file is written beside the trace folder).
     */
    static JsonArray displaySettingsArray(List<DisplaySettingsRecord> records, String imageHash) {
        JsonArray arr = new JsonArray();
        for (DisplaySettingsRecord ds : records) {
            JsonObject dso = new JsonObject();
            JsonArray channelsArr = new JsonArray();
            for (DisplaySettingsRecord.ChannelSetting ch : ds.channels) {
                JsonObject co = new JsonObject();
                co.addProperty("name",     ch.name());
                if (ch.colorRgb() != null) co.addProperty("color_rgb", ch.colorRgb());
                co.addProperty("min",      ch.minDisplay());
                co.addProperty("max",      ch.maxDisplay());
                co.addProperty("selected", ch.selected());
                channelsArr.add(co);
            }
            dso.addProperty("view_id",           DisplayView.of(ds, imageHash).id());
            dso.add("channels", channelsArr);
            dso.addProperty("gamma",             ds.gamma);
            dso.addProperty("grayscale",         ds.grayscale);
            dso.addProperty("invert_background", ds.invertBackground);
            dso.addProperty("timestamp",         ds.timestamp.toString());
            dso.addProperty("scriptable",        true);
            arr.add(dso);
        }
        return arr;
    }

    /**
     * The session's {@code view}: the display the image had when the session was committed,
     * {@code at} its stamp (the validated view) or its save.
     */
    static JsonObject viewBlock(DisplayView view, boolean stamped) {
        JsonObject o = new JsonObject();
        o.addProperty("view_id", view.id());
        o.addProperty("at", stamped ? "stamp" : "save");
        // The view itself too: the .qtview files stay in the project, an uploaded record travels alone.
        o.add("settings", view.toJson());
        return o;
    }

    /** Brightness &amp; contrast, keys, scripts: every display change, replayed as real steps (see DisplaySettingsRecord). */
    private JsonArray buildDisplaySettingsArray() {
        List<DisplaySettingsRecord> records = logger.getDisplaySettingsRecords();
        for (DisplaySettingsRecord ds : records) pendingViews.add(DisplayView.of(ds, logger.getImageHash()));
        return displaySettingsArray(records, logger.getImageHash());
    }

    private JsonArray buildDetectionCorrectionsArray() {
        JsonArray arr = new JsonArray();
        for (JsonObject rec : logger.getManualDetectionCorrections()) arr.add(rec);
        return arr;
    }

    private JsonArray buildAnnotationCorrectionsArray() {
        JsonArray arr = new JsonArray();
        for (JsonObject rec : logger.getManualAnnotationCorrections()) arr.add(rec);
        return arr;
    }

    private JsonObject buildAnnotationsObject(ImageData<BufferedImage> imageData,
                                               Path outputDir, String imageName) throws IOException {
        Collection<PathObject> allAnnotations = imageData.getHierarchy().getAnnotationObjects();
        Set<UUID> sessionIds = logger.getSessionAnnotationIds();
        JsonObject annObj = new JsonObject();
        annObj.addProperty("total",             allAnnotations.size());
        annObj.addProperty("added_in_session",  (int) allAnnotations.stream()
                .filter(a -> sessionIds.contains(a.getID())).count());

        // Aggregate counts
        Map<String, Integer> byClass  = new LinkedHashMap<>();
        Map<String, Integer> byAuthor = new LinkedHashMap<>();
        JsonArray details = new JsonArray();

        for (PathObject ann : allAnnotations) {
            String cls    = ann.getPathClass() != null
                ? ann.getPathClass().getName() : "(unclassified)";
            String author = ActionLogger.retrieveAnnotationMeta(ann, "qtrace.author");
            if (author == null || author.isBlank()) author = "unknown";
            String capturedAt = ActionLogger.retrieveAnnotationMeta(ann, "qtrace.captured_at");

            byClass.merge(cls, 1, Integer::sum);
            byAuthor.merge(author, 1, Integer::sum);

            JsonObject d = new JsonObject();
            d.addProperty("uuid",        ann.getID().toString());
            d.addProperty("name",        ann.getName() != null ? ann.getName() : "");
            d.addProperty("class",       cls);
            d.addProperty("author",      author);
            if (capturedAt != null)      d.addProperty("captured_at", capturedAt);

            // Description (free-text from "Set annotation properties" dialog)
            String desc = getAnnotationDescription(ann);
            if (desc != null && !desc.isBlank()) d.addProperty("description", desc);

            // Color — object-level override first, then PathClass color
            Integer colorRgb = getObjectColor(ann);
            if (colorRgb == null && ann.getPathClass() != null)
                colorRgb = getObjectColor(ann.getPathClass());
            if (colorRgb != null)
                d.addProperty("color", String.format("#%06X", colorRgb & 0xFFFFFF));

            // Locked state
            d.addProperty("locked", ann.isLocked());

            // ROI geometry
            ROI roi = ann.getROI();
            if (roi != null) {
                d.addProperty("roi_type",     roi.getRoiName());
                d.addProperty("centroid_x",   roi.getCentroidX());
                d.addProperty("centroid_y",   roi.getCentroidY());
                d.addProperty("bounds_x",     roi.getBoundsX());
                d.addProperty("bounds_y",     roi.getBoundsY());
                d.addProperty("bounds_width",  roi.getBoundsWidth());
                d.addProperty("bounds_height", roi.getBoundsHeight());
                double area = roi.getArea();
                if (area > 0)  d.addProperty("area_px2",  area);
                double length = roi.getLength();
                if (length > 0) d.addProperty("length_px", length);
                // Pixel calibration for µm values
                try {
                    var cal = imageData.getServer().getPixelCalibration();
                    double pw = cal.getPixelWidthMicrons();
                    double ph = cal.getPixelHeightMicrons();
                    if (!Double.isNaN(pw) && pw > 0) {
                        if (area   > 0) d.addProperty("area_um2",  area   * pw * ph);
                        if (length > 0) d.addProperty("length_um", length * pw);
                    }
                } catch (Exception ignored) {}
                // Plane (z-slice, time point)
                d.addProperty("z", roi.getZ());
                d.addProperty("t", roi.getT());
                // Vertex count for polygons / polylines / point lists
                int nPts = roi.getNumPoints();
                if (nPts > 0) d.addProperty("num_points", nPts);
                // Full coordinate geometry is not embedded here — it's redundant with
                // geojson_file (below) and unused by both compliance signing (which only
                // covers qpdata_sha256, never per-vertex geometry) and replay (which
                // re-runs the classifier/step rather than redrawing stored points).
            }
            details.add(d);
        }

        JsonObject byClassObj = new JsonObject();
        byClass.forEach(byClassObj::addProperty);
        annObj.add("by_class", byClassObj);

        JsonObject byAuthorObj = new JsonObject();
        byAuthor.forEach(byAuthorObj::addProperty);
        annObj.add("by_author", byAuthorObj);

        annObj.add("details", details);
        annObj.addProperty("fingerprint_sha256", fingerprint(allAnnotations));

        // GeoJSON with qtrace:author injected into each feature's properties
        Path trainingDir = QTraceConfig.get().outputTrainingDir();
        String geoFile = exportAnnotationsWithAuthors(allAnnotations, trainingDir, imageName);
        annObj.addProperty("geojson_file", geoFile != null ? geoFile : "");
        if (geoFile != null) {
            try {
                annObj.addProperty("geojson_sha256", io.qtrace.chain.Hashing.sha256Hex(trainingDir.resolve(geoFile)));
            } catch (Exception e) {
                System.err.println("[qTrace] geojson_sha256: " + e.getMessage());
            }
        }

        return annObj;
    }

    static JsonObject buildDetectionsObject(ImageData<?> imageData) {
        Collection<PathObject> detections = imageData.getHierarchy().getDetectionObjects();
        Map<String, Integer> byClass = new TreeMap<>();
        for (PathObject d : detections)
            byClass.merge(d.getPathClass() != null ? d.getPathClass().getName() : "(unclassified)", 1, Integer::sum);
        JsonObject obj = new JsonObject();
        obj.addProperty("total", detections.size());
        JsonObject byClassObj = new JsonObject();
        byClass.forEach(byClassObj::addProperty);
        obj.add("by_class", byClassObj);
        obj.addProperty("fingerprint_sha256", fingerprint(detections));
        return obj;
    }

    /** See {@link io.qtrace.chain.ObjectFingerprint} — class/shape/centroid/area, UUID-independent. */
    static String fingerprint(Collection<PathObject> objects) {
        List<io.qtrace.chain.ObjectFingerprint.Obj> objs = new ArrayList<>(objects.size());
        for (PathObject o : objects) {
            ROI r = o.getROI();
            if (r == null) continue;
            objs.add(new io.qtrace.chain.ObjectFingerprint.Obj(
                o.getPathClass() != null ? o.getPathClass().getName() : "(unclassified)",
                r.getRoiName(), r.getCentroidX(), r.getCentroidY(), r.getArea()));
        }
        return io.qtrace.chain.ObjectFingerprint.of(objs);
    }

    private String exportAnnotationsWithAuthors(Collection<PathObject> annotations,
                                                  Path outputDir, String imageName) throws IOException {
        if (annotations.isEmpty()) return null;

        String base  = imageName.replaceAll("[^a-zA-Z0-9_-]", "_");
        String fname = base + "_annotations.geojson";

        com.google.gson.Gson baseGson = GsonTools.getInstance(false);
        JsonObject fc = new JsonObject();
        fc.addProperty("type", "FeatureCollection");
        JsonArray features = new JsonArray();

        for (PathObject ann : annotations) {
            try {
                JsonObject feature = JsonParser.parseString(baseGson.toJson(ann)).getAsJsonObject();
                JsonObject props;
                if (feature.has("properties") && feature.get("properties").isJsonObject()) {
                    props = feature.getAsJsonObject("properties");
                } else {
                    props = new JsonObject();
                    feature.add("properties", props);
                }
                String author = ActionLogger.retrieveAnnotationMeta(ann, "qtrace.author");
                String captAt = ActionLogger.retrieveAnnotationMeta(ann, "qtrace.captured_at");
                props.addProperty("qtrace:author", author != null ? author : "unknown");
                props.addProperty("qtrace:uuid",   ann.getID().toString());
                if (captAt != null) props.addProperty("qtrace:captured_at", captAt);
                features.add(feature);
            } catch (Exception ignored) {}
        }
        fc.add("features", features);

        Files.createDirectories(outputDir);
        Files.writeString(outputDir.resolve(fname), GSON.toJson(fc));
        return fname;
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static String getHostname() {
        try { return InetAddress.getLocalHost().getHostName(); }
        catch (Exception e) { return "unknown"; }
    }

    private static String csv(String s) {
        if (s == null) return "";
        if (s.contains(",") || s.contains("\"") || s.contains("\n"))
            return "\"" + s.replace("\"", "\"\"") + "\"";
        return s;
    }

    // PathObject.getDescription() lives on PathAnnotationObject in QuPath 0.5.1 — access via reflection
    private static String getAnnotationDescription(PathObject obj) {
        try {
            var m = obj.getClass().getMethod("getDescription");
            Object val = m.invoke(obj);
            return val != null ? val.toString() : null;
        } catch (Exception ignored) { return null; }
    }

    // getColorRGB() was renamed/removed between QuPath 0.5.x and 0.7.x — try both names
    private static Integer getObjectColor(Object obj) {
        for (String name : new String[]{"getColorRGB", "getColor"}) {
            try {
                var m = obj.getClass().getMethod(name);
                Object val = m.invoke(obj);
                return val instanceof Integer i ? i : null;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /**
     * The image's channels in order, each {@code {name, color?}} ({@code #rrggbb}): the names carry the markers
     * ("FITC (pan-cytokeratin)") when the lab named them so. An RGB brightfield image lists Red, Green, Blue.
     */
    static JsonArray channelList(java.util.List<ImageChannel> channels) {
        JsonArray arr = new JsonArray();
        if (channels == null) return arr;
        for (ImageChannel ch : channels) {
            JsonObject c = new JsonObject();
            c.addProperty("name", ch.getName());
            Integer rgb = ch.getColor();
            if (rgb != null) c.addProperty("color", String.format(java.util.Locale.ROOT, "#%06x", rgb & 0xFFFFFF));
            arr.add(c);
        }
        return arr;
    }

    /** The image's pixel size and magnification as QuPath holds them now (Image tab). */
    private static JsonObject pixelCalibrationOf(ImageData<BufferedImage> imageData) {
        var server = imageData.getServer();
        return pixelCalibration(server.getPixelCalibration(), server.getMetadata().getMagnification());
    }

    /**
     * Pixel size block. {@code calibrated} false = the image has no size in µm (QuPath shows
     * "px"): no size is written then, never a guessed one. An unknown magnification or z spacing
     * is left out rather than written as NaN.
     */
    static JsonObject pixelCalibration(PixelCalibration cal, double magnification) {
        JsonObject c = new JsonObject();
        boolean calibrated = cal != null && cal.hasPixelSizeMicrons();
        c.addProperty("calibrated", calibrated);
        if (calibrated) {
            c.addProperty("pixel_width_um",  cal.getPixelWidthMicrons());
            c.addProperty("pixel_height_um", cal.getPixelHeightMicrons());
        }
        if (cal != null && cal.hasZSpacingMicrons()) c.addProperty("z_spacing_um", cal.getZSpacingMicrons());
        if (Double.isFinite(magnification) && magnification > 0) c.addProperty("magnification", magnification);
        return c;
    }

    /** Session {@code git} block — the commit this session extends — or null when there is none. */
    static JsonObject gitBlock(String parentCommit) {
        if (parentCommit == null || parentCommit.isBlank()) return null;
        JsonObject git = new JsonObject();
        git.addProperty("parent_commit", parentCommit);
        return git;
    }
}
