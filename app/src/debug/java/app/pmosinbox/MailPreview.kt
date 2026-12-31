package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject

/** Invented emails and drafts for the preview build only (2.0.0, rt-31cfdc5bba6f). Nobody here is real, and nothing sends.
 *
 * files/today-variant "send-refused" and "send-unknown" pick what comes of a send, "send-old" gives an approval of one
 * minute, "send-long" a long email, "send-cc" one with two more people on it, "send-found" one the Sent folder turns out to
 * hold, "send-going" one that is on its way. A new key is let in on the second look, as if CoS had said yes. */
object MailPreview {
    private var dropped = mutableSetOf<String>()
    private val changed = mutableMapOf<String, String>()

    private var code = ""
    private var looks = 0
    private fun variant(app: android.content.Context) =
        try { java.io.File(app.filesDir, "today-variant").readText().trim() } catch (e: Exception) { "" }

    /** GET /api/today/send and /sent. */
    private fun look(app: android.content.Context, path: String): JSONObject {
        val v = variant(app)
        if (path.startsWith("/api/today/sent") && v == "send-found") return JSONObject().put("ok", true).put("state", "sent").put("rows", JSONArray())
            .put("message", "It's in your Sent folder, so it went out. You can drop the draft.")
        if (path.startsWith("/api/today/sent")) return JSONObject().put("ok", true).put("state", "missing")
            .put("message", "It isn't in your Sent folder yet. Gmail can take a few minutes, so check again before you do anything else. Other emails you sent to pat@shed.example since the draft was made:")
            .put("rows", JSONArray().put(JSONObject().put("subject", "Re: Parking").put("at", 1797840000000L).put("same", false)))
        val waits = code.isNotEmpty() && looks++ < 1
        if (code.isEmpty() || waits) throw Api.Failed("HTTP 409", 409, JSONObject().put("ok", false).put("key", if (waits) "waiting" else "none")
            .put("code", code).put("message", "This phone isn't set up to send yet."))
        if (v == "send-going") throw Api.Failed("HTTP 409", 409, JSONObject().put("ok", false).put("state", "going").put("message", "Give it a minute, then look again."))
        val d = drafts().getJSONArray("drafts").getJSONObject(0)
        val body = d.getString("body") + if (v == "send-long") "\n\n" + "One more line about the shed, its door and its roof.\n".repeat(60).trim() else ""
        val fields = JSONObject().put("from", "me@preview.example").put("links", "").put("attachments", "").put("body", body)
        listOf("to", "cc", "bcc", "subject").forEach { fields.put(it, d.getString(it)) }
        if (v == "send-cc") fields.put("cc", "lee.marsh@shed.example, ines@garden.example")
        return JSONObject().put("ok", true).put("key", "ready").put("draft", d.getString("id")).put("nonce", "preview-" + System.nanoTime() + "-0123456789")
            .put("reply_to", "m1").put("fields", fields).put("minutes", if (v == "send-old") 1 else 10)
            .put("note", "You haven't written to pat@shed.example before.")
            .put("answers", JSONObject().put("from", "Pat Invented").put("subject", "Shed measurements").put("date", "Mon, 21 Dec 2026"))
    }

    fun send(app: android.content.Context, path: String, body: JSONObject): Pair<Int, JSONObject> {
        if (path == SendLogic.KEY) {
            code = SendLogic.code(body.optString("public"))
            looks = 0
            return 200 to JSONObject().put("ok", true).put("key", "waiting").put("code", code)
        }
        Thread.sleep(1500)
        return when (variant(app)) {
            "send-refused" -> 409 to JSONObject().put("ok", false).put("message", "The draft changed since you opened it. Look at it again first. This tap sent nothing.")
            "send-unknown", "send-found" -> 409 to JSONObject().put("ok", false).put("state", "unknown").put("message", "Gmail didn't say whether it went out.")
            else -> { dropped.add(body.optString("id")); 200 to JSONObject().put("ok", true).put("state", "sent").put("message", "Sent.") }
        }
    }

    fun get(path: String, app: android.content.Context): JSONObject = when {
        path.startsWith("/api/today/sen") -> look(app, path)
        path.startsWith(DraftLogic.LIST) -> drafts()
        // An email takes a moment, so "loading" shows, and with no laptop it fails, so "try again" does.
        variant(app).also { Thread.sleep(1500) } == "offline" -> throw java.net.ConnectException("preview: no laptop")
        path.contains("signin") && variant(app) != "shown" -> throw Api.Failed("HTTP 409", 409, JSONObject().put("ok", false).put("message", "Gmail could not be read just now. Try again, or open it in Gmail."))
        path.contains("order") -> JSONObject().put("ok", true).put("title", "Your order from Fern and Kettle").put("who", "Fern and Kettle (kettle.example)")
            .put("when", "2026-12-21T08:05:00+00:00").put("link", "https://mail.google.com/mail/u/0/#all/0000000000000003").put("hidden", "")
            .put("body", (if (variant(app) == "shown") "Your sign-in code:\n\nQWJK-PLMN\n\n" else "") + "Hi there,\n\nThanks for your order.\n\n" +
                (1..40).joinToString("\n\n") { "$it. Invented line about the coffee, how it was roasted and when to drink it. It runs on so the email is a long one." } + "\n\nFern and Kettle")
        path.contains("hidden") || path.contains("statement") -> JSONObject().put("ok", true).put("title", "A money notice").put("who", "").put("when", "2026-12-21T09:10:00+00:00")
            .put("body", "").put("link", "https://mail.google.com/mail/u/0/#all/0000000000000002")
            .put("hidden", "This looks like bank, sign-in or other private mail, so it isn't shown here. Open it in Gmail to read it.")
        else -> JSONObject().put("ok", true).put("title", "Shed measurements").put("who", "Pat Invented").put("when", "2026-12-21T08:05:00+00:00")
            .put("files", JSONArray().put("shed-plan.pdf")).put("link", "https://mail.google.com/mail/u/0/#all/0000000000000001").put("hidden", "")
            .put("body", "Hi there,\n\nThe shed is 2.4 by 1.8 meters. Does Saturday morning work for a first look?\n\n" +
                "The plan is at https://shed.example/plan and my number is on it.\n\nThanks,\nPat")
    }

    private fun draft(id: String, title: String, project: String, to: String, name: String, subject: String, body: String) = JSONObject()
        .put("id", id).put("title", title).put("project", project).put("surface", "email").put("account", "Your Gmail")
        .put("to", to).put("to_name", name).put("cc", "").put("bcc", "").put("subject", subject).put("body", changed[id] ?: body)
        .put("hidden", "").put("changed", id in changed).put("yours_to_send", false).put("can_send", to.isNotEmpty()).put("fingerprint", "preview")
        .put("missing", if (to.isEmpty()) JSONArray().put("address") else JSONArray()).put("parked_at", "2026-12-21T10:00:00+00:00")
        .put("at", "2026-12-21T10:00:00+00:00").put("kind", if (id == "g1") "gmail" else "switchboard")

    private fun drafts(): JSONObject {
        val all = listOf(
            draft("p1", "Reply to Pat about the shed", "Garden Shed", "pat@shed.example", "Pat Invented", "Re: Shed measurements",
                "Hi Pat,\n\nSaturday at 10 works. I'll bring the tape measure.\n\nRobin")
                .put("note", "Goes to pat@shed.example only. 2 others on the email won't get it."),
            draft("p2", "Ask the library to extend a loan", "Reading List", "", "The library desk", "A longer loan",
                "Hello,\n\nCould I keep the atlas for two more weeks?\n\nThanks,\nRobin"),
            draft("g1", "Ask about the north bed hose", "Garden Watering", "ines@garden.example", "Ines Invented", "The hose",
                "Hi Ines,\n\nIs the long hose free this weekend?\n\nRobin").put("can_send", false)
                .put("files", JSONArray().put("hose-map.pdf")).put("gmail", JSONObject().put("draft", "r-1").put("message", "00000000000000d1").put("thread", "00000000000000d1")))
        return JSONObject().put("line", "Nothing is sent from this page.").put("drafts", JSONArray(all.filter { it.optString("id") !in dropped }))
    }

    fun post(body: JSONObject): Pair<Int, JSONObject> {
        val id = body.optString("id")
        val said = when (body.optString("do")) {
            "drop" -> { dropped.add(id); JSONObject().put("message", "Dropped.").put("undo", "keep").put("undo_label", "Undo") }
            "keep" -> { dropped.remove(id); JSONObject().put("message", "It's back.") }
            "change" -> { changed[id] = body.optString("text"); JSONObject().put("message", "Saved.") }
            else -> JSONObject().put("message", "A worker has it.")
        }
        return 200 to said.put("ok", true)
    }
}
