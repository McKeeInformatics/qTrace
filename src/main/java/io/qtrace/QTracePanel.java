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

import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.Parent;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.shape.*;
import javafx.scene.text.*;
import javafx.scene.transform.Scale;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.util.Duration;
import java.util.function.Function;
import qupath.lib.gui.QuPathGUI;

public class QTracePanel {

    // Catppuccin Mocha palette — chosen to complement QuPath's dark theme
    static final String BG_BASE    = "-qt-bg-base";
    static final String BG_SURFACE = "-qt-bg-surface";
    static final String BORDER     = "-qt-border";
    static final String TEXT_MAIN  = "-qt-text-main";
    static final String TEXT_SUB   = "-qt-text-sub";
    static final String TEXT_MUTED = "-qt-text-muted";
    static final String BLUE       = "-qt-blue";
    static final String GREEN      = "-qt-green";
    static final String PEACH      = "-qt-peach";
    static final String RED        = "-qt-red";

    // Toolbar redesign — CTA + functional group accents
    static final String BG_ELEVATED = "-qt-bg-elevated";
    static final String TEXT_FAINT  = "-qt-text-faint";
    static final String CTA_TEAL       = "-qt-cta-teal";
    static final String CTA_TEAL_SOFT  = "-qt-cta-teal-soft";
    static final String CTA_TEAL_BORDER = "-qt-cta-teal-border";
    static final String GROUP_WORKSPACE = "-qt-group-workspace";
    static final String GROUP_TOOLS     = "-qt-group-tools";
    static final String GROUP_ADMIN     = "-qt-group-admin";
    static final String GOLD            = "-qt-gold";

    private final Stage stage;
    private final QuPathGUI qupath;
    private final QTraceController controller;

    // Status widgets
    private Circle   statusDot;
    private Label    statusLabel;
    private Label    imageNameLabel;
    private Label    stepCountLabel;
    private Label    preExistingLabel;
    private Label    corrCountLabel;
    private HBox     integrityRow;
    private Label    integrityLabel;
    private Button   btnIntegrityWhy;

    // Capture status — top-right, on the title's line (passive, non-clickable)
    private Circle   captureDot;
    private Label    captureLabel;
    private HBox     captureBadge;
    private final Tooltip captureTip = new Tooltip();
    private Label    autosaveLabel;
    private Timeline autosaveTicker;
    private io.qtrace.draft.AutosaveScheduler.Event autosaveEvent;
    private Timeline captureBlink;

    // Record button (header) — CTA "Stamp"
    private Button   btnRecord;
    // Cloud push button (Compliance only) — "Upload"
    private Button   btnPush;
    private Button   btnReset;

    // Log
    private TextArea logArea;
    // Receives new ActivityLog lines while this panel is open (history is loaded on build).
    private final java.util.function.Consumer<String> logSink =
        line -> Platform.runLater(() -> appendLog(line));
    // Collapsible Activity log — folded, only its title (with the last line) stays visible.
    private Label    logTitle;
    private VBox     logSection;
    private String   lastLogLine = "";
    // Tall enough for the footer (resize grip, ⤡ back to the mini-panel) to show without resizing,
    // window decorations and the integrity alert included.
    private static final double DEFAULT_HEIGHT       = 560;
    private double   expandedHeight = DEFAULT_HEIGHT;
    private static final double MIN_HEIGHT           = 440;
    private static final double MIN_HEIGHT_COLLAPSED = 200;
    private Label    progressLabel;
    private Timeline progressTimeline;

    // What the controller last pushed — read by the mini-panel (QTraceMiniPanel), a view over this panel.
    private boolean recordingActive, recordReady, pushEnabled, pushInProgress;
    private boolean pushInvite; // Upload stands greyed for "sign in first", not for the upload
    private StampIntegrity.State integrityState = StampIntegrity.State.NO_STAMP;
    private Runnable integrityOnWhy;
    private final java.util.List<Runnable> stateListeners = new java.util.ArrayList<>();
    private boolean keepAliveOnClose; // the mini-panel is docked: closing the window isn't closing the panel

    public QTracePanel(QuPathGUI qupath, QTraceController controller) {
        this.controller = controller;
        this.qupath = qupath;
        this.stage = new Stage();
        stage.initOwner(qupath.getStage());
        stage.initModality(Modality.NONE);
        stage.setTitle(QTraceController.getEditionLabel());
        stage.setResizable(true);
        stage.setMinHeight(MIN_HEIGHT);
        stage.setHeight(DEFAULT_HEIGHT);
        // Narrow on demand: below captionsWidth() the toolbar drops its captions (icons +
        // tooltips), and wraps onto a second line if even that doesn't fit — see applyCompactToolbar.
        stage.setMinWidth(MIN_WIDTH);
        stage.setWidth(captionsWidth());
        stage.widthProperty().addListener((obs, was, now) -> applyCompactToolbar());
        Image logo = loadLogo();
        if (logo != null) stage.getIcons().add(logo);
        // Sized on the Scene too: the stage width alone was once dropped on first show (the window
        // opening at the root's preferred width — icons only, since the 360 px minimum).
        stage.setScene(new Scene(buildRoot(), captionsWidth(), DEFAULT_HEIGHT));
        if (QTraceConfig.get().isPanelLogCollapsed()) Platform.runLater(() -> applyLogCollapsed(true, false));
        stage.setOnCloseRequest(e -> {
            if (keepAliveOnClose) return; // the log keeps filling for the next ⤢
            log("Panel closed — recording state preserved until QuPath restarts.");
            ActivityLog.detach(logSink);
        });
    }

    // ── Root layout ──────────────────────────────────────────────────────────

    private Parent buildRoot() {
        VBox root = new VBox(12);
        root.setPadding(new Insets(16, 16, 4, 16));
        root.setStyle("-fx-background-color: " + BG_BASE + ";");

        logSection = buildLogSection();

        root.getChildren().addAll(
            buildHeader(),
            separator(),
            buildStatusSection(),
            separator(),
            logSection,
            buildFooter()
        );
        // The mini-panel mode's column stands beside the panel, the height of the window.
        HBox.setHgrow(root, Priority.ALWAYS);
        HBox whole = new HBox(root, miniEditor.side());
        whole.setStyle("-fx-background-color: " + BG_BASE + ";");
        return whole;
    }

    // ── Header ───────────────────────────────────────────────────────────────

    private VBox buildHeader() {
        VBox header = new VBox(4);
        FlowPane toolbar = buildToolbarRow();
        miniEditor = new MiniPanelEditor(stage, toolbar, this::redrawToolbar, c -> scaledIcon(iconSettings(c), 20));

        // ── Line 1: logo + title + passive capture status (top-right, title's line) ──
        HBox topLine = new HBox(10);
        topLine.setAlignment(Pos.CENTER_LEFT);

        ImageView logoView = logoView(26);

        String edition = QTracePluginManager.hasCompliance()
            ? "Compliance" + QTraceController.entitlementSuffix()
            : "Core";
        Text title = new Text("qTrace " + edition);
        title.setFont(Font.font("System", FontWeight.BOLD, 18));
        Theme.fill(title, TEXT_MAIN);

        Region topSpacer = new Region();
        HBox.setHgrow(topSpacer, Priority.ALWAYS);

        HBox captureStatus = buildCaptureStatus();

        Button settingsBtn = iconOnlyButton(iconFactory(this::iconSettings), QTraceI18n.t("btn.settings.tooltip"), Theme.web(GROUP_ADMIN));
        settingsBtn.setId("settings-button"); // looked up by the screenshot harness — see ScreenshotHarness
        settingsBtn.setOnAction(e -> QTraceSettingsDialog.show(qupath));

        topLine.getChildren().addAll(logoView, title, topSpacer, captureStatus, miniPanelGear(), settingsBtn);

        // ── Line 2: subtitle + license badge, indented under the title ──
        Text sub = new Text("Workflow Provenance — v" + QTraceController.getDisplayVersion());
        sub.setFont(Font.font("System", 11));
        Theme.fill(sub, TEXT_MUTED);

        VBox metaBlock = new VBox(1, sub, buildLicenseBadge());
        metaBlock.setPadding(new Insets(0, 0, 0, 36));

        header.getChildren().addAll(topLine, metaBlock, toolbar, miniEditor.banner());
        return header;
    }

    /** The blue gear: the mini-panel mode, where the panel's tools are chosen for the mini-panel. */
    private Button miniPanelGear() {
        Button gear = new Button();
        gear.setId("mini-panel-gear"); // looked up by the screenshot harness — see ScreenshotHarness
        // The drawn gear, as Settings' own (the ⚙ glyph is missing from many Linux fonts), in blue.
        gear.setGraphic(scaledIcon(iconSettings(Theme.web(BLUE)), 15));
        gear.setTooltip(new Tooltip(QTraceI18n.t("minipanel.config.tooltip")));
        String idle = "-fx-background-color: transparent; -fx-cursor: hand; -fx-padding: 3 4 3 4; -fx-background-radius: 6;";
        String on = idle + "-fx-background-color: " + Theme.alpha(BLUE, 27) + ";";
        String hover = idle + "-fx-background-color: " + Theme.alpha(BLUE, 13) + ";";
        gear.setStyle(idle);
        gear.setOnMouseEntered(e -> gear.setStyle(miniEditor.active() ? on : hover));
        gear.setOnMouseExited(e -> gear.setStyle(miniEditor.active() ? on : idle));
        gear.setOnAction(e -> miniEditor.toggle());
        // Done turns the mode off too: the gear follows the mode, not its own clicks.
        miniEditor.activeProperty().addListener((o, was, now) -> gear.setStyle(now ? on : idle));
        return gear;
    }

    private MiniPanelEditor miniEditor;

    private boolean miniEditing() { return miniEditor != null && miniEditor.active(); }

    /** Names a toolbar button's tool, as the mini-panel mode and {@link MiniPanelChoice} know it. */
    private static void tool(Button b, String name) { b.getProperties().put(MiniPanelEditor.TOOL, name); }

    private void redrawToolbar() {
        fillToolbarRow();
        applyCompactToolbar();
    }

    // ── Capture status (passive — Recording / Paused) ───────────────────────────

    private HBox buildCaptureStatus() {
        captureDot = new Circle(3.2, Theme.web(TEXT_MUTED));
        captureLabel = styledLabel("Paused", TEXT_MUTED, FontWeight.BOLD, 10);
        // Live autosave status — "Saved · 3 s ago", like a document editor.
        autosaveLabel = styledLabel("", TEXT_MUTED, FontWeight.NORMAL, 10);
        // Recording / Paused: one click pauses or resumes the capture, as the mini-panel's dot.
        captureBadge = new HBox(5, captureDot, captureLabel);
        captureBadge.setAlignment(Pos.CENTER_RIGHT);
        captureBadge.setPickOnBounds(true);
        Tooltip.install(captureBadge, captureTip);
        captureBadge.setOnMouseClicked(e -> {
            if (controller.hasActiveImage()) controller.setCapturePaused(!controller.isCapturePaused());
        });
        // The Encrypt module's padlock, attached to Recording / Paused.
        EncryptBadge encrypt = new EncryptBadge(16, () -> QTraceSettingsDialog.show(qupath));
        PayloadCiphers.onChange(this, () -> Platform.runLater(encrypt::refresh));
        ModuleEntitlements.onChange(encrypt, () -> Platform.runLater(encrypt::refresh));
        HBox box = new HBox(5, autosaveLabel, captureBadge, encrypt);
        box.setAlignment(Pos.CENTER_RIGHT);
        autosaveTicker = new Timeline(new KeyFrame(Duration.seconds(5), e -> renderAutosave()));
        autosaveTicker.setCycleCount(Timeline.INDEFINITE);
        autosaveTicker.play();
        return box;
    }

    /** Called by the autosave writer (any thread) on each save attempt. */
    public void setAutosaveStatus(io.qtrace.draft.AutosaveScheduler.Event event) {
        Platform.runLater(() -> {
            autosaveEvent = event;
            renderAutosave();
        });
    }

    private void renderAutosave() {
        if (autosaveLabel == null) return;
        var e = autosaveEvent;
        if (e == null || !QTraceConfig.get().isAutosaveEnabled()) {
            autosaveLabel.setText("");
            autosaveLabel.setTooltip(null);
            return;
        }
        switch (e.status()) {
            case SAVING -> {
                autosaveLabel.setText(QTraceI18n.t("autosave.saving"));
                Theme.text(autosaveLabel, TEXT_MUTED);
                autosaveLabel.setTooltip(null);
            }
            case SAVED -> {
                long secs = Math.max(0, java.time.Duration.between(e.at(), java.time.Instant.now()).getSeconds());
                String ago = secs < 5  ? QTraceI18n.t("autosave.saved.now")
                           : secs < 60 ? QTraceI18n.f("autosave.saved.seconds", secs)
                                       : QTraceI18n.f("autosave.saved.minutes", secs / 60);
                autosaveLabel.setText(QTraceI18n.f("autosave.saved", ago));
                Theme.text(autosaveLabel, TEXT_MUTED);
                autosaveLabel.setTooltip(null);
            }
            case FAILED -> {
                autosaveLabel.setText("⚠ " + QTraceI18n.t("autosave.failed.short"));
                Theme.text(autosaveLabel, RED);
                autosaveLabel.setTooltip(new Tooltip(QTraceI18n.f("autosave.failed", e.message())));
            }
        }
    }

    private void startCaptureBlink() {
        if (captureBlink != null) captureBlink.stop();
        captureBlink = new Timeline(
            new KeyFrame(Duration.ZERO,           new KeyValue(captureDot.opacityProperty(), 1.0)),
            new KeyFrame(Duration.millis(1200),   new KeyValue(captureDot.opacityProperty(), 0.35)),
            new KeyFrame(Duration.millis(2400),   new KeyValue(captureDot.opacityProperty(), 1.0))
        );
        captureBlink.setCycleCount(Timeline.INDEFINITE);
        captureBlink.play();
    }

    private void stopCaptureBlink() {
        if (captureBlink != null) { captureBlink.stop(); captureBlink = null; }
        if (captureDot != null) captureDot.setOpacity(1.0);
    }

    // ── License badge (medal icon + discreet text) ──────────────────────────────

    /** The signed-in basic account's name, empty without one (a licence, active or not, always wins). */
    private static String accountNameForBadge() {
        String licence = QTraceConfig.get().getLicensePath();
        boolean hasLicence = licence != null && !licence.isBlank();
        return Account.counts(hasLicence, Account.signedIn()) ? Account.displayName(Account.info()) : "";
    }

    private HBox buildLicenseBadge() {
        QTracePlugin entitled = QTracePluginManager.getEntitled();
        String text;
        String iconColor;
        boolean urgent = false; // keep the text itself colored for warning/error states

        LicenseInfo licenseInfo = null;
        String accountName;
        if (entitled != null && entitled.getActiveLicenseInfo() != null) {
            licenseInfo = entitled.getActiveLicenseInfo();
            text = "Certified for " + licenseInfo.name()
                 + "  ·  until " + licenseInfo.expiresAtFormatted().replace("-", "/");
            iconColor = GOLD;
        } else if (!(accountName = accountNameForBadge()).isEmpty()) {
            // Signed in to a basic account: no certificate, said in the neutral colour.
            text = QTraceI18n.f("panel.account.badge", accountName);
            iconColor = TEXT_MUTED;
        } else if (QTracePluginManager.hasCompliance()) {
            text = QTraceI18n.t("license.inactive.header");
            iconColor = QTraceController.entitlementIsError() ? RED : PEACH;
            urgent = true;
        } else {
            text = "Core edition";
            iconColor = TEXT_MUTED;
        }

        Group icon = scaledIcon(iconMedal(Theme.web(iconColor)), 11);
        Label label = styledLabel(text, urgent ? iconColor : TEXT_MUTED, FontWeight.NORMAL, 13);

        if (licenseInfo != null && licenseInfo.email() != null && !licenseInfo.email().isBlank()) {
            Tooltip.install(label, new Tooltip(licenseInfo.email()));
        }

        HBox badge = new HBox(4, icon, label);
        badge.setAlignment(Pos.CENTER_LEFT);
        badge.setId("license-badge"); // looked up by the screenshot harness — see ScreenshotHarness
        return badge;
    }

    // ── Toolbar row (single line, CTA + functional groups) ──────────────────────

    private static final double MIN_WIDTH = 360;
    // Icon buttons whose caption is hidden when the panel is narrower than captionsWidth().
    private final java.util.List<Button> captionedButtons = new java.util.ArrayList<>();

    /**
     * Width at which every toolbar caption fits: the Compliance toolbar carries 9 buttons
     * (Stamp + Upload/Replay/Versions/Report + Dashboard/Import/Reset) — below 760 captions got
     * truncated to "St…"/"Up…"; the Core one (Stamp + Dashboard/Import/Reset) fits in 400, and
     * needs one more button's room for each of Replay and Version(s) a module adds, one less
     * without the module that brings Import.
     */
    private static double captionsWidth() {
        // An organization's panel: Stamp's room, and one button's for each other tool.
        java.util.List<String> profile = PanelProfile.tools();
        if (profile != null)
            return Math.max(MIN_WIDTH, 80 * profile.size() + (profile.contains(PanelProfile.STAMP) ? 80 : 0));
        if (QTracePluginManager.isEntitled()) return 760;
        int extra = (Players.entitled() != null ? 1 : 0) + (VersionGraphs.entitled() != null ? 1 : 0)
            + PanelExtensions.entitled(PanelExtensions.CAPTURE).size();
        if (BatchImports.entitled() == null) extra--;
        return Math.max(MIN_WIDTH, 400 + 80 * extra);
    }

    /** Captions only when they fit; icons alone (names in tooltips) when the panel is narrowed. */
    private void applyCompactToolbar() {
        boolean compact = stage.getWidth() < captionsWidth();
        for (Button b : captionedButtons)
            b.setContentDisplay(compact ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.TOP);
    }

    private FlowPane toolbarRow;

    private FlowPane buildToolbarRow() {
        // Wraps onto a second line once even the caption-less buttons don't fit on one.
        FlowPane row = toolbarRow = new FlowPane(9, 6);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(6, 0, 0, 0));
        fillToolbarRow();

        // A module can load after the panel was drawn: its button comes in then.
        PanelExtensions.onChange(this, () -> Platform.runLater(() -> moduleSlots.forEach(Runnable::run)));
        Runnable hooksChanged = () -> Platform.runLater(() -> {
            moduleSlots.forEach(Runnable::run);
            applyCompactToolbar();
        });
        Players.onChange(this, hooksChanged);
        VersionGraphs.onChange(this, hooksChanged);
        PendingModules.onChange(this, hooksChanged);
        // A welcome read, or one more to read: the gold squares follow.
        ToolWelcomes.onChange(this, hooksChanged);
        // The organization's panel comes with the server's answer, after the panel was drawn;
        // so can the module that brings Upload.
        Runnable redraw = () -> Platform.runLater(() -> {
            fillToolbarRow();
            applyCompactToolbar();
        });
        PanelProfile.onChange(this, redraw);
        WorkspacePushes.onChange(this, redraw);
        Dashboards.onChange(this, redraw);
        BatchImports.onChange(this, redraw);
        // What the workstation is served is confirmed after the panel is drawn: a module served
        // since the last start (or no longer served) is taken into account at once.
        ModuleEntitlements.onChange(this, redraw);
        UploadInvite.onChange(this, redraw);
        return row;
    }

    /** (Re)draws the toolbar: qTrace's own, or the organization's ({@link PanelProfile}). */
    private void fillToolbarRow() {
        FlowPane row = toolbarRow;
        captionedButtons.clear();
        moduleSlots.clear();
        row.getChildren().clear();

        // ⚡ Stamp — CTA. Validates & stamps the current trace (capture itself is passive).
        btnRecord = new Button(QTraceI18n.t("btn.stamp.caption"));
        btnRecord.setId("stamp-button"); // looked up by the screenshot harness — see ScreenshotHarness
        btnRecord.setGraphic(scaledIcon(iconStamp(Theme.web(CTA_TEAL)), 17));
        btnRecord.setContentDisplay(ContentDisplay.LEFT);
        btnRecord.setGraphicTextGap(7);
        btnRecord.setFont(Font.font("System", FontWeight.BOLD, 13));
        Theme.text(btnRecord, CTA_TEAL);
        Tooltip recordTip = new Tooltip(QTraceI18n.t("btn.stamp.tooltip"));
        recordTip.setWrapText(true);
        recordTip.setMaxWidth(260);
        btnRecord.setTooltip(recordTip);
        btnRecord.setStyle(
            "-fx-background-color: " + CTA_TEAL_SOFT + ";"
          + "-fx-background-radius: 7;"
          + "-fx-border-color: " + CTA_TEAL_BORDER + ";"
          + "-fx-border-radius: 7;"
          + "-fx-cursor: hand;"
          + "-fx-padding: 6 12 6 10;"
        );
        btnRecord.setOnAction(e -> controller.recordTrace());
        tool(btnRecord, PanelProfile.STAMP);
        btnRecord.getProperties().put(MiniPanelEditor.ICON, (Function<Color, Node>) c -> scaledIcon(iconStamp(c), 17));
        applyStampEnabled();

        // Workspace & Analyse — Compliance only, when licensed & active.
        // When the license is inactive the panel degrades to the Core button set, plus Replay
        // when the player module is there.
        boolean licensed = QTracePluginManager.isEntitled();
        btnPush = null;
        Button btnReport = null;
        // Upload: there once a module has brought the upload (WorkspacePushes). On a workstation
        // without an account it is greyed, and a click opens Getting started (UploadInvite).
        UploadInvite.State upload = UploadInvite.state();
        pushInvite = upload == UploadInvite.State.SIGN_IN;
        if (pushInvite) {
            btnPush = iconButton(iconFactory(this::iconUpload), QTraceI18n.t("btn.upload.caption"),
                QTraceI18n.t("btn.upload.signin.tooltip"), Theme.web(GROUP_WORKSPACE));
            btnPush.setId("upload-button");
            btnPush.setOpacity(0.45); // greyed, yet clickable: a disabled button could not say why
            btnPush.setOnAction(e -> UploadInvite.open());
            tool(btnPush, PanelProfile.UPLOAD);
        }
        if (upload == UploadInvite.State.UPLOAD) {
            btnPush = iconButton(welcomeMarked("upload", iconFactory(this::iconUpload)), QTraceI18n.t("btn.upload.caption"),
                QTraceI18n.t("btn.upload.tooltip"), Theme.web(GROUP_WORKSPACE));
            btnPush.setId("upload-button"); // looked up by the screenshot harness — see ScreenshotHarness
            btnPush.setDisable(!pushEnabled);
            btnPush.setOpacity(pushEnabled ? 1.0 : 0.45);
            btnPush.setOnAction(e -> welcomeFirst("upload", controller::pushToWorkspace));
            tool(btnPush, PanelProfile.UPLOAD);
        }
        if (licensed) {
            btnReport = iconButton(iconFactory(this::iconReport), QTraceI18n.t("btn.report.caption"),
                QTraceI18n.t("btn.report.tooltip"), Theme.web(GROUP_WORKSPACE));
            btnReport.setId("report-button"); // looked up by the screenshot harness — see ScreenshotHarness
            btnReport.setOnAction(e -> controller.generateActivityReport());
            tool(btnReport, PanelProfile.REPORT);
        }

        // Consultation & Traitement — Core + Compliance. Dashboard and Import: there once a
        // module has brought them (Dashboards, BatchImports).
        Button dashboardBtn = Dashboards.entitled() == null ? null
            : iconButton(welcomeMarked("dashboard", iconFactory(this::iconDashboard)), QTraceI18n.t("btn.dashboard.caption"),
                QTraceI18n.t("btn.dashboard.tooltip"), Theme.web(GROUP_TOOLS));
        Button importBtn = BatchImports.entitled() == null ? null
            : iconButton(welcomeMarked("import", iconFactory(this::iconImport)), QTraceI18n.t("btn.import.caption"),
                QTraceI18n.t("btn.import.tooltip"), Theme.web(GROUP_TOOLS));
        Button resetBtn = btnReset = iconButton(iconFactory(this::iconReset), QTraceI18n.t("btn.reset.caption"),
            QTraceI18n.t("btn.reset.tooltip"), Theme.web(RED));
        // looked up by the screenshot harness — see ScreenshotHarness
        if (dashboardBtn != null) {
            dashboardBtn.setId("dashboard-button");
            dashboardBtn.setOnAction(e -> welcomeFirst("dashboard", controller::showDashboard));
            tool(dashboardBtn, PanelProfile.DASHBOARD);
        }
        if (importBtn != null) {
            importBtn.setId("import-button");
            importBtn.setOnAction(e -> welcomeFirst("import", controller::startBatchExport));
            tool(importBtn, PanelProfile.IMPORT);
            TourHighlight.tag(importBtn, "import");
        }
        resetBtn.setId("reset-button");
        resetBtn.setOnAction(e -> controller.askAndReset());
        tool(resetBtn, PanelProfile.RESET);
        resetBtn.setDisable(!controller.hasActiveImage());
        resetBtn.setOpacity(controller.hasActiveImage() ? 1.0 : 0.45);

        // The organization chose its panel: its tools, in its order, and nothing else.
        java.util.List<String> profile = PanelProfile.tools();
        if (profile != null) {
            for (String tool : profile) {
                Node node = switch (tool) {
                    case PanelProfile.STAMP     -> btnRecord;
                    case PanelProfile.UPLOAD    -> btnPush;
                    case PanelProfile.REPORT    -> btnReport;
                    case PanelProfile.DASHBOARD -> dashboardBtn;
                    case PanelProfile.IMPORT    -> importBtn;
                    case PanelProfile.RESET     -> resetBtn;
                    case PanelProfile.PLAYER    -> hookSlot(true, false, false);
                    case PanelProfile.VERSIONS  -> hookSlot(false, true, false);
                    default                     -> profileSlot(tool);
                };
                if (node != null) row.getChildren().add(node); // Upload, Report: with the licence only; Dashboard, Import: with their module
            }
            if (miniEditor != null) miniEditor.toolbarRedrawn();
            return;
        }

        row.getChildren().add(btnRecord);
        row.getChildren().add(moduleSlot(PanelExtensions.CAPTURE, GROUP_TOOLS));
        if (!licensed) {
            // No account yet: the greyed Upload opens the group Replay and Version(s) stand in.
            // A basic account (no certificate) has Upload itself, in that same place.
            if (btnPush != null) row.getChildren().addAll(vseparator(), btnPush);
            row.getChildren().add(hookSlot(true, true, btnPush == null));
        }
        if (licensed) {
            row.getChildren().add(vseparator());
            if (btnPush != null) row.getChildren().add(btnPush);
            row.getChildren().add(hookSlot(true, false, false));
            row.getChildren().add(vseparator());
            row.getChildren().addAll(hookSlot(false, true, false), moduleSlot(PanelExtensions.VERSIONS, GROUP_WORKSPACE), btnReport);
        }
        row.getChildren().add(vseparator());
        if (dashboardBtn != null) row.getChildren().add(dashboardBtn);
        row.getChildren().add(moduleSlot(PanelExtensions.DASHBOARD, GROUP_TOOLS));
        if (importBtn != null) row.getChildren().add(importBtn);
        row.getChildren().add(resetBtn);
        if (miniEditor != null) miniEditor.toolbarRedrawn();
    }

    /**
     * Where the buttons a module brings a window for stand — Replay ({@link Players}) and
     * Version(s) ({@link VersionGraphs}) — empty and taking no room until that module is there.
     *
     * @param ownGroup true when these buttons make a group of their own (no licence, so no
     *                 Upload before them): the slot then carries the group's separator too
     */
    private HBox hookSlot(boolean replay, boolean versions, boolean ownGroup) {
        HBox slot = new HBox(9);
        slot.setAlignment(Pos.CENTER_LEFT);
        Runnable fill = () -> {
            captionedButtons.removeIf(b -> slot.getChildren().contains(b));
            slot.getChildren().clear();
            java.util.List<Button> buttons = new java.util.ArrayList<>();
            boolean replayWait = replay && Players.entitled() == null && PendingModules.awaiting("player");
            if (replay && (Players.entitled() != null || replayWait)) {
                Button btnReplay = iconButton(welcomeMarked("player", iconFactory(this::iconReplay)), QTraceI18n.t("btn.replay.caption"),
                    QTraceI18n.t("btn.replay.tooltip"), Theme.web(GROUP_WORKSPACE));
                btnReplay.setId("replay-button"); // looked up by the screenshot harness — see ScreenshotHarness
                btnReplay.setOnAction(e -> welcomeFirst("player", controller::openReplayDialog));
                tool(btnReplay, PanelProfile.PLAYER);
                if (replayWait) pendingLook(btnReplay, "Replay");
                buttons.add(btnReplay);
            }
            boolean versionsWait = versions && VersionGraphs.entitled() == null && PendingModules.awaiting("versiongraph");
            if (versions && (VersionGraphs.entitled() != null || versionsWait)) {
                Button btnGraph = iconButton(welcomeMarked("versiongraph", iconFactory(this::iconVersions)), QTraceI18n.t("btn.versions.caption"),
                    QTraceI18n.t("btn.versions.tooltip"), Theme.web(GROUP_WORKSPACE));
                btnGraph.setId("versions-button"); // looked up by the screenshot harness — see ScreenshotHarness
                btnGraph.setOnAction(e -> welcomeFirst("versiongraph", controller::showCommitGraph));
                tool(btnGraph, PanelProfile.VERSIONS);
                if (versionsWait) pendingLook(btnGraph, "Version(s)");
                buttons.add(btnGraph);
            }
            if (ownGroup && !buttons.isEmpty()) slot.getChildren().add(vseparator());
            slot.getChildren().addAll(buttons);
            slot.setVisible(!slot.getChildren().isEmpty());
            slot.setManaged(!slot.getChildren().isEmpty());
            if (miniEditor != null) miniEditor.toolbarRedrawn();
        };
        moduleSlots.add(fill);
        fill.run();
        return slot;
    }

    /** A button of a module that arrived but starts after the restart: greyed, and it says so. */
    private void pendingLook(Button b, String tool) {
        b.setOpacity(0.45);
        b.setTooltip(new Tooltip(QTraceI18n.t("pending.tooltip").replace("{0}", tool)));
        b.setOnAction(e -> PendingModules.explain(b.getScene() != null ? b.getScene().getWindow() : null, tool));
    }

    private final java.util.List<Runnable> moduleSlots = new java.util.ArrayList<>(); // each refills one slot

    /**
     * Where the modules' buttons that go with a panel button stand, right after it
     * ({@link PanelExtensions}) — empty and taking no room without a module.
     */
    private HBox moduleSlot(String anchor, String groupColor) {
        return entrySlot(() -> PanelExtensions.entitled(anchor), e -> groupColor);
    }

    /**
     * Where a module's buttons stand in an organization's panel ({@link PanelProfile}): where
     * the profile names the module, whatever button they go with in qTrace's own panel.
     */
    private HBox profileSlot(String module) {
        return entrySlot(() -> PanelExtensions.ofModule(module), QTracePanel::groupOf);
    }

    /** A module button's group colour: that of the button it goes with in qTrace's own panel. */
    static String groupOf(PanelExtensions.Entry e) {
        return PanelExtensions.DASHBOARD.equals(e.anchor()) || PanelExtensions.CAPTURE.equals(e.anchor())
            ? GROUP_TOOLS : GROUP_WORKSPACE;
    }

    private HBox entrySlot(java.util.function.Supplier<java.util.List<PanelExtensions.Entry>> entries,
                           Function<PanelExtensions.Entry, String> groupColor) {
        HBox slot = new HBox(9);
        slot.setAlignment(Pos.CENTER_LEFT);
        Runnable fill = () -> {
            // Captions are tracked for the compact toolbar: forget this slot's previous buttons.
            captionedButtons.removeIf(b -> slot.getChildren().contains(b));
            slot.getChildren().clear();
            for (PanelExtensions.Entry entry : entries.get()) {
                Button b = iconButton(welcomeMarked(entry.module(), iconFactory(moduleIcon(entry))), entry.label(), entry.label(),
                    Theme.web(groupColor.apply(entry)));
                TourHighlight.tag(b, entry.module());
                b.setOnAction(e -> welcomeFirst(entry.module(), () -> runModuleEntry(entry)));
                tool(b, entry.module());
                slot.getChildren().add(b);
            }
            slot.setVisible(!slot.getChildren().isEmpty());
            slot.setManaged(!slot.getChildren().isEmpty());
            if (miniEditor != null) miniEditor.toolbarRedrawn();
        };
        moduleSlots.add(fill);
        fill.run();
        return slot;
    }

    /** A module button's icon: the module's own drawing, or a plain mark when it gave none. */
    static Function<Color, Group> moduleIcon(PanelExtensions.Entry entry) {
        if (entry.icon() != null) return entry.icon();
        return c -> new Group(circ(12, 12, 7, c, 1.7, false), circ(12, 12, 2.4, c, 0, true));
    }

    static void runModuleEntry(PanelExtensions.Entry entry) {
        try { entry.action().run(); } catch (RuntimeException | LinkageError ex) {
            System.err.println("[qTrace] panel button '" + entry.label() + "': " + ex);
        }
    }

    /** Reset: opens the question of how far to go (the mini-panel's button too). */
    void askAndReset() { controller.askAndReset(); }

    // ── Status section ───────────────────────────────────────────────────────

    private VBox buildStatusSection() {
        VBox section = new VBox(8);

        // Row 1: recording indicator
        HBox statusRow = new HBox(8);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        statusDot   = new Circle(5, Theme.web(TEXT_MUTED));
        statusLabel = styledLabel("Idle — awaiting recording", TEXT_SUB, FontWeight.BOLD, 12);
        statusRow.getChildren().addAll(statusDot, statusLabel);

        // Row 2: current image
        HBox imageRow = new HBox(6);
        imageRow.setAlignment(Pos.CENTER_LEFT);
        imageRow.getChildren().addAll(
            styledLabel("Image :", TEXT_MUTED, FontWeight.NORMAL, 11),
            imageNameLabel = styledLabel(controller.getCurrentImageName(), TEXT_MAIN, FontWeight.NORMAL, 11)
        );

        Region imageRowSpacer = new Region();
        HBox.setHgrow(imageRowSpacer, Priority.ALWAYS);
        Button btnOpenQtrace = new Button(QTraceI18n.t("btn.openqtrace"));
        btnOpenQtrace.setStyle(
            "-fx-background-color:transparent;-fx-text-fill:" + BLUE + ";"
          + "-fx-cursor:hand;-fx-font-size:10;-fx-padding:1 6 1 6;"
          + "-fx-border-color:" + BLUE + ";-fx-border-radius:4;-fx-background-radius:4;");
        btnOpenQtrace.setTooltip(new Tooltip(QTraceI18n.t("btn.openqtrace.tooltip")));
        btnOpenQtrace.setOnMouseEntered(e -> btnOpenQtrace.setStyle(
            "-fx-background-color:-qt-blue-soft;-fx-text-fill:" + BLUE + ";"
          + "-fx-cursor:hand;-fx-font-size:10;-fx-padding:1 6 1 6;"
          + "-fx-border-color:" + BLUE + ";-fx-border-radius:4;-fx-background-radius:4;"));
        btnOpenQtrace.setOnMouseExited(e -> btnOpenQtrace.setStyle(
            "-fx-background-color:transparent;-fx-text-fill:" + BLUE + ";"
          + "-fx-cursor:hand;-fx-font-size:10;-fx-padding:1 6 1 6;"
          + "-fx-border-color:" + BLUE + ";-fx-border-radius:4;-fx-background-radius:4;"));
        btnOpenQtrace.setOnAction(e -> controller.openCurrentQtraceFile());
        imageRow.getChildren().addAll(imageRowSpacer, btnOpenQtrace);

        // Row 3: counters
        HBox countersRow = new HBox(20);
        countersRow.setAlignment(Pos.CENTER_LEFT);
        countersRow.setId("counters-row"); // looked up by the screenshot harness — see ScreenshotHarness

        stepCountLabel   = bigNumber("0");
        preExistingLabel = styledLabel("", TEXT_MUTED, FontWeight.NORMAL, 9);
        Label stepTitle  = styledLabel("Steps captured", TEXT_MUTED, FontWeight.NORMAL, 10);
        stepCountLabel.setFont(Font.font("System", FontWeight.BOLD, 22));
        Theme.text(stepCountLabel, BLUE);
        VBox stepsBox = new VBox(1, stepTitle, stepCountLabel, preExistingLabel);
        stepsBox.setAlignment(Pos.CENTER_LEFT);
        stepsBox.setId("counter-steps"); // looked up by the screenshot harness — see ScreenshotHarness

        VBox correctionsBox = buildCounter("Manual corrections", PEACH, corrCountLabel = bigNumber("0"));
        correctionsBox.setId("counter-corrections"); // looked up by the screenshot harness — see ScreenshotHarness
        countersRow.getChildren().addAll(stepsBox, correctionsBox);

        // Row 2b: integrity alert for the open image — hidden unless its stamp is corrupted or
        // its data no longer matches the stamp (see StampIntegrity / QTraceController.refreshIntegrity)
        integrityLabel = styledLabel("", RED, FontWeight.BOLD, 11);
        integrityLabel.setWrapText(true);
        btnIntegrityWhy = new Button("🔍 Why?");
        btnIntegrityWhy.setStyle(
            "-fx-background-color:transparent;-fx-text-fill:" + BLUE + ";"
          + "-fx-cursor:hand;-fx-font-size:10;-fx-padding:1 6 1 6;"
          + "-fx-border-color:" + BLUE + ";-fx-border-radius:4;-fx-background-radius:4;");
        btnIntegrityWhy.setTooltip(new Tooltip("Show exactly what differs from the stamp"));
        Region integritySpacer = new Region();
        HBox.setHgrow(integritySpacer, Priority.ALWAYS);
        integrityRow = new HBox(6, integrityLabel, integritySpacer, btnIntegrityWhy);
        integrityRow.setAlignment(Pos.CENTER_LEFT);
        integrityRow.setPadding(new Insets(4, 8, 4, 8));
        integrityRow.setVisible(false);
        integrityRow.setManaged(false);

        section.getChildren().addAll(statusRow, imageRow, integrityRow, countersRow);
        return section;
    }

    /**
     * Shows or hides the integrity alert for the open image (states where
     * {@link StampIntegrity.State#isAlert()}); {@code onWhy} opens the diff window.
     */
    public void setIntegrity(StampIntegrity.State state, Runnable onWhy) {
        Platform.runLater(() -> {
            integrityState = state;
            integrityOnWhy = onWhy;
            boolean alert = state.isAlert();
            integrityRow.setVisible(alert);
            integrityRow.setManaged(alert);
            if (alert) {
                boolean corrupted = integrityCorrupted(state);
                String color = corrupted ? RED : PEACH;
                integrityLabel.setText(integrityMessage(state));
                Theme.text(integrityLabel, color);
                integrityRow.setStyle("-fx-border-color:" + color + ";-fx-border-radius:4;-fx-background-radius:4;"
                    + "-fx-background-color:" + (corrupted ? "-qt-red-faint" : "-qt-peach-faint") + ";");
                btnIntegrityWhy.setOnAction(e -> onWhy.run());
            }
            fireState();
        });
    }

    /** The stamp itself no longer holds (⛔), as opposed to work done since it (⚠). */
    static boolean integrityCorrupted(StampIntegrity.State state) {
        return state == StampIntegrity.State.SIGNATURE_INVALID
            || state == StampIntegrity.State.CERTIFICATE_INVALID
            || state == StampIntegrity.State.TRACE_EDITED;
    }

    static String integrityMessage(StampIntegrity.State state) {
        return switch (state) {
            case SIGNATURE_INVALID -> "⛔ Stamp corrupted — the .qtrace was edited after signing";
            case CERTIFICATE_INVALID -> "⛔ Signed record missing or altered — chain of custody broken";
            case TRACE_EDITED      -> "⛔ .qtrace edited — it no longer matches its signed record";
            case DATA_CHANGED      -> "⚠ Work on this image changed since the last stamp";
            default                -> "⚠ Satellite files changed since the last stamp";
        };
    }

    // ── State read by the mini-panel ─────────────────────────────────────────

    /** {@code l} runs on the FX thread after every state change pushed to this panel. */
    void addStateListener(Runnable l) { stateListeners.add(l); }
    private void fireState() { for (Runnable l : stateListeners) l.run(); }

    boolean isRecordingActive() { return recordingActive; }
    boolean isRecordReady()     { return recordReady; }
    /** Stamp needs captured steps and an image to stamp — never offered with no image open. */
    boolean isStampEnabled()    { return recordReady && controller.hasActiveImage(); }
    private void applyStampEnabled() {
        if (miniEditing()) return; // the mini-panel mode keeps every tool clickable; Done redraws them
        boolean on = isStampEnabled();
        btnRecord.setDisable(!on);
        btnRecord.setOpacity(on ? 1.0 : 0.45);
    }
    boolean isPushEnabled()     { return pushEnabled; }
    boolean isPushInProgress()  { return pushInProgress; }
    StampIntegrity.State integrityState() { return integrityState; }
    Runnable integrityOnWhy()   { return integrityOnWhy; }
    void setKeepAliveOnClose(boolean keep) { keepAliveOnClose = keep; }

    /** The mini-panel was closed: with no window showing either, the panel is gone — stop feeding its log. */
    void releaseIfHidden() {
        if (!stage.isShowing()) ActivityLog.detach(logSink);
    }

    private VBox buildCounter(String title, String color, Label numberLabel) {
        Label titleLbl = styledLabel(title, TEXT_MUTED, FontWeight.NORMAL, 10);
        numberLabel.setFont(Font.font("System", FontWeight.BOLD, 22));
        Theme.text(numberLabel, color);
        VBox box = new VBox(2, titleLbl, numberLabel);
        box.setAlignment(Pos.CENTER_LEFT);
        return box;
    }

    private Label bigNumber(String value) {
        Label lbl = new Label(value);
        lbl.setFont(Font.font("System", FontWeight.BOLD, 22));
        return lbl;
    }

    // ── Log section ──────────────────────────────────────────────────────────

    private VBox buildLogSection() {
        VBox section = new VBox(4);

        logTitle = styledLabel("", TEXT_MUTED, FontWeight.NORMAL, 10);
        logTitle.setStyle("-fx-cursor: hand;");
        logTitle.setMaxWidth(Double.MAX_VALUE);
        logTitle.setTextOverrun(OverrunStyle.ELLIPSIS);
        Tooltip.install(logTitle, new Tooltip("Show / hide the activity log"));
        logTitle.setOnMouseClicked(e -> applyLogCollapsed(!QTraceConfig.get().isPanelLogCollapsed(), true));

        logArea = new TextArea();
        logArea.setId("activity-log"); // looked up by the screenshot harness — see ScreenshotHarness
        logArea.setEditable(false);
        logArea.setPrefHeight(90);
        logArea.setMinHeight(40); // gives way first, so the footer stays in view in a short window
        VBox.setVgrow(logArea, Priority.ALWAYS);
        logArea.setStyle(
            "-fx-background-color: " + BG_SURFACE + ";"
          + "-fx-text-fill: " + TEXT_SUB + ";"
          + "-fx-font-size: 10;"
          + "-fx-font-family: monospace;"
          + "-fx-border-color: " + BORDER + ";"
          + "-fx-control-inner-background: " + BG_SURFACE + ";"
        );
        // Everything logged since QuPath started — including while the panel was closed.
        java.util.List<String> history = ActivityLog.attach(logSink);
        if (!history.isEmpty()) {
            logArea.setText(String.join("\n", history) + "\n");
            for (int i = history.size() - 1; i >= 0; i--)
                if (!history.get(i).isBlank()) { lastLogLine = history.get(i).strip(); break; }
            Platform.runLater(() -> logArea.setScrollTop(Double.MAX_VALUE));
        }

        progressLabel = new Label();
        progressLabel.setVisible(false);
        progressLabel.setStyle(
            "-fx-text-fill: " + BLUE + ";"
          + "-fx-font-size: 10;"
          + "-fx-font-family: monospace;"
        );

        section.getChildren().addAll(logTitle, logArea, progressLabel);
        VBox.setVgrow(section, Priority.ALWAYS);
        renderLogTitle();
        return section;
    }

    /**
     * Folds or unfolds the Activity log. Folded, the panel shrinks to fit the rest (its
     * unfolded height is restored on unfold); the choice is remembered across sessions.
     */
    private void applyLogCollapsed(boolean collapsed, boolean remember) {
        if (remember) {
            QTraceConfig cfg = QTraceConfig.get();
            cfg.setPanelLogCollapsed(collapsed);
            try { cfg.save(); } catch (Exception ignored) {}
        }
        boolean wasCollapsed = !logArea.isVisible();
        logArea.setVisible(!collapsed);
        logArea.setManaged(!collapsed);
        VBox.setVgrow(logSection, collapsed ? Priority.NEVER : Priority.ALWAYS);
        renderLogTitle();
        if (collapsed && !wasCollapsed) {
            // A rebuilt panel (refresh()) is already at its folded size — keep the real one.
            if (stage.getMinHeight() != MIN_HEIGHT_COLLAPSED) expandedHeight = stage.getHeight();
            stage.setMinHeight(MIN_HEIGHT_COLLAPSED);
            double width = stage.getWidth();
            stage.sizeToScene();
            stage.setWidth(width);
        } else if (!collapsed && wasCollapsed) {
            stage.setMinHeight(MIN_HEIGHT);
            stage.setHeight(Math.max(MIN_HEIGHT, expandedHeight));
        }
    }

    private void renderLogTitle() {
        if (logTitle == null) return;
        boolean collapsed = logArea != null && !logArea.isVisible();
        logTitle.setText(collapsed
            ? "▸ Activity log" + (lastLogLine.isBlank() ? "" : "  ·  " + lastLogLine)
            : "▾ Activity log");
    }

    // ── Footer / resize grip ─────────────────────────────────────────────────

    private HBox buildFooter() {
        HBox footer = new HBox();
        footer.setAlignment(Pos.BOTTOM_LEFT);
        footer.setPadding(new Insets(2, 0, 0, 0));

        Region grip = new Region();
        grip.setPrefSize(14, 14);
        grip.setMinSize(14, 14);
        grip.setMaxSize(14, 14);
        grip.setCursor(Cursor.SW_RESIZE);
        grip.setStyle(
            "-fx-background-color: transparent;"
          + "-fx-border-color: " + TEXT_MUTED + ";"
          + "-fx-border-width: 0 0 2 2;"
        );

        // drag state: [mouseX, mouseY, stageX, stageW, stageH]
        double[] drag = {0, 0, 0, 0, 0};

        grip.setOnMousePressed(e -> {
            drag[0] = e.getScreenX();
            drag[1] = e.getScreenY();
            drag[2] = stage.getX();
            drag[3] = stage.getWidth();
            drag[4] = stage.getHeight();
        });

        grip.setOnMouseDragged(e -> {
            double dx = e.getScreenX() - drag[0];
            double dy = e.getScreenY() - drag[1];

            // Left edge: drag left → expand, drag right → shrink
            double newWidth = drag[3] - dx;
            double newX     = drag[2] + dx;
            if (newWidth < stage.getMinWidth()) {
                newWidth = stage.getMinWidth();
                newX     = drag[2] + drag[3] - stage.getMinWidth();
            }
            stage.setX(newX);
            stage.setWidth(newWidth);

            // Bottom edge: drag down → taller, drag up → shorter
            double newHeight = drag[4] + dy;
            if (newHeight >= stage.getMinHeight()) {
                stage.setHeight(newHeight);
            }
        });

        // ⤡ at the bottom right: back to the mini-panel (same framed look as its ⤢).
        Button toMini = new Button("⤡");
        toMini.setId("to-mini-panel-button"); // looked up by the screenshot harness — see ScreenshotHarness
        toMini.setTooltip(new Tooltip("Mini panel"));
        toMini.setStyle("-fx-background-color: " + BG_SURFACE + "; -fx-text-fill: " + TEXT_MAIN + ";"
            + "-fx-border-color: " + BORDER + "; -fx-border-radius: 4; -fx-background-radius: 4;"
            + "-fx-cursor: hand; -fx-padding: 2 7 2 7;");
        toMini.setOnAction(e -> controller.switchToMiniPanel());
        Region footerSpacer = new Region();
        HBox.setHgrow(footerSpacer, Priority.ALWAYS);
        footer.getChildren().addAll(grip, footerSpacer, toMini);
        return footer;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private Separator separator() {
        Separator sep = new Separator();
        sep.setStyle("-fx-background-color: " + BORDER + ";");
        return sep;
    }

    private Label styledLabel(String text, String color, FontWeight weight, int size) {
        Label lbl = new Label(text);
        Theme.text(lbl, color);
        lbl.setFont(Font.font("System", weight, size));
        return lbl;
    }

    // ── Toolbar button factory (icon on top, caption below, hover/disabled aware) ──

    private Region vseparator() {
        Region sep = new Region();
        sep.setPrefWidth(1);
        sep.setMaxWidth(1);
        sep.setPrefHeight(24);
        sep.setMaxHeight(24);
        sep.setStyle("-fx-background-color: " + BORDER + ";");
        return sep;
    }

    /** Wraps a vector icon factory (Color → Group, 24-unit viewBox) into a Node factory at toolbar icon size. */
    Function<Color, Node> iconFactory(Function<Color, Group> vector) {
        return color -> scaledIcon(vector.apply(color), 18);
    }

    // ── The gold square of a tool whose welcome is still to be read (ToolWelcomes) ─────

    /**
     * A tool's button icon, with a gold square in its corner while the tool's welcome is to be
     * read. {@code module}: the Qtrace-Module that brings the tool.
     */
    static Function<Color, Node> welcomeMarked(String module, Function<Color, Node> icon) {
        return color -> {
            Node drawn = icon.apply(color);
            if (!ToolWelcomes.isMarked(module)) return drawn;
            Rectangle mark = new Rectangle(7, 7, Theme.web(GOLD));
            mark.setArcWidth(2);
            mark.setArcHeight(2);
            mark.visibleProperty().bind(TourHighlight.activeProperty().not());
            StackPane both = new StackPane(drawn, mark);
            StackPane.setAlignment(mark, Pos.TOP_RIGHT);
            mark.setTranslateX(4);
            mark.setTranslateY(-3);
            return both;
        };
    }

    /** What a marked tool's button does: its welcome first, the tool itself once that was read. */
    static void welcomeFirst(String module, Runnable tool) {
        if (ToolWelcomes.isMarked(module) && ToolWelcomes.open(module)) return;
        tool.run();
    }

    /** Icon-only button (no caption) — used for the Settings gear, top-right of the header. */
    Button iconOnlyButton(Function<Color, Node> iconFactory, String tooltipText, Color hoverColor) {
        Button btn = new Button();
        btn.setGraphic(iconFactory.apply(Theme.web(TEXT_MUTED)));
        btn.setTooltip(new Tooltip(tooltipText));
        String idleStyle  = "-fx-background-color: transparent; -fx-cursor: hand; -fx-padding: 3;";
        String hoverStyle = "-fx-background-color: " + BG_ELEVATED + "; -fx-background-radius: 6; -fx-cursor: hand; -fx-padding: 3;";
        btn.setStyle(idleStyle);
        btn.setOnMouseEntered(e -> {
            if (btn.isDisabled()) return;
            btn.setGraphic(iconFactory.apply(hoverColor));
            btn.setStyle(hoverStyle);
        });
        btn.setOnMouseExited(e -> {
            if (btn.isDisabled()) return;
            btn.setGraphic(iconFactory.apply(Theme.web(TEXT_MUTED)));
            btn.setStyle(idleStyle);
        });
        return btn;
    }

    private Button iconButton(Function<Color, Node> iconFactory, String captionText, String tooltipText, Color hoverColor) {
        Button btn = new Button(captionText);
        btn.getProperties().put(MiniPanelEditor.ICON, iconFactory);
        btn.setGraphic(iconFactory.apply(Theme.web(TEXT_MUTED)));
        btn.setContentDisplay(stage.getWidth() < captionsWidth() ? ContentDisplay.GRAPHIC_ONLY : ContentDisplay.TOP);
        captionedButtons.add(btn);
        btn.setGraphicTextGap(3);
        btn.setFont(Font.font("System", 10.5));
        Theme.text(btn, TEXT_MUTED);
        btn.setTooltip(new Tooltip(tooltipText));
        String idleStyle  = "-fx-background-color: transparent; -fx-cursor: hand; -fx-padding: 5 8 6 8;";
        String hoverStyle = "-fx-background-color: " + BG_ELEVATED + "; -fx-background-radius: 6; -fx-cursor: hand; -fx-padding: 5 8 6 8;";
        btn.setStyle(idleStyle);
        btn.setOnMouseEntered(e -> {
            if (btn.isDisabled() || btn.getProperties().containsKey(MiniPanelEditor.EDITING)) return;
            btn.setGraphic(iconFactory.apply(hoverColor));
            Theme.text(btn, TEXT_SUB);
            btn.setStyle(hoverStyle);
        });
        btn.setOnMouseExited(e -> {
            if (btn.isDisabled() || btn.getProperties().containsKey(MiniPanelEditor.EDITING)) return;
            btn.setGraphic(iconFactory.apply(Theme.web(TEXT_MUTED)));
            Theme.text(btn, TEXT_MUTED);
            btn.setStyle(idleStyle);
        });
        return btn;
    }

    Group scaledIcon(Group inner, double targetSize) {
        inner.getTransforms().add(new Scale(targetSize / 24.0, targetSize / 24.0, 0, 0));
        return new Group(inner);
    }

    // ── Vector icon primitives ───────────────────────────────────────────────────

    private static Line ln(double x1, double y1, double x2, double y2, Color c, double sw) {
        Line l = new Line(x1, y1, x2, y2);
        l.setStroke(c);
        l.setStrokeWidth(sw);
        l.setStrokeLineCap(StrokeLineCap.ROUND);
        return l;
    }

    private static Circle circ(double cx, double cy, double r, Color c, double sw, boolean filled) {
        Circle circle = new Circle(cx, cy, r);
        if (filled) {
            circle.setFill(c);
            circle.setStroke(null);
        } else {
            circle.setFill(Color.TRANSPARENT);
            circle.setStroke(c);
            circle.setStrokeWidth(sw);
        }
        return circle;
    }

    private static Rectangle rect(double x, double y, double w, double h, double arc, Color c, double sw) {
        Rectangle r = new Rectangle(x, y, w, h);
        r.setArcWidth(arc);
        r.setArcHeight(arc);
        r.setFill(Color.TRANSPARENT);
        r.setStroke(c);
        r.setStrokeWidth(sw);
        return r;
    }

    private static Path openPath(Color c, double sw, double... coords) {
        Path p = new Path();
        p.getElements().add(new MoveTo(coords[0], coords[1]));
        for (int i = 2; i < coords.length; i += 2) p.getElements().add(new LineTo(coords[i], coords[i + 1]));
        p.setStroke(c);
        p.setStrokeWidth(sw);
        p.setStrokeLineCap(StrokeLineCap.ROUND);
        p.setStrokeLineJoin(StrokeLineJoin.ROUND);
        p.setFill(Color.TRANSPARENT);
        return p;
    }

    private static Polygon triangle(Color c, double... coords) {
        Polygon t = new Polygon(coords);
        t.setFill(c);
        t.setStroke(null);
        return t;
    }

    // ── Vector icons (24-unit viewBox, recolorable) ──────────────────────────────

    Group iconStamp(Color c) {
        Group g = new Group();
        g.getChildren().addAll(
            rect(3, 3, 13, 16, 4, c, 1.7),
            circ(9.5, 9, 3.1, c, 1.7, false),
            openPath(c, 1.7, 8, 9, 9.1, 10.1, 11.1, 7.6),
            ln(9.5, 12.1, 9.5, 17, c, 1.7),
            ln(15.3, 15.3, 19.5, 19.5, c, 1.7),
            circ(18.9, 14.8, 1.9, c, 1.6, false)
        );
        return g;
    }

    Group iconUpload(Color c) {
        Group g = new Group();
        Path cloud = new Path(
            new MoveTo(7, 17.3),
            new ArcTo(4, 4, 0, 6.5, 9.33, false, true),
            new ArcTo(5.5, 5.5, 0, 17.2, 7.9, false, true),
            new ArcTo(4.25, 4.25, 0, 16.5, 17.3, false, true),
            new LineTo(7, 17.3),
            new ClosePath()
        );
        cloud.setStroke(c);
        cloud.setStrokeWidth(1.7);
        cloud.setFill(Color.TRANSPARENT);
        cloud.setStrokeLineCap(StrokeLineCap.ROUND);
        cloud.setStrokeLineJoin(StrokeLineJoin.ROUND);
        g.getChildren().addAll(
            cloud,
            ln(12, 15, 12, 9, c, 1.7),
            openPath(c, 1.7, 9.3, 11.3, 12, 8.6, 14.7, 11.3)
        );
        return g;
    }

    Group iconReplay(Color c) {
        Group g = new Group();
        Path arc = new Path(new MoveTo(6.6, 5.4), new ArcTo(8, 8, 0, 15.3, 18.4, true, false));
        arc.setStroke(c);
        arc.setStrokeWidth(2.2);
        arc.setFill(Color.TRANSPARENT);
        arc.setStrokeLineCap(StrokeLineCap.ROUND);
        g.getChildren().addAll(
            arc,
            triangle(c, 13.4, 4.1, 16.7, 5.6, 15.7, 9.0),
            triangle(c, 9.2, 9.1, 9.2, 15.8, 14.9, 12.45)
        );
        return g;
    }

    /** A small commit graph: a trunk of two commits and a branch leaving it. */
    Group iconVersions(Color c) {
        Group g = new Group();
        Path branch = new Path(
            new MoveTo(17, 10.4),
            new javafx.scene.shape.CubicCurveTo(17, 14.6, 7, 12.2, 7, 16.6)
        );
        branch.setStroke(c);
        branch.setStrokeWidth(1.7);
        branch.setFill(Color.TRANSPARENT);
        branch.setStrokeLineCap(StrokeLineCap.ROUND);

        g.getChildren().addAll(
            ln(7, 7.6, 7, 16.6, c, 1.7),
            branch,
            circ(7, 5.2, 2.4, c, 1.7, false),
            circ(7, 19, 2.4, c, 1.7, false),
            circ(17, 8, 2.4, c, 1.7, false)
        );
        return g;
    }

    Group iconReport(Color c) {
        Group g = new Group();
        g.getChildren().addAll(
            rect(4.5, 3.5, 15, 18, 3, c, 1.6),
            rect(9, 2, 6, 3, 1.5, c, 1.6),
            rect(7.4, 8.4, 2, 2, 0.6, c, 1.6),
            ln(11.3, 9.4, 17.5, 9.4, c, 1.6),
            rect(7.4, 12.4, 2, 2, 0.6, c, 1.6),
            ln(11.3, 13.4, 17.5, 13.4, c, 1.6),
            rect(7.4, 16.4, 2, 2, 0.6, c, 1.6),
            ln(11.3, 17.4, 17.5, 17.4, c, 1.6)
        );
        return g;
    }

    Group iconImport(Color c) {
        Group g = new Group();
        g.getChildren().addAll(
            circ(12, 12, 9.3, c, 1.7, false),
            ln(12, 7.2, 12, 14.2, c, 1.7),
            openPath(c, 1.7, 8.6, 11.2, 12, 14.6, 15.4, 11.2),
            ln(8, 16.6, 16, 16.6, c, 1.7)
        );
        return g;
    }

    /** Circular "undo/refresh" arrow — reads as Reset at a glance, distinct from Import's downward arrow. */
    Group iconReset(Color c) {
        Arc arc = new Arc(12, 12, 7.6, 7.6, 35, 275);
        arc.setType(ArcType.OPEN);
        arc.setFill(Color.TRANSPARENT);
        arc.setStroke(c);
        arc.setStrokeWidth(1.7);
        arc.setStrokeLineCap(StrokeLineCap.ROUND);

        Polygon arrowHead = new Polygon(
            17.9, 5.9,
            21.3, 6.9,
            19.5, 9.9
        );
        arrowHead.setFill(c);

        Group g = new Group(arc, arrowHead);
        return g;
    }

    /**
     * Settings gear, drawn: the ⚙ glyph is missing from many Linux fonts (no DejaVu) and then
     * the button showed nothing at all.
     */
    Group iconSettings(Color c) {
        double[] pts = new double[8 * 4 * 2];
        int i = 0;
        for (int t = 0; t < 8; t++) {
            double a = t * 45;
            for (double[] v : new double[][] {{7.2, a - 15}, {9.8, a - 9}, {9.8, a + 9}, {7.2, a + 15}}) {
                pts[i++] = 12 + v[0] * Math.cos(Math.toRadians(v[1]));
                pts[i++] = 12 + v[0] * Math.sin(Math.toRadians(v[1]));
            }
        }
        Polygon wheel = new Polygon(pts);
        wheel.setFill(Color.TRANSPARENT);
        wheel.setStroke(c);
        wheel.setStrokeWidth(1.6);
        wheel.setStrokeLineJoin(StrokeLineJoin.ROUND);
        return new Group(wheel, circ(12, 12, 3.1, c, 1.6, false));
    }

    Group iconDashboard(Color c) {
        Group g = new Group();
        g.getChildren().addAll(
            rect(2, 3, 16, 14, 3, c, 1.5),
            ln(5.2, 6.4, 9.6, 6.4, c, 1.5),
            ln(5.2, 9, 8.4, 9, c, 1.5),
            ln(5.2, 11.6, 9.1, 11.6, c, 1.5),
            openPath(c, 1.5, 12, 10.6, 13.8, 8.9, 15.3, 10.1, 17.3, 7.9),
            circ(17.2, 6.1, 1.15, c, 0, true),
            ln(5.6, 13.6, 5.6, 15.0, c, 1.5),
            ln(8, 12.4, 8, 15.0, c, 1.5),
            ln(10.4, 13.1, 10.4, 15.0, c, 1.5),
            circ(16.5, 16.5, 5, c, 1.4, false),
            circ(16.5, 16.5, 2.7, c, 1.4, false),
            circ(16.5, 16.5, 0.9, c, 0, true)
        );
        return g;
    }

    private Group iconMedal(Color c) {
        Group g = new Group();
        g.getChildren().addAll(
            openPath(c, 1.6, 7, 15.4, 4.7, 20.4, 8.3, 19.4, 10, 22.4, 12, 17.8),
            openPath(c, 1.6, 17, 15.4, 19.3, 20.4, 15.7, 19.4, 14, 22.4, 12, 17.8),
            circ(12, 10, 7.3, c, 1.6, false),
            openPath(c, 1.6, 8.8, 10.2, 10.8, 12.2, 14.8, 8.0)
        );
        return g;
    }

    // ── Logo helpers ─────────────────────────────────────────────────────────

    public static Image loadLogo() {
        try (var is = QTracePanel.class.getResourceAsStream("/io/qtrace/logo.png")) {
            if (is != null) return new Image(is);
        } catch (Exception ignored) {}
        return null;
    }

    public static ImageView logoView(int size) {
        Image img = loadLogo();
        if (img == null) return new ImageView();
        ImageView iv = new ImageView(img);
        iv.setFitHeight(size);
        iv.setPreserveRatio(true);
        return iv;
    }

    // ── Public API ───────────────────────────────────────────────────────────

    public void show() {
        stage.show();
        stage.toFront();
        refreshStatus();
    }

    /** Hides the window without closing the panel — the mini-panel takes over. */
    void hideWindow() { stage.hide(); }

    public boolean isShowing() {
        return stage.isShowing();
    }

    /** Rebuilds the scene to reflect a changed entitlement (e.g. license downgrade). */
    public void refresh() {
        Platform.runLater(() -> {
            if (miniEditor != null) miniEditor.exit(); // the new scene starts out of the mini-panel mode
            stage.setTitle(QTraceController.getEditionLabel());
            stage.setMinWidth(MIN_WIDTH);
            stage.setScene(new Scene(buildRoot(), stage.getWidth(), stage.getHeight())); // keep the user's size
            if (QTraceConfig.get().isPanelLogCollapsed()) applyLogCollapsed(true, false);
            applyCompactToolbar();
            refreshStatus();
        });
    }

    /** Adds a line to the Activity log (kept even while the panel is closed — see ActivityLog). */
    public void log(String message) {
        ActivityLog.add(message);
    }

    private void appendLog(String message) {
        logArea.appendText(message + "\n");
        logArea.setScrollTop(Double.MAX_VALUE);
        if (!message.isBlank()) lastLogLine = message.strip();
        renderLogTitle();
    }

    /** Starts an animated "uploading…" progress bar in the log panel. Call from any thread. */
    public void startPushProgress() {
        Platform.runLater(() -> {
            String[] frames = {
                "☁ ·          ",
                "☁ ··         ",
                "☁ ···        ",
                "☁  ···       ",
                "☁   ···      ",
                "☁    ···     ",
                "☁     ···    ",
                "☁      ···   ",
                "☁       ···  ",
                "☁        ··· ",
                "☁         ···",
                "☁        ··· ",
                "☁       ···  ",
                "☁      ···   ",
                "☁     ···    ",
                "☁    ···     ",
                "☁   ···      ",
                "☁  ···       ",
                "☁ ···        ",
                "☁ ··         ",
            };
            final int[] idx = {0};
            progressLabel.setText(frames[0]);
            progressLabel.setVisible(true);
            progressTimeline = new Timeline(new KeyFrame(Duration.millis(80), e -> {
                idx[0] = (idx[0] + 1) % frames.length;
                progressLabel.setText(frames[idx[0]]);
            }));
            progressTimeline.setCycleCount(Timeline.INDEFINITE);
            progressTimeline.play();
            pushInProgress = true;
            fireState();
        });
    }

    /** Stops the push progress animation. Call from any thread. */
    public void stopPushProgress() {
        Platform.runLater(() -> {
            if (progressTimeline != null) {
                progressTimeline.stop();
                progressTimeline = null;
            }
            progressLabel.setVisible(false);
            pushInProgress = false;
            fireState();
        });
    }

    /** Enable/disable the ☁ push button, there with the push module and an active licence. */
    public void setPushEnabled(boolean enabled) {
        Platform.runLater(() -> {
            // Remembered even without the button: the module that brings Upload can load later.
            pushEnabled = enabled;
            if (btnPush != null && !pushInvite && !miniEditing()) {
                btnPush.setDisable(!enabled);
                btnPush.setOpacity(enabled ? 1.0 : 0.45);
            }
            fireState();
        });
    }

    /** Called by ActionLogger on each captured step. */
    public void updateStepCount(int steps, int preExisting, int manualCorrections) {
        Platform.runLater(() -> {
            stepCountLabel.setText(String.valueOf(steps));
            corrCountLabel.setText(String.valueOf(manualCorrections));
            if (preExisting > 0 && preExisting < steps)
                preExistingLabel.setText(preExisting + " pre-existing");
            else if (preExisting > 0 && preExisting == steps)
                preExistingLabel.setText("all pre-existing");
            else
                preExistingLabel.setText("");
        });
    }

    /** Toggle recording indicator dot (status row) and the passive Recording/Paused badge (header). */
    public void setRecordingActive(boolean active) {
        Platform.runLater(() -> {
            recordingActive = active;
            if (active) {
                Theme.fill(statusDot, GREEN);
                statusLabel.setText("Recording");
                Theme.text(statusLabel, GREEN);
                Theme.fill(captureDot, RED);
                captureLabel.setText("Recording");
                Theme.text(captureLabel, RED);
                startCaptureBlink();
            } else {
                Theme.fill(statusDot, TEXT_MUTED);
                // Paused (by hand, or opened paused - Settings › Autosave) is not idle: say how to resume.
                statusLabel.setText(controller.isCapturePaused() ? QTraceI18n.t("capture.status.paused") : "Idle — awaiting recording");
                Theme.text(statusLabel, TEXT_SUB);
                Theme.fill(captureDot, TEXT_MUTED);
                captureLabel.setText("Paused");
                Theme.text(captureLabel, TEXT_MUTED);
                stopCaptureBlink();
            }
            boolean clickable = controller.hasActiveImage();
            captureBadge.setCursor(clickable ? Cursor.HAND : null);
            captureTip.setText(QTraceI18n.t(active ? "capture.badge.recording"
                : !controller.isCapturePaused() ? "capture.badge.idle" : clickable ? "capture.badge.paused" : "capture.paused.noimage"));
            fireState();
        });
    }

    /** Enable the "Stamp" CTA once steps are captured. */
    public void setRecordReady(boolean ready) {
        Platform.runLater(() -> {
            recordReady = ready;
            applyStampEnabled();
            fireState();
        });
    }

    /** Update status indicator after validation. */
    public void setValidated(boolean validated, String validatorName) {
        Platform.runLater(() -> {
            if (validated) {
                Theme.fill(statusDot, PEACH);
                statusLabel.setText("Validated by " + validatorName);
                Theme.text(statusLabel, PEACH);
            } else {
                Theme.fill(statusDot, TEXT_MUTED);
                statusLabel.setText("Idle — awaiting recording");
                Theme.text(statusLabel, TEXT_SUB);
            }
        });
    }

    /** Refresh image name label (called after image change). */
    public void refreshStatus() {
        Platform.runLater(() -> {
            imageNameLabel.setText(controller.getCurrentImageName());
            if (btnReset != null && !miniEditing()) {
                boolean has = controller.hasActiveImage();
                btnReset.setDisable(!has);
                btnReset.setOpacity(has ? 1.0 : 0.45);
            }
            applyStampEnabled();
            fireState();
        });
    }
}
