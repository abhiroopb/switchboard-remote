package app.pmosinbox

/**
 * When a 401 from the laptop really means the pairing is gone (rt-001308af7ada, trip hardening, Dec 11 2026).
 *
 * One 401 used to unpair the phone for good: the watch set `paired = false`, stopped, and the app showed only the
 * setup screen. Pairing again needs `inbox_server.py pair` run in the owner's own PowerShell on the laptop, which is
 * out of reach for two months of travel. A single 401 can come from a transient read of the laptop's device list (a
 * Windows file replace racing a read), so the phone now unpairs only after COUNT refusals in a row that span at least
 * SPAN_MS. Until then the watch keeps polling with its backoff and says the laptop refused it.
 */
object Refusals {
    const val COUNT = 3
    const val SPAN_MS = 120_000L
    const val STATUS = "The laptop refused this device; retrying"

    data class State(val count: Int = 0, val firstAt: Long = 0L)

    /** A 401 at `now` (SystemClock.elapsedRealtime(), so a wall-clock change never shortens or stretches the span):
     *  the new state, and whether the pairing should now be dropped. */
    fun refused(now: Long, s: State): Pair<State, Boolean> {
        val next = if (s.count == 0) State(1, now) else State(s.count + 1, s.firstAt)
        return next to (next.count >= COUNT && now - next.firstAt >= SPAN_MS)
    }

    /** Any other answer from the laptop (an OK, or an error that is not a 401) ends the run of refusals. */
    fun answered(): State = State()
}
