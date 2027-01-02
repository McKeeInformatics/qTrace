package io.qtrace;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** When the padlock beside Play / Pause shows, and which one. */
class EncryptBadgeTest {

    private static final PayloadCipher MODULE = (PayloadCipher) java.lang.reflect.Proxy.newProxyInstance(
        PayloadCipher.class.getClassLoader(), new Class<?>[]{PayloadCipher.class}, (p, m, a) -> null);

    private static EncryptBadge.State of(boolean shown, boolean enabled, boolean selected) {
        return EncryptBadge.stateOf(MODULE, new StampEncryptRow(shown, enabled, selected, null));
    }

    @Test
    void onlyWithTheModuleAndAsTheNextStampWillDo() {
        assertEquals(EncryptBadge.State.HIDDEN, EncryptBadge.stateOf(null, StampEncryptRow.NONE));
        assertEquals(EncryptBadge.State.UNAVAILABLE, EncryptBadge.stateOf(MODULE, StampEncryptRow.NONE), "no certificate");
        assertEquals(EncryptBadge.State.UNAVAILABLE, of(true, false, false));
        assertEquals(EncryptBadge.State.LOCKED, of(true, true, true));
        assertEquals(EncryptBadge.State.UNLOCKED, of(true, true, false));
    }
}
