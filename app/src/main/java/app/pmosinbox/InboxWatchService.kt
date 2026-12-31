package app.pmosinbox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Watches the inbox for new push events over Tailscale and shows each as an Android notification.
 *
 * One held request at a time: GET /api/events?after=<last id>&wait=50. The laptop answers as soon as an event
 * arrives, or after 50 seconds with nothing, and the app asks again. No third-party push service is involved; the
 * request only reaches the laptop through the tailnet, and the laptop answers only this paired phone's cookie.
 * Runs as a foreground service (type remoteMessaging) so Android keeps it alive with the screen off.
 */
class InboxWatchService : Service() {

    companion object {
        /** The Inbox badge while another tab is open (1.5.6, code review: it froze until the Inbox tab rendered). */
        @Volatile var onWaiting: ((Int) -> Unit)? = null
        const val CH_WATCH = "watch"
        // 2.0.0: five channels in place of two (PushChannels.kt).
        val CH_WAKE = PushChannel.WAKE.id
        val CH_URGENT = PushChannel.URGENT.id
        val CH_NEEDS = PushChannel.NEEDS.id
        val CH_BRIEFINGS = PushChannel.BRIEFINGS.id
        val CH_QUIET = PushChannel.QUIET.id
        private const val ONGOING_ID = 1
        private const val REACH_ID = 3
        private const val TEST_ID = 4
        /** Every prompt alert has this id and its own tag (PromptAlerts). */
        private const val PROMPT_ID = 5
        private const val WAIT_S = 50
        /** Guards the reach state in Prefs: the watch thread and app answers both update it (1.5.2). */
        private val REACH_LOCK = Any()
        @Volatile private var live: InboxWatchService? = null

        /**
         * An answer from the laptop in the app itself (CoS, Inbox, Workers, a send) proves it is reachable (1.5.2):
         * the header's last-reached time moves, a "Can't reach the laptop" warning turns into "reachable again", and
         * a watch that was backing off polls now instead of in up to 5 minutes.
         */
        fun appReached(context: Context) {
            NetState.get(context).reached()   // an answer proves a network, validated by Android or not (rt-3394c3667ffb)
            val svc = live
            if (svc != null) {
                svc.reach(reached = true)   // also moves lastOkAt and posts "reachable again" after a warning
                if (svc.failing || svc.offline) svc.wake()
                return
            }
            synchronized(REACH_LOCK) {
                val prefs = Prefs(context)
                val before = Reach.State(prefs.reachFailSince, prefs.reachWarnedAt)
                val (okAt, after, a) = Reach.answered(System.currentTimeMillis(), prefs.lastOkAt, before)
                if (okAt != prefs.lastOkAt) prefs.lastOkAt = okAt
                if (after != before) {
                    prefs.reachFailSince = after.failSince
                    prefs.reachWarnedAt = after.warnedAt
                }
                if (a is Reach.Action.Back) {
                    try { context.getSystemService(NotificationManager::class.java).cancel(REACH_ID) } catch (e: Exception) { }
                }
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, InboxWatchService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (e: Exception) {
                // Android refused a background start; the next app open or reboot starts it.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, InboxWatchService::class.java))
        }

        /** Whether he let this channel through Do Not Disturb, in Android's settings. */
        fun passesDnd(context: Context, c: PushChannel): Boolean =
            context.getSystemService(NotificationManager::class.java).getNotificationChannel(c.id)?.canBypassDnd() == true

        /** Settings' Test buzz: one real notification on that channel. Returns why it may be silent, or "". */
        fun testBuzz(context: Context, c: PushChannel): String {
            ensureChannels(context)
            val nm = context.getSystemService(NotificationManager::class.java)
            val note = PushChannel.testNote(c, nm.areNotificationsEnabled(),
                nm.getNotificationChannel(c.id)?.importance ?: c.importance,
                nm.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN },
                context.getSystemService(android.media.AudioManager::class.java).ringerMode == android.media.AudioManager.RINGER_MODE_SILENT,
                passesDnd(context, c))
            try {
                nm.cancel(TEST_ID)   // a second test sounds again
                val test = Alert(System.currentTimeMillis(), "test", "", PushChannel.TEST_TITLE, PushChannel.testBody(c))
                nm.notify(TEST_ID, Notification.Builder(context, c.id).setSmallIcon(R.drawable.ic_stat_switchboard)
                    .setContentIntent(openAlert(context, TEST_ID, test))
                    .setContentTitle(PushChannel.TEST_TITLE).setContentText(PushChannel.testBody(c)).setAutoCancel(true).build())
            } catch (e: Exception) { return "Android didn't take the test. Check Notifications above." }
            return note
        }

        /** A tap on any notification about something (2.0.0, rt-8bc4d183cd7d): it opens that, behind the app lock. `code` is
         *  its own, so each keeps its own words and key. */
        private fun openAlert(context: Context, code: Int, a: Alert): PendingIntent = PendingIntent.getActivity(context, code,
            AlertScreen.put(Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_INBOX, true)
                .putExtra(MainActivity.EXTRA_NONCE, Prefs(context).notifyNonce), a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            for (c in PushChannel.values()) nm.createNotificationChannel(NotificationChannel(c.id, c.title, c.importance).apply {
                description = c.about
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                if (c.importance >= NotificationManager.IMPORTANCE_DEFAULT) enableVibration(true)
                if (c.buzz.isNotEmpty()) vibrationPattern = c.buzz.toLongArray()
                if (c == PushChannel.PROMPTS) setSound(android.net.Uri.parse("android.resource://${context.packageName}/raw/${context.resources.getResourceEntryName(R.raw.prompt)}"),
                    android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            })
            for (old in PushChannel.OLD) nm.deleteNotificationChannel(old)
            nm.createNotificationChannel(NotificationChannel(CH_WATCH, "Connection", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Shows that the app is watching the inbox."
                setShowBadge(false)
            })
        }
    }

    @Volatile private var running = false
    /** The last poll failed, so the loop is waiting out a backoff (1.5.2). */
    @Volatile private var failing = false
    @Volatile private var woke = false
    /** A network came, went or was validated since the loop last looked (rt-3394c3667ffb). */
    @Volatile private var netChanged = false
    /** The loop is waiting for a network, so an answer the app got ends that wait too (code review). */
    @Volatile private var offline = false
    private var worker: Thread? = null
    private val lock = Object()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private lateinit var net: NetState
    private val onNet: () -> Unit = {
        synchronized(lock) {
            netChanged = true
            lock.notifyAll()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        net = NetState.get(this)
        ensureChannels(this)
        live = this
    }

    /** Cut a backoff short: the app just reached the laptop, so the watch need not wait (1.5.2). */
    private fun wake() {
        synchronized(lock) {
            woke = true
            lock.notifyAll()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 1.5.6 (rt-6fba775f0425; Abhi, Dec 11: "I keep seeing this connecting to the inbox thing"): every app open
        // calls start again, and this used to put "Connecting to the inbox…" back while the watch kept its last line,
        // so the next poll's same "Connected" line was skipped as unchanged and Connecting stayed up for good. A running
        // watch now re-shows its current line; a new one says Reconnecting with the last time it reached the laptop.
        val ongoing = current ?: ongoing(Reach.watchText(System.currentTimeMillis(), prefs.lastOkAt, 0L, "", ::clock))
            .also { lastOngoing = "" }
        // rt-001308af7ada: when Android restarts this sticky service from the background (after a low-memory kill),
        // Android 12+ can refuse the foreground start unless the app is exempt from battery optimization
        // (ForegroundServiceStartNotAllowedException). Uncaught, that crashed the app; now the service stops cleanly
        // and the next app open, reboot or update starts it again. The app shows a hint while the exemption is off.
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(ONGOING_ID, ongoing, ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
            } else {
                startForeground(ONGOING_ID, ongoing)
            }
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!prefs.paired || prefs.base == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) {
            running = true
            watchNetwork()
            worker = Thread({ loop() }, "inbox-watch").also { it.start() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (live === this) live = null
        running = false
        synchronized(lock) { lock.notifyAll() }
        worker?.interrupt()
        net.unlisten(onNet)
        // rt-001308af7ada: interrupt() does not break a blocking HTTPS read, so the old poll can finish up to 75 s later.
        // It posts nothing once `running` is false (post() checks), and the ongoing notification goes with the service.
        try { getSystemService(NotificationManager::class.java).cancel(ONGOING_ID) } catch (e: Exception) { }
        super.onDestroy()
    }

    /**
     * Follow the phone's own networks (rt-3394c3667ffb, replacing rt-001308af7ada's callback). NetState keeps one
     * NOT_VPN callback for the process; the loop is told of every change and decides from NetPolicy whether to try.
     */
    private fun watchNetwork() {
        net.listen(onNet)
    }

    /** A run of 401s from the laptop (rt-001308af7ada): one is never enough to unpair, see Refusals. */
    private var refusals = Refusals.State()

    /** When the last request to the laptop began (elapsedRealtime), for NetPolicy.gapLeft. */
    private var lastTryAt = 0L
    private val backoff = NetPolicy.Backoff()

    private fun loop() {
        while (running) {
            val base = prefs.base ?: break
            // rt-3394c3667ffb: no network of the phone's own, no request. Wait for Android to report one, looking on
            // our own only every 15 minutes in case a callback went missing.
            if (!net.online()) {
                setOngoing(NetPolicy.OFFLINE_LINE)
                if (!offlineWait()) continue   // still offline, or woken for nothing: look again
            }
            lastTryAt = android.os.SystemClock.elapsedRealtime()
            val result = try {
                poll(base)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                Result.Error(e.javaClass.simpleName)
            }
            if (!running) break   // the service stopped while this poll was in flight: no state, no notification
            when (result) {
                is Result.Ok -> {
                    net.reached()   // first, so the feed and outbox below see a network even if Android never validated it
                    backoff.ok()
                    failing = false
                    refusals = Refusals.answered()
                    reach(reached = true)   // moves lastOkAt, at most once a minute
                    updateOngoing(result.asks, result.waiting)
                    PhoneFeed.moment(applicationContext, FeedRules.Moment.WATCH)   // 1.7: rides this cycle, no timer
                    SmsReader.moment(applicationContext)   // texts, read only, at most every 5 minutes (rt-28475dbb799d)
                    Outbox.get(applicationContext).kick()   // 1.8.4: held sends go once the laptop answers, app closed or not
                    // rt-3394c3667ffb: on battery saver a quiet held poll is followed by a minute's pause.
                    val gap = NetPolicy.afterOk(net.saver(), quiet = !result.news)
                    if (gap > 0) pause(gap)
                }
                Result.Refused -> {
                    val (next, drop) = Refusals.refused(android.os.SystemClock.elapsedRealtime(), refusals)
                    refusals = next
                    if (drop) { unpaired(); break }
                    setOngoing(Refusals.STATUS)
                    failing = true
                    pause(backoff.failed(net.saver()))
                }
                Result.Unpaired -> {
                    unpaired()
                    break
                }
                is Result.Error -> {
                    if (result.why.startsWith("HTTP ") || result.why == "laptop changed") refusals = Refusals.answered()
                    // Other HTTP errors came from the laptop's own server; 502 to 504 mean serve found it down.
                    val serverDown = result.why in setOf("HTTP 502", "HTTP 503", "HTTP 504")
                    if (!result.why.startsWith("HTTP ") || serverDown) reach(reached = false, serverDown = serverDown)
                    val since = prefs.reachFailSince
                    val now = System.currentTimeMillis()
                    setOngoing(if (net.online()) Reach.watchText(now, prefs.lastOkAt, since, result.why, ::clock) else NetPolicy.OFFLINE_LINE)
                    failing = true
                    pause(backoff.failed(net.saver()))
                }
            }
        }
    }

    /**
     * Waits out one pause (rt-3394c3667ffb, replacing waitOut). It ends early when the app itself reached the laptop
     * (1.5.2), when the phone lost its network (the loop then waits offline without trying), or when a new network
     * became usable and the last try began at least two minutes ago (a new network inside those two minutes ends the
     * pause when they are up, code review). A flapping signal cannot end it more often, and the failure run keeps
     * growing across such cuts (NetPolicy.Backoff.cut).
     */
    private fun pause(ms: Long) {
        var end = android.os.SystemClock.elapsedRealtime() + ms
        var cutAtEnd = false
        var seen = net.usable()
        synchronized(lock) {
            while (running) {
                if (woke) { woke = false; backoff.cut(); return }
                if (netChanged) {
                    netChanged = false
                    if (!net.online()) return
                    // Only a network that was not usable before counts (Wi-Fi joined, mobile data back). Android also
                    // reports signal and bandwidth changes on the same network, which must never end a wait.
                    val now = net.usable()
                    val fresh = (now - seen).isNotEmpty()
                    seen = now
                    if (fresh) {
                        val at = android.os.SystemClock.elapsedRealtime()
                        val gap = NetPolicy.gapLeft(at, lastTryAt)
                        if (gap == 0L) { backoff.cut(); return }
                        if (at + gap < end) { end = at + gap; cutAtEnd = true }
                    }
                }
                val left = end - android.os.SystemClock.elapsedRealtime()
                if (left <= 0) { if (cutAtEnd) backoff.cut(); return }
                try { lock.wait(left) } catch (e: InterruptedException) { running = false }
            }
        }
    }

    /**
     * With no network: waits for one, up to NetPolicy.OFFLINE_CHECK_MS. Returns true when the loop should try now:
     * a network is back and two minutes since the last try have passed (else it waits that out first), or the long wait
     * ran out (one look, in case Android's callback went missing). False to look at the network again.
     */
    private fun offlineWait(): Boolean {
        offline = true
        try {
            return offlineWaitInner()
        } finally {
            offline = false
        }
    }

    private fun offlineWaitInner(): Boolean {
        val end = android.os.SystemClock.elapsedRealtime() + NetPolicy.OFFLINE_CHECK_MS
        synchronized(lock) {
            while (running) {
                if (woke) { woke = false; backoff.cut(); return true }   // the app reached the laptop: so can we
                if (netChanged) { netChanged = false; if (net.online()) break }
                // A network Android has not validated may still reach the laptop (a hotel Wi-Fi): one try two minutes
                // after the last, or after the failure backoff if that is longer (code review).
                val at = android.os.SystemClock.elapsedRealtime()
                val stop = if (net.maybe()) minOf(end, NetPolicy.maybeDue(lastTryAt, backoff.failures, net.saver())) else end
                val left = stop - at
                if (left <= 0) return true
                try { lock.wait(left) } catch (e: InterruptedException) { running = false }
            }
        }
        if (!running) return false
        // The network is back: the line says so at once, even while the two-minute gap is waited out (emulator pass).
        setOngoing(Reach.watchText(System.currentTimeMillis(), prefs.lastOkAt, 0L, "", ::clock))
        backoff.cut()
        val gap = NetPolicy.gapLeft(android.os.SystemClock.elapsedRealtime(), lastTryAt)
        if (gap > 0) {
            synchronized(lock) {
                val until = android.os.SystemClock.elapsedRealtime() + gap
                while (running && !woke) {
                    val left = until - android.os.SystemClock.elapsedRealtime()
                    if (left <= 0) break
                    try { lock.wait(left) } catch (e: InterruptedException) { running = false }
                }
                woke = false
                netChanged = false
            }
        }
        return running && net.online()
    }

    private fun unpaired() {
        prefs.paired = false
        InboxCache.clearSaved(filesDir)   // 1.8.2: a revoke on the laptop takes the saved lists with it
        Outbox.get(applicationContext).clear()   // 1.8.4: and what was held for it (security review)
        main.post {
            MainActivity.forgetMemory(this)   // its alerts go first, then the one that says why (security review)
            notifyPlain(CH_NEEDS, 2, "Switchboard needs pairing", "Open the app and scan the QR code from the laptop again.")
            running = false   // after the notice: post() stays quiet once this is false
            stopSelf()
        }
    }

    /** The phone-side warning (1.5.1): once after 10 minutes without the laptop, once when it is back. */
    // REACH_LOCK, not this instance: an old poll thread can still be finishing when a new service instance starts its
    // own, and app answers update the same state (1.5.2).
    private fun reach(reached: Boolean, serverDown: Boolean = false) = synchronized(REACH_LOCK) {
        val now = System.currentTimeMillis()
        // At most once a minute from the watch (rt-001308af7ada): the header says "connected" for 2 minutes after.
        if (reached && now - prefs.lastOkAt >= 60_000L) prefs.lastOkAt = now
        val before = Reach.State(prefs.reachFailSince, prefs.reachWarnedAt)
        val (after, a) = Reach.decide(now, before, reached, reached || net.online())
        if (after.failSince != before.failSince) prefs.reachFailSince = after.failSince
        if (after.warnedAt != before.warnedAt) prefs.reachWarnedAt = after.warnedAt
        when (a) {
            is Reach.Action.Warn -> notifyPlain(CH_WAKE, REACH_ID, Reach.WARN_TITLE,
                if (serverDown) Reach.serverBody(a.minutes) else Reach.warnBody(a.minutes))
            Reach.Action.Back -> notifyPlain(CH_QUIET, REACH_ID, Reach.BACK_TITLE, Reach.BACK_BODY)
            Reach.Action.None -> {}
        }
    }

    private sealed class Result {
        /** `news`: the laptop sent at least one event, so it may have more (battery saver asks again at once). */
        class Ok(val asks: Int, val waiting: Ongoing.Waiting?, val news: Boolean = false) : Result()
        object Unpaired : Result()
        /** A 401 from the laptop: counted, never an unpairing on its own (rt-001308af7ada). */
        object Refused : Result()
        class Error(val why: String) : Result()
    }

    private class CookieUnknown : Exception("cookie store not ready")

    /** The pairing cookie from the app's own storage. After the 1.2 update the first run moves the 1.1 copy out of
     *  the WebView store (on the main thread, where CookieManager lives); CookieUnknown when that did not answer in
     *  time (busy, or WebView still starting after a reboot): a retry, never an unpairing. */
    private fun cookie(base: String): String? {
        prefs.inboxCookie?.let { return it }
        val latch = CountDownLatch(1)
        main.post {
            try { CookieMove.migrate(prefs) } catch (e: Exception) { }
            latch.countDown()
        }
        if (!latch.await(10, TimeUnit.SECONDS)) throw CookieUnknown()
        return prefs.inboxCookie
    }

    private var noCookie = 0

    private fun poll(base: String): Result {
        val cookie = cookie(base)
        if (cookie == null) {
            // Only a 401 from the laptop, or a store that stays empty, means the pairing is gone.
            return if (++noCookie >= 10) Result.Unpaired else Result.Error("no pairing cookie yet")
        }
        noCookie = 0
        val after = prefs.lastEventId
        val wait = if (after < 0) 0 else WAIT_S
        val conn = URL("$base/api/events?after=$after&wait=$wait").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = (WAIT_S + 25) * 1000
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Cookie", "${CookieMove.NAME}=$cookie")
            conn.setRequestProperty("Accept", "application/json")
            DeviceZone.addTo(conn)   // the laptop follows where the owner is (1.3)
            val code = conn.responseCode
            if (code == 401) return Result.Refused
            if (code != HttpURLConnection.HTTP_OK) return Result.Error("HTTP $code")
            if (prefs.base != base) return Result.Error("laptop changed")   // never record another laptop's id
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val events = json.optJSONArray("events")
            // The prompts up right now, or null when the laptop doesn't know: then no alert is taken down.
            val prompts = json.optJSONArray("prompts")?.let { a -> (0 until a.length()).map { a.optString(it) } }
            if (events != null && after >= 0) {
                for (i in 0 until events.length()) {
                    val e = events.getJSONObject(i)
                    keep(e)
                    val tag = PromptAlerts.tag(e.optString("kind"), e.optJSONObject("prompt")?.optString("id").orEmpty())
                    if (tag == null) show(alert(e), e.optString("priority"), e.optString("channel"))
                    else if (PromptAlerts.stillUp(tag, prompts)) showPrompt(alert(e), tag)
                }
            }
            takeDown(prompts)
            // Written only when they change (rt-001308af7ada): a write per 50 s poll was constant flash wear.
            val latest = json.optLong("latest", after)
            if (latest != after) prefs.lastEventId = latest
            val asks = json.optInt("asks", -1)
            if (asks != prefs.asks) prefs.asks = asks
            return Result.Ok(asks, waiting(json.optJSONObject("waiting")), news = (events?.length() ?: 0) > 0 || latest != after)
        } finally {
            conn.disconnect()
        }
    }

    /** One event from the laptop. `items` are the ones a "9 more while you were away" line stands for. */
    private fun alert(e: JSONObject, deep: Boolean = true): Alert {
        val items = e.optJSONArray("items")?.takeIf { deep }
        return Alert(e.optLong("id"), e.optString("kind").take(40), TapTarget.event(e.optString("card"), e.optString("key")), e.optString("title").take(120),
            e.optString("body").take(400), (0 until minOf(items?.length() ?: 0, AlertTap.MOST)).mapNotNull { items!!.optJSONObject(it) }.map { alert(it, deep = false) })
    }

    /** Opens the app (behind its lock when the lock is on), where it was. */
    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_NONCE, prefs.notifyNonce),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** Android takes a moment to list a notification: one of a burst still counts for the next one's fold. */
    private val justPosted = HashMap<Int, Pair<String, Long>>()

    private fun noteId(id: Long) = 100 + (id % 2_000_000_000L).toInt()

    /** The latest events, for the fold's list. In the app's own files, never in a notification's extras, which every app
     *  with notification access can read (security review). They go with the pairing (InboxCache.SAVED). */
    private fun kept(): List<JSONObject> = try {
        val rows = org.json.JSONArray(java.io.File(filesDir, InboxCache.ALERTS_FILE).readText())
        (0 until rows.length()).map { rows.getJSONObject(it) }
    } catch (e: Exception) { emptyList() }

    private fun recent(): List<Alert> = kept().map { alert(it) }

    private fun keep(e: JSONObject) {
        try { java.io.File(filesDir, InboxCache.ALERTS_FILE).writeText(org.json.JSONArray(listOf(e) + kept().take(39)).toString()) }
        catch (x: Exception) { }   // a fold then lists only its newest
    }

    private fun show(a: Alert, priority: String, word: String) {
        val to = PushChannel.of(word, priority)
        val channel = to.id
        // Descriptive (the owner, Dec 9 2026 ~8:35 PM: "make the notifications more descriptive"), also with the app
        // lock on. The laptop decides what is safe to say: a private workstream or text naming money, accounts,
        // identifiers or secrets arrives as "<emoji> <workstream> needs you" with no body. On the lock screen,
        // Android's own "hide sensitive content" setting shows the public version, which has the title only.
        val safeTitle = a.title.ifBlank { if (to.asks) "Something needs you" else if (to == PushChannel.BRIEFINGS) "Your briefing" else "A task finished" }
        val safeBody = a.body
        val shown = a.copy(title = safeTitle)
        val group = to.group
        val public = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat_switchboard)
            .setContentTitle(safeTitle)
            .build()
        val b = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat_switchboard)
            .setContentTitle(safeTitle)
            .setContentIntent(openAlert(this, TapTarget.requestCode(a.id), shown))
            .setAutoCancel(true)
            .setCategory(if (to.asks) Notification.CATEGORY_MESSAGE else Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setGroup(group)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
        if (safeBody.isNotBlank()) {
            b.setContentText(safeBody.lineSequence().first()).setStyle(Notification.BigTextStyle().bigText(safeBody))
        }
        post(noteId(a.id), b.build())
        justPosted[noteId(a.id)] = group to android.os.SystemClock.elapsedRealtime()
        summarize(to, shown)
    }

    /** A permission prompt's alert: one a prompt, and a repeat sounds again. Open is its only button: a prompt is never answered from a
     *  notification. The lock screen shows the title only, as for every alert. */
    private fun showPrompt(a: Alert, tag: String) {
        val channel = PushChannel.PROMPTS.id
        val shown = a.copy(title = a.title.ifBlank { "Work is stopped on a prompt" })
        val open = openAlert(this, TapTarget.requestCode(a.id), shown)
        val b = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat_switchboard)
            .setContentTitle(shown.title)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Open", open).build())
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_stat_switchboard).setContentTitle(shown.title).build())
            .setGroup(tag)   // its own, so Android never folds two prompts into one
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
        if (a.body.isNotBlank()) b.setContentText(a.body.lineSequence().first()).setStyle(Notification.BigTextStyle().bigText(a.body))
        post(PROMPT_ID, b.build(), tag)
    }

    /** Alerts of prompts that were answered or went away. */
    private fun takeDown(open: List<String>?) {
        if (open == null) return
        try {
            val nm = getSystemService(NotificationManager::class.java)
            for (tag in PromptAlerts.closed(nm.activeNotifications.filter { it.id == PROMPT_ID }.mapNotNull { it.tag }, open)) nm.cancel(tag, PROMPT_ID)
        } catch (e: Exception) { }   // the next answer tries again
    }

    /** Several notifications fold under one summary per group: the ones still up, newest first. A tap opens a list of just
     *  those, or the only one (2.0.0). */
    private fun summarize(to: PushChannel, newest: Alert) {
        val channel = to.id
        val group = to.group
        val up = try {
            val ids = getSystemService(NotificationManager::class.java).activeNotifications.filter { it.notification.group == group }
                .map { it.id } + justPosted.filterValues { it.first == group && android.os.SystemClock.elapsedRealtime() - it.second < 3_000 }.keys
            recent().filter { noteId(it.id) in ids && it.title.isNotBlank() }
        } catch (e: Exception) { emptyList() }
        val fold = AlertTap.fold(listOf(newest) + up)
        val lines = fold.items.ifEmpty { listOf(fold) }.map { it.title }
        val head = "${lines.size} ${to.folded}"
        val style = Notification.InboxStyle().setSummaryText(head)
        lines.take(6).forEach { style.addLine(it) }
        val n = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat_switchboard)
            .setContentTitle("Switchboard")
            .setContentText(head)
            .setStyle(style)
            .setGroup(group)
            .setGroupSummary(true)
            .setGroupAlertBehavior(Notification.GROUP_ALERT_CHILDREN)
            .setContentIntent(openAlert(this, to.foldId, fold))
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(this, channel).setSmallIcon(R.drawable.ic_stat_switchboard)
                .setContentTitle("Switchboard: $head").build())
            .build()
        post(to.foldId, n)
    }

    private fun notifyPlain(channel: String, id: Int, title: String, body: String) {
        val n = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_stat_switchboard)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(if (id == REACH_ID) openAlert(this, REACH_ID, Alert(System.currentTimeMillis(), "reach", "", title, body)) else openApp())
            .setAutoCancel(true)
            .build()
        post(id, n)
    }

    private fun post(id: Int, n: Notification, tag: String? = null) {
        if (!running) return   // a poll finishing after onDestroy posts nothing (rt-001308af7ada)
        try {
            getSystemService(NotificationManager::class.java).notify(tag, id, n)
        } catch (e: SecurityException) {
            // Notifications not allowed; the app asks for the permission when opened.
        }
    }

    private fun ongoing(text: String): Notification = Notification.Builder(this, CH_WATCH)
        .setSmallIcon(R.drawable.ic_stat_switchboard)
        .setContentTitle("Watching the inbox")
        .setContentText(text)
        .setContentIntent(openApp())
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .build()

    private var lastOngoing = ""

    /** The ongoing notification on screen now, so a repeated start shows the true line (1.5.6). */
    @Volatile private var current: Notification? = null

    private fun clock(at: Long): String = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(at))

    private fun setOngoing(text: String) {
        if (text == lastOngoing) return
        lastOngoing = text
        val n = ongoing(text)
        current = n
        post(ONGOING_ID, n)
    }

    /** The laptop's `waiting` summary (protocol 8); null on protocol 7 or when it is empty, which keeps the 1.3 text. */
    private fun waiting(o: JSONObject?): Ongoing.Waiting? {
        if (o == null || !o.has("count")) return null
        onWaiting?.invoke(o.optInt("count"))
        val lines = o.optJSONArray("lines")
        val rec = o.optJSONObject("recommended")
        return Ongoing.Waiting(o.optInt("count"), o.optString("title").take(120), o.optString("text").take(600),
            if (lines == null) emptyList() else (0 until lines.length()).map { lines.optString(it).take(120) },
            o.optString("key"), o.optString("version"), rec?.optString("letter").orEmpty(), rec?.optString("label").orEmpty())
    }

    /** Opens the Inbox (behind the lock) and, for one question, hands MainActivity what to do on it once unlocked. */
    private fun inboxAction(code: Int, action: String, key: String, letter: String = "", version: String = "", about: Alert? = null): PendingIntent = PendingIntent.getActivity(
        this, code,
        Intent(this, MainActivity::class.java)
            // Its own identity per card and pick: with one shared code, the button on screen could take the next card's
            // key just before it is redrawn (security review).
            .setIdentifier("$action|$key|$version|$letter")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_INBOX, true)
            .putExtra(MainActivity.EXTRA_INBOX_KEY, key)
            .putExtra(MainActivity.EXTRA_INBOX_ACTION, action)
            .putExtra(MainActivity.EXTRA_INBOX_LETTER, letter)
            .putExtra(NotificationPick.EXTRA_VERSION, version)
            .putExtra(MainActivity.EXTRA_NONCE, prefs.notifyNonce)
            .also { if (about != null) AlertScreen.put(it, about) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun action(icon: Int, label: String, pi: PendingIntent) =
        Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), label, pi).build()

    /** The descriptive ongoing notification (1.4): one question in full with Open, Later 3h and the recommended
     *  pick; several as one line each; all clear, quietly. Every action opens the app first, behind its lock. */
    private fun waitingNotification(w: Ongoing.Waiting): Notification {
        val v = Ongoing.shown(w)
        val one = if (v.openKey.isEmpty()) null else Alert(System.currentTimeMillis(), AlertTap.WAITING, v.openKey, v.title, v.text.orEmpty())
        val b = Notification.Builder(this, CH_WATCH)
            .setSmallIcon(R.drawable.ic_stat_switchboard)
            .setContentTitle(v.title)
            .setContentIntent(if (v.actions) inboxAction(20, "open", v.openKey, about = one) else openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(Notification.Builder(this, CH_WATCH).setSmallIcon(R.drawable.ic_stat_switchboard)
                .setContentTitle(v.publicTitle).build())
        v.text?.let { b.setContentText(it).setStyle(Notification.BigTextStyle().bigText(it)) }
        if (v.lines.isNotEmpty()) {
            val style = Notification.InboxStyle()
            v.lines.forEach { style.addLine(it) }
            v.summary?.let { style.setSummaryText(it) }
            b.setContentText(v.lines.first()).setStyle(style)
        }
        if (v.actions) b.addAction(action(R.drawable.ic_inbox, "Open", inboxAction(20, "open", v.openKey, about = one)))
        if (v.later) b.addAction(action(R.drawable.ic_schedule, "Later 3h", inboxAction(21, "later", w.key, version = w.version, about = one)))
        v.choose?.let { b.addAction(action(R.drawable.ic_check, it, inboxAction(22, "choose", w.key, w.letter, w.version, one))) }
        return b.build()
    }

    private fun updateOngoing(asks: Int, waiting: Ongoing.Waiting?) {
        if (waiting != null) {
            val sig = Ongoing.signature(waiting)
            if (sig == lastOngoing) return
            lastOngoing = sig
            val n = waitingNotification(waiting)
            current = n
            post(ONGOING_ID, n)
            return
        }
        setOngoing(when {
            asks < 0 -> "Connected over Tailscale"
            asks == 0 -> "Connected over Tailscale · nothing waiting"
            asks == 1 -> "Connected over Tailscale · 1 ask waiting"
            else -> "Connected over Tailscale · $asks asks waiting"
        })
    }
}
