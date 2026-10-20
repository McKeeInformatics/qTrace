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

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.erdtman.jcs.JsonCanonicalizer;

import java.io.IOException;
import java.io.StringReader;

/**
 * RFC 8785 (JSON Canonicalization Scheme) of any JSON value, by the reference implementation
 * (cyberphone's, {@code io.github.erdtman:java-json-canonicalization}): what a v1.2 certificate
 * signs ({@code signed}) and how its Merkle leaves are hashed (whole steps, floating point numbers
 * included). Every number is an IEEE 754 double, as RFC 8785 reads it. Tested against the
 * reference library's vectors (tools/cert-vectors/jcs/values.json).
 *
 * <p>The flat string maps of 1.0/1.1 signatures keep {@link CanonicalJson}.
 */
public final class Jcs {

    private Jcs() {}

    /** The canonical form of a value; throws {@link IllegalArgumentException} when there is none. */
    public static String of(JsonElement value) {
        try {
            return new JsonCanonicalizer(value.toString()).getEncodedString();
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("not canonicalizable (RFC 8785): " + e.getMessage(), e);
        }
    }

    /**
     * Strict JSON (no NaN, comments or trailing text, which Gson's lenient parser accepts), so
     * that a file reads the same here as in the portal's and qtrace-verify's verifiers.
     */
    public static JsonElement parseStrict(String text) {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setLenient(false);
            JsonElement value = new Gson().getAdapter(JsonElement.class).read(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IllegalArgumentException("text after the JSON value");
            return value;
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("not JSON: " + e.getMessage(), e);
        }
    }
}
