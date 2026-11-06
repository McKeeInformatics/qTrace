/*
 * qTrace - QuPath workflow provenance extension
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
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * The step before Upload when the Encrypt module is there (docs/architecture/encrypt.md, lot E2):
 * the record and whether it is encrypted, read-only. The choice was made at the stamp; a record
 * stamped in clear is never encrypted on the way. Without the module Upload sends directly and
 * this never opens.
 */
public final class SendToWorkspaceDialog {

    private SendToWorkspaceDialog() {}

    /** The texts the window shows for a record: its state, then what that means. */
    record Shown(boolean encrypted, String state, String note, String stateColour) {
        static Shown of(boolean encrypted) {
            return encrypted
                ? new Shown(true, QTraceI18n.t("send.state.encrypted"), QTraceI18n.t("send.note.encrypted"), "-qt-green")
                : new Shown(false, QTraceI18n.t("send.state.clear"), QTraceI18n.t("send.note.clear"), DialogLook.TEXT_SUB);
        }
    }

    /** True when the user clicked Upload. FX thread only. */
    public static boolean show(Window owner, String recordName, boolean encrypted) {
        Dialog<ButtonType> dialog = new Dialog<>();
        if (owner != null) dialog.initOwner(owner);
        dialog.setTitle("qTrace - " + QTraceI18n.t("send.title"));
        ButtonType send = new ButtonType(QTraceI18n.t("send.send"), ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType(QTraceI18n.t("send.cancel"), ButtonBar.ButtonData.CANCEL_CLOSE); // Esc
        dialog.getDialogPane().getButtonTypes().setAll(cancel, send);
        dialog.getDialogPane().setId("send-to-workspace");

        DialogLook.apply(dialog, QTraceI18n.t("send.title"), QTraceI18n.t("send.subtitle"),
            body(recordName, Shown.of(encrypted)), send, DialogLook.BLUE, cancel);
        if (dialog.getDialogPane().lookupButton(send) instanceof javafx.scene.control.Button b) b.setDefaultButton(true);
        return dialog.showAndWait().orElse(cancel) == send;
    }

    /** The record's name and its state, then the sentence that says what leaves. */
    static VBox body(String recordName, Shown shown) {
        Label nameLbl = new Label(QTraceI18n.t("send.state.label"));
        nameLbl.setStyle("-fx-text-fill: " + DialogLook.TEXT_SUB + "; -fx-font-size: 12;");
        Label name = new Label(recordName);
        name.setWrapText(true);
        name.setMaxWidth(320);
        name.setStyle("-fx-text-fill: " + DialogLook.TEXT_MAIN + "; -fx-font-size: 12; -fx-font-weight: bold;");
        Label state = new Label(shown.state());
        state.setId("send-state");
        state.setStyle("-fx-text-fill: " + shown.stateColour() + "; -fx-font-size: 12; -fx-font-weight: bold;");
        if (shown.encrypted()) {
            state.setGraphic(LockIcon.of(shown.stateColour()));
            state.setGraphicTextGap(6);
        }

        GridPane grid = new GridPane();
        grid.setHgap(14);
        grid.setVgap(6);
        grid.add(nameLbl, 0, 0);
        grid.add(name, 1, 0);
        grid.add(state, 1, 1);
        GridPane.setValignment(nameLbl, javafx.geometry.VPos.TOP);

        Label note = new Label(shown.note());
        note.setWrapText(true);
        note.setMaxWidth(420);
        note.setStyle("-fx-text-fill: " + DialogLook.TEXT_SUB + "; -fx-font-size: 11;");

        VBox body = new VBox(12, grid, note);
        body.setAlignment(Pos.TOP_LEFT);
        body.setPadding(new Insets(16, 20, 12, 20));
        body.setPrefWidth(460);
        return body;
    }
}
