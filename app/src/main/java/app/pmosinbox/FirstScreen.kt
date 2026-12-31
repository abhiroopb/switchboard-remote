package app.pmosinbox

import org.json.JSONObject

/**
 * The first screen, fetched while the app lock is still up (2.0.0, rt-b3aebf1cc019; Abhi, Dec 22 2026: "When I open
 * switchboard it takes a few seconds for inbox and cos to update").
 *
 * Opening the app asks the laptop once, for the list, the CoS chat and the modes together (`/api/first`). The answer
 * waits here, in memory, until the lock is passed, then draws as a saved copy: dimmed, with its buttons off. The tab's
 * own request then goes over the connection this one opened, and only its answer turns the buttons on.
 *
 * The laptop never counts this request as the owner looking at the list. A laptop from before it answers 404, and the
 * app opens as it did.
 */
class FirstScreen(private val host: MainActivity) {
    /** `asked`: a tab that heard from the laptop after this keeps what it has. */
    class Copy(val json: JSONObject, val asked: Long, val at: Long)

    private var ready: Copy? = null
    private var gen = 0

    /** Main thread, as the app comes on screen. When no lock is up the open tab asks for itself, so only what it does not
     *  ask for is fetched here. */
    fun ask(locked: Boolean, today: Boolean, onCos: Boolean, done: () -> Unit) {
        drop()
        val cookie = host.prefs.inboxCookie
        if (!host.prefs.paired || cookie == null || Api.preview != null || !NetState.get(host).online()) return
        if (!locked && (onCos || NetState.get(host).saver())) return
        val g = gen
        val path = FirstLogic.path(if (!locked) "" else if (today) "today" else "inbox")
        val asked = System.currentTimeMillis()
        Thread({
            // The tab's own request says what is wrong, so this one never does.
            val json = try { host.api.getJson(path, 20) } catch (e: Throwable) { null }
            if (json != null) host.runOnUiThread {
                // Forgotten, revoked or paired again meanwhile: another laptop's list must never draw.
                if (g == gen && host.prefs.paired && host.prefs.inboxCookie == cookie) {
                    ready = Copy(json, asked, System.currentTimeMillis())
                    done()
                }
            }
        }, "first-screen").start()
    }

    /** The laptop's fingerprint of the Today list that waits here, about to draw. */
    fun tag(): String? = ready?.json?.optJSONObject("today")?.optString("tag")?.takeIf { it.isNotEmpty() }

    /** The answer, once. */
    fun take(): Copy? = ready.also { ready = null }

    /** The app left the screen, or the pairing went. */
    fun drop() { gen++; ready = null }

    companion object {
        /** Debug and test builds only: a line when the next frame draws, which the emulator timing reads. Never any text
         *  from a card or a chat. */
        fun mark(view: android.view.View, what: String) {
            if (!BuildConfig.DEBUG) return
            view.post { view.postOnAnimation { android.util.Log.i("SbFirst", what) } }
        }
    }
}

/** Pure logic, so it is unit-tested without Android. */
object FirstLogic {
    private const val CHAT = "n=50&activity=1&timeline=1&folds=1"

    /** `list`: "today", "inbox", or "" for the chat and the modes alone. */
    fun path(list: String): String = "/api/first?list=$list&tags=1&briefing=page&${InboxCache.FEED.substringAfter('?')}&$CHAT"

    /** A list left for this long is a saved one again when he comes back: its buttons wait for the laptop. */
    const val AWAY_MS = 60_000L
    fun away(hiddenAt: Long, now: Long): Boolean = hiddenAt > 0 && (now - hiddenAt >= AWAY_MS || now < hiddenAt)

    /** Whether the list on screen is still only a saved one after the laptop answered: "nothing new" leaves it as the
     *  laptop last marked it (`here`), and a new list is what the laptop marks it (`sent`). */
    fun saved(unchanged: Boolean, here: Boolean, sent: Boolean): Boolean = if (unchanged) here else sent

    /** Whether a copy asked for at `asked` may draw over what is there, live since `liveAt` (0: nothing live yet). */
    fun newer(asked: Long, liveAt: Long): Boolean = liveAt < asked
}
