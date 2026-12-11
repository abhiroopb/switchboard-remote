package app.pmosinbox

import android.content.Intent
import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import com.google.android.material.button.MaterialButton
import java.util.Locale

/**
 * Pure logic for dictation (Switchboard 1.5.5, rt-001308af7ada; the owner, Dec 11 2026: "For Switchboard can you add
 * the option to dictate so I don't have to type"), unit-tested on the JVM.
 *
 * The dictated words are one span in the box: they start after what was already typed (with a space when needed),
 * each partial result replaces only that span, and nothing is ever sent on its own.
 */
object DictationLogic {

    const val NO_RECOGNIZER = "Dictation isn't available on this device. Turn on Speech Services by Google, then try again."
    const val PERMISSION = "Switchboard needs the microphone to dictate. Tap the mic to allow it."
    const val SETTINGS_TITLE = "Microphone is off for Switchboard"
    const val SETTINGS_BODY = "To dictate, open Settings, then Permissions, and allow the microphone."
    const val NO_PACK = "No offline speech pack for this language on this device. Connect to the internet, or download " +
        "the pack in the phone's speech settings."
    const val LOST = "Dictation lost its connection. Tap the mic to try again."
    const val BUSY = "The speech recognizer is busy. Try again in a moment."
    const val TOO_MANY = "Too many dictations in a row. Try again in a minute."
    const val NO_MATCH = "Didn't catch that. Tap the mic and speak again."
    const val NO_AUDIO = "The microphone isn't available. Another app may be using it."
    const val STOPPED = "Dictation stopped. Tap the mic to try again."

    /** A space before the dictated words, unless the box is empty or already ends in white space. */
    fun separator(before: String): String = if (before.isEmpty() || before.last().isWhitespace()) "" else " "

    /** What the dictated span holds for these words: nothing while there are none, else the separator and the words. */
    fun spanText(sep: String, words: String): String = words.trim().let { if (it.isEmpty()) "" else sep + it }

    /** The span [start, start + len) clamped to the box, which the owner may have edited meanwhile. */
    fun clamp(textLength: Int, start: Int, len: Int): Pair<Int, Int> {
        val s = start.coerceIn(0, textLength)
        return s to (s + len).coerceIn(s, textLength)
    }

    /** The box text after replacing the span with `words` (the Editable does the same in place). */
    fun replaceSpan(text: String, start: Int, len: Int, span: String): String {
        val (s, e) = clamp(text.length, start, len)
        return text.substring(0, s) + span + text.substring(e)
    }

    /** True for the errors an on-device recognizer gives when it has no pack for the language: retry with the default
     *  recognizer (prefer offline), which may have one or use the network. */
    fun tryDefault(code: Int): Boolean = code == 12 || code == 13

    /**
     * The line the owner reads for a SpeechRecognizer error code. Codes as literals so the JVM tests need no Android:
     * 1 network timeout, 2 network, 3 audio, 4 server, 5 client, 6 speech timeout, 7 no match, 8 busy,
     * 9 insufficient permissions, 10 too many requests, 11 server disconnected, 12 language not supported,
     * 13 language unavailable.
     */
    fun message(code: Int, online: Boolean): String = when (code) {
        12, 13 -> NO_PACK
        1, 2, 4, 11 -> if (online) LOST else NO_PACK
        8 -> BUSY
        10 -> TOO_MANY
        6, 7 -> NO_MATCH
        9 -> PERMISSION
        3 -> NO_AUDIO
        5 -> STOPPED
        else -> "Dictation stopped (error $code). Tap the mic to try again."
    }

    /** The line for an error once `dictated` characters are already in the box: none for a timeout or no match after
     *  words landed (the owner spoke, then paused), the usual line otherwise. */
    fun errorLine(code: Int, online: Boolean, dictated: Int): String? =
        if ((code == 6 || code == 7) && dictated > 0) null else message(code, online)

    enum class Asked { GRANTED, DENIED, SETTINGS }

    /**
     * What follows Android's permission answer. `granted` is null when the prompt ended with no answer. On Android 11+
     * Back or a tap outside the prompt also comes back denied with no rationale, the same as "don't ask again", so the
     * rationale alone cannot tell them apart. Settings is offered only for a refusal with no rationale after it that
     * either had a rationale before it (a second refusal, which Android makes final) or follows one already known to be
     * final (`deniedForGood`, saved the first time this returns SETTINGS). A dismissed first prompt only says why.
     */
    fun afterAsk(granted: Boolean?, rationaleBefore: Boolean, rationaleAfter: Boolean, deniedForGood: Boolean): Asked = when {
        granted == true -> Asked.GRANTED
        granted == false && !rationaleAfter && (rationaleBefore || deniedForGood) -> Asked.SETTINGS
        else -> Asked.DENIED
    }

    /** The saved "denied for good" after an answer: set by a final refusal, cleared by a grant or by a rationale
     *  (Android will ask again: "Ask every time" in Settings, or its own permission reset), kept otherwise. */
    fun deniedForGoodAfter(asked: Asked, rationaleAfter: Boolean, before: Boolean): Boolean = when {
        asked == Asked.SETTINGS -> true
        asked == Asked.GRANTED || rationaleAfter -> false
        else -> before
    }
}

/**
 * One dictation at a time across the app, on the main thread. A mic button beside every composer starts it; a second
 * tap, the end of speech, leaving the screen, the lock, or the box going away stops it. The words already in the box
 * stay. No audio is kept and no transcript text is logged.
 */
class Dictation(private val host: MainActivity) {

    private var recognizer: SpeechRecognizer? = null
    private var box: EditText? = null
    private var button: MaterialButton? = null
    private var start = 0
    private var len = 0
    private var sep = ""
    private var onDevice = false
    private var triedDefault = false
    /** True while put() edits the box, so the watcher can tell the dictation's own edits from the owner's. */
    private var writing = false
    /** Each mic button's own background tint, put back when a dictation ends. */
    private val baseTint = java.util.WeakHashMap<MaterialButton, ColorStateList?>()

    /** The mic button for a box: tap to dictate, tap again to stop. */
    fun micButton(box: EditText): MaterialButton {
        val b = Ui.iconButton(host, R.drawable.ic_mic, "Dictate") { toggle(box, it as MaterialButton) }
        b.iconTint = Ui.tint(Palette(host).muted)
        baseTint[b] = b.backgroundTintList
        // Any edit the dictation did not make (the owner typing, a draft restore, a send clearing the box) ends it,
        // so a later partial never writes over a span that has moved. The box keeps what is in it.
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!writing && this@Dictation.box === box) stop() }
        })
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { stopIf(box) }
        })
        return b
    }

    fun isActive(box: EditText): Boolean = this.box === box

    /** Stops a dictation into this box (before a send reads it, so no late words land in an emptied box). */
    fun stopIf(box: EditText) { if (this.box === box) stop() }

    fun toggle(box: EditText, button: MaterialButton) {
        if (this.box === box) { stop(); return }
        stop()
        if (!host.micAllowed()) { host.askMic { begin(box, button) }; return }
        begin(box, button)
    }

    private fun begin(box: EditText, button: MaterialButton) {
        if (host.isFinishing || host.isDestroyed || host.isLocked || !box.isAttachedToWindow) return
        val r = create(preferOnDevice = true)
        if (r == null) { host.snack(box, DictationLogic.NO_RECOGNIZER); return }
        this.box = box
        this.button = button
        val text = box.text.toString()
        start = text.length
        len = 0
        sep = DictationLogic.separator(text)
        triedDefault = false
        listen(r)
        listening(true)
    }

    private fun create(preferOnDevice: Boolean): SpeechRecognizer? = try {
        if (preferOnDevice && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(host)) {
            onDevice = true
            SpeechRecognizer.createOnDeviceSpeechRecognizer(host)
        } else if (SpeechRecognizer.isRecognitionAvailable(host)) {
            onDevice = false
            SpeechRecognizer.createSpeechRecognizer(host)
        } else null
    } catch (e: Exception) { null }

    private fun listen(r: SpeechRecognizer) {
        recognizer = r
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        try {
            r.startListening(intent)
        } catch (e: Exception) {
            val b = box
            stop()
            b?.let { host.snack(it, DictationLogic.STOPPED) }
        }
    }

    /** Ends the dictation now: the recognizer is destroyed (no late results), and the box keeps its words. */
    fun stop() {
        recognizer?.let { r -> try { r.cancel() } catch (e: Exception) { }; try { r.destroy() } catch (e: Exception) { } }
        recognizer = null
        listening(false)
        box = null
        button = null
    }

    private fun listening(on: Boolean) {
        val b = button ?: return
        val pal = Palette(host)
        b.iconTint = Ui.tint(if (on) pal.onAccentContainer else pal.muted)
        b.backgroundTintList = if (on) Ui.tint(pal.accentContainer) else baseTint[b]
        b.contentDescription = if (on) "Stop dictation" else "Dictate"
        b.tooltipText = b.contentDescription
    }

    private fun put(words: String) {
        val b = box ?: return
        val span = DictationLogic.spanText(sep, words)
        val e = b.text ?: return
        val (s, end) = DictationLogic.clamp(e.length, start, len)
        writing = true
        try { e.replace(s, end, span) } finally { writing = false }
        start = s
        len = span.length
        if (b.hasFocus()) try { b.setSelection(start + len) } catch (x: Exception) { }
    }

    private fun first(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
        override fun onPartialResults(partialResults: Bundle?) { first(partialResults)?.let { put(it) } }
        override fun onResults(results: Bundle?) {
            first(results)?.let { put(it) }
            stop()
        }
        override fun onError(error: Int) {
            val b = box ?: return
            if (onDevice && !triedDefault && DictationLogic.tryDefault(error) && len == 0) {
                // No on-device pack for this language: once, the default recognizer (offline preferred) instead.
                recognizer?.let { r -> try { r.destroy() } catch (e: Exception) { } }
                recognizer = null
                val r = create(preferOnDevice = false)
                if (r != null) { triedDefault = true; listen(r); return }
            }
            val line = DictationLogic.errorLine(error, online(), len)
            stop()
            line?.let { host.snack(b, it) }
        }
    }

    /** A network of the phone's own (Tailscale's VPN skipped, as the watch does). */
    @Suppress("DEPRECATION")
    private fun online(): Boolean = try {
        val cm = host.getSystemService(ConnectivityManager::class.java)
        cm.allNetworks.any { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    } catch (e: Exception) { true }
}
