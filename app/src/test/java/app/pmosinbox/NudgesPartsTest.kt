package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Today and Done (1.9.3, rt-bce441e1aa84). Invented values only. */
class NudgesPartsTest {
    private val travel = NudgesParts.Rule(
        "g-travel", "Travel", "Travel rule", "line", "From your answers Mon Dec 21.", "Used 2 times in Done now.", true,
        "trash", listOf(NudgesLogic.Option("trash", "Tell me, save a copy, then Trash", "Your rule now"),
            NudgesLogic.Option("archive", "Tell me, save a copy, then archive", "Keeps the email in All Mail")),
        "", "")

    @Test fun todayCountsOnlyWhenSomethingNeedsHim() {
        assertEquals("Today · 3", NudgesParts.segment(NudgesParts.TODAY, 3))
        assertEquals("Today", NudgesParts.segment(NudgesParts.TODAY, 0))
        assertEquals("Done", NudgesParts.segment(NudgesParts.DONE, 9))
        assertEquals("Today, 1 thing needs you", NudgesParts.segmentSpoken(NudgesParts.TODAY, 1))
    }

    @Test fun unknownPartFallsBackToToday() {
        assertEquals(NudgesParts.TODAY, NudgesParts.shown(null))
        assertEquals(NudgesParts.TODAY, NudgesParts.shown("rules"))
        assertEquals(NudgesParts.DONE, NudgesParts.shown("done"))
    }

    @Test fun barsScaleToTheBusiestHourAndKeepAnAxis() {
        val bars = listOf(0, 1, 4, 2) + List(20) { 0 }
        val h = NudgesParts.barHeights(bars, 40)
        assertEquals(24, h.size)
        assertEquals(1, h[0])
        assertEquals(40, h[2])
        assertEquals(20, h[3])
        assertEquals(10, h[1])
        assertEquals(listOf(false, false, true, false), NudgesParts.peaks(bars).take(4))
        assertTrue(NudgesParts.barHeights(List(24) { 0 }, 40).all { it == 1 })
    }

    @Test fun ruleSheetSendsOnlyARealChange() {
        assertFalse(NudgesParts.ruleDirty(travel, "trash", "  ", true))
        assertTrue(NudgesParts.ruleDirty(travel, "archive", "", true))
        assertTrue(NudgesParts.ruleDirty(travel, "trash", "Keep trips in the next 2 weeks", true))
        assertTrue(NudgesParts.ruleDirty(travel, "trash", "", false))
        assertEquals("Tell me, save a copy, then Trash", NudgesParts.choiceLabel(travel))
        assertEquals("Tell me, save a copy, then Trash · off", NudgesParts.choiceLabel(travel.copy(on = false)))
        assertNull(NudgesParts.exceptBlocked("short"))
        assertEquals("Keep Except under 200 characters.", NudgesParts.exceptBlocked("x".repeat(201)))
    }

    @Test fun saidLinesAreLiveOnlyAndPlain() {
        assertEquals(NudgesParts.Said(true, "It stays in your Inbox. CoS has it.", true),
            NudgesParts.said(200, "", "It stays in your Inbox. CoS has it."))
        val offline = NudgesParts.said(0, "", "")
        assertFalse(offline.ok)
        assertTrue(offline.text.startsWith("Can't reach the laptop. Nothing changed."))
        val gone = NudgesParts.said(409, "That alert is already answered. Pull down to refresh.", "")
        assertTrue(gone.reload)
        assertEquals("That alert is already answered. Pull down to refresh.", gone.text)
        assertFalse(NudgesParts.said(400, "pick one of the choices", "").reload)
    }

    @Test fun spokenLinesNameWhatIsOnScreen() {
        val g = NudgesParts.Group("g-junk", "Junk", "To Gmail Trash, one count in your digest.", 2, 1, null, "g-junk")
        assertEquals("Junk, 2. To Gmail Trash, one count in your digest. 1 brought back. Opens the list.",
            NudgesParts.groupSpoken(g))
        val a = NudgesParts.Alert("mail|x", "Not you?", "", "2:14 AM MYT", "New sign-in", "Kept in your Inbox.", false, emptyList())
        assertEquals("Not you? New sign-in. Kept in your Inbox. 2:14 AM MYT.", NudgesParts.alertSpoken(a))
        assertEquals("10:00 AM MYT  Interview loop", NudgesParts.calendarText(NudgesParts.CalLine("10:00 AM MYT", "Interview loop")))
    }

    @Test fun doneTodayStillShowsWhenTheLaptopSendsNoGroups() {
        val done = NudgesLogic.Bucket("done", "Done today", "", 36, 0, emptyList(), done = true)
        val test = NudgesLogic.Bucket("testset", "Test set", "", 690, 0, emptyList())
        val (first, rest) = NudgesLogic.splitDone(listOf(test, done))
        assertEquals(listOf(done), NudgesParts.doneFallback(0, "", first))
        assertEquals(emptyList<NudgesLogic.Bucket>(), NudgesParts.doneFallback(3, "", first))   // the group cards show it
        assertEquals(emptyList<NudgesLogic.Bucket>(), NudgesParts.doneFallback(0, "Nothing handled for you yet.", first))
        assertEquals(listOf(test), rest)
    }
}
