package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first screen fetched behind the app lock (rt-b3aebf1cc019). */
class FirstLogicTest {
    @Test fun theOneRequestAsksForWhatTheTabsAskFor() {
        val path = FirstLogic.path("today")
        val flags = path.substringAfter('?').split('&')
        assertTrue(path.startsWith("/api/first?list=today&"))
        for (feed in listOf(InboxCache.FEED, TodayApi.FEED)) for (flag in feed.substringAfter('?').split('&')) assertTrue(flag, flag in flags)
        for (flag in listOf("n=50", "activity=1", "timeline=1", "folds=1")) assertTrue(flag, flag in flags)
        assertFalse("a version would read as the list on screen", flags.any { it.startsWith("v=") })
        assertEquals("list=", FirstLogic.path("").substringAfter('?').substringBefore('&'))
    }

    @Test fun aListLeftForAMinuteIsASavedOneAgain() {
        assertFalse("never left", FirstLogic.away(0, 5_000_000))
        assertFalse("a glance at another tab", FirstLogic.away(1_000_000, 1_059_999))
        assertTrue(FirstLogic.away(1_000_000, 1_060_000))
        assertTrue("the clock moved back: nothing is known", FirstLogic.away(1_000_000, 999_999))
    }

    @Test fun nothingNewNeverTurnsOnTheButtonsOfAListMarkedOutOfDate() {
        assertTrue("still out of date", FirstLogic.saved(unchanged = true, here = true, sent = false))
        assertFalse("a good list stands", FirstLogic.saved(unchanged = true, here = false, sent = false))
        assertTrue(FirstLogic.saved(unchanged = false, here = false, sent = true))
        assertFalse("a fresh list replaces an old one", FirstLogic.saved(unchanged = false, here = true, sent = false))
    }

    @Test fun aCopyNeverDrawsOverALaterAnswer() {
        assertTrue("nothing live yet", FirstLogic.newer(1_000, 0))
        assertTrue(FirstLogic.newer(1_000, 999))
        assertFalse(FirstLogic.newer(1_000, 1_000))
        assertFalse(FirstLogic.newer(1_000, 1_500))
    }
}
