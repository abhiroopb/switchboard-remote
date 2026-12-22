package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject

/** Invented emails and drafts for the preview build only (2.0.0, rt-31cfdc5bba6f). Nobody here is real. */
object MailPreview {
    private var dropped = mutableSetOf<String>()
    private val changed = mutableMapOf<String, String>()

    fun get(path: String): JSONObject = when {
        path.startsWith(DraftLogic.LIST) -> drafts()
        path.contains("hidden") -> JSONObject().put("ok", true).put("title", "A money notice").put("who", "").put("when", "2026-12-21T09:10:00+00:00")
            .put("body", "").put("link", "https://mail.google.com/mail/u/0/#all/0000000000000002")
            .put("hidden", "This looks like bank, sign-in or other private mail, so it isn't shown here. Open it in Gmail to read it.")
        else -> JSONObject().put("ok", true).put("title", "Shed measurements").put("who", "Pat Invented").put("when", "2026-12-21T08:05:00+00:00")
            .put("files", JSONArray().put("shed-plan.pdf")).put("link", "https://mail.google.com/mail/u/0/#all/0000000000000001").put("hidden", "")
            .put("body", "Hi Abhi,\n\nThe shed is 2.4 by 1.8 meters. Does Saturday morning work for a first look?\n\n" +
                "The plan is at https://shed.example/plan and my number is on it.\n\nThanks,\nPat")
    }

    private fun draft(id: String, title: String, project: String, to: String, name: String, subject: String, body: String) = JSONObject()
        .put("id", id).put("title", title).put("project", project).put("surface", "email").put("account", "Your Gmail")
        .put("to", to).put("to_name", name).put("cc", "").put("bcc", "").put("subject", subject).put("body", changed[id] ?: body)
        .put("hidden", "").put("changed", id in changed).put("yours_to_send", false).put("fingerprint", "preview")
        .put("missing", if (to.isEmpty()) JSONArray().put("address") else JSONArray()).put("parked_at", "2026-12-21T10:00:00+00:00")

    private fun drafts(): JSONObject {
        val all = listOf(
            draft("p1", "Reply to Pat about the shed", "Garden Shed", "pat@shed.example", "Pat Invented", "Re: Shed measurements",
                "Hi Pat,\n\nSaturday at 10 works. I'll bring the tape measure.\n\nAbhi"),
            draft("p2", "Ask the library to extend a loan", "Reading List", "", "The library desk", "A longer loan",
                "Hello,\n\nCould I keep the atlas for two more weeks?\n\nThanks,\nAbhi"))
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
