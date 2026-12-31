package app.pmosinbox

import org.json.JSONObject

/**
 * The Handled page by day (GET /api/today/handled?stacked=1): each day's rows, its folded rows, then the closed groups at the end.
 * Abhi, Wed Dec 30 2026: "just show me what's important and fold routine. But when I open it up it should open cleanly". The
 * laptop decides what goes where. Pure logic, unit-tested.
 */
object HandledDays {
    /** How many rows a tap opens or adds, when the laptop doesn't say. */
    const val STEP = 10
    /** The most the laptop gives in one answer. */
    const val MOST = 100

    data class Fold(val key: String, val icon: String, val name: String, val said: String, val count: Int)

    /** `rows` is how many it has by itself, `count` those and its folded ones. `got` is what Got it sends, null for none. */
    data class Group(val key: String, val day: Boolean, val name: String, val count: Int, val rows: Int, val items: List<JSONObject>,
                     val folds: List<Fold>, val got: JSONObject?)

    /** Rows he opened under one key, and how many it has in all. */
    data class Open<T>(val rows: List<T>, val total: Int)

    /** Null from a laptop that sends no groups: the page then draws its `items`. */
    fun groups(json: JSONObject): List<Group>? = json.optJSONArray("groups")?.let { sent ->
        TodayApi.list(sent).filter { it.optString("key").isNotEmpty() }.map { g ->
            Group(g.optString("key"), g.optString("kind") == "day", g.optString("name"), g.optInt("count"), g.optInt("rows"),
                TodayApi.list(g.optJSONArray("items")), TodayApi.list(g.optJSONArray("folds")).map { f ->
                    Fold(f.optString("key"), f.optString("icon"), f.optString("name"), f.optString("said"), f.optInt("count")) },
                g.optJSONObject("got")?.takeIf { it.optString("id").startsWith("handled:day:") && it.optString("action") == "seen" })
        }
    }

    /** Everything that can be open. A key that isn't here any more closes. */
    fun keys(groups: List<Group>): Set<String> = groups.flatMap { g -> g.folds.map { it.key } + g.key }.toSet()

    /** A later page starts some rows early, so a row that is here already is dropped. */
    fun <T> joined(had: List<T>, got: List<T>, id: (T) -> String): List<T> = (had + got).distinctBy(id)

    /** How many rows to ask for so what he had open is all here again. */
    fun again(shown: Int, step: Int): Int = shown.coerceIn(minOf(step, MOST), MOST)

    /** The button that adds rows, "" when none are left. The last one says how many that is. */
    fun more(shown: Int, total: Int, step: Int): String = (total - shown).let { if (it <= 0) "" else "Show ${minOf(it, step)} more" }

    fun showing(shown: Int, total: Int): String = if (shown >= total) "Showing all $total" else "Showing the newest $shown of $total"

    /**
     * Where a list goes after it was drawn again: the first thing that was in view and still is on the page keeps its place, so a row
     * that left from above doesn't move what he reads. `was` is what was in view, each with how far from the top it stood.
     */
    fun keep(was: List<Pair<String, Int>>, now: Map<String, Int>, y: Int): Int =
        if (y <= 0) 0 else was.firstOrNull { it.first in now }?.let { (key, at) -> now.getValue(key) - at } ?: y
}
