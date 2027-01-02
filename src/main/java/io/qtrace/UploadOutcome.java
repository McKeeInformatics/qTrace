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

/** How an upload ended, as an {@link Outcome}, from what {@link WorkspacePush#push} resolved to. */
final class UploadOutcome {

    static final String SOURCE = "Upload";
    private static final String ERROR = "ERROR:";

    private UploadOutcome() {}

    /** Null when the user cancelled it in the review before sending. */
    static Outcome of(String record, String answer) {
        if (answer != null && answer.startsWith(WorkspacePush.CANCELLED)) return null;
        if (answer == null) return failed(record, QTraceI18n.t("outcome.upload.why.noAnswer"));
        if (answer.startsWith(ERROR)) return failed(record, answer.substring(ERROR.length()));
        return Outcome.done(SOURCE, QTraceI18n.t("outcome.upload.done"), record);
    }

    static Outcome failed(String record, String why) {
        return Outcome.failed(SOURCE, QTraceI18n.t("outcome.upload.failed"), record == null ? why : record + "\n" + why);
    }
}
