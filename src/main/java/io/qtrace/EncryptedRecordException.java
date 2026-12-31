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

import java.io.IOException;

/**
 * A reader met an encrypted record (age v1) it cannot open: without the Encrypt module, with one too
 * old to read records, or given an encrypted file on its own. Its message is the sentence to show.
 */
public class EncryptedRecordException extends IOException {

    public EncryptedRecordException() {
        super(QTraceI18n.t(PayloadCiphers.entitled() == null ? "record.encrypted.noModule" : "record.encrypted.fileAlone"));
    }

    /** @param key the sentence, in Core's texts */
    EncryptedRecordException(String key) { super(QTraceI18n.t(key)); }
}
