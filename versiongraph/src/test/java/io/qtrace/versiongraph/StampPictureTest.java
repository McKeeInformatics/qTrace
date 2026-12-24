package io.qtrace.versiongraph;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/** Which picture the Version window shows for a stamp: the recorded one, or none. */
class StampPictureTest {

    @TempDir Path dir;

    private static String sha(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    private static JsonObject session(String file, String sha) {
        return JsonParser.parseString("{\"external_files\":[{\"type\":\"csv\",\"filename\":\"log.csv\",\"sha256\":\"0\"},"
            + "{\"type\":\"thumbnail\",\"filename\":\"" + file + "\",\"sha256\":\"" + sha + "\"}]}").getAsJsonObject();
    }

    private File trace() { return dir.resolve("trace/slide.qtrace").toFile(); }

    private void write(String rel, String content) throws Exception {
        Path p = dir.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    @Test
    void eachStampShowsItsOwnPicture() throws Exception {
        write("trace/slide.s1.thumbnail.jpg", "one");
        write("trace/slide.s2.thumbnail.jpg", "two");
        assertArrayEquals("one".getBytes(), StampPicture.of(session("slide.s1.thumbnail.jpg", sha("one"))).read(trace()));
        assertArrayEquals("two".getBytes(), StampPicture.of(session("slide.s2.thumbnail.jpg", sha("two"))).read(trace()));
    }

    @Test
    void anOldRecordNeverShowsTheLastStampsPictureForTheFirstOne() throws Exception {
        write("trace/slide.thumbnail.jpg", "two");   // written over by the second stamp
        assertNull(StampPicture.of(session("slide.thumbnail.jpg", sha("one"))).read(trace()));
        assertNotNull(StampPicture.of(session("slide.thumbnail.jpg", sha("two"))).read(trace()));
    }

    @Test
    void aPictureThatIsGone_orARecordNotSavedYet_givesNone() throws Exception {
        StampPicture p = StampPicture.of(session("gone.jpg", sha("x")));
        assertNull(p.read(trace()));
        assertNull(p.read(null));
    }

    @Test
    void aStampThatNamesNoPictureHasNone() {
        assertNull(StampPicture.of(JsonParser.parseString("{\"external_files\":[{\"type\":\"csv\",\"filename\":\"a\"}]}").getAsJsonObject()));
        assertNull(StampPicture.of(new JsonObject()));
        assertNull(StampPicture.of(null));
    }

    @Test
    void aNameThatLeavesTheRecordsFolderIsRefused() throws Exception {
        write("outside.jpg", "one");
        assertNull(StampPicture.of(session("../outside.jpg", sha("one"))));
        assertNull(StampPicture.of(session("..\\\\outside.jpg", sha("one"))));
        assertNull(StampPicture.of(session(dir.resolve("outside.jpg").toString(), sha("one"))));
    }

    @Test
    void theGraphsFrameIsFilledByTheCentreOfThePicture_undistorted() {
        org.junit.jupiter.api.Assertions.assertArrayEquals(new double[] {0, 56, 400, 288}, StampPicture.cover(400, 400, 100, 72), 1e-9);
        org.junit.jupiter.api.Assertions.assertArrayEquals(new double[] {150, 0, 100, 72}, StampPicture.cover(400, 72, 100, 72), 1e-9);
    }
}
