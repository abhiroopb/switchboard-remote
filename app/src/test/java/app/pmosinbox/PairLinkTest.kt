package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PairLinkTest {
    @Test fun appLink() {
        val l = PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=8443&code=ABCD2345")!!
        assertEquals("laptop.tail0000.ts.net", l.host)
        assertEquals(8443, l.port)
        assertEquals("https://laptop.tail0000.ts.net:8443/pair?code=ABCD2345", l.pairUrl)
        assertEquals("ABCD-2345", l.shownCode)
    }

    @Test fun browserLink() {
        val l = PairLink.parse("https://laptop.tail0000.ts.net:8443/pair?code=abcd-2345")!!
        assertEquals("ABCD2345", l.code)
        assertEquals(8443, l.port)
    }

    @Test fun encodedHostAndTrailingDot() {
        assertEquals("laptop.tail0000.ts.net",
            PairLink.parse("pmosinbox://pair?host=Laptop.tail0000.ts.net.&port=8443&code=ABCD2345")!!.host)
        assertEquals("laptop.tail0000.ts.net",
            PairLink.parse("pmosinbox://pair?host=laptop%2Etail0000%2Ets%2Enet&port=8443&code=ABCD2345")!!.host)
    }

    @Test fun refusesAnythingOffTheTailnet() {
        assertNull(PairLink.parse("pmosinbox://pair?host=evil.example.com&port=8443&code=ABCD2345"))
        assertNull(PairLink.parse("pmosinbox://pair?host=ts.net&port=8443&code=ABCD2345"))
        assertNull(PairLink.parse("pmosinbox://pair?host=a.ts.net.evil.com&port=8443&code=ABCD2345"))
        assertNull(PairLink.parse("http://laptop.tail0000.ts.net:8443/pair?code=ABCD2345"))
        assertNull(PairLink.parse("https://laptop.tail0000.ts.net:8443/other?code=ABCD2345"))
        assertNull(PairLink.parse("https://user@laptop.tail0000.ts.net:8443/pair?code=ABCD2345"))
    }

    @Test fun refusesBadPortsAndCodes() {
        assertNull(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=0&code=ABCD2345"))
        assertNull(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=x&code=ABCD2345"))
        assertNull(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=8443&code=ABC"))
        assertNull(PairLink.parse("pmosinbox://pair?host=laptop.tail0000.ts.net&port=8443"))
        assertNull(PairLink.parse(null))
        assertNull(PairLink.parse("hello"))
    }

    @Test fun tailnetAddressesOnly() {
        fun v4(vararg b: Int) = ByteArray(4) { b[it].toByte() }
        fun v6(vararg b: Int) = ByteArray(16) { if (it < b.size) b[it].toByte() else 0 }
        org.junit.Assert.assertTrue(tailnetOnly(listOf(v4(100, 66, 191, 18))))
        org.junit.Assert.assertTrue(tailnetOnly(listOf(v4(100, 127, 0, 1), v6(0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0, 0, 1))))
        org.junit.Assert.assertFalse(tailnetOnly(listOf(v4(100, 128, 0, 1))))        // outside 100.64.0.0/10
        org.junit.Assert.assertFalse(tailnetOnly(listOf(v4(100, 66, 191, 18), v4(8, 8, 8, 8))))
        org.junit.Assert.assertFalse(tailnetOnly(listOf(v6(0x20, 0x01, 0xd, 0xb8))))
        org.junit.Assert.assertFalse(tailnetOnly(emptyList()))
    }
}
