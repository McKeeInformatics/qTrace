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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Where an encrypted record lies on the workstation, and how to tell one (docs/architecture/encrypt.md,
 * lot E2). A record stamped with Encrypt keeps, next to its certificate:
 * <pre>
 *   certs/&lt;certId&gt;.qtcert              the public proof: signs the hash of each ciphertext (encoding age-v1)
 *   certs/&lt;certId&gt;.qtsession           the sealed session in clear: the working copy QuPath reads
 *   certs/&lt;certId&gt;.sealed/             the record as it leaves the workstation, ciphertext only (age v1):
 *       session.age                     the sealed session, the bytes the certificate signs
 *       thumbnail.age, annotations.age, classifier-&lt;n&gt;.age, object-classifier-&lt;n&gt;.age, import-&lt;n&gt;.age
 *       record.qtrace.age               the .qtrace as it was at the stamp (not signed: it changes after)
 * </pre>
 * The names are opaque: what a file is called is inside the encrypted session ({@code file_names},
 * {@code plain_files}). The images of the earlier stamps are not in it: each belongs to its own stamp,
 * and is never sent with an encrypted record. The files the user works with (the .qtrace, thumbnail, GeoJSON, classifiers)
 * stay as they were, in clear, where they always were.
 */
public final class SealedRecord {

    /** The first line of every age v1 file. */
    public static final String AGE_HEADER = "age-encryption.org/v1\n";
    public static final String SESSION = "session.age";
    public static final String QTRACE = "record.qtrace.age";

    private SealedRecord() {}

    /** {@code <certs>/<certId>.sealed}, the folder of the encrypted record of {@code qtcert}. */
    public static Path dirOf(Path qtcert) {
        String name = qtcert.getFileName().toString();
        String id = name.endsWith(".qtcert") ? name.substring(0, name.length() - ".qtcert".length()) : name;
        return qtcert.resolveSibling(id + ".sealed");
    }

    public static Path sessionOf(Path qtcert) { return dirOf(qtcert).resolve(SESSION); }

    public static Path qtraceOf(Path qtcert) { return dirOf(qtcert).resolve(QTRACE); }

    /**
     * The opaque name a file of the record is stored under: by its role and its rank among the
     * files of that role (from 1), never by what it is called. The certificate's manifest already
     * says as much publicly (its refs), so nothing more is told.
     */
    public static String storedName(String role, int rank) {
        return switch (role) {
            case "thumbnail" -> "thumbnail.age";
            case "geojson" -> "annotations.age";
            case "classifier", "object-classifier", "import" -> {
                if (rank < 1) throw new IllegalArgumentException("a rank starts at 1");
                yield role + "-" + rank + ".age";
            }
            default -> throw new IllegalArgumentException("not a role of a record's file: " + role);
        };
    }

    /** Whether {@code bytes} start as an age v1 file does. */
    public static boolean isAge(byte[] bytes) {
        byte[] h = AGE_HEADER.getBytes(StandardCharsets.US_ASCII);
        return bytes != null && bytes.length >= h.length && Arrays.equals(Arrays.copyOf(bytes, h.length), h);
    }

    /** Whether the file at {@code path} is an age v1 file (reads its first line only). */
    public static boolean isAge(Path path) {
        if (path == null || !Files.isRegularFile(path)) return false;
        try (InputStream in = Files.newInputStream(path)) {
            return isAge(in.readNBytes(AGE_HEADER.length()));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * A reader that meets an encrypted record stops here, with the sentence to show, instead of
     * failing on bytes it cannot parse.
     */
    public static void refuseIfEncrypted(byte[] bytes) throws EncryptedRecordException {
        if (isAge(bytes)) throw new EncryptedRecordException();
    }

    /** Whether the certificate at {@code qtcert} is that of an encrypted record (its session stored age-v1). */
    public static boolean isEncrypted(Path qtcert) {
        if (qtcert == null || !Files.isRegularFile(qtcert)) return false;
        try {
            return isEncrypted(JsonParser.parseString(Files.readString(qtcert, StandardCharsets.UTF_8)).getAsJsonObject());
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /** Whether a 1.2 certificate signs its session stored encrypted (encoding age-v1). */
    public static boolean isEncrypted(JsonObject cert) {
        try {
            JsonObject signed = cert.getAsJsonObject("signed");
            if (signed == null || !signed.has("files") || !signed.get("files").isJsonArray()) return false;
            for (JsonElement e : signed.getAsJsonArray("files")) {
                JsonObject f = e.getAsJsonObject();
                if ("session".equals(str(f, "role"))) return RecordFile.AGE_V1.equals(str(f, "encoding"));
            }
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Whether a .qtrace names, in any of its sessions, the certificate of an encrypted record
     * ({@code external_files} of type {@code cert}): its content is then meant to stay on the
     * workstations of its author, and nothing that sends content to qtrace.ca (the activity
     * report) is offered for it.
     */
    public static boolean namesEncryptedRecord(JsonObject qtraceRoot) {
        try {
            if (qtraceRoot == null || !qtraceRoot.has("sessions") || !qtraceRoot.get("sessions").isJsonArray()) return false;
            for (JsonElement s : qtraceRoot.getAsJsonArray("sessions")) {
                if (!s.isJsonObject() || !s.getAsJsonObject().has("external_files")) continue;
                JsonElement files = s.getAsJsonObject().get("external_files");
                if (!files.isJsonArray()) continue;
                for (JsonElement f : files.getAsJsonArray()) {
                    if (!f.isJsonObject() || !"cert".equals(str(f.getAsJsonObject(), "type"))) continue;
                    String path = str(f.getAsJsonObject(), "path");
                    if (path != null && isEncrypted(Path.of(path))) return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
}
