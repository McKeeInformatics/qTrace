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

/** A page a module adds to the Settings dialog, after Appearance ({@link SettingsSections}). */
public interface SettingsSection {

    /** Short id, e.g. "encrypt"; the page's nav label is {@code settings-nav-<id>}. */
    String id();

    /** The page's title, shown in the sidebar and above the page. */
    String title();

    /** The page itself, built on the FX thread each time Settings opens. */
    javafx.scene.Node content();
}
