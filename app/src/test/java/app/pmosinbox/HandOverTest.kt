package app.pmosinbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A card he hands over closes, and a drag a table can't use turns the card (build 40, rt-5400e1978211). */
class HandOverTest {
    private fun src(n: String) = java.io.File("src/main/java/app/pmosinbox/$n").readText().replace("\r\n", "\n")

    @Test fun tryAgainTakesTheItemOffToDo() {
        for (id in listOf("again", "job-retry")) {
            assertTrue(id, TodayLogic.leaves(id, typed = false, handled = false) && TodayLogic.retries(id) && TodayLogic.hands(id))
            assertFalse("$id on a handled row", TodayLogic.leaves(id, typed = false, handled = true))
        }
        assertFalse("done with is something else", TodayLogic.retries(TodayLogic.HANDLED))
    }

    @Test fun oneAWorkerGetsClosesAndStaysOnThePage() {
        for (id in listOf("do_it", "reply", "track", "calendar", "real", "check")) { assertTrue(id, TodayLogic.hands(id)); assertFalse(id, TodayLogic.leaves(id, typed = false, handled = false)) }
        // These answer on the card itself.
        for (id in listOf("not-me", "todo", "remind", "else", "")) assertFalse(id, TodayLogic.hands(id))
        assertTrue(src("TodayTab.kt").contains("stays = answers.pending[key]?.let { !it.closes && !it.hands } == true"))
    }

    @Test fun itIsNotShownAsDoneAndComesBackWithWhy() {
        assertTrue(src("TodayTab.kt").contains("ActionSheet.hides(i) && !ActionSheet.handed(i)"))
        val no = src("ActionSheet.kt").substringAfter("fun no(line: String").substringBefore("if (where.stale")
        assertTrue(no.contains("gone.remove(i.key)") && no.contains("back(i, if (sure) \"Not saved. \$line\" else line)"))
    }

    @Test fun aDragATableCanNotUseTurnsTheCard() {
        assertTrue("right, at its left edge", MoveLogic.passes(60f, 5f, 16, more = false))
        assertTrue("left, at its right edge", MoveLogic.passes(-60f, 5f, 16, more = false))
        assertFalse("the table can go that way", MoveLogic.passes(60f, 5f, 16, more = true))
        assertFalse("up or down", MoveLogic.passes(20f, 40f, 16, more = false))
        assertFalse("not a drag yet", MoveLogic.passes(4f, 0f, 16, more = false))
        assertFalse("a thumb that rolls", MoveLogic.passes(10f, 0f, 16, more = false))
    }

    @Test fun oneTheLaptopMovedShowsInItsNewPlace() {
        val todo = TodayLogic.Tier.TODO
        assertTrue("still on To do: hidden", TodayLogic.there(todo, false, todo))
        assertFalse("a worker has it: shown there", TodayLogic.there(todo, false, TodayLogic.Tier.WORKING))
        assertTrue("one that is done, on any page but Handled", TodayLogic.there(null, false, TodayLogic.Tier.WORKING))
        assertFalse(TodayLogic.there(null, false, TodayLogic.Tier.HANDLED))
    }

    @Test fun oneByOneEndsWhenEveryCardWasHandedOver() {
        val w = TodayLogic.Walk(listOf("a", "b"))
        assertTrue(w.more); w.skip()
        assertFalse("only the one he handed over is left", w.more)
        assertTrue(src("TodaySheet.kt").contains("if (w?.more == true) { w.skip(); advance() } else close()"))
    }
}
