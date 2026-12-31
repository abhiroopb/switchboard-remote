package app.pmosinbox

import org.json.JSONObject

/**
 * What build 40 reads on a card and does with it (rt-3f4f377b341a; the names are the card contract of Dec 31 2026). Abhi, Wed Dec 30
 * 2026: "The main CTA should be the main option/choice for the card", "Swiping to the left should delete the to do (i.e. I just
 * want to drop it). Swiping right should save it for later." Every field is optional: without one the card draws as it did.
 * Pure logic, so it is unit-tested without Android.
 */
object CardRules {
    /** A Handled page as the phone may keep it: a row that shows or takes a code is left out, and comes with the next answer. */
    fun kept(page: JSONObject): JSONObject = JSONObject(page.toString()).also { p ->
        fun strip(o: JSONObject) { o.optJSONArray("items")?.let { a -> o.put("items", org.json.JSONArray((0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { !it.has("code") })) } }
        strip(p)
        TodayApi.list(p.optJSONArray("groups")).forEach(::strip)
    }

    /** The one filled button: which of the card's own choices it is, and exactly what it says. */
    data class Main(val by: String, val id: String, val label: String)
    private val BY = setOf("option", "action", "button", "link", "clear")

    fun main(o: JSONObject?): Main? {
        val m = Main(o?.optString("by").orEmpty(), o?.optString("id").orEmpty(), o?.optString("label").orEmpty().trim().take(60))
        return if (m.by in BY && m.id.isNotBlank() && m.label.isNotEmpty() && (m.by != "clear" || m.id == "clear")) m else null
    }

    /** What a right swipe saves, named before it saves. */
    data class LaterDay(val label: String, val date: String, val heading: String)
    private val DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    fun laterDay(o: JSONObject?): LaterDay? {
        val d = LaterDay(o?.optString("label").orEmpty().trim().take(40), o?.optString("date").orEmpty(), o?.optString("heading").orEmpty())
        return if (d.label.isNotEmpty() && DATE.matches(d.date)) d else null
    }

    /** What is happening with a card after his tap: one line under its title. A state the app doesn't know is only the line. */
    data class Now(val line: String, val state: String, val at: String = "") {
        val failed: Boolean get() = state == "failed"
        val going: Boolean get() = state in setOf("sent", "queued", "working")
    }
    fun now(o: JSONObject?): Now? = o?.optString("line").orEmpty().trim().take(300).let { if (it.isEmpty()) null else Now(it, o!!.optString("state"), o.optString("at")) }

    /** What a swipe on a row does. A swipe never approves, answers or sends (the contract), so these are all there is. */
    enum class Swipe { NONE, DROP, LATER, GOT_IT }
    /** `known`: the laptop is new enough to say what a card allows. An older one keeps Got it both ways on what is only to read. */
    fun left(known: Boolean, canDrop: Boolean, read: Boolean): Swipe = if (canDrop) Swipe.DROP else if (!known && read) Swipe.GOT_IT else Swipe.NONE
    fun right(known: Boolean, canLater: Boolean, read: Boolean): Swipe = if (!known && read) Swipe.GOT_IT else if (canLater) Swipe.LATER else Swipe.NONE

    // --- errors -------------------------------------------------------------------------------------------------------------

    /** One thing that didn't go through: the laptop's own, or one the phone still holds (`held`, its Outbox id). */
    data class Fault(val key: String, val title: String, val what: String, val at: Long, val retry: Boolean, val drop: Boolean, val opens: String = "", val held: String = "")

    fun faults(json: JSONObject): List<Fault> = TodayApi.list(json.optJSONArray("errors")).map { e ->
        Fault(e.optString("key"), e.optString("title").trim().ifBlank { "Something didn't go through" }, e.optString("what").trim(), TodayApi.time(e.optString("at")),
            e.optBoolean("retry"), e.optBoolean("drop"), e.optString("opens"))
    }.filter { it.key.isNotEmpty() }.distinctBy { it.key }

    /** An answer waiting this long for the laptop counts as held. A tap that is on its way never flashes an error. */
    const val HELD_MS = 60_000L

    /** The phone's own: what didn't go, and what has waited a while. */
    fun held(items: List<OutboxLogic.Item>, now: Long, clock: (Long) -> String): List<Fault> =
        items.filter { it.state == OutboxLogic.NOT_SENT || it.waiting && now - it.createdAt >= HELD_MS }.map { i ->
            val said = i.text.trim().ifEmpty { "Your answer" }
            Fault("held:${i.id}", i.title, said + "\n" + OutboxLogic.stateLine(i, now, clock), i.createdAt,
                retry = OutboxLogic.canRetry(i, now), drop = i.cancellable, opens = i.card, held = i.id)
        }

    fun errorsLine(n: Int): String = if (n == 1) "1 thing didn't go through" else "$n things didn't go through"

    // --- the line to Nudges ---------------------------------------------------------------------------------------------------

    fun nudgesLine(o: JSONObject?): String = o?.optString("text").orEmpty().trim().take(160)

    // --- an open card's neighbours ------------------------------------------------------------------------------------------------

    /** A sideways drag: whether it takes the touch, and where it lands on letting go: 1 is the next card, -1 the one before. `dx`
     *  under 0 is a swipe to the left, which brings the next. Speeds are in the same direction as `dx`. */
    fun takesSide(dx: Float, dy: Float, slop: Float): Boolean = Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.5f
    fun lands(dx: Float, width: Float, speed: Float, flick: Float): Int {
        if (width <= 0f || dx == 0f) return 0
        val along = if (dx < 0) -speed else speed   // over 0: still moving the way it was dragged
        val far = Math.abs(dx) >= width * 0.3f
        return if (along >= flick || far && along > -flick) (if (dx < 0) 1 else -1) else 0
    }

    // --- the kept copy ----------------------------------------------------------------------------------------------------------------

    /** "Saved 5 min ago", said only when the copy is old enough to matter. */
    fun age(at: Long, now: Long): String {
        val min = (now - at) / 60_000
        return when {
            at <= 0L || min < 2 -> ""
            min < 60 -> "Saved $min min ago"
            min < 48 * 60 -> (min / 60).let { "Saved $it hour${if (it == 1L) "" else "s"} ago" }
            else -> "Saved ${min / 1440} days ago"
        }
    }

    /** What to ask the laptop for in one go after a new list: every card with the version already here. Never one with a code. */
    fun known(items: List<TodayItem>, have: (String) -> String?): String = items.filter { it.keeps }.take(MOST_KNOWN)
        .joinToString(",") { "${it.key}:${have(it.key).orEmpty()}" }
    const val MOST_KNOWN = 100
}
