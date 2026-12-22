package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tables in a message (2.0.0, rt-7a982e06ed4a), on invented text. */
class TableLogicTest {
    private fun tables(s: String) = TableLogic.split(s).filterIsInstance<TableLogic.Piece.Table>()

    @Test fun aTableStandsBetweenItsText() {
        val got = TableLogic.split("Three trains:\n\n| Train | Leaves |\n|---|--:|\n| Fern | 9:10 |\n| **Alder** | 9:40 |\n\nPick one.")
        assertEquals(3, got.size)
        assertEquals("Three trains:", (got[0] as TableLogic.Piece.Text).markdown)
        val t = got[1] as TableLogic.Piece.Table
        assertEquals(listOf("Train", "Leaves"), t.head)
        assertEquals(listOf(listOf("Fern", "9:10"), listOf("**Alder**", "9:40")), t.rows)
        assertEquals(listOf(TableLogic.Align.START, TableLogic.Align.END), t.align)
        assertEquals("Pick one.", (got[2] as TableLogic.Piece.Text).markdown)
    }

    @Test fun textWithNoTableComesBackAsItWas() {
        for (s in listOf("", "Plain words\r\n\r\n- one\n- two", "a | b", "| not a table |", "| a | b |\nno dashes", "| a | b |\n|---|",
                "```\n| a | b |\n|---|---|\n| 1 | 2 |\n```", "| a | b |\n|---|--x|\n| 1 | 2 |"))
            assertEquals(listOf(TableLogic.Piece.Text(s)), TableLogic.split(s))
    }

    @Test fun aTableAfterAFenceIsStillATable() {
        assertTrue(TableLogic.has("```\ncode\n```\n| a | b |\n|---|---|\n| 1 | 2 |"))
        assertFalse(TableLogic.has("```\n| a | b |\n|---|---|\n"))
    }

    @Test fun noCellIsEverDropped() {
        val t = tables("| a | b |\n|:-:|---|\n| 1 |\n| 1 | 2 | 3 |\n| | x |")[0]
        assertEquals(listOf("a", "b", ""), t.head)
        assertEquals(listOf(listOf("1", "", ""), listOf("1", "2", "3"), listOf("", "x", "")), t.rows)
        assertEquals(3, t.align.size)
        assertEquals(TableLogic.Align.CENTER, t.align[0])
    }

    @Test fun aPipeAfterABackslashIsText() {
        assertEquals(listOf("a|b", "`c|d`", "e\\*"), TableLogic.cells("| a\\|b | `c\\|d` | e\\* |"))
        assertEquals(listOf("x", "y"), TableLogic.cells("x | y"))
    }

    @Test fun aCellKeepsItsFirstCharacter() {
        for (s in listOf(">90%", "> 5 min", "- 5", "+ 3", "# 1 pick", "1) first", "---"))
            assertEquals(s, TableLogic.words(s).text)
        assertEquals("Alder", TableLogic.words("**Alder**").text)
    }

    @Test fun oneCapForTheWholeText() {
        val one = "| a | b |\n|---|---|\n" + "| 1 | 2 |\n".repeat(TableLogic.MAX_CELLS / 4) + "\n"
        assertEquals(1, tables(one + one).size)
        assertTrue(TableLogic.split(one + one).last() is TableLogic.Piece.Text)
    }

    @Test fun aShortReportShowsWhole() {
        assertTrue(TableLogic.short("Done.\n\n| a | b |\n|---|---|\n| 1 | 2 |"))
        assertFalse(TableLogic.short("| a | b |\n|---|---|\n" + "| 1 | 2 |\n".repeat(6)))
        assertFalse(TableLogic.short("x".repeat(401)))
    }

    @Test fun twoTablesInARowStayApart() {
        assertEquals(2, tables("| a | b |\n|---|---|\n| 1 | 2 |\n\n| c | d |\n|---|---|\n| 3 | 4 |").size)
    }

    @Test fun aHugeTableKeepsThePlainDrawing() {
        val s = "| a | b |\n|---|---|\n" + "| 1 | 2 |\n".repeat(TableLogic.MAX_CELLS)
        assertEquals(listOf(TableLogic.Piece.Text(s)), TableLogic.split(s))
    }

    @Test fun columnsFitThePageWhenTheyCan() {
        assertEquals(listOf(50, 80), TableLogic.widths(listOf(50, 80), 300, 100))
        val w = TableLogic.widths(listOf(60, 900), 300, 100)
        assertEquals(60, w[0])                                   // a short column keeps its words on one line
        assertTrue(w.sum() <= 300 && w[1] >= 230)
        assertTrue(TableLogic.widths(listOf(500, 500, 500), 330, 100).let { it.sum() <= 330 && it.all { x -> x >= 100 } })
    }

    @Test fun tooManyColumnsScrollInsteadOfSquashing() {
        val w = TableLogic.widths(listOf(400, 400, 50, 400), 300, 100)
        assertTrue(w.sum() > 300)
        assertEquals(listOf(180, 180, 50, 180), w)
        assertTrue(TableLogic.widths(listOf(400), 0, 100).all { it > 0 })
    }

    @Test fun readAloudGoesOnThroughTheTable() {
        val t = tables("| Train | Leaves | |\n|---|---|---|\n| **Fern** | 9:10 | x |\n| | | |\n| Alder | | [map](https://example.test) |")[0]
        assertEquals("Train: Fern, Leaves: 9:10, x.\nTrain: Alder, map.", TableLogic.aloud(t))
        assertEquals("Train: Alder, map.", TableLogic.aloud(t, 1))
        assertEquals("Train | Leaves | \nFern | 9:10 | x\n |  | \nAlder |  | map", TableLogic.copied(t))
        assertEquals("trains today.\nTrain: Fern.", ReadAloudLogic.pick("Two trains today.", 4, 10, "Train: Fern."))
        assertEquals("Two trains go out today", ReadAloudLogic.pick("Two trains go out today.", 0, 23, "Train: Fern."))
        assertEquals("trains today.", ReadAloudLogic.pick("Two trains today.", 4, 10))
    }

    @Test fun aCellSaysItsColumn() {
        assertEquals("Leaves: 9:10", TableLogic.spoken("Leaves", "9:10"))
        assertEquals("Leaves: empty", TableLogic.spoken("Leaves", ""))
        assertEquals("9:10", TableLogic.spoken("", "9:10"))
    }
}
