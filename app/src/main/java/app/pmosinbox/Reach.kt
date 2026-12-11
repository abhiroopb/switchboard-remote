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

    /** The in-app status line's wording for how long ago the laptop answered. */
    fun statusText(now: Long, lastOkAt: Long): String {
        val mins = (now - lastOkAt) / 60_000
        return when {
            mins < 2 -> "connected"
            now - lastOkAt >= WARN_AFTER_MS -> "can't reach the laptop for ${duration(mins)}"
            else -> "last reached $mins min ago"
        }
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
