package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The six notification channels (Switchboard 2.0.0). */
class PushChannelsTest {
    @Test fun theLaptopsWordPicksTheChannel() {
        assertEquals(PushChannel.WAKE, PushChannel.of("wake", "default"))
        assertEquals(PushChannel.URGENT, PushChannel.of("urgent", "default"))
        assertEquals(PushChannel.NEEDS, PushChannel.of("needs_you", "default"))
        assertEquals(PushChannel.BRIEFINGS, PushChannel.of("briefings", "high"))
        assertEquals(PushChannel.QUIET, PushChannel.of("quiet", "high"))
    }

    @Test fun anUnknownOrMissingWordGoesByPriorityAndNeverToUrgentOrWakeMe() {
        for (w in listOf("", "loud", "URGENT ")) {
            assertEquals(PushChannel.NEEDS, PushChannel.of(w, "high"))
            assertEquals(PushChannel.QUIET, PushChannel.of(w, "default"))
            assertEquals(PushChannel.QUIET, PushChannel.of(w, ""))
        }
    }

    @Test fun idsAreNewAndFoldsAreApart() {
        val all = PushChannel.values().toList()
        assertTrue(all.none { it.id in PushChannel.OLD || it.id == InboxWatchService.CH_WATCH })
        assertEquals(6, all.map { it.id }.toSet().size)
        assertEquals(6, all.map { it.group }.toSet().size)
        assertEquals(6, all.map { it.foldId }.toSet().size)
    }

    @Test fun aTestSaysWhyItMayBeSilent() {
        fun note(c: PushChannel = PushChannel.URGENT, allowed: Boolean = true, level: Int = 4, dnd: Boolean = false, silent: Boolean = false) =
            PushChannel.testNote(c, allowed, level, dnd, silent)
        assertEquals("", note())
        assertTrue(note(allowed = false).startsWith("Notifications are off"))
        assertTrue(note(level = 0).contains("is off in Android"))
        assertTrue(note(level = 2).contains("silent in Android"))
        assertTrue(note(dnd = true).startsWith("Do Not Disturb"))
        assertTrue(note(silent = true).startsWith("The phone is on silent"))
        assertTrue(note(PushChannel.WAKE, dnd = true).startsWith("Do Not Disturb"))
        for (silent in listOf(false, true)) assertEquals("once he lets it through", "Do Not Disturb is on, and Wake me gets through it.",
            PushChannel.testNote(PushChannel.WAKE, true, 4, true, silent, passes = true))
        assertTrue(PushChannel.wakeLine(true).startsWith("On.") && PushChannel.wakeLine(false).startsWith("Off."))
        assertEquals("", note(PushChannel.QUIET, level = 2, dnd = true))
    }

    @Test fun onlyWakeMeUrgentNeedsYouAndPromptsPopUp() {
        assertEquals(listOf(4, 4, 4, 3, 2, 4), PushChannel.values().map { it.importance })
        assertTrue(PushChannel.WAKE.asks)
        assertTrue(PushChannel.NEEDS.asks)
        assertFalse(PushChannel.BRIEFINGS.asks)
        assertTrue(PushChannel.PROMPTS.asks && PushChannel.PROMPTS.buzz != PushChannel.URGENT.buzz)
        assertTrue("its own sound", java.io.File("src/main/res/raw/prompt.wav").length() in 1_000..60_000)
        assertTrue("never through Do Not Disturb", java.io.File("src/main/java/app/pmosinbox").listFiles()!!.none { it.readText().contains("setBypassDnd") })
    }
}
