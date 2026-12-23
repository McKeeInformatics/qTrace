package io.qtrace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** Each stamp keeps its own picture: a later stamp of the image never replaces an earlier one's. */
class ThumbnailGeneratorTest {

    @TempDir Path dir;

    private static BufferedImage picture(Color c) {
        BufferedImage img = new BufferedImage(600, 500, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(c);
        g.fillRect(0, 0, 600, 500);
        g.dispose();
        return img;
    }

    /** What the Stamp button does: a session is added to the record, then its picture is written and named in it. */
    private Path stamp(Path qtrace, String sessionId, Color c) throws Exception {
        JsonObject root = Files.exists(qtrace)
            ? JsonParser.parseString(Files.readString(qtrace)).getAsJsonObject() : new JsonObject();
        if (!root.has("sessions")) root.add("sessions", new JsonArray());
        JsonObject session = new JsonObject();
        if (sessionId != null) session.addProperty("session_id", sessionId);
        root.getAsJsonArray("sessions").add(session);
        Files.writeString(qtrace, root.toString());
        Path picture = ThumbnailGenerator.forLastSession(picture(c), qtrace);
        QTraceExporter.appendExternalFile(qtrace, "thumbnail", picture);
        return picture;
    }

    private static JsonArray filesOf(Path qtrace, int session) throws Exception {
        return JsonParser.parseString(Files.readString(qtrace)).getAsJsonObject()
            .getAsJsonArray("sessions").get(session).getAsJsonObject().getAsJsonArray("external_files");
    }

    @Test
    void twoStampsLeaveTwoPictures_eachStillTheOneItsSessionNames() throws Exception {
        Path qtrace = dir.resolve("slide.tif.qtrace");
        Path first = stamp(qtrace, "11111111-aaaa-4aaa-8aaa-000000000001", Color.RED);
        Path second = stamp(qtrace, "22222222-aaaa-4aaa-8aaa-000000000002", Color.BLUE);

        assertNotEquals(first, second);
        assertEquals("slide.tif.11111111-aaaa-4aaa-8aaa-000000000001.thumbnail.jpg", first.getFileName().toString());
        assertEquals(dir, second.getParent());
        assertEquals(1, filesOf(qtrace, 0).size());
        assertTrue(ProvenanceDiff.checkFiles(filesOf(qtrace, 0), dir).isEmpty(), "the first stamp's picture is intact");
        assertTrue(ProvenanceDiff.checkFiles(filesOf(qtrace, 1), dir).isEmpty());
    }

    @Test
    void theSameSessionStampedAgainKeepsBothPictures() throws Exception {
        Path qtrace = dir.resolve("slide.qtrace");
        stamp(qtrace, "same", Color.RED);
        stamp(qtrace, "same", Color.BLUE);
        assertTrue(ProvenanceDiff.checkFiles(filesOf(qtrace, 0), dir).isEmpty());
        assertTrue(ProvenanceDiff.checkFiles(filesOf(qtrace, 1), dir).isEmpty());
    }

    @Test
    void thePictureOfAnEarlierVersionOfQTraceIsLeftAlone() throws Exception {
        Path old = Files.writeString(dir.resolve("slide.thumbnail.jpg"), "old");
        stamp(dir.resolve("slide.qtrace"), "s1", Color.RED);
        assertEquals("old", Files.readString(old));
    }

    @Test
    void aSessionIdNeverLeadsOutOfTheRecordsFolder_norDoesAMissingOneFail() throws Exception {
        Path qtrace = dir.resolve("slide.qtrace");
        assertEquals(dir, stamp(qtrace, "../../out", Color.RED).normalize().getParent());
        assertTrue(Files.isRegularFile(stamp(qtrace, null, Color.BLUE)));
    }
}
