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

import java.time.Duration;
import java.util.List;

/**
 * Decides what one change of an image's display adds to its {@link DisplaySettingsRecord}s,
 * whatever made the change: Brightness &amp; contrast, the 1-9 keys, Auto, a script.
 * <p>
 * Changes that follow each other within {@link #BURST} are one change (a slider drag fires
 * hundreds of events): the burst's record keeps its last position, and disappears if the
 * burst ends where it started. What the image showed when it was opened (QuPath's own saved
 * display, or the one it carried over from the previous image) is the {@link #baseline}, never
 * a change. Pure: the caller reads the display and owns the list.
 */
final class DisplayCapture {

    /** Events closer than this belong to the same change. */
    static final Duration BURST = Duration.ofSeconds(2);

    enum Result { NONE, ADDED, UPDATED, REMOVED }

    private final List<DisplaySettingsRecord> records;
    private DisplaySettingsRecord baseline;
    /** The record the current burst writes, and what the display was before the burst. */
    private DisplaySettingsRecord burstRecord;
    private DisplaySettingsRecord beforeBurst;
    private DisplaySettingsRecord lastEvent;

    DisplayCapture(List<DisplaySettingsRecord> records) {
        this.records = records;
    }

    /** What the display is without the user having changed it: on opening, or while capture is paused. */
    void baseline(DisplaySettingsRecord shown) {
        baseline = shown;
        burstRecord = null;
        beforeBurst = null;
        lastEvent = shown;
    }

    /** The display as it is now, just after it changed. */
    Result changed(DisplaySettingsRecord now) {
        if (now == null) return Result.NONE;
        boolean inBurst = burstRecord != null && lastEvent != null
            && !records.isEmpty() && records.get(records.size() - 1) == burstRecord
            && Duration.between(lastEvent.timestamp, now.timestamp).compareTo(BURST) < 0;
        lastEvent = now;
        if (inBurst) {
            if (now.sameSettings(beforeBurst)) {
                records.remove(records.size() - 1);
                burstRecord = null;
                return Result.REMOVED;
            }
            if (now.sameSettings(burstRecord)) return Result.NONE;
            records.set(records.size() - 1, now);
            burstRecord = now;
            return Result.UPDATED;
        }
        DisplaySettingsRecord before = records.isEmpty() ? baseline : records.get(records.size() - 1);
        if (now.sameSettings(before)) return Result.NONE;
        records.add(now);
        beforeBurst = before;
        burstRecord = now;
        return Result.ADDED;
    }

    /** What the image shows, as far as the capture knows: its last change, else what it opened with. */
    DisplaySettingsRecord current() { return lastEvent; }
}
