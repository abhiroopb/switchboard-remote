package app.pmosinbox

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import org.json.JSONObject

/**
 * The buttons that fit one item, and what happens when he taps one (Switchboard 2.0.0, part 10, rt-624f8eaf02a3). Abhi,
 * Tue Dec 22 2026: "You'll need to be smart about what buttons to use as we can't anticipate all use cases". The laptop
 * picks two or three from its fixed set and names them; this shows them and asks for words when one needs them.
 * Something else is the box under them. The Today sheet and the Handled screen both use it, so a button means the same in either.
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
        /** Which page it is, so a message finds the same one after the screen is built again. */
        val page: String
        /** This tap finished the item, so it leaves its page now. */
        fun left(i: TodayItem)
        /** It was not saved after all: the item is on its page again, with why. */
        fun back(i: TodayItem, line: String)
    }

    /** One of the laptop's buttons. `ask` is called when it needs his words first. */
    fun button(i: TodayItem, b: TodayLogic.Button, tone: TodayLook.Tone, sp: Float, filled: Boolean = false, minDp: Int = 48,
               ask: (TodayLogic.Button) -> Unit): View =
        TodayLook.button(host, b.label, tone, filled = filled, sp = sp, minDp = minDp) {
            if (b.asks.isNotEmpty()) ask(b) else run(i, b, "")
        }.apply { alpha = if (tag(i, b) in busy) 0.5f else 1f }

    /** Second buttons in the one grid: two equal halves to a line. */
    fun flow(views: List<View>): View = TodayLook.Grid(host, Ui.dp(host, 8)).apply { for (v in views) addView(v) }

    init { live.removeAll { it.get()?.up != true }; live.add(java.lang.ref.WeakReference(this)) }
    private val up get() = !host.isFinishing && !host.isDestroyed
    /** This page, or the one that took its place when the screen was built again (dark mode). */
    private fun here(): ActionSheet? = if (up) this else live.mapNotNull { it.get() }.filter { it.up }.let { all -> all.lastOrNull { it.where.page == where.page } ?: all.lastOrNull() }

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
        fun tell(line: String) { here()?.let { it.host.snack(it.where.anchor, line) } }
        val leaves = !undoing && TodayLogic.leaves(b.id, text.isNotEmpty(), i.row.tier == TodayLogic.Tier.HANDLED)
        var mine: Gone? = null   // what this tap took off the page, never what another button did (code review)
        // `sure`: it was not saved. With no answer at all it may have been, and the line says that instead.
        fun no(line: String, sure: Boolean = true) {
            back()
            if (mine != null && gone[i.key] === mine) {
                gone.remove(i.key)
                here()?.where?.back(i, if (sure) "Not saved. $line" else line)
            }
            tell(if (undoing && sure) "Not undone, so your answer stands. $line" else line)
        }
        if (where.stale) { no(InboxCache.WAIT_FOR_LIVE); return }
        if (tag in busy || (!undoing && hides(i))) { back(); return }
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
                TodayLogic.Away.UNKNOWN -> no("The laptop didn't answer, so it may or may not be done. Look again before you tap.", sure = false)
            }
        }
        // Words keep their place behind what already waits. A button never waits, so only a laptop out of reach stops it.
        if (if (text.isEmpty()) host.outbox.unreachable() else host.outbox.holdFirst()) { away(asked = false); return }
        busy.add(tag)
        // The card answers the tap now, and the saving goes on behind it.
        if (leaves) { mine = Gone(i.version, i.row.tier == TodayLogic.Tier.HANDLED).also { gone[i.key] = it }; where.left(i) } else { doing[i.key] = "${b.label}: on its way"; where.changed() }
        host.snack(where.anchor, if (leaves) "${b.label}. Saving it now." else "${b.label}…")
        Thread {
            val (code, json) = try { host.api.postJson(TodayApi.ACTION, CardAnswers.timed(host, TodayApi.ACTION, body, tap), timeoutS = 30) }
                catch (e: Api.Unpaired) { -1 to JSONObject() } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                busy.remove(tag)
                doing.remove(i.key)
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
                if (code in 200..299) {
                    if (undoing) gone.remove(i.key)
                    // Its minute ends with a draw, so an item still on the list by then shows again by itself.
                    else mine?.let { it.takenAt = SystemClock.elapsedRealtime(); LATER.postDelayed({ if (gone[i.key] === it) { gone.remove(i.key); here()?.where?.changed(); here()?.where?.ask() } }, AnswerLogic.TAKEN_MS + 500) }
                }
                here()?.where?.changed()
                here()?.where?.ask()
            }
        }.start()
    }

    companion object {
        /** Buttons on their way, for the whole app: a screen built again must not send one a second time. Main thread. */
        private val busy = HashSet<String>()

        private val LATER = android.os.Handler(android.os.Looper.getMainLooper())
        private val live = ArrayList<java.lang.ref.WeakReference<ActionSheet>>()
        /** `handled`: it left Handled, so it is hidden there and nowhere else, and the other way round. */
        private class Gone(val version: String, val handled: Boolean) { var takenAt = 0L }
        /** Items a tap finished, until the laptop's list says so too. In memory, for the whole app. Main thread. */
        private val gone = HashMap<String, Gone>()
        /** What a tap is doing to an item that stays, by its key. */
        private val doing = HashMap<String, String>()
        fun doing(key: String): String? = doing[key]
        /** The laptop has not said yet that it saved it. */
        fun saving(key: String): Boolean = gone[key]?.takenAt == 0L
        fun hides(i: TodayItem): Boolean = gone[i.key]?.let { g ->
            TodayLogic.hides(g.version, i.version, g.handled == (i.row.tier == TodayLogic.Tier.HANDLED), if (g.takenAt == 0L) null else SystemClock.elapsedRealtime() - g.takenAt) } ?: false
    }
}
