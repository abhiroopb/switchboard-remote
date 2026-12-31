package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Do later and Save for later, lists that wait while they move, a card pulled down, and links to apps (rt-185ee517a889). */
class LaterDayTest {
    private fun day(label: String, date: String, heading: String = "This week") = DateLogic.Day(label, date, "later", heading)

    @Test fun theDaysAreTheLaptopsStillAheadWithNoDateLast() {
        val sent = listOf(day("No date", "", "No date"), day("Tomorrow", "2031-03-05"), day("Next week", "2031-03-10"))
        assertEquals(listOf("Tomorrow", "Next week", "No date"), DateLogic.again(sent, LocalDate.of(2031, 3, 4)).map { it.label })
        assertEquals("a list from before midnight", listOf("Next week", "No date"), DateLogic.again(sent, LocalDate.of(2031, 3, 5)).map { it.label })
        assertEquals("an email opened before any list", listOf("No date"), DateLogic.again(emptyList(), LocalDate.of(2031, 3, 5)).map { it.label })
        assertEquals("a day that can't be read is no choice", listOf("No date"), DateLogic.again(listOf(day("Soon", "soon")), LocalDate.of(2031, 3, 5)).map { it.label })
    }

    @Test fun aRowSaysWhenHeSeesItAgain() {
        val m = DateLogic.putOff(day("Next week", "2031-03-10", "Next week"), "v1", 5L)
        assertEquals("You'll see this again Mon Mar 10.", m.why)
        assertEquals(listOf("later", "Next week", "v1"), listOf(m.tier, m.heading, m.version))
        assertEquals("You put this off with no date.", DateLogic.putOff(day("No date", "", "No date"), "v1", 5L).why)
        assertEquals("a day from the calendar waits under the day itself", "Mon Mar 10", DateLogic.putOff(DateLogic.Day("", "2031-03-10", "", ""), "v1", 5L).heading)
    }

    @Test fun anEmailsBarStillOffersSaveForLaterBehindMore() {
        // The open card has a button of its own and leaves this one out. The bar under an open email has only this one.
        val dir = listOf("src/main/java/app/pmosinbox", "app/src/main/java/app/pmosinbox").map { java.io.File(it) }.first { it.isDirectory }
        assertTrue(java.io.File(dir, "TodayApi.kt").readText().lines().any { it.trimEnd().endsWith("TodayLogic.bar(sent(\"more\"))") })
        assertTrue(java.io.File(dir, "TodaySheet.kt").readText().contains("i.more.filter { !(it.id == TodayLogic.LATER && picks(i)) }"))
    }

    @Test fun everyUndoOfADayNamesTheSaveItCameWith() {
        val dir = listOf("src/main/java/app/pmosinbox", "app/src/main/java/app/pmosinbox").map { java.io.File(it) }.first { it.isDirectory }
        val sheet = java.io.File(dir, "ActionSheet.kt").readText()
        assertTrue("the day's own Undo", sheet.contains("undoDay(i, TodayApi.receipt(json))") && sheet.contains(".put(\"undo\", true), receipt)"))
        assertTrue("a button's Undo", sheet.contains("undoing = true, receipt = TodayApi.receipt(json))") && sheet.contains("if (undoing) TodayApi.undoing(body, receipt)"))
        assertTrue("a date's Undo", java.io.File(dir, "SetDate.kt").readText().contains("TodayApi.undoing(body, TodayApi.receipt(back))"))
    }

    @Test fun theWordFitsWhatTheCardIs() {
        assertEquals("Save for later", DateLogic.word(TodayLogic.Tier.READ))
        assertEquals("Do later", DateLogic.word(TodayLogic.Tier.TODO))
        assertEquals("Change the day", DateLogic.word(TodayLogic.Tier.LATER))
    }

    private data class R(val version: String, val heading: String, val row: TodayLogic.Row)
    private fun r(version: String, heading: String = "") = R(version, heading, TodayLogic.Row("p", TodayLogic.Tier.READ, "p", ""))
    private fun placed(sent: R, moved: MutableMap<String, DateLogic.Move>, now: Long) =
        DateLogic.placed(listOf(sent), moved, now, { it.heading }, { i, m -> i.copy(heading = m.heading) }, { it.version }) { it.row }.single().heading

    @Test fun newerResultsOfAProjectAreNotWhatHePutOff() {
        val put = { mutableMapOf("p" to DateLogic.putOff(day("Next week", "2031-03-10", "Next week"), "v1", 0L)) }
        assertEquals("Next week", placed(r("v1"), put(), 100L))
        val moved = put()
        assertEquals("newer results show at once", "", placed(r("v2"), moved, 100L))
        assertTrue(moved.isEmpty())
    }

    @Test fun anotherDayUnderTheSameHeadingShowsUntilTheLaptopHasIt() {
        data class Q(val again: String, val why: String)
        fun shown(sent: Q, moved: MutableMap<String, DateLogic.Move>) = DateLogic.placed(listOf(sent), moved, 100L, { "This week" }, { i, m -> i.copy(why = m.why) },
            { "v1" }, { it.again }) { TodayLogic.Row("p", TodayLogic.Tier.LATER, "p", "") }.single().why
        val moved = mutableMapOf("p" to DateLogic.putOff(day("", "2031-03-07"), "v1", 0L))
        assertEquals("You'll see this again Fri Mar 7.", shown(Q("2031-03-06", "old"), moved))
        assertEquals("the laptop's own line, once it has the day", "new", shown(Q("2031-03-07", "new"), moved))
        assertTrue(moved.isEmpty())
    }

    @Test fun withNoDayTheLaptopsLineShowsEvenWhenItNamesTheDueDay() {
        data class Q(val again: String, val why: String)
        val moved = mutableMapOf("p" to DateLogic.putOff(day("No date", "", "No date"), "v1", 0L))
        val shown = DateLogic.placed(listOf(Q("2031-03-20", "It comes back when it's due.")), moved, 100L, { "No date" }, { i, m -> i.copy(why = m.why) },
            { "v1" }, { it.again }) { TodayLogic.Row("p", TodayLogic.Tier.LATER, "p", "") }.single().why
        assertEquals("It comes back when it's due.", shown)
        assertTrue(moved.isEmpty())
    }

    /** One by one, as TodaySheet drives it: the row leaves the steps (`follow`), and then his tap is told (`answered`). */
    @Test fun oneByOneCountsOnAsHePutsStepsOff() {
        val steps = mutableListOf("a", "b", "c", "d")
        val walk = TodayLogic.Walk(steps.toList())
        val seen = ArrayList<String>()
        for (k in listOf("a", "b", "c")) {
            steps.remove(k)
            walk.sync(steps.toList(), emptySet())
            walk.finish(k)
            walk.sync(steps.toList(), emptySet())
            seen.add("${walk.at} ${walk.place}")
        }
        assertEquals(listOf("b 2 of 4", "c 3 of 4", "d 4 of 4"), seen)
    }

    /** A page that writes down what it is told, in order. */
    private class Page(val name: String, val log: MutableList<String>) : DayPage<String> {
        override fun undone(i: String) { log.add("$name undone $i") }
        override fun day(i: String, to: DateLogic.Move?) { log.add("$name ${to?.date ?: "back"} $i") }
        override fun left(i: String) { log.add("$name left $i") }
    }

    @Test fun aDayPickedOnOnePageShowsOnAllAndUndoIsKnownBeforeTheDrawing() {
        val log = ArrayList<String>()
        val pages = listOf(Page("today", log), Page("mail", log))
        DayPage.leave(pages, pages[1], "a", DateLogic.putOff(day("", "2031-03-07"), "v1", 0L))
        assertEquals("the row moves before his page goes on", listOf("today 2031-03-07 a", "mail 2031-03-07 a", "mail left a"), log)
        log.clear()
        DayPage.back(pages, "a")
        assertEquals(listOf("today undone a", "today back a", "mail undone a", "mail back a"), log)
    }

    @Test fun onlyASavedDayIsCalledSaved() {
        assertEquals(DayPage.Reply.Saved, DayPage.reply(200, false, "ok"))
        assertEquals(DayPage.Reply.Ask, DayPage.reply(409, true, "It is due Mar 6."))
        assertEquals(DayPage.Reply.No("Not saved. That one changed."), DayPage.reply(409, false, "That one changed."))
        assertEquals(DayPage.Reply.No("Not saved. Try again."), DayPage.reply(500, true, ""))
        assertTrue("no answer may still be saved", (DayPage.reply(0, false, "") as DayPage.Reply.No).line.contains("may or may not"))
    }

    @Test fun anEmailsOwnSiteIsNeverLeftToAndroid() {
        for (u in listOf("https://gmail.com/", "https://mail.google.com/mail/u/0/#inbox/x", "https://a b.example/")) assertTrue(u, AppLinks.browserOnly(u))
        assertFalse(AppLinks.browserOnly("https://shop.example/o/1"))
    }

    @Test fun aListMovesUntilItHasBeenStillForAMoment() {
        // A check of the source, since no view runs here. A tap ends in the main thread's line before its click and after any refresh that waits there, so none can take the button first.
        val touch = java.io.File("src/main/java/app/pmosinbox/SteadyScroll.kt").readText().substringAfter("override fun dispatchTouchEvent").substringBefore("override fun onScrollChanged")
        assertTrue(touch.indexOf("post { if (mine == touch) lifted() }") in 1 until touch.indexOf("return super.dispatchTouchEvent(e)"))
        assertFalse(MoveLogic.gliding(1_000, 0))
        assertTrue(MoveLogic.gliding(1_000, 950))
        assertFalse(MoveLogic.gliding(1_000, 800))
    }

    @Test fun aPullIsTheCardsOnlyWithNothingAboveIt() {
        assertTrue(MoveLogic.pulls(4f, 40f, 20, moreAbove = false, fingers = 1))
        assertFalse("its words scroll first", MoveLogic.pulls(4f, 40f, 20, moreAbove = true, fingers = 1))
        assertFalse("up is a scroll", MoveLogic.pulls(4f, -40f, 20, moreAbove = false, fingers = 1))
        assertFalse("sideways is for a table or a shelf of pictures", MoveLogic.pulls(60f, 40f, 20, moreAbove = false, fingers = 1))
        assertFalse("two fingers", MoveLogic.pulls(4f, 40f, 20, moreAbove = false, fingers = 2))
        assertFalse(MoveLogic.pulls(0f, 15f, 20, moreAbove = false, fingers = 1))
    }

    @Test fun lettingGoClosesOrGoesBack() {
        assertTrue("a short flick", MoveLogic.closes(60f, 2000, 900f))
        assertTrue("a slow pull past a quarter", MoveLogic.closes(600f, 2000, 0f))
        assertFalse(MoveLogic.closes(300f, 2000, 100f))
        assertFalse("he pushed it back up", MoveLogic.closes(900f, 2000, -500f))
        assertFalse(MoveLogic.closes(0f, 2000, 5000f))
        assertEquals(220L, MoveLogic.rest(1000f, 0f))
        assertEquals(90L, MoveLogic.rest(100f, 9000f))
        assertEquals(100L, MoveLogic.rest(500f, 5000f))
    }

    @Test fun aLinkGoesToTheAppOfItsRealAddress() {
        assertEquals(listOf("com.dropbox.android"), AppLinks.apps("https://www.dropbox.com/scl/fi/abc/plan.pdf?rlkey=1&dl=0"))
        assertEquals(listOf("com.google.android.apps.maps"), AppLinks.apps("https://maps.app.goo.gl/abc"))
        assertEquals(listOf("com.google.android.apps.maps"), AppLinks.apps("https://www.google.com/maps/place/Port+Alder"))
        assertEquals(listOf("com.google.android.calendar"), AppLinks.apps("https://www.google.com/calendar/event?eid=abc"))
        assertEquals("com.google.android.apps.docs.editors.sheets", AppLinks.apps("https://docs.google.com/spreadsheets/d/1/edit").first())
        assertEquals("com.whatsapp", AppLinks.apps("https://wa.me/15550100").first())
        assertEquals("a search is a web page", emptyList<String>(), AppLinks.apps("https://www.google.com/search?q=maps"))
        assertEquals(emptyList<String>(), AppLinks.apps("https://www.google.com/mapsfake"))
        assertEquals("an email's address is never an app's (GmailSite)", emptyList<String>(), AppLinks.apps("https://mail.google.com/mail/u/0/#all/1"))
    }

    @Test fun aDisguisedAddressIsNeverAnApps() {
        for (u in listOf("https://www.dropbox.com@evil.example/x", "https://dropbox.com.evil.example/x", "https://evil.example/www.dropbox.com",
                "https://evil.example#@www.dropbox.com", "https://www.dropbox.com:8443/x", "http://www.dropbox.com/x", "https://dr\u043Epbox.com/x",
                "https://www.dropbox.com%2eevil.example/x", "https://evil.example\\@www.dropbox.com/x", "intent://www.dropbox.com/#Intent;end"))
            assertEquals(u, emptyList<String>(), AppLinks.apps(u))
        for (u in listOf("https://user@evil.example/", "https://evil.example:444/", "https://xn--drpbox-9ta.com/", "not a link", "file:///sdcard/x"))
            assertEquals("and Android isn't asked for an app either: $u", "", AppLinks.host(u))
        for (u in listOf("https://MAIL.google.com/mail/u/0/#all/1", "https://gmail.com/"))
            assertEquals("the Gmail app is never asked: $u", "", AppLinks.host(u))
        assertEquals("hotel.example", AppLinks.host("https://Hotel.example/booking?id=1"))
    }
}
