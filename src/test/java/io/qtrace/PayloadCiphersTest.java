package io.qtrace;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.*;

class PayloadCiphersTest {

    static PayloadCipher cipher(boolean ready, boolean byDefault) {
        return new PayloadCipher() {
            @Override public boolean ready() { return ready; }
            @Override public String notReadyReason() { return ready ? null : "Set up Encrypt in Settings > Encrypt."; }
            @Override public boolean encryptByDefault() { return byDefault; }
            @Override public CompletionStage<RecordSealing> prepare(javafx.stage.Window owner) {
                return CompletableFuture.failedFuture(new IllegalStateException("not in a test"));
            }
        };
    }

    @AfterEach
    void clear() {
        PayloadCiphers.clear();
        ModuleEntitlements.setForTest(null);
    }

    @Test
    void noCipherWithoutAModule() {
        ModuleEntitlements.setForTest(Set.of("encrypt"));
        assertNull(PayloadCiphers.entitled());
    }

    @Test
    void theRegisteredCipherIsOfferedWhileItsModuleIsServed() {
        PayloadCipher c = cipher(true, true);
        PayloadCiphers.register("encrypt", c);
        ModuleEntitlements.setForTest(Set.of("encrypt"));
        assertSame(c, PayloadCiphers.entitled());
        ModuleEntitlements.setForTest(Set.of("compliance"));
        assertNull(PayloadCiphers.entitled(), "a module no longer served encrypts nothing");
    }

    @Test
    void aModuleRegisteringTwiceKeepsItsLastCipherAndNullsAreIgnored() {
        ModuleEntitlements.setForTest(Set.of("encrypt"));
        PayloadCipher first = cipher(true, true), again = cipher(false, false);
        PayloadCiphers.register("encrypt", first);
        PayloadCiphers.register("encrypt", again);
        PayloadCiphers.register(null, first);
        PayloadCiphers.register("encrypt", null);
        assertSame(again, PayloadCiphers.entitled());
    }

    @Test
    void listenersHearEachRegistration() {
        List<String> heard = new ArrayList<>();
        PayloadCiphers.onChange("stamp", () -> heard.add("first"));
        PayloadCiphers.onChange("stamp", () -> heard.add("again"));
        PayloadCiphers.register("encrypt", cipher(true, true));
        assertEquals(List.of("again"), heard);
    }
}
