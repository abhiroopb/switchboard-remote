package app.pmosinbox

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject

/**
 * One email reply, whole, and the only place in the app that sends one (Switchboard 2.0.0, rt-7a982e06ed4a). He reads every
 * field to the end, then his fingerprint signs that same `Email`. The rules are in SendLogic and SendKey, and in
 * phone_send.py on the laptop.
 *
 * Leaving the page, the app lock and the clock each end an approval, and coming back asks the laptop again. Nothing is
 * held for later or tried twice. A tap that came through another app's window does nothing.
 */
class SendActivity : LockedActivity() {

    /** A send that has left the phone. It outlives the page, so turning dark mode on never loses what came of it. */
    private class Run(val draft: String, val to: String, val terms: String, val subject: String) {
        @Volatile var end: SendLogic.End? = null
        @Volatile var message = ""
        var seen: (() -> Unit)? = null       // these two on the main thread only
        var shown = false                    // he has read what came of it
    }

    private lateinit var api: Api
    private lateinit var pal: Palette
    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var box: LinearLayout
    private val id get() = intent.getStringExtra(ID).orEmpty()
    private val hand = Handler(Looper.getMainLooper())
    private var seq = 0

    /** What he is looking at and may approve. Null at every other moment. */
    private var email: SendLogic.Email? = null
    private var endsAt = 0L
    private var signing: CancellationSignal? = null
    private var go: TextView? = null
    private val seen = { showRun() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MailActivity.blockScreenshots(this)
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        api = Api(prefs)
        pal = Palette(this)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(12), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { finish() })
        bar.addView(Ui.text(this, "Send", 20f, pal.ink, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        box = Ui.vbox(this, 16, 8)
        scroll = ScrollView(this).apply {
            addView(box)
            isFillViewport = true
            setOnScrollChangeListener { _, _, _, _, _ -> atEnd() }
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> atEnd() }
        }
        root.addView(Ui.column(scroll, 720), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        MailActivity.blockScreenshots(this)   // applyRecents clears the flag on older Android while the lock is off
    }

    /** Every time he comes to the page, with the lock open. */
    override fun onUnlockedContent() {
        val r = run
        if (r != null && r.draft == id) { r.seen = seen; showRun() } else load()
    }

    override fun onLocked() = drop()

    override fun onStop() {
        drop()
        super.onStop()
    }

    override fun onDestroy() {
        run?.let { r ->
            if (r.seen === seen) r.seen = null
            // One with no known outcome stays, so coming back never looks like a fresh start.
            if (isFinishing && r.shown && r.draft == id && r.end != SendLogic.End.UNKNOWN) run = null
        }
        super.onDestroy()
    }

    /** The approval ends here. An answer or a fingerprint that comes later finds nothing to act on. */
    private fun drop() {
        seq++
        email = null
        go = null
        hand.removeCallbacksAndMessages(null)
        signing?.cancel()
        signing = null
        if (::box.isInitialized) box.removeAllViews()
    }

    // --- reading it --------------------------------------------------------------------------------------------------

    private fun load(checking: Boolean = false) {
        drop()
        val mine = seq
        val asked = SystemClock.elapsedRealtime()      // the laptop's clock starts later than this one, so ours runs out first
        box.addView(muted("Reading it from your laptop."))
        Thread {
            var said = ""
            val got: JSONObject? = try { api.getJson(SendLogic.look(id), 60) } catch (e: Api.Failed) { said = e.plain(); e.body }
            catch (e: Api.Unpaired) { said = "Pair the laptop first (menu, Pair again)."; null }
            catch (e: Exception) { said = "Cannot reach the laptop."; null }
            val own = try { SendKey.existing()?.let { SendLogic.code(it) }.orEmpty() } catch (e: Exception) { "" }
            runOnUiThread {
                if (isDestroyed || mine != seq || !started || isLocked) return@runOnUiThread
                box.removeAllViews()
                when (SendLogic.page(got?.opt("ok") == true, got?.optString("key").orEmpty(), got?.optString("code").orEmpty(), own)) {
                    SendLogic.Page.SET_UP -> setUp()
                    SendLogic.Page.WAITING -> { waiting(own); if (checking) say("Not on yet. Send CoS the line first.") }
                    SendLogic.Page.EMAIL -> SendLogic.parse(got!!, id)?.let { show(it, asked) }
                        ?: box.addView(TodayLook.blank(this, 1f, "✋", "This one can't be sent from here",
                            "Part of it can't be shown on this screen, so it can't be approved. CoS can send it.").apply {
                            addView(main("Back to drafts") { finish() }, TodayLook.wide(dp(28)))
                        })
                    SendLogic.Page.NO -> MailLogic.plain(got?.optString("message").orEmpty()).ifBlank { said }.let {
                        if (got?.optString("state") == "going") trouble("It's going out now", it, "✉️", "Look again") else trouble("It can't be sent now", it)
                    }
                }
            }
        }.start()
    }

    private fun trouble(name: String, words: String, mark: String = "🔌", again: String = "Try again") {
        box.addView(TodayLook.trouble(this, 1f, name, words, mark, again) { load() })
    }

    /** What he should know before he sends: the laptop's own warnings and letters from another alphabet. */
    private fun warning(words: String): TextView = Ui.text(this, words, 16f, pal.error).apply { setPadding(dp(4), dp(8), dp(4), 0); setLineSpacing(0f, 1.2f) }

    private fun show(e: SendLogic.Email, asked: Long) {
        email = e
        endsAt = asked + e.minutes * 60_000L
        box.addView(Ui.text(this, "Read it to the end", 24f, pal.ink, bold = true).apply { isAccessibilityHeading = true; setPadding(dp(4), 0, dp(4), 0) })
        val warn = listOf(e.note, SendLogic.odd(e)).filter { it.isNotBlank() }.joinToString("\n")
        if (warn.isNotBlank()) box.addView(warning(warn))
        box.addView(Ui.group(this).apply { e.lines.forEach { (name, value) -> addView(line(name, value)) } }, TodayLook.wide(dp(12)))
        box.addView(MailActivity.plainText(this, pal, e.body).apply {
            background = TodayLook.round(context, pal.card, TodayLook.skin(pal.night).radius)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }, TodayLook.wide(dp(12)))
        listOf(e.answersFrom, e.answersSubject, e.answersDate).filter { it.isNotBlank() }.joinToString(" · ").let {
            if (it.isNotBlank()) box.addView(muted("The email it answers, not part of what goes out: $it"))
        }
        // The warnings and who it goes to again, right above the button that sends it.
        if (warn.isNotBlank()) box.addView(warning(warn))
        box.addView(Ui.text(this, SendLogic.terms(e), 16f, pal.ink, bold = true).apply { setPadding(dp(4), dp(20), dp(4), 0) })
        go = sendButton(e).also { box.addView(it, TodayLook.wide(dp(8))) }
        box.addView(muted("Nothing goes out until your fingerprint. This page works until ${clock(endsAt)}, or until you leave it.")
            .apply { setPadding(dp(4), dp(8), dp(4), dp(24)) })
        scroll.scrollTo(0, 0)
        hand.postDelayed({
            if (email === e) { drop(); trouble("Time ran out", "Nothing was sent. Read the email again to send it.", "⌛", "Look at it again") }
        }, (endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        scroll.post { atEnd() }
    }

    private fun clock(at: Long): String = DateUtils.formatDateTime(this, System.currentTimeMillis() + at - SystemClock.elapsedRealtime(), DateUtils.FORMAT_SHOW_TIME)

    /** One field. With large text the name goes above, so an address gets the whole width and breaks less. */
    private fun line(name: String, value: String): View = if (resources.configuration.fontScale >= 1.3f) Ui.vbox(this, 16, 12).apply {
        addView(Ui.text(context, name, 14.5f, pal.muted))
        addView(Ui.text(context, value, 15.5f, pal.ink))
    } else Ui.hbox(this).apply {
        gravity = Gravity.TOP
        setPadding(dp(16), dp(12), dp(16), dp(12))
        addView(Ui.text(context, name, 14.5f, pal.muted),
            LinearLayout.LayoutParams((dp(96) * resources.configuration.fontScale.coerceAtLeast(1f)).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(Ui.text(context, value, 15.5f, pal.ink), TodayLook.fill())
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun sendButton(e: SendLogic.Email): TextView {
        val dark = TodayLook.dark(this)
        return TodayLook.button(this, "Send with your fingerprint", TodayLook.main(TodayLook.side(dark), dark), filled = true, sp = 16f, minDp = 56) { approve(e) }
            .apply {
                isEnabled = false
                alpha = 0.45f
                setOnTouchListener { _, touch ->
                    val covered = touch.flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0
                    if (covered && touch.actionMasked == MotionEvent.ACTION_UP) say("Another app is drawing over this page. Close it first. Nothing was sent.")
                    covered
                }
            }
    }

    /** The button wakes half a second after the end of the email is on the screen, so a double tap or a flick never lands on it. */
    private fun atEnd() {
        val button = go ?: return
        if (button.isEnabled || button.tag != null || box.height == 0) return
        if (button.height == 0 || button.bottom > scroll.scrollY + scroll.height) return      // everything he signs is above it
        button.tag = "waking"
        hand.postDelayed({ if (go === button) { button.isEnabled = true; button.alpha = 1f } }, 500)
    }

    // --- his fingerprint ---------------------------------------------------------------------------------------------

    private fun approve(e: SendLogic.Email) {
        if (email !== e || signing != null || SystemClock.elapsedRealtime() >= endsAt) return
        if (!real()) { say(TEST_BUILD); return }
        run?.let { r ->
            if (r.end == null) { say("Another email is still going out. Wait for that one."); return }
            if (!r.shown) {                            // he left before he heard, so that comes first
                r.shown = true
                say("Your email to ${r.to}: " + when (r.end) {
                    SendLogic.End.SENT -> "it went out."
                    SendLogic.End.UNKNOWN -> SendLogic.UNKNOWN_LINE
                    else -> r.message.ifBlank { "that tap sent nothing." }
                } + " Tap Send again for this one.")
                return
            }
        }
        val signer = try { SendKey.signer() } catch (x: Exception) { null }
        if (signer == null) { load(); return }         // the key is gone, so the page for a new one comes up
        val signal = CancellationSignal()
        signing = signal
        val prompt = BiometricPrompt.Builder(this).setTitle("Send this email").setSubtitle(SendLogic.terms(e).substringBefore('\n'))
            .setDescription((SendLogic.terms(e).split('\n').drop(1) + e.fields.getValue("subject")).joinToString("\n")).setConfirmationRequired(true)
            .setNegativeButton("Cancel", mainExecutor) { _, _ -> if (signing === signal) signing = null }
        if (Build.VERSION.SDK_INT >= 30) prompt.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        prompt.build().authenticate(BiometricPrompt.CryptoObject(signer), signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (signing !== signal) return
                signing = null
                if (email !== e || !started || isLocked || SystemClock.elapsedRealtime() >= endsAt) return
                val signed = try {
                    result.cryptoObject!!.signature!!.run { update(SendLogic.statement(e)); sign() }
                } catch (x: Exception) { say("The phone could not sign it. Nothing was sent."); return }
                send(e, signed)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (signing !== signal) return
                signing = null
                if (errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED && errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED)
                    say("$errString Nothing was sent.")
            }
        })
    }

    private fun send(e: SendLogic.Email, signed: ByteArray) {
        val r = Run(e.draft, e.fields.getValue("to"), SendLogic.terms(e), e.fields.getValue("subject"))
        val laptop = api
        run = r
        r.seen = seen
        drop()
        showRun()
        Thread {
            val got = try { laptop.postJson(SendLogic.SEND, JSONObject(SendLogic.request(e, signed)), timeoutS = 120, once = true) } catch (x: Exception) { null }
            r.message = MailLogic.plain(got?.second?.optString("message").orEmpty())
            r.end = SendLogic.end(got?.first ?: 0, got?.second)
            DraftsActivity.stale = true
            Handler(Looper.getMainLooper()).post { r.seen?.invoke() }
        }.start()
    }

    // --- what came of it ---------------------------------------------------------------------------------------------

    private fun showRun() {
        val r = run ?: return
        if (isDestroyed || !started || isLocked) return       // onUnlockedContent shows it when he is back
        drop()
        r.shown = r.end != null
        when (r.end) {
            null -> box.addView(TodayLook.blank(this, 1f, "✉️", "Sending", "${r.terms}\nIt goes on if you leave this page."))
            SendLogic.End.SENT -> box.addView(TodayLook.blank(this, 1f, "✅", "Sent", listOf(r.terms, r.message.removePrefix("Sent.").trim()).filter { it.isNotEmpty() }.joinToString("\n")).apply {
                addView(main("Done") { finish() }, TodayLook.wide(dp(28)))
            })
            SendLogic.End.REFUSED -> box.addView(TodayLook.blank(this, 1f, "✋", "This tap sent nothing", r.message.removeSuffix("This tap sent nothing.").trim().ifBlank { "The laptop refused it." }).apply {
                addView(main("Look at it again") { run = null; load() }, TodayLook.wide(dp(28)))
            })
            SendLogic.End.UNKNOWN -> folder(r)
        }
    }

    /** No clear answer: say so, and show what his Sent folder holds. Nothing here sends or frees the draft. */
    private fun folder(r: Run) {
        drop()
        val mine = seq
        val page = TodayLook.blank(this, 1f, "🔎", "It may have gone out",
            "Your email to ${r.to}, ${r.subject.ifBlank { "with no subject" }}. The laptop didn't say whether it went out.")
        val under = muted("Looking in your Sent folder.").apply { gravity = Gravity.CENTER; setPadding(0, dp(24), 0, 0) }
        page.addView(under)
        box.addView(page)
        Thread {
            var said = "The laptop can't be reached, so your Sent folder can't be read from here."
            val got = try { api.getJson(SendLogic.folder(r.draft), 60) } catch (e: Api.Failed) {
                said = e.body?.optString("message").orEmpty().ifBlank { e.plain() }; null
            } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed || mine != seq || !started || isLocked) return@runOnUiThread
                val held = got?.let { SendLogic.held(it) }
                if (held?.sent == true) {              // it is there, so there is no doubt left to show
                    r.message = held.message
                    r.end = SendLogic.End.SENT
                    DraftsActivity.stale = true
                    showRun()
                    return@runOnUiThread
                }
                under.text = held?.message ?: MailLogic.plain(said)
                held?.rows?.forEach { (subject, at) -> page.addView(muted("$subject · ${time(at)}").apply { gravity = Gravity.CENTER }) }
                page.addView(main("Check the Sent folder again") { folder(r) }, TodayLook.wide(dp(28)))
                // The laptop decides whether it may be approved again, and says no while an earlier try is open.
                if (held?.missing == true) page.addView(TodayLook.button(this, "Look at the email again", TodayLook.side(TodayLook.dark(this)),
                    filled = false, sp = 15f) { run = null; load() }, TodayLook.wide(dp(8)))
            }
        }.start()
    }

    private fun time(at: Long): String = DateUtils.formatDateTime(this, at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL)

    // --- the phone's key ---------------------------------------------------------------------------------------------

    private fun setUp() {
        box.addView(TodayLook.blank(this, 1f, "🔑", "Set up this phone to send",
            "The phone makes a key that only your fingerprint opens. It shows you a code for it, and sending stays off until you send CoS that code yourself.").apply {
            addView(main("Make the key") { makeKey() }, TodayLook.wide(dp(28)))
        })
    }

    private fun waiting(code: String) {
        box.addView(TodayLook.blank(this, 1f, "🔑", "This phone's code",
            "To turn sending on, send CoS this line as its own message. A plain yes isn't enough.").apply {
            addView(Ui.text(context, SendLogic.line(code), 22f, pal.ink, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, dp(12))
                contentDescription = SendLogic.line(code.replace(" ", "").toList().joinToString(" "))
            }, 2)
            addView(main("Copy the line") {
                (getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager)
                    .setPrimaryClip(android.content.ClipData.newPlainText("Line for CoS", SendLogic.line(code)))
                say("Copied. Paste it in the CoS chat.")
            }, TodayLook.wide(dp(28)))
            addView(TodayLook.button(this@SendActivity, "See if sending is on", TodayLook.side(TodayLook.dark(this@SendActivity)),
                filled = false, sp = 15f) { load(checking = true) }, TodayLook.wide(dp(8)))
        })
    }

    private fun makeKey() {
        if (!real()) { say(TEST_BUILD); return }
        drop()
        val mine = seq
        box.addView(muted("Making the key."))
        Thread {
            var said = "Cannot reach the laptop. Try again."
            val public = try { SendKey.public() } catch (e: Exception) {
                said = "The phone could not make the key. It needs a fingerprint set up in the phone's settings, and secure hardware to keep the key in."; null
            }
            val got = try { public?.let { api.postJson(SendLogic.KEY, JSONObject().put("public", it), timeoutS = 30) } } catch (e: Exception) { null }
            runOnUiThread {
                if (isDestroyed || mine != seq || !started || isLocked) return@runOnUiThread
                if (got != null && got.first in 200..299) load()
                else { box.removeAllViews(); trouble("Sending is still off", MailLogic.plain(got?.second?.optString("message").orEmpty()).ifBlank { said }) }
            }
        }.start()
    }

    /** False in a test build that talks to a real laptop: only the released app sends. The preview answers itself. */
    private fun real() = !BuildConfig.TEST_NO_LOCK && (!BuildConfig.DEBUG || Api.preview != null)

    // --- parts -------------------------------------------------------------------------------------------------------

    private fun main(label: String, onClick: () -> Unit): View = TodayLook.dark(this).let { dark ->
        TodayLook.button(this, label, TodayLook.main(TodayLook.side(dark), dark), filled = true, sp = 16f, minDp = 56) { onClick() }
    }

    private fun muted(text: String): TextView = Ui.text(this, text, 14.5f, pal.muted).apply { setPadding(dp(4), dp(10), dp(4), 0) }

    private fun say(words: String) { if (!isLocked && !isDestroyed) Snackbar.make(root, words, Snackbar.LENGTH_LONG).show() }

    companion object {
        private const val ID = "id"
        private const val TEST_BUILD = "This is a test build, so it doesn't send."

        /** The last send, for as long as the app runs. Main thread only. */
        private var run: Run? = null
        fun forget() { run = null }

        /** Opens the page and nothing more: he still has to read it and give his fingerprint. */
        fun open(c: Context, draft: String) = c.startActivity(Intent(c, SendActivity::class.java).putExtra(ID, draft)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))                     // a double tap opens one page
    }
}
