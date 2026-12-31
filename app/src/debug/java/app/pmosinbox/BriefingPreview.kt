package app.pmosinbox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** The briefing's own page in the preview build (build 40). Every name and card is invented. files/today-variant "briefing" shows its line. */
object BriefingPreview {
    private const val KEY = "quiet:briefing:2030-06-11:pm"
    private val gone = HashSet<String>()
    private var opened = false

    fun line(): JSONObject? = if (opened) null else JSONObject().put("key", KEY).put("text", "Evening briefing · 3 highlights")

    private fun day(d: Long = 1) = java.time.LocalDate.now().plusDays(d)
    private fun row(kind: String, id: String, title: String, words: String, time: String = "", stream: String = "", label: String = "", urgent: Boolean = false, main: JSONObject? = null, swipes: Boolean = true) =
        JSONObject().put("kind", kind).put("id", "brief:2030-06-11-pm:$id").put("version", "v1").put("title", title).put("words", words).put("when", time).put("stream", stream)
            .put("label", label).put("urgent", urgent).apply {
                if (main != null) put("main", main)
                if (swipes) put("can_drop", true).put("can_later", true).put("later_day", JSONObject().put("label", "Tomorrow").put("date", day().toString()))
            }
    private fun link(label: String) = JSONObject().put("by", "link").put("id", "/view?ref=notes%2Fshed.md").put("label", label)
    private fun cat(key: String, name: String, said: String, open: Boolean, vararg rows: JSONObject): JSONObject {
        val here = rows.filter { it.optString("id") !in gone }
        val n = here.sumOf { if (it.has("group")) it.getInt("count") else 1 }
        return JSONObject().put("key", key).put("name", name).put("count", n).put("said", if (n == 0) "Nothing here" else said).put("open", open).put("rows", JSONArray(here))
    }

    private fun page(): JSONObject {
        val letters = listOf("Garden Weekly", "Harbor Books", "Trail Notes").mapIndexed { i, w -> row("handled", "n$i", w, "Archived under Newsletters", "6:0$i PM", "Email") }
        val news = JSONObject().put("group", "news").put("id", "brief:2030-06-11-pm:g-news").put("icon", "news").put("name", "3 newsletters archived").put("said", "Garden Weekly, Harbor Books, Trail Notes")
            .put("count", 3).put("rows", JSONArray(letters)).put("ids", JSONArray(letters.map { it.getString("id") })).put("can_drop", true).put("can_later", true)
            .put("later_day", JSONObject().put("label", "Tomorrow").put("date", day().toString()))
        return JSONObject().put("key", KEY).put("slot", "pm").put("title", "Evening briefing").put("day", "Tue Jun 11").put("made", "2030-06-12T05:00:00+00:00").put("categories", JSONArray()
            .put(cat("high", "Highlights", "1 security check first, then what is due", true,
                row("item", "h1", "Was this Fern and Kettle sign-in yours?", "Chrome on a new laptop. Nothing here explains it.", "Tue Jun 11, 11:33 AM", "Account", "Security check", true, link("Review it")),
                row("item", "h2", "Confirm the lesson days with Ana", "The days are for the first week of the trip.", "Due Wed Jun 12", "Trip Planning", "Due tomorrow", main = link("Draft the message")),
                row("item", "h3", "Send the desk lamp exchange", "It asks if the exchange can ship by Friday.", "Drafted 4:46 PM", "Shopping", "Draft ready", main = link("Review and send"))))
            .put(cat("calendar", "Tomorrow", "Wed Jun 12, from your calendar", true,
                row("event", "e1", "Dentist", "Bring the new card.", "9:00 AM to 9:45 AM", "", main = link("Open in Calendar")),
                row("event", "e2", "Dinner with Pat", "The place by the harbor.", "7:00 PM", "", main = link("Open in Calendar"))))
            .put(cat("done", "Work completed today", "Trip Planning, Garden Watering", false,
                row("item", "d1", "The mail hold is filed", "From Fri Jun 21 to Mon Jul 1.", "3:10 PM", "Trip Planning", main = link("Open the confirmation")),
                row("item", "d2", "Watering plan written", "Soak twice a week.", "5:20 PM", "Garden Watering").put("since", JSONObject().put("line", "Done since").put("why", "You picked it at 6 PM"))))
            .put(cat("handled", "Handled", "1 to look at, 3 in groups", false,
                row("handled", "a1", "Your parking details for tomorrow", "Archived under Notifications", "6:00 PM", "Email", main = link("Open the email")), news))
            .put(cat("queued", "Queued for later", "Next: Wed Jun 12", false,
                row("job", "q1", "Check the train prices again", "A worker starts this on Wed Jun 12, about 9 AM.", "Wed Jun 12", "Trip Planning", main = JSONObject().put("by", "button").put("id", "run-now").put("label", "Run it now"))))
            .put(cat("else", "Everything else", "1 update", false, row("line", "x1", "The tablet app updated itself", "", "", "Switchboard")).put("missing", "The weather couldn't be read.")))
    }

    @Synchronized fun get(path: String): JSONObject {
        Thread.sleep(200)
        if (path.startsWith(BriefingLogic.EARLIER)) return JSONObject().put("ok", true).put("briefings", JSONArray()
            .put(JSONObject().put("key", KEY).put("title", "Evening briefing").put("day", "Tue Jun 11").put("said", "3 highlights").put("opened", true))
            .put(JSONObject().put("key", "quiet:briefing:2030-06-11:am").put("title", "Morning briefing").put("day", "Tue Jun 11").put("said", "nothing needs you").put("opened", true)))
        opened = true
        return JSONObject().put("ok", true).put("page", page())
    }

    fun owns(body: JSONObject): Boolean = BriefingLogic.own(body.optString("id"))

    @Synchronized fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
        val id = body.optString("id")
        val out = JSONObject().put("ok", true)
        return 200 to when (path) {
            TodayApi.BACK -> { gone.remove(id); out.put("message", "It's back.") }
            TodayApi.DROP -> { gone.add(id); out.put("message", "Dropped.").put("undo_label", "Undo").put("receipt", "r1") }
            TodayApi.LATER -> { gone.add(id); out.put("message", "Saved for tomorrow.").put("undo_label", "Undo").put("receipt", "r1").put("tier", "later") }
            else -> { gone.add(id); out.put("message", "It is starting now.") }
        }
    }

    /** files/today-variant "unsent": two CoS messages that didn't send, as an earlier build kept them. Written before the list is read. */
    fun unsent(app: Context) {
        val now = System.currentTimeMillis()
        fun item(n: Int, text: String, ago: Long) = JSONObject().put("id", "preview0unsent0$n").put("kind", "cos").put("path", "/api/cos/send")
            .put("body", JSONObject().put("text", text).put("client_id", "preview0unsent0$n")).put("title", "Message to CoS").put("field", "text").put("created_at", now - ago)
            .put("state", OutboxLogic.NOT_SENT).put("note", "The laptop kept refusing it (HTTP 502), so it was not sent.").put("done_at", now - ago + 1000)
        val dir = java.io.File(app.filesDir, "outbox").apply { mkdirs() }
        java.io.File(dir, "outbox.json").writeText(JSONArray().put(item(1, "I left the shed key with Pat this morning", 100_000)).put(item(2, "Move the dentist to Friday if they have a place", 80_000)).toString())
    }
}
