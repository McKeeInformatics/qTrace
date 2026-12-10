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

/**
 * QuPath's own step when an image opens: "Set image type", added by QuPath itself (Auto-estimate)
 * or by its Prompt dialog, right after the image is shown and before any work. It stays in the
 * trace and the replay, but it is not the analyst's work: no "wasn't stamped" question, no
 * unstamped session for it alone.
 */
final class FirstOpenStep {

    /** Long enough for QuPath's Prompt dialog to be answered; an image type changed later is work. */
    static final long WINDOW_MS = 60_000;

    private FirstOpenStep() {}

    /**
     * @param command      the workflow step's name
     * @param sessionWork  whether the session already captured work of its own
     * @param msSinceOpen  time since the image was attached
     */
    static boolean is(String command, boolean sessionWork, long msSinceOpen) {
        return "Set image type".equals(command) && !sessionWork && msSinceOpen >= 0 && msSinceOpen <= WINDOW_MS;
    }
}
