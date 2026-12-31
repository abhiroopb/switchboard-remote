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
class ActionSheet(private val host: LockedActivity, private val api: Api, private val where: Where) {

    private val outbox = Outbox.get(host)

    interface Where : DayPage<TodayItem> {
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
        override fun left(i: TodayItem)
        /** This tap was on an open email that stays on its page: the email closes, and he is back at the list. */
        fun closed(i: TodayItem) {}
        /** He took it back before it went. */
        override fun undone(i: TodayItem) {}
        /** The card as the laptop has it now, for a second change to one he just put off. */
        fun current(i: TodayItem): TodayItem = i
        /** He put it off: its row goes there now, or back to where it was (null). */
        override fun day(i: TodayItem, to: DateLogic.Move?) {}
        /** It was not saved after all: the item is on its page again, with why. */
        fun back(i: TodayItem, line: String)
    }

    /** One of the laptop's buttons. `ask` is called when it needs his words first. */
    fun button(i: TodayItem, b: TodayLogic.Button, tone: TodayLook.Tone, sp: Float, filled: Boolean = false, minDp: Int = 48, says: String = b.label,
               ask: (TodayLogic.Button) -> Unit): View =
        TodayLook.button(host, says + wait(i, b), tone, filled = filled, sp = sp, minDp = minDp) { v -> press(i, b, v) { ask(b) } }.apply { alpha = if (tag(i, b) in busy) 0.5f else 1f }

    /** One tap on one of the laptop's buttons, from a button or from the More menu at `v`. */
    fun press(i: TodayItem, b: TodayLogic.Button, v: View, ask: () -> Unit) {
        if (b.id == TodayLogic.LATER) later(i, v) else if (b.asks.isNotEmpty()) ask() else run(i, b, "")
    }

    /** Do later and Save for later: he picks the day he sees it again (rt-185ee517a889). That never changes when it is due, and
     *  never counts as read or answered. */
    fun later(i: TodayItem, v: View) {
        if (saving(i)) return
        val today = java.time.LocalDate.now(DayPicker.zone)
        DayPicker.open(host, v, DateLogic.again(DayPicker.again, today), today.plusDays(1)) { putOff(i, it, sure = false) }
    }

    /** The right swipe: the day the laptop named, saved with no picker, with Change and Undo on the line that says so. False when
     *  nothing was started, so the row comes back. */
    fun saveFor(i: TodayItem, day: CardRules.LaterDay): Boolean = putOff(i, DateLogic.Day(day.label, day.date, "later", day.heading), sure = false)

    /** The day he picked before is still on its way. Said, so a second pick is never dropped without a word. */
    private fun saving(i: TodayItem): Boolean = ("${i.key} ${TodayLogic.LATER}" in busy).also {
        if (it) LockedActivity.tell("Still saving the last day. Try again in a moment.") }

    private fun putOff(i: TodayItem, day: DateLogic.Day, sure: Boolean): Boolean {
        val tag = "${i.key} ${TodayLogic.LATER}"
        if (saving(i) || hides(i)) return false
        if (outbox.unreachable()) { LockedActivity.tell("The laptop is out of reach, so nothing was done. Try again when it is back."); return false }
        busy.add(tag)
        CardAnswers.buzz(where.anchor)
        val to = DateLogic.putOff(day, i.version, SystemClock.elapsedRealtime())
        DayPage.leave(pages(), where, i, to)
        val body = i.clearBody().put("version", i.version).put("date", day.date).put("key", i.key)
        if (sure) body.put("sure", true)
        sendDay(tag, body) { code, json ->
            when (val r = DayPage.reply(code, json.optBoolean("confirm"), TodayApi.said(json))) {
                DayPage.Reply.Saved -> {
                    DayPage.go(pages(), i, to.copy(tier = json.optString("tier", to.tier), heading = json.optString("heading").ifBlank { to.heading }))
                    LockedActivity.tell(TodayApi.said(json).ifBlank { to.why }, json.optString("undo_label").ifBlank { "Undo" }, 8000, LockedActivity.Also("Change") {
                        (here() ?: this).let { it.later(it.where.current(i), it.where.anchor) } }) { (here() ?: this).undoDay(i, TodayApi.receipt(json)) }
                }
                DayPage.Reply.Ask -> { DayPage.back(pages(), i); sure(i, day, TodayApi.said(json)) }
                is DayPage.Reply.No -> {
                    DayPage.back(pages(), i)
                    for (p in pages()) p.back(i, r.line)
                    LockedActivity.tell(r.line)
                }
            }
        }
        return true
    }

    /** The day he picked is after it is due. Said first, and only his yes saves it. */
    private fun sure(i: TodayItem, day: DateLogic.Day, says: String) {
        val yes: () -> Unit = { (here() ?: this).putOff(i, day, sure = true) }
        val a = here()?.host
        if (a == null || !a.canShowDialog()) {
            for (p in pages()) p.back(i, "Not saved. $says")        // the line below can be gone before he is back, and this stays on the item
            LockedActivity.tell(says, "Do it anyway", 10_000, go = yes)
            return
        }
        a.track(com.google.android.material.dialog.MaterialAlertDialogBuilder(a).setTitle("Save it for later anyway?").setMessage(says)
            .setPositiveButton("Do it anyway") { _, _ -> yes() }.setNegativeButton("Keep it here", null).create()).show()
    }

    /** `receipt`: the save this Undo came with. He may have picked another day since, and that one stays. */
    private fun undoDay(i: TodayItem, receipt: String) {
        val tag = "${i.key} ${TodayLogic.LATER}"
        if (saving(i)) return
        busy.add(tag)
        sendDay(tag, TodayApi.undoing(JSONObject().put("id", i.key).put("key", i.key).put("undo", true), receipt)) { code, json ->
            if (code in 200..299) DayPage.back(pages(), i)
            LockedActivity.tell(if (code == 0) "The laptop didn't answer, so it may or may not be undone. Look at it again." else
                TodayApi.said(json).ifBlank { if (code in 200..299) "The day is off again." else "Not undone. Try again." })
        }
    }

    private fun sendDay(tag: String, body: JSONObject, done: (Int, JSONObject) -> Unit) {
        val tap = CardAnswers.now(host)
        body.put("client_id", TodayTab.newId())
        Thread {
            val (code, json) = try { api.postJson(TodayApi.LATER, CardAnswers.timed(host, TodayApi.LATER, body, tap), timeoutS = 30) }
                catch (e: Exception) { 0 to JSONObject() }
            LATER.post { busy.remove(tag); done(code, json); everyone(); here()?.where?.ask() }
        }.start()
    }

    /** The end of a button's name while it waits for the live list, or nothing. */
    fun wait(i: TodayItem, b: TodayLogic.Button) = if (where.stale && LiveRule.button(i.json, b.label)) " · ${LiveRule.MARK}" else ""

    /** Second buttons in the one grid: two equal halves to a line. */
    fun flow(views: List<View>): View = TodayLook.Grid(host, Ui.dp(host, 8)).apply { for (v in views) addView(v) }

    init { live.removeAll { it.get()?.up != true }; live.add(java.lang.ref.WeakReference(this)) }
    private val up get() = !host.isFinishing && !host.isDestroyed
    /** This page, or the one that took its place when the screen was built again (dark mode). */
    private fun here(): ActionSheet? = if (up) this else live.mapNotNull { it.get() }.filter { it.up }.let { all -> all.lastOrNull { it.where.page == where.page } ?: all.lastOrNull() }

    private fun tag(i: TodayItem, b: TodayLogic.Button) = "${i.key} ${b.id}"

    /** The same ask already waits on the phone. */
    private fun heldAlready(i: TodayItem, b: TodayLogic.Button, text: String): Boolean = outbox.all().any {
        it.waiting && it.path == TodayApi.ACTION && it.body.optString("id") == i.key && it.body.optString("action") == b.id &&
            it.body.optString("text") == text
    }

    /**
     * Sends one button. It says what came of it. The page answers the tap at once, then Undo stands for 4 seconds before
     * anything goes to the laptop, as for every answer on a card (CardAnswers): the laptop can't take most of these back.
     * After it went, Undo shows only when the laptop named a real way back. Only his typed words may wait on the phone
     * while the laptop is away: a button such as "That was me" is about the item as it is right now, so it goes or it is
     * not done at all (security review). `back` puts his words in the box again.
     *
     * Any tap on an open email closes it (Abhi, Thu Dec 24 2026, of one he had checked off: "It didn't close
     * it"). On other cards one that finishes the item does, and one that hands it over (build 40).
     */
    fun run(i: TodayItem, b: TodayLogic.Button, text: String, undoing: Boolean = false, receipt: String = "", back: () -> Unit = {}) {
        val tag = tag(i, b)
        val clears = b.id == TodayLogic.HANDLED
        val path = if (clears) TodayApi.CLEAR else TodayApi.ACTION
        val leaves = !undoing && TodayLogic.leaves(b.id, text.isNotEmpty(), i.row.tier == TodayLogic.Tier.HANDLED)
        val closes = !undoing && !leaves && (i.message.isNotEmpty() || text.isEmpty() && TodayLogic.hands(b.id))
        var mine: Gone? = null   // what this tap took off the page, never what another button did (code review)
        // `sure`: it was not saved. With no answer at all it may have been, and the line says that instead.
        fun no(line: String, sure: Boolean = true) {
            back()
            if (!undoing) TapNow.say(i.json, CardRules.Now(if (sure) "Not done. $line" else line, "failed"), SystemClock.elapsedRealtime())
            if (mine != null && gone[i.key] === mine) gone.remove(i.key)
            if (mine != null || closes) here()?.where?.back(i, if (sure) "Not saved. $line" else line)
            LockedActivity.tell(if (undoing && sure) "Not undone, so your answer stands. $line" else line)
        }
        if (where.stale && !undoing && LiveRule.button(i.json, b.label, text)) { no(if (text.isBlank()) LiveRule.SAY else LiveRule.WORDS); return }
        if (tag in busy || (!undoing && hides(i))) { back(); return }
        if (heldAlready(i, b, text)) { no("That already waits on the phone. It goes when the laptop is back."); return }
        CardAnswers.buzz(where.anchor)
        val tap = CardAnswers.now(host)
        val body = if (clears) i.clearBody() else JSONObject().put("id", i.key).put("action", b.id).put("text", text)
        body.put("key", i.key).put("client_id", TodayTab.newId())
        // The version he was looking at, so the laptop can refuse a tap on an item that changed. An undo is about what
        // was just done, and that changed the item.
        if (undoing) TodayApi.undoing(body, receipt) else body.put("version", i.version)
        fun away(asked: Boolean) {
            when (TodayLogic.away(typed = text.isNotEmpty(), asked = asked)) {
                // Not a mask: this keeps a password he typed from waiting in a file on the phone.
                TodayLogic.Away.HOLD -> if (i.asksCode || CardRules.coded(i.json) || TypedSecret.says(text)) no(if (asked) "The laptop didn't answer, so it may or may not be done. Look again before you send it."
                    else "The laptop is out of reach, and words with a code or a password don't wait on the phone.", sure = !asked) else {
                    val why = outbox.hold("today", TodayApi.ACTION, body, "${b.label}: ${i.title.take(80)}", "text", tap = tap)
                    if (why != null) no(why) else { LockedActivity.tell(HELD); TapNow.say(i.json, CardRules.Now(HELD, "queued"), SystemClock.elapsedRealtime()); if (closes) where.closed(i) }
                }
                TodayLogic.Away.NOT_DONE -> no("The laptop is out of reach, so nothing was done. Try again when it is back.")
                TodayLogic.Away.UNKNOWN -> no("The laptop didn't answer, so it may or may not be done. Look again before you tap.", sure = false)
            }
        }
        fun unreachable() = if (text.isEmpty()) outbox.unreachable() else outbox.holdFirst()
        // Words keep their place behind what already waits. A button never waits, so only a laptop out of reach stops it.
        if (unreachable()) { away(asked = false); return }
        busy.add(tag)
        // The card answers the tap now, and the saving goes on behind it.
        if (leaves) { mine = Gone(i.version, i.row.tier == TodayLogic.Tier.HANDLED, i.row.tier.takeIf { TodayLogic.retries(b.id) }).also { gone[i.key] = it }; where.left(i) }
        else { doing[i.key] = "${b.label}: on its way"; TapNow.say(i.json, CardRules.Now("${b.label}: on its way", "sent"), SystemClock.elapsedRealtime()); if (closes) where.closed(i) else where.changed() }
        everyone()
        fun over() { busy.remove(tag); doing.remove(i.key) }
        val go = Runnable {
            waits.remove(tag)
            if (unreachable()) { over(); away(asked = false); everyone(); return@Runnable }
            Thread {
                val (code, json) = try { api.postJson(path, CardAnswers.timed(host, path, body, tap), timeoutS = 30) }
                    catch (e: Api.Unpaired) { -1 to JSONObject() } catch (e: Exception) { 0 to JSONObject() }
                LATER.post {
                    over()
                    val said = TodayApi.said(json)
                    val undo = TodayLogic.Button(json.optString("undo"), json.optString("undo_label").ifBlank { "Undo" })
                    // What happens next stays on the card, where the line at the bottom is gone in seconds.
                    if (code in 200..299) { if (undoing) TapNow.drop(i.key) else TapNow.say(i.json, CardRules.now(json.optJSONObject("now")) ?: CardRules.Now(said.ifBlank { "Done: ${b.label}." }, "done"), SystemClock.elapsedRealtime()) }
                    when {
                        code == 0 -> away(asked = true)
                        code == -1 -> no("Not paired. Open Settings and pick Pair again.")
                        // An error page too: queued, it would hold up everything behind it (code review).
                        code !in 200..299 -> no(said.ifBlank { "Not done (HTTP $code)." })
                        undo.id.isNotEmpty() -> LockedActivity.tell(said.ifBlank { "Done: ${b.label}." }, undo.label.take(24), 8000) {
                            (here() ?: this).run(i, undo, "", undoing = true, receipt = TodayApi.receipt(json)) }
                        // "Do it when I'm at my computer" is a Later, so its Undo is Later's own.
                        !undoing && json.optString("undo_label").isNotEmpty() && TodayApi.receipt(json).isNotEmpty() ->
                            LockedActivity.tell(said.ifBlank { "Done: ${b.label}." }, undo.label.take(24), 8000) { (here() ?: this).undoDay(i, TodayApi.receipt(json)) }
                        else -> LockedActivity.tell(said.ifBlank { "Done: ${b.label}." })
                    }
                    if (code in 200..299) {
                        if (undoing) gone.remove(i.key)
                        // Its minute ends with a draw, so an item still on the list by then shows again by itself.
                        else mine?.let { it.takenAt = SystemClock.elapsedRealtime(); LATER.postDelayed({ if (gone[i.key] === it) { gone.remove(i.key); everyone(); here()?.where?.ask() } }, AnswerLogic.TAKEN_MS + 500) }
                    }
                    everyone()
                    here()?.where?.ask()
                }
            }.start()
        }
        if (undoing) { go.run(); return }
        waits.add(tag)
        LATER.postDelayed(go, UNDO_MS)
        LockedActivity.tell("${b.label}.", "Undo", UNDO_MS.toInt()) {
            if (!waits.remove(tag)) LockedActivity.tell("Already sent.")
            else {
                LATER.removeCallbacks(go)
                over()
                TapNow.drop(i.key)
                back()
                if (mine != null && gone[i.key] === mine) gone.remove(i.key)
                here()?.where?.undone(i)
                everyone()
            }
        }
    }

    companion object {
        private const val UNDO_MS = 4000L
        /** Taps whose Undo still stands. Nothing of them has left the phone. */
        private val waits = HashSet<String>()
        private fun pages(): List<Where> = live.mapNotNull { it.get() }.filter { it.up }.map { it.where }
        /** Every page that shows items: what one did shows on all of them. */
        private fun everyone() { for (s in live.mapNotNull { it.get() }) if (s.up) s.where.changed() }

        /** Buttons on their way, for the whole app: a screen built again must not send one a second time. Main thread. */
        private val busy = HashSet<String>()

        private val LATER = android.os.Handler(android.os.Looper.getMainLooper())
        private val live = ArrayList<java.lang.ref.WeakReference<ActionSheet>>()
        /** `handled`: it left Handled, so it is hidden there and nowhere else, and the other way round. */
        private class Gone(val version: String, val handled: Boolean, /** The page it was handed over from (Try again), null for one that is done. */ val from: TodayLogic.Tier? = null) { var takenAt = 0L }
        /** Items a tap finished, until the laptop's list says so too. In memory, for the whole app. Main thread. */
        private val gone = HashMap<String, Gone>()
        /** What a tap is doing to an item that stays, by its key. */
        private val doing = HashMap<String, String>()
        fun doing(key: String): String? = doing[key]
        /** The laptop has not said yet that it saved it. */
        fun saving(key: String): Boolean = gone[key]?.takenAt == 0L
        /** Off its page because the work goes on, and not because it is done: Handled never shows it. */
        fun handed(i: TodayItem): Boolean = gone[i.key]?.from != null
        fun hides(i: TodayItem): Boolean = gone[i.key]?.let { g ->
            TodayLogic.hides(g.version, i.version, TodayLogic.there(g.from, g.handled, i.row.tier), if (g.takenAt == 0L) null else SystemClock.elapsedRealtime() - g.takenAt) } ?: false
    }
}
