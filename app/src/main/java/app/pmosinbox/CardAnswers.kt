package app.pmosinbox

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import org.json.JSONArray
import org.json.JSONObject

/**
 * Answering a card, for the old Inbox and the Today page alike (Switchboard 2.0.0, rt-624f8eaf02a3): 4 seconds of Undo,
 * the send with its retries, holding it on the phone while the laptop is away, and the card's pictures. Moved out of
 * InboxTab as it was, so an answer means the same in either view.
 *
 * What waits is kept for the whole app and never per screen ([Shared]). A dark mode switch builds the screen again
 * while a tap still waits out its Undo, and the new screen must not offer that card a second time. The same list also
 * hides a card in one view once it was answered in the other.
 */
class CardAnswers(private val host: MainActivity, private val screen: Screen) {

    /** What a screen showing cards does when an answer moves. All on the main thread. */
    interface Screen {
        /** Where its messages show. */
        val anchor: View
        /** Only the saved list is up, and the live one is on its way. */
        val savedOnly: Boolean
        /** The laptop did not answer this screen's last request, so waiting for the live list would wait for nothing. */
        val offline: Boolean get() = false
        /** Draw again from the list it has. */
        fun redraw()
        /** This card was answered here: close its page. */
        fun leave(key: String)
        /** Ask the laptop for the list again. */
        fun ask()
        /** Someone else answered it first. Show the card again and say so. */
        fun elsewhere(item: JSONObject)
        /** The laptop refused an answer to this card, and may have changed what it says. Fetch it whole again. */
        fun refused(key: String)
        /** An answer was taken [AnswerLogic.TAKEN_MS] ago, so its line may end with no new list to end it. */
        fun taken() {}
        /** He took his own answer to this card back. */
        fun undone(key: String) {}
    }

    /** An answer sent from this device, shown until the laptop's own answer row takes over. */
    class Pending(val line: String, val clientId: String, /** The item is done with (TodayLogic.closes). */ val closes: Boolean = false, /** CoS or a worker has it now (TodayLogic.hands). */ val hands: Boolean = false) {
        /** The answers object that sent it, and when it was taken. */
        internal var by: CardAnswers? = null
        internal var takenAt = 0L
        var held = false
        var checking = false
        var accepted = false
        /** When its Undo runs out (SystemClock.uptimeMillis, the clock the wait runs on), and what Undo does. */
        internal var until = 0L
        internal var undo: (() -> Unit)? = null
        fun text() = when {
            held -> line
            checking -> "Sent. Checking it reached the laptop…"
            accepted -> line.replaceFirst("Sending", "Sent").replaceFirst("Closing", "Sent: closing")
            else -> line
        }
    }

    /** One per app process. Main thread only. */
    private object Shared {
        val pending = LinkedHashMap<String, Pending>()
        val mine = HashMap<String, Long>()
        var jobClients: Set<String> = emptySet()
        val live = mutableListOf<CardAnswers>()
        val handler = Handler(Looper.getMainLooper())
    }

    val pending: LinkedHashMap<String, Pending> get() = Shared.pending
    /** Client ids (and job ids) of answers this device sent, so their Delivered line shows for a minute. */
    val mine: HashMap<String, Long> get() = Shared.mine
    /** The client ids in the laptop's newest answer rows. */
    var jobClients: Set<String>
        get() = Shared.jobClients
        set(v) { Shared.jobClients = v }

    private val alive get() = this in Shared.live && !host.isFinishing && !host.isDestroyed

    /** Held answers whose end was already passed on to the screen. */
    private val refusedHeld = HashSet<String>()

    init { Shared.live.add(this) }

    private var onShow = false
    private var missed = false

    /** The screen came up. It draws what moved while it was away, and one that was built again while a tap waited
     *  offers that tap's Undo for the time left. */
    fun shown() {
        if (onShow) return
        onShow = true
        if (missed) { missed = false; screen.redraw() }
        val now = SystemClock.uptimeMillis()
        val p = pending.values.lastOrNull { it.held && it.by !== this && it.until - now > 700 } ?: return
        offerUndo(p, (p.until - now).toInt())
    }

    fun hidden() { onShow = false }

    fun destroy() { onShow = false; Shared.live.remove(this) }

    /** The screen to speak through: this one while it shows, else the one on show, else any still alive. */
    private fun up(): CardAnswers? = if (alive && onShow) this
        else Shared.live.lastOrNull { it.alive && it.onShow } ?: if (alive) this else Shared.live.lastOrNull { it.alive }

    /** A view that can carry a message: the screen's own, or the window when another tab is in front. */
    private val spot: View get() = screen.anchor.takeIf { it.isAttachedToWindow } ?: host.window.decorView

    fun say(text: String) { up()?.let { it.host.snack(it.spot, text) } }

    private fun redrawAll() {
        for (a in Shared.live.toList()) if (a.alive) { if (a.onShow) a.screen.redraw() else a.missed = true }
    }

    /**
     * After a new list: a local line stays until the laptop's own answer row takes over (same client id, or the ask's
     * key) or the ask has gone; a line still in its Undo window or checking a lost reply stays. One sent from the other
     * view is left to that view's list, which may know a card this one does not, for a minute at most. `own` is for a
     * list where some answers never get a row (Got it, Do later): there a line ends a minute after the laptop took it.
     */
    fun settle(keys: Set<String>, own: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        pending.entries.retainAll { (k, p) ->
            val theirs = p.by !== this && p.by?.alive == true
            val ago = if (p.takenAt > 0L) now - p.takenAt else null
            AnswerLogic.stays(p.held, p.clientId in jobClients, p.checking, k in keys || theirs,
                if (own || theirs) ago else null)
        }
    }

    /** A tap on this card already waits here, or its answer waits on the phone. */
    fun waiting(key: String): Boolean = key in pending || key in host.outbox.heldCards()

    /** The queue changed: a held answer the laptop refused may have changed its card. */
    fun outboxMoved() {
        var ended = false
        for (i in host.outbox.all()) {
            if (i.card.isEmpty() || (i.state != OutboxLogic.NOT_SENT && i.state != OutboxLogic.SENT) || !refusedHeld.add(i.id)) continue
            ended = true
            if (i.state == OutboxLogic.NOT_SENT) screen.refused(i.card)
        }
        if (ended && onShow) screen.ask()   // the card's own line on the laptop may have changed with it
    }

    /**
     * Sends an answer or action. The card leaves at once and its line shows with Undo for 4 seconds (the safety net
     * that replaced the confirm dialogs); then images upload and the POST goes, retried with the same client id
     * while the reply is lost. `tap` is when he tapped, read here unless the tap came from a notification.
     */
    fun send(item: JSONObject, body: JSONObject, line: String, path: String, images: List<Attachments.Item> = emptyList(),
             tap: AnswerLogic.Tap = now(host), restore: (() -> Unit)? = null, accepted: (() -> Unit)? = null,
             said: ((JSONObject) -> Unit)? = null): Boolean {
        // A tap that sends, spends, deletes or approves waits for the live list (LiveRule). The composer already emptied its
        // box, so the words and images go back. Every other tap goes now: a refresh never drops one.
        // 1.8.4: with the laptop out of reach the answer is held instead; the laptop checks
        // the card's version when it arrives and refuses it if the card changed meanwhile ("Not sent").
        if (screen.savedOnly && !screen.offline && !host.outbox.unreachable() && LiveRule.waits(item, body)) {
            restore?.invoke(); say(if (body.optString("text").isBlank()) LiveRule.SAY else LiveRule.WORDS); return false
        }
        // 2.0.0: a code is never kept on the phone, so with the laptop away it is not taken at all (security review).
        if (secret(item) && (screen.savedOnly || host.outbox.holdFirst())) { restore?.invoke(); say(CODE_AWAY); return false }
        val key = item.optString("key")
        // 2.0.0: one tap per card until its outcome is known, across a screen that was built again.
        if (waiting(key)) { restore?.invoke(); say(AnswerLogic.pickLine(AnswerLogic.Pick.WAITING)); return false }
        val clientId = java.util.UUID.randomUUID().toString().replace("-", "")
        body.put("key", key).put("version", item.optString("version")).put("client_id", clientId)
        buzz(screen.anchor)
        val mark = Pending(line, clientId, TodayLogic.closes(path, body.optString("action"), body.optString("letter"),
            TodayApi.list(item.optJSONArray("options")).firstOrNull { it.optString("letter") == body.optString("letter") }?.optString("label").orEmpty()), TodayLogic.hands(body.optString("action"))).apply { held = true; by = this@CardAnswers; until = SystemClock.uptimeMillis() + UNDO_MS }
        pending[key] = mark
        mine[clientId] = System.currentTimeMillis()
        fun next(line: String, state: String) = TapNow.say(item, CardRules.Now(line, state), SystemClock.elapsedRealtime())
        next(line, "sent")
        screen.leave(key)
        redrawAll()
        val fire = Runnable {
            mark.held = false
            mark.undo = null
            redrawAll()
            post(item, body, path, mark, images, tap, restore, accepted, said)
        }
        mark.undo = {
            Shared.handler.removeCallbacks(fire)
            if (pending[key] === mark) pending.remove(key)
            mine.remove(clientId)
            TapNow.drop(key)
            restore?.invoke()
            up()?.screen?.undone(key)
            redrawAll()
        }
        Shared.handler.postDelayed(fire, UNDO_MS)
        offerUndo(mark, UNDO_MS.toInt())
        return true
    }

    private fun offerUndo(mark: Pending, ms: Int) {
        host.snackAction(spot, mark.line, "Undo", ms) {
            val undo = mark.undo
            mark.undo = null
            if (!mark.held || undo == null) say("Already sent.") else undo()
        }
    }

    private fun post(item: JSONObject, body: JSONObject, path: String, mark: Pending, images: List<Attachments.Item>,
                     tap: AnswerLogic.Tap, restore: (() -> Unit)?, accepted: (() -> Unit)?, said: ((JSONObject) -> Unit)?) {
        val key = item.optString("key")
        // A to-do and a Today route answer a conflict in their own words, with no "answered elsewhere" page.
        val ownWords = item.optString("kind") == "todo" || path.startsWith("/api/today/")
        // 1.8.4 (rt-24fa529a1991): the laptop missed its last check, or something already waits: held now, in order.
        if (host.outbox.holdFirst()) { hold(item, body, mark, path, images, tap, restore, accepted); return }
        fun next(now: CardRules.Now) = TapNow.say(item, now, SystemClock.elapsedRealtime())
        fun giveBack() {
            if (pending[key] === mark) pending.remove(key)
            restore?.invoke()
            redrawAll()
        }
        Thread {
            if (images.isNotEmpty()) {
                // Images go up first; the answer then names them by id. A failed upload gives back the draft and images.
                val ids = try {
                    Attachments(host) {}.upload(images)
                } catch (e: java.io.IOException) {
                    Shared.handler.post { hold(item, body, mark, path, images, tap, restore, accepted) }   // 1.8.4
                    return@Thread
                } catch (e: Exception) {
                    Shared.handler.post {
                        giveBack()
                        say(when (e) {
                            is Api.Unpaired -> "Not paired. Open Settings and pick Pair again."
                            is Api.Failed -> e.message ?: "The image did not upload."
                            else -> "Not sent: cannot reach the laptop. Is Tailscale on?"
                        })
                    }
                    return@Thread
                }
                body.put("images", JSONArray(ids))
            }
            // A reply that never came may still have been accepted: ask again with the same client id, which the
            // laptop answers with the first job (never a second send). Only a definite answer ends the loop.
            var code = 0
            var json = JSONObject()
            var why = ""
            var lost = false   // once a reply went missing, an error page (a restart, Tailscale serve) is unknown too
            for (attempt in 0..AnswerLogic.WAITS.size) {
                try {
                    // The tap's age is read at each try, so a phone that slept through the Undo wait says so.
                    val timed = timed(host, path, body, tap)
                    val (c, j) = host.api.postJson(path, timed, timeoutS = 20)
                    code = c; json = j
                } catch (e: Api.Unpaired) {
                    code = -1; why = "Not paired. Open Settings and pick Pair again."
                } catch (e: Exception) {
                    code = 0
                }
                if (code == 0) lost = true
                // 1.8.4: no answer at all: held on the phone with this client id, which the laptop keeps for 7 days, so
                // an answer that did get through is never sent twice. The queue does the retrying from here.
                if (!AnswerLogic.again(code, lost, attempt)) break
                Shared.handler.post { mark.checking = true; next(CardRules.Now(mark.text(), "sent")); redrawAll() }
                try { Thread.sleep(AnswerLogic.WAITS[attempt]) } catch (e: InterruptedException) { }
            }
            Shared.handler.post {
                mark.checking = false
                when (AnswerLogic.outcome(code, lost, mark.clientId in jobClients, ownWords)) {
                    AnswerLogic.Outcome.TAKEN -> {
                        accepted?.invoke()
                        mark.accepted = true
                        mark.takenAt = SystemClock.uptimeMillis()
                        // The card says what happens next, in the laptop's words when it sent them.
                        next(CardRules.now(json.optJSONObject("now")) ?: CardRules.Now(TodayApi.said(json).ifBlank { mark.text().trimEnd('…', '.') + ". The laptop has it." }, "queued"))
                        json.optString("id").takeIf { it.isNotBlank() }?.let { mine[it] = System.currentTimeMillis() }
                        redrawAll()
                        Shared.handler.postDelayed({ if (pending[key] === mark) up()?.screen?.taken() }, AnswerLogic.TAKEN_MS + 500)
                        said?.invoke(json)
                    }
                    // The laptop's own answer row already showed up: that is the outcome, no extra line.
                    AnswerLogic.Outcome.SEEN -> accepted?.invoke()
                    // A to-do that changed or was closed elsewhere: the laptop's own words, no answer page (1.5.6).
                    AnswerLogic.Outcome.TODO_CHANGED -> {
                        if (pending[key] === mark) pending.remove(key)
                        TapNow.drop(key)
                        redrawAll()
                        say(TodayApi.said(json).ifBlank { "That to-do changed or is already done." })
                    }
                    // Answered elsewhere (1.4): nothing was sent. The page comes back with the draft and says so.
                    AnswerLogic.Outcome.ELSEWHERE -> { TapNow.drop(key); giveBack(); up()?.screen?.elsewhere(item) }
                    AnswerLogic.Outcome.HOLD -> {
                        body.remove("images")   // the queue uploads its own copies when it sends
                        hold(item, body, mark, path, images, tap, restore, accepted)
                    }
                    AnswerLogic.Outcome.REFUSED -> {
                        val no = TodayApi.said(json).ifBlank { why.ifBlank { "Not sent (HTTP $code)." } }
                        next(CardRules.Now(if (no.startsWith("Not ")) no else "Not sent. $no", "failed"))
                        Shared.live.toList().forEach { it.screen.refused(key) }
                        giveBack()
                        say(no)
                    }
                }
                up()?.screen?.ask()
            }
        }.start()
    }

    /**
     * 1.8.4 (rt-24fa529a1991): keep an answer or button on the phone until the laptop answers. The card leaves the
     * list with a "Held on the phone" line in its place; the laptop checks the card's version when it arrives, so an
     * answer to a card that changed or closed meanwhile is refused and shows as "Not sent", never applied to the
     * newer card. Main thread. When it cannot be held, the words go back to the box, as before.
     */
    private fun hold(item: JSONObject, body: JSONObject, mark: Pending, path: String, images: List<Attachments.Item>,
                     tap: AnswerLogic.Tap, restore: (() -> Unit)?, accepted: (() -> Unit)?) {
        val key = item.optString("key")
        if (pending[key] === mark) pending.remove(key)
        if (secret(item)) {   // in either view: the queue is a file on the phone, and a code expires in minutes anyway
            restore?.invoke()
            say(CODE_LOST)
            redrawAll()
            return
        }
        val field = if (body.has("text")) "text" else ""
        val title = OutboxLogic.titleFor(mark.line, item.optString("title").ifBlank { item.optString("summary") })
        val why = host.outbox.hold("answer", path, body, title, field, images.map { it.jpeg }, card = key, tap = tap)
        if (why == null) accepted?.invoke() else restore?.invoke()
        TapNow.say(item, CardRules.Now(why ?: HELD, if (why == null) "queued" else "failed"), SystemClock.elapsedRealtime())
        say(why ?: HELD)
        redrawAll()
    }

    // --- pictures --------------------------------------------------------------------------------------------------

    /** The pictures that belong to one option, under it (1.9.3, rt-4b4b0b517dfa), or null when it has none. */
    fun optionPictures(item: JSONObject, letter: String, pal: Palette, scale: Float): View? =
        CardMedia.forOption(CardMedia.parse(item), letter).takeIf { it.isNotEmpty() }?.let { CardMedia.strip(host, pal, it, scale) }

    /** The card's own pictures (no option letter), as thumbnails; null when it has none. */
    fun cardPictures(item: JSONObject, pal: Palette, scale: Float): View? =
        CardMedia.cardLevel(CardMedia.parse(item)).takeIf { it.isNotEmpty() }?.let { CardMedia.strip(host, pal, it, scale) }

    companion object {
        /** How long a send waits with Undo before it goes. */
        const val UNDO_MS = 4_000L

        const val CODE_AWAY = "The laptop is out of reach, and a code is never kept on the phone. Type it once the laptop is back."
        const val CODE_LOST = "The laptop didn't answer, and a code is never kept on the phone. Look at the card before you send it again."

        /** A card that starts asking for a code gets a new box that keeps nothing, and what was kept for it goes. `boxes` are a
         *  screen's boxes by card, `secrets` the cards that already have such a box. */
        fun guardBox(host: MainActivity, item: JSONObject, boxes: MutableMap<String, Composer>, secrets: MutableSet<String>) {
            val key = item.optString("key")
            if (!secret(item)) {
                if (secrets.remove(key)) boxes.remove(key)   // it no longer asks for a code: what he typed for it goes too
                return
            }
            if (!secrets.add(key)) return
            boxes.remove(key)
            for (k in listOf("inbox:$key", "today:$key")) host.prefs.setDraft(k, "")
        }

        fun secret(item: JSONObject) = AnswerLogic.secret(item.optJSONObject("code")?.optString("format"))

        /** The tap being handled right now. Call it first, before anything slow. */
        fun now(c: Context) = AnswerLogic.Tap(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot(c))

        /** How many times this phone has started: elapsedRealtime means nothing across a restart. */
        fun boot(c: Context): Int = try {
            Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, 0)
        } catch (e: Exception) { 0 }

        /** The body for one try, with the tap's time and its age right now. The kept body is never changed. */
        fun timed(c: Context, path: String, body: JSONObject, tap: AnswerLogic.Tap?): JSONObject {
            val times = AnswerLogic.times(path, tap, SystemClock.elapsedRealtime(), boot(c))
            if (times.isEmpty()) return body
            return JSONObject(body.toString()).apply { times.forEach { (k, v) -> put(k, v) } }
        }

        /** AnswerLogic.face of a card as the laptop sends it. */
        fun face(item: JSONObject): String = item.optJSONObject("brief").let {
            AnswerLogic.face(item.optString("situation"), it?.optString("title"), it?.optString("summary")) }

        fun buzz(v: View) {
            v.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        }
    }
}

/**
 * A tap on a notification, from the moment it reaches the app (2.0.0). The app may sit locked or offline for hours
 * before it can act on one, so the arrival is stamped on the intent itself, and that time is the tap's.
 */
object NotificationPick {
    const val EXTRA_VERSION = "inbox_version"
    private const val AT = "pick_at"
    private const val UP = "pick_up"
    private const val BOOT = "pick_boot"

    /** Call on every intent as it arrives (onCreate with no saved state, and onNewIntent). Android hands the first
     *  intent over again when the app is reopened from Recents: that one opens the Inbox and never acts on a card. */
    fun arrived(c: Context, i: Intent?): Intent? {
        if (i == null) return null
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            i.removeExtra(MainActivity.EXTRA_INBOX_KEY)
            i.removeExtra(MainActivity.EXTRA_INBOX_ACTION)
            AlertScreen.forget(i)
            return i
        }
        val t = CardAnswers.now(c)
        return i.putExtra(AT, t.at).putExtra(UP, t.up).putExtra(BOOT, t.boot)
    }

    /** The pick in an intent whose nonce the caller has checked. One never stamped counts as too old to act on. */
    fun of(i: Intent): InboxTab.FromNotification = InboxTab.FromNotification(
        i.getStringExtra(MainActivity.EXTRA_INBOX_ACTION) ?: "open", i.getStringExtra(MainActivity.EXTRA_INBOX_KEY).orEmpty(),
        i.getStringExtra(MainActivity.EXTRA_INBOX_LETTER).orEmpty(), i.getStringExtra(EXTRA_VERSION).orEmpty(),
        AnswerLogic.Tap(i.getLongExtra(AT, 0L), i.getLongExtra(UP, Long.MAX_VALUE), i.getIntExtra(BOOT, -1)), AlertScreen.of(i))
}
