package app.pmosinbox

import app.pmosinbox.TodayLogic.Button
import app.pmosinbox.TodayLogic.Finish
import app.pmosinbox.TodayLogic.Row
import app.pmosinbox.TodayLogic.Tier
import app.pmosinbox.TodayLogic.Walk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** The Today page's rules (Switchboard 2.0.0), on invented items. */
class TodayLogicTest {
    private val zone = ZoneId.of("Etc/GMT-8")
    private fun at(day: Int, hour: Int, min: Int = 0, month: Int = 6) =
        ZonedDateTime.of(2030, month, day, hour, min, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(11, 14, 26)   // a Tuesday

    // --- sections ---

    @Test fun anUnknownTierIsSeenAndNeverUrgent() {
        assertEquals(Tier.TODO, Tier.of("brand-new"))
        assertEquals(Tier.TODO, Tier.of(""))
        for (t in Tier.values()) assertEquals(t, Tier.of(t.id))
    }

    @Test fun nothingWithWorkLeftIsEverHandled() {
        for (t in listOf(Tier.HANDLED, Tier.READ, Tier.LATER)) {
            assertEquals(Tier.WORKING, TodayLogic.place(t, "working"))
        // Today holds only what needs him, and what is in hand is still on somewhere, so it never vanishes.
        assertEquals(listOf(Tier.URGENT, Tier.TODO, Tier.READ), TodayLogic.PAGE)
        assertTrue(Tier.WORKING in TodayLogic.ON)
            for (w in listOf("failed", "stalled", "unknown", "", "finished", "Done")) assertEquals("$t $w", Tier.TODO, TodayLogic.place(t, w))
            assertEquals(t, TodayLogic.place(t, "done"))
            assertEquals("he asked for nothing on it", t, TodayLogic.place(t, null))
        }
        for (w in listOf("working", "failed", "")) assertEquals("urgent stays urgent", Tier.URGENT, TodayLogic.place(Tier.URGENT, w))
        assertFalse("PM OS has it, so it is no step of his", Row("a", Tier.WORKING, needsYou = true).step)
        assertTrue(TodayLogic.spoken(Row("a", Tier.WORKING, title = "Statement"), "Left: file it").endsWith("PM OS is working on it."))
    }

    @Test fun aSectionKeepsTheLaptopsOrderAndDropsWhatWentHere() {
        val rows = listOf(Row("a", Tier.TODO), Row("b", Tier.READ), Row("c", Tier.TODO, covers = setOf("c", "old:1")), Row("d", Tier.TODO))
        assertEquals(listOf("a", "c", "d"), TodayLogic.section(rows, Tier.TODO, emptySet()).map { it.key })
        assertEquals(listOf("c", "d"), TodayLogic.section(rows, Tier.TODO, setOf("a")).map { it.key })
        assertEquals("answered in the old Inbox under a card it covers", listOf("a", "d"),
            TodayLogic.section(rows, Tier.TODO, setOf("old:1")).map { it.key })
    }

    @Test fun theBriefingSitsUnderUrgentOrOnTop() {
        assertEquals(0, TodayLogic.stripAfter(0))
        assertEquals(1, TodayLogic.stripAfter(3))
    }

    // --- his step, or only reading ---

    @Test fun onlyHisStepsAreSteps() {
        assertTrue(Row("a", Tier.URGENT).step)
        assertTrue(Row("a", Tier.TODO).step)
        assertFalse(Row("a", Tier.READ).step)
        assertFalse(Row("a", Tier.HANDLED).step)
        assertFalse(Row("a", Tier.TODO, needsYou = false).step)
    }

    @Test fun doneIsNeverOfferedOnAReadCard() {
        for (id in listOf("done", "do_it", "not_needed", "do_later", "snooze", "dismiss")) {
            assertTrue(id, TodayLogic.fits(id, step = true))
            assertFalse(id, TodayLogic.fits(id, step = false))
        }
        assertFalse("Got it takes its place", TodayLogic.fits("mark_read", step = true))
    }

    @Test fun aRowSaysWhatWaitsInside() {
        assertEquals("Open", TodayLogic.button(Row("a", Tier.READ, options = 3)))
        assertEquals("Review", TodayLogic.button(Row("a", Tier.TODO, options = 2, approval = true)))
        assertEquals("Pick", TodayLogic.button(Row("a", Tier.TODO, options = 3, typed = true)))
        assertEquals("Answer", TodayLogic.button(Row("a", Tier.URGENT, person = "Kiran Doshi")))
        assertEquals("Answer", TodayLogic.button(Row("a", Tier.TODO, typed = true)))
        assertEquals("Open", TodayLogic.button(Row("a", Tier.TODO)))
    }

    @Test fun theScreenReaderHearsWhetherItIsHisStep() {
        assertEquals("Which logo. 3 pictures. Your step.", TodayLogic.spoken(Row("a", Tier.TODO, "Which logo"), "3 pictures"))
        assertEquals("Three quiet cafes. You asked for this. Nothing to do, only to read.",
            TodayLogic.spoken(Row("a", Tier.READ, "Three quiet cafes."), "You asked for this."))
    }

    // --- due words ---

    @Test fun dueWords() {
        fun w(due: Long) = TodayLogic.dueWords(due, now, zone)
        assertEquals("", w(0))
        assertEquals("Overdue", w(at(11, 14)))
        assertEquals("By 4 PM", w(at(11, 16)))
        assertEquals("By 3:30 PM", w(at(11, 15, 30)))
        assertEquals("Due today", w(at(11, 23, 59)))
        assertEquals("Due tomorrow", w(at(12, 23, 59)))
        assertEquals("Tomorrow by 9 AM", w(at(12, 9)))
        assertEquals("Due Thursday", w(at(13, 23, 59)))
        assertEquals("Due Monday", w(at(17, 12)))
        assertEquals("a week out names the date", "Due Jun 18", w(at(18, 12)))
        assertEquals("By 16:00", TodayLogic.dueWords(at(11, 16), now, zone, h24 = true))
    }

    @Test fun theLineUnderATitle() {
        assertEquals("By 4 PM", TodayLogic.line(Row("a", Tier.TODO, why = "A person waits.", dueAt = at(11, 16), pictures = 3), now, zone))
        assertEquals("3 pictures", TodayLogic.line(Row("a", Tier.TODO, why = "A worker waits.", pictures = 3), now, zone))
        assertEquals("You asked for this", TodayLogic.line(Row("a", Tier.READ, why = "You asked for this.", dueAt = at(11, 16)), now, zone))
    }

    // --- buttons from the laptop ---

    @Test fun somethingElseIsAlwaysThereAndLast() {
        assertEquals(listOf("else"), TodayLogic.buttons(emptyList()).map { it.id })
        val b = TodayLogic.buttons(listOf(Button("else", "Something else", "What now?"), Button("inbox", "Move it to my inbox")))
        assertEquals(listOf("inbox", "else"), b.map { it.id })
        assertEquals("What now?", b.last().asks)
    }

    @Test fun atMostThreeAndOnlyKnownShapes() {
        val sent = listOf(Button("todo", "Make a to-do"), Button("rm -rf", "Bad id"), Button("remind", " "), Button("todo", "Again"),
            Button("track", "Find out where it is"), Button("reply", "x".repeat(90)), Button("change", "Ask for a change"))
        val b = TodayLogic.buttons(sent)
        assertEquals(listOf("todo", "track", "reply", "else"), b.map { it.id })
        assertEquals("Make a to-do", b[0].label)
        assertEquals(48, b[2].label.length)
    }

    @Test fun oneMainActionAndRoomForThreeBesideIt() {
        assertEquals(1, TodayLogic.mainAction(listOf("do_it", "done", "do_later"), person = false))
        assertEquals("a person waits", 1, TodayLogic.mainAction(listOf("done", "do_it"), person = true))
        assertEquals(0, TodayLogic.mainAction(listOf("not_needed"), person = true))
        assertEquals(-1, TodayLogic.mainAction(emptyList(), person = true))
        assertEquals(3, TodayLogic.room(0)); assertEquals(1, TodayLogic.room(2)); assertEquals(0, TodayLogic.room(5))
    }

    @Test fun onlyTheRecommendedOptionIsFilled() {
        assertEquals(1, TodayLogic.filled(listOf(false, true, false), listOf(true, false, false)))
        assertEquals(0, TodayLogic.filled(listOf(false, false), listOf(true, false)))
        assertEquals("nothing looks chosen for him", -1, TodayLogic.filled(listOf(false, false), listOf(false, false)))
    }

    // --- one by one ---

    @Test fun walksInOrderAndCounts() {
        val w = Walk(listOf("a", "b", "c"))
        assertEquals("a", w.at); assertEquals("1 of 3", w.place); assertEquals("b", w.following)
        w.finish("a")
        assertEquals("b", w.at); assertEquals("2 of 3", w.place); assertEquals("c", w.following)
        w.finish("b")
        assertEquals("3 of 3", w.place); assertNull("the last one", w.following)
        w.finish("c")
        assertNull(w.at); assertEquals(0, w.left); assertEquals(3, w.finished)
    }

    @Test fun aSkippedOneComesRoundAgain() {
        val w = Walk(listOf("a", "b", "c"))
        w.skip()
        assertEquals("b", w.at)
        w.finish("b"); w.finish("c")
        assertEquals("a", w.at)
        w.skip()
        assertEquals("the only one left stays", "a", w.at)
    }

    @Test fun undoBringsTheItemBackInFront() {
        val w = Walk(listOf("a", "b", "c"))
        w.sync(listOf("b", "c"))
        assertEquals("b", w.at)
        w.sync(listOf("a", "b", "c"), undone = setOf("a"))
        assertEquals("a", w.at); assertEquals("1 of 3", w.place)
    }

    @Test fun aRefusedAnswerNeverSwapsTheItemUnderHisFinger() {
        val w = Walk(listOf("a", "b", "c"))
        w.finish("a")
        w.sync(listOf("a", "b", "c"))
        assertEquals("he stays on b", "b", w.at)
        assertEquals("and a comes next", "a", w.following)
        w.finish("b")
        assertEquals("a", w.at)
        w.finish("a")
        assertEquals("c", w.at)
        w.finish("c")
        w.sync(listOf("c"))
        assertEquals("the last one refused comes back", "c", w.at)
    }

    @Test fun aStepWithANewMessageKeepsItsPlace() {
        val w = Walk(listOf("a", "b", "c"))
        w.finish("a")
        w.replace("b", "b2")
        assertEquals("b2", w.at); assertEquals("2 of 3", w.place)
        w.sync(listOf("b2", "c"))
        assertEquals("b2", w.at)
        w.finish("b2")
        assertEquals("c", w.at)
        w.replace("gone", "x")
        assertEquals("c", w.at); assertEquals(3, w.total)
        val v = Walk(listOf("a", "b"))
        v.sync(listOf("a", "b", "a2"))
        v.replace("a", "a2")
        assertEquals("it had already joined at the end", "a2", v.at); assertEquals(2, v.total)
    }

    @Test fun anAccountAlertAsksWhetherItWasHim() {
        fun b(vararg id: String) = TodayLogic.buttons(id.map { TodayLogic.Button(it, "x") })
        assertTrue(TodayLogic.asksWho(b("was-me", "not-me")))
        assertTrue(TodayLogic.asksWho(b("mine", "check")))
        assertFalse("a sender that failed the mail check", TodayLogic.asksWho(b("real")))
        assertFalse(TodayLogic.asksWho(b()))
    }

    // --- handled items ---

    @Test fun aHandledRowSaysWhatWasDone() {
        assertEquals("Filed in Orders", TodayLogic.handledLine("Filed in Orders.", "Nudges handled it.", "Arrives Friday"))
        assertEquals("You cleared it", TodayLogic.handledLine("", "You cleared it.", "Arrives Friday"))
        assertEquals("Arrives Friday", TodayLogic.handledLine(" ", "", "Arrives Friday"))
        assertEquals("", TodayLogic.handledLine("", "", ""))
    }

    @Test fun aHandledRowHasOneButtonAtMostAndNoneThatNeedsWords() {
        val inbox = TodayLogic.Button("inbox", "Move it to my inbox")
        val change = TodayLogic.Button("change", "Ask for a change", "What should change?")
        assertEquals(inbox, TodayLogic.handledMain(TodayLogic.buttons(listOf(inbox, change))))
        assertEquals("it needs words, so it is inside", null, TodayLogic.handledMain(TodayLogic.buttons(listOf(change, inbox))))
        assertEquals("only Something else", null, TodayLogic.handledMain(TodayLogic.buttons(emptyList())))
        for ((yes, no) in listOf("was-me" to "not-me", "mine" to "check")) assertEquals("whose sign-in it was is never one tap on a row", null,
            TodayLogic.handledMain(TodayLogic.buttons(listOf(inbox, TodayLogic.Button(yes, "That was me"), TodayLogic.Button(no, "Not me")))))
    }

    // --- away from the laptop, and links in messages ---

    @Test fun onlyTypedWordsMayWaitOnThePhone() {
        assertEquals(TodayLogic.Away.HOLD, TodayLogic.away(typed = true, asked = false))
        assertEquals(TodayLogic.Away.HOLD, TodayLogic.away(typed = true, asked = true))
        assertEquals("That was me, tapped with no laptop", TodayLogic.Away.NOT_DONE, TodayLogic.away(typed = false, asked = false))
        assertEquals("sent, and no reply came", TodayLogic.Away.UNKNOWN, TodayLogic.away(typed = false, asked = true))
    }

    @Test fun aLinkInAMessageShowsWhereItGoes() {
        assertEquals("Pay your bill (bad.example) now", TodayLogic.plain("Pay [your bill](https://bad.example/x?y=1) now"))
        assertEquals("a titled one (bad.example)", TodayLogic.plain("[a titled one](https://bad.example \"Your bank\")"))
        assertEquals("the note", TodayLogic.plain("[the note](/view?ref=a.md)"))
        assertEquals("no links here (really)", TodayLogic.plain("no links here (really)"))
    }

    @Test fun noTrickInAMessageLeavesANamedLink() {
        val u = "https://bad.example/x"
        val tricks = listOf("[a]($u)", "[a]( $u )", "[a]($u 'My bank')", "[a [b]($u)", "[z][(y]($u)", "[]($u)", "**[a]($u)**", "[**a**]($u)",
            "\\[a]($u)", "[a]]($u)", "[a](HTTPS://bad.example/x)", "![a]($u)", "[a]($u", "[a\nb]($u)", "`[a]($u)`", "[" + "a".repeat(400) + "]($u)",
            "[a](" + u + "y".repeat(3000) + ")", "](]($u)", "[a]($u)]($u)")
        for (t in tricks) {
            val said = TodayLogic.plain(t)
            assertFalse(t.take(40), said.contains("]("))
            assertTrue(t.take(40), said.contains("bad.example"))
            for (s in Markdown.inline(said).spans.filter { it.style == Markdown.Style.LINK && it.url.orEmpty().contains("://") })
                assertEquals("a link still there shows its own address", s.url, Markdown.inline(said).text.substring(s.start, s.end))
        }
    }

    @Test fun aSiteIsReadTheWayAPhoneReadsIt() {
        assertEquals("bad.example", TodayLogic.site("https://bank.example@bad.example/"))
        assertEquals("bad.example", TodayLogic.site("HTTPS://BAD.example"))
        assertEquals("", TodayLogic.site("/view?ref=a.md"))
        assertEquals("", TodayLogic.site("http://obsidian.localhost:7472/c/1"))
        assertEquals("//bad.example/x", TodayLogic.site("//bad.example/x"))
        assertEquals("one that can't be read shows as it is", "https://bad.example\\@bank.example", TodayLogic.site("https://bad.example\\@bank.example"))
    }

    @Test fun aNameThatOnlyMentionsTheSiteDoesNotStandAlone() {
        assertEquals("not-bad.example.org · bad.example", TodayLogic.linkLabel("not-bad.example.org", "https://bad.example/"))
        assertEquals("https://bank.example/bad.example · bad.example", TodayLogic.linkLabel("https://bank.example/bad.example", "https://bad.example/"))
        assertEquals("https://bad.example/x", TodayLogic.linkLabel("https://bad.example/x", "https://bad.example/x"))
        assertEquals("https://bank.example@bad.example/ · bad.example", TodayLogic.linkLabel("https://bank.example@bad.example/", "https://bad.example/"))
        assertEquals("https://bad.example.org · bad.example", TodayLogic.linkLabel("https://bad.example.org", "https://bad.example/"))
    }

    @Test fun aLinkRowNamesTheSite() {
        assertEquals("Open the note", TodayLogic.linkLabel("Open the note", "/view?ref=a.md"))
        assertEquals("Track it · parcels.example", TodayLogic.linkLabel("Track it", "https://parcels.example/1"))
        assertEquals("parcels.example", TodayLogic.linkLabel("parcels.example", "https://parcels.example/1"))
        assertEquals("Open · parcels.example", TodayLogic.linkLabel("", "https://parcels.example/1"))
    }

    @Test fun newStepsJoinAtTheEndAndAnsweredOnesLeave() {
        val w = Walk(listOf("a", "b"), start = "b")
        w.sync(listOf("new", "a", "b"))
        assertEquals("what he is on never moves", "b", w.at); assertEquals("2 of 3", w.place)
        w.sync(listOf("new", "a"))
        assertEquals("new", w.at)
        w.sync(emptyList())
        assertNull(w.at)
        w.sync(listOf("z"))
        assertEquals("z", w.at)
    }

    @Test fun anEmptyWalkHasNoPlace() {
        val w = Walk(emptyList())
        assertNull(w.at); assertEquals("", w.place); assertNull(w.following)
        w.skip()
        assertNull(w.at)
    }

    // --- the clear page ---

    @Test fun itCelebratesOnceAndOnlyWithMotionOn() {
        assertEquals(Finish.CELEBRATE, TodayLogic.finish(had = 1, left = 0, live = true, motion = true))
        assertEquals("the phone's animations are off", Finish.STILL, TodayLogic.finish(had = 1, left = 0, live = true, motion = false))
        assertEquals("opened on a clear page", Finish.STILL, TodayLogic.finish(had = 0, left = 0, live = true, motion = true))
        assertEquals(Finish.NONE, TodayLogic.finish(had = 3, left = 2, live = true, motion = true))
        assertEquals("a saved list never says clear", Finish.NONE, TodayLogic.finish(had = 1, left = 0, live = false, motion = true))
    }

    @Test fun nextUp() {
        assertEquals("Next up: Call with Ana at 3:30 PM.", TodayLogic.nextLine("Call with Ana", at(11, 15, 30), now, zone))
        assertEquals("Next up: Breakfast at 9 AM tomorrow.", TodayLogic.nextLine("Breakfast.", at(12, 9), now, zone))
        assertEquals("Next up: Ferry at 9 AM on Friday.", TodayLogic.nextLine("Ferry", at(14, 9), now, zone))
        assertEquals("Nothing waits for you.", TodayLogic.nextLine("", at(12, 9), now, zone))
        assertEquals("a past one is not next", "Nothing waits for you.", TodayLogic.nextLine("Call", at(11, 9), now, zone))
    }

    @Test fun eveningByName() {
        assertTrue(TodayLogic.evening("Evening briefing"))
        assertFalse(TodayLogic.evening("Morning briefing"))
    }

    // --- colors ---

    private fun lum(c: Int): Double {
        fun f(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * f(c shr 16 and 255) + 0.7152 * f(c shr 8 and 255) + 0.0722 * f(c and 255)
    }
    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    @Test fun everyWordReadsOnItsBackground() {
        for (dark in listOf(true, false)) {
            val s = TodayLook.skin(dark)
            for ((name, g) in listOf("page" to s.bg, "card" to s.surface, "sheet" to s.sheet, "button" to s.high)) {
                assertTrue("ink on $name, dark=$dark", contrast(s.ink, g) >= 7.0)
                assertTrue("quiet on $name, dark=$dark ${contrast(s.quiet, g)}", contrast(s.quiet, g) >= 4.5)
            }
            assertTrue("accent, dark=$dark", contrast(s.onAccent, s.accent) >= 4.5)
            assertTrue("text box edge, dark=$dark ${contrast(TodayLook.edge(dark), s.sheet)}", contrast(TodayLook.edge(dark), s.sheet) >= 3.0)
            for ((name, t) in Tier.values().map { it.id to TodayLook.tone(it, dark) } + ("brief" to TodayLook.brief(dark))) {
                assertTrue("$name head, dark=$dark", contrast(t.onHead, t.head) >= 4.5)
                for (g in listOf(t.body, s.bg, s.surface, s.sheet, s.high)) assertTrue("$name word, dark=$dark ${contrast(t.word, g)}", contrast(t.word, g) >= 4.5)
                assertTrue("$name title, dark=$dark", contrast(s.ink, t.body) >= 7.0)
            }
        }
    }

    /** Material's own parts read colors.xml and the app's read TodayLook: one scale, written twice, so they must agree. */
    @Test fun theThemeHasTheSameColorsAsTheLook() {
        for ((dir, dark) in listOf("values" to false, "values-night" to true)) {
            val xml = java.io.File("src/main/res/$dir/colors.xml").readText()
            fun color(name: String) = Regex("name=\"$name\">#([0-9A-Fa-f]{6})<").find(xml)!!.groupValues[1].uppercase()
            val s = TodayLook.skin(dark)
            for ((name, c) in listOf("md_background" to s.bg, "md_surface" to s.bg, "md_surface_container_low" to s.surface,
                "md_surface_container_high" to s.high, "md_surface_container_highest" to s.higher, "md_outline_variant" to s.line,
                "md_on_surface" to s.ink, "md_on_surface_variant" to s.quiet, "md_primary" to s.accent, "md_on_primary" to s.onAccent,
                "md_outline" to TodayLook.edge(dark)))
                assertEquals("$dir $name", "%06X".format(c and 0xFFFFFF), color(name))
        }
    }

    @Test fun aNoteTakesTheAppsColors() {
        assertTrue(TodayLook.noteCss(true).contains("--bg:#0f1113"))
        assertTrue(TodayLook.noteCss(false).contains("--card:#ffffff"))
        assertTrue(TodayLook.noteCss(true).contains("url(/switchboard-font.ttf)"))
        assertTrue(TodayLook.noteCss(true).contains("font-display:swap"))   // the words show before the font is in
    }

    /** ChatView draws the saved chat in init, and Kotlin sets fields in the order they are written. */
    @Test fun openFoldsExistBeforeTheSavedChatIsDrawn() {
        val src = java.io.File("src/main/java/app/pmosinbox/ChatView.kt").readText()
        assertTrue(src.indexOf("private val openFolds") in 1 until src.indexOf("    init {"))
    }

    @Test fun aLaptopWithNoTodayPageIsAskedAgainAtTheStartAndHalfAnHourLater() {
        assertTrue("the app just started", TodayLogic.askAgain(0, 5_000))
        assertFalse(TodayLogic.askAgain(10_000, 10_000 + 30 * 60_000L))
        assertTrue(TodayLogic.askAgain(10_000, 10_001 + 30 * 60_000L))
    }

    @Test fun anApprovalShowsEveryTermAndAPlainChoiceItsShortLine() {
        val body = "**Approve once:** buy it now with your saved card. Good for one order, within 30 minutes of your tap."
        val short = "Buy it now with your saved card."
        assertEquals("Buy it now with your saved card. Good for one order, within 30 minutes of your tap.",
            TodayLogic.does("Approve once", short, body, "", approval = true))
        assertEquals(short, TodayLogic.does("Approve once", short, body, "", approval = false))
        assertEquals("no body came", short, TodayLogic.does("Approve once", short, "", "", approval = true))
        assertEquals("", TodayLogic.does("Not now", null, "Not now", "", approval = true))
        assertEquals("A sentence", TodayLogic.does("Yes", null, "", "A sentence", approval = false))
        assertEquals("the laptop said nothing on purpose", "", TodayLogic.does("Yes", "", "Yes to all of it", "", approval = false))
    }

    @Test fun workingOnSaysWhatHeAskedWhatIsHappeningAndSinceWhen() {
        val utc = java.time.ZoneId.of("UTC")
        val now = java.time.ZonedDateTime.of(2030, 12, 22, 15, 0, 0, 0, utc)
        fun ago(h: Long) = now.minusHours(h).toInstant().toEpochMilli()
        val at = now.toInstant().toEpochMilli()
        assertEquals("since 1 PM", TodayLogic.since(ago(2), at, utc))
        assertEquals("since yesterday, 3 PM", TodayLogic.since(ago(24), at, utc))
        assertEquals("since Dec 19", TodayLogic.since(ago(72), at, utc))
        assertEquals("no time, no claim", "", TodayLogic.since(0L, at, utc))
        assertEquals("You asked: File the statement; tell me the total\nPM OS is on it, since 1 PM",
            TodayLogic.working(listOf("File the statement.", "tell me the total"), "", "since 1 PM"))
        assertEquals("Downloading it, since 1 PM", TodayLogic.working(emptyList(), "Downloading it.", "since 1 PM"))
    }

    @Test fun upkeepIsKnownByNameSinceTheLaptopLeavesTheIdOut() {
        assertTrue(TodayLogic.upkeep("", "PM OS Maintenance"))
        assertTrue(TodayLogic.upkeep("pm-os-maintenance", ""))
        assertFalse(TodayLogic.upkeep("", "Claude Remote Access"))
        assertFalse(TodayLogic.upkeep("garden", "PM OS Maintenance"))
    }

    @Test fun handledMarksOnlyWhatHeAskedForAndHasNotSeen() {
        val day = 24 * 3600_000L
        val now = 100 * day
        val done = TodayLogic.ALL_DONE + "."
        assertTrue(TodayLogic.isNew(done, now - 10, looked = now - 20, now = now))
        assertFalse("he has seen it", TodayLogic.isNew(done, now - 30, looked = now - 20, now = now))
        assertFalse("he closed it himself", TodayLogic.isNew("You cleared it.", now - 10, looked = now - 20, now = now))
        assertTrue("before the first look, the last day counts", TodayLogic.isNew(done, now - day / 2, looked = 0L, now = now))
        assertFalse(TodayLogic.isNew(done, now - 2 * day, looked = 0L, now = now))
    }

    @Test fun everyRowOnLaterSaysItsDayFirst() {
        val utc = java.time.ZoneId.of("UTC")
        val now = java.time.Instant.parse("2030-05-02T09:00:00Z").toEpochMilli()
        fun line(due: String, why: String, step: Boolean = false) = TodayLogic.laterLine(TodayLogic.Row("k", TodayLogic.Tier.LATER, "Order mulch", why, needsYou = step,
            dueAt = if (due.isEmpty()) 0L else java.time.Instant.parse(due).toEpochMilli()), now, utc)
        assertEquals("Due May 20. It moves to Today that day", line("2030-05-20T23:59:59Z", "It moves to Today that day."))
        assertEquals("Due Sunday", line("2030-05-05T23:59:59Z", "It moves to Today that day.", step = true))
        assertEquals("No date", line("", "No date on this one."))
        assertEquals("No date. Waits on Ana", line("", "Waits on Ana.", step = true))
        assertEquals("No date", line("", ""))
    }
}
