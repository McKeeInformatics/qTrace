package io.qtrace;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import qupath.lib.images.servers.ImageChannel;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The image's own channels, by name, go into the record: a Materials & Methods names every channel and its marker
 * ("DAPI (nuclei), FITC (pan-cytokeratin)..."), not only the ones a tool happened to use. QuPath lets the names be
 * changed by hand (Image tab), so each export writes them as they are then.
 */
class QTraceExporterChannelsTest {

    @Test
    void everyChannel_isListedInOrder_withItsNameAndColour() {
        JsonArray list = QTraceExporter.channelList(List.of(
            ImageChannel.getInstance("DAPI", ImageChannel.getDefaultChannelColor(0)),
            ImageChannel.getInstance("FITC (pan-cytokeratin)", 0x00FF00),
            ImageChannel.getInstance("TRITC (fibronectin)", 0xFF0000)));

        assertEquals(3, list.size());
        JsonObject second = list.get(1).getAsJsonObject();
        assertEquals("FITC (pan-cytokeratin)", second.get("name").getAsString());
        assertEquals("#00ff00", second.get("color").getAsString());
        assertEquals("TRITC (fibronectin)", list.get(2).getAsJsonObject().get("name").getAsString());
    }

    @Test
    void channelGivenNoColour_keepsItsName_withTheColourQuPathGaveIt() {
        // QuPath gives a channel created without a colour a default one: written as QuPath shows it
        ImageChannel ch = ImageChannel.getInstance("Channel 1", null);
        JsonObject c = QTraceExporter.channelList(List.of(ch)).get(0).getAsJsonObject();

        assertEquals("Channel 1", c.get("name").getAsString());
        assertEquals(ch.getColor() == null, !c.has("color"));
    }

    @Test
    void noChannels_givesAnEmptyList() {
        assertEquals(0, QTraceExporter.channelList(List.of()).size());
        assertEquals(0, QTraceExporter.channelList(null).size());
    }
}
