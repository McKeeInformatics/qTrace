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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The encryption a module brings ({@link PayloadCipher}). The module registers it when it is
 * installed; Validate &amp; Stamp then offers to encrypt the record. With no module registered
 * nothing is ever encrypted, and Core behaves as it always did.
 */
public final class PayloadCiphers {

    private static final Map<String, PayloadCipher> CIPHERS = new LinkedHashMap<>();
    private static final Map<Object, Runnable> LISTENERS = new ConcurrentHashMap<>();

    private PayloadCiphers() {}

    /** @param module the registering module's Qtrace-Module name, e.g. "encrypt" - one each */
    public static void register(String module, PayloadCipher cipher) {
        if (module == null || cipher == null) return;
        synchronized (CIPHERS) {
            CIPHERS.remove(module);
            CIPHERS.put(module, cipher);
        }
        for (Runnable l : LISTENERS.values()) l.run();
    }

    /** The first registered cipher of a module this workstation is served; null when there is none. */
    public static PayloadCipher entitled() {
        synchronized (CIPHERS) {
            for (Map.Entry<String, PayloadCipher> e : CIPHERS.entrySet())
                if (ModuleEntitlements.isEntitled(e.getKey())) return e.getValue();
        }
        return null;
    }

    /**
     * Called (on the registering thread) each time a module registers - it can load after the
     * panel was drawn. One listener per {@code owner}: registering again replaces it.
     */
    public static void onChange(Object owner, Runnable listener) {
        LISTENERS.put(owner, listener);
    }

    /** What the padlock of the panels shows has changed: Encrypt turned on here, or its default changed. */
    public static void changed() {
        for (Runnable l : LISTENERS.values()) l.run();
    }

    static void clear() {
        synchronized (CIPHERS) { CIPHERS.clear(); }
        LISTENERS.clear();
    }
}
