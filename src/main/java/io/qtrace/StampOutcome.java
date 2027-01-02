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

/** How a stamp ended, as an {@link Outcome}: what was written decides, not the click. */
final class StampOutcome {

    static final String SOURCE = "Stamp";

    private StampOutcome() {}

    /**
     * @param image        the stamped image's name
     * @param writeError   why the record could not be written; null when it was
     * @param certExpected an active licence certifies this stamp
     * @param certWritten  its certificate is on disk
     * @param certError    why it is not, when known
     * @param sealError    the record should have been encrypted and could not be; null otherwise
     */
    static Outcome written(String image, String writeError, boolean certExpected, boolean certWritten,
                           String certError, String sealError) {
        if (writeError != null)
            return Outcome.failed(SOURCE, QTraceI18n.t("outcome.stamp.failed"), lines(image, writeError));
        if (certExpected && !certWritten)
            return Outcome.partial(SOURCE, QTraceI18n.t("outcome.stamp.noCertificate"), lines(image, certError));
        if (sealError != null)
            return Outcome.partial(SOURCE, QTraceI18n.t("outcome.stamp.notEncrypted"), lines(image, sealError));
        return Outcome.done(SOURCE, QTraceI18n.t("outcome.stamp.done"), image);
    }

    /** Nothing was stamped, and not because the user cancelled. */
    static Outcome nothing(String why) {
        return Outcome.failed(SOURCE, QTraceI18n.t("outcome.stamp.nothing"), why);
    }

    /** "Stamp each image" after a Run for project. */
    static Outcome batch(int stamped, int total, String script) {
        String title = QTraceI18n.f("outcome.stamp.batch", stamped, total);
        if (stamped >= total && total > 0) return Outcome.done(SOURCE, title, script);
        return stamped > 0 ? Outcome.partial(SOURCE, title, script) : Outcome.failed(SOURCE, title, script);
    }

    private static String lines(String image, String why) {
        return why == null || why.isBlank() ? image : image == null ? why : image + "\n" + why;
    }
}
