package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** rt-001308af7ada: one 401 no longer unpairs the phone. */
class RefusalsTest {

    @Test fun oneRefusalNeverUnpairs() {
        val (s, drop) = Refusals.refused(1_000, Refusals.State())
        assertFalse(drop)
        assertEquals(1, s.count)
    }

    @Test fun threeQuickRefusalsDoNotUnpair() {
        var s = Refusals.State()
        var drop = false
        for (t in listOf(0L, 5_000L, 15_000L)) { val r = Refusals.refused(t, s); s = r.first; drop = r.second }
        assertFalse("three refusals inside 2 minutes keep the pairing", drop)
    }

    @Test fun threeRefusalsOverTwoMinutesUnpair() {
        var s = Refusals.State()
        var drop = false
        for (t in listOf(0L, 60_000L, 120_000L)) { val r = Refusals.refused(t, s); s = r.first; drop = r.second }
        assertTrue(drop)
    }

    @Test fun longSpanButOnlyTwoRefusalsKeeps() {
        val (s1, _) = Refusals.refused(0, Refusals.State())
        val (_, drop) = Refusals.refused(600_000, s1)
        assertFalse(drop)
    }

    @Test fun anAnswerInBetweenStartsOver() {
        var s = Refusals.refused(0, Refusals.State()).first
        s = Refusals.refused(60_000, s).first
        s = Refusals.answered()
        val (after, drop) = Refusals.refused(130_000, s)
        assertFalse(drop)
        assertEquals(1, after.count)
        assertEquals(130_000L, after.firstAt)
    }
}
