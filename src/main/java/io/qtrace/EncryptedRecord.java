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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.qtrace.chain.CertificateV12;
import io.qtrace.chain.DidKey;
import io.qtrace.chain.Hashing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * An encrypted record received from qtrace.ca, opened on this workstation (docs/architecture/encrypt.md,
 * lot E3), in memory. Whoever stores it can encrypt anything for its author (the keys are public), so
 * nothing is taken from it before the certificate vouches for it: the certificate is the one asked for
 * and its signature holds; the encrypted session is the one it signs, byte for byte; the clear session
 * is the one it describes; the steps of the .qtrace, which no certificate signs, are the signed ones.
 */
public final class EncryptedRecord {

    /** A file of the record: its manifest entry, the opaque name it is stored under, and what it is called. */
    public record SideFile(String ref, String storedName, String name) {}

    private final JsonObject cert;
    private final JsonObject session;
    private final String qtrace;
    private final String signer;

    private EncryptedRecord(JsonObject cert, JsonObject session, String qtrace, String signer) {
        this.cert = cert;
        this.session = session;
        this.qtrace = qtrace;
        this.signer = signer;
    }

    /**
     * @param certId        the record asked for
     * @param qtcert        its certificate, as stored
     * @param sealedSession its encrypted session, as stored
     * @param sealedQtrace  its encrypted .qtrace, as stored
     * @throws IOException with the sentence to show: a key that does not open it, or content the certificate does not vouch for
     */
    public static EncryptedRecord open(String certId, byte[] qtcert, byte[] sealedSession, byte[] sealedQtrace,
                                       RecordOpening opening) throws IOException {
        JsonObject cert = object(qtcert);
        CertificateV12.Check proof = CertificateV12.check(cert, qtcert);
        if (!proof.valid()) throw altered("its certificate: " + proof.reason());
        JsonObject signed = cert.getAsJsonObject("signed");
        if (certId == null || !certId.equals(text(signed, "certificate_id"))) throw altered("its certificate is another record's");
        if (!SealedRecord.isEncrypted(cert)) throw altered("its certificate does not sign an encrypted session");

        CertificateV12.ContentCheck stored = CertificateV12.checkContent(cert, sealedSession, Map.of());
        if (!stored.checked().contains("session")) throw altered(first(stored, "its session is missing"));
        byte[] clear = opening.open(sealedSession);
        CertificateV12.ContentCheck content = CertificateV12.checkWorkingCopy(cert, clear);
        if (content.qtsession() == null) throw altered(first(content, "its session does not read"));
        JsonObject session = content.qtsession();

        byte[] qtrace = opening.open(sealedQtrace);
        sameSteps(session.getAsJsonObject("session"), object(qtrace));
        String signer = Base64.getUrlEncoder().withoutPadding().encodeToString(DidKey.toSpkiDer(text(signed.getAsJsonObject("validator"), "did")));
        return new EncryptedRecord(cert, session, new String(qtrace, StandardCharsets.UTF_8), signer);
    }

    /** The .qtrace, in clear. */
    public String qtrace() { return qtrace; }

    /** The Ed25519 public key that signed the certificate (SPKI, base64url). */
    public String signer() { return signer; }

    /** The files of one role ({@code classifier}, {@code object-classifier}…), in the manifest's order. */
    public List<SideFile> files(String role) {
        List<SideFile> out = new ArrayList<>();
        for (JsonElement el : cert.getAsJsonObject("signed").getAsJsonArray("files")) {
            String ref = text(el.getAsJsonObject(), "ref");
            if (!role.equals(text(el.getAsJsonObject(), "role"))) continue;
            String stored = text(session.getAsJsonObject("file_names"), ref);
            JsonObject plain = plain(ref);
            if (stored != null && plain != null) out.add(new SideFile(ref, stored, text(plain, "name")));
        }
        return out;
    }

    /** {@code cipher}, the stored bytes of {@code file}, opened: checked against the certificate, then against the sealed session. */
    public byte[] open(SideFile file, byte[] cipher, RecordOpening opening) throws IOException {
        CertificateV12.ContentCheck stored = CertificateV12.checkContent(cert, null, Map.of(file.ref(), cipher));
        if (!stored.checked().contains(file.ref())) throw altered(first(stored, file.ref() + " is not in the certificate"));
        byte[] clear = opening.open(cipher);
        if (!Hashing.sha256Hex(clear).equals(text(plain(file.ref()), "sha256Plain")))
            throw altered(file.name() + " is not the file the session names");
        return clear;
    }

    private JsonObject plain(String ref) {
        JsonElement all = session.get("plain_files");
        JsonElement one = all != null && all.isJsonObject() ? all.getAsJsonObject().get(ref) : null;
        return one != null && one.isJsonObject() && text(one.getAsJsonObject(), "name") != null ? one.getAsJsonObject() : null;
    }

    /** The certified session of the .qtrace has the very steps the certificate signs (as a Merkle root). */
    private static void sameSteps(JsonObject sealed, JsonObject qtrace) throws IOException {
        String id = text(sealed, "session_id");
        JsonElement sessions = qtrace == null ? null : qtrace.get("sessions");
        if (id != null && sessions != null && sessions.isJsonArray())
            for (JsonElement s : sessions.getAsJsonArray())
                if (s.isJsonObject() && id.equals(text(s.getAsJsonObject(), "session_id"))) {
                    if (CertificateV12.merkleRoot(steps(s.getAsJsonObject())).equals(CertificateV12.merkleRoot(steps(sealed)))) return;
                    throw altered("the steps of its .qtrace are not the signed ones");
                }
        throw altered("its .qtrace does not hold the certified session");
    }

    private static JsonArray steps(JsonObject session) {
        JsonElement s = session.get("steps");
        return s != null && s.isJsonArray() ? s.getAsJsonArray() : new JsonArray();
    }

    private static String first(CertificateV12.ContentCheck c, String otherwise) {
        return c.problems().isEmpty() ? otherwise : c.problems().get(0).message();
    }

    private static IOException altered(String why) {
        return new IOException(QTraceI18n.f("record.encrypted.altered", why));
    }

    private static JsonObject object(byte[] json) {
        try {
            JsonElement e = json == null ? null : JsonParser.parseString(new String(json, StandardCharsets.UTF_8));
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String text(JsonObject o, String k) {
        JsonElement e = o == null ? null : o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
}
