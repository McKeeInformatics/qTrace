package io.qtrace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** A session points at its views by id: each display change, and the view it was committed in. */
class QTraceExporterViewsTest {

    private static DisplaySettingsRecord display(float max) {
        return new DisplaySettingsRecord(List.of(
                new DisplaySettingsRecord.ChannelSetting("CD3 (C2)", 0x00FF00, 300f, max, true)),
            0.8, false, false, Instant.parse("2026-12-09T10:00:00Z"));
    }

    @Test
    void eachDisplayChangeNamesItsView() {
        JsonArray arr = QTraceExporter.displaySettingsArray(List.of(display(1400f), display(1200f)), "hash");
        assertEquals(2, arr.size());
        JsonObject first = arr.get(0).getAsJsonObject();
        assertEquals(DisplayView.of(display(1400f), "hash").id(), first.get("view_id").getAsString());
        assertEquals(1400f, first.getAsJsonArray("channels").get(0).getAsJsonObject().get("max").getAsFloat());
        assertTrue(first.get("scriptable").getAsBoolean());
        assertNotEquals(first.get("view_id"), arr.get(1).getAsJsonObject().get("view_id"));
    }

    @Test
    void aStampedSessionNamesTheViewOfItsStamp() {
        JsonObject block = QTraceExporter.viewBlock(DisplayView.of(display(1400f), "hash"), true);
        assertEquals(DisplayView.of(display(1400f), "hash").id(), block.get("view_id").getAsString());
        assertEquals("stamp", block.get("at").getAsString());
    }

    @Test
    void anUnstampedSessionNamesTheViewItWasSavedIn() {
        assertEquals("save", QTraceExporter.viewBlock(DisplayView.of(display(1400f), "hash"), false).get("at").getAsString());
    }

    @Test
    void theSessionCarriesItsViewWhole_soTheRecordAloneShowsIt() {
        DisplayView v = DisplayView.of(display(1400f), "hash");
        JsonObject block = QTraceExporter.viewBlock(v, true);
        assertTrue(block.has("settings"), "the .qtview files do not travel with an uploaded record");
        DisplayView back = DisplayView.fromJson(block.getAsJsonObject("settings"));
        assertEquals(v.id(), back.id());
    }

    @Test
    void theImageHashIsFilledInOnceKnown_neverReplaced() {
        JsonObject root = com.google.gson.JsonParser.parseString("{\"image\":{\"name\":\"x\",\"sha256\":null}}").getAsJsonObject();
        QTraceExporter.completeImageHash(root, "abc");
        assertEquals("abc", root.getAsJsonObject("image").get("sha256").getAsString());
        QTraceExporter.completeImageHash(root, "other");
        assertEquals("abc", root.getAsJsonObject("image").get("sha256").getAsString());
        QTraceExporter.completeImageHash(root, null);
        assertEquals("abc", root.getAsJsonObject("image").get("sha256").getAsString());
    }
}
