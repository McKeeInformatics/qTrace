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

package io.qtrace;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One file of a record, as the stamp hands it to the certificate
 * ({@link QTracePlugin#buildCertificate(ValidationStamp, com.google.gson.JsonObject, com.google.gson.JsonObject, Path, List, List)}):
 * a v1.2 certificate signs an entry of its manifest for each one (docs/architecture/certificate-v1.2.md 5.3).
 * The sealed session ({@code role session}) is written by the certificate itself, so it is never one of these.
 *
 * <p>{@code name} is the bare name the record's workspace and exit bundle store the file under
 * (written in the sealed session's {@code file_names}); the bytes are those of {@code path}, or
 * {@code bytes} for what lives in memory (classifiers, imported files).
 *
 * <p>{@code encoding}: {@link #IDENTITY} (stored as it is) or {@link #AGE_V1} (stored encrypted in the
 * age format, by the Encrypt module): the bytes are then the stored, encrypted ones, and the
 * certificate publishes only their hash and size (decision Q6, spec 5.3.1).
 */
public record RecordFile(String role, String name, String contentType, String encoding, Path path, byte[] bytes) {

    public static final String IDENTITY = "identity";
    public static final String AGE_V1 = "age-v1";

    /** The roles a certificate's manifest gives the files of a record, in the order it lists them. */
    public static final List<String> ROLES = List.of("thumbnail", "geojson", "classifier", "object-classifier", "import");

    public RecordFile {
        if (!ROLES.contains(role)) throw new IllegalArgumentException("not a role of a record's file: " + role);
        if (!Set.of(IDENTITY, AGE_V1).contains(encoding)) throw new IllegalArgumentException("unknown encoding: " + encoding);
        if ((path == null) == (bytes == null)) throw new IllegalArgumentException("a file is either on disk or in memory");
        if (name == null || name.isBlank() || contentType == null || contentType.isBlank())
            throw new IllegalArgumentException("a file has a name and a content type");
    }

    public static RecordFile file(String role, String name, String contentType, Path path) {
        return new RecordFile(role, name, contentType, IDENTITY, path, null);
    }

    public static RecordFile bytes(String role, String name, String contentType, byte[] bytes) {
        return new RecordFile(role, name, contentType, IDENTITY, null, bytes);
    }

    /** The bytes as stored, read now. */
    public byte[] read() throws IOException {
        return bytes != null ? bytes : Files.readAllBytes(path);
    }

    /**
     * The files of a record, in the order and under the names the Upload module sends them
     * (qtrace-upload {@code UploadManifest}): thumbnail, annotations, classifiers, object classifier
     * files ({@link ObjectClassifierFiles#forPush}), imported files with their attachments. Two classifiers (or imported files) of one name are one file in the
     * workspace: the last one is kept, so it is the one listed.
     */
    public static List<RecordFile> of(Path thumbnail, Path geojson, Collection<ClassifierRecord> classifiers,
                                      Collection<ObjectClassifierFiles.PushFile> objectClassifiers,
                                      Collection<ImportedObjectFileRecord> importedFiles) {
        List<RecordFile> out = new ArrayList<>();
        if (thumbnail != null) out.add(file("thumbnail", "thumbnail.jpg", "image/jpeg", thumbnail));
        if (geojson != null) out.add(file("geojson", "annotations.geojson", "application/geo+json", geojson));
        Map<String, byte[]> clf = new LinkedHashMap<>();
        for (ClassifierRecord c : classifiers) {
            clf.remove(c.name + ".json");
            clf.put(c.name + ".json", c.jsonContent.getBytes(StandardCharsets.UTF_8));
        }
        clf.forEach((name, b) -> out.add(bytes("classifier", name, "application/json", b)));
        for (ObjectClassifierFiles.PushFile o : objectClassifiers)
            out.add(file("object-classifier", o.fileName(), "application/json", o.file()));
        Map<String, byte[]> imp = new LinkedHashMap<>();
        for (ImportedObjectFileRecord r : importedFiles)
            for (ImportedObjectFileRecord.Companion c : r.companions()) {
                imp.remove(c.filename());
                imp.put(c.filename(), c.content());
            }
        imp.forEach((name, b) -> out.add(bytes("import", name, "application/octet-stream", b)));
        return out;
    }
}
