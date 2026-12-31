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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.qtrace.StampSigner;

import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A 1.2 certificate (docs/architecture/certificate-v1.2.md): a public proof without content that
 * signs {@code JCS(signed)} ({@link #check}, section 8 A), and its content, the sealed session
 * ({@code .qtsession}) and the files of its manifest ({@link #checkContent}, section 8 B), with
 * the two constructions it relies on: the salted case commitment (section 6.1) and the RFC 6962
 * Merkle root of the steps (section 5.5).
 *
 * <p>Same rules, same verdicts and problem codes as web/lib/qtrace-signature.ts and qtrace-verify
 * (tools/cert-vectors/v1.2); {@link CertificateCheck} routes a 1.2 file here.
 */
public final class CertificateV12 {

    private CertificateV12() {}

    /** {@code signed.format}: what the validator's key signed (domain separation, question Q12). */
    public static final String FORMAT = "qtcert/1.2";
    public static final String CASE_SCHEME = "qtrace-case-commit/1";
    public static final String MERKLE_SCHEME = "rfc6962-sha256-jcs/1";
    public static final String QTSESSION_FORMAT = "qtsession/1";
    /** {@code signed.second_factor.format}, and the format of the attestation's claims (section 5.2.1, decision D7). */
    public static final String SECOND_FACTOR_FORMAT = "qtrace-second-factor/1";
    private static final String SECOND_FACTOR_TYP = "qtrace-second-factor+jwt";
    private static final Pattern COMPACT_JWS = Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");

    /** {@code signed.signing}: the one meaning of a 1.2 signature (21 CFR 11.50, spec 10.1, question Q5),
     *  naming what the certificate identifies: its sealed session, the files it lists, the qpdata. */
    public static final String SIGNING_MEANING = "I, the named validator, attest that the analysis record identified by "
        + "this certificate (its sealed session, the files it lists and the qpdata it names) produces results suitable "
        + "for the stated scope.";
    public static final String SIGNING_MEANING_ID = "qtrace/validation/2";

    private static final BigDecimal SAFE_INTEGER = BigDecimal.valueOf((1L << 53) - 1);
    private static final Pattern HEX64 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern CERT_ID = Pattern.compile("qtc_[0-9A-HJKMNP-TV-Z]{26}");
    private static final Pattern INSTANT = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z");
    private static final Pattern B64URL = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Pattern DID_KEY = Pattern.compile("did:key:z6Mk[1-9A-HJ-NP-Za-km-z]+");
    private static final Map<String, Pattern> ROLE_REF = Map.of(
        "session", Pattern.compile("session"), "thumbnail", Pattern.compile("thumbnail"),
        "geojson", Pattern.compile("geojson"), "classifier", Pattern.compile("classifier/[1-9][0-9]*"),
        "object-classifier", Pattern.compile("object-classifier/[1-9][0-9]*"),
        "import", Pattern.compile("import/[1-9][0-9]*"));
    /** The keys of a manifest entry by encoding: an encrypted file publishes only its stored bytes'
     *  hash and size (decision Q6); its plain hash lives in the encrypted content. */
    private static final Map<String, Set<String>> ENTRY_KEYS = Map.of(
        "identity", Set.of("role", "ref", "contentType", "encoding", "sha256Plain", "sha256Stored", "sizePlain", "sizeStored"),
        "age-v1", Set.of("role", "ref", "contentType", "encoding", "sha256Stored", "sizeStored"));

    /** True when the document says it is a 1.2 certificate (the rule of section 7.1). */
    public static boolean is(JsonObject doc) {
        return doc != null && isString(doc.get("qtcert_version"), "1.2")
            && doc.has("signed") && doc.get("signed").isJsonObject()
            && isString(doc.getAsJsonObject("signed").get("format"), FORMAT);
    }

    // ── The proof (section 8 A) ─────────────────────────────────────────────────────────────

    /**
     * @param canonical the file is exactly JCS(certificate); null when its bytes were not given. A
     *                  reformatted file stays valid; chain.jsonl and the timestamp refer to
     *                  {@code digest}, the SHA-256 of its canonical form.
     */
    public record Check(boolean valid, String reason, Boolean canonical, String digest) {
        static Check invalid(String reason) { return new Check(false, reason, null, null); }
    }

    /** Steps 1 to 6: the structure, then the Ed25519 signature of UTF-8(JCS(signed)). */
    public static Check check(JsonObject doc, byte[] raw) {
        if (!is(doc)) return Check.invalid("not a qtcert/1.2 certificate");
        String message, canon, pub, sig;
        try {
            structure(doc);
            sig = doc.getAsJsonObject("signature").get("value").getAsString();
            if (Base64.getUrlDecoder().decode(sig).length != 64) return Check.invalid("signature.value is not 64 bytes");
            message = Jcs.of(doc.get("signed"));
            canon = Jcs.of(doc);
            String did = doc.getAsJsonObject("signed").getAsJsonObject("validator").get("did").getAsString();
            pub = Base64.getUrlEncoder().withoutPadding().encodeToString(DidKey.toSpkiDer(did));
        } catch (RuntimeException e) {
            return Check.invalid(e.getMessage());
        }
        if (!StampSigner.verify(message, pub, sig)) return Check.invalid("the Ed25519 signature does not match JCS(signed)");
        byte[] canonBytes = canon.getBytes(StandardCharsets.UTF_8);
        return new Check(true, null, raw == null ? null : java.util.Arrays.equals(raw, canonBytes),
            Hashing.sha256Hex(canonBytes));
    }

    /** Every rule of section 5.2; throws {@link IllegalArgumentException} with the first one broken. */
    static void structure(JsonObject doc) {
        keys(doc, Set.of("qtcert_version", "signature", "signed"), "the certificate");
        JsonObject signature = keys(doc.get("signature"), Set.of("alg", "value"), "signature");
        if (!isString(signature.get("alg"), "Ed25519")) fail("signature.alg " + signature.get("alg") + " is not \"Ed25519\"");
        string(signature.get("value"), "signature.value", B64URL, false, false);
        JsonElement signedElement = doc.get("signed");
        if (!numbersOk(signedElement)) fail("signed holds a number that is not an integer within 2^53 - 1");
        // second_factor is the one optional key (section 5.2.1): absent when the stamp has none, never null.
        boolean hasSecondFactor = signedElement != null && signedElement.isJsonObject()
            && signedElement.getAsJsonObject().has("second_factor");
        Set<String> signedKeys = new HashSet<>(Set.of("case", "certificate_id", "chain", "files", "format", "issued_at",
            "session", "signing", "stamp", "subject", "validator"));
        if (hasSecondFactor) signedKeys.add("second_factor");
        JsonObject s = keys(signedElement, signedKeys, "signed");
        JsonObject kase = keys(s.get("case"), Set.of("commitment", "scheme"), "signed.case");
        if (!isString(kase.get("scheme"), CASE_SCHEME)) fail("signed.case.scheme is not " + CASE_SCHEME);
        string(kase.get("commitment"), "signed.case.commitment", HEX64, false, false);
        string(s.get("certificate_id"), "signed.certificate_id", CERT_ID, false, false);
        JsonObject chain = keys(s.get("chain"), Set.of("parent_certificate_id", "parent_certificate_sha256", "position"), "signed.chain");
        if (!isSize(chain.get("position"), 1)) fail("signed.chain.position is not an integer from 1");
        string(chain.get("parent_certificate_id"), "signed.chain.parent_certificate_id", CERT_ID, true, false);
        string(chain.get("parent_certificate_sha256"), "signed.chain.parent_certificate_sha256", HEX64, true, false);
        if (chain.get("parent_certificate_id").isJsonNull() != chain.get("parent_certificate_sha256").isJsonNull())
            fail("signed.chain names a parent by only one of its ID and SHA-256");
        manifest(s.get("files"));
        string(s.get("issued_at"), "signed.issued_at", INSTANT, false, false);
        JsonObject session = keys(s.get("session"), Set.of("events_count", "events_merkle_root", "merkle_scheme"), "signed.session");
        if (!isSize(session.get("events_count"), 0)) fail("signed.session.events_count is not a count");
        string(session.get("events_merkle_root"), "signed.session.events_merkle_root", HEX64, false, false);
        if (!isString(session.get("merkle_scheme"), MERKLE_SCHEME)) fail("signed.session.merkle_scheme is not " + MERKLE_SCHEME);
        JsonObject signing = keys(s.get("signing"), Set.of("meaning", "meaning_id"), "signed.signing");
        string(signing.get("meaning"), "signed.signing.meaning", null, false, true);
        string(signing.get("meaning_id"), "signed.signing.meaning_id", null, false, true);
        JsonObject stamp = keys(s.get("stamp"), Set.of("confidence", "scope", "status"), "signed.stamp");
        for (String k : List.of("confidence", "scope", "status")) string(stamp.get(k), "signed.stamp." + k, null, false, false);
        JsonObject subject = keys(s.get("subject"), Set.of("image_sha256", "qpdata_sha256"), "signed.subject");
        for (String k : List.of("image_sha256", "qpdata_sha256")) string(subject.get(k), "signed.subject." + k, HEX64, true, false);
        JsonObject validator = keys(s.get("validator"), Set.of("did", "display_name", "key_algorithm"), "signed.validator");
        string(validator.get("did"), "signed.validator.did", DID_KEY, false, false);
        string(validator.get("display_name"), "signed.validator.display_name", null, false, false);
        if (!isString(validator.get("key_algorithm"), "Ed25519")) fail("signed.validator.key_algorithm is not \"Ed25519\"");
        if (hasSecondFactor) secondFactor(s.get("second_factor"));
    }

    /**
     * {@code signed.second_factor} (section 5.2.1, decision D7): qtrace.ca's attestation that the
     * validator proved a second factor for this stamp, signed by the validator with the rest. Its shape
     * only: its own RS256 signature (qtrace.ca's licence key) is checked by who holds that key (the
     * security module, before the stamp), not by the certificate's verdict.
     */
    private static void secondFactor(JsonElement element) {
        JsonObject sf = keys(element, Set.of("attestation", "format"), "signed.second_factor");
        if (!isString(sf.get("format"), SECOND_FACTOR_FORMAT)) fail("signed.second_factor.format is not " + SECOND_FACTOR_FORMAT);
        string(sf.get("attestation"), "signed.second_factor.attestation", COMPACT_JWS, false, false);
        String[] parts = sf.get("attestation").getAsString().split("\\.");
        JsonObject header = jwsObject(parts[0], "the second-factor attestation header");
        if (!isString(header.get("alg"), "RS256") || !isString(header.get("typ"), SECOND_FACTOR_TYP))
            fail("the second-factor attestation is not an RS256 " + SECOND_FACTOR_TYP);
        JsonObject claims = jwsObject(parts[1], "the second-factor attestation claims");
        if (!isString(claims.get("format"), SECOND_FACTOR_FORMAT) || !isString(claims.get("purpose"), "stamp"))
            fail("the second-factor attestation is not one for a stamp");
        for (String k : List.of("nonce", "sub", "verified_at")) {
            String v = text(claims.get(k));
            if (v == null || v.isEmpty()) fail("the second-factor attestation has no " + k);
        }
    }

    /** One segment of a compact JWS as a JSON object: base64url, UTF-8, strict JSON. */
    private static JsonObject jwsObject(String segment, String where) {
        JsonElement value;
        try {
            if (segment.length() % 4 == 1) throw new IllegalArgumentException("not base64url");
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(Base64.getUrlDecoder().decode(segment))).toString();
            value = Jcs.parseStrict(text);
        } catch (CharacterCodingException | RuntimeException e) {
            throw new IllegalArgumentException(where + " is not base64url JSON");
        }
        if (value == null || !value.isJsonObject()) fail(where + " is not a JSON object");
        return value.getAsJsonObject();
    }

    private static void manifest(JsonElement filesElement) {
        if (filesElement == null || !filesElement.isJsonArray() || filesElement.getAsJsonArray().isEmpty())
            fail("signed.files is not a non-empty array");
        Set<String> refs = new HashSet<>();   // unique refs: at most one session, thumbnail and geojson
        JsonArray files = filesElement.getAsJsonArray();
        for (int i = 0; i < files.size(); i++) {
            String where = "signed.files[" + i + "]";
            if (!files.get(i).isJsonObject()) fail(where + " is not an object");
            JsonObject e = files.get(i).getAsJsonObject();
            JsonElement encoding = e.get("encoding");
            Set<String> expected = encoding != null && encoding.isJsonPrimitive() && encoding.getAsJsonPrimitive().isString()
                ? ENTRY_KEYS.get(encoding.getAsString()) : null;
            if (expected == null) fail(where + ".encoding " + encoding + " is not identity or age-v1");
            keys(e, expected, where);
            String role = text(e.get("role")), ref = text(e.get("ref"));
            if (role == null || !ROLE_REF.containsKey(role) || ref == null || !ROLE_REF.get(role).matcher(ref).matches())
                fail(where + ": role " + e.get("role") + " with ref " + e.get("ref") + " is not a qtcert/1.2 file");
            if (!refs.add(ref)) fail(where + ": ref " + ref + " listed twice");
            string(e.get("contentType"), where + ".contentType", null, false, true);
            string(e.get("sha256Stored"), where + ".sha256Stored", HEX64, false, false);
            if (!isSize(e.get("sizeStored"), 0)) fail(where + ".sizeStored is not a size");
            if ("identity".equals(encoding.getAsString())) {
                string(e.get("sha256Plain"), where + ".sha256Plain", HEX64, false, false);
                if (!isSize(e.get("sizePlain"), 0)) fail(where + ".sizePlain is not a size");
                if (!e.get("sha256Plain").equals(e.get("sha256Stored"))
                        || number(e.get("sizePlain")).compareTo(number(e.get("sizeStored"))) != 0)
                    fail(where + ": stored as identity, but its stored hash or size is not the plain one");
            }
        }
        if (!refs.contains("session")) fail("signed.files has no session entry");
    }

    // ── The content (section 8 B) ───────────────────────────────────────────────────────────

    /** {@code ref}: the manifest entry; {@code code}: size, sha256 (any file), or, for the sealed
     *  session, format, certificate-id, case-commitment, events-count, events-merkle-root. */
    public record Problem(String ref, String code, String message) {}

    /** {@code qtsession}: the sealed file, once its bytes are the signed ones and it reads as qtsession/1. */
    public record ContentCheck(List<Problem> problems, List<String> checked, List<String> absent, List<String> held,
                               JsonObject qtsession) {
        /** invalid (a problem), incomplete (a file of the manifest not given), held (encrypted: only its
         *  stored bytes checked, content held by key holders), or valid. */
        public String verdict() {
            return !problems.isEmpty() ? "invalid" : !absent.isEmpty() ? "incomplete" : !held.isEmpty() ? "held" : "valid";
        }
    }

    /**
     * The content given against a 1.2 certificate whose proof was verified ({@link #check}).
     *
     * @param qtsession the bytes of its sealed session (or of the stored, encrypted one), or null
     * @param files     the bytes of the other files of its manifest, by ref
     */
    public static ContentCheck checkContent(JsonObject cert, byte[] qtsession, Map<String, byte[]> files) {
        JsonObject signed = cert.getAsJsonObject("signed");
        List<Problem> problems = new ArrayList<>();
        List<String> checked = new ArrayList<>(), absent = new ArrayList<>(), held = new ArrayList<>();
        JsonObject sealed = null;
        for (JsonElement el : signed.getAsJsonArray("files")) {
            JsonObject e = el.getAsJsonObject();
            String ref = e.get("ref").getAsString();
            byte[] data = "session".equals(ref) ? qtsession : files.get(ref);
            if (data == null) {
                absent.add(ref);
                continue;
            }
            boolean plain = "identity".equals(e.get("encoding").getAsString());
            long size = e.get(plain ? "sizePlain" : "sizeStored").getAsLong();
            String code = data.length != size ? "size"
                : !Hashing.sha256Hex(data).equals(e.get(plain ? "sha256Plain" : "sha256Stored").getAsString()) ? "sha256" : null;
            if (code != null) {
                problems.add(new Problem(ref, code, ref + ": its " + ("size".equals(code) ? "size" : "SHA-256")
                    + " is not the one the certificate signs"));
                continue;
            }
            checked.add(ref);
            if (!plain) {
                held.add(ref);
                continue;
            }
            if (!"session".equals(ref)) continue;
            JsonObject doc = readQtsession(data);
            if (doc == null) {
                problems.add(new Problem(ref, "format", "the sealed session is not a " + QTSESSION_FORMAT + " file"));
                continue;
            }
            Problem problem = sessionProblem(signed, doc);
            if (problem != null) problems.add(problem);
            else sealed = doc;
        }
        return new ContentCheck(problems, checked, absent, held, sealed);
    }

    /**
     * The working copy of an encrypted record's sealed session (docs/architecture/encrypt.md, lot E2):
     * the clear {@code <certId>.qtsession} the stamp keeps on the workstation, while the certificate
     * signs the hash of its ciphertext. No hash binds the clear bytes (decision Q6), so what is
     * checked is what the certificate signs of its content: its certificate ID, the case commitment,
     * the number of steps and their Merkle root. For a certificate whose session is stored as it is,
     * this is {@link #checkContent} itself.
     */
    public static ContentCheck checkWorkingCopy(JsonObject cert, byte[] clearQtsession) {
        JsonObject signed = cert.getAsJsonObject("signed");
        JsonObject session = null;
        for (JsonElement el : signed.getAsJsonArray("files"))
            if ("session".equals(el.getAsJsonObject().get("ref").getAsString())) session = el.getAsJsonObject();
        if (session == null || "identity".equals(session.get("encoding").getAsString()))
            return checkContent(cert, clearQtsession, Map.of());
        List<Problem> problems = new ArrayList<>();
        JsonObject doc = clearQtsession == null ? null : readQtsession(clearQtsession);
        if (clearQtsession == null)
            return new ContentCheck(problems, List.of(), List.of("session"), List.of(), null);
        if (doc == null) {
            problems.add(new Problem("session", "format", "the sealed session is not a " + QTSESSION_FORMAT + " file"));
            return new ContentCheck(problems, List.of(), List.of(), List.of(), null);
        }
        Problem problem = sessionProblem(signed, doc);
        if (problem != null) {
            problems.add(problem);
            return new ContentCheck(problems, List.of(), List.of(), List.of(), null);
        }
        return new ContentCheck(problems, List.of("session"), List.of(), List.of(), doc);
    }

    /** Whether a verified 1.2 certificate signs its session stored encrypted (encoding age-v1). */
    public static boolean sessionEncrypted(JsonObject cert) {
        for (JsonElement el : cert.getAsJsonObject("signed").getAsJsonArray("files")) {
            JsonObject e = el.getAsJsonObject();
            if ("session".equals(e.get("ref").getAsString())) return "age-v1".equals(e.get("encoding").getAsString());
        }
        return false;
    }

    /** A .qtsession as an object with its required fields, or null. */
    public static JsonObject readQtsession(byte[] data) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data)).toString();
            JsonElement doc = Jcs.parseStrict(text);
            if (!doc.isJsonObject()) return null;
            JsonObject o = doc.getAsJsonObject();
            if (!isString(o.get("format"), QTSESSION_FORMAT) || !o.has("session") || !o.get("session").isJsonObject()) return null;
            for (String k : List.of("case_id", "case_salt", "certificate_id"))
                if (text(o.get(k)) == null) return null;
            return o;
        } catch (CharacterCodingException | IllegalArgumentException e) {
            return null;
        }
    }

    private static Problem sessionProblem(JsonObject signed, JsonObject q) {
        if (!q.get("certificate_id").equals(signed.get("certificate_id")))
            return new Problem("session", "certificate-id", "the sealed session is the one of " + q.get("certificate_id")
                + ", not of this certificate");
        String commitment = caseCommitment(q.get("case_salt").getAsString(), q.get("case_id").getAsString());
        if (commitment == null || !commitment.equals(signed.getAsJsonObject("case").get("commitment").getAsString()))
            return new Problem("session", "case-commitment", "the sealed case ID and salt do not open the signed case commitment");
        JsonElement stepsElement = q.getAsJsonObject("session").get("steps");
        if (stepsElement != null && !stepsElement.isJsonArray())
            return new Problem("session", "format", "the sealed session has no list of steps");
        JsonArray steps = stepsElement == null ? new JsonArray() : stepsElement.getAsJsonArray();
        long count = signed.getAsJsonObject("session").get("events_count").getAsLong();
        if (steps.size() != count)
            return new Problem("session", "events-count", steps.size() + " sealed steps, the certificate signs " + count);
        String root;
        try {
            root = merkleRoot(steps);
        } catch (IllegalArgumentException e) {
            return new Problem("session", "events-merkle-root", "the steps cannot be canonicalized: " + e.getMessage());
        }
        if (!root.equals(signed.getAsJsonObject("session").get("events_merkle_root").getAsString()))
            return new Problem("session", "events-merkle-root", "the RFC 6962 root of the sealed steps is not the signed one");
        return null;
    }

    // ── The constructions ───────────────────────────────────────────────────────────────────

    /**
     * {@code hex(SHA-256("qtrace-case-commit/1" || 0x00 || salt || UTF-8(caseId)))} (section 6.1), the
     * case ID taken byte for byte; null when the salt is not 32 bytes in canonical base64url
     * without padding.
     */
    public static String caseCommitment(String caseSalt, String caseId) {
        if (caseSalt == null || caseId == null || !B64URL.matcher(caseSalt).matches()) return null;
        byte[] salt;
        try {
            salt = Base64.getUrlDecoder().decode(caseSalt);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (salt.length != 32 || !Base64.getUrlEncoder().withoutPadding().encodeToString(salt).equals(caseSalt)) return null;
        MessageDigest md = sha256();
        md.update(CASE_SCHEME.getBytes(StandardCharsets.US_ASCII));
        md.update((byte) 0);
        md.update(salt);
        md.update(caseId.getBytes(StandardCharsets.UTF_8));
        return hex(md.digest());
    }

    /** {@code events_merkle_root} (section 5.5): RFC 6962 section 2.1 over SHA-256(0x00 || JCS(step)),
     *  nodes SHA-256(0x01 || left || right), SHA-256("") for no step. */
    public static String merkleRoot(JsonArray steps) {
        List<byte[]> leaves = new ArrayList<>();
        for (JsonElement step : steps) leaves.add(Jcs.of(step).getBytes(StandardCharsets.UTF_8));
        return hex(mth(leaves, 0, leaves.size()));
    }

    private static byte[] mth(List<byte[]> leaves, int from, int to) {
        MessageDigest md = sha256();
        int n = to - from;
        if (n == 0) return md.digest();
        if (n == 1) {
            md.update((byte) 0);
            md.update(leaves.get(from));
            return md.digest();
        }
        int k = Integer.highestOneBit(n - 1);   // the largest power of two below n
        byte[] left = mth(leaves, from, from + k), right = mth(leaves, from + k, to);
        md.update((byte) 1);
        md.update(left);
        md.update(right);
        return md.digest();
    }

    // ── Helpers ─────────────────────────────────────────────────────────────────────────────

    private static void fail(String message) {
        throw new IllegalArgumentException(message);
    }

    private static JsonObject keys(JsonElement e, Set<String> expected, String where) {
        if (e == null || !e.isJsonObject()) fail(where + " is not an object");
        JsonObject o = e.getAsJsonObject();
        if (!o.keySet().equals(expected)) {
            List<String> missing = expected.stream().filter(k -> !o.has(k)).sorted().toList();
            List<String> extra = o.keySet().stream().filter(k -> !expected.contains(k)).sorted().toList();
            fail(where + " does not have the qtcert/1.2 keys"
                + (missing.isEmpty() ? "" : " (missing: " + String.join(", ", missing) + ")")
                + (extra.isEmpty() ? "" : " (not in qtcert/1.2: " + String.join(", ", extra) + ")"));
        }
        return o;
    }

    private static void string(JsonElement e, String where, Pattern pattern, boolean nullable, boolean nonEmpty) {
        if (nullable && e != null && e.isJsonNull()) return;
        String v = text(e);
        if (v == null || (nonEmpty && v.isEmpty()) || (pattern != null && !pattern.matcher(v).matches()))
            fail(where + " is not " + (nullable ? "null or " : "") + "a valid value");
    }

    /** A JSON string's value; null for anything else (a number is not a string here). */
    private static String text(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static boolean isString(JsonElement e, String value) {
        return value.equals(text(e));
    }

    private static BigDecimal number(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber()
            ? new BigDecimal(e.getAsJsonPrimitive().getAsString()) : null;
    }

    /** An integer by value (3.0 is the integer 3, as JavaScript reads it) within 2^53 - 1. */
    private static boolean isSafeInteger(BigDecimal v) {
        return v != null && (v.signum() == 0 || v.stripTrailingZeros().scale() <= 0) && v.abs().compareTo(SAFE_INTEGER) <= 0;
    }

    private static boolean isSize(JsonElement e, long min) {
        BigDecimal v = number(e);
        return isSafeInteger(v) && v.compareTo(BigDecimal.valueOf(min)) >= 0;
    }

    /** Section 8 step 2: no number in signed but an integer within 2^53 - 1. */
    private static boolean numbersOk(JsonElement e) {
        if (e == null || e.isJsonNull()) return true;
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            if (!p.isNumber()) return true;
            try {
                return isSafeInteger(number(p));
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) if (!numbersOk(x)) return false;
            return true;
        }
        for (var entry : e.getAsJsonObject().entrySet()) if (!numbersOk(entry.getValue())) return false;
        return true;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
