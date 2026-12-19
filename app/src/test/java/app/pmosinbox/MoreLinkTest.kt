package app.pmosinbox

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The More link under a cut option text (1.8.3, rt-d34c2a7ea62e). */
class MoreLinkTest {
    @Test fun showsTwoLinesOnAListCardAndFourOnTheOpenCard() {
        assertEquals(2, MoreLink.lines(compact = true))
        assertEquals(4, MoreLink.lines(compact = false))
    }

    @Test fun cutOnlyWhenTheTextNeedsMoreLinesThanShown() {
        assertTrue(MoreLink.cut(fullLines = 3, shownLines = 2))
        assertFalse(MoreLink.cut(fullLines = 2, shownLines = 2))
        assertFalse(MoreLink.cut(fullLines = 1, shownLines = 2))
        assertTrue(MoreLink.cut(fullLines = 5, shownLines = 4))
        assertFalse(MoreLink.cut(fullLines = 4, shownLines = 4))
    }

    @Test fun guessKeepsTheOldThresholdsForTheFirstFrame() {
        assertTrue(MoreLink.likelyCut("x".repeat(111), compact = true))
        assertFalse(MoreLink.likelyCut("x".repeat(110), compact = true))
        assertTrue(MoreLink.likelyCut("x".repeat(261), compact = false))
        assertFalse(MoreLink.likelyCut("x".repeat(260), compact = false))
        assertTrue(MoreLink.likelyCut("a\nb\nc", compact = true))
        assertFalse(MoreLink.likelyCut("a\nb\nc", compact = false))
    }

    @Test fun labelAndSpokenTextFollowTheState() {
        assertEquals("More", MoreLink.label(open = false))
        assertEquals("Less", MoreLink.label(open = true))
        assertTrue(MoreLink.spoken(false).startsWith("More"))
        assertTrue(MoreLink.spoken(true).startsWith("Less"))
    }

    @Test fun linkSitsCloseUnderTheText() {
        assertTrue("one line's leading, never the old 6 dp inset plus 48 dp band", MoreLink.GAP_DP in 0..4)
    }

    @Test fun touchAreaGrowsToTheTargetCenteredAndStartsAtTheLinksLeftEdge() {
        // A link 40 px wide and 50 px tall at (42, 200) in a 1000 x 400 row, with a 132 px (48 dp at 2.75x) target.
        val a = MoreLink.touchArea(42, 200, 82, 250, 132, 1000, 400)
        assertArrayEquals(intArrayOf(42, 159, 174, 291), a)
        assertEquals(132, a[3] - a[1])
        assertEquals(132, a[2] - a[0])
    }

    @Test fun touchAreaMovesUpToKeepItsFullHeightAtTheRowsBottom() {
        // More is the last line: the row's bottom padding is less than half the growth, so the area moves up.
        val a = MoreLink.touchArea(42, 300, 82, 350, 132, 120, 360)
        assertEquals(42, a[0])
        assertEquals(120, a[2])
        assertEquals(360, a[3])
        assertEquals(228, a[1])
        assertEquals(132, a[3] - a[1])
    }

    @Test fun touchAreaMovesDownAtTheRowsTopAndNeverLeavesTheRow() {
        val top = MoreLink.touchArea(42, 10, 82, 60, 132, 1000, 400)
        assertArrayEquals(intArrayOf(42, 0, 174, 132), top)
        val tiny = MoreLink.touchArea(42, 10, 82, 60, 132, 1000, 80)
        assertArrayEquals(intArrayOf(42, 0, 174, 80), tiny)
    }

    @Test fun touchAreaNeverShrinksABigLink() {
        assertArrayEquals(intArrayOf(10, 20, 300, 200), MoreLink.touchArea(10, 20, 300, 200, 132, 1000, 400))
    }

    /** The regression itself: the option row's More is no Material button, whose padding, minimum width and insets
     *  pushed it about 70 px in from the text with blank space above and below (Abhi, Wed Dec 16 2026). */
    @Test fun optionRowMoreIsNotAMaterialButton() {
        val dir = listOf(File("src/main/java/app/pmosinbox"), File("app/src/main/java/app/pmosinbox")).first { it.isDirectory }
        val src = File(dir, "InboxTab.kt").readText()
        assertFalse(src.contains("Ui.button(host, \"More\""))
        assertTrue(src.contains("moreLink(row, body, lines, ink"))
        val fn = src.substringAfter("private fun moreLink(").substringBefore("/** Buttons that are not choices.")
        assertTrue("no side padding: flush with the option text", fn.contains("setPadding(0, Ui.dp(host, MoreLink.GAP_DP), 0, 0)"))
        assertFalse(fn.contains("MaterialButton"))
        assertTrue("near misses go to More, never to the row's send", fn.contains("row.touchDelegate = android.view.TouchDelegate"))
    }
}
