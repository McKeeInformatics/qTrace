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
 * What opens an encrypted record on this workstation: this device's key, unlocked by the Encrypt
 * module ({@link PayloadCipher#opening}). Used for one record, then dropped: Core never keeps it.
 */
public interface RecordOpening {

    /** The clear bytes of an age v1 file; throws, with the sentence to show, when this device's key does not open it. */
    byte[] open(byte[] cipher) throws IOException;

    /**
     * Whether {@code publicKey} (Ed25519, SPKI, base64url) is the reader's own identity key. age does not
     * say who encrypted a file, so the certificate's signature does: a record signed by another key is told.
     */
    boolean isOwnIdentity(String publicKey);
}
