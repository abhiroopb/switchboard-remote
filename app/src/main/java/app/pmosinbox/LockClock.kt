package app.pmosinbox

/**
 * When the app lock asks again. Pure Kotlin, unit-tested: locked on a cold start, and again once the app has been
 * in the background at least the timeout. Coming back sooner clears the background time. Turning the lock off
 * means no prompt; turning it back on asks on the next return to the app.
 *
 * `checkOnForeground` is called each time a screen of the app starts; `onBackground` when the last one stops.
 */
class LockClock(private val now: () -> Long) {
    @Volatile var unlocked = false
        private set
    private var backgroundSince = -1L

    @Synchronized
    fun checkOnForeground(enabled: Boolean, timeoutMs: Long): Boolean {
        if (!enabled) {
            backgroundSince = -1L
            return false
        }
        val since = backgroundSince
        backgroundSince = -1L
        if (unlocked && since >= 0 && now() - since >= timeoutMs) unlocked = false
        return !unlocked
    }

    @Synchronized
    fun onUnlocked() {
        unlocked = true
        backgroundSince = -1L
    }

    @Synchronized
    fun onBackground() {
        if (unlocked && backgroundSince < 0) backgroundSince = now()
    }

    @Synchronized
    fun lockNow() {
        unlocked = false
        backgroundSince = -1L
    }
}
