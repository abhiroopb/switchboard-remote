package app.pmosinbox

import android.view.View
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * "Set a date" on a row under No date (2.0.0's last build, rt-548377e78567). Abhi, Thu Dec 24 2026: "Organize "Later" as "No date"
 * (first so I can set a date)". The laptop sends the days and says which heading each goes under (today_dates.py), so the row
 * moves the moment he picks one. The date is saved on the laptop, to the to-do itself when there is one.
 */
class SetDate(private val host: MainActivity, private val tab: TodayTab) {

    /** Rows moved here that the laptop's list doesn't show there yet, by key. */
    private val moved = HashMap<String, DateLogic.Move>()
    private val busy = HashSet<String>()

    /** The laptop's list with those rows where they are going. Always from its own rows, so one that wasn't saved is back where
     *  it was (code review). */
    fun placed(sent: List<TodayItem>): List<TodayItem> =
        DateLogic.placed(sent, moved, android.os.SystemClock.elapsedRealtime(), { it.heading }, ::apply, { it.version }, { it.json.optString("again") }) { it.row }

    /** A row he put off goes where the laptop will put it (ActionSheet.later), or back to where it was. */
    fun hold(key: String, m: DateLogic.Move?) {
        if (m == null) moved.remove(key) else moved[key] = m
        tab.moved()
    }

    private fun move(date: String, tier: String, heading: String) = DateLogic.Move(date, tier, heading, android.os.SystemClock.elapsedRealtime())

    private fun apply(i: TodayItem, m: DateLogic.Move) = TodayItem(JSONObject(i.json.toString()).apply {
        put("tier", m.tier)
        put("list_heading", m.heading)
        put("due_at", DateLogic.endOf(m.date, tab.zone))
        if (m.date.isNotEmpty()) remove("dates")
        if (m.why.isNotEmpty()) { put("why", m.why); put("put_off", true); remove("work") }     // as the laptop sends one he put off
    })

    /** The row's button, or null when the laptop sent no days for it. */
    fun button(i: TodayItem, scale: Float): View? {
        if (i.dates.isEmpty()) return null
        if (i.key in busy) return TodayLook.button(host, "Saving…", TodayLook.side(TodayLook.dark(host)), filled = false, sp = 15f * scale) {}.apply { isEnabled = false }
        return TodayLook.button(host, "Set a date", TodayLook.side(TodayLook.dark(host)), filled = false, sp = 15f * scale) { v ->
            DayPicker.open(host, v, i.dates, LocalDate.now(tab.zone)) { save(i, it.date, it.takeIf { d -> d.heading.isNotEmpty() }) }
        }.apply { contentDescription = "Set a date for ${i.title}" }
    }

    private fun save(i: TodayItem, date: String, day: DateLogic.Day?) {
        if (!busy.add(i.key)) return
        val mine = day?.let { move(date, it.tier, it.heading) }?.also { moved[i.key] = it }
        send(i, i.clearBody().put("version", i.version).put("date", date), mine) { got ->
            // A day from the calendar has its heading in the answer, and so does one the laptop places elsewhere.
            moved[i.key] = move(date, got.optString("tier", "later"), got.optString("heading"))
            val back = got.optJSONObject("undo")
            if (back == null) host.snack(tab.anchor, TodayApi.said(got))
            else host.snackAction(tab.anchor, TodayApi.said(got).ifBlank { "The date is set." }, "Undo", 8000) { undo(i, back) }
        }
        tab.moved()
    }

    private fun undo(i: TodayItem, back: JSONObject) {
        if (!busy.add(i.key)) return
        val before = moved[i.key]
        val mine = move(back.optString("date"), "later", i.heading).also { moved[i.key] = it }
        val body = JSONObject().put("id", i.key).put("date", back.optString("date")).put("aside", back.optBoolean("aside")).put("undo", true)
        send(i, TodayApi.undoing(body, TodayApi.receipt(back)), mine, before) { got ->
            host.snack(tab.anchor, TodayApi.said(got)) }
        tab.moved()
    }

    /** `mine`: where this tap moved the row. Not saved, the row goes back to `before`, unless a later tap has moved it since. */
    private fun send(i: TodayItem, body: JSONObject, mine: DateLogic.Move?, before: DateLogic.Move? = null, done: (JSONObject) -> Unit) {
        val undoing = body.optBoolean("undo")
        val tap = CardAnswers.now(host)
        body.put("key", i.key).put("client_id", TodayTab.newId())
        Thread {
            val (code, json) = try { host.api.postJson(PATH, CardAnswers.timed(host, PATH, body, tap), timeoutS = 30) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                busy.remove(i.key)
                if (host.isDestroyed) return@runOnUiThread
                if (code in 200..299) done(json)
                else {
                    // An Undo's own move is dropped at once while the list still shows the row there, so "no move" is this tap's too.
                    if (mine != null && moved[i.key].let { it == null || it === mine }) {
                        // An Undo with no answer may have been done, so it holds no day against the list that comes next.
                        if (before == null || undoing && code == 0) moved.remove(i.key) else moved[i.key] = before }
                    // With no answer it may have been saved: the list that comes next says which.
                    if (undoing) host.snack(tab.anchor, if (code == 0) "The laptop didn't answer, so it may or may not be undone. Look at it again." else
                        TodayApi.said(json).ifBlank { "Not undone. Try again." })
                    else host.snack(tab.anchor, if (code == 0) "The laptop didn't answer. Look at the row again before you set the date." else
                        "Not saved. " + TodayApi.said(json).ifBlank { "Try again." })
                }
                tab.moved()
                tab.ask()
            }
        }.start()
    }

    companion object {
        const val PATH = "/api/today/date"
    }
}

/** A page's part in putting an item off. What he does on one page shows on every page that has the item. */
interface DayPage<I> {
    fun undone(i: I)
    fun day(i: I, to: DateLogic.Move?)
    fun left(i: I)

    /** What the laptop said to a day he picked. */
    sealed class Reply {
        object Saved : Reply()
        /** It is after the due date, so only his yes saves it. */
        object Ask : Reply()
        data class No(val line: String) : Reply()
    }

    companion object {
        fun <I> go(pages: List<DayPage<I>>, i: I, to: DateLogic.Move) { for (p in pages) p.day(i, to) }

        /** He put it off on `from`. The row moves first, then his page goes on: the other way round, One by one still sees the step
         *  on the list, takes it for one that came back, and counts wrong. */
        fun <I> leave(pages: List<DayPage<I>>, from: DayPage<I>, i: I, to: DateLogic.Move) { go(pages, i, to); from.left(i) }

        /** Back where it was. `undone` first: `day` draws at once, and One by one asks then whether he took it back. */
        fun <I> back(pages: List<DayPage<I>>, i: I) { for (p in pages) { p.undone(i); p.day(i, null) } }

        fun reply(code: Int, confirm: Boolean, said: String): Reply = when {
            code in 200..299 -> Reply.Saved
            code == 409 && confirm -> Reply.Ask
            code == 0 -> Reply.No("The laptop didn't answer, so it may or may not be saved. Look again before you tap.")
            else -> Reply.No("Not saved. " + said.ifBlank { "Try again." })
        }
    }
}

/** The parts with no Android in them, for the tests. */
object DateLogic {
    /** One of the laptop's days: what its button says, the day, and where the row goes. */
    data class Day(val label: String, val date: String, val tier: String, val heading: String)

    /** Where a row he dated is going, and when he dated it. `why` and `version` are for one he put off: its new line, and the
     *  version he tapped. A project's row keeps its key when newer results come, and those are not what he put off. */
    data class Move(val date: String, val tier: String, val heading: String, val at: Long, val why: String = "", val version: String = "")
    private const val HOLD_MS = 60_000L

    /** The laptop's rows with the moved ones in their new places. A move is over once the laptop shows it, its row is gone, or a
     *  minute has passed. One he put off must show its new day too: two days can share a heading ("This week"). With no day, the
     *  laptop may still name one, since it comes back when it is due. */
    fun <T> placed(sent: List<T>, moved: MutableMap<String, Move>, now: Long, heading: (T) -> String, apply: (T, Move) -> T,
                   version: (T) -> String = { "" }, again: (T) -> String = { "" }, row: (T) -> TodayLogic.Row): List<T> {
        moved.entries.removeAll { (key, m) ->
            val there = sent.firstOrNull { row(it).key == key }
            there == null || now - m.at > HOLD_MS || m.version.isNotEmpty() && version(there) != m.version || heading(there) == m.heading && row(there).tier == TodayLogic.Tier.of(m.tier) && (m.why.isEmpty() || m.date.isEmpty() || again(there) == m.date)
        }
        if (moved.isEmpty()) return sent
        val (going, rest) = sent.partition { row(it).key in moved }
        return merge(rest, going.map { apply(it, moved.getValue(row(it).key)) }, row)
    }

    /** The days he can see something again: the laptop's that are still ahead, since its list can be from before midnight, and
     *  No date last. */
    fun again(sent: List<Day>, today: LocalDate): List<Day> =
        sent.filter { d -> d.date.isNotEmpty() && try { LocalDate.parse(d.date) > today } catch (e: java.time.DateTimeException) { false } } +
            (sent.firstOrNull { it.date.isEmpty() } ?: Day(NO_DATE, "", "later", NO_DATE))

    /** Where a row he puts off goes at the tap. A day from the calendar has no heading until the laptop answers, so its row waits
     *  under the day itself. */
    fun putOff(day: Day, version: String, at: Long): Move = Move(day.date, "later", day.heading.ifEmpty { said(day.date) }, at,
        if (day.date.isEmpty()) "You put this off with no date." else "You'll see this again ${said(day.date)}.", version)

    /** "Mon Dec 28", as the laptop says a day. */
    fun said(date: String): String = try {
        java.time.format.DateTimeFormatter.ofPattern("EEE MMM d", java.util.Locale.US).format(LocalDate.parse(date))
    } catch (e: java.time.DateTimeException) { NO_DATE }
    private const val NO_DATE = "No date"

    /** What the button says: a card to read is saved, a step is put off, and one that already waits gets another day. */
    fun word(tier: TodayLogic.Tier): String = when (tier) {
        TodayLogic.Tier.READ -> "Save for later"
        TodayLogic.Tier.LATER -> "Change the day"
        else -> "Do later"
    }

    /** The end of that day where he is, as the laptop writes a due time, or "" for no day. */
    fun endOf(date: String, zone: ZoneId): String = try {
        if (date.isEmpty()) "" else LocalDate.parse(date).atTime(23, 59, 59).atZone(zone).toInstant().toString()
    } catch (e: java.time.DateTimeException) { "" }

    /** Moved rows go before the first later one, and one with no day leads its page: the laptop's own order (one_list._order). */
    fun <T> merge(rest: List<T>, going: List<T>, row: (T) -> TodayLogic.Row): List<T> {
        val out = rest.toMutableList()
        for (g in going) {
            val r = row(g)
            val at = out.indexOfFirst { row(it).tier == r.tier && (r.dueAt == 0L || row(it).dueAt > r.dueAt) }
            if (at >= 0) out.add(at, g)
            else out.add(out.indexOfLast { row(it).tier == r.tier } + 1, g)
        }
        return out
    }
}
