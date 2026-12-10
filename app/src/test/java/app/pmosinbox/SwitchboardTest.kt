package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switchboard 1.2: the handed-over wmux pairing link, and the inbox cookie moved out of the WebView store. */
class SwitchboardTest {
    private val host = "laptop.example-tailnet.ts.net"
    private val secret = "A".repeat(43)

    @Test fun wmuxLinkOnThePairedLaptopIsAccepted() {
        assertTrue(WmuxPair.validLink("https://$host/#pair=$secret", host))
        assertTrue(WmuxPair.validLink("https://$host#pair=$secret", host))
        assertTrue(WmuxPair.validLink("https://$host:443/#pair=abc_DEF-123456789012345", host))
    }

    @Test fun wmuxLinkElsewhereIsRefused() {
        assertFalse(WmuxPair.validLink("https://other.example-tailnet.ts.net/#pair=$secret", host))
        assertFalse(WmuxPair.validLink("https://$host.evil.com/#pair=$secret", host))
        assertFalse(WmuxPair.validLink("https://$host@evil.com/#pair=$secret", host))
        assertFalse(WmuxPair.validLink("http://$host/#pair=$secret", host))
        assertFalse(WmuxPair.validLink("https://$host:8443/#pair=$secret", host))
        assertFalse(WmuxPair.validLink("https://$host/x#pair=$secret", host))
        assertFalse(WmuxPair.validLink("https://$host/?a=b#pair=$secret", host))
        assertFalse(WmuxPair.validLink("https://$host/#pair=short", host))
        assertFalse(WmuxPair.validLink("https://$host/#pair=$secret&x=1", host))
        assertFalse(WmuxPair.validLink("https://$host/#pair=$secret\n", host))
        assertFalse(WmuxPair.validLink("https://$host/#pair=$secret", null))
        assertFalse(WmuxPair.validLink(null, host))
    }

    @Test fun cookieValueIsReadFromHeaderOrStore() {
        assertEquals("abc", CookieMove.valueOf("__Host-pmos_inbox=abc; Max-Age=10; Path=/; Secure; HttpOnly"))
        assertEquals("xyz", CookieMove.valueOf("other=1; __Host-pmos_inbox=xyz"))
        assertNull(CookieMove.valueOf("pmos_inbox=abc"))
        assertNull(CookieMove.valueOf("__Host-pmos_inbox="))
        assertNull(CookieMove.valueOf(null))
        assertNull(CookieMove.valueOf("__Host-pmos_inbox=" + "a".repeat(300)))
    }
}
