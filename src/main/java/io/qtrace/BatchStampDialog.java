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

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.Window;

import java.util.Optional;

/**
 * The validation a batch gives each image it stamps, asked once: the Script Editor's "Run for project"
 * ({@link ProjectRunHook}). The same four fields as Import's batch and the Player's batch of Targets (which
 * still has its own copy: it moves to this one once a Core carrying it is installed everywhere), the same
 * stamp. With a certified identity the validator is that identity, not editable.
 */
public final class BatchStampDialog {

    /**
     * What every image of the batch is stamped with.
     *
     * @param option the question's check box, when it shows one ({@link #ask(Window, String, String, String, String, String, String, String)})
     */
    public record BatchStamp(String validator, String scope, String confidence, String notes, boolean option) {
        public BatchStamp(String validator, String scope, String confidence, String notes) {
            this(validator, scope, confidence, notes, false);
        }
    }

    static final java.util.List<String> SCOPES = java.util.List.of(
        "Full Workflow", "Image QC", "Segmentation", "Feature Extraction", "Phenotyping", "Spatial Analysis");
    static final java.util.List<String> CONFIDENCES = java.util.List.of("High", "Medium", "Low");

    private static final String FIELD =
        "-fx-background-color: " + Theme.v("field") + "; -fx-control-inner-background: " + Theme.v("field") + ";"
      + "-fx-text-fill: " + DialogLook.TEXT_MAIN + "; -fx-prompt-text-fill: -qt-text-muted;"
      + "-fx-border-color: -qt-border; -fx-border-radius: 4; -fx-background-radius: 4; -fx-font-size: 12;";
    private static final String COMBO =
        "-fx-background-color: " + DialogLook.BG_SURFACE + "; -fx-border-color: -qt-border;"
      + "-fx-border-radius: 4; -fx-background-radius: 4; -fx-font-size: 12;";

    private BatchStampDialog() {}

    /**
     * Empty when the user answers {@code cancel} or closes the window. FX thread.
     *
     * @param explanation what is stamped, and what is not (shown under {@code header})
     */
    public static Optional<BatchStamp> ask(Window owner, String title, String header, String explanation,
                                           String confirm, String cancel) {
        return ask(owner, title, header, explanation, confirm, cancel, null, null);
    }

    /**
     * The same, with a notice above the fields (something about to happen the user should know of) and a check
     * box under it, unticked, whose answer comes back as {@link BatchStamp#option()}. FX thread.
     *
     * @param notice null for none
     * @param option the check box's label; null for none
     */
    public static Optional<BatchStamp> ask(Window owner, String title, String header, String explanation,
                                           String confirm, String cancel, String notice, String option) {
        QTracePlugin entitled = QTracePluginManager.getEntitled();
        LicenseInfo license = entitled != null ? entitled.getActiveLicenseInfo() : null;

        TextField validatorFld = new TextField(
            license != null ? license.name() : QTraceConfig.get().getValidatorName());
        validatorFld.setPromptText("Dr. Lastname / Analyst ID");
        validatorFld.setPrefWidth(280);
        validatorFld.setPrefHeight(30);
        validatorFld.setStyle(FIELD);
        Node validatorNode = license != null ? certifiedBadge(license) : validatorFld;

        ComboBox<String> scopeBox = new ComboBox<>(FXCollections.observableArrayList(SCOPES));
        scopeBox.setValue(SCOPES.get(0));
        scopeBox.setPrefHeight(30);
        scopeBox.setStyle(COMBO);

        ComboBox<String> confidenceBox = new ComboBox<>(FXCollections.observableArrayList(CONFIDENCES));
        confidenceBox.setValue(CONFIDENCES.get(0));
        confidenceBox.setPrefHeight(30);
        confidenceBox.setStyle(COMBO);

        TextArea notesFld = new TextArea();
        notesFld.setPromptText("Optional - applies to every image of this batch");
        notesFld.setPrefRowCount(2);
        notesFld.setPrefWidth(280);
        notesFld.setWrapText(true);
        notesFld.setStyle(FIELD);

        GridPane grid = new GridPane();
        grid.setHgap(12);
        grid.setVgap(10);
        grid.setPadding(new Insets(18, 20, 6, 20));
        int r = 0;
        grid.add(label("Validator *"), 0, r); grid.add(validatorNode, 1, r++);
        grid.add(label("Scope"), 0, r);       grid.add(scopeBox, 1, r++);
        grid.add(label("Confidence"), 0, r);  grid.add(confidenceBox, 1, r++);
        grid.add(label("Notes"), 0, r);       grid.add(notesFld, 1, r);

        CheckBox optionBox = option == null ? null : new CheckBox(option);
        Node content = grid;
        if (notice != null) {
            Label text = new Label(notice);
            text.setWrapText(true);
            text.setFont(Font.font("System", 12));
            text.setStyle("-fx-text-fill: " + DialogLook.TEXT_MAIN + ";");
            VBox box = new VBox(8, text);
            if (optionBox != null) {
                optionBox.setFont(Font.font("System", 12));
                optionBox.setStyle("-fx-text-fill: " + DialogLook.TEXT_MAIN + ";");
                box.getChildren().add(optionBox);
            }
            box.setPadding(new Insets(10, 12, 10, 12));
            box.setStyle("-fx-background-color: -qt-gold-soft; -fx-background-radius: 6;"
                + "-fx-border-color: -qt-gold-line; -fx-border-radius: 6;");
            VBox.setMargin(box, new Insets(16, 20, 0, 20));
            grid.setPadding(new Insets(14, 20, 6, 20));
            content = new VBox(box, grid);
        }

        Dialog<BatchStamp> dlg = new Dialog<>();
        if (owner != null) dlg.initOwner(owner);
        dlg.setTitle(title);
        ButtonType start = new ButtonType(confirm, ButtonBar.ButtonData.OK_DONE);
        ButtonType no = cancel == null ? ButtonType.CANCEL : new ButtonType(cancel, ButtonBar.ButtonData.CANCEL_CLOSE);
        dlg.getDialogPane().getButtonTypes().addAll(start, no);
        DialogLook.apply(dlg, header, explanation, content, start, DialogLook.BLUE, no);
        dlg.getDialogPane().setPrefWidth(520);   // the explanation wraps instead of stretching the window

        Button startBtn = (Button) dlg.getDialogPane().lookupButton(start);
        startBtn.setDisable(validatorFld.getText().trim().isEmpty());
        validatorFld.textProperty().addListener((obs, o, n) -> startBtn.setDisable(n == null || n.trim().isEmpty()));

        dlg.setResultConverter(btn -> btn != start ? null : new BatchStamp(
            validatorFld.getText().trim(), scopeBox.getValue(), confidenceBox.getValue(), notesFld.getText().trim(),
            optionBox != null && optionBox.isSelected()));
        return dlg.showAndWait();
    }

    private static Label label(String text) {
        Label l = new Label(text);
        Theme.text(l, DialogLook.TEXT_SUB);
        l.setFont(Font.font("System", 12));
        return l;
    }

    /** The certified identity in place of the Validator field: gold, not editable (as in Import). */
    private static Node certifiedBadge(LicenseInfo license) {
        Label check = new Label("✓");
        check.setFont(Font.font("System", FontWeight.BOLD, 13));
        check.setStyle("-fx-text-fill: -qt-gold;");
        Label name = new Label(license.name());
        name.setFont(Font.font("System", FontWeight.BOLD, 12));
        name.setStyle("-fx-text-fill: " + DialogLook.TEXT_MAIN + ";");
        Label cert = new Label(license.institution() + " · valid until " + license.expiresAtFormatted());
        cert.setFont(Font.font("System", 10));
        cert.setStyle("-fx-text-fill: -qt-gold;");
        HBox badge = new HBox(8, check, new VBox(1, name, cert));
        badge.setAlignment(Pos.CENTER_LEFT);
        badge.setPadding(new Insets(6, 12, 6, 12));
        badge.setPrefWidth(280);
        badge.setStyle("-fx-background-color: -qt-gold-soft; -fx-background-radius: 6;"
            + "-fx-border-color: -qt-gold-line; -fx-border-radius: 6;");
        return badge;
    }
}
