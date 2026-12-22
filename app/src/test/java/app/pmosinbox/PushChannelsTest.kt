package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The four notification channels (Switchboard 2.0.0). */
class PushChannelsTest {
    @Test fun theLaptopsWordPicksTheChannel() {
        assertEquals(PushChannel.URGENT, PushChannel.of("urgent", "default"))
        assertEquals(PushChannel.NEEDS, PushChannel.of("needs_you", "default"))
        assertEquals(PushChannel.BRIEFINGS, PushChannel.of("briefings", "high"))
        assertEquals(PushChannel.QUIET, PushChannel.of("quiet", "high"))
    }

    @Test fun anUnknownOrMissingWordGoesByPriorityAndNeverToUrgent() {
        for (w in listOf("", "loud", "URGENT ")) {
            assertEquals(PushChannel.NEEDS, PushChannel.of(w, "high"))
            assertEquals(PushChannel.QUIET, PushChannel.of(w, "default"))
            assertEquals(PushChannel.QUIET, PushChannel.of(w, ""))
        }
    }

    @Test fun idsAreNewAndFoldsAreApart() {
        val all = PushChannel.values().toList()
        assertTrue(all.none { it.id in PushChannel.OLD || it.id == InboxWatchService.CH_WATCH })
        assertEquals(4, all.map { it.id }.toSet().size)
        assertEquals(4, all.map { it.group }.toSet().size)
        assertEquals(4, all.map { it.foldId }.toSet().size)
    }

    @Test fun onlyUrgentAndNeedsYouPopUp() {
        assertEquals(listOf(4, 4, 3, 2), PushChannel.values().map { it.importance })
        assertTrue(PushChannel.NEEDS.asks)
        assertFalse(PushChannel.BRIEFINGS.asks)
    }
}
