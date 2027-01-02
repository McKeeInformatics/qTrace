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
package io.qtrace.player;

import io.qtrace.Outcome;
import io.qtrace.QTraceI18n;

/** How a replay ended, as Core's {@link Outcome}, from the status the mini-player shows. */
final class ReplayOutcome {

    static final String SOURCE = "Player";

    private ReplayOutcome() {}

    /** Null while the replay has not ended (loading, running, paused by the user...). */
    static Outcome of(MiniPlayerStatus s) {
        return switch (s.phase()) {
            case LOAD_ERROR -> Outcome.failed(SOURCE, QTraceI18n.t("outcome.replay.notOpened"), s.error());
            case FAILED -> Outcome.failed(SOURCE,
                QTraceI18n.f("outcome.replay.stopped", s.step(), s.stepCount()),
                lines(s.replayName(), s.error() != null ? s.error() : QTraceI18n.t("outcome.replay.why.step")));
            case DONE -> done(s);
            default -> null;
        };
    }

    private static Outcome done(MiniPlayerStatus s) {
        int images = Math.max(1, s.imageCount());
        int total = s.stepCount() * images;
        String count = images > 1
            ? QTraceI18n.f("outcome.replay.count.images", s.applied(), total, images)
            : QTraceI18n.f("outcome.replay.count", s.applied(), total);
        if (s.failed() > 0) count += ", " + QTraceI18n.f("outcome.replay.count.failed", s.failed());
        String detail = lines(s.replayName(), count);
        if (s.failed() == 0) return Outcome.done(SOURCE, QTraceI18n.t("outcome.replay.done"), detail);
        return s.applied() > 0
            ? Outcome.partial(SOURCE, QTraceI18n.t("outcome.replay.partial"), detail)
            : Outcome.failed(SOURCE, QTraceI18n.t("outcome.replay.failed"), detail);
    }

    private static String lines(String name, String rest) {
        return name == null || name.isBlank() ? rest : name + "\n" + rest;
    }
}
