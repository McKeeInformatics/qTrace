package io.qtrace;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import org.junit.jupiter.api.Test;

/**
 * Settings › "Reset all to default": every setting the dialog shows goes back to what a fresh
 * install has. The controls are filled from one list (SettingsFill) at opening and on Reset, so
 * a setting added to the dialog cannot be forgotten by Reset.
 */
class SettingsResetTest {

    private static final String ALL_OFF = "{\"recordAtStartup\":false,\"showPanelAtStartup\":false,"
        + "\"showModuleNewsAtStartup\":false,\"theme\":\"light\",\"uploadReplayLogs\":\"off\","
        + "\"autosaveEnabled\":false,\"promptDetectionNote\":false}";

    @Test
    void defaults_areWhatAFreshInstallHas() {
        QTraceConfig d = QTraceConfig.defaults();
        assertTrue(d.isRecordAtStartup());
        assertTrue(d.isShowPanelAtStartup());
        assertTrue(d.isShowModuleNewsAtStartup());
        assertTrue(d.isAutosaveEnabled());
        assertEquals("dark", d.getTheme());
        assertEquals("full", d.getUploadReplayLogs());
    }

    @Test
    void reset_putsTheStartupBoxesBackOn_andEveryOtherSettingToo() {
        QTraceConfig saved = new com.google.gson.Gson().fromJson(ALL_OFF, QTraceConfig.class);
        SettingsFill fill = new SettingsFill();
        var panel = new SimpleBooleanProperty();
        var news  = new SimpleBooleanProperty();
        var record = new SimpleBooleanProperty();
        var theme = new SimpleStringProperty();
        var logs  = new SimpleStringProperty();
        fill.add(saved, c -> panel.set(c.isShowPanelAtStartup()));
        fill.add(saved, c -> news.set(c.isShowModuleNewsAtStartup()));
        fill.add(saved, c -> record.set(c.isRecordAtStartup()));
        fill.add(saved, c -> theme.set(c.getTheme()));
        fill.add(saved, c -> logs.set(c.getUploadReplayLogs()));
        assertFalse(panel.get(), "filled from the saved config at opening");
        assertEquals("light", theme.get());

        fill.defaults();
        assertTrue(panel.get());
        assertTrue(news.get());
        assertTrue(record.get());
        assertEquals("dark", theme.get());
        assertEquals("full", logs.get());
    }

    /** The dialog fills no control straight from the saved config: only through SettingsFill, which Reset replays. */
    @Test
    void theDialogFillsEveryControlThroughSettingsFill() throws Exception {
        List<String> lines = Files.readAllLines(Path.of("src/main/java/io/qtrace/QTraceSettingsDialog.java"));
        Pattern direct = Pattern.compile("\\.set(Selected|Value)\\(.*\\bcfg\\.(is|get)|equals\\(cfg\\.get");
        List<String> offenders = lines.stream().filter(l -> direct.matcher(l).find()).map(String::strip).toList();
        assertEquals(List.of(), offenders, "fill these through SettingsFill so Reset all to default covers them");
    }
}
