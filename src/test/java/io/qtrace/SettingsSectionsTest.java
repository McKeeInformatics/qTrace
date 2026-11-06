package io.qtrace;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SettingsSectionsTest {

    private static SettingsSection page(String id) {
        return new SettingsSection() {
            @Override public String id() { return id; }
            @Override public String title() { return id.toUpperCase(); }
            @Override public javafx.scene.Node content() { return null; }
        };
    }

    @AfterEach
    void clear() {
        SettingsSections.clear();
        ModuleEntitlements.setForTest(null);
    }

    @Test
    void noPageWithoutAModule() {
        assertEquals(List.of(), SettingsSections.create());
    }

    @Test
    void pagesComeInRegistrationOrderAndOnlyForServedModules() {
        SettingsSections.register("encrypt", () -> page("encrypt"));
        SettingsSections.register("security", () -> page("security"));
        ModuleEntitlements.setForTest(Set.of("encrypt", "security"));
        assertEquals(List.of("encrypt", "security"), SettingsSections.create().stream().map(SettingsSection::id).toList());
        ModuleEntitlements.setForTest(Set.of("security"));
        assertEquals(List.of("security"), SettingsSections.create().stream().map(SettingsSection::id).toList());
    }

    @Test
    void aFailingPageNeverKeepsTheUserFromSettings() {
        ModuleEntitlements.setForTest(Set.of("encrypt", "other"));
        SettingsSections.register("encrypt", () -> { throw new IllegalStateException("broken"); });
        SettingsSections.register("other", () -> page("other"));
        assertEquals(List.of("other"), SettingsSections.create().stream().map(SettingsSection::id).toList());
    }

    @Test
    void registeringAgainReplacesTheModulesPage() {
        ModuleEntitlements.setForTest(Set.of("encrypt"));
        SettingsSections.register("encrypt", () -> page("old"));
        SettingsSections.register("encrypt", () -> page("encrypt"));
        SettingsSections.register(null, () -> page("x"));
        SettingsSections.register("encrypt", null);
        assertEquals(List.of("encrypt"), SettingsSections.create().stream().map(SettingsSection::id).toList());
    }
}
