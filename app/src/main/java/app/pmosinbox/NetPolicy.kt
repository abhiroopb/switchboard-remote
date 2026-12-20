package app.pmosinbox

/**
 * When Switchboard talks to the laptop, and when it stays quiet (rt-3394c3667ffb). Abhi, Sun Dec 20 2026, after a
 * weak signal ran the Pixel's battery down: "Can you ensure this doesn't happen in the future. Perhaps stopping trying
 * to access the Internet if it's not available".
 *
 * - **No network.** With no network of the phone's own that Android has validated (none at all, or one Android could
 *   not confirm reaches the internet, or a suspended mobile link), Switchboard makes no request. It waits for Android's
 *   network callback, and looks again on its own only every OFFLINE_CHECK_MS, in case a callback went missing.
 * - **Failures back off.** 5 s, 10 s, 20 s and so on, up to CAP_MS. Before, a network that came or went reset the
 *   wait to 5 s every time, so a signal flapping between bars meant a new request (and a Tailscale handshake) every
 *   few seconds.
 * - **Coming back.** A validated network that comes back ends a wait at once, unless a try started under MIN_GAP_MS
 *   ago: a flapping signal gets at most one fresh try every two minutes that way.
 * - **Battery saver.** The backoff starts at 15 s and stops at 10 minutes, and a quiet held poll (nothing new) is
 *   followed by a SAVER_POLL_GAP_MS pause, so the background watch asks about once every two minutes.
 *
 * Pure logic, so it is unit tested. NetState reads Android; InboxWatchService, Poller, PhoneFeed and Outbox follow it.
 */
object NetPolicy {
    const val FIRST_MS = 5_000L
    const val CAP_MS = 5 * 60_000L
    const val SAVER_FIRST_MS = 15_000L
    const val SAVER_CAP_MS = 10 * 60_000L
    /** With no network, the background watch still looks this often, in case Android's callback went missing. */
    const val OFFLINE_CHECK_MS = 15 * 60_000L
    /** A network coming back starts a fresh try at once only when the last try began at least this long ago. */
    const val MIN_GAP_MS = 2 * 60_000L
    /** Battery saver: the pause after a held poll that brought nothing new. */
    const val SAVER_POLL_GAP_MS = 60_000L
    /** The open app's own feeds (screen on, he is looking at it): shorter caps. */
    const val SCREEN_CAP_MS = 60_000L
    const val SCREEN_SAVER_CAP_MS = 120_000L
    /** After a cut, the failure count drops to this, so a failed try right after a network change waits 80 s, never
     *  5 min, and a flapping signal never restarts the run from 5 s. */
    const val FAILURES_AFTER_CUT = 4

    /** The longest a request can be in flight (20 s to connect, 75 s for a held read): an answer that old says nothing
     *  about a network that changed since. */
    const val IN_FLIGHT_MS = 75_000L

    const val OFFLINE_LINE ="No network on this phone. Switchboard waits for one"
    const val OFFLINE_PROBLEM = "No network on this phone. Waiting for one…"

    fun first(saver: Boolean): Long = if (saver) SAVER_FIRST_MS else FIRST_MS
    fun cap(saver: Boolean): Long = if (saver) SAVER_CAP_MS else CAP_MS
    fun screenCap(saver: Boolean): Long = if (saver) SCREEN_SAVER_CAP_MS else SCREEN_CAP_MS

    /** The wait after the n-th failure in a row (n from 1): first, doubled each time, never over the cap. */
    fun backoff(failures: Int, saver: Boolean, cap: Long = cap(saver)): Long {
        if (failures <= 0) return 0L
        val shift = (failures - 1).coerceAtMost(20)   // 15 s << 20 still fits a Long; the cap ends it long before
        return (first(saver) shl shift).coerceAtMost(cap)
    }

    /** How long a returning network must still wait before a fresh try: 0 when one may start now. */
    fun gapLeft(now: Long, lastTryAt: Long): Long =
        if (lastTryAt <= 0L) 0L else (lastTryAt + MIN_GAP_MS - now).coerceIn(0L, MIN_GAP_MS)

    /**
     * When a network Android has not validated gets its next try: two minutes after the last try, or the failure
     * backoff if that is longer, so a hotel Wi-Fi that never reaches the laptop settles to one try every 5 minutes.
     */
    fun maybeDue(lastTryAt: Long, failures: Int, saver: Boolean): Long =
        if (lastTryAt <= 0L) 0L else lastTryAt + maxOf(MIN_GAP_MS, backoff(failures, saver))

    /** The pause after a good answer: none, or SAVER_POLL_GAP_MS on battery saver when nothing new came. */
    fun afterOk(saver: Boolean, quiet: Boolean): Long = if (saver && quiet) SAVER_POLL_GAP_MS else 0L

    /** What Android says about one network of the phone's own (never the Tailscale VPN). */
    data class Link(val internet: Boolean, val validated: Boolean, val suspended: Boolean)

    fun usable(l: Link): Boolean = l.internet && l.validated && !l.suspended

    /** Up and not suspended, validated or not: a network that may still reach the laptop. */
    fun present(l: Link): Boolean = l.internet && !l.suspended

    /**
     * Whether the phone is online. `known` is false when the network callback could not be registered: then nothing
     * is known, and Switchboard behaves as before (online), so a failed registration never silences its pushes.
     * `vouched`: the laptop answered on the networks up now, so a network Android has not validated (a half-done
     * hotel login, a network that blocks Google's check) still counts when it plainly reaches the laptop. It counts
     * only while some network is up and not suspended, so a dead zone or airplane mode is never online (code review).
     */
    fun online(links: Collection<Link>, known: Boolean, vouched: Boolean = false): Boolean =
        !known || links.any(::usable) || (vouched && links.any(::present))

    /** The failure run of one loop: grows on failures, clears on an answer, and drops back when a network returns. */
    class Backoff(private val capOf: (Boolean) -> Long = ::cap) {
        var failures = 0
            private set

        fun ok() { failures = 0 }

        /** One more failure: the wait before the next try. */
        fun failed(saver: Boolean): Long {
            failures++
            return backoff(failures, saver, capOf(saver))
        }

        /** A network came back and ended the wait: keep a little of the run, so a flap cannot reset it to 5 s. */
        fun cut() { failures = failures.coerceAtMost(FAILURES_AFTER_CUT) }
    }
}
