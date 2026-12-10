package app.pmosinbox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The preview build's invented sample data (debug builds only; never in a release APK). Every name and ask here is
 * made up, for screenshots and design review without a laptop.
 */
object PreviewData {
    @JvmStatic
    fun install(context: Context) {
        val prefs = Prefs(context)
        prefs.host = "laptop.example-tailnet.ts.net"
        prefs.paired = true
        prefs.inboxCookie = "preview"
        prefs.lockEnabled = false
        prefs.lastOkAt = System.currentTimeMillis()
        Api.preview = object : Api.Preview {
            override fun get(path: String): JSONObject = when {
                path.startsWith("/api/inbox") -> inbox()
                path.startsWith("/api/cos/older") -> older("c")
                path.startsWith("/api/cos") -> cos()
                path.startsWith("/api/session/older") -> older("s")
                path.startsWith("/api/session") -> session()
                path.startsWith("/api/workers") -> workers()
                path.startsWith("/api/workstreams") -> JSONObject().put("workstreams", JSONArray()
                    .put(ws("trip-planning", "🧳", "Trip Planning")).put(ws("garden", "🌱", "Garden Watering"))
                    .put(ws("reading-list", "📚", "Reading List")).put(ws("bike-repair", "🛠️", "Bike Repair")))
                path.startsWith("/api/worker?") -> JSONObject().put("status", "Running for 12 min")
                    .put("report", "**Done.** Booked the 9:40 AM train and saved the receipt in the trip folder.\n\n- Seats 14A and 14B\n- Refundable until Friday")
                    .put("messages", JSONArray().put(JSONObject().put("text", "Checking fares for Saturday morning.")))
                else -> JSONObject()
            }

            override fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
                Thread.sleep(250)
                return when {
                    path == "/api/cos/send" -> 200 to JSONObject().put("state", "accepted").put("id", "p" + System.nanoTime())
                    path == "/api/inbox/swipe" -> 200 to JSONObject().put("state", body.optString("action"))
                    path.startsWith("/api/inbox/") -> 202 to JSONObject().put("state", "accepted").put("id", "j1")
                    path == "/api/session/send" -> 202 to JSONObject().put("state", "accepted").put("id", "s1")
                    path == "/api/workers/new" -> 202 to JSONObject().put("state", "accepted").put("id", "l1")
                    path == "/api/upload" -> 200 to JSONObject().put("state", "stored").put("id", "20261210-091500-0000000" + (System.nanoTime() % 10))
                    else -> 404 to JSONObject()
                }
            }

            override fun bytes(path: String): Pair<String, ByteArray>? =
                if (path.startsWith("/api/upload/")) "image/jpeg" to sampleImage(path.contains("thumb")) else null
        }
    }

    /** An invented picture for attached-image previews: a sky, a hill and a sun. */
    private fun sampleImage(thumb: Boolean): ByteArray {
        val w = if (thumb) 240 else 1200
        val h = if (thumb) 180 else 900
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        c.drawColor(0xFF9FD3F0.toInt())
        p.color = 0xFFF5C542.toInt(); c.drawCircle(w * 0.75f, h * 0.3f, h * 0.12f, p)
        p.color = 0xFF4E8A5B.toInt(); c.drawOval(-w * 0.2f, h * 0.55f, w * 0.9f, h * 1.5f, p)
        p.color = 0xFF2F6B4F.toInt(); c.drawOval(w * 0.4f, h * 0.65f, w * 1.3f, h * 1.6f, p)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun ws(slug: String, emoji: String, name: String) = JSONObject().put("slug", slug).put("emoji", emoji).put("name", name)

    private fun opt(letter: String, label: String, body: String, lean: Boolean = false, reason: String = "",
                    ownerOnly: Boolean = false, work: Boolean = true) =
        JSONObject().put("letter", letter).put("label", label).put("sentence", body).put("body", body)
            .put("reply", "Go with ($letter): $label").put("lean", lean).put("default", false).put("record_only", !work)
            .put("effect", if (work) "starts a worker to continue" else "records the answer only")
            .put("reason", reason).put("owner_only", ownerOnly).put("needs_work", work)

    private fun action(id: String, label: String, body: String, style: String) =
        JSONObject().put("id", id).put("label", label).put("body", body).put("style", style)

    private fun item(key: String, kind: String, emoji: String, name: String, situation: String, age: String,
                     options: JSONArray = JSONArray(), body: String = "", actions: JSONArray = JSONArray(),
                     section: String = "needs_you", title: String = "", links: JSONArray = JSONArray(),
                     composer: Boolean = true, group: String = "", groupTitle: String = "", note: String = "",
                     later: Boolean = true) = JSONObject().put("key", key).put("version", "v1").put("kind", kind)
        .put("emoji", emoji).put("workstream_name", name).put("ask", situation).put("summary", situation).put("context", body)
        .put("note", note).put("group", group).put("group_title", groupTitle).put("age", age).put("state", if (kind == "followup") "step for you" else "blocked").put("tab", "")
        .put("continues", false).put("options", options).put("dismissable", kind == "followup")
        .put("section", section).put("situation", situation).put("body", body).put("title", title).put("links", links)
        .put("actions", actions).put("composer", JSONObject().put("enabled", composer).put("hint", "Answer in your own words"))
        .put("swipe", JSONObject().put("dismiss", true).put("later", later))

    private fun inbox(): JSONObject {
        val asks = JSONArray()
            .put(item("a1", "question", "🧳", "Trip Planning", "You pick the Saturday train. Both have two seats together.", "8 min ago",
                JSONArray().put(opt("a", "You book the 9:40 AM", "The worker books the 9:40 AM train, arriving 12:05 PM. It is **12% cheaper** and leaves time for lunch.",
                        lean = true, reason = "Cheapest fare, and the only one with a lunch stop"))
                    .put(opt("b", "You book the 11:10 AM", "The worker books the 11:10 AM train, arriving 1:30 PM. You get a slower morning but miss the lunch booking."))
                    .put(opt("c", "You wait", "Nothing is booked yet. The worker checks again tomorrow at 9 AM, and the held seats may go.", work = false)),
                body = "Fares checked this morning:\n\n1. **9:40 AM**: arrives 12:05 PM, two seats in coach 4\n2. **11:10 AM**: arrives 1:30 PM, two seats in coach 2\n\n- Both are refundable until Friday\n- Held until `6 PM` today"))
            .put(item("a2", "question", "🌱", "Garden Watering", "You decide on tonight's watering. Rain is forecast after midnight.", "35 min ago",
                JSONArray().put(opt("a", "You water tonight", "The timer runs the back beds for 15 minutes at 8 PM."))
                    .put(opt("b", "You skip tonight", "The worker skips tonight and checks the rain gauge at 7 AM.", lean = true,
                        reason = "The forecast gives a 70% chance of 10 mm")),
                body = "> The back beds were last watered two days ago."))
            .put(item("c1", "cos_ask", "🧭", "CoS", "You choose which errand CoS plans first tomorrow.", "20 min ago",
                JSONArray().put(opt("1", "You start with the bike shop", "CoS plans the bike drop-off for 9 AM.", lean = true, reason = "The shop closes early on Thursday"))
                    .put(opt("2", "You start with the library", "CoS plans the library return for 9 AM.")),
                group = "cos", groupTitle = "CoS asked in chat"))
            .put(item("t1", "reminder", "📚", "Reading List", "You renew the library card today.", "due today",
                JSONArray().put(opt("a", "Done", "Marks the to-do done.", work = false)),
                group = "todo", groupTitle = "Due today", composer = false))
            .put(item("g1", "question", "🌱", "Garden Watering", "You confirm the new drip schedule.", "3 h ago",
                JSONArray().put(opt("a", "You keep 6 AM", "The timer stays at 6 AM daily.").put("default", true))
                    .put(opt("b", "You move it to 8 PM", "The worker moves the timer to 8 PM daily.")),
                group = "defaulted", groupTitle = "Went with default: change?", later = false,
                note = "The worker went on with its default (a) after 2 hours. You can still change it."))
        val steps = JSONArray()
            .put(item("s1", "followup", "🛠️", "Bike Repair", "You drop the bike at the shop before Thursday noon.", "2 h ago",
                body = "The shop opens at 9 AM. Bring the spare tube from the garage shelf.",
                actions = JSONArray().put(action("done", "Done", "Closes the step.", "filled"))
                    .put(action("snooze", "Snooze 3 hours", "Brings it back in 3 hours.", "outlined"))
                    .put(action("do_it", "Do it for me", "A worker books a pickup instead.", "text")),
                composer = false))
        val done = JSONArray()
            .put(item("d1", "report", "📚", "Reading List", "Three saved articles are summarised, one page each.", "1 h ago",
                section = "done_for_you", title = "Summaries ready",
                body = "**Done.** Three summaries saved.\n\n- Soil health basics\n- A short history of rail timetables\n- Packing light for a weekend",
                links = JSONArray().put(JSONObject().put("label", "Note: Summaries").put("url", "https://example.com/summaries"))
                    .put(JSONObject().put("label", "Reading list").put("url", "https://example.com/reading")),
                actions = JSONArray().put(action("mark_read", "Mark read", "Moves it out of Done for you.", "outlined")),
                composer = false))
        val dismissed = JSONArray()
            .put(item("x1", "question", "🧳", "Trip Planning", "You choose a window or aisle seat for the return train.", "1 day ago",
                JSONArray().put(opt("a", "You take window seats", "The worker asks for windows when it books.", lean = true, reason = "Better views on the coast"))
                    .put(opt("b", "You take aisle seats", "The worker asks for aisles when it books.")))
                .put("dismissed_at", java.time.Instant.now().minusSeconds(3600).toString()))
        return JSONObject().put("version", "p1").put("protocol", 8)
            .put("asks", asks).put("steps", steps).put("done", done).put("dismissed", dismissed)
            .put("counts", JSONObject().put("needs_you", 6).put("done_for_you", 1).put("dismissed", 1))
            .put("later", JSONArray()
                .put(item("s2", "followup", "📚", "Reading List", "You return the two library books by Saturday.", "1 day ago"))
                .put(item("s3", "followup", "🌱", "Garden Watering", "You check the drip timer battery.", "2 days ago")))
            .put("later_line", "2 steps for later, on your to-do list")
            .put("answers", JSONArray().put(JSONObject().put("id", "j0").put("key", "x0").put("state", "sent").put("client_id", "")
                .put("text", "Delivered to Trip Planning: a · 9:40 AM train.").put("workstream_name", "Trip Planning").put("label", "a")))
            .put("folded", "4 older than 3 days, 2 already settled by a later answer or task").put("sent", JSONArray())
    }

    private fun turn(role: String, text: String, min: Int) = JSONObject().put("role", role).put("text", text)
        .put("id", "t$min$role").put("at", java.time.Instant.now().minusSeconds(min * 60L).toString())

    private fun cos() = JSONObject().put("version", "c1")
        .put("status", JSONObject().put("state", "working").put("label", "working").put("activity", "thinking").put("typing", "1"))
        .put("turns", JSONArray()
            .put(turn("user", "What is still open for the trip?", 14))
            .put(turn("activity", "Ran 3 commands · Read 4 files", 13))
            .put(turn("assistant", "Two things:\n\n1. **Train**: waiting on your pick in the Inbox.\n2. **Hotel**: booked, receipt in the trip folder.", 13))
            .put(turn("report", "🧳 Trip Planning: fares checked, two trains held until 6 PM.", 9))
            .put(turn("activity", "Ran 1 command · Edited 1 file", 4))
            .put(turn("inbox", "From Inbox · Trip Planning: You book the 9:40 AM", 4)
                .put("images", JSONArray().put("20261210-091000-00000002")))
            .put(turn("user", "Thanks. Start a worker to compare luggage options under 40 L.", 3))
            .put(turn("user", "This is the view from the trail head. Which bag fits the day pack rules?", 2)
                .put("images", JSONArray().put("20261210-091000-00000001")))
            .put(turn("assistant", "Started **Trip Planning** with the luggage comparison. It reports back here.", 2)))
        .put("has_older", true)
        .put("outbox", JSONArray())

    private fun older(prefix: String) = JSONObject().put("has_older", false).put("turns", JSONArray()
        .put(turn("user", "Morning. What is on the list today?", 90).put("id", "${prefix}o1"))
        .put(turn("assistant", "Three things:\n\n- Train fares for Saturday\n- Garden watering\n- The library books", 89).put("id", "${prefix}o2")))

    private fun session() = JSONObject().put("version", "s1").put("title", "🧳 Trip Planning").put("can_send", true)
        .put("status", JSONObject().put("state", "working").put("label", "working").put("activity", "responding").put("typing", "1"))
        .put("has_older", true)
        .put("turns", JSONArray()
            .put(turn("user", "Compare luggage options under 40 L for a two-night trip.", 12))
            .put(turn("activity", "Ran 4 commands · Read 6 files", 11))
            .put(turn("assistant", "Comparing five bags. So far:\n\n1. **Daypack 35**: 1.1 kg, fits under the seat\n2. **Roller 38**: 2.4 kg, overhead only", 6))
            .put(turn("activity", "Ran 2 commands · Edited 1 file", 3)))

    private fun worker(emoji: String, name: String, state: String, label: String, activity: String, summary: String, age: String, cos: Boolean = false) =
        JSONObject().put("ref", "w-$name").put("emoji", emoji).put("name", name).put("state", state).put("state_label", label)
            .put("activity", activity).put("summary", summary).put("age", age).put("is_cos", cos).put("blocked_reason", "")

    private fun workers() = JSONObject().put("version", "w1").put("launches", JSONArray())
        .put("workers", JSONArray()
            .put(worker("🧭", "CoS", "idle", "Idle", "", "Planning and routing", "6 h", cos = true))
            .put(worker("🧳", "Trip Planning", "working", "Running", "Comparing luggage under 40 L", "Luggage options for Saturday", "3 min"))
            .put(worker("🌱", "Garden Watering", "blocked", "Waiting on you", "", "Tonight's watering, rain in the forecast", "35 min"))
            .put(worker("📚", "Reading List", "idle", "Idle", "", "Summaries of three saved articles", "1 h")))
}
