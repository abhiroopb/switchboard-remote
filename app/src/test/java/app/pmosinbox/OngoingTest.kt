package app.pmosinbox

import app.pmosinbox.Ongoing.Waiting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switchboard 1.4: the descriptive ongoing notification. */
class OngoingTest {
    private fun w(count: Int, letter: String = "", lines: List<String> = emptyList()) =
        Waiting(count, if (count == 1) "🧳 Trip Planning · question" else "All clear · connected",
            "You pick the Saturday train.", lines, if (count == 1) "a1" else "", "v1", letter, if (letter.isEmpty()) "" else "You book the 9:40 AM")

    @Test fun allClearIsQuietWithNoActions() {
        val s = Ongoing.shown(w(0))
        assertEquals("All clear · connected", s.title)
        assertNull(s.text)
        assertFalse(s.actions)
        assertEquals("Switchboard: all clear", s.publicTitle)
    }

    @Test fun oneQuestionShowsItsTextAndActions() {
        val s = Ongoing.shown(w(1, letter = "a"))
        assertEquals("🧳 Trip Planning · question", s.title)
        assertEquals("You pick the Saturday train.", s.text)
        assertEquals("a1", s.openKey)
        assertTrue(s.later)
        assertEquals("Choose a · You book the 9:40 AM", s.choose)
        assertEquals("Switchboard: 1 waiting", s.publicTitle)
    }

    @Test fun noRecommendationMeansNoChoose() {
        assertNull(Ongoing.shown(w(1)).choose)
    }

    @Test fun severalAreListedWithoutPerItemActions() {
        val s = Ongoing.shown(w(3, lines = listOf("🧳 Trip Planning: train", "🌱 Garden: watering", "", "🛠️ Bike: drop off")))
        assertEquals("Needs you: 3", s.title)
        assertEquals(3, s.lines.size)
        assertEquals("Connected over Tailscale", s.summary)
        assertEquals("", s.openKey)
        assertFalse(s.later)
        assertNull(s.choose)
        assertEquals("Switchboard: 3 waiting", s.publicTitle)
    }

    @Test fun signatureChangesOnlyWithContent() {
        assertEquals(Ongoing.signature(w(1)), Ongoing.signature(w(1)))
        assertNotEquals(Ongoing.signature(w(1)), Ongoing.signature(w(1, letter = "a")))
    }
}
