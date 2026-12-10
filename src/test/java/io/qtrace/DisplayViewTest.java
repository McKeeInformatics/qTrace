package io.qtrace;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** A view: what an image's display was, as its own immutable object, named by its content. */
class DisplayViewTest {

    private static DisplaySettingsRecord display(float max, double gamma, String at) {
        return new DisplaySettingsRecord(List.of(
                new DisplaySettingsRecord.ChannelSetting("DAPI (C1)", 0x0000FF, 400f, max, true),
                new DisplaySettingsRecord.ChannelSetting("FoxP3 (C5)", 0xFF0000, 96.29735f, 3014.5845f, false)),
            gamma, false, false, Instant.parse(at));
    }

    @Test
    void theSameDisplayOfTheSameImageIsTheSameViewWhoeverAndWheneverItWasRead() {
        String a = DisplayView.of(display(3500f, 0.8, "2024-03-12T09:00:00Z"), "abc").id();
        String b = DisplayView.of(display(3500f, 0.8, "2026-12-09T09:00:00Z"), "abc").id();
        assertEquals(a, b);
        assertTrue(a.startsWith("qtv_"), a);
    }

    @Test
    void anotherRangeGammaOrImageIsAnotherView() {
        String base = DisplayView.of(display(3500f, 0.8, "2024-03-12T09:00:00Z"), "abc").id();
        assertNotEquals(base, DisplayView.of(display(3400f, 0.8, "2024-03-12T09:00:00Z"), "abc").id());
        assertNotEquals(base, DisplayView.of(display(3500f, 1.0, "2024-03-12T09:00:00Z"), "abc").id());
        assertNotEquals(base, DisplayView.of(display(3500f, 0.8, "2024-03-12T09:00:00Z"), "xyz").id());
    }

    @Test
    void itsJsonCarriesEveryChannelAndReadsBackToTheSameView() {
        DisplayView v = DisplayView.of(display(3500f, 0.8, "2024-03-12T09:00:00Z"), "abc");
        JsonObject json = v.toJson();
        assertEquals(v.id(), json.get("view_id").getAsString());
        assertEquals("abc", json.get("image_hash").getAsString());
        assertEquals(2, json.getAsJsonArray("channels").size());
        JsonObject foxp3 = json.getAsJsonArray("channels").get(1).getAsJsonObject();
        assertEquals("FoxP3 (C5)", foxp3.get("name").getAsString());
        assertFalse(foxp3.get("visible").getAsBoolean());
        assertEquals(v.id(), DisplayView.fromJson(json).id());
    }

    @Test
    void aViewWithoutAnImageHashStillHasAnId() {
        assertTrue(DisplayView.of(display(3500f, 0.8, "2024-03-12T09:00:00Z"), null).id().startsWith("qtv_"));
    }

    @Test
    void writingItTwiceKeepsTheFirstFile(@TempDir Path dir) throws Exception {
        DisplayView v = DisplayView.of(display(3500f, 0.8, "2024-03-12T09:00:00Z"), "abc");
        Path f = v.writeTo(dir, "Alice", "s-1");
        assertEquals(v.id() + ".qtview", f.getFileName().toString());
        v.writeTo(dir, "Oscar", "s-2");
        JsonObject onDisk = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
        assertEquals("Alice", onDisk.getAsJsonObject("first_seen").get("author").getAsString());
        assertEquals(v.id(), DisplayView.read(f).id());
    }

    @Test
    void theViewsFolderSitsBesideTheTraceFolder(@TempDir Path project) {
        assertEquals(project.resolve("qTrace/views"), DisplayView.dirFor(project.resolve("qTrace/trace")));
        assertEquals(project.resolve("elsewhere/views"), DisplayView.dirFor(project.resolve("elsewhere")));
    }
}
