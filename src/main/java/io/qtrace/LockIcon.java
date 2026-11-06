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

import javafx.scene.Node;
import javafx.scene.shape.SVGPath;

/**
 * A small padlock, drawn rather than an emoji (a font may not have it): the mark of an encrypted
 * record in Validate &amp; Stamp, the Send window and the Encrypt module's pages.
 */
public final class LockIcon {

    // 12 x 14: the shackle, then the body with its keyhole (even-odd fill leaves the hole open).
    private static final String PATH =
        "M3 6 V4.5 A3 3 0 0 1 9 4.5 V6 H10.5 A1 1 0 0 1 11.5 7 V13 A1 1 0 0 1 10.5 14 H1.5 "
      + "A1 1 0 0 1 0.5 13 V7 A1 1 0 0 1 1.5 6 Z M4.5 6 H7.5 V4.5 A1.5 1.5 0 0 0 4.5 4.5 Z "
      + "M6 8.5 A1.1 1.1 0 0 0 5.4 10.5 V11.8 H6.6 V10.5 A1.1 1.1 0 0 0 6 8.5 Z";

    private LockIcon() {}

    /** The padlock in {@code colour} (a Theme token reference such as {@code -qt-green}). */
    public static Node of(String colour) {
        SVGPath p = new SVGPath();
        p.setContent(PATH);
        p.setFillRule(javafx.scene.shape.FillRule.EVEN_ODD);
        p.setStyle("-fx-fill: " + colour + ";");
        return p;
    }
}
