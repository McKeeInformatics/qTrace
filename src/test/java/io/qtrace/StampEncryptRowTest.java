package io.qtrace;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The Encrypt row of Validate & Stamp (encrypt.md, lot E2): the choice is made at the stamp. */
class StampEncryptRowTest {

    private static final QTracePlugin SEALS = new QTracePlugin() {
        @Override public boolean sealsRecords() { return true; }
    };
    private static final QTracePlugin OLD = new QTracePlugin() {};

    @Test
    void noRowWithoutTheModuleOrWithoutACertificate() {
        assertFalse(StampEncryptRow.of(null, SEALS).shown());
        assertFalse(StampEncryptRow.of(PayloadCiphersTest.cipher(true, true), null).shown(),
            "a basic record has no certificate to sign its ciphertext");
    }

    @Test
    void checkedAsSettingsSay() {
        StampEncryptRow on = StampEncryptRow.of(PayloadCiphersTest.cipher(true, true), SEALS);
        assertTrue(on.shown() && on.enabled() && on.selected());
        StampEncryptRow off = StampEncryptRow.of(PayloadCiphersTest.cipher(true, false), SEALS);
        assertTrue(off.shown() && off.enabled());
        assertFalse(off.selected());
    }

    @Test
    void greyedOutWithTheReasonWhenEncryptIsNotSetUpHere() {
        StampEncryptRow r = StampEncryptRow.of(PayloadCiphersTest.cipher(false, true), SEALS);
        assertTrue(r.shown());
        assertFalse(r.enabled());
        assertFalse(r.selected(), "never checked when it cannot encrypt");
        assertEquals("Set up Encrypt in Settings > Encrypt.", r.hint());
    }

    @Test
    void greyedOutWithAComplianceThatWouldSignTheSessionInClear() {
        StampEncryptRow r = StampEncryptRow.of(PayloadCiphersTest.cipher(true, true), OLD);
        assertTrue(r.shown());
        assertFalse(r.enabled() || r.selected());
        assertEquals(QTraceI18n.t("stamp.encrypt.oldCompliance"), r.hint());
    }

    @Test
    void aBrokenModuleGreysTheBoxOutInsteadOfBreakingTheStamp() {
        PayloadCipher broken = new PayloadCipher() {
            @Override public boolean ready() { throw new IllegalStateException("keystore locked"); }
            @Override public String notReadyReason() { return null; }
            @Override public boolean encryptByDefault() { return true; }
            @Override public java.util.concurrent.CompletionStage<RecordSealing> prepare(javafx.stage.Window w) { return null; }
        };
        StampEncryptRow r = StampEncryptRow.of(broken, SEALS);
        assertFalse(r.enabled() || r.selected());
        assertEquals("keystore locked", r.hint());
    }

    @Test
    void aOldComplianceRefusesAnEncryptedRecordInsteadOfSigningItInClear() {
        RecordEncryption enc = new RecordEncryption(SealedRecordTest.FAKE);
        assertThrows(UnsupportedOperationException.class,
            () -> OLD.buildCertificate(null, null, null, null, java.util.List.of(), java.util.List.of(), enc));
        assertNull(OLD.buildCertificate(null, null, null, null, java.util.List.of(), java.util.List.of(), null),
            "without encryption, the six-argument hook as before");
    }

    @Test
    void theReasonOfAFailedPreparationIsItsMessage() {
        assertEquals("qtrace.ca is unreachable", ValidationStamper.reason(
            new java.util.concurrent.CompletionException(new java.io.IOException("qtrace.ca is unreachable"))));
        assertEquals("the encryption could not be prepared", ValidationStamper.reason(null));
    }
}
