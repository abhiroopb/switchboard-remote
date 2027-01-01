package app.pmosinbox

import org.json.JSONObject

/**
 * What build 40 reads on a card and does with it (rt-3f4f377b341a; the names are the card contract of Dec 31 2026). Abhi, Wed Dec 30
 * 2026: "The main CTA should be the main option/choice for the card", "Swiping to the left should delete the to do (i.e. I just
 * want to drop it). Swiping right should save it for later." Every field is optional: without one the card draws as it did.
 * Pure logic, so it is unit-tested without Android.
 */
object CardRules {
    /** Whether a card shows or takes a code. The laptop sends `"code": null` on every ordinary Inbox card, so having the name is not enough. */
    fun coded(card: JSONObject): Boolean = !card.isNull("code")

    /** Any list as the phone may keep it: a card that shows or takes a code is left out, wherever it stands in it. A list with one left
     *  out loses its tag and its version's match, so the laptop never answers "unchanged" about a list the phone holds only part of. */
    fun kept(raw: String): String {
        if ("\"code\"" !in raw) return raw
        val page = JSONObject(raw)
        var cut = false
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> v.keys().asSequence().toList().forEach { walk(v.opt(it)) }
                is org.json.JSONArray -> {
                    for (i in v.length() - 1 downTo 0) {
                        val x = v.opt(i)
                        if (x is JSONObject && coded(x)) { v.remove(i); cut = true } else walk(x)
                    }
                }
            }
        }
        walk(page)
        if (!cut) return raw
        page.remove("tag")
        if (page.optString("version").isNotEmpty()) page.put("version", page.optString("version") + "~")
        return page.toString()
    }

    /** The one filled button: which of the card's own choices it is, and exactly what it says. */
    data class Main(val by: String, val id: String, val label: String)
    private val BY = setOf("option", "action", "button", "link", "clear")

    fun main(o: JSONObject?): Main? {
        val m = Main(o?.optString("by").orEmpty(), o?.optString("id").orEmpty(), o?.optString("label").orEmpty().trim().take(90))
        return if (m.by in BY && m.id.isNotBlank() && m.label.isNotEmpty() && (m.by != "clear" || m.id == "clear")) m else null
    }

    /** Where a link ends up: the laptop's page for a web address opens that address (security review, build 40). */
    fun target(id: String): String {
        if (!id.startsWith("/view?")) return id
        val refs = id.substringAfter('?').split('&').filter { it.startsWith("ref=") }
            .map { try { java.net.URLDecoder.decode(it.substring(4), "UTF-8").trim() } catch (e: Exception) { return "" } }
        return refs.firstOrNull { it.startsWith("http:", true) || it.startsWith("https:", true) || it.startsWith("//") } ?: id
    }

    /** A link the card doesn't list opens only when it is one of the laptop's own pages, or its label ends with the site it goes to:
     *  "Open return label (chairs.example)". */
    fun saysWhere(m: Main): Boolean {
        val to = target(m.id)
        if (to.startsWith("/view?")) return true
        val u = try { java.net.URI(to) } catch (e: Exception) { return false }
        val host = u.host?.lowercase() ?: return false
        val site = Regex("\\(([^()\\s]+)\\)$").find(m.label)?.groupValues?.get(1)?.lowercase() ?: return false
        return u.scheme == "https" && u.userInfo == null && '.' in site && (host == site || host.endsWith(".$site"))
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
    data class Fault(val key: String, val title: String, val what: String, val at: Long, val retry: Boolean, val drop: Boolean, val opens: String = "", val held: String = "",
                     /** The laptop's row as he saw it, sent back as it is. */
                     val version: String = "")

    fun faults(json: JSONObject): List<Fault> = TodayApi.list(json.optJSONArray("errors")).map { e ->
        Fault(e.optString("key"), e.optString("title").trim().ifBlank { "Something didn't go through" }, e.optString("what").trim(), TodayApi.time(e.optString("at")),
            e.optBoolean("retry"), e.optBoolean("drop"), e.optString("opens"), version = e.optString("version"))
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

    /** What to ask the laptop for in one go after a new list: every card with the version already here. Never one with a code. The ones
     *  that aren't here as they are now come first, so a long list is all here after a few rounds. */
    fun known(items: List<TodayItem>, have: (String) -> String?): String = items.filter { it.keeps }.sortedBy { have(it.key) == it.version }.take(MOST_KNOWN)
        .joinToString(",") { "${it.key}:${have(it.key).orEmpty()}" }
    const val MOST_KNOWN = 100
}
