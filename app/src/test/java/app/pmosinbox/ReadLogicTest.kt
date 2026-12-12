package app.pmosinbox

import app.pmosinbox.ReadLogic.Point
import app.pmosinbox.ReadLogic.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.6.0 (rt-c92591a346dd): the read point, the dashed line and the jump button's count. */
class ReadLogicTest {

    private fun t(id: String, minute: Int, role: String = "assistant") =
        Turn(id, "2026-12-12T12:%02d:00Z".format(minute), role)

    private val chat = listOf(
        t("u1", 0, "user"), t("a1", 1), t("x1", 2, "activity"), t("a2", 3), t("r1", 4, "report"),
        t("a3", 5), t("x2", 6, "activity"), t("a4", 7),
    )

    @Test fun noPointMeansNothingNew() {
        assertNull(ReadLogic.unread(chat, null, hasOlder = true))
        assertEquals(0, ReadLogic.badge(chat, null))
    }

    @Test fun lineSitsAboveTheFirstTurnAfterTheReadOne() {
        val u = ReadLogic.unread(chat, Point("a2", "2026-12-12T12:03:00Z"), false)!!
        assertEquals(4, u.first)            // r1
        assertEquals(3, u.count)            // r1, a3, a4: activity lines never count
        assertEquals("3 new messages", ReadLogic.label(u))
    }

    @Test fun activityAloneIsNotNew() {
        val turns = chat.take(3)   // u1, a1, x1
        assertNull(ReadLogic.unread(turns, Point("a1", "2026-12-12T12:01:00Z"), false))
    }

    @Test fun ownMessagesCountAsRead() {
        val turns = chat + listOf(t("u2", 8, "user"), t("a5", 9))
        val u = ReadLogic.unread(turns, Point("a1", "2026-12-12T12:01:00Z"), false)!!
        assertEquals(9, u.first)   // after his own u2, only a5 is new
        assertEquals("1 new message", ReadLogic.label(u))
        // An Inbox answer echoed into CoS is his too.
        assertNull(ReadLogic.unread(chat + t("i1", 8, "inbox"), Point("a1", "2026-12-12T12:01:00Z"), false))
    }

    @Test fun pointNotInTheListFallsBackToTime() {
        // The turn it named is gone (a phone message replaced by CoS's own copy): its time still places it.
        val u = ReadLogic.unread(chat, Point("gone", "2026-12-12T12:05:30Z"), false)!!
        assertEquals(6, u.first)
        assertEquals(1, u.count)
    }

    @Test fun pointOlderThanTheWindowSaysMore() {
        val turns = chat.drop(1)   // no own message in view
        val u = ReadLogic.unread(turns, Point("old", "2026-12-11T09:00:00Z"), hasOlder = true)!!
        assertEquals(0, u.first)
        assertEquals("More than 5 new", ReadLogic.label(u))
        val all = ReadLogic.unread(turns, Point("old", "2026-12-11T09:00:00Z"), hasOlder = false)!!
        assertEquals("5 new messages", ReadLogic.label(all))
    }

    @Test fun pointWithNoTimeAndNoMatchIsIgnored() {
        assertNull(ReadLogic.unread(chat, Point("gone", ""), false))
    }

    @Test fun nothingAfterTheLastTurn() {
        assertNull(ReadLogic.unread(chat, Point("a4", "2026-12-12T12:07:00Z"), false))
        assertEquals(0, ReadLogic.badge(chat, Point("a4", "2026-12-12T12:07:00Z")))
    }

    @Test fun advanceOnlyMovesForward() {
        val p = Point("a2", "2026-12-12T12:03:00Z")
        assertNull(ReadLogic.advance(chat, p, 1))
        assertNull(ReadLogic.advance(chat, p, 3))
        assertEquals(Point("a3", "2026-12-12T12:05:00Z"), ReadLogic.advance(chat, p, 5))
        assertEquals(Point("a1", "2026-12-12T12:01:00Z"), ReadLogic.advance(chat, null, 1))
        assertNull(ReadLogic.advance(chat, p, -1))
        assertNull(ReadLogic.advance(chat, p, 99))
        assertNull(ReadLogic.advance(listOf(Turn("z", "", "assistant")), null, 0))   // no time: never stored
    }

    @Test fun laterPicksTheNewerPoint() {
        val a = Point("a", "2026-12-12T12:00:00Z")
        val b = Point("b", "2026-12-12T12:05:00.123Z")
        assertEquals(b, ReadLogic.later(a, b))
        assertEquals(b, ReadLogic.later(b, a))
        assertEquals(a, ReadLogic.later(a, null))
        assertEquals(a, ReadLogic.later(null, a))
        assertEquals(a, ReadLogic.later(Point("x", "bad"), a))
        assertEquals(a, ReadLogic.later(a, Point("x", "bad")))
        // A tie keeps this device's point: an activity line shares its reply's time (code review).
        assertEquals(a, ReadLogic.later(a, Point("a-act", "2026-12-12T12:00:00Z")))
    }

    @Test fun workerChatsDoNotCountUserTurnsAsRead() {
        // In a worker's chat a user turn is a CoS steer, not him: the replies before it stay new.
        val turns = listOf(t("a1", 1), t("a2", 2), t("s1", 3, "user"), t("a3", 4))
        val p = Point("a1", "2026-12-12T12:01:00Z")
        assertEquals(1, ReadLogic.unread(turns, p, false, ownIsRead = false)!!.first)
        assertEquals(2, ReadLogic.badge(turns, p, ownIsRead = false))
        assertEquals(3, ReadLogic.unread(turns, p, false, ownIsRead = true)!!.first)
    }

    @Test fun lastSeenNeedsTheTopLinesOnScreen() {
        val tops = intArrayOf(0, 100, 300, 900)
        val heights = intArrayOf(100, 200, 600, 50)
        assertEquals(2, ReadLogic.lastSeen(tops, heights, bottom = 360, need = 40))
        assertEquals(1, ReadLogic.lastSeen(tops, heights, bottom = 330, need = 40))
        assertEquals(3, ReadLogic.lastSeen(tops, heights, bottom = 950, need = 40))
        assertEquals(-1, ReadLogic.lastSeen(tops, heights, bottom = 20, need = 40))
    }

    @Test fun entryScrollPutsTheReadTurnAtTheTop() {
        // A short read turn: it sits at the top (with a small gap).
        assertEquals(992, ReadLogic.entryScroll(readTop = 1000, dividerTop = 1200, viewport = 1600, gap = 8))
        // A long report: the line would fall too low, so the view moves down until the line is 60% of the way.
        assertEquals(3040, ReadLogic.entryScroll(readTop = 1000, dividerTop = 4000, viewport = 1600, gap = 8))
        // The read turn is not loaded: the line near the top.
        assertEquals(492, ReadLogic.entryScroll(readTop = null, dividerTop = 500, viewport = 1600, gap = 8))
        assertEquals(0, ReadLogic.entryScroll(readTop = 0, dividerTop = 4, viewport = 1600, gap = 8))
    }

    @Test fun badgeText() {
        assertEquals("7", ReadLogic.badgeText(7))
        assertEquals("99+", ReadLogic.badgeText(140))
    }
}
