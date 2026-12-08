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

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.control.Dialog;
import javafx.scene.control.ButtonType;
import qupath.lib.gui.QuPathGUI;
import qupath.lib.projects.ProjectImageEntry;
import qupath.lib.scripting.languages.ExecutableLanguage;
import qupath.lib.scripting.languages.ScriptLanguage;

/**
 * Records the Script Editor's "Run for project" and "Run for project (without saving)" ({@link ProjectRun}).
 * <p>
 * QuPath gives no hook into that run, so this reaches into the editor (QuPath 0.6 and 0.7 alike): it wraps the
 * two menu actions, and while one runs it puts a {@link ProjectRunLanguage} in place of the tab's language -
 * the one point QuPath calls for every image, with that image, before saving it. Anything missing and the run
 * is left as QuPath does it, untraced, and the activity log says so.
 * <p>
 * With two images or more that the run saves, "Stamp each image" is asked once before the first image, as
 * the Player asks it for a batch of Targets; at the end each image the script ran on without error is opened
 * and stamped, the others keep their work unstamped, and a summary says which.
 */
final class ProjectRunHook {

    private static final String EDITOR = "qupath.lib.gui.scripting.DefaultScriptEditor";

    private final QuPathGUI qupath;
    private final QTraceController controller;
    private volatile ProjectRun active;

    private ProjectRunHook(QuPathGUI qupath, QTraceController controller) {
        this.qupath = qupath;
        this.controller = controller;
    }

    /** Wraps the editor's two "Run for project" actions; null (and a line in the activity log) when it cannot. FX thread. */
    static ProjectRunHook install(QuPathGUI qupath, QTraceController controller, Object editor) {
        var hook = new ProjectRunHook(qupath, controller);
        try {
            hook.wrap(editor, "runProjectScriptAction", true);
            hook.wrap(editor, "runProjectScriptNoSaveAction", false);
            return hook;
        } catch (Exception e) {
            ActivityLog.add("Run for project will not be recorded (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")");
            return null;
        }
    }

    /** A "Run for project" is running: the editor's single-Run capture leaves the open image alone. */
    boolean running() { return active != null; }

    @SuppressWarnings("unchecked")
    private void wrap(Object editor, String fieldName, boolean saves) throws Exception {
        Object action = field(editorClass(editor), fieldName).get(editor);
        if (action == null) throw new NoSuchFieldException(fieldName + " is null");
        Method get = method(action.getClass(), "getEventHandler");
        Method set = method(action.getClass(), "setEventHandler", Consumer.class);
        Consumer<ActionEvent> original = (Consumer<ActionEvent>) get.invoke(action);
        if (original == null) throw new IllegalStateException(fieldName + " has no handler");
        if (original instanceof Wrapped) return; // a second panel opening: already in place
        set.invoke(action, (Wrapped) e -> runAround(editor, original, e, saves));
    }

    /** The wrapped handler: told apart so the actions are never wrapped twice. */
    private interface Wrapped extends Consumer<ActionEvent> {}

    /** Runs QuPath's own handler (image choice, batch, "Refresh open images?") with the tab's language standing in. FX thread. */
    private void runAround(Object editor, Consumer<ActionEvent> original, ActionEvent e, boolean saves) {
        Object tab;
        Field languageField;
        ScriptLanguage language;
        try {
            Method current = method(editorClass(editor), "getCurrentScriptTab");
            tab = current.invoke(editor);
            languageField = tab == null ? null : field(tab.getClass(), "language");
            language = languageField == null ? null : (ScriptLanguage) languageField.get(tab);
        } catch (Exception ex) {
            ActivityLog.add("Run for project not recorded: " + ex.getMessage());
            original.accept(e);
            return;
        }
        if (!(language instanceof ExecutableLanguage) || language instanceof ProjectRunLanguage) {
            original.accept(e);
            return;
        }
        var project = qupath.getProject();
        ProjectRun run = new ProjectRun(UUID.randomUUID().toString(), tabName(tab),
            project == null ? null : project.getName(), saves);
        ProjectRunLanguage standIn = new ProjectRunLanguage(language, run, size -> askStamp(run, size));
        try {
            languageField.set(tab, standIn);
        } catch (Exception ex) {
            ActivityLog.add("Run for project not recorded: " + ex.getMessage());
            original.accept(e);
            return;
        }
        active = run;
        try {
            original.accept(e);
        } finally {
            try { if (languageField.get(tab) == standIn) languageField.set(tab, language); } catch (Exception ignored) {}
            active = null;
        }
        afterRun(run);
    }

    /** Before the first image, on QuPath's scripting thread: "Stamp each image?" on the FX thread, waited for. */
    private void askStamp(ProjectRun run, int size) {
        if (!ProjectRun.offersStamp(size, run.saves())) return;
        CompletableFuture<Optional<BatchStampDialog.BatchStamp>> answer = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                answer.complete(BatchStampDialog.ask(qupath.getStage(), "qTrace - Run for project",
                    "Stamp each image - " + size + " images",
                    "Each image is stamped once " + run.scriptName() + " has run on it without error."
                        + " An image where the script failed is not stamped; its work stays to check.",
                    "Stamp each image", "Don't stamp"));
            } catch (Throwable t) {
                answer.complete(Optional.empty());
            }
        });
        try {
            answer.get(1, TimeUnit.HOURS).ifPresent(run::stampWith);
        } catch (Exception ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** Once QuPath is done with the run: the activity log, then the stamps when asked for. FX thread. */
    private void afterRun(ProjectRun run) {
        List<ProjectRun.Result> results = run.results();
        if (results.isEmpty()) return;
        long failed = results.stream().filter(r -> r.status() == ProjectRun.Status.FAILED).count();
        ActivityLog.add("Run for project: " + run.scriptName() + " on " + results.size() + " image(s)"
            + (failed > 0 ? ", failed on " + failed : "")
            + (run.saves() ? " - recorded in each image, shown when it is opened" : " - not saved, nothing recorded"));
        for (var r : results)
            if (r.status() == ProjectRun.Status.FAILED)
                ActivityLog.add("  failed on " + r.imageName() + ": " + r.error());
        if (run.stamp() != null && run.saves()) {
            Thread t = new Thread(() -> stampEach(run, results), "qtrace-run-for-project-stamp");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Opens each image the run saved and stamps it, as Import does; never the ones it failed on. Background thread. */
    private void stampEach(ProjectRun run, List<ProjectRun.Result> results) {
        BatchStampDialog.BatchStamp stamp = run.stamp();
        List<String> lines = new ArrayList<>();
        ProjectImageEntry<BufferedImage> back = fxGet(() -> {
            var project = qupath.getProject();
            var data = qupath.getImageData();
            return project == null || data == null ? null : project.getEntry(data);
        });
        controller.holdStampReminder(true);
        int stamped = 0;
        try {
            for (var r : results) {
                String name = r.imageName() != null ? r.imageName() : "an image";
                String why = ProjectRun.whyNotStamped(r.status(), true);
                if (why == null && r.entry() == null) why = "it is not in the project";
                if (why != null) { lines.add("Not stamped - " + name + ": " + why); continue; }
                if (!open(r.entry(), name)) { lines.add("Not stamped - " + name + ": it did not open"); continue; }
                ActionLogger logger = controller.getLogger();
                boolean recorded = fxGet(() -> logger.getCapturedSteps().stream().anyMatch(s ->
                    !s.has("pre_tracking") && s.has("batch") && run.runId().equals(s.getAsJsonObject("batch").get("run_id").getAsString())));
                why = ProjectRun.whyNotStamped(r.status(), recorded);
                if (why != null) { lines.add("Not stamped - " + name + ": " + why); continue; }
                String file = fxGet(() -> {
                    try { return controller.programmaticExport(stamp.validator(), stamp.scope(), stamp.confidence(), stamp.notes()); }
                    catch (Exception ex) { return "!" + ex.getMessage(); }
                });
                if (file == null || file.startsWith("!")) lines.add("Could not stamp " + name + ": " + (file == null ? "" : file.substring(1)));
                else { lines.add("Stamped " + name + " - validated by " + stamp.validator()); stamped++; }
            }
            if (back != null) open(back, back.getImageName());
        } finally {
            controller.holdStampReminder(false);
        }
        lines.forEach(l -> ActivityLog.add("  " + l));
        int done = stamped;
        Platform.runLater(() -> {
            Dialog<ButtonType> d = new Dialog<>();
            d.initOwner(qupath.getStage());
            d.setTitle("qTrace - Run for project");
            d.getDialogPane().getButtonTypes().add(ButtonType.OK);
            DialogLook.apply(d, "Stamped " + done + " of " + results.size() + " images", run.scriptName(),
                DialogLook.text(String.join("\n", lines)), ButtonType.OK, DialogLook.BLUE, null);
            d.show();
        });
    }

    /** Opens the image and waits until qTrace is attached to it with its hash (generous: a large slide). */
    private boolean open(ProjectImageEntry<?> entry, String name) {
        CompletableFuture<Void> opened = new CompletableFuture<>();
        Platform.runLater(() -> { try { controller.openEntry(entry); } finally { opened.complete(null); } });
        try { opened.get(30, TimeUnit.MINUTES); } catch (Exception e) { return false; }
        long deadline = System.currentTimeMillis() + 300_000;
        while (System.currentTimeMillis() < deadline) {
            Boolean ready = fxGet(() -> {
                ActionLogger lg = controller.getLogger();
                var cur = lg == null ? null : lg.getCurrentImageData();
                return cur != null && name.equals(cur.getServer().getMetadata().getName()) && lg.getImageHash() != null;
            });
            if (Boolean.TRUE.equals(ready)) return true;
            try { Thread.sleep(300); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        return false;
    }

    private static <T> T fxGet(java.util.concurrent.Callable<T> c) {
        CompletableFuture<T> f = new CompletableFuture<>();
        Platform.runLater(() -> { try { f.complete(c.call()); } catch (Throwable t) { f.completeExceptionally(t); } });
        try { return f.get(2, TimeUnit.MINUTES); } catch (Exception e) { return null; }
    }

    private static String tabName(Object tab) {
        try { return String.valueOf(method(tab.getClass(), "getName").invoke(tab)); } catch (Exception e) { return null; }
    }

    private static Class<?> editorClass(Object editor) throws ClassNotFoundException {
        for (Class<?> c = editor.getClass(); c != null; c = c.getSuperclass())
            if (EDITOR.equals(c.getName())) return c;
        throw new ClassNotFoundException(EDITOR + " (the Script Editor is " + editor.getClass().getName() + ")");
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass())
            try { Field f = c.getDeclaredField(name); f.setAccessible(true); return f; } catch (NoSuchFieldException ignored) {}
        throw new NoSuchFieldException(name);
    }

    private static Method method(Class<?> type, String name, Class<?>... params) throws NoSuchMethodException {
        for (Class<?> c = type; c != null; c = c.getSuperclass())
            try { Method m = c.getDeclaredMethod(name, params); m.setAccessible(true); return m; } catch (NoSuchMethodException ignored) {}
        throw new NoSuchMethodException(name);
    }
}
