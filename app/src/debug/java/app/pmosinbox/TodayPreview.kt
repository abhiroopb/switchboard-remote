package app.pmosinbox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Invented items for the Today page (debug builds only), in the shape today_api.py serves, so the page can be built and
 * checked without a laptop. Every name, shop and message is made up. It keeps state: an answer or Got it takes the item
 * away, and Undo brings it back.
 *
 * files/today-variant picks what the page shows: "calm" (nothing urgent), "clear" (nothing at all), "last" (one item
 * left), "offline" (no laptop), "refused" (an answer the laptop refused), "expired" (a yes that came too late), "bare"
 * (a message step with no buttons), "code" and "codeshut" (a sign-in code card while the laptop takes one, and after),
 * "newer" (another message came in on the first item, so it has a new key),
 * "many" (a dozen more in Later, for a count of two digits),
 * "look" (the page the 2.0.0 look is judged on: short titles, one long one, four buttons),
 * "forty" (build 40: errors, a step at the home computer, a messy long card), "nolater" (a laptop from before build 40),
 * "mail" (three filed emails, still to read) and "moved" (the same three once they are Handled).
 */
object TodayPreview {
    private val gone = HashSet<String>()
    private var version = 1

    private fun variant(app: Context): String =
        try { java.io.File(app.filesDir, "today-variant").readText().trim() } catch (e: Exception) { "" }

    @Synchronized fun get(app: Context, path: String): JSONObject {
        val v = variant(app)
        this.v = v
        if (v == "offline") throw java.net.ConnectException("preview: no laptop")
        if (path.startsWith("/api/today/item")) {
            val key = java.net.URLDecoder.decode(path.substringAfter("key=").substringBefore("&"), "UTF-8")
            val card = (if (v == "look") look() else all()).firstOrNull { it.optString("key") == key } ?: return JSONObject().put("ok", false).put("message", "That one is not on the list any more.")
            if (card.has("drafts")) Thread.sleep(if (v == "draftslow") 2500 else 700)      // the laptop checks the email first
            return JSONObject().put("ok", true).put("card", whole(card))
        }
        if (path.startsWith("/api/today/cards")) {
            Thread.sleep(300)
            val out = JSONObject()
            all().filter { it.optString("tier") != "handled" && !it.has("code") }.forEach { out.put(it.optString("key"), whole(it)) }
            return JSONObject().put("cards", out).put("gone", JSONArray())
        }
        if (path.startsWith("/api/today/bar")) {
            Thread.sleep(700)
            val name = MailBars.name(java.net.URLDecoder.decode(path.substringAfter("key=").substringBefore("&"), "UTF-8"))
            val card = (all() + handled()).map { barred(it) }.firstOrNull { MailBars.name(it.optString("message")) == name } ?: JSONObject()
                .put("key", "msg:gmail:$name").put("message", "msg:gmail:$name").put("title", "The email you opened").put("source", "Email").put("tier", "none")
                .put("answer_with", "today").put("version", "1").put("link", "https://mail.google.com/mail/u/0/#all/$name")
                .put("buttons", list(btn("else", "Something else", "What should happen with this?")))
                .put("bar", list(btn("reply", "Have a reply drafted"), btn("todo", "Make a to-do"), btn("remind", "Remind me tomorrow")))
            return JSONObject().put("ok", true).put("card", card)
        }
        if (path.startsWith("/api/today/handled")) {
            fun q(name: String) = java.net.URLDecoder.decode(path.substringAfter("$name=", "").substringBefore("&"), "UTF-8")
            val words = q("search").lowercase().split(" ").filter { it.isNotBlank() }
            val rows = handled().filter { r -> words.all { it in r.toString().lowercase() } }
            val from = q("offset").toIntOrNull() ?: 0
            if (path.contains("stacked=1") && v != "oldhandled") return byDay(q("group"), from, (q("n").toIntOrNull() ?: 10), words)
            return JSONObject().put("total", rows.size).put("items", JSONArray(rows.map { barred(it) }.drop(from).take((q("n").toIntOrNull() ?: 50).coerceAtMost(20))))
        }
        val many = if (v == "many") (1..12).map { card("t:shelf$it", "later", "todo", "📚", "Pick shelf $it for the hallway", "You set this aside.", "It fits the wall.") } else emptyList()
        val left = ((if (v == "look") look() else all()) + many).filter { i ->
            val tier = i.optString("tier")
            i.optString("key") !in gone && (i.optString("key") != "n:day" || v == "nolater") && (i.optString("key") != "n:dates" || v.startsWith("draft")) && when (v) { "clear" -> false; "calm" -> tier != "urgent"; "last" -> i.optString("key") == "d:train"
                "code", "codeshut" -> i.optString("key") == "q:code"; "forty" -> i.optString("key").startsWith("f:") || i.optString("key") in setOf("n:dinner", "q:train", "d:train", "n:parcel")
                "mail", "moved", "shown" -> i.optString("key").startsWith("m:")
                else -> !i.optString("key").startsWith("m:") && i.optString("key") != "q:code" }
        }
        val now = java.time.LocalDate.now()
        fun day(label: String, d: java.time.LocalDate) = JSONObject().put("label", label).put("date", d.toString()).put("tier", "later").put("heading", heading(d, now))
        val out = JSONObject().put("later_days", list(day("Tomorrow", now.plusDays(1)),
            day("This weekend", now.plusDays(1).with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))),
            day("Next week", now.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY))),
            JSONObject().put("label", "No date").put("date", "").put("tier", "later").put("heading", "No date")))
            .put("version", "p$version$v${ZonedDateTime.now().minute}").put("made_at", ZonedDateTime.now().toInstant().toString())
            .put("items", JSONArray(left.map { undrafted(forty(headed(barred(it)))) }.sortedBy { i -> if (i.optString("tier") != "later") 0L else if (i.optString("due_at").isEmpty()) 1L else 2L + TodayApi.time(i.optString("due_at")) }))
            .put("next", JSONObject().put("title", "Call with Ana Ribeiro").put("emoji", "📞").put("at", ZonedDateTime.now().plusMinutes(64).toInstant().toString()))
        if (v != "nolater") out.put("nudges_line", JSONObject().put("text", "Nudges handled 6 emails this morning").put("count", 6))
        if (v == "forty") out.put("errors", JSONArray(listOf(
            JSONObject().put("key", "e:report").put("title", "The shed report didn't reach CoS").put("what", "The laptop was asleep when it finished. The report is safe and can go again.").put("retry", true).put("drop", true).put("opens", "q:train"),
            JSONObject().put("key", "e:label").put("title", "The return label didn't print").put("what", "The printer was off.").put("retry", true).put("drop", true)).filter { it.optString("key") !in gone }))
        if (v == "briefing") BriefingPreview.line()?.let { out.put("briefing_line", it) }
        else if (BRIEFING !in gone && v != "clear" && v != "last") out.put("briefing", briefing())
        if (v == "refused") out.put("answers", JSONArray().put(JSONObject().put("id", "j9").put("state", "failed")
            .put("text", "Your yes to the desk lamp came more than 30 minutes after the tap, so nothing was bought.")))
        return out
    }

    /** The last save on each item, as the laptop names it: an Undo that came with an older one is refused. */
    private val receipts = HashMap<String, String>()
    private var saves = 0
    private val before = HashMap<String, String>()
    private fun saved(id: String): String = "save${++saves}".also { receipts[id] = it }
    /** Keeps `day` for this item, and what it had, for Undo. */
    private fun keep(days: HashMap<String, String>, id: String, day: String) { val had = days[id]; if (had == null) before.remove(id) else before[id] = had; days[id] = day }
    /** As the laptop does: the day before is back, or none, and this save's Undo is used up. */
    private fun undo(days: HashMap<String, String>, id: String) { val had = before.remove(id); if (had == null) days.remove(id) else days[id] = had; receipts.remove(id) }
    private val STALE get() = 409 to JSONObject().put("ok", false).put("message", "It has changed since, so the day stays as it is.")

    @Synchronized fun post(app: Context, path: String, body: JSONObject): Pair<Int, JSONObject> {
        if (variant(app) == "offline") throw java.net.ConnectException("preview: no laptop")
        val id = body.optString("id")
        return when (path) {
            SetDate.PATH -> {
                val d = body.optString("date")
                if (body.optBoolean("undo") && body.optString("receipt") != receipts[id]) return STALE
                if (body.optBoolean("undo")) undo(dated, id) else keep(dated, id, d)
                version++
                val under = if (d.isEmpty()) "" else heading(java.time.LocalDate.parse(d), java.time.LocalDate.now())
                200 to JSONObject().put("ok", true).put("message", if (d.isEmpty()) "The date is off again." else "It's under $under.").put("tier", "later").put("heading", under)
                    .apply { if (!body.optBoolean("undo")) put("undo", JSONObject().put("date", "").put("aside", false).put("receipt", saved(id))) }
            }
            TodayApi.LATER -> {
                Thread.sleep(if (v == "slowsave") 3_000 else 400)       // time to tap the first Undo while a second day is on its way
                val d = body.optString("date")
                val card = all().firstOrNull { it.optString("key") == id }
                val due = TodayApi.time(card?.optString("due_at").orEmpty())
                if (body.optBoolean("undo") && body.optString("receipt") != receipts[id]) return STALE
                if (body.optBoolean("undo")) { undo(again, id); version++; return 200 to JSONObject().put("ok", true).put("message", "It's back where it was.") }
                if (v == "refuse") return 409 to JSONObject().put("ok", false).put("message", "A newer message came in on this one.")
                if (card?.optString("tier") == "urgent") return 409 to JSONObject().put("ok", false).put("message", "It's urgent, so it stays on Today.")
                if (d.isNotEmpty() && due > 0 && TodayApi.time(DateLogic.endOf(d, ZoneId.systemDefault())) > due && !body.optBoolean("sure"))
                    return 409 to JSONObject().put("ok", false).put("confirm", true).put("message", "It's due before ${DateLogic.said(d)}. See it again then anyway?")
                keep(again, id, d)
                version++
                200 to JSONObject().put("ok", true).put("tier", "later").put("heading", if (d.isEmpty()) "No date" else heading(java.time.LocalDate.parse(d), java.time.LocalDate.now()))
                    .put("message", if (d.isEmpty()) "It's in Later, with no date." else "You'll see this again ${DateLogic.said(d)}.").put("undo", "undo-day").put("undo_label", "Undo").put("receipt", saved(id))
            }
            TodayApi.CLEAR -> { if (v == "refuse") return 409 to JSONObject().put("ok", false).put("message", "A newer message came in on this one."); take(id); 200 to JSONObject().put("ok", true).put("message", "Cleared.") }
            TodayApi.DROP -> { if (v == "refuse") return 409 to JSONObject().put("ok", false).put("message", "A newer message came in on this one."); take(id)
                200 to JSONObject().put("ok", true).put("message", "Dropped. It's in Handled.").put("undo_label", "Undo") }
            TodayApi.ERROR -> { take(id); 200 to JSONObject().put("ok", true).put("message", if (body.optString("do") == "drop") "Dropped." else "It's going again.") }
            TodayApi.BACK -> { gone.remove(id); version++; 200 to JSONObject().put("ok", true).put("message", "It is back on the page.") }
            else -> 200 to when (body.optString("action")) {
                "inbox" -> JSONObject().put("message", "It is in your inbox again.").put("undo", "archive-again").put("undo_label", "File it again")
                "archive-again" -> JSONObject().put("message", "Filed in Orders again.")
                "seen" -> { take(id); JSONObject().put("message", "Got it.") }
                "again" -> { retried.add(id); version++; JSONObject().put("message", "A worker has it.").put("now", JSONObject().put("line", "Sent to CoS. A worker is next in line.").put("state", "queued").put("at", ZonedDateTime.now().toInstant().toString())) }
                "was-me" -> { take(id); JSONObject().put("message", "Noted. Nothing more to do on it.") }
                "todo" -> JSONObject().put("message", "Made a to-do: check the parcel.").put("undo", "todo-undo").put("undo_label", "Remove it")
                "else" -> JSONObject().put("message", "A worker has it: ${body.optString("text").take(60)}")
                else -> JSONObject().put("message", "Done.")
            }.put("ok", true)
        }
    }

    /** An answer sent by the Inbox's own routes, or a card put off. */
    @Synchronized fun answered(app: Context, path: String, body: JSONObject): Pair<Int, JSONObject> {
        val key = body.optString("key")
        if (variant(app) == "offline") throw java.net.ConnectException("preview: no laptop")
        if (variant(app) == "expired") return 400 to JSONObject().put("state", "expired")
            .put("text", "That tap is more than 30 minutes old, so nothing was sent. Look at the card and tap again.")
        if (path == "/api/inbox/swipe") {
            if (body.optString("action") == "undo") { gone.remove(key); version++ } else take(key)
            return 200 to JSONObject().put("state", body.optString("action"))
        }
        take(key)
        return 202 to JSONObject().put("state", "accepted").put("id", "j" + System.nanoTime())
    }

    /** The key names one of the items here, not one of the old Inbox preview's. */
    fun owns(body: JSONObject): Boolean = (look() + all()).any { it.optString("key") == body.optString("key") }

    private fun take(key: String) { if (gone.add(key)) version++ }

    private const val BRIEFING = "quiet:briefing:2030-06-11:am"
    private const val LONG = "Checked on the laptop this morning.\n\n- Three sources agree\n- One price was a day old, so it was read again\n\nNothing else is open on this."

    private fun at(days: Long, hour: Int, min: Int = 0): String =
        ZonedDateTime.now(ZoneId.systemDefault()).plusDays(days).withHour(hour).withMinute(min).withSecond(if (min == 59) 59 else 0).toInstant().toString()

    private fun list(vararg o: JSONObject) = JSONArray(o.toList())
    private fun list0(vararg s: String) = JSONArray(s.toList())
    private fun btn(id: String, label: String, asks: String = "") = JSONObject().put("id", id).put("label", label).put("asks", asks)
    private fun act(id: String, label: String, body: String) = JSONObject().put("id", id).put("label", label).put("body", body).put("style", "outlined")
    private fun opt(letter: String, label: String, does: String, lean: Boolean = false, reason: String = "") =
        JSONObject().put("letter", letter).put("label", label).put("outcome", does).put("body", does).put("lean", lean).put("default", false).put("reason", reason)

    private fun pic(letter: String, label: String) = JSONObject().put("option", letter).put("label", label)
        .put("url", "/view?ref=preview%2Flogo-$letter.png").put("thumb", "/file?ref=preview%2Flogo-$letter.png")

    private fun card(key: String, tier: String, kind: String, emoji: String, title: String, why: String, summary: String,
                     vararg happened: String, next: String = "") = JSONObject()
        .put("key", key).put("version", "v1").put("tier", tier).put("kind", kind).put("emoji", emoji).put("title", title).put("why", why)
        .put("workstream_name", "Trip Planning").put("needs_you", tier != "read").put("answer_with", if (key.startsWith("d:") || key.startsWith("n:")) "today" else "inbox")
        .put("covers", JSONArray().put(key)).put("lite", true)
        .put("brief", JSONObject().put("title", title).put("summary", summary).put("happened", JSONArray(happened.toList())).put("next", next))
        .put("composer", JSONObject().put("enabled", kind == "question").put("hint", "Say or type what to do"))

    // --- the Handled page by day ------------------------------------------------------------------------------------------------

    private fun stacked(key: String, state: String, icon: String, who: String, app: String, time: String, said: String, did: String) = JSONObject()
        .put("key", "s:$key").put("id", "s:$key").put("version", "v1").put("tier", "handled").put("answer_with", "today").put("title", said).put("source", app)
        .put("buttons", list(btn("else", "Something else", "What should happen with this?"))).put("closed", JSONObject().put("why", did))
        .put("stack", JSONObject().put("key", "s:$key").put("state", state).put("icon", icon).put("who", who).put("app", app).put("time", time).put("said", said).put("did", did).put("link", ""))

    /** Every key of the page and its rows, as handled_rows.py names them. */
    private fun dayRows(): Map<String, List<JSONObject>> {
        val today = java.time.LocalDate.now()
        val (a, b) = "day:$today" to "day:${today.minusDays(1)}"
        fun routine(d: String, n: Int) = (1..n).map { stacked("$d r$it", "done", "archive", listOf("Port Alder Weekly", "Quill Notes", "Lamp Outlet")[it % 3], "Email", "${it % 11 + 1}:05 AM", "Issue $it: local news", "Archived under Newsletters") }
        fun upkeep(d: String, n: Int) = (1..n).map { stacked("$d p$it", if (it % 4 == 0) "left" else "done", if (it % 4 == 0) "left" else "done", "CoS question", "CoS", "${it % 11 + 1}:40 PM", "Which folder should warranty card $it go in?", "Closed. Its task was dropped") }
        return linkedMapOf(
            a to listOf(
                stacked("desk", "done", "save", "Fernhill Desks", "Email", "2:40 PM", "Your standing desk ships Monday", "Saved the receipt to Receipts"),
                stacked("late", "left", "left", "Dana Whitfield", "Messages", "10:52 AM", "Running ten minutes late, order without me", "Left it. You had already read it on your phone"),
                stacked("fake", "done", "trash", "parcel-desk.example", "Email", "9:12 AM", "May be fake: Your parcel is held, pay a small fee to release it", "Moved to Trash"),
                stacked("shed", "none", "none", "CoS", "CoS", "8:19 AM", "Which green for the garden shed?", "Not recorded. It was settled. No record says who did it.")),
            "$a:routine" to routine(a, 5), "$a:pmos" to upkeep(a, 20),
            b to (1..25).map { stacked("b$it", "done", "done", if (it == 1) "Harbor Kayaks" else "Garden Watering", if (it == 1) "Email" else "Task", "${it % 11 + 1}:31 PM", if (it == 1) "Booking confirmed, one kayak, May 18" else "Rename garden photo set $it and file it", if (it == 1) "Saved it to the Weekends folder" else "Finished. They are in Home, Garden") },
            "$b:routine" to routine(b, 6), "$b:pmos" to upkeep(b, 48),
            "older" to routine("old", 49), "reviewed" to upkeep("rev", 69), "yours" to upkeep("own", 12))
    }

    private fun byDay(group: String, from: Int, n: Int, words: List<String>): JSONObject {
        val parts = dayRows()
        if (words.isNotEmpty()) return parts.values.flatten().filter { r -> words.all { it in r.toString().lowercase() } }.let { JSONObject().put("items", JSONArray(it.take(50))).put("total", it.size) }
        if (group.isNotEmpty()) return parts[group].orEmpty().let { all -> JSONObject().put("total", all.size).put("items", JSONArray(all.drop(maxOf(0, from - 25)).take(n + minOf(from, 25)))) }
        val day = java.time.format.DateTimeFormatter.ofPattern("EEE MMM d", java.util.Locale.US)
        val days = parts.keys.filter { it.startsWith("day:") && it.count { c -> c == ':' } == 1 && "handled:$it" !in gone }.map { key ->
            val at = java.time.LocalDate.parse(key.substring(4))
            val folds = listOf("$key:routine" to "archive", "$key:pmos" to "done").map { (k, icon) -> parts.getValue(k).size.let { c -> JSONObject().put("key", k).put("icon", icon).put("count", c)
                .put("name", if (icon == "archive") "$c routine emails archived" else "$c PM OS items closed").put("said", if (icon == "archive") "Quill Notes (quill.example) and ${c - 1} more" else "Approvals, questions, keys and summaries") } }
            val mine = parts.getValue(key)
            val all = mine.size + folds.sumOf { it.optInt("count") }
            JSONObject().put("key", key).put("kind", "day").put("name", (if (at == java.time.LocalDate.now()) "Today, " else "") + day.format(at)).put("count", all).put("rows", mine.size)
                .put("items", JSONArray(mine.take(6))).put("folds", JSONArray(folds)).put("got", JSONObject().put("id", "handled:$key").put("action", "seen").put("label", "Got it, all $all").put("version", "v1")) }
        val ends = listOf("older" to "Older than 7 days", "reviewed" to "Reviewed", "yours" to "Done by you").map { (key, name) -> JSONObject().put("key", key).put("kind", "end").put("name", name)
            .put("count", parts.getValue(key).size).put("rows", parts.getValue(key).size).put("items", JSONArray()).put("folds", JSONArray()) }
        return JSONObject().put("items", JSONArray()).put("total", parts.values.sumOf { it.size }).put("step", 10).put("groups", JSONArray(days + ends))
    }

    private fun briefing() = card(BRIEFING, "read", "briefing", "", "Morning briefing", "", "3 things today, and rain after 5 PM.",
        "Call with Ana Ribeiro this afternoon", "The parcel with the desk lamp is due", "Rain from 5 PM, so take the umbrella").put("lite", false)

    private var v = ""

    private fun all(): List<JSONObject> = (if (v == "forty") fortyCards() else emptyList()) + listOf(
        card(if (v == "newer") "n:dinner2" else "n:dinner", "urgent", "nudge", "💬", "Kiran Doshi asks if dinner on Thursday still works", "A person is waiting",
            if (v == "newer") "Kiran wrote again: could it be Friday instead?" else "Kiran needs a head count for the table by this afternoon.", "Kiran wrote this morning", "The table is held for four", next = "Tell Kiran yes or no.")
            .put("covers", list0("n:dinner", "n:dinner2")).put("person", "Kiran Doshi").put("due_at", at(0, 23, 30)).put("type", "message").put("message", "msg:gmail:preview1").put("source", "Email")
            .apply { if (v != "bare") put("buttons", list(btn("reply", "Have a reply drafted"), btn("remind", "Remind me tomorrow"), btn("else", "Something else", "What should happen with this?"))) },
        card("a:lamp", "urgent", "purchase", "🛒", "Buy the desk lamp for $38.40", "Waits on your yes",
            "The lamp you picked is in stock at Alder and Pine.", "Price checked 10 minutes ago", "Arrives Friday")
            .put("due_at", at(0, 23, 45))
            .put("options", list(opt("a", "Approve $38.40", "Buys this lamp at this price only.", lean = true, reason = "It is the one you picked, and the price matches"),
                opt("b", "Not now", "Nothing is bought, and the cart is kept."))),
        card("q:logo", "todo", "question", "🎨", "Which picture should lead the garden page?", "A worker waits",
            "All three are ready. The page goes up once you pick.")
            .put("options", list(opt("a", "Hill at noon", "Uses the wide hill."), opt("b", "Sun over trees", "Uses the sun.", lean = true, reason = "It still reads at phone size"),
                opt("c", "Shade", "Uses the darker one.")))
            .put("media", list(pic("a", "Hill"), pic("b", "Sun"), pic("c", "Shade"))),
        card("q:train", "todo", "question", "🚆", "Pick the Saturday train to Port Alder", "A worker waits",
            "Both have two seats together and can be refunded until Friday.", "Fares were checked this morning", "Two seats are held until 6 PM")
            .put("due_at", at(1, 18))
            .put("options", list(opt("a", "The 9:40 AM", "Books it. You arrive at 12:05 PM.", lean = true, reason = "It is cheaper and leaves time for lunch"),
                opt("b", "The 11:10 AM", "Books it. You arrive at 1:30 PM.")))
            .put("actions", list(act("do_later", "Later", "Back in Do later."))),
        card("t:card", "todo", "todo", "☑️", "Renew the library card at the front desk", "Your own to-do", "Bring a photo ID. It takes five minutes.\n\n| Day | Desk is open |\n|---|---|\n| Wednesday | 10 AM to 6 PM |\n| Thursday | Noon to 8 PM, and it is quiet after five |")
            .put("due_at", at(2, 23, 59)).put("actions", list(act("done", "Done", "Marks the to-do done."), act("do_later", "Do later", "Puts it in Later.")))
            .put("buttons", list(btn("else", "Something else", "What should happen with this?"))),
        card("d:train", "read", "report", "☕", "Three quiet cafes near the Port Alder station", "You asked for this", "All three open by 7 AM and have seats with sockets.",
            "Fern and Kettle is the closest", "Low Tide has the best reviews", "Number Nine is the quietest after 9 AM")
            .put("links", list(JSONObject().put("label", "Open the note").put("url", "/view?ref=preview%2Fcafes.md"),
                JSONObject().put("label", "Map").put("url", "/view?ref=preview%2Fmap.md").put("blocked", "The file moved, so it can't open here.")))
            .put("earlier", list(JSONObject().put("key", "d:old").put("title", "Station lockers and prices")))
            .put("buttons", list(btn("change", "Ask for a change", "What should be different?"), btn("todo", "Make a to-do"), btn("else", "Something else", "What should happen with this?"))),
        card("n:parcel", "read", "nudge", "📦", "Your parcel from Alder and Pine shipped", "Arrives Friday", "Nothing to sign for.")
            .put("type", "shipping").put("message", "msg:gmail:preview2").put("source", "Email").put("did", JSONObject().put("what", "Filed in Orders"))
            .put("buttons", list(btn("inbox", "Move it to my inbox"), btn("track", "Find out where it is"), btn("else", "Something else", "What should happen with this?"))),
        card("w:water", "read", "message", "💧", "Your Port Alder Water statement is ready", "Left: Download and file the statement", "The statement for June is on their site.")
            .put("type", "bill").put("message", "msg:gmail:preview5").put("source", "Email").put("answer_with", "today").put("did", JSONObject().put("what", "Archived under Home"))
            .put("work", JSONObject().put("state", "working").put("left", list0("Download and file the statement")).put("at", at(0, 1)))
            .put("buttons", list(btn("else", "Something else", "What should happen with this?"))),
        card("w:shoes", "todo", "message", "👟", "Your return to Fern and Kettle", "It stopped partway.", "They sent a label you can show at the counter.")
            .put("type", "order").put("message", "msg:gmail:preview6").put("source", "Email").put("answer_with", "today")
            .put("work", JSONObject().put("state", "failed").put("left", list0("Find the drop-off nearest the station")).put("at", at(0, 1)))
            .put("buttons", list(btn("again", "Try again"), btn("else", "Something else", "What should happen with this?"))),
        card("n:dates", "read", "nudge", "✉️", "Leo Park asks which week suits the storage move", "A reply is written. Read it here.",
            "2 replies are written. Nothing was sent.", next = "Pick the one you want, or say what should change. Nothing goes out until you approve the exact text.")
            .put("type", "conversation").put("message", "msg:gmail:preview7").put("source", "Email").put("answer_with", "today").put("person", "Leo Park")
            .put("drafts", JSONObject().put("refs", list0("1-0a1b2c3d", "2-4e5f6a7b")).put("picked", false))
            .apply { getJSONObject("brief").put("verbatim", "Draft 1\n\nTo: leo@example.com\n\n" + (1..14).joinToString("\n\n") { "Line $it of the first reply. The second week works, and the van is free that Tuesday." } +
                "\n\n\nDraft 2\n\nTo: leo@example.com\n\nHi Leo\n\nThe first week is better for me.") }
            .put("buttons", list(btn("use-1-0a1b2c3d", "Use draft 1"), btn("use-2-4e5f6a7b", "Use draft 2"), btn("change-reply", "Change the reply", "What should change?"), btn("else", "Something else", "What should happen with this?")))
            .put("more", list(btn("later", "Save for later"))),
        card("n:day", "read", "nudges-did", "📬", "Nudges filed 6 emails", "Since this morning", "Four receipts and two newsletters.")
            .put("buttons", list(btn("else", "Something else", "What should happen with these?"))),
        card("d:garden", "read", "report", "🌱", "The watering plan for the rainy week is ready", "Finished overnight", "The back beds skip two days, and the timer is already set.")
            .put("buttons", list(btn("change", "Ask for a change", "What should be different?"), btn("else", "Something else", "What should happen with this?"))),
        card("q:code", "urgent", "question", "🔐", "Type the sign-in code for Alder and Pine", "A worker waits", "The shop texted a code to your phone.")
            .put("code", JSONObject().put("site", "alderandpine.example").put("open", v != "codeshut"))
            .put("composer", JSONObject().put("enabled", v != "codeshut").put("mode", "code")
                .put("hint", if (v != "codeshut") "The code" else "The laptop stopped waiting")),
        card("t:passport", "later", "todo", "🛂", "Book the passport photo", "It isn't due for more than a week.", "The shop near the station does them while you wait.")
            .put("due_at", at(12, 18)).put("buttons", list(btn("else", "Something else", "What should happen with this?"))),
        card("t:boiler", "later", "todo", "🔧", "Have the boiler looked at before the cold starts", "It has to wait until you're home.", "Port Alder Heating has mornings free.")
            .put("due_at", at(45, 9)).put("actions", list(act("done", "Done", "Marks the to-do done."))),
        card("t:shelf", "later", "todo", "📚", "Pick a shelf for the hallway", "You set this aside.", "Three fit the wall."),
        filed("m:order", "🧾", "Your order from Fern and Kettle", "Archived in Receipts", "Two bags of coffee, delivered Tuesday. [See your order](https://shop.example/o/1) any time.",
            btn("inbox", "Move it to my inbox"), btn("track", "Find out where it is")),
        filed("m:statement", "🏦", "Your June statement is ready", "Filed in Statements", "Port Alder Water posted your June statement. It is paid from your account on the 20th.",
            btn("inbox", "Move it to my inbox"), btn("calendar", "Have it put on my calendar")),
        filed("m:signin", "🔔", "New sign-in to your Low Tide account", "Left in your inbox", "A sign-in from a Windows laptop at 9:12 AM.",
            btn("was-me", "That was me"), btn("not-me", "Not me")),
    )

    /** Later's headings and days, as one_list.heading and today_dates.choices send them. */
    private fun heading(d: java.time.LocalDate, today: java.time.LocalDate): String {
        val monday = today.minusDays(today.dayOfWeek.value - 1L)
        return if (d < monday.plusDays(7)) "This week" else if (d < monday.plusDays(14)) "Next week"
            else d.format(java.time.format.DateTimeFormatter.ofPattern(if (d.year == today.year) "MMMM" else "MMMM yyyy", java.util.Locale.US))
    }
    private val dated = HashMap<String, String>()
    /** What he put off here, and the day he sees it again ("" for no date). */
    private val again = HashMap<String, String>()
    /** The list never has a draft's words. They come when he opens it, as today_api._lite_drafts has it. */
    private fun undrafted(i: JSONObject): JSONObject {
        if (i.has("drafts")) i.put("lite", true).optJSONObject("brief")?.put("verbatim", "")
        return i
    }

    private fun headed(i: JSONObject): JSONObject {
        val back = again[i.optString("key")]
        if (back != null) return i.put("tier", "later").put("put_off", true).put("again", back).put("can_later", true).put("version", "v1-$back")
            .put("why", if (back.isEmpty()) "You put this off with no date." else "You'll see this again ${DateLogic.said(back)}.")
            .put("list_heading", if (back.isEmpty()) "No date" else heading(java.time.LocalDate.parse(back), java.time.LocalDate.now()))
        if (i.optString("tier") != "urgent") i.put("can_later", true)
        dated[i.optString("key")]?.let { d -> i.put("due_at", DateLogic.endOf(d, java.time.ZoneId.systemDefault())) }
        if (i.optString("tier") != "later") return i
        val today = java.time.LocalDate.now()
        val due = TodayApi.time(i.optString("due_at"))
        if (due > 0) return i.put("list_heading", heading(java.time.Instant.ofEpochMilli(due).atZone(java.time.ZoneId.systemDefault()).toLocalDate(), today))
        fun day(label: String, d: java.time.LocalDate) = JSONObject().put("label", label).put("date", d.toString()).put("tier", "later").put("heading", heading(d, today))
        return i.put("list_heading", "No date").put("dates", list(day("Tomorrow", today.plusDays(1)),
            day("This weekend", today.with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SATURDAY))), day("Next week", today.with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.MONDAY)))))
    }

    /** The choices under an open email, as today_actions.with_bar sends them. */
    private fun barred(i: JSONObject): JSONObject {
        if (i.optString("message").isEmpty()) return i
        val own = TodayApi.list(i.optJSONArray("buttons")).filter { it.optString("id") != "else" }
        val asks = own.any { it.optString("id") in setOf("was-me", "not-me") }
        val done = when (i.optString("tier")) { "handled" -> null; "read" -> btn("handled", "Got it"); else -> btn("handled", "Handled") }
        val bar = if (asks || done == null || i.has("work")) own else listOf(done) + own.take(3)
        return i.put("bar", JSONArray(bar)).put("link", "https://mail.google.com/mail/u/0/#all/0000000000000001")
    }

    private fun JSONObject.short(s: String) = put("short", s)
    private val retried = HashSet<String>()
    private fun whole(card: JSONObject) = forty(headed(barred(card))).apply { remove("lite"); put("details", LONG) }

    /** What a laptop with the build 40 card fields adds to each open card. */
    private fun forty(i: JSONObject): JSONObject {
        val tier = i.optString("tier")
        if (v == "nolater" || tier == "handled") return i
        val open = !i.has("code") && tier != "none"
        if (open) i.put("can_drop", true)
        if (i.optBoolean("can_later")) java.time.LocalDate.now().plusDays(1).let { d ->
            i.put("later_day", JSONObject().put("label", d.format(java.time.format.DateTimeFormatter.ofPattern("EEE MMM d", java.util.Locale.US))).put("date", d.toString()).put("heading", heading(d, java.time.LocalDate.now()))) }
        fun main(by: String, id: String, label: String) = i.put("main", JSONObject().put("by", by).put("id", id).put("label", label))
        val lean = TodayApi.list(i.optJSONArray("options")).firstOrNull { it.optBoolean("lean") }
        val act = TodayApi.list(i.optJSONArray("actions")).firstOrNull()
        val own = TodayApi.list(i.optJSONArray("buttons")).firstOrNull { it.optString("id") != "else" }
        if (!i.has("main")) when {
            lean != null -> main("option", lean.optString("letter"), lean.optString("label"))
            act != null && act.optString("id") == "done" -> main("action", "done", "Done")
            tier == "read" && !i.has("message") -> main("clear", "clear", "Got it")
            own != null -> main("button", own.optString("id"), own.optString("label"))
        }
        if (i.optString("key") in retried) i.put("now", JSONObject().put("line", "Sent to CoS. A worker is next in line.").put("state", "queued").put("at", ZonedDateTime.now().toInstant().toString()))
        return i
    }

    /** Build 40's own cards: a step at the home computer, and text that used to run together. */
    private fun fortyCards(): List<JSONObject> = listOf(
        card("f:lock", "todo", "todo", "🔒", "Lock the shed door controls", "Needs the home computer", "The new lock rule is ready. It starts once somebody says yes at the home computer.")
            .put("at_computer", JSONObject().put("agent", true).put("why", "It changes who can open the shed."))
            .put("buttons", list(btn("do-at-yes", "Do it for me when I approve"), btn("at-computer", "Do it when I'm at my computer"), btn("else", "Something else", "What should happen with this?")))
            .apply { getJSONObject("brief").put("next", "1. Open the Shed app 2. Tap Lock rules 3. Pick the new rule and type `yes` 4. Close the app") },
        card("f:plan", "todo", "question", "🌿", "Pick the watering plan for the north beds", "A choice is ready",
            "Three plans, checked against the forecast for the next two weeks.\n\nPlan | Water a week | Best for | Watch out for\n--- | ---: | --- | ---\nSoak twice | 40 L | Tomatoes and beans, which root deep | The north corner floods after rain\nDrip daily | 28 L | Seedlings | The filter needs a rinse every Sunday\nBy hand | 35 L | Pots | It takes twenty minutes a day\n\n- **Soak twice** keeps the leaves dry\n  and needs no new parts\n- **Drip daily** needs one valve\n  1. Order it by Friday\n  2. Fit it before the hot week",
            "The forecast has no rain until the 9th", "The hose reaches every bed but one", "Last year's plan used 52 L a week", "Two neighbors use the drip kit", "The valve costs less than lunch")
            .put("options", list(opt("a", "Soak twice a week", "Sets the timer for Tuesday and Saturday at 6 AM.", lean = true, reason = "It needs no new parts"),
                opt("b", "Drip every day", "Orders the valve and sets the timer once it is fitted."))),
        card("f:return", "todo", "message", "🏷️", "Print the return label for the garden chair", "The label came by email", "The label is good until the 14th. The code on it is GC-20417.")
            .put("type", "order").put("message", "msg:gmail:order").put("source", "Email").put("answer_with", "today")
            .put("work", JSONObject().put("state", "failed").put("left", list0("Print the label")).put("at", at(0, 1)))
            .put("buttons", list(btn("again", "Try again"), btn("else", "Something else", "What should happen with this?"))),
    )

    /** The page the look is judged on: titles as long as real ones, with the laptop's short form where it has one. */
    private fun look(): List<JSONObject> {
        val by = all().associateBy { it.optString("key") }
        fun of(key: String) = by.getValue(key)
        return listOf(
            of("n:dinner").short("Kiran: dinner Thursday?").put("why", "Kiran is waiting"),
            of("a:lamp").short("Desk lamp, $38.40"),
            of("q:logo").short("Garden page picture"),
            of("q:train").short("Saturday train to Port Alder"),
            of("t:card").short("Renew the library card"),
            card("t:form", "todo", "todo", "✍️", "Sign the storage form for Port Alder and send it back to Leo Park", "Leo Park is waiting",
                "Leo needs the signed form before the storage office closes on Friday. The form is filled in, so only your signature is missing.",
                "The form came in on Monday", "Your name, dates and unit number are filled in")
                .put("due_at", at(3, 23, 59)).put("type", "message").put("message", "msg:gmail:preview4").put("source", "Email")
                .put("actions", list(act("done", "Done", "Marks it done."), act("do_later", "Do later", "Puts it in Later.")))
                .put("buttons", list(btn("reply", "Have a reply drafted"), btn("calendar", "Put it on my calendar"), btn("else", "Something else", "What should happen with this?"))),
            of("w:shoes").short("Fern and Kettle return"),
            of("w:water").short("Water statement for June"),
            of("d:train").short("Three quiet cafes near the station"),
            of("n:parcel").short("Alder and Pine parcel shipped"),
            of("n:day"),
            of("d:garden").short("Watering plan is ready"),
        ) + by.values.filter { it.optString("tier") == "later" }
    }
    /** The Handled page: three to look at, then enough to page through. */
    private fun handled(): List<JSONObject> = (listOf(
        filed("m:order", "🧾", "Your order from Fern and Kettle", "Archived in Receipts", "Two bags of coffee, delivered Tuesday.",
            btn("inbox", "Move it to my inbox"), btn("track", "Find out where it is")),
        filed("m:lamp", "💡", "Your lamp from Alder and Pine", "Return label saved in Home", "The label is good for 30 days.")
            .put("closed", JSONObject().put("why", "Everything you asked for on it is done.")),
        filed("m:cleared", "🔑", "Your Low Tide account was opened on a tablet", "", "A sign-in from a tablet at 9:12 AM.", btn("inbox", "Move it to my inbox"))
            .put("did", JSONObject()).put("more", list(btn("check", "Not me, have it checked"))).put("closed", JSONObject().put("why", "You cleared it.")),
        card("q:paint", "handled", "question", "🎨", "Which green for the garden shed?", "", "You picked the darker one.")
            .put("closed", JSONObject().put("why", "You answered: the darker one.")).put("buttons", list(btn("else", "Something else", "What should happen with this?"))),
        card("d:tyres", "handled", "report", "🚲", "Winter tyres for the bike, compared", "", "The mid-price pair wins.")
            .put("closed", JSONObject().put("why", "You cleared it.")).put("buttons", list(btn("todo", "Make a to-do"), btn("else", "Something else", "What should happen with this?"))),
    ) + (1..42).map { n -> filed("m:old$n", "🗞️", "Port Alder weekly, issue $n", "Filed in Newsletters", "Local news.", btn("inbox", "Move it to my inbox")) })
        .mapIndexed { n, c -> c.put("tier", "handled").put("id", c.optString("key")).apply {
            put("closed", (optJSONObject("closed") ?: JSONObject()).put("at", ZonedDateTime.now().minusHours(n * 9L).toInstant().toString()))
            // `hgroups`: a laptop that names the groups on Handled (rt-f77dae7e0632).
            if (v == "hgroups") put("list_heading", if (n < 2) "New since you looked" else if (n < 9) "Reviewed" else "Done by you")
                .put("list_collapsed", n >= 2).put("list_count", if (n < 2) 2 else if (n < 9) 63 else 0) } }

    private fun filed(key: String, emoji: String, title: String, did: String, text: String, vararg b: JSONObject) =
        card(key, if (v == "moved") "handled" else if (key == "m:signin") "urgent" else "read", "nudge", emoji, title, "Nothing needed", text)
            .put("answer_with", "today").put("message", "msg:gmail:" + key.substring(2)).put("source", "Email")
            .put("did", JSONObject().put("what", did)).put("closed", JSONObject().put("why", "Nudges handled it."))
            .put("buttons", list(*b, btn("else", "Something else", "What should happen with this?")))
}
