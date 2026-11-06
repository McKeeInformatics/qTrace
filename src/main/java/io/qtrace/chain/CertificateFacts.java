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

package io.qtrace.chain;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

/**
 * What QuPath reads in a stamp's certificate besides checking it ({@link CertificateCheck}): the one
 * place that knows where each format keeps it.
 * <ul>
 *   <li>1.0 / 1.1: top-level {@code subject}, {@code issued_at}, {@code case_id}, and the session
 *       embedded in the file (the signed text {@code qtrace_payload_json} in 1.1);</li>
 *   <li>1.2 (docs/architecture/certificate-v1.2.md): {@code signed.subject}, {@code signed.issued_at};
 *       the session and the case live in the sealed session {@code <certId>.qtsession} next to the
 *       certificate, read only once the certificate verifies and the file is the one it signs.</li>
 * </ul>
 * Used by the panel (Upload of an image stamped in an earlier session) and by {@code StampIntegrity}
 * (the reference session of "Trace edited"), so the Dashboard, the cohort map and the Version
 * window read every format the same way.
 */
public final class CertificateFacts {

    private CertificateFacts() {}

    /** The image a certificate is about and when it was signed; either may be null in an old file. */
    public record Summary(String imageSha256, Instant issuedAt) {}

    /** The session a certificate certifies and its case ID (exactly as typed at the stamp). */
    public record Stamped(JsonObject session, String caseId) {}

    /** Null for a public proof or a format this Core does not know. */
    public static Summary summary(JsonObject cert) {
        JsonObject from = switch (CertificateCheck.format(cert)) {
            case V1_0, V1_1 -> cert;
            case V1_2 -> cert.getAsJsonObject("signed");
            default -> null;
        };
        if (from == null) return null;
        String issued = str(from, "issued_at");
        Instant at;
        try {
            at = issued != null ? Instant.parse(issued) : null;
        } catch (RuntimeException e) {
            at = null;
        }
        return new Summary(str(obj(from, "subject"), "image_sha256"), at);
    }

    /**
     * The stamped session of the certificate at {@code certFile}; null when there is none to trust:
     * no readable session, a 1.2 certificate that does not verify, a sealed session missing, not
     * the signed one, or stored encrypted (only a key holder reads it).
     */
    public static Stamped stamped(Path certFile) {
        try {
            if (certFile == null || !Files.isRegularFile(certFile)) return null;
            JsonObject cert = JsonParser.parseString(Files.readString(certFile)).getAsJsonObject();
            return switch (CertificateCheck.format(cert)) {
                case V1_0, V1_1 -> {
                    JsonObject session = embeddedSession(cert);
                    yield session != null ? new Stamped(session, str(cert, "case_id")) : null;
                }
                case V1_2 -> sealed(cert, sealedSessionOf(certFile));
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code <certId>.qtsession} next to {@code <certId>.qtcert}, where a 1.2 stamp writes it. */
    public static Path sealedSessionOf(Path cert) {
        String name = cert.getFileName().toString();
        return name.endsWith(".qtcert")
            ? cert.resolveSibling(name.substring(0, name.length() - ".qtcert".length()) + ".qtsession") : null;
    }

    private static Stamped sealed(JsonObject cert, Path sealed) throws IOException {
        if (sealed == null || !Files.isRegularFile(sealed) || !CertificateV12.check(cert, null).valid()) return null;
        // An encrypted record keeps its sealed session in clear here, its ciphertext in <certId>.sealed/.
        JsonObject q = CertificateV12.checkWorkingCopy(cert, Files.readAllBytes(sealed)).qtsession();
        return q != null ? new Stamped(q.getAsJsonObject("session"), q.get("case_id").getAsString()) : null;
    }

    /**
     * 1.1: the signed text (qtrace_payload_json) - covered by the signature, unlike the readable
     * qtrace_payload copy; 1.0: the readable copy.
     */
    private static JsonObject embeddedSession(JsonObject cert) {
        if (cert.has("qtrace_payload_json") && cert.get("qtrace_payload_json").isJsonPrimitive()) {
            try {
                return JsonParser.parseString(cert.get("qtrace_payload_json").getAsString()).getAsJsonObject();
            } catch (Exception ignored) {}
        }
        return obj(cert, "qtrace_payload");
    }

    private static JsonObject obj(JsonObject o, String key) {
        return o != null && o.has(key) && o.get(key).isJsonObject() ? o.getAsJsonObject(key) : null;
    }

    private static String str(JsonObject o, String key) {
        JsonElement e = o != null ? o.get(key) : null;
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }
}
