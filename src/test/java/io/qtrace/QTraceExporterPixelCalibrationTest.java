package io.qtrace;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import qupath.lib.images.servers.PixelCalibration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The image's pixel size, as QuPath's Image tab shows it, goes into the record: a Materials &
 * Methods cannot describe a measurement in µm without it, and a pixel size changed by hand
 * changes every area and distance measured after.
 */
class QTraceExporterPixelCalibrationTest {

    @Test
    void calibratedImage_recordsPixelSizeInMicrons() {
        PixelCalibration cal = new PixelCalibration.Builder()
                .pixelSizeMicrons(0.1625, 0.1625)
                .build();

        JsonObject c = QTraceExporter.pixelCalibration(cal, 40.0);

        assertTrue(c.get("calibrated").getAsBoolean());
        assertEquals(0.1625, c.get("pixel_width_um").getAsDouble(), 1e-12);
        assertEquals(0.1625, c.get("pixel_height_um").getAsDouble(), 1e-12);
        assertEquals(40.0, c.get("magnification").getAsDouble(), 1e-12);
        assertFalse(c.has("z_spacing_um"), "a 2D image has no z spacing to report");
    }

    @Test
    void zStack_recordsItsZSpacing() {
        PixelCalibration cal = new PixelCalibration.Builder()
                .pixelSizeMicrons(0.25, 0.25)
                .zSpacingMicrons(1.5)
                .build();

        JsonObject c = QTraceExporter.pixelCalibration(cal, Double.NaN);

        assertEquals(1.5, c.get("z_spacing_um").getAsDouble(), 1e-12);
        assertFalse(c.has("magnification"), "an unknown magnification is left out, never written as NaN");
    }

    @Test
    void uncalibratedImage_saysSo_withoutInventingASize() {
        JsonObject c = QTraceExporter.pixelCalibration(PixelCalibration.getDefaultInstance(), Double.NaN);

        assertFalse(c.get("calibrated").getAsBoolean());
        assertFalse(c.has("pixel_width_um"));
        assertFalse(c.has("pixel_height_um"));
    }
}
