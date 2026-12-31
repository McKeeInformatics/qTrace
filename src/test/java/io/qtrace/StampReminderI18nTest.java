package io.qtrace;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.List;
import java.util.PropertyResourceBundle;

import static org.junit.jupiter.api.Assertions.*;

/** The "wasn't stamped" reminder speaks the workstation's language, like the rest of qTrace. */
class StampReminderI18nTest {

    private static final List<String> KEYS = List.of("stampReminder.title", "stampReminder.header", "stampReminder.content",
        "stampReminder.stamp", "stampReminder.keepUnstamped", "stampReminder.continue", "stampReminder.dontAsk");

    private static PropertyResourceBundle bundle(String name) throws Exception {
        try (InputStream in = StampReminderI18nTest.class.getResourceAsStream("/io/qtrace/i18n/" + name)) {
            return new PropertyResourceBundle(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void everyTextInEnglishAndFrench() throws Exception {
        for (String file : List.of("messages.properties", "messages_fr.properties")) {
            PropertyResourceBundle b = bundle(file);
            for (String k : KEYS) assertFalse(b.getString(k).isBlank(), file + " " + k);
        }
    }

    @Test
    void theHeaderNamesTheImage() throws Exception {
        String en = MessageFormat.format(bundle("messages.properties").getString("stampReminder.header"), "slide.tif");
        String fr = MessageFormat.format(bundle("messages_fr.properties").getString("stampReminder.header"), "slide.tif");
        assertEquals("\"slide.tif\" wasn't stamped", en);
        assertTrue(fr.contains("slide.tif") && !fr.contains("{") && !fr.contains("''"), fr);
    }
}
