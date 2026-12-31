package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BriefCardTest {

    @Test fun nothingInItIsNull() {
        assertNull(BriefCard.of("", " ", listOf("", "  "), "", "", ""))
    }

    @Test fun detailsOnlyStillDraws() {
        val b = BriefCard.of("", "", emptyList(), "", "", "Tests pass.")!!
        assertFalse(b.hasTop)
        assertEquals("Tests pass.", b.details)
    }

    @Test fun bulletsTrimmedAndAllShown() {
        val b = BriefCard.of("T", "S", listOf(" a ", "", "b", "c", "d", "e"), " n ", "", "")!!
        assertEquals(listOf("a", "b", "c", "d", "e"), b.happened)
        assertEquals("n", b.next)
        assertTrue(b.hasTop)
    }

    @Test fun verbatimKeepsLeadingSpaces() {
        val b = BriefCard.of("", "", emptyList(), "", "  git log\n", "")!!
        assertEquals("  git log", b.verbatim)
    }

    @Test fun spokenReadsTheTopInOrder() {
        val b = BriefCard.of("Archive these?", "Nine newsletters.", listOf("Labelled them."), "Say yes.", "", "x")!!
        assertEquals("Archive these? Nine newsletters. What happened: Labelled them. Next step: Say yes.",
            BriefCard.spoken(b))
    }

    @Test fun foldIsNamedOnceForTalkBack() {
        assertEquals("Details", BriefCard.foldSpoken("Details", false))
        assertEquals("Hide details", BriefCard.foldSpoken("Details", true))
        assertTrue(BriefCard.HEADING_SP >= 18f)
    }
}
