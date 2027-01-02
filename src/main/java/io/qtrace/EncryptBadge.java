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

import javafx.scene.Cursor;
import javafx.scene.Group;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Circle;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.Shape;
import javafx.scene.shape.StrokeLineCap;

/**
 * The padlock attached to the capture's Play / Pause, in the panel and the mini-panel, there only with the
 * Encrypt module: closed when the next stamps are encrypted, open when they stay readable. One click
 * locks or unlocks (the same choice as Settings &gt; Encrypt, and still changeable for one stamp in
 * Validate &amp; Stamp). Where Encrypt cannot be used yet it is greyed, says why, and opens Settings.
 */
final class EncryptBadge extends StackPane {

    enum State { HIDDEN, UNAVAILABLE, LOCKED, UNLOCKED }

    private final Runnable openSettings;
    private final Tooltip tip = new Tooltip();
    private final double size;
    private State state = State.HIDDEN;

    /** @param size the height of the drawing, in pixels */
    EncryptBadge(double size, Runnable openSettings) {
        this.size = size;
        this.openSettings = openSettings;
        setId("encrypt-badge");
        setPickOnBounds(true);
        setCursor(Cursor.HAND);
        setMaxSize(USE_PREF_SIZE, USE_PREF_SIZE);
        tip.setWrapText(true);
        tip.setMaxWidth(320);
        Tooltip.install(this, tip);
        setOnMouseClicked(e -> {
            e.consume(); // never the capture's own click
            toggle();
        });
        setOnMouseEntered(e -> refresh()); // what it depends on (the licence, the keys) may have changed since
        refresh();
    }

    /** What the badge shows: the Encrypt row of Validate &amp; Stamp, seen from the panel. Pure. */
    static State stateOf(PayloadCipher cipher, StampEncryptRow row) {
        if (cipher == null) return State.HIDDEN;
        if (!row.shown() || !row.enabled()) return State.UNAVAILABLE;
        return row.selected() ? State.LOCKED : State.UNLOCKED;
    }

    State state() { return state; }

    /** Reads the state again. FX thread. */
    void refresh() {
        PayloadCipher cipher = PayloadCiphers.entitled();
        StampEncryptRow row = StampEncryptRow.of(cipher, QTracePluginManager.getEntitled());
        state = stateOf(cipher, row);
        setVisible(state != State.HIDDEN);
        setManaged(state != State.HIDDEN);
        if (state == State.HIDDEN) return;
        getChildren().setAll(draw(state != State.UNLOCKED, state == State.LOCKED ? QTracePanel.GREEN : QTracePanel.TEXT_MUTED, size));
        setOpacity(state == State.UNAVAILABLE ? 0.5 : 1);
        tip.setText(switch (state) {
            case LOCKED -> QTraceI18n.t("encrypt.badge.locked");
            case UNLOCKED -> QTraceI18n.t("encrypt.badge.unlocked");
            default -> QTraceI18n.f("encrypt.badge.unavailable", row.hint() != null ? row.hint() : QTraceI18n.t("encrypt.badge.noCertificate"));
        });
    }

    private void toggle() {
        State shown = state;
        refresh();
        if (state != shown) return; // it was out of date: show what is true, change nothing the user did not see
        if (state == State.UNAVAILABLE) {
            openSettings.run();
            return;
        }
        boolean lock = state == State.UNLOCKED;
        try {
            PayloadCiphers.entitled().setEncryptByDefault(lock);
            ActivityLog.add(QTraceI18n.t(lock ? "encrypt.badge.log.locked" : "encrypt.badge.log.unlocked"));
        } catch (java.io.IOException | RuntimeException | LinkageError e) {
            ActivityLog.add(QTraceI18n.f("encrypt.badge.log.failed", e.getMessage()));
        }
        PayloadCiphers.changed(); // the other panel follows, and this one
        refresh();
    }

    /** A padlock whose left side breaks into bits and whose right side is a circuit: data, encrypted. On a 24 x 24 grid. */
    static Group draw(boolean closed, String colour, double size) {
        Group g = new Group();
        Rectangle bounds = new Rectangle(24, 24);
        bounds.setFill(javafx.scene.paint.Color.TRANSPARENT);
        g.getChildren().add(bounds);
        SVGPath shackle = new SVGPath();
        shackle.setContent(closed ? "M8.5 11 V6.5 A4 4 0 0 1 16.5 6.5 V11" : "M8.5 11 V5.5 A4 4 0 0 1 16.3 4.3");
        shackle.setFill(null);
        shackle.setStrokeWidth(2.2);
        shackle.setStrokeLineCap(StrokeLineCap.BUTT);
        shackle.setStyle("-fx-stroke: " + colour + ";");
        SVGPath body = new SVGPath();
        body.setFillRule(FillRule.EVEN_ODD);
        body.setContent("M8 10.5 H17 A1.5 1.5 0 0 1 18.5 12 V21 A1.5 1.5 0 0 1 17 22.5 H8 V20 H6.5 V17.5 H8 V15 H6.5 V12.5 H8 Z "
            + "M12.8 13.6 A1.7 1.7 0 0 0 11.9 16.7 V19.4 H13.7 V16.7 A1.7 1.7 0 0 0 12.8 13.6 Z");
        body.setStyle("-fx-fill: " + colour + ";");
        g.getChildren().addAll(shackle, body);
        for (double[] bit : new double[][]{{3.4, 10.6, 2.2}, {3.4, 15.2, 2.2}, {3.4, 20, 2.2}, {0.6, 13, 1.7}, {0.6, 17.8, 1.7}})
            g.getChildren().add(filled(new Rectangle(bit[0], bit[1], bit[2], bit[2]), colour));
        for (double y : new double[]{13, 16.5, 20}) {
            g.getChildren().add(filled(new Rectangle(18.5, y - 0.5, 2.6, 1), colour));
            g.getChildren().add(filled(new Circle(22.2, y, 1.4), colour));
        }
        g.getTransforms().add(new javafx.scene.transform.Scale(size / 24, size / 24));
        return new Group(g);
    }

    private static Shape filled(Shape s, String colour) {
        s.setStyle("-fx-fill: " + colour + ";");
        return s;
    }
}
