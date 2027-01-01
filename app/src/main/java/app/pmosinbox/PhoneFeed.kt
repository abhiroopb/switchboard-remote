package app.pmosinbox

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.net.TrafficStats
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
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
 *
 * Everything runs on one background thread, one send at a time.
 */
object PhoneFeed {
    /** Since this process started: notifications the listener was handed (any app), from a listed app, queued,
     *  dropped on the phone, and batches the laptop took. */
    val seen = AtomicInteger()
    val posted = AtomicInteger()
    val kept = AtomicInteger()
    val dropped = AtomicInteger()
    val batches = AtomicInteger()
    @Volatile var connected = false
    val repeats = FeedRules.Seen()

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

    /** This install's salt for key hashes: 32 random bytes in the app's no-backup folder, made once. */
    fun keyHash(ctx: Context, key: String): String = FeedRules.keyHash(key, salt ?: synchronized(lock) {
        salt ?: run {
            val f = File(ctx.applicationContext.noBackupFilesDir, "phone-feed-salt")
            val bytes = try { f.readBytes().takeIf { it.size == 32 } } catch (e: Exception) { null }
                ?: ByteArray(32).also { java.security.SecureRandom().nextBytes(it); try { f.writeBytes(it) } catch (e: Exception) { } }
            bytes.also { salt = it }
        }
    })
    private val exec: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "phone-feed").apply { isDaemon = true } }
    }

    fun testBuild(): Boolean = BuildConfig.DEBUG && BuildConfig.SB_SANDBOX

    /** The reader works only when an app is switched on and the pause switch is off. */
    fun collecting(prefs: Prefs): Boolean = !prefs.feedPaused && prefs.feedApps.isNotEmpty()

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
                    FeedRules.stillWanted(o.optString("pkg"), o.optLong("at"), prefs.feedApps, now, testBuild())
                } catch (e: Exception) { false }
            }
            if (keep.size != q.size) { q.clear(); q.addAll(keep); save(app, q) }
        }
    }

    /** Pausing deletes what waits to go (the owner pauses because something private just came in). */
    fun discard(ctx: Context) {
        val app = ctx.applicationContext
        exec.execute {
            synchronized(lock) {
                // No read first: a file that failed to read is deleted too, and so is a temp copy a failed rename left.
                queue = ArrayList()
                count.set(0)
                try { file(app).delete(); File(file(app).path + ".tmp").delete() } catch (e: Exception) { }
            }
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

    /** An existing network moment of the app (it opened, or the inbox watch reached the laptop). */
    fun moment(ctx: Context, moment: FeedRules.Moment) {
        val app = ctx.applicationContext
        exec.execute {
            val prefs = Prefs(app)
            // After a force stop Android does not bind the reader again on its own: the app open asks once.
            if (moment == FeedRules.Moment.OPEN && !connected && collecting(prefs)) apply(app)
            if (!prefs.paired || prefs.base == null) return@execute
            if (!NetState.get(app).online()) return@execute   // rt-3394c3667ffb: kept for the next moment with a network
            val now = SystemClock.elapsedRealtime()
            if (now < holdUntil) return@execute
            prune(app, prefs)
            val size = synchronized(lock) { items(app)?.size ?: 0 }
            if (FeedRules.shouldSend(size, moment, now, lastTry, failed)) {
                send(app)
            } else if (size == 0 && !collecting(prefs) && FeedRules.shouldSendHealth(moment, now, lastHealth)) {
                lastHealth = now
                val code = post(app, JSONArray())   // numbers with the reader off, to compare with it on
                if (code == 403 || code == 429) holdUntil = now + FeedRules.HOLD_MS
            }
        }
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
            val code = post(app, arr)
            failed = code !in 200..299 && code != 400
            if (code == 403 || code == 429) holdUntil = SystemClock.elapsedRealtime() + FeedRules.HOLD_MS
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
                }
            } else {
                return
            }
        }
    }

    /** One POST /api/feed. Returns the HTTP status, or 0 when the laptop was not reached. */
    private fun post(app: Context, items: JSONArray): Int {
        val prefs = Prefs(app)
        val body = JSONObject().put("items", items).put("health", health(app, prefs))
        return try { Api(prefs).postJson("/api/feed", body, 20).first } catch (e: Exception) { 0 }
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
            .put("version", BuildConfig.VERSION_NAME)
    }

    /** After the pause switch or an app switch changed: bind the reader again, or let it go at once. */
    fun apply(ctx: Context) {
        val prefs = Prefs(ctx)
        if (collecting(prefs)) {
            try {
                NotificationListenerService.requestRebind(ComponentName(ctx, PhoneFeedListener::class.java))
            } catch (e: Exception) { }
        } else {
            PhoneFeedListener.unbind()
        }
    }
}
