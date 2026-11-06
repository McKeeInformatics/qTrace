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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Pages that modules add to the Settings dialog ({@link SettingsSection}), between Appearance and
 * About. A module registers a factory once, when it is installed; the dialog builds fresh pages
 * each time it opens. With no module registered the dialog is unchanged - nor with a module the
 * licence no longer includes ({@link ModuleEntitlements}).
 */
public final class SettingsSections {

    private record Entry(String module, Supplier<SettingsSection> factory) {}

    private static final List<Entry> FACTORIES = new CopyOnWriteArrayList<>();

    private SettingsSections() {}

    /** @param module the registering module's Qtrace-Module name, e.g. "encrypt"; registering again replaces */
    public static void register(String module, Supplier<SettingsSection> factory) {
        if (module == null || factory == null) return;
        FACTORIES.removeIf(e -> e.module().equals(module));
        FACTORIES.add(new Entry(module, factory));
    }

    /**
     * One page per registered factory, in registration order. Skipped: a module the licence no
     * longer includes, and a factory that fails.
     */
    static List<SettingsSection> create() {
        List<SettingsSection> out = new ArrayList<>();
        for (Entry e : FACTORIES) {
            if (!ModuleEntitlements.isEntitled(e.module())) continue;
            try {
                SettingsSection s = e.factory().get();
                if (s != null) out.add(s);
            } catch (RuntimeException | LinkageError ex) {
                // A module's page must never keep the user from reaching Settings.
                System.err.println("[qTrace] Settings: the page of " + e.module() + " failed: " + ex);
            }
        }
        return out;
    }

    static void clear() {
        FACTORIES.clear();
    }
}
