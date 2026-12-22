package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachTest {

    @Test
    fun aPageTheLaptopSwitchedOffSaysSoAndAnOlderLaptopSaysItUpdates() {
        assertEquals("Today is switched off on the laptop.", Api.missing("Today is switched off on the laptop."))
        for (said in listOf("", " ", "No such page.")) assertTrue(Api.missing(said).contains("older Switchboard server"))
        assertTrue(Api.Failed("not found", 404).plain().contains("older Switchboard server"))
    }

    private val t0 = 1_800_000_000_000L
    private val min = 60_000L
    private val clear = Reach.State(0, 0)

    /** Polls every minute from [from] for [mins] minutes; returns the final state and every action taken. */
    private fun poll(s0: Reach.State, from: Long, mins: Int, reached: Boolean, online: Boolean = true):
        Pair<Reach.State, List<Reach.Action>> {
        var s = s0
        val acts = mutableListOf<Reach.Action>()
        for (i in 0..mins) {
            val (n, a) = Reach.decide(from + i * min, s, reached, online)
            s = n
            if (a !is Reach.Action.None) acts += a
        }
        return s to acts
    }

    @Test fun noWarningInsideTenMinutes() {
        val (_, acts) = poll(clear, t0, 9, reached = false)
        assertTrue(acts.isEmpty())
    }

    @Test fun warnsOnceAfterTenMinutesOfFailures() {
        val (s, acts) = poll(clear, t0, 40, reached = false)
        assertEquals(1, acts.size)
        assertEquals(10L, (acts[0] as Reach.Action.Warn).minutes)
        assertTrue(s.warnedAt > 0)
    }

    @Test fun backOnceWhenReachedAfterWarning() {
        val (s, _) = poll(clear, t0, 12, reached = false)
        val (s2, a) = Reach.decide(t0 + 13 * min, s, reached = true, phoneOnline = true)
        assertTrue(a is Reach.Action.Back)
        assertEquals(clear, s2)
        assertTrue(Reach.decide(t0 + 14 * min, s2, reached = true, phoneOnline = true).second is Reach.Action.None)
    }

    @Test fun noWarningAfterAFlight() {
        // Eight hours offline, then a few failed polls while Tailscale reconnects, then the laptop answers.
        val (s, acts) = poll(clear, t0, 480, reached = false, online = false)
        assertTrue(acts.isEmpty())
        val (s2, acts2) = poll(s, t0 + 481 * min, 3, reached = false)
        assertTrue(acts2.isEmpty())
        assertTrue(Reach.decide(t0 + 485 * min, s2, reached = true, phoneOnline = true).second is Reach.Action.None)
    }

    @Test fun phoneOfflineRestartsTheCount() {
        val (s, _) = poll(clear, t0, 8, reached = false)
        val (s2, _) = Reach.decide(t0 + 9 * min, s, reached = false, phoneOnline = false)
        val (_, acts) = poll(s2, t0 + 10 * min, 8, reached = false)
        assertTrue(acts.isEmpty())
    }

    @Test fun statusWording() {
        assertEquals("connected", Reach.statusText(t0 + 30_000, t0))
        assertEquals("connected", Reach.statusText(t0 + 30_000, t0, failSince = t0 - 5_000))   // an old miss
        assertEquals("not reaching the laptop · last reached just now", Reach.statusText(t0 + 30_000, t0, t0 + 20_000))
        assertEquals("not reaching the laptop · last reached 5 min ago", Reach.statusText(t0 + 5 * min, t0, t0 + 1_000))
        assertEquals("last reached 5 min ago", Reach.statusText(t0 + 5 * min, t0))
        assertEquals("can't reach the laptop for 3 h", Reach.statusText(t0 + 180 * min, t0))
        assertEquals("2 days", Reach.duration(2 * 24 * 60))
    }

    @Test fun serverDownHasItsOwnWording() {
        assertTrue(Reach.serverBody(12).contains("Switchboard server"))
    }

    // 1.5.2 (the owner, Dec 10 2026: "CoS is working (although at the top it says can't reach the laptop for 35
    // mins)"): only the background watch moved the last-reached time, so a working CoS never cleared the header.

    @Test fun firstAppAnswerClearsTheHeaderAndTheWarning() {
        val (warned, _) = poll(clear, t0, 35, reached = false)
        val lastOk = t0 - min
        val now = t0 + 36 * min
        assertEquals("can't reach the laptop for 37 min", Reach.statusText(now, lastOk))
        val (okAt, s, a) = Reach.answered(now, lastOk, warned)
        assertEquals(now, okAt)
        assertEquals(clear, s)
        assertTrue(a is Reach.Action.Back)
        assertEquals("connected", Reach.statusText(now, okAt))
    }

    @Test fun answerWithoutAWarningIsQuiet() {
        val (failing, _) = poll(clear, t0, 4, reached = false)   // failing, but under 10 min: no warning went out
        val (_, s, a) = Reach.answered(t0 + 5 * min, t0, failing)
        assertEquals(clear, s)
        assertTrue(a is Reach.Action.None)
    }

    @Test fun lastReachedMovesAtMostEveryFiveSeconds() {
        assertEquals(t0, Reach.answered(t0 + 4_000, t0, clear).first)
        assertEquals(t0 + 5_000, Reach.answered(t0 + 5_000, t0, clear).first)
    }

    @Test fun oneQuietRetryBeforeAProblemShows() {
        val q = Reach.QuietRetry()
        assertTrue(!q.failed())   // the first failure after a slow answer retries quietly
        assertTrue(q.failed())    // a second in a row shows
        q.ok()
        assertTrue(!q.failed())   // an answer resets it
    }

    // 1.5.2 (the owner, Dec 10 2026, 7:56 PM PT on 5G: the CoS chat sat on "CoS · Idle" missing 30 minutes of replies).

    @Test fun onlyARequestInFlightTooLongCountsAsStalled() {
        val w = Reach.StreamWatch(70_000)
        assertTrue(!w.stalled(t0))                       // nothing in flight: not stalled
        w.begin(t0)
        assertTrue(!w.stalled(t0 + 55_000))              // still inside its own connect and read limits
        assertTrue(w.stalled(t0 + 71_000))               // past them: reconnect
        assertTrue(!w.stalled(t0 + 80_000))              // once per request
        w.begin(t0 + 81_000); w.end()
        assertTrue(!w.stalled(t0 + 300_000))             // a long wait between tries (backoff) never counts
    }

    // 1.5.6 (rt-6fba775f0425): the ongoing line never says Connecting once the laptop has answered before.
    private val clock = { _: Long -> "8:05 AM" }

    @Test fun watchTextConnectingOnlyBeforeAnyAnswer() {
        assertEquals("Connecting to the inbox…", Reach.watchText(t0, 0L, 0L, "", clock))
        assertEquals("Reconnecting… last connected 8:05 AM", Reach.watchText(t0, t0 - 30 * min, 0L, "", clock))
    }

    @Test fun watchTextReconnectingThenCantReach() {
        assertEquals("Reconnecting… last connected 8:05 AM (SocketTimeoutException)",
            Reach.watchText(t0, t0 - 2 * min, t0 - 2 * min, "SocketTimeoutException", clock))
        assertEquals("Can't reach the laptop for 12 min · last connected 8:05 AM (HTTP 502)",
            Reach.watchText(t0, t0 - 12 * min, t0 - 12 * min, "HTTP 502", clock))
    }
}

