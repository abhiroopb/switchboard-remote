package app.pmosinbox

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
) {
    @Volatile private var active = false
    @Volatile private var gen = 0
    private var thread: Thread? = null

    fun start() {
        if (active) return
        active = true
        now()
    }

    fun stop() {
        active = false
        gen++
        thread?.interrupt()
        thread = null
    }

    /** A fresh request now; an older thread still in a blocking read is retired by its generation. */
    fun now() {
        gen++
        thread?.interrupt()
        val g = gen
        if (active) thread = Thread({ loop(g) }, name).also { it.start() }
    }

    private fun loop(g: Int) {
        var version = ""   // per thread: a retired thread can never move a newer one's version (code review)
        var backoff = 3_000L
        while (active && g == gen) {
            try {
                val wait = if (version.isEmpty()) 0 else 25
                val sep = if (path.contains('?')) '&' else '?'
                val json = host.api.getJson("$path${sep}v=$version&wait=$wait")
                if (g != gen) return
                backoff = 3_000L
                val v = json.optString("version")
                if (v.isEmpty()) {
                    pause(backoff)   // never an empty feed shown as "nothing waiting"
                } else if (v != version) {
                    version = v
                    host.runOnUiThread { if (active && g == gen) onData(json) }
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
                host.runOnUiThread { if (g == gen) onProblem(why) }
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            } catch (e: Api.Unpaired) {
                host.runOnUiThread { if (g == gen) onProblem("Not paired. Open the menu and pair again.") }
                pause(30_000)
            } catch (e: Exception) {
                host.runOnUiThread { if (g == gen) onProblem("Cannot reach the laptop. Is Tailscale on?") }
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun pause(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }
}
