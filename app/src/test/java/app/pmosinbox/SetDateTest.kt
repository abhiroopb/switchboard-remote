package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** "Set a date" on Later, and the choices under an open email (2.0.0 build 37, rt-548377e78567). All items are invented. */
class SetDateTest {
    private fun row(key: String, due: Long, tier: TodayLogic.Tier = TodayLogic.Tier.LATER) = TodayLogic.Row(key, tier, key, "", dueAt = due)
    private fun order(vararg r: TodayLogic.Row, going: TodayLogic.Row) = DateLogic.merge(r.toList(), listOf(going)) { it }.map { it.key }

    @Test fun aRowHeDatedGoesWhereTheLaptopWillPutIt() {
        val list = arrayOf(row("none", 0), row("soon", 10), row("far", 30), row("read", 0, TodayLogic.Tier.READ))
        assertEquals(listOf("none", "soon", "new", "far", "read"), order(*list, going = row("new", 20)))
        assertEquals(listOf("none", "soon", "far", "new", "read"), order(*list, going = row("new", 90)))
        assertEquals("Undo puts it back at the top", listOf("new", "none", "soon", "far", "read"), order(*list, going = row("new", 0)))
        assertEquals("a tier with nothing in it yet", listOf("new", "none", "soon", "far", "read"), order(*list, going = row("new", 5, TodayLogic.Tier.TODO)))
    }

    @Test fun headingsStayInOrderOnceARowHasMoved() {
        data class R(val heading: String, val row: TodayLogic.Row)
        val rows = listOf(R("No date", row("a", 0)), R("This week", row("b", 10)), R("January 2031", row("c", 90)))
        val moved = DateLogic.merge(rows, listOf(R("Next week", row("n", 40)))) { it.row }
        val parts = ListGroups.parts(moved, { it.heading }, { false }) { emptyList() }
        assertEquals(listOf("No date", "This week", "Next week", "January 2031"), parts.map { it.name })
    }

    private data class Item(val heading: String, val row: TodayLogic.Row, val button: Boolean = true)
    private fun placed(sent: List<Item>, moved: MutableMap<String, DateLogic.Move>, now: Long) =
        DateLogic.placed(sent, moved, now, { it.heading }, { i, m -> Item(m.heading, i.row.copy(dueAt = 40), false) }) { it.row }

    @Test fun aDateThatWasNotSavedPutsTheRowBackWithItsButton() {
        val sent = listOf(Item("No date", row("a", 0)), Item("This week", row("b", 10), false))
        val moved = mutableMapOf("a" to DateLogic.Move("2031-01-08", "later", "Next week", 0L))
        assertEquals(listOf("This week", "Next week"), placed(sent, moved, 100L).map { it.heading })
        moved.remove("a")       // the laptop refused it, and its list has not changed
        assertEquals(sent, placed(sent, moved, 200L))
    }

    @Test fun aSavedDateHoldsUntilTheLaptopsListShowsIt() {
        val old = listOf(Item("No date", row("a", 0)))
        val moved = mutableMapOf("a" to DateLogic.Move("2031-01-08", "later", "Next week", 0L))
        placed(old, moved, 100L)
        assertEquals("an older list that comes late changes nothing", listOf("Next week"), placed(old, moved, 5_000L).map { it.heading })
        placed(listOf(Item("Next week", row("a", 40), false)), moved, 6_000L)
        assertTrue("the laptop shows it, so the hold is over", moved.isEmpty())
        moved["a"] = DateLogic.Move("2031-01-08", "later", "Next week", 0L)
        assertEquals("and it never outlasts a minute", old, placed(old, moved, 60_001L))
        moved["gone"] = DateLogic.Move("2031-01-08", "later", "Next week", 0L)
        placed(old, moved, 1L)
        assertTrue(moved.isEmpty())
    }

    @Test fun missingChoicesSayWhatReallyHappened() {
        assertEquals("an older laptop has no choices to send", MailBars.Trouble("", again = false), MailBars.trouble(404, "No such page."))
        val left = MailBars.trouble(409, "That email is no longer on your list.")
        assertEquals(listOf("That email is no longer on your list.", false, true), listOf(left.line, left.again, left.gone))
        assertTrue(MailBars.trouble(0, "").let { it.again && "didn't answer" in it.line })
        assertEquals("Gmail is busy.", MailBars.trouble(503, "Gmail is busy.").line)
        assertEquals("1a2b3c4d", MailBars.name("nudge:done-1a2b3c4d"))
        assertEquals(MailBars.name("mail:1a2b3c4d"), MailBars.name("msg:gmail:1a2b3c4d"))
    }

    @Test fun anEmailLinkFallsBackToItsPageOnAnOlderLaptopOnly() {
        assertTrue(MailLogic.olderLaptop("mail:1a2b3c4d", "That message isn't one the phone can open."))
        assertFalse(MailLogic.olderLaptop("msg:gmail:1a2b3c4d", "That message isn't one the phone can open."))
        assertFalse(MailLogic.olderLaptop("mail:1a2b3c4d", "That email is no longer on your list."))
    }

    @Test fun aDayEndsWhereHeIs() {
        assertEquals("2031-01-05T15:59:59Z", DateLogic.endOf("2031-01-05", ZoneId.of("Etc/GMT-8")))
        assertEquals("", DateLogic.endOf("", ZoneId.of("UTC")))
        assertEquals("", DateLogic.endOf("soon", ZoneId.of("UTC")))
    }

    @Test fun aDateHeSetCarriesTheTapsAge() {
        val tap = AnswerLogic.Tap(1000L, 500L, 3)
        assertEquals(mapOf("tapped_at" to 1000L, "tap_age_ms" to 200L), AnswerLogic.times(SetDate.PATH, tap, 700L, 3))
        assertEquals("a day to see it again too, or a late one could replace a newer one",
            mapOf("tapped_at" to 1000L, "tap_age_ms" to 200L), AnswerLogic.times(TodayApi.LATER, tap, 700L, 3))
    }

    private fun b(id: String, label: String = id) = TodayLogic.Button(id, label)

    @Test fun anOpenEmailDrawsTheLaptopsChoicesAndAddsNoneOfItsOwn() {
        assertEquals(listOf("handled", "todo", "remind"), TodayLogic.bar(listOf(b("handled"), b("todo"), b("else"), b("remind"))).map { it.id })
        assertTrue("an older laptop sends none", TodayLogic.bar(emptyList()).isEmpty())
        assertEquals("handled", TodayLogic.leads(listOf(b("handled"), b("todo")), TodayLogic.Tier.TODO)?.id)
        assertNull("a finished one has no main button", TodayLogic.leads(listOf(b("inbox")), TodayLogic.Tier.HANDLED))
        assertNull("no answer is drawn as the likely one", TodayLogic.leads(listOf(b("was-me"), b("not-me")), TodayLogic.Tier.URGENT))
    }

    @Test fun anEmailLinkOpensInTheAppOnlyForAPlainId() {
        assertEquals("mail:1a2b3c4d5e6f7081", MailLogic.linked("pm-os:card:mail:1a2b3c4d5e6f7081"))
        for (bad in listOf("pm-os:card:mail:../x", "pm-os:card:q:1", "https://mail.google.com/1a2b3c4d5e6f7081", "")) assertEquals(bad, "", MailLogic.linked(bad))
    }

    /** Abhi, Thu Dec 24 2026: "Text us getting cut of". No option's words may have a line limit on an open card. */
    @Test fun optionWordsAreNeverCutByTheApp() {
        val dir = java.io.File("src/main/java/app/pmosinbox")
        for (name in listOf("CardAnswers.kt", "TodaySheet.kt")) {
            val lines = java.io.File(dir, name).readLines()
            assertFalse(name, lines.any { ("outcome" in it || "sentence" in it) && ("maxLines" in it || "ellipsize" in it || ".take(" in it) })
        }
    }
}
