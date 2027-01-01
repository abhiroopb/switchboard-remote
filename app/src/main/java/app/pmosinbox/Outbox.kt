package app.pmosinbox

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The offline queue (Switchboard 1.8.4, rt-24fa529a1991): what he sends while the laptop cannot be reached, kept in
 * the app's private storage (backups off, behind the app lock) with its images, and sent in order once the laptop
 * answers. One per app process, so the watch service sends it with the app closed. The rules are in OutboxLogic.
 *
 * Sending starts when anything in the app reaches the laptop (Api.onReached), when the watch service's poll does, on
 * app open, and on Send now. One item at a time, oldest first; a try that gets no answer stops the run, so nothing is
 * sent out of order. The run happens on one background thread; the list is saved after every change.
 */
class Outbox private constructor(private val app: Context) {

    private val prefs = Prefs(app)
    private val dir = File(app.filesDir, "outbox")
    private val file = File(dir, "outbox.json")
    private val items = mutableListOf<OutboxLogic.Item>()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<() -> Unit>()
    private val running = AtomicBoolean(false)
    @Volatile private var again = false
    @Volatile private var againForced = false

    init { load() }

    // --- the list ------------------------------------------------------------------------------------------------

    fun all(): List<OutboxLogic.Item> = synchronized(this) { items.map { it.copy() } }
    fun waitingCount(): Int = synchronized(this) { items.count { it.waiting } }
    fun headerCount(): String = synchronized(this) { OutboxLogic.headerCount(items) }

    /** Hold a new send instead of trying it now (OutboxLogic.holdFirst). */
    /** The laptop missed its last check, whatever waits here. */
    fun unreachable(): Boolean = OutboxLogic.holdFirst(prefs.lastOkAt, prefs.reachFailSince, 0)

    fun holdFirst(): Boolean = OutboxLogic.holdFirst(prefs.lastOkAt, prefs.reachFailSince, waitingCount())

    /** Inbox card keys with an answer held here (or sent in the last minute, until the laptop's list moves the card),
     *  and the item whose line shows in the card's place. */
    fun heldCards(): Map<String, OutboxLogic.Item> = synchronized(this) {
        val now = System.currentTimeMillis()
        items.filter { it.card.isNotEmpty() && (it.waiting || (it.state == OutboxLogic.SENT && now - it.doneAt < 60_000L)) }
            .associateBy { it.card }
    }

    /** Called on the main thread after any change. */
    fun listen(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun unlisten(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }

    /**
     * Keep a send for later. `body` is exactly what the app would have posted, with its client_id; `jpegs` are its
     * images, kept as files next to the list. Returns null when held, else the reason it could not be.
     */
    fun hold(kind: String, path: String, body: JSONObject, title: String, field: String, jpegs: List<ByteArray> = emptyList(),
             card: String = "", tap: AnswerLogic.Tap? = null): String? {
        val id = body.optString("client_id")
        if (OutboxLogic.words(body).any { TypedSecret.says(it) }) return SECRET
        if (path !in OutboxLogic.PATHS || !Regex("^[A-Za-z0-9_-]{8,64}$").matches(id)) return "This cannot wait for the laptop."
        if (jpegs.size > OutboxLogic.MAX_IMAGES) return "At most ${OutboxLogic.MAX_IMAGES} images can wait with one item."
        synchronized(this) {
            // Held after a Forget, it could go to the next laptop he pairs (security review). Read inside the lock:
            // Forget unpairs first and clears under the same lock, so nothing slips in between.
            if (!prefs.paired) return "Not paired. Open Settings and pick Pair again."
            if (items.any { it.id == id }) return null   // already held (a second tap)
            if (items.count { it.state != OutboxLogic.SENT } >= OutboxLogic.MAX_ITEMS)
                return "${OutboxLogic.MAX_ITEMS} items are already held on the phone. Send or cancel some first."
            val names = try {
                dir.mkdirs()
                jpegs.mapIndexed { i, bytes -> "$id-$i.jpg".also { File(dir, it).writeBytes(bytes) } }
            } catch (e: Exception) {
                jpegs.indices.forEach { File(dir, "$id-$it.jpg").delete() }
                return "The phone could not keep the images. Nothing was held."
            }
            val copy = JSONObject(body.toString())
            copy.remove("images")
            items.add(OutboxLogic.Item(id, kind, path, copy, title.take(160), field, System.currentTimeMillis(),
                images = names, card = card, tap = tap))
            save()
        }
        changed()
        return null
    }

    /** New words for a held item that has not gone yet. False when it is sending or gone. */
    fun edit(id: String, text: String): Boolean {
        synchronized(this) {
            val item = items.firstOrNull { it.id == id } ?: return false
            if (!item.editable) return false
            val t = OutboxLogic.edited(item.textField, text)?.takeIf { !TypedSecret.says(it) } ?: return false
            item.body.put(item.textField, t)
            save()
        }
        changed()
        return true
    }

    /** Drops an item that has not gone yet (or a Sent or Not sent line). False while it is sending. */
    fun cancel(id: String): Boolean {
        synchronized(this) {
            val item = items.firstOrNull { it.id == id } ?: return false
            if (!item.cancellable) return false
            items.remove(item)
            item.images.forEach { File(dir, it).delete() }
            save()
        }
        changed()
        return true
    }

    /** Try again on one that was refused, or that waits (rt-3f4f377b341a). False when it is gone, sending or too old. */
    fun retry(id: String): Boolean {
        synchronized(this) {
            val item = items.firstOrNull { it.id == id } ?: return false
            if (!OutboxLogic.canRetry(item, System.currentTimeMillis())) return false
            item.state = OutboxLogic.QUEUED; item.tries = 0; item.nextTryAt = 0L; item.doneAt = 0L; item.note = ""
            save()
        }
        changed()
        kick(force = true)
        return true
    }

    // --- does the laptop have it already? (build 40, rt-5400e1978211) -------------------------------------------------

    /** Asks about one client id and the words this phone has under it. Never sends anything. */
    private fun ask(item: OutboxLogic.Item): OutboxLogic.Known = try {
        val words = OutboxLogic.wordsHash(item.body)
        val j = Api(prefs).getJson("${OutboxLogic.SENT_ROUTE}?path=${enc(item.path)}&client_id=${enc(item.id)}&words=$words", timeoutS = 15)
        OutboxLogic.known(200, j.opt("has"), j.optString("id"), OutboxLogic.millis(j.optString("at")), j.optBoolean("other"), j.optString("words") == words)
    } catch (e: java.io.IOException) { OutboxLogic.Known.Silent } catch (e: Exception) { OutboxLogic.Known.Unsaid }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** The laptop has it: it shows as sent at the time it arrived, and never goes again. `words`: the ones it was asked about, so a yes
     *  never settles an edit made since. */
    fun arrived(id: String, resultId: String, at: Long, words: String? = null): Boolean {
        synchronized(this) {
            val item = items.firstOrNull { it.id == id && it.state == OutboxLogic.NOT_SENT } ?: return false
            if (words != null && item.text != words) return false
            took(item, resultId, at)
            save()
        }
        changed()
        return true
    }

    /** His first words arrived and this edit didn't: the line under it says so. */
    private fun noteEdit(id: String) {
        synchronized(this) {
            val item = items.firstOrNull { it.id == id && it.state == OutboxLogic.NOT_SENT } ?: return
            val note = OutboxLogic.editNote(item.path, !OutboxLogic.canRetry(item, System.currentTimeMillis()))
            if (item.note == note) return
            item.note = note
            save()
        }
        changed()
    }

    /** That edit as a message of its own, by his tap. The laptop keeps the first words under the old id. */
    private fun sendAsNew(id: String): Boolean {
        synchronized(this) {
            val at = items.indexOfFirst { it.id == id && it.state == OutboxLogic.NOT_SENT }
            if (at < 0 || !OutboxLogic.asNew(items[at].path)) return false
            items[at] = OutboxLogic.fresh(items[at], ChatLogic.newClientId(), System.currentTimeMillis())
            save()
        }
        changed()
        kick(force = true)
        return true
    }

    private fun took(item: OutboxLogic.Item, resultId: String, at: Long) {
        item.state = OutboxLogic.SENT; item.doneAt = System.currentTimeMillis(); item.note = ""
        item.tookAt = if (at > 0) at else item.createdAt
        if (resultId.isNotEmpty()) item.resultId = resultId
        item.images.forEach { File(dir, it).delete() }
        item.images = emptyList()
    }

    @Volatile private var askedAt = 0L

    /** The laptop answers again: every message that says it didn't send is asked about, once a while. */
    private fun askUnsent() {
        val up = android.os.SystemClock.elapsedRealtime()
        if (askedAt > 0 && up - askedAt < OutboxLogic.ASK_EVERY_MS || !prefs.paired || prefs.base == null || Api.preview != null) return
        val now = System.currentTimeMillis()
        if (all().none { OutboxLogic.askAbout(it, now) }) return
        askedAt = up
        RUNNER.execute {
            // One with no answer waits for the next round, and the others are still asked about. The words are read first: an edit
            // meanwhile changes the same body.
            OutboxLogic.round(all().filter { OutboxLogic.askAbout(it, now) }.map { it to it.text }, { ask(it.first) }) { (item, words), k ->
                if (k is OutboxLogic.Known.Yes) arrived(item.id, k.id, k.at, words)
                if (k == OutboxLogic.Known.Other) noteEdit(item.id)
            }
        }
    }

    /** "Send again" under a message that didn't send. The laptop is asked first, and the same client id goes, so a laptop that can't
     *  be asked still puts it in once. An edit of words that had arrived goes as a new message. `say` runs on the main thread, with ""
     *  when it is on its way. */
    fun sendAgain(api: Api, id: String, say: (String) -> Unit) {
        val item = all().firstOrNull { it.id == id && it.state != OutboxLogic.SENT } ?: return say("It has gone already.")
        if (item.state != OutboxLogic.NOT_SENT) return retryLive(api, id, say)      // it never went, so there is nothing to ask
        if (!OutboxLogic.canRetry(item, System.currentTimeMillis())) return say(OutboxLogic.OUT_OF_DATE)
        Thread {
            val k = if (Api.preview == null) ask(item) else OutboxLogic.Known.No
            main.post {
                if (k is OutboxLogic.Known.Yes) { arrived(id, k.id, k.at); say(OutboxLogic.ALREADY) }
                else if (k == OutboxLogic.Known.Other) {
                    if (!OutboxLogic.asNew(item.path)) { noteEdit(id); say(OutboxLogic.EDITED_STUCK) }
                    else say(if (sendAsNew(id)) "" else "It has gone already.")      // the other of two quick taps sent it
                }
                else retryLive(api, id, say)
            }
        }.start()
    }

    /** Try again by his tap, from Errors or Drafts. One that answers a card goes only when the laptop still has that card as he saw it.
     *  `say` runs on the main thread with why nothing went, or "" when it is on its way. */
    fun retryLive(api: Api, id: String, say: (String) -> Unit) {
        val item = all().firstOrNull { it.id == id } ?: return say("It has gone already.")
        fun go() = say(if (retry(id)) "" else "It is sending right now, or too old to send.")
        val card = OutboxLogic.answers(item)
        val version = item.body.optString("version")
        if (card.isEmpty() || version.isEmpty()) return go()
        Thread {
            val now: Any = try { api.getJson(TodayApi.item(card), timeoutS = 20).optJSONObject("card") ?: JSONObject() } catch (e: Api.Failed) { e } catch (e: Exception) { 0 }
            main.post {
                when {
                    now is JSONObject && now.optString("version") == version -> go()
                    now is JSONObject || now is Api.Failed && now.code in setOf(404, 409, 410) -> say("The card changed or closed since, so nothing was sent. Open the card to answer it as it is now, or drop this.")
                    else -> say("The laptop didn't answer. Nothing was sent.")
                }
            }
        }.start()
    }

    /** Forget, a revoke from the laptop, and a pairing with another one: nothing held may go to a laptop this phone is no
     *  longer paired with. Everything he had typed and not sent goes too (2.0.0, security review). */
    fun clear() {
        for (k in prefs.draftKeys("")) prefs.setDraft(k, "")
        synchronized(this) {
            items.clear()
            dir.listFiles()?.forEach { it.delete() }
        }
        changed()
    }

    // --- sending -------------------------------------------------------------------------------------------------

    /** Start a run unless one is going (then it looks again when it ends). `force` (Send now) skips the backoff. */
    fun kick(force: Boolean = false) {
        if (force) againForced = true
        askUnsent()
        if (waitingCount() == 0) return
        // rt-3394c3667ffb: no network of the phone's own, no try. Everything stays held, and the watch's first answer
        // once a network is back sends it. Send now (force) still tries, since he asked.
        if (!force && !NetState.get(app).online()) return
        if (!running.compareAndSet(false, true)) { again = true; return }
        RUNNER.execute {
            try {
                do {
                    again = false
                    val f = againForced
                    againForced = false
                    run(f)
                } while (again && waitingCount() > 0)
            } finally {
                running.set(false)
            }
            // A kick that came after the loop's last look and before running went false (code review).
            if (again && waitingCount() > 0) kick()
        }
    }

    private fun run(force: Boolean) {
        if (!prefs.paired || prefs.base == null) return
        val sent = mutableListOf<OutboxLogic.Item>()
        val notSent = mutableListOf<OutboxLogic.Item>()
        while (true) {
            var flagged = false
            val item = synchronized(this) {
                val at = System.currentTimeMillis()
                items.filter { OutboxLogic.tooOld(it, at) }.forEach {
                    it.state = OutboxLogic.NOT_SENT; it.doneAt = at; it.note = OutboxLogic.TOO_OLD; notSent.add(it)
                    flagged = true
                }
                OutboxLogic.next(items, at, force).also { it?.state = OutboxLogic.SENDING; if (it != null || flagged) save() }
            }
            if (item == null) { if (flagged) changed(); break }
            changed()
            val (code, json) = sendOne(item)
            val said = NudgesLogic.outboxSaid(item.path, TodayApi.said(json), json.optString("error"))
            val result = OutboxLogic.outcome(code, json.optString("state"), said, json.optString("id"), item.tries, item.path)
            // Only errors came back: the laptop is asked before this says "Not sent" (build 40).
            val known = if (result is OutboxLogic.Outcome.NotSent && result.unsure) ask(item) else null
            val now = System.currentTimeMillis()
            synchronized(this) {
                if (known is OutboxLogic.Known.Yes) { took(item, known.id, known.at); sent.add(item) }
                else when (result) {
                    is OutboxLogic.Outcome.Sent -> {
                        // A repeat the laptop had already: it keeps its real place in the chat, not now.
                        if (json.optBoolean("again") || json.optBoolean("dup")) item.tookAt = OutboxLogic.millis(json.optString("at")).takeIf { it > 0 } ?: item.createdAt
                        item.state = OutboxLogic.SENT; item.doneAt = now; item.resultId = result.resultId; item.note = ""
                        item.images.forEach { File(dir, it).delete() }
                        item.images = emptyList()
                        sent.add(item)
                    }
                    is OutboxLogic.Outcome.NotSent -> {
                        item.state = OutboxLogic.NOT_SENT; item.doneAt = now; item.note = when (known) {
                            OutboxLogic.Known.No -> OutboxLogic.NOT_THERE
                            OutboxLogic.Known.Other -> OutboxLogic.editNote(item.path)
                            else -> result.why.take(300)
                        }
                        notSent.add(item)
                    }
                    is OutboxLogic.Outcome.Later -> {
                        item.state = OutboxLogic.QUEUED; item.tries++; item.note = result.why.take(300)
                        item.nextTryAt = now + result.waitMs
                    }
                }
                save()
            }
            changed()
            if (result is OutboxLogic.Outcome.Later) break
        }
        OutboxLogic.summary(sent, notSent, System.currentTimeMillis())?.let { (title, body) -> notify(title, body, notSent.isNotEmpty()) }
    }

    /** One try: images up first, then the post with the same client id and the time he wrote it (the laptop tells
     *  CoS when it was held). Images uploaded on an earlier try are named again (code review: re-uploading on every
     *  try used up the laptop's hourly allowance), and uploaded again only when the laptop no longer has one. */
    private fun sendOne(item: OutboxLogic.Item): Pair<Int, JSONObject> {
        val api = Api(prefs)
        return try {
            val body = JSONObject(item.body.toString()).put("queued_at", item.createdAt)
            // The tap time goes beside queued_at, unchanged. Its age is read right before each post, since the uploads
            // before one can take minutes (2.0.0, security review).
            fun send(b: JSONObject) = api.postJson(item.path, CardAnswers.timed(app, item.path, b, item.tap), timeoutS = 30)
            if (item.images.isEmpty()) return send(body)
            val reuse = item.uploaded.size == item.images.size &&
                System.currentTimeMillis() - item.uploadedAt < OutboxLogic.UPLOAD_REUSE_MS
            if (reuse) {
                val (c, j) = send(JSONObject(body.toString()).put("images", JSONArray(item.uploaded)))
                if (!(c == 400 && j.optString("text").contains("no longer on the laptop"))) return c to j
            }
            val ids = mutableListOf<String>()
            for (name in item.images) {
                val bytes = File(dir, name).takeIf { it.isFile }?.readBytes()
                    ?: return 400 to JSONObject().put("text", "An image held with this was lost on the phone. Nothing was sent.")
                val (c, j) = api.postBytes("/api/upload", bytes, "image/jpeg", 90)
                // The laptop's hourly image limit clears on its own: wait, never flag.
                if (c == 400 && j.optString("text").startsWith("Too many images")) return 429 to j
                if (c != 200 || j.optString("id").isBlank()) return c to j
                ids.add(j.optString("id"))
            }
            synchronized(this) { item.uploaded = ids; item.uploadedAt = System.currentTimeMillis(); save() }
            send(body.put("images", JSONArray(ids)))
        } catch (e: Api.Unpaired) {
            -1 to JSONObject()
        } catch (e: Exception) {
            0 to JSONObject()
        }
    }

    private fun notify(title: String, body: String, attention: Boolean) {
        try {
            val open = PendingIntent.getActivity(app, 7, Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_HELD, true)
                .putExtra(MainActivity.EXTRA_NONCE, prefs.notifyNonce),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val channel = if (attention) InboxWatchService.CH_NEEDS else InboxWatchService.CH_QUIET
            val n = Notification.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_stat_switchboard)
                .setContentTitle(title)
                .setContentText(body.lineSequence().first())
                .setStyle(Notification.BigTextStyle().bigText(body.take(600)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_stat_switchboard)
                    .setContentTitle(title).build())
                .build()
            app.getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, n)
        } catch (e: Exception) {
            // Notifications not allowed: the header count and the Held list still say it.
        }
    }

    // --- storage -------------------------------------------------------------------------------------------------

    private fun load() {
        val store = AtomicFile(file)
        var damaged = false
        val arr = try {
            if (!file.exists() && !File(dir, "outbox.json.bak").exists()) JSONArray()
            else JSONArray(String(store.readFully(), Charsets.UTF_8))
        } catch (e: Exception) {
            // Damaged (code review): set aside, and its images are kept rather than read as orphans.
            damaged = true
            try { file.renameTo(File(dir, "outbox.json.bad")) } catch (_: Exception) {}
            JSONArray()
        }
        val now = System.currentTimeMillis()
        synchronized(this) {
            items.clear()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { OutboxLogic.Item.fromJson(it) }?.let { items.add(it) }
            items.retainAll(OutboxLogic.prune(items, now).toSet())
            // Image files no item names (a crash between writing them and saving the list) go.
            val named = items.flatMap { it.images }.toSet()
            if (!damaged) dir.listFiles()?.forEach { if (it.name.endsWith(".jpg") && it.name !in named) it.delete() }
        }
    }

    /** Call with the lock held. Written to a new file, then moved over the old one, so a crash never leaves half. */
    private fun save() {
        val now = System.currentTimeMillis()
        val keep = OutboxLogic.prune(items, now)
        items.filter { it !in keep }.forEach { gone -> gone.images.forEach { File(dir, it).delete() } }
        items.retainAll(keep.toSet())
        // AtomicFile syncs before it replaces the old file, so a power cut never leaves an empty list (code review).
        val store = AtomicFile(file)
        var out: java.io.FileOutputStream? = null
        try {
            dir.mkdirs()
            out = store.startWrite()
            out.write(JSONArray(items.map { it.toJson() }).toString().toByteArray(Charsets.UTF_8))
            store.finishWrite(out)
        } catch (e: Exception) {
            out?.let { store.failWrite(it) }
            // The list stays in memory; the next change writes it again.
        }
    }

    private fun changed() {
        main.post { synchronized(listeners) { listeners.toList() }.forEach { try { it() } catch (e: Exception) { } } }
    }

    companion object {
        private const val NOTIFY_ID = 4
        /** True whether the laptop was never asked or its answer was lost. */
        const val SECRET = "Not confirmed as sent. Words with a code or a password don't wait on the phone, so look again before you send them."
        private val RUNNER = Executors.newSingleThreadExecutor()
        @Volatile private var one: Outbox? = null

        fun get(context: Context): Outbox = one ?: synchronized(this) {
            one ?: Outbox(context.applicationContext).also { one = it }
        }
    }
}
