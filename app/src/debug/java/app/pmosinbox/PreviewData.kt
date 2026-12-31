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
        if (BuildConfig.SB_SANDBOX) {   // the Tab test harness: the real app against a sandboxed laptop, no lock
            prefs.lockEnabled = java.io.File(context.filesDir, "lock-on").isFile   // to test what waits behind the lock
            return
        }
        prefs.host = "laptop.example-tailnet.ts.net"
        prefs.paired = true
        prefs.inboxCookie = "preview"
        prefs.lockEnabled = false
        prefs.lastOkAt = System.currentTimeMillis()
        prefs.todayPage = !java.io.File(context.filesDir, "old-tabs").isFile   // pictures of the older screens
        val app = context.applicationContext
        appContext = app
        if (try { java.io.File(app.filesDir, "today-variant").readText().trim() == "unsent" } catch (e: Exception) { false }) BriefingPreview.unsent(app)
        Api.preview = object : Api.Preview {
            override fun get(path: String): JSONObject = when {
                path.startsWith("/api/nudges") -> NudgesPreview.get(app, path)   // 1.9.0 Nudges tab
                path.startsWith("/api/today/message") || path.startsWith(DraftLogic.LIST) ||
                    path.startsWith("/api/today/sen") -> MailPreview.get(path, app)   // 2.0.0 mail and drafts
                path.startsWith(BriefingLogic.PAGE) -> BriefingPreview.get(path)   // build 40: the briefing's own page
                path.startsWith("/api/today") -> TodayPreview.get(app, path)     // 2.0.0 Today page, after the mail routes
                path.startsWith("/api/inbox") -> inbox()
                path.startsWith("/api/cos/older") -> older("c")
                path.startsWith("/api/cos") -> cos().put("mode", previewCosMode()).apply {
                    // files/today-variant "dialog": CoS waits on a permission dialog at the laptop
                    if (try { java.io.File(app.filesDir, "today-variant").readText().trim() == "dialog" } catch (e: Exception) { false })
                        put("dialog", JSONObject().put("id", "dlg-preview").put("question", "Allow the worker to read the shed folder?").put("cursor", 0)
                            .put("options", JSONArray().put("Yes").put("Yes, and don't ask again").put("No"))
                            .put("phone_ok", JSONArray().put(true).put(false).put(true)))
                }
                path.startsWith("/api/modes") -> previewModes()
                path.startsWith("/api/session/older") -> older("s")
                path.startsWith("/api/session") -> session()
                path.startsWith("/api/workers/report") -> workerReport()
                path.startsWith("/api/notes/comment") -> JSONObject().put("to", "worker").put("name", "🧳 Trip Planning")
                    .put("label", "Goes to 🧳 Trip Planning that wrote it, still running.")
                path.startsWith("/api/workers") -> workers()
                path.startsWith("/api/workstreams") -> JSONObject().put("workstreams", JSONArray()
                    .put(ws("trip-planning", "🧳", "Trip Planning")).put(ws("garden", "🌱", "Garden Watering").put("mode", "fast"))
                    .put(ws("reading-list", "📚", "Reading List")).put(ws("bike-repair", "🛠️", "Bike Repair")))
                path.startsWith("/api/files/share") -> JSONObject().put("kind", "note").put("title", "Luggage options")
                    .put("text", "# Luggage options\n\nDaypack 35 fits under the seat.")
                path.startsWith("/api/files") -> files(path)
                path.startsWith("/api/resolve") -> JSONObject().put("kind", "note").put("name", "2026-12-10-luggage-options.md")
                    .put("url", "/view?ref=workstreams%2Ftrip-planning%2F2026-12-10-luggage-options.md")
                path.startsWith("/api/worker?") -> JSONObject().put("status", "Running for 12 min")
                    .put("report", "**Done.** Booked the 9:40 AM train and saved the receipt in the trip folder.\n\n- Seats 14A and 14B\n- Refundable until Friday")
                    .put("messages", JSONArray().put(JSONObject().put("text", "Checking fares for Saturday morning.")))
                else -> JSONObject()
            }

            override fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
                Thread.sleep(250)
                return when {
                    path.startsWith("/api/nudges/") -> NudgesPreview.post(app, path, body)
                    path == DraftLogic.POST -> MailPreview.post(body)
                    path.startsWith("/api/today/send") -> MailPreview.send(app, path, body)
                    path == "/api/cos/send" -> 200 to JSONObject().put("state", "accepted").put("id", "p" + System.nanoTime())
                    path.startsWith("/api/today/") && BriefingPreview.owns(body) -> BriefingPreview.post(path, body)
                    path.startsWith("/api/today/") -> TodayPreview.post(app, path, body)
                    path.startsWith("/api/inbox/") && TodayPreview.owns(body) -> TodayPreview.answered(app, path, body)
                    path == "/api/inbox/swipe" -> 200 to JSONObject().put("state", body.optString("action"))
                    path.startsWith("/api/inbox/") -> 202 to JSONObject().put("state", "accepted").put("id", "j1")
                    path == "/api/session/send" -> 202 to JSONObject().put("state", "accepted").put("id", "s1")
                    path == "/api/workers/new" && body.has("run_at") -> 202 to JSONObject().put("state", "scheduled").put("id", "ws-00000000a9")
                        .put("text", "Scheduled. It starts within 30 minutes of the time you picked.")
                    path == "/api/workers/new" -> 202 to JSONObject().put("state", "accepted").put("id", "l1")
                    path == "/api/workers/scheduled/cancel" -> 200 to JSONObject().put("ok", true).put("state", "cancelled")
                        .put("text", "Cancelled. It won't start.").also { cancelledPreview.add(body.optString("id")) }
                    path == "/api/notes/comment" -> 202 to JSONObject().put("state", "accepted").put("id", "c1")
                    path == "/api/modes" -> {
                        if (body.optString("scope") == "cos") {
                            if (body.optBoolean("now", true)) { previewCos = body.optString("mode"); previewSwitching = true; previewNext = "" }
                            else previewNext = body.optString("mode")
                        }
                        200 to JSONObject().put("state", "ok").put("modes", previewModes())
                            .put("text", if (body.optBoolean("now", true)) "CoS switches to ${body.optString("mode").replaceFirstChar { it.uppercase() }} once it is idle."
                                         else "CoS starts on ${body.optString("mode").replaceFirstChar { it.uppercase() }} next time.")
                    }
                    path == "/api/workers/dismiss" -> 200 to JSONObject().put("ok", true).also { dismissPreview(body) }
                    path == "/api/wmux/scroll" -> 200 to JSONObject().put("ok", true).put("state", "sent").put("text", "Page Up")
                    path == "/api/wmux/key" || path == "/api/wmux/send" -> 200 to JSONObject().put("ok", true).put("state", "sent")
                    path == "/api/upload" -> 200 to JSONObject().put("state", "stored").put("id", "20261210-091500-0000000" + (System.nanoTime() % 10))
                    // Dictation (1.8.3 screenshots): the laptop's model is warm, and a transcription takes 6 seconds.
                    path == "/api/dictate/warm" -> 200 to JSONObject().put("state", "ok")
                    path == "/api/dictate" -> { Thread.sleep(6000); 200 to JSONObject().put("state", "ok").put("text", "Keep it dimmed for now.") }
                    else -> 404 to JSONObject()
                }
            }

            override fun header(path: String, name: String): String? =
                if (name == ViewerPage.KIND && path.startsWith("/view?")) "markdown" else null

            override fun bytes(path: String): Pair<String, ByteArray>? = when {
                path.startsWith("/api/upload/") -> "image/jpeg" to sampleImage(path.contains("thumb"))
                path.startsWith("/view.css") -> "text/css; charset=utf-8" to VIEW_CSS.toByteArray()
                path.startsWith("/view?") -> "text/html; charset=utf-8" to NOTE_PAGE.toByteArray()
                path.startsWith("/file?") -> "image/jpeg" to sampleImage(false, path.substringAfter("logo-", "a").take(1))
                else -> null
            }
        }
    }

    /** An invented picture for attached-image previews: a sky, a hill and a sun. */
    private fun sampleImage(thumb: Boolean, which: String = "a"): ByteArray {
        val w = if (thumb) 240 else 1200
        val h = if (thumb) 180 else 900
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        when (which) {
            "b" -> {   // a low sun behind trees
                c.drawColor(0xFFF3B27A.toInt())
                p.color = 0xFFFCE3A1.toInt(); c.drawCircle(w * 0.5f, h * 0.52f, h * 0.27f, p)
                p.color = 0xFF7A4B3A.toInt(); c.drawOval(-w * 0.1f, h * 0.68f, w * 1.1f, h * 1.6f, p)
                p.color = 0xFF3F2A2B.toInt()
                for (x in listOf(0.12f, 0.24f, 0.78f, 0.9f)) {
                    c.drawRect(w * x - w * 0.008f, h * 0.5f, w * x + w * 0.008f, h * 0.8f, p)
                    c.drawOval(w * x - w * 0.055f, h * 0.24f, w * x + w * 0.055f, h * 0.64f, p)
                }
            }
            "c" -> {   // shade under one big tree
                c.drawColor(0xFF6E9C93.toInt())
                p.color = 0xFF35605A.toInt(); c.drawOval(-w * 0.3f, h * 0.62f, w * 1.2f, h * 1.7f, p)
                p.color = 0xFF1F3D3A.toInt(); c.drawRect(w * 0.6f, h * 0.4f, w * 0.65f, h * 0.85f, p)
                c.drawCircle(w * 0.52f, h * 0.36f, h * 0.24f, p); c.drawCircle(w * 0.72f, h * 0.34f, h * 0.27f, p)
                c.drawCircle(w * 0.62f, h * 0.2f, h * 0.22f, p)
            }
            else -> {
                c.drawColor(0xFF9FD3F0.toInt())
                p.color = 0xFFF5C542.toInt(); c.drawCircle(w * 0.75f, h * 0.3f, h * 0.12f, p)
                p.color = 0xFF4E8A5B.toInt(); c.drawOval(-w * 0.2f, h * 0.55f, w * 0.9f, h * 1.5f, p)
                p.color = 0xFF2F6B4F.toInt(); c.drawOval(w * 0.4f, h * 0.65f, w * 1.3f, h * 1.6f, p)
            }
        }
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun fileItem(ref: String, title: String, kind: String, emoji: String, ws: String, modified: String) =
        JSONObject().put("ref", ref).put("title", title).put("name", ref.substringAfterLast('/')).put("kind", kind)
            .put("emoji", emoji).put("workstream_name", ws).put("modified", modified)

    /** The Files view (1.5.4): invented notes only. */
    private fun files(path: String): JSONObject {
        val luggage = fileItem("workstreams/trip-planning/2026-12-10-luggage-options.md", "Luggage options under 40 L", "note", "🧳", "Trip Planning", "2026-12-10T17:40:00Z")
        val photos = fileItem("workstreams/trip-planning/assets/compare/2026-12-10-bag-photos.html", "Bag photos side by side", "compare", "🧳", "Trip Planning", "2026-12-10T17:20:00Z")
        val garden = fileItem("workstreams/garden/2026-12-10-watering-plan.md", "Watering plan for the rainy week", "note", "🌱", "Garden Watering", "2026-12-10T15:05:00Z")
        val review = fileItem("outputs/reviews/2026-12-10-weekly-review.md", "Weekly review", "note", "", "", "2026-12-10T14:00:00Z")
        if (path.contains("q=")) return JSONObject().put("results", JSONArray().put(luggage).put(photos)).put("total", 2)
        val trains = fileItem("workstreams/trip-planning/2026-12-09-train-fares.md", "Train fares for Saturday", "note", "🧳", "Trip Planning", "2026-12-09T22:10:00Z")
        val ctx = fileItem("workstreams/trip-planning/CONTEXT.md", "Trip Planning", "note", "🧳", "Trip Planning", "2026-12-10T17:41:00Z")
        val books = fileItem("workstreams/reading-list/2026-12-08-three-articles.md", "Three saved articles", "note", "📚", "Reading List", "2026-12-08T19:00:00Z")
        return JSONObject().put("today", JSONArray().put(luggage).put(photos).put(garden).put(review))
            .put("workstreams", JSONArray()
                .put(JSONObject().put("name", "Trip Planning").put("emoji", "🧳").put("notes", JSONArray().put(luggage).put(trains).put(ctx)))
                .put(JSONObject().put("name", "Garden Watering").put("emoji", "🌱").put("notes", JSONArray().put(garden)))
                .put(JSONObject().put("name", "Reading List").put("emoji", "📚").put("notes", JSONArray().put(books))))
    }

    private const val VIEW_CSS = ":root{--bg:#f6f5f2;--card:#fff;--ink:#1c1b19;--muted:#6b6862;--line:#e4e1db;--accent:#1f5f8b;" +
        "font-family:system-ui,sans-serif}@media (prefers-color-scheme:dark){:root{--bg:#161514;--card:#201f1d;--ink:#eeebe6;" +
        "--muted:#a39f97;--line:#34322e;--accent:#7fb7de}}body{margin:0;background:var(--bg);color:var(--ink);font-size:17px;" +
        "line-height:1.5}main{max-width:760px;margin:0 auto;padding:14px 16px 48px}a{color:var(--accent)}h1{font-size:22px}" +
        "h2{font-size:19px}.path{color:var(--muted);font-size:13px}.tablewrap{overflow-x:auto}table{border-collapse:collapse;" +
        "font-size:15px}td,th{border:1px solid var(--line);padding:6px 8px}th{background:var(--card)}img{max-width:100%;border-radius:8px}"

    private const val NOTE_PAGE = "<!doctype html><html><head><meta charset=utf-8><meta name=viewport " +
        "content='width=device-width,initial-scale=1'><link rel=stylesheet href='/view.css'></head><body><main>" +
        "<p class=path>workstreams/trip-planning/2026-12-10-luggage-options.md</p><h1>Luggage options under 40 L</h1>" +
        "<p>Five bags compared for a two-night trip. <b>Daypack 35</b> fits the under-seat rule and the day pack limit.</p>" +
        "<h2>Shortlist</h2><div class=tablewrap><table><thead><tr><th>Bag</th><th>Weight</th><th>Fits</th></tr></thead><tbody>" +
        "<tr><td>Daypack 35</td><td>1.1 kg</td><td>Under the seat</td></tr><tr><td>Roller 38</td><td>2.4 kg</td><td>Overhead only</td></tr>" +
        "<tr><td>Duffel 40</td><td>0.9 kg</td><td>Overhead only</td></tr></tbody></table></div>" +
        "<h2>Next</h2><ul><li>Order the Daypack 35 by Friday.</li><li>See <a href='/view?ref=workstreams%2Ftrip-planning%2F2026-12-09-train-fares.md'>train fares</a>.</li></ul>" +
        "<img src='/file?ref=workstreams%2Ftrip-planning%2Fassets%2Fbag.jpg' alt='Bag'></main></body></html>"

    private fun ws(slug: String, emoji: String, name: String) = JSONObject().put("slug", slug).put("emoji", emoji).put("name", name)

    /** 1.9.1 (rt-420b8c5554fa): two invented report cards, each before (no brief) and after (the laptop's brief),
     *  and a CoS turn with a <details> fold, from assets/card-brief-preview.json (built by the laptop's card_brief). */
    private var appContext: Context? = null
    /** 1.9.1 (rt-f60e87695a0f): invented Done cards in three shapes from assets/done-groups-preview.json (built by the
     *  laptop's inbox_done_groups): "before" (one Done list), "old_app" (upkeep folded into one card, as 1.9.0 gets it
     *  after the laptop change) and "after" (groups=1, with Read). files/done-variant picks one; without it, the
     *  preview keeps its own sample Done cards. */
    private fun doneVariant(): JSONObject? = try {
        val name = java.io.File(appContext!!.filesDir, "done-variant").readText().trim()
        JSONObject(appContext!!.assets.open("done-groups-preview.json").bufferedReader().readText()).optJSONObject(name)
    } catch (e: Exception) { null }

    private val briefPreview: JSONObject by lazy {
        try { JSONObject(appContext!!.assets.open("card-brief-preview.json").bufferedReader().readText()) }
        catch (e: Exception) { JSONObject() }
    }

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

    private val todoGroups = mapOf("now" to "Overdue or P0", "today" to "Today", "week" to "This week", "later" to "Later",
        "undated" to "No date")

    private fun todo(key: String, emoji: String, name: String, title: String, age: String, group: String,
                     overdue: Boolean = false, body: String = "") =
        item("t:$key", "todo", emoji, name, title, age, body = body.ifBlank { "**${age.substringAfter(" · ")}** · ${age.substringBefore(" · ")}" },
            actions = JSONArray().put(action("done", "Done", "Marks the to-do done on your PM OS to-do list.", "outlined")),
            section = "todo", title = title, composer = false, group = group, groupTitle = todoGroups[group] ?: "",
            later = false).put("swipe", JSONObject().put("dismiss", false).put("later", false)).put("overdue", overdue)

    /** 1.9.2 (rt-ae8edcee21a6): the Inbox as five tabs, invented, from assets/inbox-tabs-preview.json (shaped by the
     *  laptop's inbox_overview and inbox_tabs). A files/tabs-variant file turns it on. */
    private fun tabsVariant(): JSONObject? = try {
        // 1.9.4: files/tabs3-variant shows the three tabs, made by the laptop's inbox_tabs.tabs3 from the same sample.
        if (java.io.File(appContext!!.filesDir, "tabs3-variant").isFile)
            JSONObject(appContext!!.assets.open("inbox-tabs3-preview.json").bufferedReader().readText())
        else if (!java.io.File(appContext!!.filesDir, "tabs-variant").isFile) null
        else JSONObject(appContext!!.assets.open("inbox-tabs-preview.json").bufferedReader().readText())
    } catch (e: Exception) { null }

    private fun inbox(): JSONObject {
        tabsVariant()?.let { return it }
        val asks = JSONArray()
            .put(item("a1", "question", "🧳", "Trip Planning", "You pick the Saturday train. Both have two seats together.", "8 min ago",
                JSONArray().put(opt("a", "You book the 9:40 AM", "The worker books the 9:40 AM train, arriving 12:05 PM. It is **12% cheaper** and leaves time for lunch.",
                        lean = true, reason = "Cheapest fare, and the only one with a lunch stop"))
                    .put(opt("b", "You book the 11:10 AM", "The worker books the 11:10 AM train, arriving 1:30 PM. You get a slower morning but miss the lunch booking."))
                    .put(opt("c", "You wait", "Nothing is booked yet. The worker checks again tomorrow at 9 AM, and the held seats may go. If both trains sell out, it looks at the Sunday morning trains and the coach, sends you the two best by price and arrival time, and holds nothing until you answer.", work = false)),
                body = "Fares checked this morning:\n\n1. **9:40 AM**: arrives 12:05 PM, two seats in coach 4\n2. **11:10 AM**: arrives 1:30 PM, two seats in coach 2\n\n- Both are refundable until Friday\n- Held until `6 PM` today"))
            // 1.8.3 (rt-7b29b5cd6c1b): a long worker question, as protocol 15 sends it: the question as the body, the
            // background apart as `details` (folded), long option labels that wrap in the reply box's quick picks.
            .put(item("a3", "question", "🔌", "Shed Heater", "How the shed heater stays on overnight with its display dark", "20 min ago",
                JSONArray().put(opt("a", "Dark by its own timer", "Keep the heater's 30 s display timer and find what keeps sending the off signal; no restart, but it can still switch off overnight."))
                    .put(opt("b", "Display on, dimmed", "Leave the display on at its lowest brightness; it stayed on all of last night, and the panel glows faintly.").put("default", true))
                    .put(opt("c", "Standby mode off for good", "One setting change and one restart you watch from the phone; the heater has no other standby, so the display only goes dark.",
                        lean = true, reason = "It is the only option that removes the cause rather than one trigger.")),
                body = "How should the heater stay on overnight with its display dark?")
                .put("details", "Why it switched off: it was not the display timer. At 10:12 PM, 5 minutes after you left the shed, something sent an **off** signal (the heater logged it twice, the same as last week). On this model that starts deep standby, which the power hold does not stop, and the Wi-Fi drops 13 s later.\n\n" +
                    "- The short wakes every few hours are the heater checking in, then going back to standby.\n- The 10 and 15 minute wake timers never woke it.\n\nConfidence: high on how, unknown on what sent the signal."))
            .put(item("a2", "question", "🌱", "Garden Watering", "You decide on tonight's watering. Rain is forecast after midnight.", "35 min ago",
                JSONArray().put(opt("a", "You water tonight", "The timer runs the back beds for 15 minutes at 8 PM."))
                    .put(opt("b", "You skip tonight", "The worker skips tonight and checks the rain gauge at 7 AM.", lean = true,
                        reason = "The forecast gives a 70% chance of 10 mm")),
                body = "> The back beds were last watered two days ago."))
            .put(item("t1", "reminder", "⏰", "Reminder", "You renew the library card today. The reminder went out at 4 PM.", "5 min ago",
                JSONArray().put(opt("a", "Done", "Marks the to-do done.", work = false))
                    .put(opt("b", "Snooze 1 hour", "Reminds you again in an hour.", work = false)),
                composer = false))
        briefPreview.optJSONArray("items")?.let { extra ->
            val all = JSONArray()
            for (i in 0 until extra.length()) all.put(extra.getJSONObject(i))
            for (i in 0 until asks.length()) all.put(asks.get(i))
            asks.let { while (it.length() > 0) it.remove(0) }
            for (i in 0 until all.length()) asks.put(all.get(i))
        }
        // 1.5 (rt-13c48172fe6d): Needs you holds only live asks. Worker callbacks and questions that went with their
        // default are in Done for you; follow-up steps, due to-dos and CoS chat asks are counted in the folded line.
        val steps = JSONArray()
        val done = JSONArray()
            .put(item("d1", "report", "📚", "Reading List", "Three saved articles are summarised, one page each.", "1 h ago",
                section = "done_for_you", title = "Summaries ready",
                body = "**Done.** Three summaries saved.\n\n- Soil health basics\n- A short history of rail timetables\n- Packing light for a weekend",
                links = JSONArray().put(JSONObject().put("label", "Note: Summaries").put("url", "https://example.com/summaries"))
                    .put(JSONObject().put("label", "Reading list").put("url", "https://example.com/reading")),
                actions = JSONArray().put(action("mark_read", "Mark read", "Moves it out of Done for you.", "outlined")),
                composer = false))
            .put(item("d2", "report", "🛠️", "Bike Repair", "The shop can take the bike Thursday. Your step: drop it off before noon.", "2 h ago",
                section = "done_for_you", title = "Bike shop booked",
                body = "**Done.** Thursday slot held. The shop opens at 9 AM.",
                actions = JSONArray().put(action("mark_read", "Mark read", "Moves it out of Done for you.", "outlined")),
                composer = false))
            .put(item("g1", "question", "🌱", "Garden Watering", "You confirm the new drip schedule.", "3 h ago",
                JSONArray().put(opt("a", "You keep 6 AM", "The timer stays at 6 AM daily.").put("default", true))
                    .put(opt("b", "You move it to 8 PM", "The worker moves the timer to 8 PM daily.")),
                group = "defaulted", groupTitle = "Went with default", later = false,
                note = "The worker went on with its default (a) after 2 hours. You can still change it."))
        val dismissed = JSONArray()
            .put(item("x1", "question", "🧳", "Trip Planning", "You choose a window or aisle seat for the return train.", "1 day ago",
                JSONArray().put(opt("a", "You take window seats", "The worker asks for windows when it books.", lean = true, reason = "Better views on the coast"))
                    .put(opt("b", "You take aisle seats", "The worker asks for aisles when it books.")))
                .put("dismissed_at", java.time.Instant.now().minusSeconds(3600).toString()))
        // 1.5.6 (rt-6fba775f0425): the owner's own to-dos, in the laptop's order and groups.
        val todos = JSONArray()
            .put(todo("o1", "🌱", "Garden Watering", "Turn the back tap off before the frost", "P1 · Overdue · Wed Dec 9", "now", true))
            .put(todo("o2", "📦", "Moving House", "Sign for the storage unit key", "P0 · Due Mon Dec 14", "now"))
            .put(todo("o3", "🧳", "Trip Planning", "Book the ferry to the island for Saturday, back Monday", "P1 · Due today", "today",
                body = "**Due today** · P1\n\nWorkstream: Trip Planning\n\nNo booking found yet. The cabin check-in is Saturday, 3 PM."))
            .put(todo("o4", "🛠️", "Bike Repair", "Drop the bike at the shop before noon", "P2 · Due today", "today"))
            .put(todo("o5", "🧳", "Trip Planning", "Send the cabin the arrival time", "P1 · Due Thu Dec 17", "week"))
            .put(todo("o6", "📚", "Reading List", "Return the two library books", "P2 · Due Thu Dec 31", "later"))
            .put(todo("o7", "☑️", "To-do", "Photograph the house for insurance", "P3 · No date", "undated"))
        val variant = doneVariant()
        val shownDone = variant?.optJSONArray("done") ?: done
        val shownDismissed = if (variant != null) JSONArray() else dismissed
        // "home" (the Inbox in four sections) brings its own to-dos and the laptop's overview; "home_old" puts the
        // laptop's glance card first in Needs you, as an app up to 1.9.0 gets it.
        val shownTodos = variant?.optJSONArray("todos") ?: todos
        val shownAsks = variant?.optJSONArray("asks_first")?.let { first ->
            JSONArray().apply { for (i in 0 until first.length()) put(first.get(i)); for (i in 0 until asks.length()) put(asks.get(i)) }
        } ?: asks
        return JSONObject().put("version", "p1-${variant?.toString()?.hashCode() ?: 0}").put("protocol", 10)   // a new variant re-renders
            .put("asks", shownAsks).put("steps", steps).put("done", shownDone).put("dismissed", shownDismissed).put("todos", shownTodos)
            .apply { variant?.optJSONArray("read")?.let { put("read", it) } }
            .apply { variant?.optJSONObject("overview")?.let { put("overview", it) } }
            .put("counts", JSONObject().put("needs_you", 4).put("done_for_you", shownDone.length())
                .put("dismissed", shownDismissed.length()).put("todo", 7))
            .put("later", JSONArray()).put("later_line", "")
            .put("answers", JSONArray().put(JSONObject().put("id", "j0").put("key", "x0").put("state", "sent").put("client_id", "")
                .put("text", "Delivered to Trip Planning: a · 9:40 AM train.").put("workstream_name", "Trip Planning").put("label", "a")))
            .put("folded", "2 follow-up steps on your to-do list, 1 CoS chat ask in the CoS tab, 4 older than 3 days, 2 already settled by a later answer or task").put("sent", JSONArray())
    }

    private fun turn(role: String, text: String, min: Int) = JSONObject().put("role", role).put("text", text)
        .put("id", "t$min$role").put("at", java.time.Instant.now().minusSeconds(min * 60L).toString())

    // Named modes (1.9.x, rt-9f6ebaaf85f8): the laptop's six modes, two greyed, invented picks.
    private var previewCos = "smart"
    private var previewSwitching = false
    private var previewNext = ""

    private fun previewCosMode() = JSONObject().put("mode", previewCos).put("label", previewCos.replaceFirstChar { it.uppercase() })
        .put("switching", previewSwitching).put("next", previewNext).put("next_label", previewNext.replaceFirstChar { it.uppercase() })

    private fun previewMode(name: String, label: String, blurb: String, harness: String, model: String, effort: String,
                            offered: Boolean, reason: String = "") = JSONObject().put("name", name).put("label", label)
        .put("blurb", blurb).put("harness", harness).put("model", model).put("effort", effort).put("offered", offered).put("reason", reason)

    private fun previewModes() = JSONObject().put("default", "smart").put("workers_too", true)
        .put("cos", previewCosMode().put("model", if (previewCos == "smart") "opus-old" else ""))   // Smart's row stays on
        .put("modes", JSONArray()
            .put(previewMode("smart", "Smart", "Opus at high effort. What every PM OS session ran on before modes.", "claude", "opus", "high", true))
            .put(previewMode("deep", "Deep", "Fable at extra-high effort for the hardest problems.", "claude", "fable", "xhigh", true))
            .put(previewMode("fast", "Fast", "Sonnet at medium effort for routine work.", "claude", "sonnet", "medium", true))
            .put(previewMode("rush", "Rush", "Haiku at low effort for lookups and small edits.", "claude", "haiku", "low", true))
            .put(previewMode("gpt", "GPT", "GPT through Codex.", "codex", "gpt", "high", false, "Guards not proven under Codex yet."))
            .put(previewMode("gemini", "Gemini", "Gemini through Antigravity.", "agy", "gemini", "high", false, "Guards not proven under Antigravity yet.")))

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
            .put(turn("assistant", "Started **Trip Planning** with the luggage comparison. It reports back here.\n\nPat sent the shed measurements. · [Open the email](/view?ref=pm-os%3Acard%3Amail%3A1a2b3c4d5e6f7081)", 2))
            .put(turn("report", "🧳 Trip Planning: luggage compared, Daypack 35 recommended.\nNote: workstreams/trip-planning/2026-12-10-luggage-options.md\nPhotos: `2026-12-10-bag-photos.html`", 1))
            .put(turn("assistant", briefPreview.optString("cos_turn").ifBlank { "No preview turn." }, 0))
            // Tables (2.0.0): two columns, three, and one too wide for the page.
            .put(turn("assistant", "Both trains are held until 6 PM.\n\n| Train | What to know |\n|---|---|\n" +
                "| **9:10 AM** | Direct, 2 h 40. Seats by the window are still open |\n| 9:40 AM | One change at Port Alder, and it's cheaper |\n\n" +
                "My pick is the 9:10.", 0).put("id", "ttwo"))
            .put(turn("assistant", "| Bag | Weight | Fits under the seat |\n|---|--:|:-:|\n| Daypack 35 | 1.1 kg | Yes |\n" +
                "| Roller 38 | 2.4 kg | No, overhead only |\n| [Duffel 40](https://example.test/duffel) | 0.9 kg | Yes, if it isn't full |", 0).put("id", "tthree"))
            .put(turn("report", "🧳 Trip Planning: five days compared.\n\n| Day | Morning | Afternoon | Evening | Weather | Cost |\n" +
                "|---|---|---|---|---|--:|\n| Friday | Old town walk | Tile museum | Dinner with Ana Ribeiro | Clear | 64 |\n" +
                "| Saturday | Garden and the river ferry | Free | Concert at eight | Rain after four | 112 |\n\nNothing is booked yet.", 0).put("id", "twide"))
            // A long report starts folded, with "Show the table" (2.0.0).
            .put(turn("report", "🧳 Trip Planning: hotels checked.\n\n| Hotel | Price |\n|---|--:|\n" +
                (1..8).joinToString("\n") { "| [Hotel $it](https://example.test/h$it) | ${60 + it * 7} |" } + "\n\nThe first three are near the station.", 0).put("id", "tlong")))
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

    private fun workers() = JSONObject().put("version", "w1-" + hiddenPreview.size + "-" + cancelledPreview.size).put("launches", JSONArray())
        .put("workers", JSONArray()
            .put(worker("🧭", "CoS", "idle", "Idle", "", "Planning and routing", "6 h", cos = true))
            .put(worker("🧳", "Trip Planning", "working", "Running", "Comparing luggage under 40 L", "Luggage options for Saturday", "3 min"))
            .put(worker("🌱", "Garden Watering", "blocked", "Waiting on you", "", "Tonight's watering, rain in the forecast", "35 min"))
            .put(worker("📚", "Reading List", "idle", "Idle", "", "Summaries of three saved articles", "1 h")))
        // 1.5.6 Workers segments (rt-7e620f9acdb4): invented rows, times relative to now so the labels read naturally.
        .put("cap", 3)
        .put("scheduled", scheduledPreview())
        .put("running", JSONArray()
            .put(run("rt-0000000000a1", "🧳", "Trip Planning", "Compare carry-on luggage under 40 L for Saturday's train", 18, 30, "working", "Running", "Reading a web page", "workspace:2"))
            .put(run("rt-0000000000a2", "🌱", "Garden Watering", "Decide tonight's watering with rain in the forecast", 35, 20, "blocked", "Waiting on you", "", "workspace:3"))
            .put(run("rt-0000000000a4", "📊", "PM OS Maintenance", "Tidy the list of saved notes", 12, 30, "working", "Running", "", ""))
            .put(run("rt-0000000000a5", "📊", "PM OS Maintenance", "Check the backup folder has room", 140, 30, "held", "Held", "", ""))
            .put(run("rt-0000000000a3", "🛠️", "Bike Repair", "Find a replacement chain that fits the 11-speed cassette", 95, 40, "working", "Running", "Running command", "")))
        .put("queue", JSONArray()
            .put(queued("rt-0000000000b1", 1, "📚", "Reading List", "Summarize the three saved articles on sleep", "Waiting for a free slot", 12))
            .put(queued("rt-0000000000b2", 2, "🧳", "Trip Planning", "Follow-up: book seats once the luggage is picked", "After 🧳 Trip Planning finishes", 25))
            .put(queued("rt-0000000000b3", 3, "🌱", "Garden Watering", "Order mulch for the front beds", "Waiting for a free slot", 55))
            .apply { for (n in 4..18) put(queued("rt-00000000b0${n + 10}", n, "📊", "PM OS Maintenance", "Tidy note set $n", "Waiting for a free slot", 60L + n)) })
        .put("finished", JSONArray()
            .put(done("rt-0000000000c1", "🧳", "Trip Planning", "done", "Done", "Book the 9:40 AM train to the coast",
                "Booked the 9:40 AM train and saved the receipt in the trip folder. Seats 14A and 14B are refundable until Friday.", 40, "workstreams/trip-planning/2026-12-10-train.md"))
            .put(done("rt-0000000000c2", "📚", "Reading List", "done", "Done", "Find the three articles on sleep I saved last week",
                "Found all three and filed them in the reading list. Two are paywalled, so only their abstracts are saved.", 180, ""))
            .put(done("rt-0000000000c3", "🛠️", "Bike Repair", "blocked", "Blocked", "Order a new rear derailleur",
                "Stopped before ordering: the shop needs your pick between two models. Both fit; one is 30 dollars cheaper.", 60 * 26, "workstreams/bike-repair/2026-12-09-derailleur.md"))
            .put(done("rt-0000000000c4", "🌱", "Garden Watering", "failed", "Failed", "Check the sprinkler timer",
                "The timer did not answer on the home network, so nothing changed.", 60 * 50, "")))

    private val hiddenPreview = HashSet<String>()
    private fun dismissPreview(body: JSONObject) {
        val id = body.optString("id")
        if (body.optString("action") == "undo") hiddenPreview.remove(id) else hiddenPreview.add(id)
    }

    private fun ago(minutes: Long) = java.time.Instant.now().minusSeconds(minutes * 60).truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString()

    private fun run(id: String, emoji: String, name: String, desc: String, ranMin: Long, typical: Int, state: String,
                    label: String, activity: String, ref: String) = JSONObject().put("id", id).put("emoji", emoji).put("name", name)
        .put("description", desc).put("started_at", ago(ranMin)).put("typical_min", typical).put("state", state)
        .put("state_label", label).put("activity", activity).put("ref", ref).put("dismissed", id in hiddenPreview)

    private fun queued(id: String, pos: Int, emoji: String, name: String, desc: String, why: String, startsIn: Long) =
        JSONObject().put("id", id).put("position", pos).put("emoji", emoji).put("name", name).put("description", desc)
            .put("why", why).put("queued_at", ago(20)).put("start_at", ago(-startsIn)).put("dismissed", id in hiddenPreview)

    /** Batch 2 (rt-8d9e79bee53a): invented Scheduled rows, times relative to now. */
    private val cancelledPreview = HashSet<String>()
    private fun scheduledPreview(): JSONArray {
        val rows = JSONArray()
        fun row(id: String, emoji: String, name: String, title: String, desc: String, inMin: Long, phone: Boolean, mode: String = "") {
            if (id in cancelledPreview) return
            rows.put(JSONObject().put("id", id).put("emoji", emoji).put("name", name).put("title", title)
                .put("description", desc).put("due_at", ago(-inMin)).put("state", "scheduled").put("mode", mode)
                .put("from_phone", phone).put("can_cancel", phone).put("tick_minutes", 30))
        }
        row("ws-00000000a1", "🌱", "Garden Watering", "Check the soil after the rain", "Check the soil after the rain and skip tonight's watering if it is still wet", 150, true, "fast")
        row("ws-00000000a2", "🛠️", "Bike Repair", "Re-check the chain wear in 30 days", "", 60 * 24 * 3, false)
        return rows
    }

    private fun done(id: String, emoji: String, name: String, status: String, label: String, desc: String, outcome: String,
                     agoMin: Long, note: String) = JSONObject().put("id", id).put("emoji", emoji).put("name", name)
        .put("status", status).put("status_label", label).put("description", desc).put("outcome", outcome)
        .put("finished_at", ago(agoMin)).put("note", note).put("ref", "").put("dismissed", id in hiddenPreview)

    private fun workerReport() = JSONObject().put("id", "rt-0000000000c1").put("emoji", "🧳").put("name", "Trip Planning")
        .put("status", "done").put("finished_at", ago(40)).put("description", "Book the 9:40 AM train to the coast")
        .put("report", "**Done.** Booked the 9:40 AM train and saved the receipt in the trip folder.\n\n- Seats 14A and 14B\n- Refundable until Friday\n\nReview note: workstreams/trip-planning/2026-12-10-train.md")
        .put("note", "workstreams/trip-planning/2026-12-10-train.md")
}
