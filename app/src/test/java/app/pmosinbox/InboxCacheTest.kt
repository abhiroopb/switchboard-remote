package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxCacheTest {
    private val now = 1_797_000_000_000L

    @Test fun roundTrip() {
        val text = InboxCache.encode(now - 5_000, """{"version":"v1","asks":[]}""")
        assertEquals(now - 5_000 to """{"version":"v1","asks":[]}""", InboxCache.decode(text, now))
    }

    @Test fun bodyMayHoldNewlines() {
        val body = "{\"a\":\"x\ny\"}"
        assertEquals(body, InboxCache.decode(InboxCache.encode(now, body), now)?.second)
    }

    @Test fun damagedOldOrFutureFilesAreNotShown() {
        assertNull(InboxCache.decode(null, now))
        assertNull(InboxCache.decode("", now))
        assertNull(InboxCache.decode("{\"version\":\"v\"}", now))            // no time line
        assertNull(InboxCache.decode("abc\n{}", now))                           // time is not a number
        assertNull(InboxCache.decode("${now}\nnot json", now))
        assertNull(InboxCache.decode("${now + 3_600_000}\n{}", now))           // a clock that jumped back
        assertNull(InboxCache.decode("${now - InboxCache.MAX_AGE_MS - 1}\n{}", now))
        assertEquals(now - InboxCache.MAX_AGE_MS to "{}", InboxCache.decode("${now - InboxCache.MAX_AGE_MS}\n{}", now))
    }

    @Test fun feedAsksForTheLiteList() {
        assertEquals("/api/inbox?lite=1&details=1&brief=1&groups=1&tabs=1&tabs3=1", InboxCache.FEED)
    }

    @Test fun cardPathEncodesTheKey() {
        assertEquals("/api/inbox/card?details=1&brief=1&key=q%3Art-0123456789ab%3Aq2", InboxCache.cardPath("q:rt-0123456789ab:q2"))
        assertEquals("/api/inbox/card?details=1&brief=1&key=a+b%26c%3Dd", InboxCache.cardPath("a b&c=d"))
    }

    @Test fun onlyACutCardWithoutAWholeCopyIsFetched() {
        assertTrue(InboxCache.needsWhole(true, null, "3"))
        assertTrue(InboxCache.needsWhole(true, "2", "3"))      // the card changed since its whole copy came
        assertFalse(InboxCache.needsWhole(true, "3", "3"))
        assertFalse(InboxCache.needsWhole(false, null, "3"))   // a whole card (older laptop, or nothing was cut)
    }

    @Test fun clearSavedRemovesEveryList() {
        val dir = java.nio.file.Files.createTempDirectory("sb-cache").toFile()
        try {
            for (name in InboxCache.SAVED + "keep.json") java.io.File(dir, name).writeText("{}")
            InboxCache.clearSaved(dir)
            assertEquals(listOf("keep.json"), dir.list()!!.toList())
            InboxCache.clearSaved(dir)   // nothing left to remove: no error
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun lines() {
        assertEquals("Refreshing. This is the list from 9:41 AM.", InboxCache.refreshingLine("9:41 AM"))
        assertTrue(InboxCache.refreshingLine("").startsWith("Refreshing."))
        assertTrue(InboxCache.wholeLine(true).contains("Tap to try again"))
        assertEquals("Loading the full card…", InboxCache.wholeLine(false))
    }

    /** 1.8.2 (rt-8bb0f835075c): the Workers lists keep a day, and Forget, a revoke and a new pairing clear them too. */
    @Test fun workersListsKeepADayAndClearWithTheRest() {
        val w = InboxCache.WORKERS_MAX_AGE_MS
        assertEquals(now - w to "{}", InboxCache.decode("${now - w}\n{}", now, w))
        assertNull(InboxCache.decode("${now - w - 1}\n{}", now, w))
        assertEquals(now - 2 * w to "{}", InboxCache.decode("${now - 2 * w}\n{}", now))   // the Inbox keeps 3 days
        assertTrue(InboxCache.WORKERS_FILE in InboxCache.SAVED)
        assertTrue(InboxCache.WORKERS_FILE + ".tmp" in InboxCache.SAVED)
    }
}
