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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.qtrace.chain.Hashing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A <b>view</b>: how one image was displayed (each channel's range, color and visibility, the
 * gamma), as its own immutable object. Its id is drawn from its content and the image's pixel
 * hash, so the same display of the same image is the same view whoever made it and whenever:
 * the .qtrace only points at views by id ({@code display_settings[].view_id}, a session's
 * {@code view}). Who made it and when lives in the .qtrace, not here: {@code first_seen} in the
 * file is information, outside the id.
 * <p>
 * Files: {@code <views dir>/<id>.qtview}, beside the trace folder ({@link #dirFor}); written once,
 * never rewritten.
 */
public final class DisplayView {

    public static final String FORMAT = "qtrace-view/1";
    public static final String EXTENSION = ".qtview";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    /** One channel of the view. */
    public record Channel(String name, Integer colorRgb, float min, float max, boolean visible) {}

    private final String imageHash;
    private final List<Channel> channels;
    private final double gamma;
    private final boolean grayscale;
    private final boolean invertBackground;
    private final String id;

    private DisplayView(String imageHash, List<Channel> channels, double gamma,
                        boolean grayscale, boolean invertBackground) {
        this.imageHash = imageHash;
        this.channels = List.copyOf(channels);
        this.gamma = gamma;
        this.grayscale = grayscale;
        this.invertBackground = invertBackground;
        this.id = "qtv_" + Hashing.sha256Hex(content().toString().getBytes(StandardCharsets.UTF_8)).substring(0, 24);
    }

    /** The view a captured display is, for the image whose pixel hash is {@code imageHash} (null if unknown). */
    public static DisplayView of(DisplaySettingsRecord r, String imageHash) {
        List<Channel> channels = new ArrayList<>();
        for (DisplaySettingsRecord.ChannelSetting c : r.channels)
            channels.add(new Channel(c.name(), c.colorRgb(), c.minDisplay(), c.maxDisplay(), c.selected()));
        return new DisplayView(imageHash, channels, r.gamma, r.grayscale, r.invertBackground);
    }

    /** Reads a view's JSON (a .qtview file's content); its id is computed again, never trusted. */
    public static DisplayView fromJson(JsonObject o) {
        List<Channel> channels = new ArrayList<>();
        for (var el : o.getAsJsonArray("channels")) {
            JsonObject c = el.getAsJsonObject();
            channels.add(new Channel(c.get("name").getAsString(),
                c.has("color_rgb") && !c.get("color_rgb").isJsonNull() ? c.get("color_rgb").getAsInt() : null,
                c.get("min").getAsFloat(), c.get("max").getAsFloat(), c.get("visible").getAsBoolean()));
        }
        String hash = o.has("image_hash") && !o.get("image_hash").isJsonNull() ? o.get("image_hash").getAsString() : null;
        return new DisplayView(hash, channels, o.get("gamma").getAsDouble(),
            o.has("grayscale") && o.get("grayscale").getAsBoolean(),
            o.has("invert_background") && o.get("invert_background").getAsBoolean());
    }

    public static DisplayView read(Path file) throws IOException {
        return fromJson(JsonParser.parseString(Files.readString(file)).getAsJsonObject());
    }

    /** Where the views of a project live: {@code qTrace/views} beside {@code qTrace/trace}, else inside the folder given. */
    public static Path dirFor(Path traceDir) {
        return traceDir.getFileName() != null && "trace".equals(traceDir.getFileName().toString())
            ? traceDir.resolveSibling("views") : traceDir.resolve("views");
    }

    public String id()               { return id; }
    public String imageHash()        { return imageHash; }
    public List<Channel> channels()  { return channels; }
    public double gamma()            { return gamma; }
    public boolean grayscale()       { return grayscale; }
    public boolean invertBackground(){ return invertBackground; }

    /** What the id is drawn from, in a fixed order. */
    private JsonObject content() {
        JsonObject o = new JsonObject();
        o.addProperty("format", FORMAT);
        o.addProperty("image_hash", imageHash);
        JsonArray arr = new JsonArray();
        for (Channel c : channels) {
            JsonObject co = new JsonObject();
            co.addProperty("name", c.name());
            if (c.colorRgb() != null) co.addProperty("color_rgb", c.colorRgb());
            co.addProperty("min", c.min());
            co.addProperty("max", c.max());
            co.addProperty("visible", c.visible());
            arr.add(co);
        }
        o.add("channels", arr);
        o.addProperty("gamma", gamma);
        o.addProperty("grayscale", grayscale);
        o.addProperty("invert_background", invertBackground);
        return o;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        o.addProperty("view_id", id);
        content().entrySet().forEach(e -> o.add(e.getKey(), e.getValue()));
        return o;
    }

    /**
     * Writes {@code <dir>/<id>.qtview} unless it is already there (a view never changes), with
     * who first recorded it as information. Returns the file.
     */
    public Path writeTo(Path dir, String author, String sessionId) throws IOException {
        Path file = dir.resolve(id + EXTENSION);
        if (Files.exists(file)) return file;
        Files.createDirectories(dir);
        JsonObject o = toJson();
        JsonObject seen = new JsonObject();
        seen.addProperty("author", author);
        seen.addProperty("at", Instant.now().toString());
        if (sessionId != null) seen.addProperty("session_id", sessionId);
        o.add("first_seen", seen);
        Path tmp = Files.createTempFile(dir, id, ".tmp");
        Files.writeString(tmp, GSON.toJson(o));
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
        return file;
    }
}
