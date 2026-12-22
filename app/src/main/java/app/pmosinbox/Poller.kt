package app.pmosinbox

import android.os.Handler
import android.os.Looper
import org.json.JSONObject

/**
 * One held request at a time to a laptop feed (/api/inbox, /api/cos, /api/workers): `?v=<version>&wait=25`. The
 * laptop answers at once when the version changed, else after up to 25 s. A restart (open, pull to refresh, after a
 * send) asks again with no version, so the screen shows the live list right away. Results arrive on the main thread.
 */
class Poller(
    private val host: MainActivity,
    private val name: String,
    private val path: String,
    private val onData: (JSONObject) -> Unit,
    private val onProblem: (String) -> Unit,
    /** When set, a 404 means the feed is gone for good (a worker tab that closed): polling stops and this runs once,
     *  instead of an error line that retries forever (1.4). */
    private val onGone: (() -> Unit)? = null,
    /** The fingerprint of the list already on screen, so an opening request that would send the same list again gets a word instead
     *  (`have=`, rt-b3aebf1cc019). The laptop still counts it as an opening. */
    private val have: (() -> String)? = null,
) {
    @Volatile private var active = false
    @Volatile private var gen = 0
    private var thread: Thread? = null
    /** 1.5.2: notices a stream that stopped answering (a read hung on a dead connection after a network change or a
     *  laptop restart, or a poll thread that died) and starts a fresh request; the tab says "Reconnecting…". The
     *  owner, Dec 10 2026: the CoS chat sat on "CoS · Idle" with 30 minutes of replies missing. */
    private val watch = Reach.StreamWatch()
    /** A problem line is up: the next answer redraws the feed even when its version did not change (1.5.2). */
    @Volatile private var problemShown = false

    /** Every problem line goes through here (main thread). */
    private fun problem(text: String) {
        problemShown = true
        onProblem(text)
    }
    private val main = Handler(Looper.getMainLooper())
    private val net = NetState.get(host)
    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            // rt-3394c3667ffb: with no network a request is waiting for one on purpose, never stalled.
            if (net.online() && (watch.stalled(System.currentTimeMillis()) || thread?.isAlive != true)) {
                problem(RECONNECTING)
                now()
            }
            main.postDelayed(this, Reach.StreamWatch.CHECK_MS)
        }
    }

    fun start() {
        if (active) {
            if (thread?.isAlive != true) now()   // a thread that died must not leave the feed frozen
            return
        }
        active = true
        now()
        main.removeCallbacks(tick)
        main.postDelayed(tick, Reach.StreamWatch.CHECK_MS)
    }

    fun stop() {
        active = false
        main.removeCallbacks(tick)
        gen++
        thread?.interrupt()
        thread = null
    }

    /** A fresh request now; an older thread still in a blocking read is retired by its generation. */
    fun now() {
        watch.end()   // the retired request no longer counts; the new thread starts its own clock
        gen++
        thread?.interrupt()
        val g = gen
        val held = have?.invoke().orEmpty()
        if (active) thread = Thread({ loop(g, held) }, name).also { it.start() }
    }

    private fun loop(g: Int, held: String) {
        var version = ""   // per thread: a retired thread can never move a newer one's version (code review)
        var backoff = 3_000L
        val quiet = Reach.QuietRetry()   // 1.5.2: a slow or dropped answer retries once before the tab says so
        while (active && g == gen) {
            try {
                // rt-3394c3667ffb: no network of the phone's own, no request. The tab says so once and the thread
                // waits for Android to report a network (looking again every 30 s while the app is open).
                if (!net.online()) {
                    host.runOnUiThread { if (active && g == gen) problem(NetPolicy.OFFLINE_PROBLEM) }
                    while (active && g == gen && !net.awaitOnline(30_000)) { }
                    if (!active || g != gen) return
                    backoff = 3_000L
                }
                val wait = if (version.isEmpty()) 0 else 25
                val sep = if (path.contains('?')) '&' else '?'
                if (g == gen) watch.begin(System.currentTimeMillis())
                val json = try { host.api.getJson("$path${sep}v=$version&wait=$wait" + if (version.isEmpty() && held.isNotEmpty()) "&have=$held" else "") } finally { if (g == gen) watch.end() }
                if (g != gen) return
                backoff = 3_000L
                quiet.ok()
                val v = json.optString("version")
                if (v.isEmpty()) {
                    pause(backoff)   // never an empty feed shown as "nothing waiting"
                } else if (v != version || problemShown) {
                    version = v
                    host.runOnUiThread { if (active && g == gen) { problemShown = false; onData(json) } }
                } else {
                    pause(1_500)   // answered early with nothing new (the laptop's held slots were full)
                }
            } catch (e: InterruptedException) {
                return
            } catch (e: Api.Failed) {
                if (e.code == 404 && onGone != null) {
                    active = false
                    host.runOnUiThread { if (g == gen) onGone.invoke() }
                    return
                }
                val why = e.plain()
                if (quiet.failed()) {
                    host.runOnUiThread { if (g == gen) problem(why) }
                    pause(backoff)
                    backoff = (backoff * 2).coerceAtMost(NetPolicy.screenCap(net.saver()))
                } else {
                    host.runOnUiThread { if (g == gen) problem(RECONNECTING) }
                    pause(Reach.QuietRetry.RETRY_MS)
                }
            } catch (e: Api.Unpaired) {
                host.runOnUiThread { if (g == gen) problem("Not paired. Open Settings and pick Pair again.") }
                pause(30_000)
            } catch (e: Throwable) {   // 1.5.2: an Error too, so the poll thread never dies and freezes the feed
                if (quiet.failed()) {
                    host.runOnUiThread { if (g == gen) problem("Cannot reach the laptop. Is Tailscale on?") }
                    pause(backoff)
                    backoff = (backoff * 2).coerceAtMost(NetPolicy.screenCap(net.saver()))
                } else {
                    host.runOnUiThread { if (g == gen) problem(RECONNECTING) }
                    pause(Reach.QuietRetry.RETRY_MS)
                }
            }
        }
    }

    private fun pause(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }

    companion object {
        const val RECONNECTING = "Reconnecting…"
    }
}
