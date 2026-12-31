package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Handled page by day. Every name and message is invented. */
class HandledDaysTest {
    private val sent = JSONObject().put("groups", JSONArray(listOf(
        JSONObject().put("key", "day:2030-05-02").put("kind", "day").put("name", "Thu May 2").put("count", 14).put("rows", 8)
            .put("items", JSONArray(listOf(JSONObject().put("key", "msg:one"))))
            .put("folds", JSONArray(listOf(JSONObject().put("key", "day:2030-05-02:routine").put("icon", "archive").put("name", "6 routine emails archived").put("said", "Quill Notes and 5 more").put("count", 6))))
            .put("got", JSONObject().put("id", "handled:day:2030-05-02").put("action", "seen").put("label", "Got it, all 14").put("version", "v")),
        JSONObject().put("key", "older").put("kind", "end").put("name", "Older than 7 days").put("count", 49).put("rows", 49))))

    @Test fun aDayHasItsRowsItsFoldsAndItsGotIt() {
        val (day, older) = HandledDays.groups(sent)!!
        assertEquals(listOf(true, "Thu May 2", 14, 8, 1), listOf(day.day, day.name, day.count, day.rows, day.items.size))
        assertEquals(HandledDays.Fold("day:2030-05-02:routine", "archive", "6 routine emails archived", "Quill Notes and 5 more", 6), day.folds.single())
        assertEquals("Got it, all 14", day.got!!.optString("label"))
        assertNull(older.got)
        fun got(id: String, action: String) = HandledDays.groups(JSONObject().put("groups", JSONArray(listOf(JSONObject().put("key", "k").put("got", JSONObject().put("id", id).put("action", action))))))!!.single().got
        assertNull("the button only ever marks a day as seen", got("handled:day:2030-05-02", "archive"))
        assertNull(got("msg:one", "seen"))
        assertEquals(setOf("day:2030-05-02", "day:2030-05-02:routine", "older"), HandledDays.keys(listOf(day, older)))
        assertNull("a laptop before this sends none, and its list is drawn", HandledDays.groups(JSONObject().put("items", JSONArray())))
    }

    /** Got it for a day, as today_api.py answers it: the tap goes with the day's id and the page's version, and the next page has no such day. */
    @Test fun gotItForADayTakesItOffTheNextPage() {
        val got = HandledDays.groups(sent)!!.first().got!!
        val item = TodayItem(JSONObject().put("key", got.optString("id")).put("version", got.optString("version")).put("tier", "handled").put("title", "Thu May 2"))
        assertEquals(listOf("handled:day:2030-05-02", "v"), listOf(item.key, item.version))
        assertEquals("nothing to type first, so the tap goes by itself", "", TodayLogic.Button(got.optString("action"), "Got it, all 14", "").asks)
        assertEquals("a button never waits on the phone", false, TodayLogic.leaves("seen", typed = false, handled = true))
        val after = JSONObject().put("groups", JSONArray(listOf(sent.getJSONArray("groups").getJSONObject(1))))
        assertEquals(listOf("older"), HandledDays.groups(after)!!.map { it.key })
    }

    @Test fun rowsComeTenAtATimeAndTheLastButtonSaysHowMany() {
        assertEquals("Show 10 more", HandledDays.more(10, 48, 10))
        assertEquals("Show 8 more", HandledDays.more(40, 48, 10))
        assertEquals("", HandledDays.more(48, 48, 10))
        assertEquals("more here than the laptop has now", "", HandledDays.more(50, 48, 10))
        assertEquals("Showing the newest 10 of 48", HandledDays.showing(10, 48))
        assertEquals("Showing all 6", HandledDays.showing(6, 6))
    }

    @Test fun aLaterPageThatStartsEarlyAddsEachRowOnce() =
        assertEquals(listOf(1, 2, 3, 4), HandledDays.joined(listOf(1, 2, 3), listOf(2, 3, 4)) { "$it" })

    @Test fun aRefreshAsksForAllHeHadOpenUpToAHundred() {
        assertEquals(listOf(10, 10, 30, 100), listOf(0, 6, 30, 130).map { HandledDays.again(it, 10) })
    }

    @Test fun theListKeepsItsPlace() {
        val was = listOf("row:a" to -20, "row:b" to 80)
        assertEquals("the row he was reading stays where it was", 520, HandledDays.keep(was, mapOf("row:a" to 500, "row:b" to 600), 400))
        assertEquals("that one went, so the next one does", 420, HandledDays.keep(was, mapOf("row:b" to 500), 400))
        assertEquals("the first row he saw is under Reviewed now, so the next one keeps the place", 420, HandledDays.keep(listOf("row:day:a" to -20, "row:day:b" to 80), mapOf("row:reviewed:a" to 9000, "row:day:b" to 500), 400))
        assertEquals("nothing he saw is left", 400, HandledDays.keep(was, emptyMap(), 400))
        assertEquals("at the top he sees what is new", 0, HandledDays.keep(was, mapOf("row:a" to 500), 0))
    }

    @Test fun thePathNamesTheGroupAndAsksForStacks() {
        assertEquals("/api/today/handled?stacked=1&offset=0&n=50&search=", TodayApi.handled(0, 50, ""))
        assertEquals("/api/today/handled?stacked=1&offset=10&n=10&search=&group=day%3A2030-05-02%3Aroutine", TodayApi.handled(10, 10, "", "day:2030-05-02:routine"))
    }
}
