package app.pmosinbox

import android.view.View
import org.json.JSONArray
import org.json.JSONObject

/**
 * One message or slash command, typed into a wmux pane by the laptop (POST /api/wmux/send, 1.9.5, rt-e87e75e00c7f), and
 * the questions the laptop asks first: a command that ends a session, or a pane that is showing a question. The yes is
 * his tap on a dialog drawn by the app, never by the wmux page. Used by the wmux tab, and by CoS for slash commands.
 */
class PaneSend(private val host: MainActivity) {

    /** `surface` is a pane id, or "cos". `done` runs on the main thread, once. */
    fun go(surface: String, text: String, imageIds: List<String>, clientId: String, secret: Boolean = false,
           done: (WmuxLogic.Sent) -> Unit) = post(surface, text, imageIds, clientId, secret, emptySet(), "", done)

    /** `secret`: typed at a password prompt, so the laptop types it nowhere else. */
    private fun post(surface: String, text: String, imageIds: List<String>, clientId: String, secret: Boolean, yes: Set<String>,
                     proof: String, done: (WmuxLogic.Sent) -> Unit) {
        Thread {
            val answer = try {
                val body = JSONObject().put("surface", surface).put("text", text).put("client_id", clientId)
                if (imageIds.isNotEmpty()) body.put("images", JSONArray(imageIds))
                if (secret) body.put("secret", true)
                if (yes.isNotEmpty()) body.put("confirm", JSONArray(yes.toList())).put("proof", proof)
                val (code, json) = host.api.postJson("/api/wmux/send", body, 25)
                WmuxLogic.sent(code, json::optString)
            } catch (e: Exception) {
                WmuxLogic.lost(e)
            }
            host.runOnUiThread {
                if (answer !is WmuxLogic.Sent.Ask) { done(answer); return@runOnUiThread }
                if (isOpen(host)) {   // from a key, or from the other tab: this one would cover it
                    done(WmuxLogic.Sent.Back("Answer the question on screen first."))
                    return@runOnUiThread
                }
                // The same question again means the pane changed after his yes. A second dialog in the same spot could
                // take a tap meant for the first, so he starts over.
                if (answer.reason in yes) { done(WmuxLogic.Sent.Back(WmuxLogic.MOVED_ON)); return@runOnUiThread }
                ask(host, answer) { ok ->
                    if (ok) post(surface, text, imageIds, ChatLogic.newClientId(), secret, yes + answer.reason, answer.proof, done)
                    else done(WmuxLogic.Sent.Back("Not sent."))
                }
            }
        }.start()
    }

    companion object {
        /** The activity whose question is open: one at a time across the wmux and CoS tabs. Main thread only. */
        private var open: java.lang.ref.WeakReference<MainActivity>? = null
        private fun isOpen(host: MainActivity) = open?.get() === host

        /** The laptop's question as a dialog. Closing it any way but the yes button is a no. */
        fun ask(host: MainActivity, q: WmuxLogic.Sent.Ask, answer: (Boolean) -> Unit) {
            if (isOpen(host) || !host.canShowDialog()) { answer(false); return }
            open = java.lang.ref.WeakReference(host)
            var yes = false
            val pal = Palette(host)
            val words = Ui.text(host, q.text, 14f, pal.ink).apply {
                if (q.reason != "ends" && q.reason != "stop") typeface = android.graphics.Typeface.MONOSPACE   // the pane's own words
                setPadding(Ui.dp(host, 24), Ui.dp(host, 12), Ui.dp(host, 24), 0)
                setTextIsSelectable(false)
            }
            host.track(com.google.android.material.dialog.MaterialAlertDialogBuilder(host)
                .setTitle(q.title)
                .setView(android.widget.ScrollView(host).apply { addView(words as View) })
                .setPositiveButton(q.yes) { _, _ -> yes = true }
                .setNegativeButton("Cancel", null)
                .create()) { open = null; answer(yes) }.show()
        }
    }
}
