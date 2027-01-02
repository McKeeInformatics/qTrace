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

import java.util.concurrent.CompletionStage;

/**
 * The encryption a module brings (the Encrypt module, registered through {@link PayloadCiphers}).
 * The choice is made at the stamp: Validate &amp; Stamp shows an Encrypt box when a cipher is
 * there, checked as {@link #encryptByDefault} says; a record stamped with it is sealed on this
 * workstation ({@link RecordEncryption}) and only its ciphertext ever leaves it.
 * An encrypted record is read back with {@link #opening} ({@link EncryptedRecord}).
 */
public interface PayloadCipher {

    /** This workstation can encrypt now: Encrypt is set up here (its device key exists). */
    boolean ready();

    /** Why it cannot ({@link #ready} false): the sentence shown under the greyed-out box. Null when ready. */
    String notReadyReason();

    /** Whether the Encrypt box of Validate &amp; Stamp starts checked (Settings &gt; Encrypt). */
    boolean encryptByDefault();

    /** Changes it: the padlock beside the panel's Play / Pause. A module that predates it keeps its Settings page. */
    default void setEncryptByDefault(boolean encrypt) throws java.io.IOException { throw new java.io.IOException(QTraceI18n.t("encrypt.badge.oldModule")); }

    /**
     * Prepares the sealing of one record: the author's key log fetched and verified, its recipients
     * fixed, this device's key unlocked. Called on the FX thread when the validator clicks Stamp
     * with the box checked; must not block it (prompts for a passphrase are its own). Completes
     * exceptionally, with the sentence to show, when the record cannot be encrypted: the stamp then
     * waits, nothing is written, and nothing is ever stamped in clear instead.
     */
    CompletionStage<RecordSealing> prepare(javafx.stage.Window owner);

    /**
     * This device's key, unlocked to open one record. Never called on the FX thread: it may wait for the
     * module's own passphrase prompt. Throws, with the sentence to show, when this workstation has no key.
     * A module that predates it says it must be updated.
     */
    default RecordOpening opening() throws java.io.IOException { throw new EncryptedRecordException("record.encrypted.oldModule"); }

    /**
     * The same for a record that may be someone else's, shared with this reader (encrypt.md, lot E4).
     *
     * @param certId    the record
     * @param linkToken the token of the share link it is opened through, or null
     * @param linkKey   the key written in that link (after {@code #k=}), or null
     */
    default RecordOpening opening(String certId, String linkToken, String linkKey) throws java.io.IOException {
        if (linkKey != null) throw new EncryptedRecordException("record.encrypted.oldModule");
        return opening();
    }
}
