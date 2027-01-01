package app.pmosinbox

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.TrafficStats
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The phone feed's queue and sends (Switchboard 1.7). The owner, Dec 12 2026: "make sure both are lean and don't
 * consume a lot of resources (particularly on my phone)".
 *
 * - Items wait in one small app-private file (at most 200, the oldest dropped first).
 * - Nothing has a timer, alarm, wake lock or job of its own. Items go to the laptop on the app's existing network
 *   moments: the app opening, the inbox watch's own cycle (at most every 5 minutes), or when 20 items wait.
 * - A failed post waits for the next of those moments. There is no retry loop.
 * - With no network of the phone's own, nothing is sent at all, not even a full queue: items stay in the file (oldest
 *   dropped past 200) and go at the watch's first answer once a network is back (rt-3394c3667ffb).
 * - Each batch carries the app's own health numbers, since the Pixel is not reachable over adb.
 * - 2.0.1 (rt-13b5e627af48): a count of every app goes at most every 30 minutes, and the laptop's answer to a post may
 *   name notifications that are settled, which the reader then clears one by one (ClearRules). While clearing is off, the
 *   only thing it names is the daily check Switchboard posts for itself.
 *
 * Everything runs on one background thread, one send at a time.
 */
object PhoneFeed {
    /** Since this process started: notifications the listener was handed (any app), from a listed app, queued,
     *  withheld on the phone, and batches the laptop took. */
    val seen = AtomicInteger()
    val posted = AtomicInteger()
    val kept = AtomicInteger()
    val dropped = AtomicInteger()
    val batches = AtomicInteger()
    @Volatile var connected = false
    val repeats = FeedRules.Seen()
    val followed = Followed()

    private val counts = DayCounts()
    @Volatile private var countsLoaded = false
    @Volatile private var lastCounts = 0L
    /** For answered(), which has no context of its own. The application's, so nothing is held. */
    @Volatile private var app: Context? = null

    @Volatile private var lastTry = 0L
    @Volatile private var failed = false
    @Volatile private var lastHealth = 0L
    /** No post before this (elapsedRealtime): the laptop said off (403) or too many (429). */
    @Volatile private var holdUntil = 0L
    private val lock = Any()
    private var queue: ArrayList<String>? = null
    /** The queue's length, for the screen without a file read on the main thread (code review). */
    private val count = AtomicInteger(-1)
    @Volatile private var salt: ByteArray? = null

    fun keyHash(ctx: Context, key: String): String = FeedRules.keyHash(key, salt(ctx))

    /** The mark of a notification's time and words, or of its time alone for one whose words are withheld. */
    fun mark(ctx: Context, key: String, postTime: Long, words: Pair<String, String>?): String {
        val s = salt(ctx)
        return if (words == null) ClearRules.heldMark(key, postTime, s) else ClearRules.mark(key, postTime, words.first, words.second, s)
    }

    /** This install's salt for key hashes: 32 random bytes in the app's no-backup folder, made once. */
    private fun salt(ctx: Context): ByteArray = salt ?: synchronized(lock) {
        salt ?: run {
            val f = File(ctx.applicationContext.noBackupFilesDir, "phone-feed-salt")
            val bytes = try { f.readBytes().takeIf { it.size == 32 } } catch (e: Exception) { null }
                ?: ByteArray(32).also { java.security.SecureRandom().nextBytes(it); try { f.writeBytes(it) } catch (e: Exception) { } }
            bytes.also { salt = it }
        }
    }
    private val exec: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "phone-feed").apply { isDaemon = true } }
    }

    fun testBuild(): Boolean = BuildConfig.DEBUG && BuildConfig.SB_SANDBOX

    /** The reader works only when it has something to count or read and the pause switch is off. */
    fun collecting(prefs: Prefs): Boolean = !prefs.feedPaused && (prefs.feedCounts || prefs.feedApps.isNotEmpty())

    private fun file(ctx: Context) = File(ctx.noBackupFilesDir, "phone-feed-queue.jsonl")

    /** The queue, loaded once. A failed read is not cached as empty, so the file is never overwritten from it: null
     *  then, and callers leave the file alone (code review). */
    private fun items(ctx: Context): ArrayList<String>? {
        queue?.let { return it }
        val loaded = try {
            file(ctx).takeIf { it.exists() }?.readLines(Charsets.UTF_8)?.filter { it.isNotBlank() } ?: emptyList()
        } catch (e: Exception) { return null }
        return ArrayList(FeedRules.trimmed(loaded)).also { queue = it; count.set(it.size) }
    }

    private fun save(ctx: Context, q: List<String>) {
        count.set(q.size)
        try {
            val f = file(ctx)
            if (q.isEmpty()) { f.delete(); return }
            val tmp = File(f.path + ".tmp")
            tmp.writeText(q.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (e: Exception) { }
    }

    /** Items waiting, without a file read on the calling thread: the first call loads the queue in the background. */
    fun queued(ctx: Context): Int {
        val n = count.get()
        if (n < 0) { val app = ctx.applicationContext; exec.execute { synchronized(lock) { items(app) } } }
        return n.coerceAtLeast(0)
    }

    /** Drops queued items of apps switched off, and items older than the laptop keeps. Executor thread only. */
    private fun prune(app: Context, prefs: Prefs) {
        synchronized(lock) {
            val q = items(app) ?: return
            val now = System.currentTimeMillis()
            val keep = q.filter { line ->
                try {
                    val o = JSONObject(line)
                    // The daily check and the word on a clear hold nothing an app said, so they go with that app off too.
                    val apps = if (o.optString("kind") in OWN_KINDS) setOf(o.optString("pkg")) else prefs.feedApps
                    FeedRules.stillWanted(o.optString("pkg"), o.optLong("at"), apps, now, testBuild())
                } catch (e: Exception) { false }
            }
            if (keep.size != q.size) { q.clear(); q.addAll(keep); save(app, q) }
        }
    }

    private val OWN_KINDS = setOf("check", "clear")

    /** Pausing deletes what waits to go (the owner pauses because something private just came in). */
    fun discard(ctx: Context) {
        val app = ctx.applicationContext
        loadCounts(app)
        counts.clear()
        // At once, so a quick resume can't come first. What came while paused has no record: nothing up now is ever cleared.
        followed.clear()
        exec.execute {
            synchronized(lock) {
                // No read first: a file that failed to read is deleted too, and so is a temp copy a failed rename left.
                queue = ArrayList()
                count.set(0)
                try { file(app).delete(); File(file(app).path + ".tmp").delete() } catch (e: Exception) { }
            }
            try { countsFile(app).delete(); File(countsFile(app).path + ".tmp").delete() } catch (e: Exception) { }
        }
    }

    /** From the listener: one item, queued off the main thread. A full queue sends at once. With `who`, the sender is
     *  looked up in Contacts first, on this thread, and only true or false joins the item (rt-5822c93ad981). */
    fun enqueue(ctx: Context, item: JSONObject, who: PhoneFeedContact.Clues? = null) {
        val app = ctx.applicationContext
        exec.execute {
            who?.let { PhoneFeedContact.saved(app, it) }?.let { item.put("saved", it) }
            val size = synchronized(lock) {
                val q = items(app) ?: return@execute
                q.add(item.toString())
                if (q.size > FeedRules.QUEUE_MAX) q.subList(0, q.size - FeedRules.QUEUE_MAX).clear()
                save(app, q)
                q.size
            }
            if (FeedRules.shouldSend(size, FeedRules.Moment.FULL, SystemClock.elapsedRealtime(), lastTry, failed)) send(app)
        }
    }

    // --- the count of every app, and what the reader has followed (2.0.1) ---------------------------------------------

    private fun countsFile(ctx: Context) = File(ctx.noBackupFilesDir, "phone-feed-counts.json")

    /** Loaded once, before the first count. Keys in it are hashed, and it holds no words. */
    private fun loadCounts(ctx: Context) {
        if (countsLoaded) return
        synchronized(counts) {
            if (countsLoaded) return
            val saved = try { JSONObject(countsFile(ctx).readText(Charsets.UTF_8)) } catch (e: Exception) { null }
            counts.load(saved?.optJSONObject("days"))
            followed.load(saved?.optJSONObject("marks"))
            countsLoaded = true
        }
    }

    private val saving = AtomicBoolean()

    /** One save waits at a time, and it takes everything that came before it runs. */
    private fun saveCounts(ctx: Context) {
        if (!saving.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        exec.execute {
            saving.set(false)
            try {
                val f = countsFile(app)
                val tmp = File(f.path + ".tmp")
                tmp.writeText(JSONObject().put("days", counts.save()).put("marks", followed.save()).toString(), Charsets.UTF_8)
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            } catch (e: Exception) { }
        }
    }

    /** One notification of any app, by name only. */
    fun count(ctx: Context, sbn: StatusBarNotification) {
        loadCounts(ctx)
        if (counts.posted(CountRules.day(sbn.postTime), CountRules.bucket(sbn.packageName), sbn.key)) saveCounts(ctx)
    }

    fun gone(ctx: Context, sbn: StatusBarNotification, his: Boolean?) {
        loadCounts(ctx)
        if (counts.removed(CountRules.day(sbn.postTime), CountRules.bucket(sbn.packageName), sbn.key, his)) saveCounts(ctx)
    }

    /** One post of a switched-on app, before it is read. */
    fun arrived(ctx: Context, sbn: StatusBarNotification) {
        loadCounts(ctx)
        counts.arrived(CountRules.day(sbn.postTime), CountRules.bucket(sbn.packageName))
    }

    /** One post of a switched-on app: handed to the laptop, or a repeat with nothing new. */
    fun read(ctx: Context, sbn: StatusBarNotification, sent: Boolean) {
        loadCounts(ctx)
        counts.read(CountRules.day(sbn.postTime), CountRules.bucket(sbn.packageName), sent)
        saveCounts(ctx)
    }

    /** Today's counts for the screen, the most first. */
    fun today(ctx: Context): List<Pair<String, Int>> {
        loadCounts(ctx)
        return counts.today(CountRules.day(System.currentTimeMillis()))
    }

    /** The only apps whose names go to the laptop. The phone keeps the other names for the Phone feed page. */
    private val NAMED = FeedRules.OFFERED.map { it.pkg }.toSet()

    /** Sends the totals of each day that changed. Executor thread only. */
    private fun sendCounts(app: Context, prefs: Prefs) {
        for (day in counts.changedDays()) {
            val now = Prefs(app)
            if (!collecting(now)) return   // paused mid-send
            if (!now.feedCounts) counts.keepOnly(now.feedApps)   // switched off: nothing of any other app goes, from now
            val body = counts.body(day, NAMED)
            lastCounts = SystemClock.elapsedRealtime()   // a failed one waits its turn too
            val (code, answer) = post(app, JSONArray(), body)
            if (code !in 200..299) { hold(code); return }
            counts.sent(day, body, NAMED)
            obey(app, prefs, answer)
        }
    }

    // --- clearing (2.0.1) -------------------------------------------------------------------------------------------

    private val ANSWERS = setOf("/api/today/action", "/api/today/clear", "/api/today/drop", "/api/inbox/answer",
        "/api/inbox/act", "/api/inbox/swipe", "/api/inbox/dismiss", "/api/inbox/todo")

    /** He answered a card in the app, so the laptop may have settled something that is still up on the phone. */
    fun answered(path: String) {
        if (path in ANSWERS) app?.let { moment(it, FeedRules.Moment.ANSWER) }
    }

    /** Clears what the laptop's answer names, one at a time, and queues one fixed word on each that stays. The word
     *  "cleared" comes from Android itself, once the notification has gone (cleared()). */
    private fun obey(app: Context, prefs: Prefs, answer: JSONObject) {
        val on = answer.optBoolean("clearing", false)
        prefs.feedClearing = on
        // While clearing is off, Switchboard's own daily check is the only thing it may name.
        val asks = ClearRules.asks(answer).filter { on || it.pkg == app.packageName }
        if (asks.isEmpty()) return
        val done = PhoneFeedListener.clear(asks) ?: return   // the reader is not connected: the laptop asks again
        for ((ask, result) in done) if (result != null) report(app, ask.pkg, ask.key, ask.mark, result)
    }

    private fun report(ctx: Context, pkg: String, key: String, mark: String, result: String) =
        enqueue(ctx, JSONObject().put("kind", "clear").put("key", key).put("pkg", pkg).put("mark", mark)
            .put("at", System.currentTimeMillis()).put("result", result))

    /** Android says one that Nudges cleared has gone. */
    fun cleared(ctx: Context, pkg: String, key: String, mark: String) = report(ctx, pkg, key, mark, "cleared")

    private const val CHECK_ID = 7301
    private const val CHECK_HOUR = 9
    private const val CHECK_LASTS_MS = 2 * 60 * 60_000L
    private const val CHECKS_A_DAY = 3
    @Volatile private var lastCheck = 0L
    private var checksOn = "" to 0

    /** Once a day, a silent notification of Switchboard's own, so a reader that has gone deaf shows. The laptop records it
     *  and names it, and the reader clears it: the whole route, on nothing of his. It goes by itself after two hours, and
     *  one that was never cleared is tried again. Posted only when the laptop has just answered. */
    private fun dailyCheck(app: Context, prefs: Prefs) {
        val now = java.time.LocalDateTime.now()
        val today = now.toLocalDate().toString()
        if (!connected || now.hour < CHECK_HOUR || prefs.feedCheckDay == today || prefs.feedClearStopped) return
        if (checksOn.first != today) checksOn = today to 0
        if (checksOn.second >= CHECKS_A_DAY) return
        if (lastCheck != 0L && SystemClock.elapsedRealtime() - lastCheck < CHECK_LASTS_MS) return
        try {
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(ClearRules.CHECK_CHANNEL, "Daily check", NotificationManager.IMPORTANCE_MIN).apply {
                description = "One silent notification a day that tests the phone feed. It clears itself."
                setShowBadge(false)
            })
            nm.notify(CHECK_ID, Notification.Builder(app, ClearRules.CHECK_CHANNEL).setSmallIcon(R.drawable.ic_stat_switchboard)
                .setContentTitle("Daily check of the phone feed").setContentText("It clears itself in a few minutes.")
                .setTimeoutAfter(CHECK_LASTS_MS).build())
            lastCheck = SystemClock.elapsedRealtime()
            checksOn = today to checksOn.second + 1
        } catch (e: Exception) { }
    }

    fun checkArrived(ctx: Context, sbn: StatusBarNotification) {
        enqueue(ctx, JSONObject().put("kind", "check").put("key", keyHash(ctx, sbn.key)).put("pkg", sbn.packageName)
            .put("at", sbn.postTime).put("mark", mark(ctx, sbn.key, sbn.postTime, null)))
    }

    /** The check has gone. Only a clear of ours makes today's check done. */
    fun checkGone(ctx: Context, sbn: StatusBarNotification, ours: Boolean) {
        if (!ours) return
        Prefs(ctx).feedCheckDay = java.time.LocalDate.now().toString()
        cleared(ctx, sbn.packageName, keyHash(ctx, sbn.key), mark(ctx, sbn.key, sbn.postTime, null))
    }

    // --- sends -----------------------------------------------------------------------------------------------------

    /** An existing network moment of the app (it opened, he answered a card, or the inbox watch reached the laptop). */
    fun moment(ctx: Context, moment: FeedRules.Moment) {
        val app = ctx.applicationContext
        this.app = app
        exec.execute {
            val prefs = Prefs(app)
            // After a force stop Android does not bind the reader again on its own: the app open asks once.
            if (moment == FeedRules.Moment.OPEN && !connected && collecting(prefs)) apply(app)
            if (!prefs.paired || prefs.base == null) return@execute
            if (!NetState.get(app).online()) return@execute   // rt-3394c3667ffb: kept for the next moment with a network
            val now = SystemClock.elapsedRealtime()
            if (now < holdUntil) return@execute
            prune(app, prefs)
            if (collecting(prefs) && moment != FeedRules.Moment.ANSWER) {
                loadCounts(app)
                if (moment == FeedRules.Moment.WATCH) dailyCheck(app, prefs)
                if (connected && counts.changedDays().isNotEmpty() && (lastCounts == 0L || now - lastCounts >= CountRules.GAP_MS)) {
                    sendCounts(app, prefs)
                }
            }
            val size = synchronized(lock) { items(app)?.size ?: 0 }
            if (FeedRules.shouldSend(size, moment, now, lastTry, failed)) {
                send(app)
            } else if (size == 0 && collecting(prefs) && !prefs.feedClearStopped &&
                FeedRules.shouldAsk(moment, prefs.feedClearing, followed.size(), now, lastTry)) {
                lastTry = now
                val (code, answer) = post(app, JSONArray())
                failed = code !in 200..299
                hold(code)
                if (!failed) { obey(app, prefs, answer); send(app) }   // the send carries only the words on what was cleared
            } else if (size == 0 && !collecting(prefs) && FeedRules.shouldSendHealth(moment, now, lastHealth)) {
                lastHealth = now
                hold(post(app, JSONArray()).first)   // numbers with the reader off, to compare with it on
            }
        }
    }

    private fun hold(code: Int) {
        if (code == 403 || code == 429) holdUntil = SystemClock.elapsedRealtime() + FeedRules.HOLD_MS
    }

    /** Sends what waits, a few batches at most. Executor thread only. */
    private fun send(app: Context) {
        val prefs = Prefs(app)
        if (!prefs.paired || prefs.base == null) return
        // Paused or no app on: nothing leaves the phone, queued items included (security review, 1.7.0).
        if (!collecting(prefs) || SystemClock.elapsedRealtime() < holdUntil) return
        // No network of the phone's own: the queue waits in its file for the next moment (rt-3394c3667ffb).
        if (!NetState.get(app).online()) return
        prune(app, prefs)
        lastTry = SystemClock.elapsedRealtime()
        repeat(FeedRules.BATCHES_PER_SEND) {
            // Paused or an app switched off mid-send: stop before the next batch (security review, 1.7.0). The switch
            // writes the setting on the main thread at once, while its discard waits behind this send.
            val now = Prefs(app)
            if (!collecting(now)) return
            prune(app, now)
            val batch = synchronized(lock) {
                val q = items(app) ?: return
                q.subList(0, FeedRules.batchCount(q.map { it.toByteArray(Charsets.UTF_8).size })).toList()
            }
            if (batch.isEmpty()) return
            val arr = JSONArray()
            batch.forEach { line -> try { arr.put(JSONObject(line)) } catch (e: Exception) { } }
            val (code, answer) = post(app, arr)
            failed = code !in 200..299 && code != 400
            hold(code)
            // 400: the laptop will never take this batch (a bad item). Anything else but 2xx: wait for the next moment.
            if (code in 200..299 || code == 400) {
                synchronized(lock) {
                    val q = items(app) ?: return
                    if (q.size >= batch.size && q.subList(0, batch.size) == batch) q.subList(0, batch.size).clear()
                    save(app, q)
                }
                if (code != 400) {
                    batches.incrementAndGet()
                    prefs.feedLastSent = System.currentTimeMillis()
                    obey(app, now, answer)   // the next round of this loop carries what came of it
                }
            } else {
                return
            }
        }
    }

    /** One POST /api/feed. Returns the HTTP status, or 0 when the laptop was not reached, and its answer. */
    private fun post(app: Context, items: JSONArray, counts: JSONObject? = null): Pair<Int, JSONObject> {
        val prefs = Prefs(app)
        val body = JSONObject().put("items", items).put("health", health(app, prefs))
        if (counts != null) body.put("counts", counts)
        return try { Api(prefs).postJson("/api/feed", body, 20) } catch (e: Exception) { 0 to JSONObject() }
    }

    /** The app's own numbers (the Pixel is not reachable over adb). */
    fun health(ctx: Context, prefs: Prefs): JSONObject {
        val uid = Process.myUid()
        val pss = try {
            ctx.getSystemService(ActivityManager::class.java)
                ?.getProcessMemoryInfo(intArrayOf(Process.myPid()))?.firstOrNull()?.totalPss?.toLong() ?: Debug.getPss()
        } catch (e: Exception) { Debug.getPss() }
        return JSONObject()
            .put("pss_kb", pss)
            .put("cpu_ms", Process.getElapsedCpuTime())
            .put("uptime_ms", SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
            .put("seen", seen.get())
            .put("posted", posted.get())
            .put("kept", kept.get())
            .put("dropped", dropped.get())
            .put("batches", batches.get())
            .put("tx_bytes", TrafficStats.getUidTxBytes(uid).coerceAtLeast(0))
            .put("rx_bytes", TrafficStats.getUidRxBytes(uid).coerceAtLeast(0))
            .put("queue", queued(ctx))
            .put("paused", !collecting(prefs))
            // 1.9.0.1 and 1.9.1: which apps are switched on, so the Nudges tab can say which source is off (package
            // names only). Without it the laptop takes WhatsApp as the only app on and says Messages is not read.
            .put("apps", org.json.JSONArray(prefs.feedApps.sorted()))
            .put("connected", connected)
            .put("stopped", prefs.feedClearStopped)   // 2.0.1: his stop switch, so the laptop names nothing
            .put("version", BuildConfig.VERSION_NAME)
    }

    /** After the pause switch or an app switch changed: bind the reader again, or let it go at once. */
    fun apply(ctx: Context) {
        val prefs = Prefs(ctx)
        val app = ctx.applicationContext
        loadCounts(app)
        if (!prefs.feedCounts) { counts.keepOnly(prefs.feedApps); saveCounts(app) }
        if (collecting(prefs)) {
            try {
                NotificationListenerService.requestRebind(ComponentName(ctx, PhoneFeedListener::class.java))
            } catch (e: Exception) { }
            // At once, before the next notification is handed over: an app just switched on may have older ones up.
            PhoneFeedListener.look()
        } else {
            PhoneFeedListener.unbind()
        }
    }
}
