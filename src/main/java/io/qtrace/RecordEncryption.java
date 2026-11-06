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

import io.qtrace.chain.Hashing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * The encryption of one record at the stamp (docs/architecture/encrypt.md, lot E2): every file the
 * certificate signs is sealed on this workstation before the certificate is built, so the
 * certificate signs the hash of the ciphertext ({@link RecordFile#AGE_V1}, decision Q7), and only
 * ciphertext ever leaves. Made by Core when the validator stamps with Encrypt checked, handed to
 * Compliance with the record's files ({@link QTracePlugin#buildCertificate(ValidationStamp,
 * com.google.gson.JsonObject, com.google.gson.JsonObject, Path, List, List, RecordEncryption)}),
 * which seals the session with it and writes the sealed record beside the certificate.
 *
 * <p>Not thread-safe: one stamp, on one thread.
 */
public final class RecordEncryption {

    /** What a sealed file is in clear: its real name, SHA-256 and size. Kept only inside the encrypted session. */
    public record Plain(String name, String sha256, long size) {}

    private final RecordSealing sealing;
    private final Map<String, Plain> plain = new LinkedHashMap<>();
    private final Map<String, byte[]> sealed = new LinkedHashMap<>();

    public RecordEncryption(RecordSealing sealing) {
        if (sealing == null) throw new IllegalArgumentException("no sealing");
        this.sealing = sealing;
    }

    /** How many keys open the record. */
    public int recipients() { return sealing.recipients(); }

    /**
     * The record's files sealed, in their order: each under its opaque name
     * ({@link SealedRecord#storedName}), its bytes the ciphertext, its encoding age-v1.
     */
    public List<RecordFile> seal(List<RecordFile> files) throws IOException {
        List<RecordFile> out = new ArrayList<>();
        Map<String, Integer> ranks = new HashMap<>();
        for (RecordFile f : files) {
            if (!RecordFile.IDENTITY.equals(f.encoding())) throw new IllegalArgumentException(f.name() + " is already sealed");
            String name = SealedRecord.storedName(f.role(), ranks.merge(f.role(), 1, Integer::sum));
            if (sealed.containsKey(name)) throw new IllegalArgumentException("two files for " + name);
            byte[] clear = f.read();
            byte[] cipher = checked(sealing.seal(clear));
            plain.put(name, new Plain(f.name(), Hashing.sha256Hex(clear), clear.length));
            sealed.put(name, cipher);
            out.add(new RecordFile(f.role(), name, f.contentType(), RecordFile.AGE_V1, null, cipher));
        }
        return out;
    }

    /** The sealed session: its ciphertext, kept to be written as {@link SealedRecord#SESSION}. */
    public byte[] sealSession(byte[] qtsession) throws IOException {
        byte[] cipher = checked(sealing.seal(qtsession));
        sealed.put(SealedRecord.SESSION, cipher);
        return cipher;
    }

    /** What the sealed file {@code storedName} is in clear; null for a name this record did not seal. */
    public Plain plainOf(String storedName) {
        return plain.get(storedName);
    }

    /**
     * Writes the sealed record next to {@code qtcert} ({@link SealedRecord#dirOf}), whole or not at
     * all: built in a temporary folder beside it, then moved into place. Called by Compliance before
     * it writes the certificate, so that a certificate is never there without its sealed record.
     */
    public void writeBeside(Path qtcert) throws IOException {
        if (!sealed.containsKey(SealedRecord.SESSION)) throw new IllegalStateException("the session is not sealed");
        Path dir = SealedRecord.dirOf(qtcert);
        if (Files.exists(dir)) throw new IOException(dir.getFileName() + " already exists");
        Files.createDirectories(dir.getParent());
        Path tmp = Files.createTempDirectory(dir.getParent(), dir.getFileName() + ".");
        try {
            for (Map.Entry<String, byte[]> e : sealed.entrySet()) Files.write(tmp.resolve(e.getKey()), e.getValue());
            Files.move(tmp, dir, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            if (Files.exists(tmp)) deleteTree(tmp);
        }
    }

    /**
     * The .qtrace as the stamp left it (its certificate named in it), sealed as
     * {@link SealedRecord#QTRACE}: what Upload sends in its place. Written beside, then moved into place.
     */
    public void sealQtrace(Path qtcert, Path qtrace) throws IOException {
        Path dir = SealedRecord.dirOf(qtcert);
        if (!Files.isDirectory(dir)) throw new IOException("no sealed record beside " + qtcert.getFileName());
        byte[] cipher = checked(sealing.seal(Files.readAllBytes(qtrace)));
        Path target = dir.resolve(SealedRecord.QTRACE);
        Path tmp = Files.createTempFile(dir, SealedRecord.QTRACE, ".tmp");
        try {
            Files.write(tmp, cipher);
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /** A sealing that would hand back anything but an age file is a bug: nothing is written with it. */
    private static byte[] checked(byte[] cipher) throws IOException {
        if (!SealedRecord.isAge(cipher)) throw new IOException("the sealing did not give an age file");
        return cipher;
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }
}
