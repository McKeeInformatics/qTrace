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

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.slf4j.LoggerFactory;

/**
 * How many objects a trained object classifier learned from.
 *
 * QuPath does not write it in the classifier file. Its "Train object classifier" dialog says it in its log at every
 * training: "{model} classifier trained with {samples} samples and {features} features ({ms} ms)", preceded by
 * "Creating training data from {n} images" when it reads other images. qTrace listens to that log line and gives the
 * last training to the next object classifier saved, once ({@link #take}).
 *
 * The dialog trains again at every change of its settings and Save writes the classifier of the last training, so
 * the last line is the one. A classifier saved by a script without a new training gets nothing; one whose number of
 * measurements does not match the training's features (and was not reduced by PCA) gets nothing either.
 */
public final class ObjectClassifierTraining {

    private ObjectClassifierTraining() {}

    /** The package of QuPath's object classifier dialog: the appender sits on it, whatever its inner logger name. */
    static final String DIALOG_LOGGER = "qupath.process.gui.commands";
    private static final String TRAINED = "classifier trained with {} samples and {} features";
    private static final String IMAGES = "Creating training data from {} images";

    private static JsonObject pending;
    private static Integer pendingImages;

    /** Listens to QuPath's object classifier dialog. Once per QuPath; a missing Logback leaves the count out. */
    static synchronized void install() {
        try {
            if (!(LoggerFactory.getILoggerFactory() instanceof ch.qos.logback.classic.LoggerContext ctx)) return;
            ch.qos.logback.classic.Logger dialog = ctx.getLogger(DIALOG_LOGGER);
            if (dialog.getAppender("qtrace-object-classifier-training") != null) return;
            AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
                @Override
                protected void append(ILoggingEvent event) { onLog(event.getMessage(), event.getArgumentArray()); }
            };
            appender.setContext(ctx);
            appender.setName("qtrace-object-classifier-training");
            appender.start();
            dialog.addAppender(appender);
        } catch (RuntimeException | LinkageError e) {
            ActivityLog.add("  [warn] object classifier training count unavailable: " + e.getMessage());
        }
    }

    /** One log line of the dialog (its message pattern and arguments). */
    static synchronized void onLog(String pattern, Object[] args) {
        if (pattern == null || args == null) return;
        if (pattern.startsWith(IMAGES) && args.length >= 1) {
            Integer n = integer(args[0]);
            if (n != null) pendingImages = n;
            return;
        }
        if (!pattern.contains(TRAINED) || args.length < 3) return;
        Integer samples = integer(args[1]), features = integer(args[2]);
        if (samples == null || features == null) return;
        JsonObject t = new JsonObject();
        if (args[0] != null) t.addProperty("model", String.valueOf(args[0]));
        t.addProperty("samples", samples);
        t.addProperty("features", features);
        if (pendingImages != null) t.addProperty("images", pendingImages);
        pendingImages = null;
        pending = t;
    }

    /**
     * The training behind the classifier record being saved ({@code content.kind == "trained"}), or null. Given once:
     * the next save without a new training gets null.
     */
    static synchronized JsonObject take(JsonObject record) {
        JsonObject content = record != null && record.has("content") && record.get("content").isJsonObject()
            ? record.getAsJsonObject("content") : null;
        if (content == null || !content.has("kind") || !"trained".equals(content.get("kind").getAsString())) return null;
        JsonObject t = pending;
        if (t == null) return null;
        pending = null;
        JsonArray measurements = content.has("measurements") && content.get("measurements").isJsonArray()
            ? content.getAsJsonArray("measurements") : new JsonArray();
        boolean reduced = false;
        if (content.has("preprocessing") && content.get("preprocessing").isJsonArray())
            for (var p : content.getAsJsonArray("preprocessing")) if ("pca".equals(p.getAsString())) reduced = true;
        if (!reduced && !measurements.isEmpty() && measurements.size() != t.get("features").getAsInt()) return null;
        return t;
    }

    static synchronized void clear() { pending = null; pendingImages = null; }

    private static Integer integer(Object o) {
        if (o instanceof Number n) return n.intValue();
        if (o == null) return null;
        try { return Integer.parseInt(o.toString().trim()); } catch (NumberFormatException e) { return null; }
    }
}
