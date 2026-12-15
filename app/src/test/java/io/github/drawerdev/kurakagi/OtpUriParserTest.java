package io.github.drawerdev.kurakagi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;

import io.github.drawerdev.kurakagi.core.OtpUriParser;
import io.github.drawerdev.kurakagi.storage.Account;

import org.junit.Test;

/** Which otpauth:// types can be added: TOTP only, and HOTP is refused with its own exception. */
public class OtpUriParserTest {

    private static final String REST = "/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example";

    private static void assertHotpRefused(String uri) {
        try {
            OtpUriParser.parse(uri);
        } catch (OtpUriParser.HotpNotSupportedException expected) {
            return;
        }
        fail("HOTP URI was accepted: " + uri);
    }

    @Test
    public void hotpIsRefused() {
        assertHotpRefused("otpauth://hotp" + REST + "&counter=5");
        assertHotpRefused("otpauth://hotp" + REST);
        assertHotpRefused("OTPAUTH://HOTP" + REST + "&counter=0");
        assertHotpRefused("otpauth://hotp?secret=JBSWY3DPEHPK3PXP&counter=0");
    }

    @Test
    public void totpIsStillAccepted() {
        Account account = OtpUriParser.parse("otpauth://totp" + REST);
        assertEquals("alice", account.getLabel());
        assertEquals("JBSWY3DPEHPK3PXP", account.getSecret());
        assertEquals("alice", OtpUriParser.parse("OTPAUTH://TOTP" + REST).getLabel());
    }

    @Test
    public void otherTypesAreNotReportedAsHotp() {
        try {
            OtpUriParser.parse("otpauth://motp" + REST);
            fail("Unknown OTP type was accepted");
        } catch (IllegalArgumentException e) {
            assertFalse(e instanceof OtpUriParser.HotpNotSupportedException);
        }
    }
}
