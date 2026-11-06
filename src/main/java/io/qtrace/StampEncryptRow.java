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

/**
 * The Encrypt row of Validate &amp; Stamp, decided from what is installed (docs/architecture/encrypt.md,
 * lot E2): shown only with the Encrypt module and a certificate to come; usable only with a
 * Compliance that seals records and a workstation where Encrypt is set up; checked as
 * Settings &gt; Encrypt says. Pure: unit-tested.
 *
 * @param hint the line under the box: what encrypting means, or why the box is greyed out
 */
record StampEncryptRow(boolean shown, boolean enabled, boolean selected, String hint) {

    static final StampEncryptRow NONE = new StampEncryptRow(false, false, false, null);

    /** @param certifier the entitled Compliance, null when this stamp produces no certificate */
    static StampEncryptRow of(PayloadCipher cipher, QTracePlugin certifier) {
        if (cipher == null || certifier == null) return NONE;
        if (!certifier.sealsRecords()) return new StampEncryptRow(true, false, false, QTraceI18n.t("stamp.encrypt.oldCompliance"));
        boolean ready;
        String reason;
        try {
            ready = cipher.ready();
            reason = ready ? null : cipher.notReadyReason();
        } catch (RuntimeException | LinkageError e) {
            ready = false;
            reason = e.getMessage();
        }
        if (!ready) return new StampEncryptRow(true, false, false, reason != null ? reason : QTraceI18n.t("stamp.encrypt.hint"));
        boolean byDefault;
        try {
            byDefault = cipher.encryptByDefault();
        } catch (RuntimeException | LinkageError e) {
            byDefault = false;
        }
        return new StampEncryptRow(true, true, byDefault, QTraceI18n.t("stamp.encrypt.hint"));
    }
}
