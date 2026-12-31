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

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.util.StringConverter;
import javafx.stage.Modality;
import javafx.stage.Stage;

import qupath.lib.gui.QuPathGUI;
import qupath.lib.projects.Project;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Modal dialog for configuring QTrace export paths.
 * Call {@link #show(Stage)} to open; changes are persisted on OK.
 */
public class QTraceSettingsDialog {

    // Catppuccin Mocha — matches QTracePanel
    static final String BG_BASE    = "-qt-bg-base";
    static final String BG_SURFACE = "-qt-bg-surface";
    static final String BORDER     = "-qt-border";
    static final String TEXT_MAIN  = "-qt-text-main";
    static final String TEXT_SUB   = "-qt-text-sub";
    static final String TEXT_MUTED = "-qt-text-muted";
    static final String BLUE       = "-qt-blue";
    static final String GREEN      = "-qt-green";
    static final String ORANGE     = "-qt-peach";
    static final String RED        = "-qt-red";
    private static final String PORTAL_URL = "https://qtrace.ca/portal";

    public static void show(Stage owner) { show(owner, (Project<?>) null); }

    public static void show(QuPathGUI qupath) { show(qupath.getStage(), qupath.getProject()); }

    private static Stage current; // the open Settings window, if any — FX thread only

    /** Opens Settings — or, when it is already open, closes it without saving (a toggle, like Cancel). */
    public static void show(Stage owner, Project<?> project) {
        if (current != null && current.isShowing()) { current.close(); return; }
        Path projectBaseDir = (project != null && project.getPath() != null)
            ? project.getPath().getParent() : null;

        Stage dlg = new Stage();
        dlg.initOwner(owner);
        // Not modal: the panel button that opened Settings must stay clickable to close it again.
        dlg.initModality(Modality.NONE);
        dlg.setTitle("QTrace - Settings");
        dlg.setResizable(false);

        QTraceConfig cfg = QTraceConfig.get();
        // Every control is filled through it: at opening from cfg, on Reset all to default from a fresh install.
        SettingsFill fill = new SettingsFill();

        // ── Path rows ──────────────────────────────────────────────────────────
        TextField tfExport      = pathField(cfg.rawExportDir());
        TextField tfClassifier  = pathField(cfg.rawClassifierDir());
        TextField tfTraining    = pathField(cfg.rawTrainingDir());
        TextField tfLogs        = pathField(cfg.rawLogsDir());
        TextField tfWorkflows   = pathField(cfg.rawWorkflowDir());

        GridPane grid = new GridPane();
        grid.setId("settings-paths-grid"); // looked up by the screenshot harness — see ScreenshotHarness
        grid.setHgap(8);
        grid.setVgap(12);
        grid.setPadding(new Insets(20, 20, 12, 20));

        ColumnConstraints labelCol = new ColumnConstraints();
        labelCol.setMinWidth(140);
        ColumnConstraints fieldCol = new ColumnConstraints();
        fieldCol.setHgrow(Priority.ALWAYS);
        fieldCol.setFillWidth(true);
        ColumnConstraints btnCol   = new ColumnConstraints();
        btnCol.setMinWidth(70);
        grid.getColumnConstraints().addAll(labelCol, fieldCol, btnCol);

        addRow(grid, 0, ".qtrace + CSV export",        tfExport,      dlg);
        addRow(grid, 1, "Classifier Git tracking",     tfClassifier,  dlg);
        addRow(grid, 2, "Training GeoJSON",            tfTraining,    dlg);
        addRow(grid, 3, "Player replay logs",          tfLogs,        dlg);
        addRow(grid, 4, "Workflows (.qtflow)",         tfWorkflows,   dlg);

        // Hint
        Label hint = new Label("Leave blank to use default: " + QTraceConfig.defaultDirString()
            + "  (replay logs default to ~/.qTrace/replay-logs/, workflows to a \"workflows\" folder beside the traces)");
        Theme.text(hint, TEXT_MUTED);
        hint.setFont(Font.font("System", 10));
        hint.setWrapText(true);
        hint.setMaxWidth(440);

        // ── Project Folder mode — overrides all paths above with <project>/qTrace/ ──────────
        CheckBox chkProjectFolder = new CheckBox("Use Project Folder");
        fill.add(cfg, c -> chkProjectFolder.setSelected(c.isUseProjectFolder()));
        Theme.text(chkProjectFolder, TEXT_SUB);

        Label projectFolderHint = new Label(
            "When enabled (default), qTrace stores its output under <project folder>/qTrace/ "
          + "(trace/, geoJson/, logs/ and gitTrack/ subfolders, created automatically on Save "
          + "or on Stamp) instead of the paths below, which become read-only. Falls back to the "
          + "paths below when no QuPath project is open.");
        Theme.text(projectFolderHint, TEXT_MUTED);
        projectFolderHint.setFont(Font.font("System", 10));
        projectFolderHint.setWrapText(true);
        projectFolderHint.setMaxWidth(440);

        Button btnOpenProject = flatButton("Open Project Folder", BLUE);
        btnOpenProject.setId("settings-open-project-folder");
        btnOpenProject.setDisable(projectBaseDir == null);
        btnOpenProject.setOnAction(e -> {
            if (projectBaseDir == null) return;
            Path qDir = QTraceConfig.projectQTraceDir(projectBaseDir);
            BrowserOpener.open(java.nio.file.Files.isDirectory(qDir) ? qDir.toString() : projectBaseDir.toString());
        });
        btnOpenProject.visibleProperty().bind(chkProjectFolder.selectedProperty());
        btnOpenProject.managedProperty().bind(chkProjectFolder.selectedProperty());

        Region projectFolderSpacer = new Region();
        HBox.setHgrow(projectFolderSpacer, Priority.ALWAYS);
        HBox projectFolderHeader = new HBox(8, chkProjectFolder, projectFolderSpacer, btnOpenProject);
        projectFolderHeader.setAlignment(Pos.CENTER_LEFT);

        VBox projectFolderBox = new VBox(4, projectFolderHeader, projectFolderHint);
        projectFolderBox.setPadding(new Insets(16, 20, 12, 20));

        // Project Folder mode redirects all four paths above — fields become read-only and
        // display the resolved <project>/qTrace/<subdir> path (or a prompt when no project is open).
        Runnable refreshPathFields = () -> {
            boolean useProj = chkProjectFolder.isSelected();
            tfExport.setDisable(useProj);
            tfClassifier.setDisable(useProj);
            tfTraining.setDisable(useProj);
            tfLogs.setDisable(useProj);
            tfWorkflows.setDisable(useProj);
            if (useProj) {
                if (projectBaseDir != null) {
                    tfExport.setText(QTraceConfig.resolveDir(true, projectBaseDir, QTraceConfig.TRACE_SUBDIR, null).toString());
                    tfClassifier.setText(QTraceConfig.resolveDir(true, projectBaseDir, QTraceConfig.GITTRACK_SUBDIR, null).toString());
                    tfTraining.setText(QTraceConfig.resolveDir(true, projectBaseDir, QTraceConfig.GEOJSON_SUBDIR, null).toString());
                    tfLogs.setText(QTraceConfig.resolveDir(true, projectBaseDir, QTraceConfig.LOGS_SUBDIR, null).toString());
                    tfWorkflows.setText(QTraceConfig.resolveDir(true, projectBaseDir, QTraceConfig.WORKFLOW_SUBDIR, null).toString());
                } else {
                    for (TextField tf : new TextField[] { tfExport, tfClassifier, tfTraining, tfLogs, tfWorkflows }) {
                        tf.setText("");
                        tf.setPromptText("(open a QuPath project to resolve this path)");
                    }
                }
            } else {
                tfExport.setText(cfg.rawExportDir());
                tfClassifier.setText(cfg.rawClassifierDir());
                tfTraining.setText(cfg.rawTrainingDir());
                tfLogs.setText(cfg.rawLogsDir());
                tfWorkflows.setText(cfg.rawWorkflowDir());
            }
        };
        chkProjectFolder.selectedProperty().addListener((obs, was, sel) -> refreshPathFields.run());
        refreshPathFields.run();

        // ── Validator section ──────────────────────────────────────────────────
        TextField tfValidator = new TextField(cfg.getValidatorName());
        tfValidator.setId("settings-validator-field"); // looked up by the screenshot harness — see ScreenshotHarness
        tfValidator.setPromptText("e.g. Dr. Lastname (leave blank to enter each time)");
        tfValidator.setPrefHeight(30);
        tfValidator.setStyle(
            "-fx-background-color: " + BG_SURFACE + ";"
          + "-fx-text-fill: " + TEXT_MAIN + ";"
          + "-fx-prompt-text-fill: " + TEXT_MUTED + ";"
          + "-fx-border-color: " + BORDER + ";"
          + "-fx-border-radius: 4;"
          + "-fx-background-radius: 4;"
          + "-fx-font-size: 11;"
        );

        GridPane validatorGrid = new GridPane();
        validatorGrid.setHgap(8);
        validatorGrid.setVgap(12);
        validatorGrid.setPadding(new Insets(4, 20, 12, 20));
        validatorGrid.getColumnConstraints().addAll(labelCol, fieldCol);

        Label validatorLbl = new Label("Validator's name");
        Theme.text(validatorLbl, TEXT_SUB);
        validatorLbl.setFont(Font.font("System", FontWeight.NORMAL, 12));
        validatorGrid.add(validatorLbl, 0, 0);
        validatorGrid.add(tfValidator,  1, 0);

        Label emailLbl = new Label("Account email");
        Theme.text(emailLbl, TEXT_SUB);
        emailLbl.setFont(Font.font("System", FontWeight.NORMAL, 12));
        TextField tfEmail = new TextField();
        tfEmail.setPromptText("-");
        tfEmail.setPrefHeight(30);
        tfEmail.setEditable(false);
        tfEmail.setDisable(true);
        tfEmail.setStyle(
            "-fx-background-color: " + BG_SURFACE + ";"
          + "-fx-text-fill: " + TEXT_MAIN + ";"
          + "-fx-prompt-text-fill: " + TEXT_MUTED + ";"
          + "-fx-border-color: " + BORDER + ";"
          + "-fx-border-radius: 4;"
          + "-fx-background-radius: 4;"
          + "-fx-font-size: 11;"
        );
        validatorGrid.add(emailLbl, 0, 1);
        validatorGrid.add(tfEmail,  1, 1);

        // ── Compliance License section ─────────────────────────────────────────
        TextField tfLicense = new TextField(cfg.getLicensePath());
        tfLicense.setPromptText("(no certificate loaded)");
        tfLicense.setPrefHeight(30);
        tfLicense.setEditable(false);
        tfLicense.setStyle(
            "-fx-background-color: " + BG_SURFACE + ";"
          + "-fx-text-fill: " + TEXT_MAIN + ";"
          + "-fx-prompt-text-fill: " + TEXT_MUTED + ";"
          + "-fx-border-color: " + BORDER + ";"
          + "-fx-border-radius: 4;"
          + "-fx-background-radius: 4;"
          + "-fx-font-size: 11;"
        );

        Label licenseStatusLbl = new Label();
        licenseStatusLbl.setFont(Font.font("System", FontWeight.NORMAL, 11));
        licenseStatusLbl.setWrapText(true);
        licenseStatusLbl.setMaxWidth(440);

        // Validate and display status for current path
        updateLicenseStatus(licenseStatusLbl, cfg.getLicensePath(), tfValidator, tfEmail);

        Button btnBrowseLicense = flatButton("Browse…", TEXT_MUTED);
        btnBrowseLicense.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("Select your certificate file (.qtlicense)");
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("qTrace identity certificate", "*.qtlicense"));
            String current = tfLicense.getText().strip();
            if (!current.isEmpty()) {
                File f = new File(current);
                if (f.getParentFile() != null && f.getParentFile().isDirectory())
                    fc.setInitialDirectory(f.getParentFile());
            }
            File chosen = fc.showOpenDialog(dlg);
            if (chosen != null) {
                tfLicense.setText(chosen.getAbsolutePath());
                updateLicenseStatus(licenseStatusLbl, chosen.getAbsolutePath(), tfValidator, tfEmail);
            }
        });

        Button btnGetLicense = flatButton("🔗 Get a certificate", BLUE);
        btnGetLicense.setOnAction(e -> BrowserOpener.open(PORTAL_URL));

        GridPane licenseGrid = new GridPane();
        licenseGrid.setHgap(8);
        licenseGrid.setVgap(10);
        licenseGrid.setPadding(new Insets(4, 20, 8, 20));

        ColumnConstraints lcLabelCol = new ColumnConstraints();
        lcLabelCol.setMinWidth(140);
        ColumnConstraints lcFieldCol = new ColumnConstraints();
        lcFieldCol.setHgrow(Priority.ALWAYS);
        lcFieldCol.setFillWidth(true);
        ColumnConstraints lcBtn1Col  = new ColumnConstraints();
        lcBtn1Col.setMinWidth(70);
        ColumnConstraints lcBtn2Col  = new ColumnConstraints();
        lcBtn2Col.setMinWidth(90);
        licenseGrid.getColumnConstraints().addAll(lcLabelCol, lcFieldCol, lcBtn1Col, lcBtn2Col);

        Label licenseLbl = new Label("Certificate file (.qtlicense)");
        Theme.text(licenseLbl, TEXT_SUB);
        licenseLbl.setFont(Font.font("System", FontWeight.NORMAL, 12));
        licenseGrid.add(licenseLbl,      0, 0);
        licenseGrid.add(tfLicense,       1, 0);
        licenseGrid.add(btnBrowseLicense,2, 0);
        licenseGrid.add(btnGetLicense,   3, 0);
        licenseGrid.add(licenseStatusLbl, 1, 1, 3, 1);

        // ── Capture at startup: recording from the start, or opened paused ──────
        CheckBox chkRecordAtStartup = new CheckBox(QTraceI18n.t("settings.record.startup"));
        chkRecordAtStartup.setId("record-startup-checkbox"); // looked up by the screenshot harness
        fill.add(cfg, c -> chkRecordAtStartup.setSelected(c.isRecordAtStartup()));
        Theme.text(chkRecordAtStartup, TEXT_SUB);
        chkRecordAtStartup.setWrapText(true);
        chkRecordAtStartup.setTooltip(hintTooltip(QTraceI18n.t("settings.record.startup.hint")));

        // ── Detection correction prompting ──────────────────────────────────────
        CheckBox chkDetectionNote = new CheckBox(
            "Prompt for a note when detections or annotations are manually deleted (or detections split)");
        fill.add(cfg, c -> chkDetectionNote.setSelected(c.isPromptDetectionNote()));
        Theme.text(chkDetectionNote, TEXT_SUB);
        chkDetectionNote.setWrapText(true);
        chkDetectionNote.setTooltip(hintTooltip(
            "When disabled, corrections are logged silently with no note prompt. "
          + "Either way, every deletion/split is recorded in the .qtrace sidecar."));

        CheckBox chkUnstampedReminder = new CheckBox(
            "Prompt for a note if modifications not stamped has been detected when you are closing an image");
        fill.add(cfg, c -> chkUnstampedReminder.setSelected(c.isPromptUnstampedReminder()));
        Theme.text(chkUnstampedReminder, TEXT_SUB);
        chkUnstampedReminder.setWrapText(true);
        chkUnstampedReminder.setTooltip(hintTooltip(
            "When disabled, closing or switching away from an image with unstamped modifications "
          + "happens silently, with no prompt. With autosave on, the work is still kept as an unstamped session."));

        CheckBox chkHideSkipped = new CheckBox(QTraceI18n.t("settings.replay.hideskipped"));
        fill.add(cfg, c -> chkHideSkipped.setSelected(c.isHideSkippedReplaySteps()));
        Theme.text(chkHideSkipped, TEXT_SUB);
        chkHideSkipped.setWrapText(true);
        chkHideSkipped.setTooltip(hintTooltip(QTraceI18n.t("settings.replay.hideskipped.hint")));

        CheckBox chkAutosave = new CheckBox(QTraceI18n.t("settings.autosave"));
        fill.add(cfg, c -> chkAutosave.setSelected(c.isAutosaveEnabled()));
        Theme.text(chkAutosave, TEXT_SUB);
        chkAutosave.setWrapText(true);
        chkAutosave.setTooltip(hintTooltip(QTraceI18n.t("settings.autosave.hint")));

        CheckBox chkPanelAtStartup = new CheckBox(QTraceI18n.t("settings.panel.startup"));
        chkPanelAtStartup.setId("panel-startup-checkbox"); // looked up by the screenshot harness
        fill.add(cfg, c -> chkPanelAtStartup.setSelected(c.isShowPanelAtStartup()));
        Theme.text(chkPanelAtStartup, TEXT_SUB);
        chkPanelAtStartup.setWrapText(true);
        chkPanelAtStartup.setTooltip(hintTooltip(QTraceI18n.t("settings.panel.startup.hint")));

        CheckBox chkModuleNews = new CheckBox(QTraceI18n.t("settings.modulenews.startup"));
        chkModuleNews.setId("module-news-checkbox"); // looked up by the screenshot harness
        fill.add(cfg, c -> chkModuleNews.setSelected(c.isShowModuleNewsAtStartup()));
        Theme.text(chkModuleNews, TEXT_SUB);
        chkModuleNews.setWrapText(true);
        chkModuleNews.setTooltip(hintTooltip(QTraceI18n.t("settings.modulenews.startup.hint")));

        // ── Theme (Dark / Light / Auto) ─────────────────────────────────────────
        Label themeHelp = new Label(QTraceI18n.t("settings.theme.help"));
        Theme.text(themeHelp, TEXT_SUB);
        themeHelp.setFont(Font.font("System", 11));
        themeHelp.setWrapText(true);
        ToggleGroup themeGroup = new ToggleGroup();
        String[] themeModes = {"dark", "light", "auto"};
        RadioButton[] themeButtons = new RadioButton[themeModes.length];
        for (int i = 0; i < themeModes.length; i++) {
            RadioButton rb = new RadioButton(QTraceI18n.t("settings.theme." + themeModes[i]));
            rb.setId("theme-" + themeModes[i]); // looked up by the screenshot harness
            rb.setToggleGroup(themeGroup);
            Theme.text(rb, TEXT_SUB);
            rb.setWrapText(true);
            rb.setTooltip(hintTooltip(QTraceI18n.t("settings.theme." + themeModes[i] + ".hint")));
            String themeMode = themeModes[i];
            fill.add(cfg, c -> rb.setSelected(themeMode.equals(c.getTheme())));
            themeButtons[i] = rb;
        }

        // ── Security (activity report) — folded into Preferences ────────────────
        CheckBox chkReportConfirm = new CheckBox(QTraceI18n.t("settings.security.confirm"));
        fill.add(cfg, c -> chkReportConfirm.setSelected(c.isReportConfirmBeforeSend()));
        Theme.text(chkReportConfirm, TEXT_SUB);
        chkReportConfirm.setWrapText(true);
        chkReportConfirm.setTooltip(hintTooltip(QTraceI18n.t("settings.security.confirm.hint")));

        CheckBox chkPseudonymize = new CheckBox(QTraceI18n.t("settings.security.pseudonymize"));
        chkPseudonymize.setDisable(true);   // shown now, implemented later
        Theme.text(chkPseudonymize, TEXT_MUTED);
        Label pseudoSoon = new Label(QTraceI18n.t("report.confirm.soon"));
        Theme.text(pseudoSoon, TEXT_MUTED);
        pseudoSoon.setFont(Font.font("System", 10));
        HBox pseudoRow = new HBox(8, chkPseudonymize, pseudoSoon);
        pseudoRow.setAlignment(Pos.CENTER_LEFT);

        Label langLabel = new Label(QTraceI18n.t("settings.security.language"));
        Theme.text(langLabel, TEXT_SUB);
        langLabel.setFont(Font.font("System", FontWeight.NORMAL, 12));
        ComboBox<String> langBox = new ComboBox<>();
        for (String[] l : ReportLanguages.LANGS) langBox.getItems().add(l[0]);
        langBox.setConverter(new StringConverter<>() {
            @Override public String toString(String code) { return code == null ? "" : ReportLanguages.label(code); }
            @Override public String fromString(String s) { return s; }
        });
        fill.add(cfg, c -> langBox.setValue(c.getReportLanguage()));
        HBox langRow = new HBox(8, langLabel, langBox);
        langRow.setAlignment(Pos.CENTER_LEFT);

        // ── Upload: the Player's execution logs sent with a record ──────────────
        Label upLogsHelp = new Label(QTraceI18n.t("settings.uploadlogs.help"));
        Theme.text(upLogsHelp, TEXT_SUB);
        upLogsHelp.setFont(Font.font("System", 11));
        upLogsHelp.setWrapText(true);
        ToggleGroup upLogsGroup = new ToggleGroup();
        String[] upLogsModes = {"full", "summary", "off"};
        RadioButton[] upLogsButtons = new RadioButton[upLogsModes.length];
        for (int i = 0; i < upLogsModes.length; i++) {
            RadioButton rb = new RadioButton(QTraceI18n.t("settings.uploadlogs." + upLogsModes[i]));
            rb.setId("upload-logs-" + upLogsModes[i]);
            rb.setToggleGroup(upLogsGroup);
            Theme.text(rb, TEXT_SUB);
            rb.setWrapText(true);
            rb.setTooltip(hintTooltip(QTraceI18n.t("settings.uploadlogs." + upLogsModes[i] + ".hint")));
            String upLogsMode = upLogsModes[i];
            fill.add(cfg, c -> rb.setSelected(upLogsMode.equals(c.getUploadReplayLogs())));
            upLogsButtons[i] = rb;
        }

        VBox captureBox = new VBox(10,
            subTitle("General"),
            chkDetectionNote, chkUnstampedReminder, chkHideSkipped,
            subTitle("Upload"),
            upLogsHelp, upLogsButtons[0], upLogsButtons[1], upLogsButtons[2],
            subTitle("Security"),
            chkReportConfirm, langRow, pseudoRow);
        captureBox.setPadding(new Insets(4, 20, 8, 20));

        // ── Autosave (live draft + image copy for crash recovery) ───────────────
        Label snapIntro = new Label(QTraceI18n.t("settings.snapshot.intro"));
        Theme.text(snapIntro, TEXT_SUB);
        snapIntro.setFont(Font.font("System", 11));
        snapIntro.setWrapText(true);

        ToggleGroup snapMode = new ToggleGroup();
        RadioButton rbAuto   = new RadioButton(QTraceI18n.f("settings.snapshot.auto", io.qtrace.draft.SnapshotPolicy.DEFAULT_INTERVAL_S));
        RadioButton rbCustom = new RadioButton(QTraceI18n.t("settings.snapshot.custom"));
        for (RadioButton rb : new RadioButton[]{rbAuto, rbCustom}) {
            rb.setToggleGroup(snapMode);
            Theme.text(rb, TEXT_SUB);
            rb.setWrapText(true);
        }
        fill.add(cfg, c -> (c.isSnapshotCustom() ? rbCustom : rbAuto).setSelected(true));

        Spinner<Integer> spThreshold = new Spinner<>(io.qtrace.draft.SnapshotPolicy.MIN_THRESHOLD_MB,
            io.qtrace.draft.SnapshotPolicy.MAX_THRESHOLD_MB, cfg.getSnapshotLargeThresholdMb(), 10);
        Spinner<Integer> spInterval  = new Spinner<>(io.qtrace.draft.SnapshotPolicy.MIN_INTERVAL_S,
            io.qtrace.draft.SnapshotPolicy.MAX_INTERVAL_S, cfg.getSnapshotLargeIntervalSec(), 10);
        for (Spinner<Integer> sp : java.util.List.of(spThreshold, spInterval)) {
            sp.setEditable(true);
            sp.setPrefWidth(110);
            // A typed value is only committed on Enter — also commit it when leaving the field.
            sp.focusedProperty().addListener((o, was, now) -> { if (!now) sp.increment(0); });
        }
        CheckBox chkKeyOnly = new CheckBox(QTraceI18n.t("settings.snapshot.keyOnly"));
        fill.add(cfg, c -> chkKeyOnly.setSelected(c.isSnapshotLargeKeyStepsOnly()));
        Theme.text(chkKeyOnly, TEXT_SUB);
        chkKeyOnly.setWrapText(true);
        chkKeyOnly.setTooltip(hintTooltip(QTraceI18n.t("settings.snapshot.keyOnly.hint")));

        Label lblThreshold = new Label(QTraceI18n.t("settings.snapshot.threshold"));
        Label lblInterval  = new Label(QTraceI18n.t("settings.snapshot.interval"));
        for (Label l : new Label[]{lblThreshold, lblInterval}) {
            Theme.text(l, TEXT_SUB);
            l.setFont(Font.font("System", 12));
            l.setWrapText(true);
        }
        GridPane snapGrid = new GridPane();
        snapGrid.setHgap(10);
        snapGrid.setVgap(8);
        snapGrid.setPadding(new Insets(0, 0, 0, 24));
        snapGrid.add(lblThreshold, 0, 0); snapGrid.add(spThreshold, 1, 0);
        snapGrid.add(lblInterval,  0, 1); snapGrid.add(spInterval,  1, 1);
        snapGrid.add(chkKeyOnly,   0, 2, 2, 1);

        Label consequences = new Label();
        consequences.setWrapText(true);
        consequences.setFont(Font.font("System", 11));
        Theme.text(consequences, TEXT_SUB);
        consequences.setPadding(new Insets(8, 10, 8, 10));
        consequences.setStyle("-fx-background-color: " + BG_SURFACE + "; -fx-background-radius: 6;"
            + "-fx-border-color: " + BORDER + "; -fx-border-radius: 6;");
        consequences.setMaxWidth(Double.MAX_VALUE);

        Runnable refreshSnapshot = () -> {
            boolean on     = chkAutosave.isSelected();
            boolean custom = rbCustom.isSelected();
            rbAuto.setDisable(!on);
            rbCustom.setDisable(!on);
            snapGrid.setDisable(!on || !custom);
            var p = custom
                ? io.qtrace.draft.SnapshotPolicy.custom(spThreshold.getValue(), spInterval.getValue(), chkKeyOnly.isSelected())
                : io.qtrace.draft.SnapshotPolicy.auto();
            if (!custom) {   // show what Auto actually uses
                spThreshold.getValueFactory().setValue(p.thresholdMb());
                spInterval.getValueFactory().setValue(p.intervalS());
                chkKeyOnly.setSelected(p.largeKeyStepsOnly());
            }
            // Opened paused: nothing is captured until the record button - said first, it changes everything below.
            String paused = chkRecordAtStartup.isSelected() ? "" : QTraceI18n.t("settings.snapshot.c.startPaused") + "\n\n";
            consequences.setText(paused + (on ? snapshotConsequences(p) : QTraceI18n.t("settings.snapshot.off")));
        };
        // The user's custom values, kept across an Auto ↔ Custom round trip (Auto shows its own).
        int[] customValues = {cfg.getSnapshotLargeThresholdMb(), cfg.getSnapshotLargeIntervalSec(),
                              cfg.isSnapshotLargeKeyStepsOnly() ? 1 : 0};
        Runnable recordCustom = () -> {
            if (!rbCustom.isSelected()) return;
            customValues[0] = spThreshold.getValue();
            customValues[1] = spInterval.getValue();
            customValues[2] = chkKeyOnly.isSelected() ? 1 : 0;
        };
        chkAutosave.setOnAction(e -> refreshSnapshot.run());
        chkRecordAtStartup.setOnAction(e -> refreshSnapshot.run());
        spThreshold.valueProperty().addListener((o, a, b) -> { recordCustom.run(); refreshSnapshot.run(); });
        spInterval.valueProperty().addListener((o, a, b) -> { recordCustom.run(); refreshSnapshot.run(); });
        chkKeyOnly.setOnAction(e -> { recordCustom.run(); refreshSnapshot.run(); });
        snapMode.selectedToggleProperty().addListener((o, a, b) -> {
            if (b == rbCustom) {
                int[] saved = customValues.clone();   // setValue() below re-records as it goes
                spThreshold.getValueFactory().setValue(saved[0]);
                spInterval.getValueFactory().setValue(saved[1]);
                chkKeyOnly.setSelected(saved[2] == 1);
                recordCustom.run();
            }
            refreshSnapshot.run();
        });
        refreshSnapshot.run();

        VBox autosaveBox = new VBox(10,
            chkRecordAtStartup, chkAutosave,
            subTitle(QTraceI18n.t("settings.snapshot.title")),
            snapIntro, rbAuto, rbCustom, snapGrid,
            subTitle(QTraceI18n.t("settings.snapshot.consequences")),
            consequences);
        autosaveBox.setPadding(new Insets(4, 20, 8, 20));

        // ── Network (proxy, certificates, connection test) ─────────────────────
        NetworkSettingsPane network = new NetworkSettingsPane(dlg);
        Runnable[] showNetwork = new Runnable[1]; // set once the sidebar exists

        // ── Buttons ────────────────────────────────────────────────────────────
        Button btnReset  = flatButton("Reset all to default", TEXT_MUTED);
        Button btnCancel = flatButton("Cancel",               TEXT_SUB);
        Button btnOk     = solidButton("Save",                BLUE);

        btnReset.setOnAction(e -> {
            fill.defaults();   // every box, choice and radio of every section
            refreshPathFields.run();
            tfValidator.clear();
            tfLicense.clear();
            updateLicenseStatus(licenseStatusLbl, "", tfValidator, tfEmail);
            customValues[0] = io.qtrace.draft.SnapshotPolicy.DEFAULT_THRESHOLD_MB;
            customValues[1] = io.qtrace.draft.SnapshotPolicy.DEFAULT_INTERVAL_S;
            customValues[2] = 0;
            refreshSnapshot.run();
            network.reset();
        });

        btnCancel.setOnAction(e -> dlg.close());

        btnOk.setOnAction(e -> {
            String networkProblem = network.problem();
            if (!networkProblem.isEmpty()) {
                showNetwork[0].run();
                showError(dlg, networkProblem);
                return;
            }
            // When Project Folder mode is on, the fields above just display the resolved
            // <project>/qTrace/<subdir> path — don't clobber the configured fallback with it.
            if (!chkProjectFolder.isSelected()) {
                cfg.setExportDir(tfExport.getText());
                cfg.setClassifierDir(tfClassifier.getText());
                cfg.setTrainingDir(tfTraining.getText());
                cfg.setLogsDir(tfLogs.getText());
                cfg.setWorkflowDir(tfWorkflows.getText());
            }
            cfg.setUseProjectFolder(chkProjectFolder.isSelected());
            cfg.setValidatorName(tfValidator.getText());
            cfg.setLicensePath(tfLicense.getText());
            cfg.setReportConfirmBeforeSend(chkReportConfirm.isSelected());
            if (langBox.getValue() != null) cfg.setReportLanguage(langBox.getValue());
            cfg.setRecordAtStartup(chkRecordAtStartup.isSelected());
            cfg.setPromptDetectionNote(chkDetectionNote.isSelected());
            cfg.setPromptUnstampedReminder(chkUnstampedReminder.isSelected());
            cfg.setHideSkippedReplaySteps(chkHideSkipped.isSelected());
            for (int i = 0; i < upLogsModes.length; i++)
                if (upLogsButtons[i].isSelected()) cfg.setUploadReplayLogs(upLogsModes[i]);
            cfg.setAutosaveEnabled(chkAutosave.isSelected());
            cfg.setShowPanelAtStartup(chkPanelAtStartup.isSelected());
            cfg.setShowModuleNewsAtStartup(chkModuleNews.isSelected());
            for (int i = 0; i < themeModes.length; i++)
                if (themeButtons[i].isSelected()) cfg.setTheme(themeModes[i]);
            if (rbCustom.isSelected())
                cfg.setSnapshotSettings(true, spThreshold.getValue(), spInterval.getValue(), chkKeyOnly.isSelected());
            else
                cfg.setSnapshotSettings(false, customValues[0], customValues[1], customValues[2] == 1);
            try {
                network.save(cfg);
            } catch (IOException ex) {
                showNetwork[0].run();
                showError(dlg, ex.getMessage());
                return;
            }
            cfg.save();
            Theme.setMode(Theme.Mode.parse(cfg.getTheme()));
            if (chkProjectFolder.isSelected() && projectBaseDir != null) {
                try { QTraceConfig.createProjectDirs(projectBaseDir); } catch (IOException ignored) {}
            }
            dlg.close();
        });

        HBox buttonRow = new HBox(8, btnReset, spacer(), btnCancel, btnOk);
        buttonRow.setAlignment(Pos.CENTER_RIGHT);
        buttonRow.setPadding(new Insets(8, 20, 16, 20));
        buttonRow.setStyle("-fx-background-color: " + BG_BASE + ";");

        // ── Pages ──────────────────────────────────────────────────────────────
        VBox.setMargin(hint, new Insets(0, 20, 8, 20));

        VBox pageIdentity = new VBox(14, validatorGrid, buildDigitalIdentityCard(cfg), buildCredentialsRow());
        VBox pageLicense    = new VBox(licenseGrid);
        VBox pagePaths      = new VBox(projectFolderBox, grid, hint);
        VBox pagePreferences = captureBox;
        VBox pageAutosave    = autosaveBox;

        VBox pageAppearance = new VBox(12, subTitle(QTraceI18n.t("settings.theme.title")), themeHelp,
            themeButtons[0], themeButtons[1], themeButtons[2],
            subTitle(QTraceI18n.t("settings.startup.title")), chkPanelAtStartup, chkModuleNews);
        pageAppearance.setPadding(new Insets(4, 20, 8, 20));

        // ── Content area: title bar + scrollable page ────────────────────────────
        Label headerLbl = new Label();
        Theme.text(headerLbl, TEXT_MAIN);
        headerLbl.setFont(Font.font("System", FontWeight.BOLD, 13));
        headerLbl.setPadding(new Insets(12, 20, 12, 20));
        headerLbl.setMaxWidth(Double.MAX_VALUE);
        headerLbl.setStyle("-fx-background-color: " + BG_SURFACE + ";"
            + "-fx-border-color: transparent transparent " + BORDER + " transparent;"
            + "-fx-border-width: 0 0 1 0;");

        ScrollPane scrollPane = new ScrollPane();
        scrollPane.setFitToWidth(true);
        scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scrollPane.setStyle("-fx-background: " + BG_BASE + "; -fx-background-color: transparent;");

        VBox centerBox = new VBox(headerLbl, scrollPane);
        VBox.setVgrow(scrollPane, Priority.ALWAYS);
        centerBox.setStyle("-fx-background-color: " + BG_BASE + ";");

        // ── Sidebar ────────────────────────────────────────────────────────────
        record NavEntry(String title, Node page, Label navLabel) {}
        java.util.List<NavEntry> entries = new java.util.ArrayList<>();
        VBox sidebar = new VBox();
        sidebar.setId("settings-sidebar"); // looked up by the screenshot harness — see ScreenshotHarness
        sidebar.setPrefWidth(190);
        sidebar.setMinWidth(190);
        sidebar.setStyle("-fx-background-color: " + BG_SURFACE + ";");

        VBox pageAbout = QTraceAboutDialog.buildContent();

        java.util.List<Object[]> sectionList = new java.util.ArrayList<>(java.util.List.of(new Object[][] {
            {"Identity",       pageIdentity},
            {"Certificate",    pageLicense},
            {"Paths",          pagePaths},
            {QTraceI18n.t("settings.network.title"), network.node()},
            {"Preferences",    pagePreferences},
            {"Autosave",       pageAutosave},
            {"Appearance",     pageAppearance},
        }));
        // Looked up by the screenshot harness to click into a section without a real mouse —
        // see ScreenshotHarness / tools/screenshots.
        java.util.List<String> idList = new java.util.ArrayList<>(java.util.List.of(
            "identity", "licence", "paths", "network", "preferences", "autosave", "appearance"));
        // Pages of modules (Encrypt...) stand between Appearance and About; each saves what it changes itself.
        for (SettingsSection m : SettingsSections.create()) {
            Node content;
            try {
                content = m.content();
            } catch (RuntimeException | LinkageError ex) {
                System.err.println("[qTrace] Settings: the page " + m.id() + " failed: " + ex);
                continue;
            }
            VBox page = new VBox(content);
            page.setPadding(new Insets(4, 20, 8, 20));
            sectionList.add(new Object[] {m.title(), page});
            idList.add(m.id());
        }
        sectionList.add(new Object[] {"About qTrace", pageAbout});
        idList.add("about");
        Object[][] sections = sectionList.toArray(new Object[0][]);
        String[] sectionIds = idList.toArray(new String[0]);

        for (int i = 0; i < sections.length; i++) {
            Object[] s = sections[i];
            String title = (String) s[0];
            Node page = (Node) s[1];
            Label navLabel = new Label(title);
            navLabel.setId("settings-nav-" + sectionIds[i]);
            navLabel.setMaxWidth(Double.MAX_VALUE);
            navLabel.setFont(Font.font("System", 12));
            navLabel.setPadding(new Insets(10, 16, 10, 16));
            navLabel.setStyle("-fx-cursor: hand;");
            entries.add(new NavEntry(title, page, navLabel));
            sidebar.getChildren().add(navLabel);
        }

        java.util.function.Consumer<NavEntry> selectEntry = entry -> {
            headerLbl.setText(entry.title());
            scrollPane.setContent(entry.page());
            // No control of the page looks chosen when it opens (JavaFX would focus its first box,
            // ring and all); Tab still walks into the page, with the focus ring then.
            centerBox.requestFocus();
            for (NavEntry other : entries) {
                boolean selected = other == entry;
                Theme.text(other.navLabel(), selected ? TEXT_MAIN : TEXT_SUB);
                other.navLabel().setStyle("-fx-cursor: hand; -fx-background-color: "
                    + (selected ? "-qt-nav-selected" : "transparent") + ";");
            }
        };
        for (NavEntry entry : entries) entry.navLabel().setOnMouseClicked(e -> selectEntry.accept(entry));
        selectEntry.accept(entries.get(0));
        showNetwork[0] = () -> selectEntry.accept(entries.get(3));

        // ── Root ───────────────────────────────────────────────────────────────
        BorderPane root = new BorderPane();
        root.setLeft(sidebar);
        root.setCenter(centerBox);
        root.setBottom(buttonRow);
        root.setStyle("-fx-background-color: " + BG_BASE + ";");
        root.setPrefSize(780, 500);

        Scene scene = new Scene(root);
        // Esc = Cancel. A handler, not a filter: an open drop-down takes its own Esc first.
        scene.addEventHandler(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE) { btnCancel.fire(); e.consume(); }
        });
        dlg.setScene(scene);
        current = dlg;
        dlg.setOnHidden(e -> { if (current == dlg) current = null; });
        // show(), not showAndWait(): a non-modal window must not hold a nested event loop that
        // would delay whatever another dialog opened meanwhile is waiting to do.
        dlg.setOnShown(e -> centerBox.requestFocus());
        dlg.show();
    }

    // ── Row builder ───────────────────────────────────────────────────────────

    private static void addRow(GridPane grid, int row, String label, TextField field, Stage dlg) {
        Label lbl = new Label(label);
        Theme.text(lbl, TEXT_SUB);
        lbl.setFont(Font.font("System", FontWeight.NORMAL, 12));

        Button browse = flatButton("Browse…", TEXT_MUTED);
        browse.setOnAction(e -> {
            DirectoryChooser dc = new DirectoryChooser();
            dc.setTitle("Select folder - " + label);
            String current = field.getText().strip();
            if (!current.isEmpty()) {
                File dir = new File(current);
                if (dir.isDirectory()) dc.setInitialDirectory(dir);
            }
            File chosen = dc.showDialog(dlg);
            if (chosen != null) field.setText(chosen.getAbsolutePath());
        });

        grid.add(lbl,    0, row);
        grid.add(field,  1, row);
        grid.add(browse, 2, row);
    }

    // ── UI helpers ────────────────────────────────────────────────────────────

    static TextField pathField(String value) {
        TextField tf = new TextField(value);
        tf.setPromptText("(default)");
        tf.setPrefHeight(30);
        tf.setStyle(
            "-fx-background-color: " + BG_SURFACE + ";"
          + "-fx-text-fill: " + TEXT_MAIN + ";"
          + "-fx-prompt-text-fill: " + TEXT_MUTED + ";"
          + "-fx-border-color: " + BORDER + ";"
          + "-fx-border-radius: 4;"
          + "-fx-background-radius: 4;"
          + "-fx-font-size: 11;"
        );
        return tf;
    }

    static Button flatButton(String text, String color) {
        Button btn = new Button(text);
        Theme.text(btn, color);
        btn.setFont(Font.font("System", 12));
        btn.setStyle(
            "-fx-background-color: transparent;"
          + "-fx-cursor: hand;"
          + "-fx-border-color: transparent;"
        );
        return btn;
    }

    private static Button solidButton(String text, String bg) {
        Button btn = new Button(text);
        btn.setFont(Font.font("System", FontWeight.BOLD, 12));
        btn.setPadding(new Insets(6, 18, 6, 18));
        btn.setStyle(
            "-fx-background-color: " + bg + ";"
          + "-fx-text-fill: " + BG_BASE + ";"
          + "-fx-background-radius: 6;"
          + "-fx-cursor: hand;"
        );
        return btn;
    }

    private static Region spacer() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    // ── Digital Identity (Compliance) ────────────────────────────────────────

    private static VBox buildDigitalIdentityCard(QTraceConfig cfg) {
        Label status = new Label("Loading digital identity…");
        Theme.text(status, TEXT_MUTED);
        status.setFont(Font.font("System", 11));
        status.setWrapText(true);

        VBox card = new VBox(8, status);
        card.setPadding(new Insets(12, 14, 12, 14));
        card.setStyle(
            "-fx-background-color: " + BG_SURFACE + ";"
          + "-fx-border-color: " + BORDER + ";"
          + "-fx-border-radius: 8;"
          + "-fx-background-radius: 8;"
        );

        VBox section = new VBox(6, subTitle("Digital Identity"), card);
        section.setPadding(new Insets(4, 20, 4, 20));

        QTracePlugin plugin = QTracePluginManager.get();
        if (plugin == null) {
            status.setText("Available with a qTrace identity certificate.");
            return section;
        }
        if (cfg.getLicensePath().isBlank()) {
            status.setText("No certificate loaded: sign in from Extensions > QTrace > Help > Getting started, or load your .qtlicense file in the Certificate section.");
            return section;
        }

        plugin.fetchIdentity().thenAccept(info -> javafx.application.Platform.runLater(() -> {
            card.getChildren().clear();
            if (info == null) {
                status.setText("Could not fetch digital identity: check your certificate and network connection.");
                card.getChildren().add(status);
                return;
            }

            GridPane g = new GridPane();
            g.setHgap(10);
            g.setVgap(6);
            int row = 0;

            g.add(idFieldLabel("Key"), 0, row);
            g.add(monoValue(info.signingKeyPubShort()), 1, row++);

            if (info.anchored()) {
                g.add(idFieldLabel("Anchor tx"), 0, row);
                Label txLbl = monoValue(info.anchorTxHashShort());
                if (info.explorerUrl() != null) {
                    Theme.text(txLbl, BLUE);
                    txLbl.setStyle(txLbl.getStyle() + "-fx-cursor: hand; -fx-underline: true;");
                    txLbl.setOnMouseClicked(e -> BrowserOpener.open(info.explorerUrl()));
                }
                g.add(txLbl, 1, row++);

                g.add(idFieldLabel("Anchored"), 0, row);
                g.add(monoValue(info.anchorAt() != null && info.anchorAt().length() >= 10
                    ? info.anchorAt().substring(0, 10) : "-"), 1, row++);
            } else {
                g.add(idFieldLabel("Anchor"), 0, row);
                g.add(monoValue("Pending: anchoring on Polygon can take a few minutes after issuance."), 1, row++);
            }

            Label badgeState = new Label(info.identityPublic()
                ? "✓ Public badge enabled" + (info.badgeUrl() != null ? "  -  " + info.badgeUrl() : "")
                : "Public badge disabled: enable it on qtrace.ca to share your on-chain identity.");
            Theme.text(badgeState, info.identityPublic() ? GREEN : TEXT_MUTED);
            badgeState.setFont(Font.font("System", 11));
            badgeState.setWrapText(true);
            badgeState.setMaxWidth(440);

            card.getChildren().addAll(g, badgeState);
        }));

        return section;
    }

    private static Label idFieldLabel(String text) {
        Label l = new Label(text);
        Theme.text(l, TEXT_MUTED);
        l.setFont(Font.font("System", 11));
        return l;
    }

    private static Label monoValue(String text) {
        Label l = new Label(text);
        Theme.text(l, TEXT_MAIN);
        l.setFont(Font.font("Monospaced", 11));
        l.setWrapText(true);
        l.setMaxWidth(380);
        return l;
    }

    private static HBox buildCredentialsRow() {
        Label lbl = new Label("Professional registry, diplomas and ORCID are managed on the portal.");
        Theme.text(lbl, TEXT_MUTED);
        lbl.setFont(Font.font("System", 11));
        lbl.setWrapText(true);

        Button btn = flatButton("🎓 Manage my credentials →", BLUE);
        btn.setOnAction(e -> BrowserOpener.open(PORTAL_URL));

        HBox row = new HBox(12, lbl, btn);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(4, 20, 8, 20));
        return row;
    }

    /** What the image-copy settings mean for the user — shown live under them. */
    static String snapshotConsequences(io.qtrace.draft.SnapshotPolicy p) {
        StringBuilder sb = new StringBuilder();
        sb.append(QTraceI18n.t("settings.snapshot.c.capture")).append("\n\n");
        sb.append("• ").append(QTraceI18n.f("settings.snapshot.c.small", p.thresholdMb())).append("\n");
        sb.append("• ").append(p.largeKeyStepsOnly()
            ? QTraceI18n.f("settings.snapshot.c.largeKeyOnly", p.thresholdMb())
            : QTraceI18n.f("settings.snapshot.c.largeInterval", p.thresholdMb(), p.intervalS())).append("\n\n");
        sb.append(QTraceI18n.t("settings.snapshot.c.disk"));
        return sb.toString();
    }

    static Label subTitle(String text) {
        Label lbl = new Label(text.toUpperCase());
        Theme.text(lbl, TEXT_MUTED);
        lbl.setFont(Font.font("System", FontWeight.BOLD, 10));
        lbl.setStyle("-fx-letter-spacing: 0.6;");
        VBox.setMargin(lbl, new Insets(6, 0, -2, 0));
        return lbl;
    }

    static Tooltip hintTooltip(String text) {
        Tooltip tip = new Tooltip(text);
        tip.setWrapText(true);
        tip.setMaxWidth(360);
        tip.setShowDelay(javafx.util.Duration.millis(200));
        return tip;
    }

    static void showError(Stage owner, String msg) {
        javafx.scene.control.Alert a = new javafx.scene.control.Alert(
            javafx.scene.control.Alert.AlertType.ERROR);
        a.setTitle("qTrace Settings");
        a.setHeaderText(null);
        a.setContentText(msg);
        a.initOwner(owner);
        a.showAndWait();
    }

    private static void updateLicenseStatus(Label statusLbl, String path, TextField tfValidator, TextField tfEmail) {
        // Unlocked by default — only a verified, non-expired license re-locks it below.
        // Otherwise a stamp could be signed under someone else's certified name.
        tfValidator.setEditable(true);
        tfValidator.setDisable(false);
        tfValidator.setTooltip(null);
        tfEmail.setText("");

        if (path == null || path.isBlank()) {
            // Signed in to a basic account, no certificate: the account's name is the validator,
            // locked like a certified one, and the status line says it is not a certificate.
            Account.Info account = Account.signedIn() ? Account.info() : null;
            String accountName = Account.displayName(account);
            if (accountName.isEmpty()) {
                statusLbl.setText("No certificate loaded.");
            } else {
                statusLbl.setText(QTraceI18n.f("settings.account.line", accountName) + ". " + QTraceI18n.t("settings.account.arrives"));
                tfValidator.setText(accountName);
                tfValidator.setEditable(false);
                tfValidator.setTooltip(new Tooltip(QTraceI18n.t("stamp.account.tooltip")));
                tfEmail.setText(account.email());
            }
            Theme.text(statusLbl, TEXT_MUTED);
            return;
        }
        try {
            QTracePlugin plugin = QTracePluginManager.get();
            if (plugin == null) {
                statusLbl.setText("Compliance plugin not installed.");
                Theme.text(statusLbl, ORANGE);
                return;
            }
            String token = java.nio.file.Files.readString(java.nio.file.Path.of(path)).strip();
            io.qtrace.LicenseInfo info = plugin.validateLicense(token);
            if (info == null) {
                statusLbl.setText("Invalid or corrupted certificate file.");
                Theme.text(statusLbl, RED);
                return;
            }
            if (info.expired()) {
                statusLbl.setText("Certificate expired: renew it from " + PORTAL_URL);
                Theme.text(statusLbl, ORANGE);
                return;
            }
            statusLbl.setText("✓ Verified: " + info.name() + " · " + info.institution()
                + " · valid until " + info.expiresAtFormatted());
            Theme.text(statusLbl, GREEN);
            // Certified identity — bound to the license, not freely editable.
            tfValidator.setText(info.name());
            tfValidator.setEditable(false);
            tfValidator.setDisable(true);
            tfValidator.setTooltip(new javafx.scene.control.Tooltip(
                "Locked: identity certified by your qTrace identity certificate."));
            tfEmail.setText(info.email() != null && !info.email().isBlank()
                ? info.email() : "(older certificate, regenerate it to include your email)");
        } catch (Exception ex) {
            statusLbl.setText("Could not read the certificate file.");
            Theme.text(statusLbl, RED);
        }
    }
}
