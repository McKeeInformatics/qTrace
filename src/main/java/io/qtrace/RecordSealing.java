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
 * What seals the files of one record at the stamp: age v1 (C2SP age specification) for the
 * author's recipients, as the Encrypt module's verified key log names them. Prepared by
 * {@link PayloadCipher#prepare} before anything is written; never a key that is not in that log.
 */
public interface RecordSealing {

    /**
     * {@code plain} encrypted (an age v1 file), already checked to open again on this workstation.
     * Throws rather than return anything that would not.
     */
    byte[] seal(byte[] plain) throws IOException;

    /** How many keys open what it seals (the author's trusted devices and recovery key): for the activity log. */
    int recipients();
}
