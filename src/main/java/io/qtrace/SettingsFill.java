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

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * How each Settings control shows its setting, kept in one list: filled from the saved config
 * when the dialog opens, and from a fresh install's config on "Reset all to default" - so Reset
 * cannot forget a setting the dialog shows. FX thread.
 */
final class SettingsFill {

    private final List<Consumer<QTraceConfig>> fills = new ArrayList<>();

    /** Registers how a control shows its setting, and fills it now from {@code now}. */
    void add(QTraceConfig now, Consumer<QTraceConfig> fill) {
        fills.add(fill);
        fill.accept(now);
    }

    /** Every control back to what a fresh install has (nothing is saved until Save). */
    void defaults() {
        QTraceConfig fresh = QTraceConfig.defaults();
        fills.forEach(f -> f.accept(fresh));
    }
}
