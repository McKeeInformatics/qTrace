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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a pixel classifier file says beyond its features: the rule of a thresholder.
 *
 * QuPath's "Create thresholder" writes an ordinary pixel classifier whose op is
 * {@code data.op.channels(channel) -> op.core.sequential[ prefilter?, op.threshold.<method>(thresholds) ]}
 * and whose classes are {@code metadata.classificationLabels} ("0" below, "1" above...). Read from the file the
 * record already holds, at export: nothing is guessed, a file without a threshold op has no rule here.
 */
public final class PixelClassifierRule {

    private PixelClassifierRule() {}

    private static final String THRESHOLD = "op.threshold.";
    private static final String FILTER = "op.filters.";

    /**
     * {@code {method, values[], channel?, prefilter?{op, sigma?, ...}, labels[], below?, above?}}, or null when the
     * file is not a thresholder.
     */
    public static JsonObject threshold(String json) {
        JsonObject root = parse(json);
        if (root == null || !root.has("op") || !root.get("op").isJsonObject()) return null;
        List<JsonObject> chain = new ArrayList<>();
        flatten(root.getAsJsonObject("op"), chain);

        JsonObject thresholdOp = null;
        JsonObject prefilter = null;
        String channel = null;
        for (JsonObject op : chain) {
            String type = str(op, "type");
            if (channel == null && op.has("colorTransforms") && op.get("colorTransforms").isJsonArray()) {
                for (JsonElement el : op.getAsJsonArray("colorTransforms"))
                    if (el.isJsonObject() && el.getAsJsonObject().has("channelName")) { channel = str(el.getAsJsonObject(), "channelName"); break; }
            }
            if (type.startsWith(THRESHOLD)) { thresholdOp = op; break; }
            if (type.startsWith(FILTER)) prefilter = op;    // the filter right before the threshold
            if (type.startsWith("op.ml.")) return null;     // a trained model: not a thresholder
        }
        if (thresholdOp == null) return null;

        JsonObject t = new JsonObject();
        t.addProperty("method", str(thresholdOp, "type").substring(THRESHOLD.length()));
        JsonArray values = new JsonArray();
        if (thresholdOp.has("thresholds") && thresholdOp.get("thresholds").isJsonArray())
            for (JsonElement v : thresholdOp.getAsJsonArray("thresholds")) if (v.isJsonPrimitive()) values.add(v);
        t.add("values", values);
        // other methods (mean + k standard deviations...) keep their own numbers
        for (var e : thresholdOp.entrySet())
            if (!e.getKey().equals("type") && !e.getKey().equals("thresholds") && e.getValue().isJsonPrimitive()) t.add(e.getKey(), e.getValue());
        if (channel != null) t.addProperty("channel", channel);
        if (prefilter != null) t.add("prefilter", prefilterOf(prefilter));

        List<String> labels = labels(root);
        JsonArray arr = new JsonArray();
        labels.forEach(l -> arr.add(l == null ? "" : l));
        t.add("labels", arr);
        if (labels.size() == 2) {
            if (labels.get(0) != null) t.addProperty("below", labels.get(0));
            if (labels.get(1) != null) t.addProperty("above", labels.get(1));
        }
        return t;
    }

    /** The named classes of {@code metadata.classificationLabels}, in label order (a thresholder has no outputChannels). */
    public static JsonArray classes(String json) {
        JsonArray out = new JsonArray();
        JsonObject root = parse(json);
        if (root == null) return out;
        for (String l : labels(root)) if (l != null) out.add(l);
        return out;
    }

    private static JsonObject prefilterOf(JsonObject op) {
        JsonObject p = new JsonObject();
        String type = str(op, "type").substring(FILTER.length());
        // multiscale features (Laplacian, gradient magnitude...): the feature names the filter
        if (op.has("features") && op.get("features").isJsonArray() && op.getAsJsonArray("features").size() == 1)
            type = op.getAsJsonArray("features").get(0).getAsString().toLowerCase(java.util.Locale.ROOT);
        p.addProperty("op", type);
        if (op.has("sigmaX") && op.get("sigmaX").isJsonPrimitive()) p.add("sigma", op.get("sigmaX"));
        for (var e : op.entrySet()) {
            String k = e.getKey();
            if (k.equals("type") || k.equals("sigmaX") || k.equals("sigmaY") || k.equals("features")) continue;
            if (e.getValue().isJsonPrimitive()) p.add(k, e.getValue());
        }
        return p;
    }

    /** classificationLabels {"0": {name?}, "1": {...}} by index; a label without a name (unclassified) is null. */
    private static List<String> labels(JsonObject root) {
        List<String> out = new ArrayList<>();
        if (!root.has("metadata") || !root.get("metadata").isJsonObject()) return out;
        JsonObject meta = root.getAsJsonObject("metadata");
        if (!meta.has("classificationLabels") || !meta.get("classificationLabels").isJsonObject()) return out;
        Map<Integer, String> byIndex = new TreeMap<>();
        for (var e : meta.getAsJsonObject("classificationLabels").entrySet()) {
            int i;
            try { i = Integer.parseInt(e.getKey()); } catch (NumberFormatException ex) { continue; }
            JsonElement v = e.getValue();
            String name = v.isJsonObject() && v.getAsJsonObject().has("name") ? str(v.getAsJsonObject(), "name") : null;
            byIndex.put(i, name == null || name.isEmpty() ? null : name);
        }
        out.addAll(byIndex.values());
        return out;
    }

    /** The op tree in application order: a node, then its single "op" child, then each of its "ops". */
    private static void flatten(JsonObject node, List<JsonObject> out) {
        out.add(node);
        if (node.has("op") && node.get("op").isJsonObject()) flatten(node.getAsJsonObject("op"), out);
        if (node.has("ops") && node.get("ops").isJsonArray())
            for (JsonElement el : node.getAsJsonArray("ops")) if (el.isJsonObject()) flatten(el.getAsJsonObject(), out);
    }

    private static JsonObject parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement el = JsonParser.parseString(json);
            return el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && o.get(key).isJsonPrimitive() ? o.get(key).getAsString() : "";
    }
}
