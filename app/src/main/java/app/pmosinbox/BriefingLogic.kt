package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject

/**
 * The morning or evening briefing as its own page (build 40, rt-5400e1978211; the laptop's side is briefing_page.py). Abhi, Thu Dec 31
 * 2026: "Put the aledar afer Highlights" and "I prefer A, just make everything except Highlights and calendar collapsed". What the
 * laptop sends as plain values, and the rules that need no Android. The page is never saved or logged: it holds his real words.
 */
object BriefingLogic {
    const val PAGE = "/api/today/briefing"
    const val EARLIER = "/api/today/briefings"
    const val ALERT = "quiet:briefing:"
    const val RUN = "run-now"
    /** A card that is only on a briefing. Any other id is an item of his list, with the list's own calls. */
    fun own(id: String): Boolean = id.startsWith("brief:")
    fun path(key: String): String = PAGE + if (key.isEmpty()) "" else "?key=" + java.net.URLEncoder.encode(key, "UTF-8")

    data class Page(val key: String, val title: String, val day: String, val made: String, val late: Boolean, val stale: Boolean, val evening: Boolean, val categories: List<Category>)
    data class Category(val key: String, val name: String, val count: Int, val said: String, val open: Boolean, val missing: String, val more: String, val rows: List<Row>)

    /** A card, or a group of them (`rows` not empty). */
    class Row(val json: JSONObject, val rows: List<Row> = emptyList()) {
        val group: Boolean = json.optString("group").isNotEmpty()
        val id: String = json.optString("id")
        val version: String = json.optString("version")
        val title: String = words(json, if (group) "name" else "title")
        val said: String = words(json, if (group) "said" else "words")
        val label: String = words(json, "label")
        val urgent: Boolean = json.optBoolean("urgent")
        val bad: Boolean = json.optBoolean("bad")
        val stream: String = words(json, "stream")
        val time: String = listOf(words(json, "when"), words(json, "clock")).filter { it.isNotEmpty() }.joinToString(", ")
        val since: String = json.optJSONObject("since")?.let { s -> listOf(words(s, "line"), words(s, "why")).filter { it.isNotEmpty() }.joinToString(". ") }.orEmpty()
        val main: CardRules.Main? = CardRules.main(json.optJSONObject("main"))
        val card: JSONObject? = json.optJSONObject("card")
        val ids: List<String> = TodayApi.words(json.optJSONArray("ids"))
        val laterDay: CardRules.LaterDay? = CardRules.laterDay(json.optJSONObject("later_day"))
        val canDrop: Boolean = json.optBoolean("can_drop") && (group || version.isNotEmpty() || !own(id))
        val canLater: Boolean = json.optBoolean("can_later") && laterDay != null
        val count: Int = if (group) json.optInt("count", rows.size) else 1
        /** Every card in it, itself when it is one. */
        val cards: List<Row> get() = if (group) rows else listOf(this)
    }

    private fun words(j: JSONObject, k: String): String = (j.opt(k) as? String).orEmpty().replace("**", "").trim()

    fun page(answer: JSONObject): Page? {
        val p = answer.optJSONObject("page") ?: return null
        val cats = TodayApi.list(p.optJSONArray("categories")).map { c ->
            val rows = TodayApi.list(c.optJSONArray("rows")).map(::row)
            // `missing` is a line, or a list of them.
            val missing = (c.opt("missing") as? JSONArray)?.let { TodayApi.words(it).joinToString(" ") } ?: words(c, "missing")
            Category(c.optString("key"), words(c, "name"), c.optInt("count"), words(c, "said"), c.optBoolean("open"), missing,
                words(c.optJSONObject("more") ?: JSONObject(), "line"), rows)
        }.filter { it.key.isNotEmpty() && it.name.isNotEmpty() }
        if (cats.isEmpty()) return null
        return Page(p.optString("key"), words(p, "title").ifEmpty { "Briefing" }, words(p, "day"), words(p, "made"), p.optBoolean("late"), p.optBoolean("stale"),
            p.optString("slot") == "pm", cats)
    }

    private fun row(j: JSONObject): Row = Row(j, if (j.optString("group").isEmpty()) emptyList() else TodayApi.list(j.optJSONArray("rows")).map(::row))

    /** Which are open: the laptop's own choice at first, then what he left open. */
    fun open(page: Page, was: Set<String>?): Set<String> = was ?: page.categories.filter { it.open }.map { it.key }.toSet()

    /** A swipe is there only when the laptop offers it, and never on a page made from a list it couldn't read. */
    fun drops(p: Page, r: Row): Boolean = !p.stale && r.canDrop && r.since.isEmpty()
    fun laters(p: Page, r: Row): Boolean = !p.stale && r.canLater && r.since.isEmpty()

    /** The card on his list changed after this page was made, so a swipe here would be about words he hasn't seen. */
    fun moved(r: Row, now: String): Boolean = r.version.isNotEmpty() && now.isNotEmpty() && r.version != now

    /** The laptop itself said yes or no. Anything else (no answer, a 502 on the way) may still have reached it. */
    fun settled(code: Int): Boolean = code in 200..499 && code != 408 && code != 429

    /** What a swipe sends. A group names the cards in it as he saw them. */
    fun body(r: Row, clientId: String, date: String = "", receipt: String = ""): JSONObject = JSONObject().put("id", r.id).put("client_id", clientId).apply {
        if (r.group) put("ids", JSONArray(r.ids)) else if (receipt.isEmpty()) put("version", r.version)
        if (date.isNotEmpty()) put("date", date)
        if (receipt.isNotEmpty()) put("receipt", receipt)
    }

    /** A link's button says which site it opens, unless its own words do. "" when it isn't one this app opens. */
    fun linkLabel(m: CardRules.Main): String {
        if (CardRules.saysWhere(m)) return m.label
        val u = try { java.net.URI(CardRules.target(m.id)) } catch (e: Exception) { return "" }
        val site = u.host.orEmpty().lowercase()
        if (u.scheme != "https" || u.rawUserInfo != null || site.isEmpty()) return ""
        return if (site == "calendar.google.com" && m.label == "Open in Calendar") m.label else "${m.label} (${site.removePrefix("www.")})"
    }

    /** The category the bar marks: the last one whose top is at or above the line, the first before any is. */
    fun at(tops: List<Int>, y: Int): Int = tops.indexOfLast { it <= y }.coerceAtLeast(0)

    /** "5 of 9": a card's place among all of its category's. */
    fun place(c: Category, r: Row): Pair<Int, Int> { val all = c.rows.flatMap { it.cards }; return all.indexOfFirst { it.id == r.id } + 1 to all.size }
}
