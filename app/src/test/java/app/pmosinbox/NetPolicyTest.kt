package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetPolicyTest {
    private val s = 1_000L
    private val min = 60_000L

    @Test fun backoffDoublesFromFiveSecondsToFiveMinutes() {
        val waits = (1..9).map { NetPolicy.backoff(it, saver = false) }
        assertEquals(listOf(5 * s, 10 * s, 20 * s, 40 * s, 80 * s, 160 * s, 5 * min, 5 * min, 5 * min), waits)
    }

    @Test fun batterySaverStartsSlowerAndStopsAtTenMinutes() {
        assertEquals(15 * s, NetPolicy.backoff(1, saver = true))
        assertEquals(10 * min, NetPolicy.backoff(12, saver = true))
        assertTrue((1..12).all { NetPolicy.backoff(it, saver = true) >= NetPolicy.backoff(it, saver = false) })
    }

    @Test fun noFailuresNoWait() {
        assertEquals(0L, NetPolicy.backoff(0, saver = false))
    }

    @Test fun manyFailuresNeverOverflow() {
        assertEquals(NetPolicy.CAP_MS, NetPolicy.backoff(1_000, saver = false))
        assertEquals(NetPolicy.SAVER_CAP_MS, NetPolicy.backoff(Int.MAX_VALUE, saver = true))
    }

    @Test fun openAppCapsStayShort() {
        assertEquals(60 * s, NetPolicy.screenCap(saver = false))
        assertEquals(120 * s, NetPolicy.screenCap(saver = true))
    }

    @Test fun aReturningNetworkWaitsOutTwoMinutesSinceTheLastTry() {
        val t = 10 * min
        assertEquals(0L, NetPolicy.gapLeft(t, lastTryAt = 0L))
        assertEquals(100 * s, NetPolicy.gapLeft(t, lastTryAt = t - 20 * s))
        assertEquals(0L, NetPolicy.gapLeft(t, lastTryAt = t - 121 * s))
        assertEquals(NetPolicy.MIN_GAP_MS, NetPolicy.gapLeft(t, lastTryAt = t + 5 * s))   // a clock step back never waits longer
    }

    @Test fun batterySaverPausesOnlyAfterAQuietPoll() {
        assertEquals(60 * s, NetPolicy.afterOk(saver = true, quiet = true))
        assertEquals(0L, NetPolicy.afterOk(saver = true, quiet = false))
        assertEquals(0L, NetPolicy.afterOk(saver = false, quiet = true))
    }

    @Test fun onlineNeedsAValidatedUnsuspendedNetwork() {
        val good = NetPolicy.Link(internet = true, validated = true, suspended = false)
        val unvalidated = good.copy(validated = false)
        val suspended = good.copy(suspended = true)
        assertTrue(NetPolicy.online(listOf(good), known = true))
        assertFalse(NetPolicy.online(emptyList(), known = true))
        assertFalse(NetPolicy.online(listOf(unvalidated), known = true))
        assertFalse(NetPolicy.online(listOf(suspended), known = true))
        assertTrue(NetPolicy.online(listOf(unvalidated, good), known = true))
    }

    @Test fun nothingKnownCountsAsOnlineSoPushesNeverGoSilent() {
        assertTrue(NetPolicy.online(emptyList(), known = false))
    }

    @Test fun aLaptopAnswerCountsAsOnlineOnANetworkAndroidNeverValidated() {
        val unvalidated = NetPolicy.Link(internet = true, validated = false, suspended = false)
        assertFalse(NetPolicy.online(listOf(unvalidated), known = true, vouched = false))
        assertTrue(NetPolicy.online(listOf(unvalidated), known = true, vouched = true))
    }

    @Test fun anUnvalidatedNetworkIsTriedTwoMinutesApartOrByTheBackoff() {
        val t = 30 * min
        assertEquals(0L, NetPolicy.maybeDue(lastTryAt = 0L, failures = 0, saver = false))   // never tried: now
        assertEquals(t + 2 * min, NetPolicy.maybeDue(t, failures = 1, saver = false))
        assertEquals(t + 5 * min, NetPolicy.maybeDue(t, failures = 9, saver = false))
        assertEquals(t + 10 * min, NetPolicy.maybeDue(t, failures = 9, saver = true))
    }

    @Test fun aLaptopAnswerNeverMakesADeadZoneOrAirplaneModeOnline() {
        val suspended = NetPolicy.Link(internet = true, validated = true, suspended = true)
        assertFalse(NetPolicy.online(listOf(suspended), known = true, vouched = true))
        assertFalse(NetPolicy.online(emptyList(), known = true, vouched = true))
    }

    @Test fun aCutKeepsPartOfTheRun() {
        val b = NetPolicy.Backoff()
        repeat(7) { b.failed(saver = false) }
        b.cut()
        assertEquals(NetPolicy.FAILURES_AFTER_CUT, b.failures)
        assertEquals(80 * s, b.failed(saver = false))   // one failure right after a network change: 80 s, not 5 s or 5 min
        b.ok()
        assertEquals(0, b.failures)
        assertEquals(5 * s, b.failed(saver = false))
        b.cut()
        assertEquals(1, b.failures)   // a short run is never lengthened by a cut
    }

    /**
     * The weak-signal case that ran the Pixel down: mobile data keeps dropping and coming back (a "new" network every
     * 30 s) and every try times out after 20 s. Counts the tries in an hour under NetPolicy, the way
     * InboxWatchService.pause runs it.
     */
    private fun triesInAnHour(flapEveryMs: Long?, saver: Boolean = false): Int {
        val hour = 60 * min
        val timeoutMs = 20 * s
        val b = NetPolicy.Backoff()
        var t = 0L
        var tries = 0
        var lastTry = 0L
        while (t < hour) {
            lastTry = t
            tries++
            t += timeoutMs
            val end = t + b.failed(saver)
            var next = end
            if (flapEveryMs != null) {
                var flap = (t / flapEveryMs + 1) * flapEveryMs
                while (flap < end) {
                    if (NetPolicy.gapLeft(flap, lastTry) == 0L) { b.cut(); next = flap; break }
                    flap += flapEveryMs
                }
            }
            t = next
        }
        return tries
    }

    @Test fun aSteadyOutageSettlesToATryEveryFiveMinutes() {
        val tries = triesInAnHour(flapEveryMs = null)
        assertTrue("tries $tries", tries <= 18)
    }

    @Test fun aFlappingSignalGetsAtMostAboutOneTryEveryTwoMinutes() {
        val tries = triesInAnHour(flapEveryMs = 30 * s)
        assertTrue("tries $tries", tries <= 40)
    }

    @Test fun batterySaverTriesLessThanNormal() {
        assertTrue(triesInAnHour(null, saver = true) < triesInAnHour(null, saver = false))
    }
}
