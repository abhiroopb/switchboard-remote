package app.pmosinbox

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Nudges tab's invented sample data (preview build only; never in a release APK). Every sender, subject and label
 * here is made up. It answers like nudge_tab.py: the overview, pages of a bucket (one email "pending" for its first
 * two asks), Wrong marks kept in memory, and the yes, which flips the ask to "sent".
 *
 * Offline check: `adb shell run-as app.pmosinbox.preview touch files/preview-offline` makes every Nudges call fail as
 * if the laptop were out of reach; `rm` it to come back.
 */
object NudgesPreview {
    private const val RUN_AT = "2026-12-21T01:10:00Z"
    private val marks = HashMap<String, JSONObject>()
    private val answers = HashMap<String, String>()
    /** `adb shell run-as app.pmosinbox.preview touch files/preview-old-feed` answers like the 1.9.0 laptop (no brief,
     *  sources or chats), for the before screenshots. */
    private fun oldFeed(context: Context) = java.io.File(context.filesDir, "preview-old-feed").exists()
    private var ctx: Context? = null
    private var approved = false
    private var asks = 0

    private data class Mail(val id: String, val bucket: String, val kind: String, val kindName: String, val from: String,
                            val title: String, val summary: String, val received: String, val why: String, val label: String)

    private val MAIL = listOf(
        Mail("p01", "flag", "action", "Take-the-action", "trailclub.example", "Trail Club: Please confirm your Saturday spot",
            "Reply by Friday so we can plan the carpool.", "Sun Dec 20, 6:40 PM MYT (2:40 AM PT)", "rule: a request", ""),
        Mail("p02", "flag", "watch", "Watch list", "tickets.example", "Tickets Example: Presale code for Harbor Lights",
            "Your presale opens Tuesday at 10 AM.", "Sun Dec 20, 9:05 AM MYT (5:05 PM PT Sat)", "watch list", ""),
        Mail("p03", "archive", "newsletter", "Newsletters", "brief.example", "The Weekly Brief: rates, rents and AI",
            "This week: three charts on rents and a reading list.", "Mon Dec 21, 7:02 AM MYT (3:02 PM PT Sun)", "rule: label and archive", "PM OS/Newsletters"),
        Mail("p04", "archive", "newsletter", "Newsletters", "notes.example", "Design Notes #212",
            "Typography in small screens, and a teardown.", "Sun Dec 20, 10:15 AM MYT (6:15 PM PT Sat)", "rule: label and archive", "PM OS/Newsletters"),
        Mail("p05", "archive", "digest", "Digests", "city.example", "City events this weekend",
            "Markets, a night run and the lantern walk.", "Sat Dec 19, 4:44 PM MYT (12:44 AM PT)", "rule: label and archive", "PM OS/Digests"),
        Mail("p06", "label", "order", "Orders", "shop.example", "Shop Example: Your order has shipped",
            "Order 0000 is on its way.", "Sun Dec 20, 1:05 PM MYT (9:05 PM PT Sat)", "rule: label only", "PM OS/Orders"),
        Mail("p07", "label", "home-alert", "Home alerts", "cam.example", "Cam Example: Motion at the front door",
            "", "Sun Dec 20, 3:30 AM MYT (11:30 AM PT Sat)", "rule: label only", "PM OS/Home alerts"),
        Mail("p08", "label", "home-alert", "Home alerts", "cam.example", "Cam Example: Motion at the side gate",
            "", "Sat Dec 19, 11:10 PM MYT (7:10 AM PT)", "rule: label only", "PM OS/Home alerts"),
        Mail("p09", "file", "receipt", "Receipts", "cafe.example", "Cafe Example: Your receipt",
            "Thanks for your visit.", "Sat Dec 19, 8:20 AM MYT (4:20 PM PT Fri)", "rule: file the receipt", "PM OS/Receipts"),
        Mail("p10", "later", "travel", "Travel", "air.example", "Air Example: Your trip to Lisbon",
            "Check-in opens 24 hours before departure.", "Fri Dec 18, 6:00 PM MYT (2:00 AM PT)", "later stage: travel files", ""),
        Mail("p11", "leave", "other", "Other", "friend.example", "Sam: dinner next week?",
            "Are you around Thursday or Friday?", "Sun Dec 20, 8:00 PM MYT (4:00 AM PT)", "no rule", ""),
        Mail("p12", "leave", "security", "Security", "", "A security notice", "", "Sat Dec 19, 9:00 AM MYT (5:00 PM PT Fri)",
            "security mail stays where it is", ""),
    )

    private val BUCKETS = listOf(
        Triple("flag", "Shown to you", "These would reach you: requests, warnings, your watch list and people who may need a reply."),
        Triple("archive", "Label and archive", "These get their label and leave the Inbox once you say yes. Nothing is deleted."),
        Triple("label", "Label only", "These get a label and stay where they are."),
        Triple("file", "File the receipt", "Receipts. Filing stays off for now, so these are left as they are."),
        Triple("later", "Later stage", "These wait for a later stage, such as travel files."),
        Triple("leave", "Left alone", "Nothing happens to these."),
    )

    private val WANTS = linkedMapOf("flag" to "Show it to me", "archive" to "Label and archive",
        "label" to "Label only, keep it where it is", "leave" to "Leave it alone")

    private fun offline(context: Context) = java.io.File(context.filesDir, "preview-offline").exists()

    private fun covering(m: Mail): JSONObject? = marks[m.id] ?: marks.values.firstOrNull {
        it.optString("scope") == "sender" && m.from.isNotEmpty() && it.optString("from") == m.from
    }

    fun get(context: Context, path: String): JSONObject {
        if (offline(context)) throw java.io.IOException("preview offline")
        ctx = context
        if (path.startsWith(NudgesLogic.EMAIL)) return email(path)
        return if (path.startsWith(NudgesLogic.ITEMS)) items(path) else overview()
    }

    private fun old() = ctx?.let { oldFeed(it) } == true

    /** The whole email, invented: a few paragraphs, like the laptop's /api/nudges/email. */
    private fun email(path: String): JSONObject {
        val id = query(path)["id"].orEmpty()
        val m = MAIL.firstOrNull { it.id == id } ?: throw java.io.IOException("not found")
        if (m.kind == "security") return JSONObject().put("id", id).put("body", "").put("hidden", "This is security mail, so it isn't shown here. Open it in Gmail to read it.")
        val body = when (m.id) {
            "p01" -> "Hi there,\n\nWe have 14 people signed up for Saturday's ridge loop, and room for 16. Please confirm your spot by Friday 6 PM so we can plan the carpool.\n\nMeet at the north lot at 7:15 AM. We leave at 7:30 sharp. Bring 2 litres of water, a light jacket and lunch. The trail is 11 km with 600 m of climbing, and we'll be back by 2 PM.\n\nIf you can drive, reply with how many seats you have. If you need a ride, say which part of town you're coming from.\n\nSee you on the trail,\nMaya, Trail Club"
            else -> "${m.summary}\n\nThis is the rest of the email, invented for the preview. It runs to a few paragraphs so the whole text can be read here without leaving the tab.\n\nThanks,\nThe ${m.from} team"
        }
        return JSONObject().put("id", id).put("body", body).put("cut", false).put("hidden", "")
            .put("link", link(m)).put("web_link", "https://mail.google.com/mail/u/0/#all/${m.id}")
    }

    private fun link(m: Mail) = "https://mail.google.com/mail/mu/mp/?authuser=owner@example.com#cv/All%20Mail/${m.id}"

    private val NEXT = mapOf(
        "flag" to "it stays in your Inbox, and PM OS shows it to you.",
        "archive" to "once you say yes to labels and archive, it gets its label and leaves the Inbox. Nothing is deleted.",
        "label" to "once you say yes to labels and archive, it gets its label and stays in the Inbox.",
        "file" to "nothing for now: filing receipts stays off.",
        "later" to "nothing for now: this kind waits for a later stage.",
        "leave" to "nothing. PM OS leaves it alone.")
    private val OUTCOME = mapOf(
        "flag" to "Marks it Wrong: PM OS should show this to you. Nothing changes in Gmail now.",
        "archive" to "Marks it Wrong: label it and take it out of the Inbox once labels are on.",
        "label" to "Marks it Wrong: label it but keep it in the Inbox.",
        "leave" to "Marks it Wrong: PM OS should leave it alone. The labels run skips it.")

    /** The card, as nudge_tab.brief_for builds it. */
    private fun brief(m: Mail, pending: Boolean): JSONObject {
        val where = BUCKETS.first { it.first == m.bucket }.second
        val happened = JSONArray().put("**Came:** ${m.received}.").put("**Your rules:** put it in $where, ${m.why}.")
        if (m.label.isNotEmpty()) happened.put("**Label:** ${m.label}.")
        val options = JSONArray().put(JSONObject().put("key", "ok").put("label", "Looks right").put("outcome", "Nothing to do. It stays as your rules have it."))
        WANTS.filterKeys { it != m.bucket }.forEach { (k, v) -> options.put(JSONObject().put("key", k).put("label", v).put("outcome", OUTCOME[k])) }
        options.put(JSONObject().put("key", "own").put("label", "Something else")
            .put("outcome", "Say in your own words what should happen. A nudges worker acts on it or learns from it."))
        val summary = when {
            pending -> "PM OS is still reading this email from Gmail. It fills in on its own."
            m.id == "p01" -> "Trail Club has 14 of 16 places taken for Saturday's ridge loop and asks you to confirm by Friday 6 PM, and to say if you can drive."
            m.summary.isEmpty() -> "Gmail gives no preview for this one. Read it under Details, or open it in Gmail."
            else -> m.summary
        }
        return JSONObject().put("title", m.title).put("summary", summary).put("happened", happened)
            .put("next", "**Then:** ${NEXT[m.bucket]}").put("verbatim", "").put("options", options)
            .put("details", "- **From:** someone@${m.from}\n- **Kind:** ${m.kindName}\n- **Why here:** ${m.why}").put("shaped", true)
    }

    private val CHATS = listOf(
        Triple("chat-0a1b2c3d4e5f6071", "Question in a chat", "Maya asked you something on WhatsApp. Open the chat to answer."),
        Triple("chat-1b2c3d4e5f607182", "Missed call", "You missed a WhatsApp call from Sam. Call back or reply."))

    private fun chats(): JSONObject {
        val arr = JSONArray()
        CHATS.forEachIndexed { n, (id, lead, body) ->
            val brief = JSONObject().put("title", lead).put("summary", body)
                .put("happened", JSONArray().put("**Noticed:** Mon Dec 21, ${if (n == 0) "8:40" else "7:55"} AM MYT (${if (n == 0) "4:40" else "3:55"} PM PT Sun).")
                    .put("**Review mode:** logged only while nudges are in review mode, so nothing pushed."))
                .put("next", if (n == 0) "**Then:** open the chat to answer." else "**Then:** call back or reply.").put("verbatim", "")
                .put("options", JSONArray().put(JSONObject().put("key", "ok").put("label", "Useful").put("outcome", "Keeps this kind of nudge as it is."))
                    .put(JSONObject().put("key", "own").put("label", "Something else")
                        .put("outcome", "Say in your own words what should happen. A nudges worker acts on it or learns from it.")))
                .put("details", "- The message itself is never stored or shown here: a nudge carries fixed wording, and a name only from your own close-contact list.")
            arr.put(JSONObject().put("id", id).put("kind", if (n == 0) "feed-ask" else "feed-call").put("kind_name", if (n == 0) "Questions" else "Missed calls")
                .put("title", lead).put("summary", body).put("received", "Mon Dec 21, ${if (n == 0) "8:40" else "7:55"} AM MYT").put("link", "")
                .put("brief", brief).put("answered", answers[id]?.let { JSONObject().put("text", it).put("at", "x") } ?: JSONObject.NULL))
        }
        return JSONObject().put("hours", 48).put("total", arr.length()).put("items", arr)
    }

    private fun sources(): JSONArray = JSONArray()
        .put(JSONObject().put("source", "gmail").put("name", "Gmail").put("on", true).put("line", "Your Inbox."))
        .put(JSONObject().put("source", "whatsapp").put("name", "WhatsApp").put("on", true)
            .put("line", "Read through the phone feed. Chats that need you show here, never the message itself."))
        .put(JSONObject().put("source", "messages").put("name", "Messages").put("on", false).put("fix", "phone_feed")
            .put("line", "Not read yet. Messages is not switched on in the phone feed on Pixel. Turn it on in Switchboard, Settings, Phone feed."))

    private fun overview(): JSONObject {
        val buckets = JSONArray()
        for ((b, name, help) in BUCKETS) {
            val mine = MAIL.filter { it.bucket == b }
            val kinds = JSONArray()
            mine.groupBy { it.kind }.entries.sortedByDescending { it.value.size }.forEach { (k, v) ->
                kinds.put(JSONObject().put("kind", k).put("name", v.first().kindName).put("count", v.size))
            }
            buckets.put(JSONObject().put("bucket", b).put("name", name).put("help", help).put("count", mine.size)
                .put("wrong", mine.count { covering(it) != null }).put("kinds", kinds))
        }
        // 1.9.3: Done today, sent last like any later bucket; the app draws it first (rt-653a6d27828a).
        val done = MAIL.filter { it.bucket == "archive" }
        buckets.put(JSONObject().put("bucket", "done").put("name", "Done today").put("done", true)
            .put("help", "Your ${done.size} Inbox emails, handled for real in Gmail: ${done.size} done, 0 left for you. Open any one to bring it back or type what to do.")
            .put("count", done.size).put("wrong", 0)
            .put("kinds", JSONArray().put(JSONObject().put("kind", "archive").put("name", "Digest").put("count", done.size))))
        val skipped = MAIL.filter { it.bucket in setOf("archive", "label") && covering(it) != null }
        val (archive, label) = counts()
        val ask = JSONObject().put("key", "labels").put("title", "Turn on labels and archive").put("button", "Turn on labels and archive")
            .put("body", "PM OS labels your mail by rule, and archives the kinds you said to archive, for new mail and this " +
                "backlog. Nothing else turns on: no pushes, no filing, no replies. Emails you marked Wrong here are " +
                "skipped, and every email can be put back.")
            .put("run_at", RUN_AT).put("archive", archive).put("label", label).put("skipped", skipped.size).put("total", MAIL.size)
        if (approved) ask.put("state", "sent").put("line", "You said yes Mon Dec 21, 9:20 AM MYT (5:20 PM PT Sun). CoS is turning it on.")
        else ask.put("state", "open").put("line", "$archive to label and archive, $label to label only" +
            (if (skipped.isNotEmpty()) ", ${skipped.size} you marked Wrong are skipped" else "") + ".")
        val backlog = JSONObject().put("run_at", RUN_AT).put("run_line", "Checked Mon Dec 21, 9:10 AM MYT (5:10 PM PT Sun), ${MAIL.size} emails")
            .put("status", "done").put("query", "in:inbox").put("found", MAIL.size).put("more", false).put("total", MAIL.size)
            .put("note", "Nothing has changed in Gmail. This shows what your rules would do.").put("buckets", buckets)
        if (old()) backlog.put("note", "Nothing has changed in Gmail. This shows what your rules would do.")
        else backlog.put("note", "Nothing has changed in Gmail. This shows what your rules would do. Messages is not read yet: turn it on in Settings, Phone feed.")
            .put("plain_note", "Nothing has changed in Gmail. This shows what your rules would do.")
        val out = JSONObject().put("protocol", if (old()) 1 else 2).put("segments", JSONArray().put("backlog")).put("backlog", backlog)
            .put("asks", JSONArray().put(ask))
            .put("wants", JSONArray().apply { WANTS.forEach { (k, v) -> put(JSONObject().put("want", k).put("name", v)) } })
            .put("scopes", JSONArray().put(JSONObject().put("scope", "email").put("name", "Just this email"))
                .put(JSONObject().put("scope", "sender").put("name", "Every email from this sender")))
        if (!old()) out.put("sources", sources()).put("chats", chats())
        out.put("version", Integer.toHexString((backlog.toString() + ask.toString() + marks.toString() + answers.toString()).hashCode()))
        return out
    }

    private fun query(path: String): Map<String, String> = path.substringAfter('?', "").split('&').filter { '=' in it }
        .associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun items(path: String): JSONObject {
        val q = query(path)
        val bucket = q["bucket"].orEmpty()
        val kind = q["kind"].orEmpty()
        asks++
        val rows = MAIL.filter { it.bucket == (if (bucket == "done") "archive" else bucket) && (kind.isEmpty() || it.kind == kind || bucket == "done") }
        val arr = JSONArray()
        var pending = 0
        for (m in rows) {
            val isPending = m.id == "p05" && asks <= 2   // one email is still being read for the first two asks
            if (isPending) pending++
            val mark = covering(m)
            arr.put(JSONObject().put("id", m.id).put("kind", m.kind).put("kind_name", m.kindName).put("bucket", m.bucket)
                .put("label", m.label).put("why", m.why).put("received", m.received)
                .put("title", if (isPending) "An email from ${m.from}" else m.title)
                .put("summary", if (isPending) "" else m.summary).put("meta", "From someone@${m.from}")
                .put("link", if (old()) "https://mail.google.com/mail/u/0/#all/${m.id}" else link(m)).put("pending", isPending).put("from", m.from)
                .put("sensitive", m.kind == "security")
                .put("wrong", if (mark == null) JSONObject.NULL else JSONObject().put("want", mark.optString("want"))
                    .put("want_name", WANTS[mark.optString("want")] ?: "").put("scope", mark.optString("scope"))
                    .put("note", mark.optString("note")).put("own", mark.optString("id") == m.id)))
            if (!old()) arr.getJSONObject(arr.length() - 1).put("brief", brief(m, isPending)).put("readable", m.kind != "security")
                .put("web_link", "https://mail.google.com/mail/u/0/#all/${m.id}")
                .put("answered", answers[m.id]?.let { JSONObject().put("text", it).put("at", "x") } ?: JSONObject.NULL)
        }
        return JSONObject().put("bucket", bucket).put("name", BUCKETS.firstOrNull { it.first == bucket }?.second ?: "Done today").put("kind", kind)
            .put("offset", 0).put("total", rows.size).put("next", JSONObject.NULL).put("pending", pending).put("run_at", RUN_AT)
            .put("items", arr).put("version", Integer.toHexString(arr.toString().hashCode()))
    }

    /** Archive, label and skipped counts for the ask, as nudge_tab.labels_ask works them out. */
    private fun counts(): Triple<Int, Int, Int> = Triple(
        MAIL.count { it.bucket == "archive" && covering(it) == null },
        MAIL.count { it.bucket == "label" && covering(it) == null },
        MAIL.count { it.bucket in setOf("archive", "label") && covering(it) != null })

    fun post(context: Context, path: String, body: JSONObject): Pair<Int, JSONObject> {
        if (offline(context)) throw java.io.IOException("preview offline")
        return when (path) {
            NudgesLogic.WRONG -> {
                val id = body.optString("id")
                val m = MAIL.firstOrNull { it.id == id } ?: return 404 to JSONObject().put("ok", false).put("error", "not in the backlog run")
                if (body.optBoolean("clear")) {
                    marks.entries.removeAll { it.key == id || (it.value.optString("scope") == "sender" && m.from.isNotEmpty() && it.value.optString("from") == m.from) }
                    200 to JSONObject().put("ok", true).put("state", "cleared")
                } else {
                    val want = body.optString("want")
                    if (want !in WANTS) return 400 to JSONObject().put("ok", false).put("error", "unknown want")
                    marks[id] = JSONObject().put("id", id).put("want", want).put("scope", body.optString("scope", "email"))
                        .put("note", body.optString("note")).put("from", m.from)
                    200 to JSONObject().put("ok", true).put("state", "recorded")
                }
            }
            NudgesLogic.APPROVE -> {
                if (body.optString("run_at") != RUN_AT) return 409 to JSONObject().put("ok", false)
                    .put("error", "the backlog was checked again since you opened it, so look it over again")
                val (archive, label, skipped) = counts()
                if (body.has("archive") && (body.optInt("archive") != archive || body.optInt("label") != label ||
                        body.optInt("skipped") != skipped)) return 409 to JSONObject().put("ok", false)
                    .put("error", "the counts changed since you looked, so look them over again")
                approved = true
                200 to JSONObject().put("ok", true).put("state", "sent").put("at", "2026-12-21T01:20:00Z")
            }
            NudgesLogic.ANSWER -> {
                val id = body.optString("id")
                if (MAIL.none { it.id == id } && CHATS.none { it.first == id }) return 404 to JSONObject().put("ok", false)
                    .put("error", "that nudge is no longer here, so pull down to see the latest")
                answers[id] = body.optString("text")
                200 to JSONObject().put("ok", true).put("state", "recorded").put("cos", "parked")
            }
            else -> 404 to JSONObject()
        }
    }
}
