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

import com.google.gson.JsonObject;
import qupath.lib.gui.QuPathGUI;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Service interface implemented by the Compliance module.
 * Discovered at runtime via ServiceLoader — if no Compliance JAR is present,
 * QTracePluginManager.get() returns null and premium features are silently absent.
 *
 * Compliance features: cryptographic certification (Ed25519 + OpenTimestamps),
 * contributor identity verification, blockchain anchoring (planned v0.7.0).
 * All methods are default no-ops for forward compatibility.
 */
public interface QTracePlugin {
    default void certifyStamp(ValidationStamp stamp, QuPathGUI qupath) {}
    default void verifyContributor(String contributorId, QuPathGUI qupath) {}
    /** Returns the Compliance plugin version string, e.g. "1.0.2". */
    default String getPluginVersion() { return null; }

    /**
     * Verifies the RS256 signature of a .qtlicense JWT and decodes it.
     * Returns the decoded {@link LicenseInfo}, or null if the token is malformed
     * or its signature is invalid. Expiry is NOT checked here — callers must test
     * {@link LicenseInfo#expired()} themselves (as {@code QTraceLicenseGate} does)
     * so an expired license can be reported distinctly from a corrupted one.
     */
    default LicenseInfo validateLicense(String token) { return null; }

    /**
     * Returns the LicenseInfo for the currently loaded license, or null if none/invalid.
     * Used by the panel to display the license holder's name.
     */
    default LicenseInfo getActiveLicenseInfo() { return null; }

    /**
     * Returns true if the loaded .qtlicense contains an encrypted signing key.
     */
    default boolean hasEncryptedSigningKey() { return false; }

    /**
     * Shows a passphrase dialog, decrypts the signing key, and stores it in-memory for this session.
     */
    default void promptPassphraseAndDecrypt(javafx.stage.Stage owner) {}

    /**
     * Returns the decrypted ED25519 private key (base64url PKCS8-DER), or null if not yet decrypted.
     */
    default String getDecryptedSigningKey() { return null; }

    /**
     * Builds a .qtcert certificate and appends to chain.jsonl.
     * Returns the path to the written .qtcert, or null if not supported / no key available.
     * The hook of a Compliance that predates {@link #buildCertificate(ValidationStamp, JsonObject,
     * JsonObject, Path, List, List)} (1.1 certificates, Compliance 1.2.7 and before): Core no longer
     * calls it directly.
     */
    default Path buildCertificate(ValidationStamp stamp, JsonObject sessionPayload,
                                   JsonObject imageRoot, Path exportDir) { return null; }

    /**
     * The hook of a Compliance released with Core 1.2.12 (SEC-5.6): the stamp and the proofs modules
     * joined to it in the dialog ({@link StampEvidence}, e.g. the security module's second-factor
     * attestation), without the record's files. A Compliance that predates them does not override
     * this one: the stamp is certified without them. Core no longer calls it directly.
     */
    default Path buildCertificate(ValidationStamp stamp, JsonObject sessionPayload,
                                   JsonObject imageRoot, Path exportDir,
                                   List<StampEvidence> evidence) {
        return buildCertificate(stamp, sessionPayload, imageRoot, exportDir);
    }

    /**
     * Builds the stamp's certificate, the hook Core calls. A 1.2 certificate signs a manifest of
     * the record's files (docs/architecture/certificate-v1.2.md 5.3), so the stamp hands them over,
     * in the order and under the names the Upload module sends them ({@link RecordFile#of}), and
     * the proofs modules joined to the stamp ({@link StampEvidence}): the second-factor attestation
     * is signed with it (5.2, decision D7). Its sealed session ({@code <certId>.qtsession}) is
     * written next to it. Returns the path to the written .qtcert, or null if not supported / no
     * key available. A Compliance that only knows an older hook gets the evidence one (which falls
     * back on the four-argument one), without the files.
     *
     * @param files    the record's files, never null (empty when there are none)
     * @param evidence the proofs joined to this stamp, never null (empty when there are none)
     */
    default Path buildCertificate(ValidationStamp stamp, JsonObject sessionPayload,
                                  JsonObject imageRoot, Path exportDir,
                                  List<RecordFile> files, List<StampEvidence> evidence) {
        return buildCertificate(stamp, sessionPayload, imageRoot, exportDir, evidence);
    }

    /**
     * Whether this Compliance seals an encrypted record ({@link #buildCertificate(ValidationStamp,
     * JsonObject, JsonObject, Path, List, List, RecordEncryption)}). Validate &amp; Stamp offers to
     * encrypt only with one that does: an older one would sign its session in clear.
     */
    default boolean sealsRecords() { return false; }

    /**
     * The certificate of an encrypted record (docs/architecture/encrypt.md, lot E2): {@code files}
     * are already sealed ({@link RecordEncryption#seal}, encoding age-v1, opaque names); the
     * certificate seals its session with {@code encryption} ({@link RecordEncryption#sealSession}),
     * signs the hash of every ciphertext, keeps the real names and plain hashes inside the encrypted
     * session, and writes the sealed record beside it ({@link RecordEncryption#writeBeside}) before
     * the certificate itself. {@code encryption} null: the record is not encrypted, as with the
     * six-argument hook.
     *
     * <p>A Compliance that does not seal ({@link #sealsRecords} false) refuses an encrypted record:
     * a record the validator asked to encrypt is never certified in clear.
     */
    default Path buildCertificate(ValidationStamp stamp, JsonObject sessionPayload,
                                  JsonObject imageRoot, Path exportDir,
                                  List<RecordFile> files, List<StampEvidence> evidence,
                                  RecordEncryption encryption) {
        if (encryption != null)
            throw new UnsupportedOperationException("this Compliance module cannot certify an encrypted record");
        return buildCertificate(stamp, sessionPayload, imageRoot, exportDir, files, evidence);
    }

    /**
     * The meaning of the signature the certificate will carry (21 CFR 11.50), shown beside the
     * stamp dialog's attestation box: the text the validator agrees to is the one signed.
     */
    default String certificateSigningMeaning() { return ValidationStamp.SIGNING_MEANING; }

    /**
     * Builds the compact digest that would be sent to the report endpoint, as a
     * pretty-printed JSON string. Split from {@link #sendReportDigest} so the Core
     * can show the user exactly what leaves their machine (audit/transparency)
     * before anything is transmitted. Returns null on failure / not supported.
     */
    default String buildReportDigest(Path qtraceFile) { return null; }

    /**
     * POSTs a previously-built digest to the qtrace.ca portal, which calls an LLM
     * and returns a Markdown activity report written in the given language code.
     * Auth: reads the .qtlicense JWT from QTraceConfig and sends it as a bearer
     * token. Returns a CompletableFuture resolving to the Markdown report, or null
     * on failure / not supported.
     */
    default CompletableFuture<String> sendReportDigest(String digestJson, String lang) {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Renders the Markdown activity report as a PDF via the qtrace.ca portal.
     * Returns a CompletableFuture resolving to the raw PDF bytes, or null on
     * failure / not supported.
     */
    default CompletableFuture<byte[]> exportReportPdf(String markdown) {
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Fetches the validator's Digital Identity snapshot (ED25519 key, Polygon anchor
     * status, public badge state) from the qtrace.ca portal. Auth: reads the .qtlicense
     * JWT from QTraceConfig and sends it as a bearer token. Returns a CompletableFuture
     * resolving to null on failure / not supported / no license.
     */
    default CompletableFuture<IdentityInfo> fetchIdentity() {
        return CompletableFuture.completedFuture(null);
    }
}
