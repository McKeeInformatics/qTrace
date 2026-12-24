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

package io.qtrace.versiongraph;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * The picture a stamp left of the image: the viewer as the validator saw it, annotations included.
 * A session names it in {@code external_files} (type {@code thumbnail}) with its SHA-256; the file
 * stands beside the .qtrace. Until Core 1.2.22 every stamp of an image wrote the same file: an
 * earlier session then names a file that holds a later stamp's picture. So a picture is only ever
 * given when its bytes are the ones the session recorded.
 */
record StampPicture(String fileName, String sha256) {

    /** The picture {@code session} names, or null: a stamp made in a batch leaves none. */
    static StampPicture of(JsonObject session) {
        if (session == null || !session.has("external_files") || !session.get("external_files").isJsonArray()) return null;
        StampPicture last = null;
        for (JsonElement e : session.getAsJsonArray("external_files")) {
            if (!e.isJsonObject() || !"thumbnail".equals(text(e.getAsJsonObject(), "type"))) continue;
            String name = text(e.getAsJsonObject(), "filename"), sha = text(e.getAsJsonObject(), "sha256");
            // A bare file name only: never a path out of the record's folder.
            if (name.isBlank() || sha.isBlank() || name.equals("..") || name.contains("/") || name.contains("\\")) continue;
            last = new StampPicture(name, sha);
        }
        return last;
    }

    /** Its bytes, read beside {@code qtraceFile}; null when the file is gone or is not the recorded one. Reads the disk: off the FX thread. */
    byte[] read(File qtraceFile) {
        if (qtraceFile == null) return null;
        File file = new File(qtraceFile.getAbsoluteFile().getParentFile(), fileName);
        if (!file.isFile()) return null;
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            String is = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return is.equalsIgnoreCase(sha256) ? bytes : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** The centred part {x, y, width, height} of a {@code w × h} picture that fills a {@code toW × toH} frame undistorted. */
    static double[] cover(double w, double h, double toW, double toH) {
        double scale = Math.max(toW / w, toH / h);
        double cw = toW / scale, ch = toH / scale;
        return new double[] { (w - cw) / 2, (h - ch) / 2, cw, ch };
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }
}
