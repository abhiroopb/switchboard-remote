package app.pmosinbox

/**
 * Today and Done in the Nudges tab (Switchboard 1.9.4, rt-bce441e1aa84). Abhi picked (a) on the design card, Mon Dec 21
 * 2026 10:28 AM MYT: "Today is a short brief plus only what needs you, with sign-ins you didn't make first. Done lists
 * everything handled for you by group, with Bring back and a weekly score. Your rules open from any group."
 *
 * The laptop sends a `parts` block in the overview (nudge_parts.py, feed protocol 4). This app draws two segments from
 * it; an overview without it (an older laptop) draws the tab as 1.9.3 did. Every text arrives phone-masked.
 *
 * Pure logic on plain values, so it is unit tested; NudgesTab reads the JSON and draws.
 */
object NudgesParts {
    const val ALERT = "/api/nudges/alert"
    const val RULE = "/api/nudges/rule"
    const val TODAY = "today"
    const val DONE = "done"
    /** The laptop refuses a longer Except line. */
    const val EXCEPT_MAX = 200
    /** A bar at or above this share of the busiest hour is drawn in the highlight color. */
    const val PEAK_SHARE = 0.6f

    data class Alert(val key: String, val tag: String, val source: String, val time: String, val title: String,
                     val line: String, val notMe: Boolean, val buttons: List<NudgesLogic.Option>)
    data class CalLine(val time: String, val what: String)
    data class Chart(val line: String, val bars: List<Int>, val labels: List<Pair<Int, String>>)
    data class Group(val key: String, val name: String, val line: String, val count: Int, val back: Int,
                     val chart: Chart?, val rule: String)
    data class Rule(val key: String, val name: String, val title: String, val line: String, val from: String,
                    val used: String, val on: Boolean, val choice: String, val choices: List<NudgesLogic.Option>,
                    val except: String, val saved: String)
    data class Said(val ok: Boolean, val text: String, val reload: Boolean)

    /** The Done today bucket cards to draw on top of Done when the laptop's Done part failed: no groups and no Since
     *  line. A Since line with no groups means nothing was handled yet, so no card repeats what Today lists. */
    fun doneFallback(groupsDrawn: Int, since: String, doneToday: List<NudgesLogic.Bucket>): List<NudgesLogic.Bucket> =
        if (groupsDrawn == 0 && since.isBlank()) doneToday else emptyList()

    /** The part to show: what he picked last, else Today. */
    fun shown(part: String?): String = if (part == DONE) DONE else TODAY

    /** "Today · 3" while something needs him, "Today" when nothing does. */
    fun segment(part: String, count: Int): String = when (part) {
        DONE -> "Done"
        else -> if (count > 0) "Today · $count" else "Today"
    }

    fun segmentSpoken(part: String, count: Int): String = when (part) {
        DONE -> "Done, what was handled for you"
        else -> if (count > 0) "Today, $count ${if (count == 1) "thing needs" else "things need"} you" else "Today, nothing needs you"
    }

    fun alertSpoken(a: Alert): String = listOf(a.tag, a.source, a.title, a.line, a.time)
        .map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString(" ") { if (it.last() in ".?!") it else "$it." }

    fun groupCount(g: Group): String = g.count.toString()

    fun groupSpoken(g: Group): String = "${g.name}, ${g.count}. ${g.line}" +
        (if (g.back > 0) " ${g.back} brought back." else "") + " Opens the list."

    fun calendarText(c: CalLine): String = listOf(c.time, c.what).filter { it.isNotBlank() }.joinToString("  ")

    /** Bar heights in pixels for `maxPx`: the busiest hour fills it, an empty hour gets a sliver so the axis shows. */
    fun barHeights(bars: List<Int>, maxPx: Int): List<Int> {
        val top = bars.maxOrNull() ?: 0
        if (top <= 0) return bars.map { 1 }
        return bars.map { v -> if (v <= 0) 1 else maxOf(2, (v.toLong() * maxPx / top).toInt()) }
    }

    /** Which bars to draw in the highlight color: the busy stretch around the peak. */
    fun peaks(bars: List<Int>): List<Boolean> {
        val top = bars.maxOrNull() ?: 0
        return bars.map { top > 0 && it >= top * PEAK_SHARE }
    }

    fun chartSpoken(c: Chart): String = "Chart of when they came. ${c.line}"

    /** Whether the sheet holds a change worth sending. */
    fun ruleDirty(r: Rule, choice: String, except: String, on: Boolean): Boolean =
        r.choice != choice || r.except.trim() != except.trim() || r.on != on

    fun exceptBlocked(text: String): String? =
        if (text.trim().length > EXCEPT_MAX) "Keep Except under $EXCEPT_MAX characters." else null

    /** The current choice's label, for the All rules list. */
    fun choiceLabel(r: Rule): String = r.choices.firstOrNull { it.key == r.choice }?.label.orEmpty() +
        (if (!r.on) " · off" else "")

    /** What he sees after an alert answer or a rule save. A live tap only: one the laptop never got is never held. */
    fun said(code: Int, error: String, line: String): Said = when {
        code in 200..299 -> Said(true, line.ifBlank { "Saved." }, true)
        code == -1 -> Said(false, "This phone isn't paired. Pair it again from Settings.", false)
        code == 0 -> Said(false, error.ifBlank { "Can't reach the laptop. Nothing changed. Tap again when it's back." }, false)
        code == 409 -> Said(false, NudgesLogic.sentence(error.ifBlank { "That changed on the laptop. Pull down to refresh." }), true)
        else -> Said(false, NudgesLogic.sentence(error.ifBlank { "The laptop said no. Nothing changed." }), false)
    }
}
