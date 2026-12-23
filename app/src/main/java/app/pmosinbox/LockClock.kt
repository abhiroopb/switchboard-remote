package app.pmosinbox

/**
 * When the app lock asks again. Pure Kotlin, unit-tested: locked on a cold start, and again once the app has been
 * in the background at least the timeout. Coming back sooner clears the background time. Turning the lock off
 * means no prompt; turning it back on asks on the next return to the app.
 *
 * `checkOnForeground` is called each time a screen of the app starts or comes back; `onLeaving` when he leaves one, and
 * `onBackground` when the last one stops. Android can say "stopped" seconds after he left, or never when he is back
 * sooner, so the time counts from `onLeaving` (rt-8bc4d183cd7d: 39 of 60 quick returns opened without the lock).
 */
class LockClock(private val now: () -> Long) {
    @Volatile var unlocked = false
        private set
    private var backgroundSince = -1L
    /** One of Android's own boxes (a photo, a permission, the battery question) is over a screen of the app, and no screen
     *  has come back since. He can only get past it by leaving. */
    @Volatile var boxUp = false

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

    /** `sure`: he pressed Home or went to another app. Otherwise the screen only paused, and a pause shorter than BLINK_MS
     *  is Android handing the open screen a tapped notification, never a trip away. */
    @Synchronized
    fun onLeaving(sure: Boolean) {
        if (unlocked && backgroundSince < 0) backgroundSince = now() + if (sure) 0 else BLINK_MS
    }

    @Synchronized
    fun onBackground() {
        if (unlocked) backgroundSince = if (backgroundSince < 0) now() else minOf(backgroundSince, now())
    }

    @Synchronized
    fun lockNow() {
        unlocked = false
        backgroundSince = -1L
    }

    companion object {
        const val BLINK_MS = 500L

        /** Whether a pause is him leaving. Never when the app itself caused it (`own`: one of its screens opens, or the theme
         *  redraws it; `asking`: a photo or a permission). A screen closing on another of the app's, and the unlock prompt,
         *  count only when Android says he left (`hint`). */
        fun leaves(own: Boolean, asking: Boolean, closing: Boolean, prompting: Boolean, hint: Boolean): Boolean =
            !own && !asking && (hint || !closing && !prompting)
    }
}
