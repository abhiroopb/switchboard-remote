package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachTest {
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
        assertEquals("last reached 5 min ago", Reach.statusText(t0 + 5 * min, t0))
        assertEquals("can't reach the laptop for 3 h", Reach.statusText(t0 + 180 * min, t0))
        assertEquals("2 days", Reach.duration(2 * 24 * 60))
    }

    @Test fun serverDownHasItsOwnWording() {
        assertTrue(Reach.serverBody(12).contains("Switchboard server"))
    }
}
