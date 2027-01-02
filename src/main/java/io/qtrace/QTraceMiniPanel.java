package io.qtrace;

import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.text.Font;
import javafx.util.Duration;
import qupath.lib.gui.QuPathGUI;

import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

/**
 * The mini-panel: the panel's buttons as a compact column floating over QuPath's viewers (see
 * {@link ViewerOverlay}), against their right edge by default and dragged anywhere over the
 * image by its ⠿ handle — the position is remembered across sessions:
 *
 * <pre>
 *  ⠿ ✕  ●  [⚠]  Stamp │ Upload Replay │ Version(s) Report │ Dashboard Import Reset │ ⚙ ⤢
 * </pre>
 *
 * A view over a {@link QTracePanel} built but not shown — same state, same actions: ⤢ shows
 * that panel's window (counters, integrity alert, activity log).
 */
public final class QTraceMiniPanel {

    private static final double MARGIN = 8; // kept between the column and the viewers' edges
    // The top row (handle + close) sets the column's width; icons are sized to fill it.
    private static final double ICON = 26, GLYPH = 22;
    private static final Preferences PREFS = Preferences.userNodeForPackage(QTraceMiniPanel.class);
    private static final String PREF_X = "miniPanelX", PREF_Y = "miniPanelY";

    private final QuPathGUI qupath;
    private final QTraceController controller;
    private final QTracePanel panel;
    private final VBox column;
    private final Pane layer; // full-size, click-through; the column sits in it
    private ViewerOverlay overlay;
    // Where the column sits, as fractions of the free space (1, 0.5 = right edge, vertically centred).
    private double fx = PREFS.getDouble(PREF_X, 1.0), fy = PREFS.getDouble(PREF_Y, 0.5);
    private double dragDx, dragDy;

    private Circle captureDot;
    private EncryptBadge encryptBadge;
    private Node pauseIcon, startIcon, resumeSpinner;
    private boolean resuming; // ▶ Start was double-clicked: the last project and image are opening
    private StackPane statusBox;
    private Timeline captureBlink;
    private Label integrityBadge;
    private Button stampBtn, uploadBtn, resetBtn;
    private boolean uploadInvite; // Upload stands greyed for "sign in first", not for the upload
    private StackPane uploadSlot; // the Upload button, or a spinner while a push is running
    private Node uploadSpinner;

    /** Docks the column over the viewers; null if QuPath's layout isn't one {@link ViewerOverlay} knows. FX thread. */
    public static QTraceMiniPanel dock(QuPathGUI qupath, QTraceController controller, QTracePanel panel) {
        QTraceMiniPanel mini = new QTraceMiniPanel(qupath, controller, panel);
        mini.overlay = ViewerOverlay.dock(qupath, mini.layer);
        if (mini.overlay == null) return null;
        panel.setKeepAliveOnClose(true);
        return mini;
    }

    /** Public for the screenshot harness, which builds the column without docking it in QuPath. */
    public QTraceMiniPanel(QuPathGUI qupath, QTraceController controller, QTracePanel panel) {
        this.qupath = qupath;
        this.controller = controller;
        this.panel = panel;
        column = new VBox(3);
        column.setAlignment(Pos.TOP_CENTER);
        column.setPadding(new Insets(6, 5, 6, 5));
        column.setStyle("-fx-background-color: -qt-glass94; -fx-background-radius: 10;"
            + "-fx-border-color: " + QTracePanel.BORDER + "; -fx-border-radius: 10;"
            + "-fx-effect: dropshadow(gaussian, rgba(0,0,0,0.45), 12, 0, 0, 3);");
        layer = new Pane(column);
        layer.setPickOnBounds(false); // only the column catches clicks — the image stays usable
        layer.widthProperty().addListener((o, a, b) -> place());
        layer.heightProperty().addListener((o, a, b) -> place());
        column.widthProperty().addListener((o, a, b) -> place());
        column.heightProperty().addListener((o, a, b) -> place());
        rebuild();
        // A module can load after the column was drawn: its button comes in then.
        PanelExtensions.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        Players.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        PendingModules.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        PayloadCiphers.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        VersionGraphs.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        ToolWelcomes.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        PanelProfile.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        WorkspacePushes.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        Dashboards.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        BatchImports.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        ModuleEntitlements.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        UploadInvite.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        MiniPanelChoice.onChange(QTraceMiniPanel.class, () -> javafx.application.Platform.runLater(this::rebuild));
        panel.addStateListener(this::refresh);
        // Opening or closing a project switches ▶ Start ↔ pause, with or without an image.
        var project = qupath.projectProperty();
        if (project != null) project.addListener((o, a, b) -> refresh());
    }

    public boolean isDocked() { return overlay != null; }

    /**
     * ⤢: the column leaves the image while the full panel is shown — one or the other, never
     * both. The panel itself lives on; {@link #redock()} (the full panel's ⤡) brings the column back.
     */
    public void hideForFullPanel() {
        if (overlay == null) return;
        overlay.undock();
        overlay = null;
        stopBlink();
        panel.setKeepAliveOnClose(false); // closing the full window now closes the panel
    }

    /** ✕: takes the column off the image and closes the panel; "Panel" brings it back. */
    private void close() {
        if (overlay == null) return;
        overlay.undock();
        overlay = null;
        stopBlink();
        panel.setKeepAliveOnClose(false);
        panel.releaseIfHidden();
    }

    /** Puts a closed column back over the viewers; false if QuPath's layout isn't one the overlay knows. */
    public boolean redock() {
        if (overlay != null) return true;
        overlay = ViewerOverlay.dock(qupath, layer);
        if (overlay == null) return false;
        panel.setKeepAliveOnClose(true);
        refresh();
        return true;
    }

    /** The column itself — for the screenshot harness. */
    public VBox column() { return column; }

    /** Rebuilds the buttons — the entitlement decides which groups exist. FX thread. */
    public void rebuild() {
        stopBlink();
        uploadBtn = null;
        uploadSlot = null;
        List<Node> nodes = new ArrayList<>();

        Label handle = new Label("⠿");
        handle.setFont(Font.font("System", 16));
        Theme.text(handle, QTracePanel.TEXT_MUTED);
        handle.setCursor(Cursor.MOVE);
        handle.setTooltip(tip("Drag to move the panel"));
        handle.setOnMousePressed(this::startDrag);
        handle.setOnMouseDragged(this::drag);
        handle.setOnMouseReleased(e -> endDrag());

        Button closeBtn = boxed("✕", "Close");
        closeBtn.setOnAction(e -> close());
        javafx.scene.layout.HBox top = new javafx.scene.layout.HBox(4, handle, closeBtn);
        top.setAlignment(Pos.CENTER);
        nodes.add(top);

        // Passive capture status — a red dot (blinking) while recording, grey pause bars when paused.
        captureDot = new Circle(6, Theme.web(QTracePanel.RED));
        javafx.scene.shape.Rectangle bar1 = new javafx.scene.shape.Rectangle(3.5, 12, Theme.web(QTracePanel.TEXT_MUTED));
        javafx.scene.shape.Rectangle bar2 = new javafx.scene.shape.Rectangle(3.5, 12, Theme.web(QTracePanel.TEXT_MUTED));
        javafx.scene.layout.HBox bars = new javafx.scene.layout.HBox(3.5, bar1, bar2);
        bars.setAlignment(Pos.CENTER);
        pauseIcon = bars;
        // ▶ Start — shown instead while no project is open: one click lists the recent projects.
        javafx.scene.shape.Polygon play = new javafx.scene.shape.Polygon(0, 0, 13, 7.5, 0, 15);
        Theme.fill(play, QTracePanel.GREEN);
        startIcon = play;
        resumeSpinner = spinner(15, QTracePanel.GREEN);
        resumeSpinner.setVisible(false);
        StackPane dotBox = new StackPane(pauseIcon, captureDot, startIcon, resumeSpinner);
        statusBox = dotBox;
        TourHighlight.tag(dotBox, "start");
        // One click: the recent projects. Double-click: straight back to the last project and
        // image — so the single click waits a moment to see whether a second one follows.
        javafx.animation.PauseTransition single = new javafx.animation.PauseTransition(Duration.millis(260));
        // runLater: a dialog can't be shown-and-waited from inside an animation callback.
        single.setOnFinished(e -> javafx.application.Platform.runLater(controller::startWork));
        // With a project open (recording or paused), a double-click closes the project — the
        // counterpart of ▶ Start. QuPath asks about unsaved work, as with its own menu.
        // Recording or capture paused: one click pauses or resumes the capture (as the Logbook's
        // Live), waiting a moment in case a second click (close the project) follows.
        javafx.animation.PauseTransition pauseClick = new javafx.animation.PauseTransition(Duration.millis(260));
        pauseClick.setOnFinished(e -> {
            if (controller.hasActiveImage()) controller.setCapturePaused(!controller.isCapturePaused());
        });
        dotBox.setOnMouseClicked(e -> {
            if (resuming) return;
            if (!startIcon.isVisible()) {
                if (e.getClickCount() == 2) { pauseClick.stop(); controller.closeProject(); }
                else if (e.getClickCount() == 1) pauseClick.playFromStart();
                return;
            }
            if (e.getClickCount() >= 2) { single.stop(); resume(); }
            else single.playFromStart();
        });
        dotBox.setPadding(new Insets(3, 0, 12, 0));
        nodes.add(dotBox);
        // The Encrypt module's padlock, attached to the dot: no gap between the two.
        encryptBadge = new EncryptBadge(19, () -> QTraceSettingsDialog.show(qupath));
        TourHighlight.tag(encryptBadge, "encrypt");
        if (encryptBadge.isManaged()) dotBox.setPadding(new Insets(3, 0, 1, 0));
        VBox.setMargin(encryptBadge, new Insets(0, 0, 8, 0));
        nodes.add(encryptBadge);

        // Integrity alert for the open image — hidden unless its stamp no longer holds.
        integrityBadge = new Label();
        integrityBadge.setFont(Font.font("System", 18));
        integrityBadge.setCursor(Cursor.HAND);
        integrityBadge.setOnMouseClicked(e -> {
            Runnable why = panel.integrityOnWhy();
            if (why != null) why.run();
        });
        nodes.add(integrityBadge);

        Color teal = Theme.web(QTracePanel.CTA_TEAL);
        stampBtn = button(c -> panel.scaledIcon(panel.iconStamp(teal), ICON), "btn.stamp.caption", teal);
        TourHighlight.tag(stampBtn, "stamp");
        stampBtn.setOnAction(e -> controller.recordTrace());

        // Workspace & Analyse — same rule as the panel's toolbar: only when licensed & active,
        // except Replay, which is there as soon as a module brings the player.
        Color workspace = Theme.web(QTracePanel.GROUP_WORKSPACE);
        boolean licensed = QTracePluginManager.isEntitled();
        // A module that arrived but does not run yet (it starts after the restart) has its button greyed.
        boolean playerWait = Players.entitled() == null && PendingModules.awaiting("player");
        boolean versionsWait = VersionGraphs.entitled() == null && PendingModules.awaiting("versiongraph");
        boolean player = Players.entitled() != null || playerWait;
        boolean versions = VersionGraphs.entitled() != null || versionsWait;
        Button reportBtn = null, replayBtn = null, versionsBtn = null;
        // Upload: there once a module has brought the upload (WorkspacePushes). On a workstation
        // without an account it is greyed, and a click opens Getting started (UploadInvite).
        UploadInvite.State upload = UploadInvite.state();
        uploadInvite = upload == UploadInvite.State.SIGN_IN;
        if (uploadInvite) {
            uploadBtn = TourHighlight.tag(button(icon(panel::iconUpload), "btn.upload.caption", workspace), "upload");
            uploadBtn.setTooltip(tip(QTraceI18n.t("btn.upload.signin.tooltip")));
            uploadBtn.setOpacity(0.45); // greyed, yet clickable: a disabled button could not say why
            uploadBtn.setOnAction(e -> UploadInvite.open());
            uploadSlot = new StackPane(uploadBtn);
        }
        if (upload == UploadInvite.State.UPLOAD) {
            uploadBtn = TourHighlight.tag(button(QTracePanel.welcomeMarked("upload", icon(panel::iconUpload)), "btn.upload.caption", workspace), "upload");
            uploadBtn.setOnAction(e -> QTracePanel.welcomeFirst("upload", controller::pushToWorkspace));
            uploadSlot = new StackPane(uploadBtn);
            uploadSpinner = uploadSpinner();
        }
        if (licensed) {
            reportBtn = TourHighlight.tag(button(icon(panel::iconReport), "btn.report.caption", workspace), "report");
            reportBtn.setOnAction(e -> controller.generateActivityReport());
        }
        if (player) {
            replayBtn = TourHighlight.tag(button(QTracePanel.welcomeMarked("player", icon(panel::iconReplay)), "btn.replay.caption", workspace), "player");
            replayBtn.setOnAction(e -> QTracePanel.welcomeFirst("player", controller::openReplayDialog));
            if (playerWait) pendingLook(replayBtn, "Replay");
        }
        if (versions) {
            versionsBtn = TourHighlight.tag(button(QTracePanel.welcomeMarked("versiongraph", icon(panel::iconVersions)), "btn.versions.caption", workspace), "versiongraph");
            versionsBtn.setOnAction(e -> QTracePanel.welcomeFirst("versiongraph", controller::showCommitGraph));
            if (versionsWait) pendingLook(versionsBtn, "Version(s)");
        }

        Color tools = Theme.web(QTracePanel.GROUP_TOOLS);
        // Dashboard: there once a module has brought it (Dashboards).
        Button dashboardBtn = Dashboards.entitled() == null ? null
            : button(QTracePanel.welcomeMarked("dashboard", icon(panel::iconDashboard)), "btn.dashboard.caption", tools);
        if (dashboardBtn != null) TourHighlight.tag(dashboardBtn, "dashboard");
        if (dashboardBtn != null) dashboardBtn.setOnAction(e -> QTracePanel.welcomeFirst("dashboard", controller::showDashboard));
        // Import: there once a module has brought it (BatchImports).
        Button importBtn = BatchImports.entitled() == null ? null
            : button(QTracePanel.welcomeMarked("import", icon(panel::iconImport)), "btn.import.caption", tools);
        if (importBtn != null) importBtn.setOnAction(e -> QTracePanel.welcomeFirst("import", controller::startBatchExport));
        if (importBtn != null) TourHighlight.tag(importBtn, "import");
        resetBtn = button(icon(panel::iconReset), "btn.reset.caption", Theme.web(QTracePanel.RED));
        TourHighlight.tag(resetBtn, "reset");
        resetBtn.setOnAction(e -> panel.askAndReset());

        // The tools the user chose (MiniPanelChoice); without a choice, qTrace's own mini-panel
        // or the one the organization chose (PanelProfile).
        java.util.Map<String, Node> byTool = new java.util.HashMap<>();
        byTool.put(PanelProfile.STAMP, stampBtn);
        byTool.put(PanelProfile.RESET, resetBtn);
        if (uploadSlot != null)   byTool.put(PanelProfile.UPLOAD, uploadSlot);
        if (reportBtn != null)    byTool.put(PanelProfile.REPORT, reportBtn);
        if (replayBtn != null)    byTool.put(PanelProfile.PLAYER, replayBtn);
        if (versionsBtn != null)  byTool.put(PanelProfile.VERSIONS, versionsBtn);
        if (dashboardBtn != null) byTool.put(PanelProfile.DASHBOARD, dashboardBtn);
        if (importBtn != null)    byTool.put(PanelProfile.IMPORT, importBtn);
        List<String> chosen = MiniPanelChoice.tools();
        java.util.Set<String> drawn = new java.util.HashSet<>();
        for (String tool : chosen != null ? chosen : defaultLayout()) {
            if (SEPARATOR.equals(tool)) { nodes.add(separator()); continue; }
            if (!drawn.add(tool)) continue; // a module with several buttons: all of them at its first place
            Node node = byTool.get(tool);
            if (node != null) nodes.add(node);
            else addModuleButtons(nodes, PanelExtensions.ofModule(tool));
        }

        Color admin = Theme.web(QTracePanel.GROUP_ADMIN);
        nodes.add(separator());
        Button settingsBtn = titled(c -> panel.scaledIcon(panel.iconSettings(c), GLYPH), "Settings", admin);
        TourHighlight.tag(settingsBtn, "settings");
        settingsBtn.setOnAction(e -> QTraceSettingsDialog.show(qupath));
        // Same glyph and look as the mini-player's ⤢.
        Button expandBtn = boxed("⤢", "Full panel");
        TourHighlight.tag(expandBtn, "expand");
        expandBtn.setOnAction(e -> controller.switchToFullPanel());
        // Smaller than the rest: not part of the daily workflow, but always one click away.
        Button issueBtn = titled(QTraceMiniPanel::reportIcon,
            QTraceI18n.t("report.menu").replace("...", ""), admin);
        TourHighlight.tag(issueBtn, "issue");
        issueBtn.setOnAction(e -> IssueReportDialog.show(qupath));
        nodes.add(settingsBtn);
        nodes.add(issueBtn);
        // The reduce / enlarge button is always the last one, at the very bottom.
        VBox.setMargin(expandBtn, new Insets(4, 0, 0, 0));
        nodes.add(expandBtn);

        column.getChildren().setAll(nodes);
        refresh();
        TourHighlight.reapply();
    }

    private static final String SEPARATOR = "|";

    /**
     * qTrace's own mini-panel, as tool names and {@link #SEPARATOR}s between its groups — or, when
     * the organization chose its panel ({@link PanelProfile}), its tools in its order. The
     * modules' buttons stand under the button they go with: those that follow Stamp in the panel
     * ({@link PanelExtensions#CAPTURE}, the Logbook) right under Stamp.
     */
    static List<String> defaultLayout() {
        List<String> profile = PanelProfile.tools();
        if (profile != null) return List.copyOf(profile);
        boolean licensed = QTracePluginManager.isEntitled();
        // A module that arrived but does not run yet has its button too, greyed.
        boolean player = Players.entitled() != null || PendingModules.awaiting("player");
        boolean versions = VersionGraphs.entitled() != null || PendingModules.awaiting("versiongraph");
        UploadInvite.State upload = UploadInvite.state();
        boolean uploads = upload == UploadInvite.State.UPLOAD || upload == UploadInvite.State.SIGN_IN;
        List<String> out = new ArrayList<>();
        out.add(PanelProfile.STAMP);
        for (PanelExtensions.Entry e : PanelExtensions.entitled(PanelExtensions.CAPTURE)) out.add(e.module());
        if (licensed || player || uploads || (versions && !licensed)) out.add(SEPARATOR);
        if (uploads) out.add(PanelProfile.UPLOAD);
        if (player) out.add(PanelProfile.PLAYER);
        if (licensed || (player && versions)) out.add(SEPARATOR);
        if (versions) out.add(PanelProfile.VERSIONS);
        if (licensed) {
            for (PanelExtensions.Entry e : PanelExtensions.entitled(PanelExtensions.VERSIONS)) out.add(e.module());
            out.add(PanelProfile.REPORT);
        }
        out.add(SEPARATOR);
        if (Dashboards.entitled() != null) out.add(PanelProfile.DASHBOARD);
        for (PanelExtensions.Entry e : PanelExtensions.entitled(PanelExtensions.DASHBOARD)) out.add(e.module());
        if (BatchImports.entitled() != null) out.add(PanelProfile.IMPORT);
        out.add(PanelProfile.RESET);
        return out;
    }

    /** The tools of qTrace's own mini-panel, in its order: what the mini-panel mode starts from. */
    static List<String> defaultTools() {
        List<String> out = new ArrayList<>();
        for (String t : defaultLayout()) if (!SEPARATOR.equals(t) && !out.contains(t)) out.add(t);
        return out;
    }

    /** Modules' buttons ({@link PanelExtensions}): under the button they go with, or where the organization's panel puts them. */
    /** A button of a module that arrived but starts after the restart: greyed, and it says so. */
    private void pendingLook(Button b, String tool) {
        b.setOpacity(0.45);
        b.setTooltip(tip(QTraceI18n.t("pending.tooltip").replace("{0}", tool)));
        b.setOnAction(e -> PendingModules.explain(qupath.getStage(), tool));
    }

    private void addModuleButtons(List<Node> nodes, List<PanelExtensions.Entry> entries) {
        for (PanelExtensions.Entry entry : entries) {
            Color hover = Theme.web(QTracePanel.groupOf(entry));
            Button b = titled(QTracePanel.welcomeMarked(entry.module(), icon(QTracePanel.moduleIcon(entry))), entry.label(), hover);
            TourHighlight.tag(b, entry.module());
            b.setOnAction(e -> QTracePanel.welcomeFirst(entry.module(), () -> QTracePanel.runModuleEntry(entry)));
            nodes.add(b);
        }
    }

    /** Re-renders from the panel's state — on every state change. FX thread. */
    private void refresh() {
        boolean recording = panel.isRecordingActive();
        if (encryptBadge != null) encryptBadge.refresh();
        // ▶ Start with no project open; then a red dot while recording, grey pause bars otherwise.
        boolean start = !recording && controller.needsProject();
        startIcon.setVisible(start && !resuming);
        resumeSpinner.setVisible(resuming);
        captureDot.setVisible(recording && !resuming);
        pauseIcon.setVisible(!recording && !start && !resuming);
        statusBox.setCursor(start && !resuming ? Cursor.HAND : null);
        Tooltip.install(statusBox, tip(resuming ? "Opening the last project and image…" : start ? "Start — click: recent projects · double-click: last project and image"
            : (recording ? "Recording — click: pause the capture" : !controller.isCapturePaused() ? "Paused"
                : controller.hasActiveImage() ? "Capture paused — click: resume" : QTraceI18n.t("capture.paused.noimage"))
              + " · double-click: close the project"));
        if (recording && captureBlink == null) startBlink();
        else if (!recording) stopBlink();

        StampIntegrity.State state = panel.integrityState();
        boolean alert = state.isAlert();
        integrityBadge.setVisible(alert);
        integrityBadge.setManaged(alert);
        if (alert) {
            boolean corrupted = QTracePanel.integrityCorrupted(state);
            integrityBadge.setText(corrupted ? "⛔" : "⚠");
            Theme.text(integrityBadge, corrupted ? QTracePanel.RED : QTracePanel.PEACH);
            integrityBadge.setTooltip(tip(QTracePanel.integrityMessage(state) + " — click for details"));
        }

        // Teal only when it can be clicked; greyed like Upload otherwise (no image, nothing captured).
        boolean canStamp = panel.isStampEnabled();
        if (stampBtn != null && stampBtn.isDisable() == canStamp)
            stampBtn.setGraphic(panel.scaledIcon(panel.iconStamp(
                Theme.web(canStamp ? QTracePanel.CTA_TEAL : QTracePanel.TEXT_MUTED)), ICON));
        enable(stampBtn, canStamp);
        if (!uploadInvite) enable(uploadBtn, panel.isPushEnabled());
        if (uploadSlot != null && !uploadInvite) {
            Node shown = panel.isPushInProgress() ? uploadSpinner : uploadBtn;
            if (uploadSlot.getChildren().get(0) != shown) uploadSlot.getChildren().setAll(shown);
        }
        enable(resetBtn, controller.hasActiveImage());
    }

    private static void enable(Button b, boolean enabled) {
        if (b == null) return;
        b.setDisable(!enabled);
        b.setOpacity(enabled ? 1.0 : 0.45);
    }

    private java.util.function.Function<Color, Node> icon(java.util.function.Function<Color, javafx.scene.Group> vector) {
        return c -> panel.scaledIcon(vector.apply(c), ICON);
    }

    /** A small framed text button — the mini-player's button look (QTraceMiniPlayerBar.style). */
    private static Button boxed(String text, String title) {
        Button b = new Button(text);
        b.setTooltip(tip(title));
        b.setStyle("-fx-background-color: " + QTracePanel.BG_SURFACE + "; -fx-text-fill: " + QTracePanel.TEXT_MAIN + ";"
            + "-fx-border-color: " + QTracePanel.BORDER + "; -fx-border-radius: 4; -fx-background-radius: 4;"
            + "-fx-cursor: hand; -fx-padding: 2 7 2 7;");
        return b;
    }

    /** A button named by its panel caption (i18n key) — the name shows the moment it is hovered. */
    private Button button(java.util.function.Function<Color, Node> icon, String captionKey, Color hover) {
        return titled(icon, QTraceI18n.t(captionKey), hover);
    }

    private Button titled(java.util.function.Function<Color, Node> icon, String title, Color hover) {
        Button b = panel.iconOnlyButton(icon, title, hover);
        b.setTooltip(tip(title));
        return b;
    }

    /** Icons carry no caption here, so their name must not wait for the usual tooltip delay. */
    private static Tooltip tip(String text) {
        Tooltip t = new Tooltip(text);
        t.setShowDelay(Duration.ZERO);
        return t;
    }

    /**
     * ▶ Start, double-clicked: a spinner takes the place of ▶ until the last project and its
     * image are open. Opening starts on a later pulse, so that the spinner is drawn first.
     */
    private void resume() {
        resuming = true;
        refresh();
        javafx.application.Platform.runLater(() -> controller.resumeLastWork(() -> {
            resuming = false;
            refresh();
        }));
    }

    private static javafx.scene.control.ProgressIndicator spinner(double size, String color) {
        javafx.scene.control.ProgressIndicator spin = new javafx.scene.control.ProgressIndicator();
        spin.setPrefSize(size, size);
        spin.setMaxSize(size, size);
        spin.setMouseTransparent(true); // the box below takes the hover
        spin.setStyle("-fx-progress-color: " + color + ";");
        return spin;
    }

    /** Stands in for the Upload button while a push runs — nothing to click, just what is going on. */
    private static Node uploadSpinner() {
        javafx.scene.control.ProgressIndicator spin = spinner(ICON, QTracePanel.GROUP_WORKSPACE);
        StackPane box = new StackPane(spin);
        box.setPadding(new Insets(3));
        Tooltip.install(box, tip("Upload in progress…"));
        return box;
    }

    /** A speech bubble with an exclamation mark — "tell us": bug or feature request. */
    static Node reportIcon(Color c) {
        javafx.scene.shape.Path bubble = new javafx.scene.shape.Path(
            new javafx.scene.shape.MoveTo(3, 2),
            new javafx.scene.shape.LineTo(13, 2),
            new javafx.scene.shape.QuadCurveTo(15, 2, 15, 4),
            new javafx.scene.shape.LineTo(15, 9),
            new javafx.scene.shape.QuadCurveTo(15, 11, 13, 11),
            new javafx.scene.shape.LineTo(7.5, 11),
            new javafx.scene.shape.LineTo(4.5, 14),
            new javafx.scene.shape.LineTo(4.5, 11),
            new javafx.scene.shape.LineTo(3, 11),
            new javafx.scene.shape.QuadCurveTo(1, 11, 1, 9),
            new javafx.scene.shape.LineTo(1, 4),
            new javafx.scene.shape.QuadCurveTo(1, 2, 3, 2),
            new javafx.scene.shape.ClosePath());
        bubble.setStroke(c);
        bubble.setStrokeWidth(1.3);
        bubble.setFill(Color.TRANSPARENT);
        bubble.setStrokeLineJoin(javafx.scene.shape.StrokeLineJoin.ROUND);
        javafx.scene.shape.Line bar = new javafx.scene.shape.Line(8, 4.3, 8, 7);
        bar.setStroke(c);
        bar.setStrokeWidth(1.4);
        bar.setStrokeLineCap(javafx.scene.shape.StrokeLineCap.ROUND);
        return new javafx.scene.Group(bubble, bar, new Circle(8, 9, 0.8, c));
    }

    private static Region separator() {
        Region sep = new Region();
        sep.setPrefSize(ICON, 1);
        sep.setMinHeight(1);
        sep.setMaxSize(ICON, 1);
        sep.setStyle("-fx-background-color: " + QTracePanel.BORDER + ";");
        VBox.setMargin(sep, new Insets(3, 0, 3, 0));
        return sep;
    }

    private void startBlink() {
        captureBlink = new Timeline(
            new KeyFrame(Duration.ZERO,         new KeyValue(captureDot.opacityProperty(), 1.0)),
            new KeyFrame(Duration.millis(1200), new KeyValue(captureDot.opacityProperty(), 0.35)),
            new KeyFrame(Duration.millis(2400), new KeyValue(captureDot.opacityProperty(), 1.0))
        );
        captureBlink.setCycleCount(Timeline.INDEFINITE);
        captureBlink.play();
    }

    private void stopBlink() {
        if (captureBlink != null) { captureBlink.stop(); captureBlink = null; }
        if (captureDot != null) captureDot.setOpacity(1.0);
    }

    /** Puts the column at its remembered spot, inside the viewers whatever their size. */
    private void place() {
        column.relocate(
            MiniPanelPlacement.position(fx, layer.getWidth(), column.getWidth(), MARGIN),
            MiniPanelPlacement.position(fy, layer.getHeight(), column.getHeight(), MARGIN));
    }

    private void startDrag(MouseEvent e) {
        dragDx = e.getSceneX() - column.getLayoutX();
        dragDy = e.getSceneY() - column.getLayoutY();
    }

    private void drag(MouseEvent e) {
        fx = MiniPanelPlacement.fraction(e.getSceneX() - dragDx, layer.getWidth(), column.getWidth(), MARGIN, fx);
        fy = MiniPanelPlacement.fraction(e.getSceneY() - dragDy, layer.getHeight(), column.getHeight(), MARGIN, fy);
        place();
    }

    private void endDrag() {
        PREFS.putDouble(PREF_X, fx);
        PREFS.putDouble(PREF_Y, fy);
    }
}
