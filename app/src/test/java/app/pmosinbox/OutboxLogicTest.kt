package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The offline queue's rules (Switchboard 1.8.4, rt-24fa529a1991), on invented items. */
class OutboxLogicTest {
    private val now = 1_797_000_000_000L

    private data class L(
        override val title: String = "Message to CoS",
        override val createdAt: Long = 1_797_000_000_000L - 3_600_000L,
        override val state: String = OutboxLogic.QUEUED,
        override val note: String = "",
        override val tries: Int = 0,
        override val nextTryAt: Long = 0L,
        override val doneAt: Long = 0L,
    ) : OutboxLogic.Line

    @Test fun holdsWhenTheLaptopMissedItsLastCheckOrSomethingWaits() {
        assertFalse(OutboxLogic.holdFirst(lastOkAt = now, failSince = 0, waiting = 0))
        assertTrue(OutboxLogic.holdFirst(lastOkAt = now - 60_000, failSince = now - 30_000, waiting = 0))
        assertFalse("answered after the miss", OutboxLogic.holdFirst(lastOkAt = now, failSince = now - 30_000, waiting = 0))
        assertTrue("order: behind what already waits", OutboxLogic.holdFirst(lastOkAt = now, failSince = 0, waiting = 1))
    }

    @Test fun sortsTheLaptopsAnswer() {
        assertEquals("j1", (OutboxLogic.outcome(202, "accepted", "", "j1", 0) as OutboxLogic.Outcome.Sent).resultId)
        assertTrue("again: already taken", OutboxLogic.outcome(200, "accepted", "", "j1", 3) is OutboxLogic.Outcome.Sent)
        // No answer, or not paired: wait, no backoff (the next answer from the laptop starts a run).
        (OutboxLogic.outcome(0, "", "", "", 2) as OutboxLogic.Outcome.Later).let { assertEquals(OutboxLogic.NO_ANSWER_WAIT_MS, it.waitMs) }
        // No answer never counts toward the cap: the laptop may be off for days.
        assertTrue(OutboxLogic.outcome(0, "", "", "", 40) is OutboxLogic.Outcome.Later)
        assertTrue(OutboxLogic.outcome(-1, "", "", "", 0) is OutboxLogic.Outcome.Later)
        // A card that changed or closed meanwhile is never applied: Not sent, in the laptop's words.
        val gone = OutboxLogic.outcome(409, "gone", "That item changed or was answered. Nothing was sent.", "", 0)
        assertEquals("That item changed or was answered. Nothing was sent.", (gone as OutboxLogic.Outcome.NotSent).why)
        assertEquals(OutboxLogic.GONE, (OutboxLogic.outcome(409, "gone", "", "", 0) as OutboxLogic.Outcome.NotSent).why)
        assertTrue(OutboxLogic.outcome(409, "busy", "", "", 0) is OutboxLogic.Outcome.NotSent)
        assertTrue(OutboxLogic.outcome(400, "refused", "That answer has a line that grants something.", "", 0) is OutboxLogic.Outcome.NotSent)
        // Busy, limited, a full CoS outbox, an older server: try again later, with a backoff.
        for ((code, state) in listOf(429 to "limited", 400 to "full", 503 to "failed", 502 to "", 404 to "", 403 to "")) {
            val later = OutboxLogic.outcome(code, state, "", "", 1)
            assertTrue("$code $state", later is OutboxLogic.Outcome.Later)
            assertEquals("$code $state", 60_000L, (later as OutboxLogic.Outcome.Later).waitMs)
        }
        // An answered refusal five times running is flagged, so it never holds up what is behind it (code review).
        val capped = OutboxLogic.outcome(503, "failed", "Try again.", "", OutboxLogic.MAX_ANSWERED_TRIES - 1)
        assertEquals("Try again.", (capped as OutboxLogic.Outcome.NotSent).why)
        assertTrue(OutboxLogic.outcome(404, "", "", "", OutboxLogic.MAX_ANSWERED_TRIES - 1) is OutboxLogic.Outcome.NotSent)
        assertTrue(OutboxLogic.outcome(503, "", "", "", OutboxLogic.MAX_ANSWERED_TRIES - 2) is OutboxLogic.Outcome.Later)
    }

    @Test fun backoffDoublesToFiveMinutes() {
        assertEquals(listOf(30_000L, 60_000L, 120_000L, 240_000L, 300_000L, 300_000L),
            (0..5).map { OutboxLogic.backoff(it) })
    }

    @Test fun sendsInOrderAndWaitsBehindABackoff() {
        val a = L(title = "a", state = OutboxLogic.SENT)
        val b = L(title = "b", nextTryAt = now + 60_000)
        val c = L(title = "c")
        assertNull("b waits, and c waits behind it", OutboxLogic.next(listOf(a, b, c), now, force = false))
        assertSame(b, OutboxLogic.next(listOf(a, b, c), now, force = true))
        assertSame(b, OutboxLogic.next(listOf(a, b, c), now + 60_000, force = false))
        val notSent = L(title = "n", state = OutboxLogic.NOT_SENT)
        assertSame("a refused one never blocks the rest", c, OutboxLogic.next(listOf(notSent, c), now, force = false))
        assertNull(OutboxLogic.next(listOf(a, notSent), now, force = true))
    }

    @Test fun flagsItemsHeldPastSixDays() {
        assertTrue(OutboxLogic.tooOld(L(createdAt = now - OutboxLogic.HELD_MAX_MS - 1), now))
        assertFalse(OutboxLogic.tooOld(L(createdAt = now - OutboxLogic.HELD_MAX_MS + 60_000), now))
        assertFalse(OutboxLogic.tooOld(L(createdAt = 0L, state = OutboxLogic.NOT_SENT), now))
    }

    @Test fun prunesSentAfterTenMinutesAndNotSentAfterAWeek() {
        val sentNew = L(state = OutboxLogic.SENT, doneAt = now - 60_000)
        val sentOld = L(state = OutboxLogic.SENT, doneAt = now - OutboxLogic.SENT_SHOWN_MS - 1)
        val refusedNew = L(state = OutboxLogic.NOT_SENT, doneAt = now - 86_400_000L)
        val refusedOld = L(state = OutboxLogic.NOT_SENT, doneAt = now - OutboxLogic.FLAGGED_KEPT_MS - 1)
        val waiting = L(createdAt = now - 30L * 86_400_000L)
        assertEquals(listOf(sentNew, refusedNew, waiting),
            OutboxLogic.prune(listOf(sentNew, sentOld, refusedNew, refusedOld, waiting), now))
    }

    @Test fun linesAndCounts() {
        val clock = { at: Long -> if (at == now - 3_600_000L) "3:00 PM" else "4:00 PM" }
        assertEquals("Held on the phone since 3:00 PM. It sends when the laptop is back.",
            OutboxLogic.stateLine(L(), now, clock))
        assertEquals("Held on the phone since 3:00 PM. It sends when the laptop is back. Last try: The laptop is busy.",
            OutboxLogic.stateLine(L(tries = 1, note = "The laptop is busy."), now, clock))
        assertEquals("Sending now…", OutboxLogic.stateLine(L(state = OutboxLogic.SENDING), now, clock))
        assertEquals("Sent at 4:00 PM.", OutboxLogic.stateLine(L(state = OutboxLogic.SENT, doneAt = now), now, clock))
        assertEquals("Not sent: ${OutboxLogic.GONE}", OutboxLogic.stateLine(L(state = OutboxLogic.NOT_SENT), now, clock))
        assertEquals("", OutboxLogic.headerCount(emptyList()))
        assertEquals("2 held", OutboxLogic.headerCount(listOf(L(), L(state = OutboxLogic.SENDING), L(state = OutboxLogic.SENT))))
        assertEquals("1 held · 1 not sent", OutboxLogic.headerCount(listOf(L(), L(state = OutboxLogic.NOT_SENT))))
    }

    @Test fun titlesSayWhatAHeldAnswerIsFor() {
        assertEquals("To Nudges: b · Weekly digest", OutboxLogic.titleFor("Sending to Nudges: b · Weekly digest", ""))
        assertEquals("Your answer to Laptop Power · Keep the laptop awake?",
            OutboxLogic.titleFor("Sending your answer to Laptop Power", "Keep the laptop awake?\nMore detail"))
        assertEquals("Close the step for Travel", OutboxLogic.titleFor("Closing the step for Travel", ""))
        assertEquals("Mark done: Pay rent", OutboxLogic.titleFor("Marking done: Pay rent", "Pay rent"))
        assertEquals("Remind me", OutboxLogic.titleFor("Remind me…", ""))
    }

    @Test fun editsKeepTheBoxLimits() {
        assertNull(OutboxLogic.edited("text", "   "))
        assertEquals("hi", OutboxLogic.edited("text", "  hi "))
        assertEquals(2000, OutboxLogic.edited("text", "x".repeat(3000))!!.length)
        assertEquals(4000, OutboxLogic.edited("brief", "x".repeat(5000))!!.length)
    }

    @Test fun oneNotificationPerRun() {
        val quick = L(createdAt = now - 30_000)
        val late = L(title = "Message to CoS", createdAt = now - 3_600_000)
        assertNull("all of it went while he watched", OutboxLogic.summary(listOf(quick), emptyList(), now))
        assertEquals("Sent 1 held item" to "Message to CoS", OutboxLogic.summary(listOf(quick, late), emptyList(), now))
        val refused = L(title = "To Nudges: b", state = OutboxLogic.NOT_SENT, note = "That item changed.")
        assertEquals("1 held item was not sent" to "To Nudges: b: That item changed.",
            OutboxLogic.summary(listOf(late), listOf(refused), now))
    }
}
