package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The briefing's own page (build 40, rt-5400e1978211), on invented cards in the laptop's shape (briefing_page.py). */
class BriefingTest {
    private fun src(n: String) = java.io.File("src/main/java/app/pmosinbox/$n").readText().replace("\r\n", "\n")
    private val day = JSONObject().put("label", "Tomorrow").put("date", "2030-06-12")
    private fun card(id: String) = JSONObject().put("id", id).put("version", "v1").put("kind", "handled").put("title", "Shed paint arrived").put("words", "Nothing to do.")
        .put("can_drop", true).put("can_later", true).put("later_day", day)
    private fun group() = JSONObject().put("group", "news").put("id", "brief:2030-06-11-pm:g-news").put("name", "2 newsletters").put("said", "Garden and Books").put("count", 2)
        .put("ids", JSONArray(listOf("brief:a", "brief:b"))).put("can_drop", true).put("rows", JSONArray().put(card("brief:a")).put(card("brief:b")))
    private fun cat(key: String, open: Boolean, vararg rows: JSONObject) = JSONObject().put("key", key).put("name", key.uppercase()).put("count", rows.size).put("said", "One line").put("open", open)
        .put("rows", JSONArray(rows.toList()))
    private fun answer(stale: Boolean = false) = JSONObject().put("ok", true).put("page", JSONObject().put("key", "quiet:briefing:2030-06-11:pm").put("slot", "pm").put("title", "Evening briefing")
        .put("day", "Tue Jun 11").put("stale", stale).put("categories", JSONArray()
            .put(cat("high", true, card("t:1"), card("brief:c"))).put(cat("calendar", true, card("brief:e"))).put(cat("done", false)).put(cat("handled", false, card("brief:d"), group()))
            .put(cat("queued", false)).put(cat("else", false).put("missing", "Finished work couldn't be read."))))
    private val page = BriefingLogic.page(answer())!!

    @Test fun sixCategoriesInTheLaptopsOrderWithTwoOpen() {
        assertEquals(listOf("high", "calendar", "done", "handled", "queued", "else"), page.categories.map { it.key })
        assertEquals(setOf("high", "calendar"), BriefingLogic.open(page, null))
        assertEquals("what he opened stays through a refresh", setOf("handled"), BriefingLogic.open(page, setOf("handled")))
        assertEquals("Finished work couldn't be read.", page.categories.last().missing)
        assertTrue(page.evening)
        assertNull(BriefingLogic.page(JSONObject().put("ok", true)))
    }

    @Test fun aSwipeOnlyWhenTheLaptopOffersIt() {
        val r = page.categories[0].rows[1]
        assertTrue(BriefingLogic.drops(page, r) && BriefingLogic.laters(page, r))
        val stale = BriefingLogic.page(answer(stale = true))!!
        assertFalse(BriefingLogic.drops(stale, r) || BriefingLogic.laters(stale, r))
        val done = BriefingLogic.Row(card("brief:x").put("since", JSONObject().put("line", "Done since").put("why", "You sent it")))
        assertEquals("Done since. You sent it", done.since)
        assertFalse(BriefingLogic.drops(page, done) || BriefingLogic.laters(page, done))
        assertFalse(BriefingLogic.drops(page, BriefingLogic.Row(card("brief:x").apply { remove("can_drop") })))
        assertFalse("no day, no Later", BriefingLogic.laters(page, BriefingLogic.Row(card("brief:x").apply { remove("later_day") })))
    }

    @Test fun whatASwipeAndItsUndoSend() {
        val one = page.categories[0].rows[1]
        BriefingLogic.body(one, "c1", "2030-06-12").let { assertEquals("brief:c", it.getString("id")); assertEquals("v1", it.getString("version")); assertEquals("2030-06-12", it.getString("date")); assertFalse(it.has("ids")) }
        val g = page.categories[3].rows[1]
        BriefingLogic.body(g, "c2").let { assertEquals("[\"brief:a\",\"brief:b\"]", it.getJSONArray("ids").toString()); assertFalse(it.has("version")) }
        BriefingLogic.body(g, "c3", receipt = "r9").let { assertEquals("r9", it.getString("receipt")); assertEquals("one Undo brings all of them back", 2, it.getJSONArray("ids").length()) }
        // An item of his list goes by the list's own calls.
        assertTrue(BriefingLogic.own("brief:c")); assertFalse(BriefingLogic.own("t:1"))
        assertTrue(src("BriefingPage.kt").contains("if (BriefingLogic.own(r.id) || r.group) null"))
    }

    @Test fun aCardsPlaceCountsTheOnesInGroups() {
        val handled = page.categories[3]
        assertEquals(3 to 3, BriefingLogic.place(handled, handled.rows[1].rows[1]))
        assertEquals(1 to 3, BriefingLogic.place(handled, handled.rows[0]))
        assertEquals(1, BriefingLogic.at(listOf(0, 100, 300), 150))
        assertEquals(0, BriefingLogic.at(listOf(50, 100), 0))
    }

    @Test fun nothingIsAnsweredFromThePageItself() {
        val main = src("BriefingPage.kt").substringAfter("private fun mainButton(").substringBefore("private fun group(")
        assertTrue("an answer opens the card", main.contains("r.card != null -> TodayLook.button(host, m.label, t, filled, 15.5f * scale) { openCard(p, c, r) }"))
        assertTrue("a page the laptop couldn't check runs nothing", main.contains("if (p.stale) null else"))
        assertFalse(main.contains("post("))
    }

    @Test fun aLinkSaysWhereItGoes() {
        fun m(url: String, label: String = "Open it") = CardRules.Main("link", url, label)
        assertEquals("Open it", BriefingLogic.linkLabel(m("/view?ref=x")))
        assertEquals("Open in Calendar", BriefingLogic.linkLabel(m("https://calendar.google.com/calendar/event?eid=1", "Open in Calendar")))
        assertEquals("Open it (shop.example)", BriefingLogic.linkLabel(m("https://www.shop.example/a")))
        for (bad in listOf("http://shop.example/", "javascript:alert(1)", "https://a@shop.example/", "file:///x", "not a link")) assertEquals(bad, "", BriefingLogic.linkLabel(m(bad)))
    }

    @Test fun thePageIsNeverKeptOnThePhone() {
        for (f in listOf("BriefingPage.kt", "BriefingLogic.kt")) for (w in listOf("writeText", "writeBytes", "Log.", "setDraft", "prefs.set", "outbox")) assertFalse("$f $w", src(f).contains(w))
    }

    @Test fun howHeGetsThere() {
        assertTrue(TodayApi.FEED.contains("&briefing=page"))
        assertEquals("/api/today/briefing", BriefingLogic.path(""))
        assertEquals("/api/today/briefing?key=quiet%3Abriefing%3A2030-06-11%3Apm", BriefingLogic.path("quiet:briefing:2030-06-11:pm"))
        val tab = src("TodayTab.kt")
        assertTrue("the alert opens the page, and the card when there is none", tab.contains("a.key !in noPage) { openPage(a.key) { host.alerts.open(a) }"))
        assertTrue(tab.contains("sheet.back() || pageOpen && briefingPage.back()"))
        assertTrue(src("MainActivity.kt").contains("\"Briefings\""))
    }

    // --- the reviews of Thu Dec 31 2026 --------------------------------------------------------------------------------

    @Test fun aLaptopLinkToAnOutsidePageSaysWhere() {
        fun m(url: String, label: String) = CardRules.Main("link", url, label)
        val out = "/view?ref=https%3A%2F%2Fshop.example%2Fa"
        assertEquals("Open the confirmation (shop.example)", BriefingLogic.linkLabel(m(out, "Open the confirmation")))
        assertFalse(CardRules.saysWhere(m(out, "Open the confirmation")))
        assertTrue(CardRules.saysWhere(m(out, "Open it (shop.example)")))
        assertTrue(CardRules.saysWhere(m("/view?ref=notes%2Fshed.md", "Open it")))
        assertEquals("", BriefingLogic.linkLabel(m("/view?a=1&ref=HTTP%3A%2F%2Fshop.example", "Open it")))
        assertEquals("only its own words go without the site", "Pay now (calendar.google.com)", BriefingLogic.linkLabel(m("https://calendar.google.com/x", "Pay now")))
    }

    @Test fun aCardThatChangedIsNotSwipedByItsOldWords() {
        val r = page.categories[0].rows[0]
        assertTrue(BriefingLogic.moved(r, "v2")); assertFalse(BriefingLogic.moved(r, "v1")); assertFalse(BriefingLogic.moved(r, ""))
        assertTrue("the day on the strip is the day saved", src("BriefingPage.kt").contains("tab.later(i, r.laterDay)"))
    }

    @Test fun anOpenGroupHasNoSwipeOfItsOwn() =
        assertTrue(src("BriefingPage.kt").contains("if (r.group && groupKey(c, r) in groups) group(p, c, r) else swipes("))

    @Test fun runItNowKeepsItsIdUntilTheLaptopAnswers() {
        for (code in listOf(0, 408, 429, 502, 503, 504)) assertFalse("$code may have reached it", BriefingLogic.settled(code))
        for (code in listOf(200, 202, 400, 404, 409)) assertTrue("$code", BriefingLogic.settled(code))
        val run = src("BriefingPage.kt").substringAfter("private fun run(").substringBefore("private fun post(")
        assertTrue(run.contains("runs.getOrPut(k) { newId() }") && run.contains("if (BriefingLogic.settled(code)) runs.remove(k)") && run.contains("if (!running.add(k))"))
    }
}
