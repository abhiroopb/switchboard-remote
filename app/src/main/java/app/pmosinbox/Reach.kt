package app.pmosinbox

/**
 * The phone-side reachability warning (1.5.1). When the watch service has not reached the laptop for 10 minutes while
 * the phone itself is online, the phone says so once, and says so again once it is back. The laptop's own watchdog cannot tell him: its pushes
 * travel over the same Tailscale link. Pure logic, so it is unit tested; InboxWatchService posts the notifications.
 */
object Reach {
    const val WARN_AFTER_MS = 10 * 60_000L

    sealed class Action {
        object None : Action()
        class Warn(val minutes: Long) : Action()
        object Back : Action()
    }

    /** What the watch service keeps between polls: when the current failure run began, and when it warned. */
    data class State(val failSince: Long, val warnedAt: Long)

    /**
     * The 10 minutes count from the first failed poll while the phone itself is online, never from the last success:
     * after a flight the first polls fail while Tailscale reconnects, and that must not read as "8 h without the laptop".
     *
     * @param reached whether this poll reached the laptop
     * @param phoneOnline whether the phone has a validated internet connection other than the VPN. With none (a flight,
     *        no signal) the laptop is not the problem, so the count starts over once the phone is back online.
     */
    fun decide(now: Long, s: State, reached: Boolean, phoneOnline: Boolean): Pair<State, Action> = when {
        reached -> State(0, 0) to (if (s.warnedAt > 0) Action.Back else Action.None)
        !phoneOnline -> s.copy(failSince = 0) to Action.None
        s.failSince <= 0 -> s.copy(failSince = now) to Action.None
        s.warnedAt <= 0 && now - s.failSince >= WARN_AFTER_MS ->
            s.copy(warnedAt = now) to Action.Warn((now - s.failSince) / 60_000)
        else -> s to Action.None
    }

    /**
     * What one answer from the laptop changes, from any part of the app (1.5.2): the last-reached time the header
     * reads, the failure run and the warning. Returns (lastOkAt, state, action); Back when a warning had gone out.
     * The last-reached time moves at most every 5 s, so a busy chat does not write it on every answer.
     */
    fun answered(now: Long, lastOkAt: Long, s: State): Triple<Long, State, Action> {
        val (after, a) = decide(now, s, reached = true, phoneOnline = true)
        return Triple(if (now - lastOkAt >= 5_000L) now else lastOkAt, after, a)
    }

    /**
     * 1.5.2: a feed request that fails right after a slow answer (the laptop's server waking up) is retried once,
     * quietly, before the tab shows "Cannot reach the laptop". `failed()` is true when this failure should show.
     */
    class QuietRetry(private val quietFailures: Int = 1) {
        private var fails = 0
        fun ok() { fails = 0 }
        fun failed(): Boolean = ++fails > quietFailures
        companion object { const val RETRY_MS = 1_500L }
    }

    /**
     * 1.5.2: a feed request counts as stalled when it has been in flight for STALL_MS, longer than its own limits
     * (15 s to connect, then up to 40 s to read a held answer), so the watch only steps in when those failed. Time
     * spent waiting between tries never counts, so the backoff during a real outage is left alone (code review).
     * `stalled()` is true once per request.
     */
    class StreamWatch(private val stallMs: Long = STALL_MS) {
        @Volatile private var since = 0L
        fun begin(now: Long) { since = now }
        fun end() { since = 0L }
        fun stalled(now: Long): Boolean {
            val s = since
            if (s == 0L || now - s < stallMs) return false
            since = 0L
            return true
        }
        companion object {
            const val STALL_MS = 70_000L
            const val CHECK_MS = 10_000L
        }
    }

    /** The in-app status line's wording for how long ago the laptop answered. */
    fun statusText(now: Long, lastOkAt: Long, failSince: Long = 0L): String {
        val mins = (now - lastOkAt) / 60_000
        return when {
            // A miss since the last answer: never "connected" (Tab test pass, rt-6fba775f0425: the header said
            // "connected" for 2 minutes while the Inbox said it could not reach the laptop).
            failSince > lastOkAt && now - lastOkAt < WARN_AFTER_MS -> "not reaching the laptop · last reached ${
                if (mins < 1) "just now" else "$mins min ago"}"
            mins < 2 -> "connected"
            now - lastOkAt >= WARN_AFTER_MS -> "can't reach the laptop for ${duration(mins)}"
            else -> "last reached $mins min ago"
        }
    }

    /**
     * The ongoing "Watching the inbox" line while the laptop does not answer (1.5.6, rt-6fba775f0425; Abhi, Dec 11:
     * "I keep seeing this connecting to the inbox thing"): never "Connecting" once it has answered before, always the
     * last time it answered. `clock` formats a time of day on this device.
     */
    fun watchText(now: Long, lastOkAt: Long, failSince: Long, why: String, clock: (Long) -> String): String {
        val tail = if (why.isBlank()) "" else " ($why)"
        if (lastOkAt <= 0L) return "Connecting to the inbox…$tail"
        val seen = "last connected ${clock(lastOkAt)}"
        return if (failSince > 0 && now - failSince >= WARN_AFTER_MS)
            "Can't reach the laptop for ${duration((now - failSince) / 60_000)} · $seen$tail"
        else "Reconnecting… $seen$tail"
    }

    fun duration(mins: Long): String = when {
        mins < 120 -> "$mins min"
        mins < 48 * 60 -> "${mins / 60} h"
        else -> "${mins / (24 * 60)} days"
    }

    const val WARN_TITLE = "Can't reach the laptop"
    fun warnBody(minutes: Long): String =
        "Switchboard has not reached the laptop for ${duration(minutes)}. Check that Tailscale is on and connected " +
            "on this phone. If it is, the laptop or its connection is down; its watchdog keeps trying to fix it."
    /** Tailscale reached the laptop but its Switchboard server did not answer (a 502, 503 or 504 from serve). */
    fun serverBody(minutes: Long): String =
        "The laptop is reachable over Tailscale, but its Switchboard server has not answered for ${duration(minutes)}. " +
            "The laptop restarts it within 10 minutes on its own; if this stays, ask CoS once it answers."
    const val BACK_TITLE = "Laptop reachable again"
    const val BACK_BODY = "Switchboard reached the laptop again."
}
