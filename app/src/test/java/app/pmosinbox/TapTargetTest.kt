package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TapTargetTest {
    private val cards = listOf(
        TapTarget.Card("al:1797143473921", ""),
        TapTarget.Card("q:rt-0123456789ab:q2", "rt-0123456789ab"),
        TapTarget.Card("d:task:rt-0123456789ab", "rt-0123456789ab"),
        TapTarget.Card("d:task:rt-aaaaaaaaaaaa", "rt-aaaaaaaaaaaa"),
    )

    @Test fun alertOpensItsOwnCard() {
        assertEquals("al:1797143473921", TapTarget.pick(cards, "al:1797143473921"))
    }

    @Test fun aBriefingPushOpensTheBriefing() {
        assertEquals("quiet:briefing:2030-06-11:am", TapTarget.clean("quiet:briefing:2030-06-11:am"))
        assertEquals("", TapTarget.clean("quiet:briefing:../x"))
        assertEquals("", TapTarget.clean("quiet:nudges:2030-06-11"))
    }

    @Test fun anAdminApprovalOpensItsOwnCard() {
        val key = "o:cd-0123456789"
        assertEquals(key, TapTarget.pick(cards + TapTarget.Card(key, ""), key))
        assertEquals("", TapTarget.clean("o:cd-01234"))
    }

    @Test fun taskOpensTheAskBeforeTheReport() {
        assertEquals("q:rt-0123456789ab:q2", TapTarget.pick(cards, "task:rt-0123456789ab"))
        assertEquals("d:task:rt-aaaaaaaaaaaa", TapTarget.pick(cards, "task:rt-aaaaaaaaaaaa"))
    }

    @Test fun goneOrUnknownOpensNothing() {
        assertNull(TapTarget.pick(cards, "al:42"))
        assertNull(TapTarget.pick(cards, "task:rt-bbbbbbbbbbbb"))
        assertNull(TapTarget.pick(cards, "q:rt-0123456789ab:q2"))   // only keys a push may carry
        assertNull(TapTarget.pick(cards, ""))
    }

    @Test fun cleanKeepsOnlyKnownShapes() {
        assertEquals("al:5", TapTarget.clean(" al:5 "))
        assertEquals("task:rt-0123456789ab", TapTarget.clean("task:rt-0123456789ab"))
        assertEquals("msg:gmail:0123456789abcdef", TapTarget.clean("msg:gmail:0123456789abcdef"))
        for (bad in listOf("al:", "al:5x", "task:rt-XYZ", "task:rt-0123456789abc", "t:abc", "msg:gmail:xyz", "msg:sms:0123456789abcdef", null)) {
            assertEquals(bad.toString(), "", TapTarget.clean(bad))
        }
    }

    @Test fun goneLinesNameWhatLeft() {
        assertTrue(TapTarget.goneLine("al:1").contains("alert"))
        assertTrue(TapTarget.goneLine("task:rt-0123456789ab").contains("task"))
    }

    @Test fun requestCodesDifferPerEventAndStayClearOfFixedCodes() {
        val a = TapTarget.requestCode(1797143473921L)
        val b = TapTarget.requestCode(1797150793945L)
        assertNotEquals(a, b)
        assertTrue(a >= 1_000 && b >= 1_000)
        assertTrue(TapTarget.requestCode(-5L) >= 1_000)
    }
}
