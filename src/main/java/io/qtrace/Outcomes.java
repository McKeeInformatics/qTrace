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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Where Core and the modules say how an operation ended ({@link Outcome}). The notification module
 * registers to show it; with no module registered, or none this workstation is served
 * ({@link ModuleEntitlements}), nothing is shown and nothing else changes.
 */
public final class Outcomes {

    private static final Map<String, Consumer<Outcome>> LISTENERS = new LinkedHashMap<>();

    private Outcomes() {}

    /** @param module the registering module's Qtrace-Module name, e.g. "notification" - one listener each */
    public static void register(String module, Consumer<Outcome> listener) {
        if (module == null || listener == null) return;
        synchronized (LISTENERS) { LISTENERS.put(module, listener); }
    }

    /** Any thread: the listener moves to the FX thread itself. */
    public static void report(Outcome outcome) {
        if (outcome == null) return;
        List<Map.Entry<String, Consumer<Outcome>>> told;
        synchronized (LISTENERS) { told = List.copyOf(LISTENERS.entrySet()); }
        for (var e : told) {
            if (!ModuleEntitlements.isEntitled(e.getKey())) continue;
            try {
                e.getValue().accept(outcome);
            } catch (RuntimeException | LinkageError ignored) {
                // A message must never get in the way of the operation it is about.
            }
        }
    }

    static void clear() {
        synchronized (LISTENERS) { LISTENERS.clear(); }
    }
}
