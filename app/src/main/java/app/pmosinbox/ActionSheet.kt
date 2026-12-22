package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import org.json.JSONObject

/**
 * The buttons that fit one item, and what happens when he taps one (Switchboard 2.0.0, part 10, rt-624f8eaf02a3). Abhi,
 * Tue Dec 22 2026: "You'll need to be smart about what buttons to use as we can't anticipate all use cases". The laptop
 * picks two or three from its fixed set and names them; this shows them, asks for words when one needs them, and always
 * ends with Something else. The Today sheet and the Handled screen both use it, so a button means the same in either.
 *
 * Nothing here sends to another person, and no button is made from what an email says.
 */
class ActionSheet(private val host: MainActivity, private val where: Where) {

    interface Where {
        /** Where its messages show. */
        val anchor: View
        /** Only the saved list is up, and the laptop has not failed to answer yet. */
        val stale: Boolean
        /** Draw the buttons again (one went on its way, or came back). */
        fun changed()
        /** Ask the laptop for the list again. */
        fun ask()
    }

    /** One of the laptop's buttons, outlined. `ask` is called when it needs his words first. */
    fun button(i: TodayItem, b: TodayLogic.Button, tone: TodayLook.Tone, sp: Float, filled: Boolean = false, minDp: Int = 48,
               ask: (TodayLogic.Button) -> Unit): View =
        TodayLook.button(host, b.label, tone, filled = filled, sp = sp, minDp = minDp) {
            if (b.asks.isNotEmpty()) ask(b) else run(i, b, "")
        }.apply { alpha = if (tag(i, b) in busy) 0.5f else 1f }

    /** Buttons side by side, wrapped onto as many lines as they need. */
    fun flow(views: List<View>): View = Ui.FlowRow(host, Ui.dp(host, 8), end = false).apply {
        for (v in views) addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun tag(i: TodayItem, b: TodayLogic.Button) = "${i.key} ${b.id}"

    /** The same ask already waits on the phone. */
    private fun heldAlready(i: TodayItem, b: TodayLogic.Button, text: String): Boolean = host.outbox.all().any {
        it.waiting && it.path == TodayApi.ACTION && it.body.optString("id") == i.key && it.body.optString("action") == b.id &&
            it.body.optString("text") == text
    }

    /**
     * Sends one button. It says what came of it, with Undo only when the laptop named a real way back. Only his typed
     * words may wait on the phone while the laptop is away: a button such as "That was me" is about the item as it is
     * right now, so it goes at once or not at all (security review). `back` puts his words in the box again.
     */
    fun run(i: TodayItem, b: TodayLogic.Button, text: String, undoing: Boolean = false, back: () -> Unit = {}) {
        val tag = tag(i, b)
        // The screen may be built again (dark mode) or closed before the reply. His words are still kept: held, or back in
        // their draft, which the next screen reads. Only the messages need a screen (code review).
        fun tell(line: String) { if (!host.isFinishing && !host.isDestroyed) host.snack(where.anchor, line) }
        fun no(line: String) { back(); tell(line) }
        if (where.stale) { no(InboxCache.WAIT_FOR_LIVE); return }
        if (tag in busy) { back(); return }
        if (heldAlready(i, b, text)) { no("That already waits on the phone. It goes when the laptop is back."); return }
        CardAnswers.buzz(where.anchor)
        val tap = CardAnswers.now(host)
        val body = JSONObject().put("id", i.key).put("key", i.key).put("action", b.id).put("text", text).put("client_id", TodayTab.newId())
        // The version he was looking at, so the laptop can refuse a tap on an item that changed. An undo is about what
        // was just done, and that changed the item.
        if (!undoing) body.put("version", i.version)
        fun away(asked: Boolean) {
            when (TodayLogic.away(typed = text.isNotEmpty(), asked = asked)) {
                TodayLogic.Away.HOLD -> {
                    val why = host.outbox.hold("today", TodayApi.ACTION, body, "${b.label}: ${i.title.take(80)}", "text", tap = tap)
                    if (why != null) no(why) else tell(HELD)
                }
                TodayLogic.Away.NOT_DONE -> no("The laptop is out of reach, so nothing was done. Try again when it is back.")
                TodayLogic.Away.UNKNOWN -> no("The laptop didn't answer, so it may or may not be done. Look again before you tap.")
            }
        }
        // Words keep their place behind what already waits. A button never waits, so only a laptop out of reach stops it.
        if (if (text.isEmpty()) host.outbox.unreachable() else host.outbox.holdFirst()) { away(asked = false); return }
        busy.add(tag)
        where.changed()
        host.snack(where.anchor, "${b.label}…")
        Thread {
            val (code, json) = try { host.api.postJson(TodayApi.ACTION, CardAnswers.timed(host, TodayApi.ACTION, body, tap), timeoutS = 30) }
                catch (e: Api.Unpaired) { -1 to JSONObject() } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                busy.remove(tag)
                val said = TodayApi.said(json)
                val undo = TodayLogic.Button(json.optString("undo"), json.optString("undo_label").ifBlank { "Undo" })
                when {
                    code == 0 -> away(asked = true)
                    code == -1 -> no("Not paired. Open Settings and pick Pair again.")
                    // An error page too: queued, it would hold up everything behind it (code review).
                    code !in 200..299 -> no(said.ifBlank { "Not done (HTTP $code)." })
                    host.isFinishing || host.isDestroyed -> {}
                    undo.id.isNotEmpty() -> host.snackAction(where.anchor, said.ifBlank { "Done: ${b.label}." }, undo.label.take(24), 8000) {
                        run(i, undo, "", undoing = true) }
                    else -> tell(said.ifBlank { "Done: ${b.label}." })
                }
                if (host.isFinishing || host.isDestroyed) return@runOnUiThread
                where.changed()
                where.ask()
            }
        }.start()
    }

    private companion object {
        /** Buttons on their way, for the whole app: a screen built again must not send one a second time. Main thread. */
        val busy = HashSet<String>()
    }
}
