package app.pmosinbox

import android.app.DatePickerDialog
import android.view.View
import android.widget.PopupMenu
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
        DateLogic.placed(sent, moved, android.os.SystemClock.elapsedRealtime(), { it.heading }, ::apply) { it.row }

    private fun move(date: String, tier: String, heading: String) = DateLogic.Move(date, tier, heading, android.os.SystemClock.elapsedRealtime())

    private fun apply(i: TodayItem, m: DateLogic.Move) = TodayItem(JSONObject(i.json.toString()).apply {
        put("tier", m.tier)
        put("list_heading", m.heading)
        put("due_at", DateLogic.endOf(m.date, tab.zone))
        if (m.date.isNotEmpty()) remove("dates")
    })

    /** The row's button, or null when the laptop sent no days for it. */
    fun button(i: TodayItem, scale: Float): View? {
        if (i.dates.isEmpty()) return null
        if (i.key in busy) return TodayLook.button(host, "Saving…", TodayLook.side(TodayLook.dark(host)), filled = false, sp = 15f * scale) {}.apply { isEnabled = false }
        return TodayLook.button(host, "Set a date", TodayLook.side(TodayLook.dark(host)), filled = false, sp = 15f * scale) { v ->
            val menu = PopupMenu(host, v)
            i.dates.forEachIndexed { n, d -> menu.menu.add(0, n, n, d.label) }
            menu.menu.add(0, PICK, PICK, "Pick a date")
            menu.setOnMenuItemClickListener { m -> if (m.itemId == PICK) pick(i) else i.dates.getOrNull(m.itemId)?.let { save(i, it.date, it) }; true }
            host.track(menu).show()
        }.apply { contentDescription = "Set a date for ${i.title}" }
    }

    private fun pick(i: TodayItem) {
        val today = LocalDate.now(tab.zone)
        val d = DatePickerDialog(host, { _, y, m, day -> save(i, LocalDate.of(y, m + 1, day).toString(), null) }, today.year, today.monthValue - 1, today.dayOfMonth)
        d.datePicker.minDate = today.atStartOfDay(tab.zone).toInstant().toEpochMilli()
        host.track(d) {}
        d.show()
    }

    private fun save(i: TodayItem, date: String, day: DateLogic.Day?) {
        if (tab.onlySaved) { host.snack(tab.anchor, InboxCache.WAIT_FOR_LIVE); return }
        if (!busy.add(i.key)) return
        if (day != null) moved[i.key] = move(date, day.tier, day.heading)
        send(i, i.clearBody().put("version", i.version).put("date", date)) { got ->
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
        moved[i.key] = move(back.optString("date"), "later", i.heading)
        send(i, JSONObject().put("id", i.key).put("date", back.optString("date")).put("aside", back.optBoolean("aside")).put("undo", true), before) { got ->
            host.snack(tab.anchor, TodayApi.said(got)) }
        tab.moved()
    }

    private fun send(i: TodayItem, body: JSONObject, before: DateLogic.Move? = null, done: (JSONObject) -> Unit) {
        val tap = CardAnswers.now(host)
        body.put("key", i.key).put("client_id", TodayTab.newId())
        Thread {
            val (code, json) = try { host.api.postJson(PATH, CardAnswers.timed(host, PATH, body, tap), timeoutS = 30) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                busy.remove(i.key)
                if (host.isDestroyed) return@runOnUiThread
                if (code in 200..299) done(json)
                else {
                    if (before == null) moved.remove(i.key) else moved[i.key] = before
                    // With no answer it may have been saved: the list that comes next says which.
                    host.snack(tab.anchor, if (code == 0) "The laptop didn't answer. Look at the row again before you set the date." else
                        "Not saved. " + TodayApi.said(json).ifBlank { "Try again." })
                }
                tab.moved()
                tab.ask()
            }
        }.start()
    }

    companion object {
        const val PATH = "/api/today/date"
        private const val PICK = 100
    }
}

/** The parts with no Android in them, for the tests. */
object DateLogic {
    /** One of the laptop's days: what its button says, the day, and where the row goes. */
    data class Day(val label: String, val date: String, val tier: String, val heading: String)

    /** Where a row he dated is going, and when he dated it. */
    data class Move(val date: String, val tier: String, val heading: String, val at: Long)
    private const val HOLD_MS = 60_000L

    /** The laptop's rows with the moved ones in their new places. A move is over once the laptop shows it, its row is gone, or a
     *  minute has passed. */
    fun <T> placed(sent: List<T>, moved: MutableMap<String, Move>, now: Long, heading: (T) -> String, apply: (T, Move) -> T, row: (T) -> TodayLogic.Row): List<T> {
        moved.entries.removeAll { (key, m) ->
            val there = sent.firstOrNull { row(it).key == key }
            there == null || now - m.at > HOLD_MS || heading(there) == m.heading && row(there).tier == TodayLogic.Tier.of(m.tier)
        }
        if (moved.isEmpty()) return sent
        val (going, rest) = sent.partition { row(it).key in moved }
        return merge(rest, going.map { apply(it, moved.getValue(row(it).key)) }, row)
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
