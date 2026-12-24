package app.pmosinbox

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The app lock (the owner, Dec 9 2026: "Can I set all of it to use Biometric auth or a pincode?"). Fingerprint or face,
 * falling back to the phone's own PIN, pattern or password (BIOMETRIC_STRONG or DEVICE_CREDENTIAL), on a cold
 * start and after the timeout in the background (5 minutes by default). On by default; a toggle and the timeout
 * are in Settings. Notifications still arrive while locked, but carry no ask text (InboxWatchService), and opening
 * one shows this lock first.
 */
class RemoteApp : Application() {
    val clock = LockClock { SystemClock.elapsedRealtime() }
    private var started = 0

    override fun onCreate() {
        super.onCreate()
        ViewerActivity.clearLeftovers(cacheDir)
        java.io.File(cacheDir, Dictation.FILE).delete()   // 1.8.0: a recording left by a crash or force-stop (security review)
        // The preview build (debug only) fills the app with invented sample data; a release build has no such class.
        if (BuildConfig.DEBUG) try {
            Class.forName("app.pmosinbox.PreviewData").getMethod("install", android.content.Context::class.java).invoke(null, this)
        } catch (e: Exception) { }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { started++ }
            override fun onActivityStopped(a: Activity) {
                started--
                if (started <= 0 && !a.isChangingConfigurations) clock.onBackground()
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }
}

/**
 * Every screen of the app extends this. While locked, the app's own content is made invisible, unfocusable and
 * hidden from accessibility services (a cover on top is not enough: a keyboard or screen reader could still reach
 * views under it), open dialogs are dismissed when the app leaves the screen, and turning the lock off needs the
 * same unlock.
 */
abstract class LockedActivity : androidx.appcompat.app.AppCompatActivity() {

    lateinit var prefs: Prefs
    private var cover: View? = null
    private var prompting = false
    private var cancel: CancellationSignal? = null
    private val dialogs = mutableListOf<android.app.Dialog>()
    private val popups = mutableListOf<android.widget.PopupMenu>()
    /** True between onStart and onStop: an intent that arrives then may be handled once unlocked. Readable by the tabs
     *  (rt-001308af7ada) so a late network answer never opens a dialog over a stopped or locked screen. */
    var started = false
        private set

    /**
     * Whether an answer that arrives later may open a dialog or sheet now (rt-001308af7ada). A sheet shown while the
     * activity was stopped drew above the lock screen when the owner came back (a separate window), and one shown after
     * the activity was destroyed crashed the app with BadTokenException.
     */
    fun canShowDialog(): Boolean = !isFinishing && !isDestroyed && started && !isLocked

    /** A line at the bottom of this screen, with one action when `go` is given. MainActivity keeps it clear of its own bars. */
    protected open fun line(text: String, action: String, ms: Int, go: (() -> Unit)?) {
        val on = findViewById<View>(android.R.id.content) ?: return
        val bar = com.google.android.material.snackbar.Snackbar.make(on, text, ms)
        bar.view.findViewById<android.widget.TextView>(com.google.android.material.R.id.snackbar_text)?.maxLines = 4
        if (go != null) bar.setAction(action) { go() }
        bar.show()
        saying = bar
    }
    private var saying: com.google.android.material.snackbar.Snackbar? = null

    /** A line for whichever of the app's screens is in front. One said as a screen closes waits for the screen under it
     *  (a tap on an open email closes it, and its Undo shows on the page he comes back to). */
    private class Said(val text: String, val action: String, val until: Long, val go: (() -> Unit)?)

    private fun sayNext() {
        val s = next ?: return
        if (isLocked || isFinishing) return
        next = null
        val left = s.until - SystemClock.uptimeMillis()
        if (left > 700) line(s.text, s.action, left.toInt().coerceAtMost(8000), s.go)
    }

    companion object {
        private var front: java.lang.ref.WeakReference<LockedActivity>? = null
        private var next: Said? = null
        /** Main thread. `ms` is how long it stays, and how long its action still works. */
        fun tell(text: String, action: String = "", ms: Int = 4000, go: (() -> Unit)? = null) {
            val a = front?.get()?.takeIf { it.canShowDialog() }
            if (a != null) a.line(text, action, ms, go)
            else next = Said(text, action, SystemClock.uptimeMillis() + if (go == null) 60_000L else ms.toLong(), go)
        }
    }

    private val clock: LockClock get() = (application as RemoteApp).clock

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
    }

    override fun onStart() {
        super.onStart()
        started = true
        paused = false
        ownPause = false   // one left over from a screen that never opened
        boxNext = false
        applyRecents()
        if (clock.boxUp) clock.onLeaving(sure = true)
        val locking = clock.checkOnForeground(lockActive(), prefs.lockTimeoutMin * 60_000L)
        if (keepDialogs) {
            keepDialogs = false
            // Back from the photo picker or the camera: a sheet kept open is dismissed only if the lock shows now,
            // so no dialog ever draws above the cover.
            if (locking) dismissDialogs()
        }
        if (locking) showCover() else hideCover()
    }

    override fun onResume() {
        super.onResume()
        lockIfAway()
        front = java.lang.ref.WeakReference(this)
        window.decorView.post { if (front?.get() === this) sayNext() }
        paused = false
        clock.boxUp = false
        keepDialogs = false   // its photo or permission is answered: the next time he leaves counts
        if (cover != null && !prompting) prompt()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // Android's own box was over the app and he comes back past it: he left from there (security review).
        if (clock.boxUp) clock.onLeaving(sure = true)
        lockIfAway()   // before a tapped notification opens anything
        if (cover == null) paused = false   // what it opens now is one of the app's own screens
    }

    /** Back before Android stopped this screen, so onStart never runs: the lock is checked here. */
    private fun lockIfAway() {
        if (!started || cover != null || !clock.checkOnForeground(lockActive(), prefs.lockTimeoutMin * 60_000L)) return
        dismissDialogs()
        popups.toList().forEach { it.dismiss() }
        popups.clear()
        showCover()
    }

    private var paused = true
    private var leaveHint = false
    /** Back is about to leave the app, which gives no hint of its own. */
    fun leavingByBack() { leaveHint = true }
    /** The next pause is one of the app's own screens opening. */
    private var ownPause = false
    /** The next pause is Android asking him something for the app, in a box over it. */
    private var boxNext = false
    fun boxNext(on: Boolean = true) { boxNext = on }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        leaveHint = true
    }

    override fun onPause() {
        paused = true
        if (front?.get() === this) front = null
        val asking = keepDialogs || boxNext
        clock.boxUp = asking
        if (LockClock.leaves(own = ownPause || isChangingConfigurations, asking, closing = isFinishing && !isTaskRoot, prompting, leaveHint)) {
            clock.onLeaving(sure = leaveHint)
            // "Every time": covered as he leaves, so not even the last picture shows on the way back (security review).
            if (leaveHint && prefs.lockTimeoutMin == 0 && lockActive()) lockIfAway()
        }
        ownPause = false
        boxNext = false
        leaveHint = false
        super.onPause()
    }

    // Every way to open a screen ends here.
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun startActivityForResult(intent: android.content.Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        // Only from the screen in front: one opened late, after he left, has no pause of its own to come.
        if (paused) return
        if (intent.component?.packageName == packageName) ownPause = true
        else if (intent.action == android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) boxNext = true
    }

    override fun onStop() {
        started = false
        // The prompt is left alone here: on Android 10 the PIN screen is a separate activity that stops this one, and
        // cancelling would loop. The system ends the prompt itself when the app leaves (onAuthenticationError).
        if (!keepDialogs) dismissDialogs()
        popups.toList().forEach { it.dismiss() }
        popups.clear()
        super.onStop()
    }

    /** `typed`: false leaves up a dialog he is writing in, so a tapped notification never costs him the words (2.0.0). */
    fun dismissDialogs(typed: Boolean = true) {
        val stay = if (typed) emptyList() else dialogs.filter { !(it.currentFocus as? android.widget.EditText)?.text.isNullOrBlank() }
        dialogs.toList().filter { it !in stay }.forEach { try { it.dismiss() } catch (e: Exception) { } }
        dialogs.retainAll(stay.toSet())
    }

    /** True while the app's own photo picker or camera request is on screen (rt-b7265fdc4a3d): the answer or
     *  new-worker sheet that asked for the image stays open, unless the lock shows on the way back. */
    private var keepDialogs = false

    fun keepDialogsWhileAway(keep: Boolean = true) { keepDialogs = keep }

    val isLocked: Boolean get() = cover != null

    /** Whether the lock applies: switched on, and the phone has a screen lock to check against. */
    fun lockActive(): Boolean = !BuildConfig.TEST_NO_LOCK && prefs.lockEnabled && deviceSecure()

    /** Called once the content may be shown (right away when unlocked, else after the prompt passes). */
    protected open fun onUnlockedContent() {}

    /** Dialogs and menus are their own windows, drawn above the cover: each one is dismissed when the app leaves. */
    fun track(d: android.app.Dialog, onDismiss: (() -> Unit)? = null): android.app.Dialog {
        dialogs.add(d); d.setOnDismissListener { dialogs.remove(d); onDismiss?.invoke() }; return d
    }
    fun track(p: android.widget.PopupMenu): android.widget.PopupMenu { popups.add(p); p.setOnDismissListener { popups.remove(p) }; return p }

    /** Hide what the app shows from the recents screen while the lock is on. Android 13+ keeps screenshots working;
     *  older versions use FLAG_SECURE, which also blocks screenshots. */
    fun applyRecents() {
        // An open code, approval or email keeps its own block, whatever the lock's setting (security review).
        val on = prefs.lockEnabled
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!on)
        else if (on) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else if (!contentSecure) window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** What is open on this screen must stay out of screenshots (TodaySheet, InboxTab). */
    val contentSecure: Boolean get() = !alwaysPictured && (cardSecure || alertSecure || mailSecure.isNotEmpty())
    /** True while the CoS chat is what this screen shows. Abhi, Thu Dec 24 2026: "Allow screenshots in CoS." So nothing left
     *  open on another tab can ever block one there. */
    protected open val alwaysPictured: Boolean get() = false
    /** What is on this screen changed as a whole (another tab): the block follows it. */
    protected fun secureAgain() {
        if (contentSecure) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); applyRecents() }
    }
    private var cardSecure = false
    private var alertSecure = false
    /** The email blocks on screen that may hold a code (MailPane). Each has its own say, whatever card or tab it is in. */
    private val mailSecure = HashSet<Any>()
    fun secureMail(who: Any, on: Boolean) { val was = contentSecure; if (on) mailSecure.add(who) else mailSecure.remove(who); secure(was) }

    fun secureContent(on: Boolean) { val was = contentSecure; cardSecure = on; secure(was) }

    /** The page a tapped notification opens (AlertScreen) has its own say, so closing it never opens up the card under it. */
    fun secureAlert(on: Boolean) { val was = contentSecure; alertSecure = on; secure(was) }

    private fun secure(was: Boolean) {
        if (contentSecure) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else if (was) { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE); applyRecents() }
    }

    fun deviceSecure(): Boolean = getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    private fun appContent(): View? {
        val parent = findViewById<ViewGroup>(android.R.id.content) ?: return null
        return (0 until parent.childCount).map { parent.getChildAt(it) }.firstOrNull { it !== cover }
    }

    override fun onDestroy() {
        cancel?.cancel()
        super.onDestroy()
    }

    /** Called as the lock cover goes up (rt-001308af7ada: a dictation stops, so the mic never listens behind it). */
    protected open fun onLocked() {}

    private fun showCover() {
        if (cover != null) return
        onLocked()
        saying?.dismiss()       // its Undo would work without the unlock (security review)
        saying = null
        appContent()?.apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            (this as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        currentFocus?.let { f ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(f.windowToken, 0)
            f.clearFocus()
        }
        val pal = Palette(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(pal.bg)
            isClickable = true
            isFocusable = true
            elevation = dp(24).toFloat()      // over any other line at the bottom of the screen, which has a height of its own
            outlineProvider = null
        }
        box.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_brand)
            contentDescription = null
        }, LinearLayout.LayoutParams(dp(72), dp(72)))
        box.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            typeface = TodayLook.face(context, 600)
            setTextColor(pal.ink)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })
        box.addView(TextView(this).apply {
            text = "Locked. Unlock with your fingerprint, face or PIN."
            textSize = 16f
            setTextColor(pal.muted)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(8), dp(24), dp(24))
        })
        box.addView(Ui.button(this, "Unlock", "filled", R.drawable.ic_lock, compact = true) { prompt() },
            android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))   // never stretched across a tablet
        addContentView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cover = box
    }

    private fun hideCover() {
        val c = cover
        if (c != null) {
            (c.parent as? ViewGroup)?.removeView(c)
            cover = null
        }
        appContent()?.apply {
            visibility = View.VISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            (this as? ViewGroup)?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        onUnlockedContent()
        window.decorView.post { if (front?.get() === this) sayNext() }
    }

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    private fun prompt() {
        if (prompting) return
        if (!deviceSecure()) {   // no screen lock on the phone: nothing to check against (Settings says so)
            clock.onUnlocked()
            hideCover()
            return
        }
        authenticate("Unlock ${getString(R.string.app_name)}") {
            clock.onUnlocked()
            hideCover()
        }
    }

    /** The same check as the lock, for a sensitive change (turning the lock off). Runs onOk only on success. */
    fun confirmIdentity(title: String, onOk: () -> Unit) {
        if (!deviceSecure()) { onOk(); return }
        authenticate(title, onOk)
    }

    private fun authenticate(title: String, onOk: () -> Unit) {
        if (prompting) return
        prompting = true
        val builder = BiometricPrompt.Builder(this)
            .setTitle(title)
            .setSubtitle("Fingerprint, face or your phone's PIN")
            .setConfirmationRequired(false)
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            builder.setDeviceCredentialAllowed(true)
        }
        val signal = CancellationSignal()
        cancel = signal
        builder.build().authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                prompting = false
                onOk()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                prompting = false   // cancelled or locked out: the cover stays, with its Unlock button
            }
        })
    }

    /** Lock at once (Settings, Lock now). */
    fun lockNow() {
        clock.lockNow()
        showCover()
        prompt()
    }

    fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
