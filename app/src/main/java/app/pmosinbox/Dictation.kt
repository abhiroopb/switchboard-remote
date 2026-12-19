package app.pmosinbox

import android.content.Intent
import android.content.res.ColorStateList
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * Pure logic for dictation, unit-tested on the JVM.
 *
 * 1.5.5 (rt-001308af7ada; the owner, Dec 11 2026: "For Switchboard can you add the option to dictate so I don't have to
 * type"): the phone's own recognizer, live words in one span of the box. 1.8.0 (rt-9294da759418; the owner, Dec 13
 * 2026: "Can you make dictation use a real llm model. Right now it's not very good"): a tap records until he taps
 * again, and Whisper on his laptop transcribes it over Tailscale, primed with PM OS words and his workstream names.
 * Holding the mic keeps the phone's live recognizer, which also takes over when the laptop can't transcribe.
 * Nothing is ever sent on its own.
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

    // 1.8.0: the laptop's Whisper.
    const val TRANSCRIBING = "Transcribing on the laptop…"
    const val STILL_TRANSCRIBING = "Still transcribing the last dictation. One moment."
    const val UNREACHABLE = "Couldn't reach the laptop to transcribe that."
    const val PHONE_INSTEAD = "The laptop can't transcribe right now, so the phone's own dictation is listening instead."
    const val COPIED = "Your dictation is copied. Paste it where you want it."
    const val SEND_AFTER = "Transcribing your dictation. Tap Send again once the words are in."
    const val NO_FALLBACK = "The laptop can't transcribe right now, and this phone has no offline dictation. Try " +
        "again when the laptop is reachable."
    const val RETRY = "Retry"
    const val CANCEL = "Cancel"
    /** The action on the Transcribing line (1.8.3): Send works again at once. Words that come later are offered with
     *  Insert, never added on their own, since the box may already have gone out (code review). */
    const val STOP_WAITING = "Stop waiting"
    const val LATE_WORDS = "The dictation you stopped waiting for is in."
    const val INSERT = "Insert"
    const val MIC_LABEL = "Dictate (hold for the phone's live dictation)"
    /** The longest recording: the laptop refuses past 5.5 minutes, so the phone stops at 5. */
    const val MAX_RECORD_MS = 5 * 60 * 1000
    /** A warm-up refusal this soon after the tap switches to the phone's recognizer, losing at most these seconds. */
    const val FALLBACK_WINDOW_MS = 5_000L

    /** A space before the dictated words, unless the box is empty or already ends in white space. */
    fun separator(before: String): String = if (before.isEmpty() || before.last().isWhitespace()) "" else " "

    /** What the dictated span holds for these words: nothing while there are none, else the separator and the words. */
    fun spanText(sep: String, words: String): String = words.trim().let { if (it.isEmpty()) "" else sep + it }

    /** The box after the laptop's words land at its end. */
    fun appended(before: String, words: String): String = before + spanText(separator(before), words)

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

    /** "0:07", "1:05": the recording's length. */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000).toInt()
        return "%d:%02d".format(s / 60, s % 60)
    }

    fun recordingLine(ms: Long): String = "Recording ${clock(ms)}. Tap the mic when you're done."

    enum class Outcome { TEXT, PHONE_INSTEAD, RETRY, SHOW }

    /**
     * What the laptop's answer to POST /api/dictate means. 404 is a laptop still on protocol 12 (no Whisper) and 503
     * one with dictation off or not set up: the phone's recognizer instead. 429 (busy) and other 5xx can be retried
     * with the same recording; a refusal (400, 403, 413, 422) is said as the laptop words it.
     */
    fun outcome(code: Int): Outcome = when {
        code in 200..299 -> Outcome.TEXT
        code == 404 || code == 503 -> Outcome.PHONE_INSTEAD
        code == 429 || code >= 500 -> Outcome.RETRY
        else -> Outcome.SHOW
    }

    /** The laptop's own sentence when it sent one (short, one line), else a plain fallback for the code. */
    fun laptopLine(code: Int, text: String?): String {
        val said = text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (said.isNotEmpty()) return if (said.length <= 200) said else said.take(199) + "…"
        return when {
            code == 404 || code == 503 -> "The laptop can't transcribe right now. Hold the mic to dictate on the phone."
            code == 403 -> "The laptop refused the recording. Pair again from Settings if it keeps happening."
            code == 413 -> "That recording is too long. Split it into shorter messages."
            code == 429 -> "The laptop is still transcribing. Try again in a moment."
            else -> "The laptop couldn't transcribe that (HTTP $code). Try again."
        }
    }

    /** A refusal of the warm-up (or no answer) right after the tap switches to the phone's recognizer; later, the
     *  recording carries on and the upload says what happened, so no speech is lost. */
    fun phoneInsteadAfterWarm(code: Int?, elapsedMs: Long): Boolean =
        elapsedMs < FALLBACK_WINDOW_MS && (code == null || code == 404 || code == 503)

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
 * One dictation at a time across the app, on the main thread. A mic button beside every composer starts it.
 *
 * Tap: the laptop's Whisper (1.8.0). The phone records Opus (16 kHz mono, 24 kbps, about 180 KB a minute) into one
 * file in the app's private cache, until a second tap, five minutes, leaving the screen or the lock. The file is read
 * into memory and deleted at once, and the bytes go to the paired laptop only (POST /api/dictate, Tailscale, the image
 * upload's gates). The words land at the end of the box. A failed upload keeps the bytes in memory for one Retry, and
 * a new dictation drops them.
 *
 * Hold, or a laptop that can't transcribe (an older laptop, dictation off, no answer to the warm-up within 5 s): the
 * phone's own recognizer, live words in one span of the box, as in 1.5.5. A second tap, the end of speech, leaving the
 * screen, the lock, an edit of the owner's or the box going away stops it, and the words already in the box stay.
 *
 * No audio is kept past a transcription and no transcript text is logged.
 */
class Dictation(private val host: MainActivity) {

    companion object {
        /** The one recording file, in the app's private cache; also deleted at every app start. */
        const val FILE = "dictation.ogg"
    }

    private enum class Mode { PHONE, RECORD }

    private var mode = Mode.PHONE
    private var recognizer: SpeechRecognizer? = null
    private var box: EditText? = null
    private var button: MaterialButton? = null
    private var start = 0
    private var len = 0
    private var sep = ""
    private var onDevice = false
    private var triedDefault = false
    /** The automatic fallback from the laptop: on-device only, so his voice never goes to Google's servers instead
     *  (security review). Holding the mic is his own choice of the phone's recognizer, as in 1.5.5. */
    private var onDeviceOnly = false
    /** True while put() edits the box, so the watcher can tell the dictation's own edits from the owner's. */
    private var writing = false
    /** Each mic button's own background tint, put back when a dictation ends. */
    private val baseTint = java.util.WeakHashMap<MaterialButton, ColorStateList?>()

    // Recording for the laptop (1.8.0).
    private var recorder: MediaRecorder? = null
    private var recFile: File? = null
    private var recStarted = 0L
    /** Bumped by every new recording, so a late warm-up answer acts only on the recording that asked. */
    private var session = 0
    private var bar: Snackbar? = null
    /** Each box's composer, whose line above the field says Recording and Transcribing (1.8.3, rt-7b29b5cd6c1b: the
     *  snackbar that said it sat over the field and Send). A box with no composer keeps the snackbar. */
    // The composer is held weakly: it holds the box, so a strong value would keep every answered card alive (code review).
    private val notes = java.util.WeakHashMap<EditText, WeakReference<Composer>>()
    /** The composer line the recording shows, and its id, so a later line is never hidden by an older one. */
    private var recNote: Pair<Composer, Int>? = null
    /** The box waiting on the laptop's words, while an upload is in flight. */
    private var waiting: WeakReference<EditText>? = null
    /** Which upload `waiting` belongs to, so an upload he stopped waiting for never clears a newer one's hold. */
    private var waitingId = 0
    private var uploads = 0
    /** A recording whose upload failed, kept in memory for one Retry. */
    private var retryAudio: ByteArray? = null
    private val tick = object : Runnable {
        override fun run() {
            if (recorder == null) return
            val line = DictationLogic.recordingLine(SystemClock.elapsedRealtime() - recStarted)
            bar?.setText(line)
            recNote?.let { (c, id) -> c.noteText(id, line) }
            box?.postDelayed(this, 1000)
        }
    }

    /** The mic button for a box: tap to dictate through the laptop, hold for the phone's live words. */
    fun micButton(box: EditText): MaterialButton {
        val b = Ui.iconButton(host, R.drawable.ic_mic, "Dictate") { toggle(box, it as MaterialButton, phone = false) }
        b.tooltipText = DictationLogic.MIC_LABEL
        b.setOnLongClickListener { toggle(box, it as MaterialButton, phone = true); true }
        b.iconTint = Ui.tint(Palette(host).muted)
        baseTint[b] = b.backgroundTintList
        // Any edit the phone recognizer did not make (the owner typing, a draft restore, a send clearing the box) ends
        // it, so a later partial never writes over a span that has moved. The box keeps what is in it. A recording for
        // the laptop goes on: its words land at the end of whatever the box holds then.
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!writing && this@Dictation.box === box && mode == Mode.PHONE) stop()
            }
        })
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { stopIf(box) }
        })
        return b
    }

    fun isActive(box: EditText): Boolean = this.box === box

    /** The composer a box belongs to (Composer's init), for its status line. */
    fun attach(box: EditText, composer: Composer) { notes[box] = WeakReference(composer) }

    private fun composerOf(box: EditText): Composer? = notes[box]?.get()

    /** "Tap Send again once the words are in": on the box's own line when it has one, else a snackbar. */
    private fun sayOnBox(box: EditText, line: String) {
        val c = composerOf(box)
        if (c != null && c.noteShown) c.noteText(line) else host.snack(box, line, long = false)
    }

    /** Ends a dictation into this box (before a send reads it). A recording goes to the laptop, and its words land in
     *  the box afterwards, so a tap on Send mid-sentence never loses them. */
    fun stopIf(box: EditText) { if (this.box === box) stop() }

    /**
     * Called by Send before it reads the box. A recording into this box, or one still being transcribed for it, holds
     * the send (code review): the words land first and he taps Send again, so nothing goes out without them. Returns
     * true when the send must wait.
     */
    fun holdSend(box: EditText): Boolean {
        if (this.box === box && mode == Mode.RECORD) {
            stop()
            sayOnBox(box, DictationLogic.SEND_AFTER)
            return true
        }
        if (waiting?.get() === box) {
            sayOnBox(box, DictationLogic.SEND_AFTER)
            return true
        }
        stopIf(box)
        return false
    }

    fun toggle(box: EditText, button: MaterialButton, phone: Boolean = false) {
        if (this.box === box) { stop(); return }
        if (waiting?.get() != null) { host.snack(box, DictationLogic.STILL_TRANSCRIBING, long = false); return }
        stop()
        if (!host.micAllowed()) { host.askMic { begin(box, button, phone) }; return }
        begin(box, button, phone)
    }

    private fun begin(box: EditText, button: MaterialButton, phone: Boolean) {
        if (host.isFinishing || host.isDestroyed || host.isLocked || !box.isAttachedToWindow) return
        if (phone || !host.prefs.paired) beginPhone(box, button, automatic = false) else beginRecording(box, button)
    }

    // --- the phone's recognizer (1.5.5) --------------------------------------------------------------------------

    private fun beginPhone(box: EditText, button: MaterialButton, automatic: Boolean) {
        onDeviceOnly = automatic
        val r = create(preferOnDevice = true)
        if (r == null || (automatic && !onDevice)) {
            try { r?.destroy() } catch (e: Exception) { }
            host.snack(box, if (automatic) DictationLogic.NO_FALLBACK else DictationLogic.NO_RECOGNIZER)
            return
        }
        mode = Mode.PHONE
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

    // --- recording for the laptop (1.8.0) ------------------------------------------------------------------------

    private fun beginRecording(box: EditText, button: MaterialButton) {
        retryAudio = null
        val file = File(host.cacheDir, FILE)
        file.delete()
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(host) else MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            r.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            r.setAudioSamplingRate(16_000)
            r.setAudioChannels(1)
            r.setAudioEncodingBitRate(24_000)
            r.setMaxDuration(DictationLogic.MAX_RECORD_MS)
            r.setOutputFile(file.absolutePath)
            r.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) box.post { if (recorder === r) stop() }
            }
            r.prepare()
            r.start()
        } catch (e: Exception) {
            try { r.release() } catch (x: Exception) { }
            file.delete()
            host.snack(box, DictationLogic.NO_AUDIO)
            return
        }
        mode = Mode.RECORD
        recorder = r
        recFile = file
        recStarted = SystemClock.elapsedRealtime()
        session += 1
        this.box = box
        this.button = button
        listening(true)
        val c = composerOf(box)
        if (c != null) recNote = c to c.showNote(DictationLogic.recordingLine(0), DictationLogic.CANCEL) { cancel() }
        else bar = host.snackBar(box, DictationLogic.recordingLine(0), Snackbar.LENGTH_INDEFINITE).also { s ->
            s.setAction(DictationLogic.CANCEL) { cancel() }
            s.show()
        }
        box.postDelayed(tick, 1000)
        warmUp(session, box, button)
    }

    /** Loads the laptop's model while he speaks. A laptop that can't transcribe, or no answer, right after the tap:
     *  the phone's recognizer takes over at once, so he loses at most a few seconds of speech. */
    private fun warmUp(mine: Int, box: EditText, button: MaterialButton) {
        Thread {
            // A short connect timeout (code review): an offline laptop must fail inside the 5 s fallback window.
            val code: Int? = try {
                host.api.postJson("/api/dictate/warm", JSONObject(), timeoutS = 4, connectS = 4).first
            } catch (e: Exception) { null }
            host.runOnUiThread {
                if (host.isDestroyed || session != mine || recorder == null) return@runOnUiThread
                if (code != null && code in 200..299) return@runOnUiThread
                if (DictationLogic.phoneInsteadAfterWarm(code, SystemClock.elapsedRealtime() - recStarted)) {
                    cancel()
                    if (box.isAttachedToWindow && !host.isLocked) {
                        host.snack(box, DictationLogic.PHONE_INSTEAD, long = false)
                        beginPhone(box, button, automatic = true)
                    }
                }
            }
        }.start()
    }

    /** Stops the recorder and returns the recording's bytes, the file already deleted; null when nothing was heard. */
    private fun endRecording(): ByteArray? {
        val r = recorder ?: return null
        recorder = null
        box?.removeCallbacks(tick)
        bar?.dismiss()
        bar = null
        recNote?.let { (c, id) -> c.hideNote(id) }
        recNote = null
        val ok = try { r.stop(); true } catch (e: Exception) { false }   // too short: stop() throws
        try { r.release() } catch (e: Exception) { }
        val file = recFile
        recFile = null
        val bytes = if (ok && file != null) try { file.readBytes() } catch (e: Exception) { null } else null
        file?.delete()
        return bytes?.takeIf { it.size > 200 }
    }

    private fun transcribe(audio: ByteArray, target: EditText) {
        val mine = ++uploads
        waiting = WeakReference(target)
        waitingId = mine
        var gaveUp = false
        val app = host.applicationContext
        val c = composerOf(target)
        val gone = host.isFinishing || host.isDestroyed
        // On the composer's own line (1.8.3), with Stop waiting: Send works again at once (a slow laptop never holds
        // the box for the 4-minute limit), and words that come later are offered with Insert.
        val line = if (gone || c == null || !target.isAttachedToWindow) null
            else c to c.showNote(DictationLogic.TRANSCRIBING, DictationLogic.STOP_WAITING) {
                if (waitingId == mine) waiting = null
                gaveUp = true
                c.hideNote()
            }
        val wait = if (gone || line != null) null
            else host.snackBar(target, DictationLogic.TRANSCRIBING, Snackbar.LENGTH_INDEFINITE).also { it.show() }
        Thread {
            var code = 0
            var body: JSONObject? = null
            try {
                val (c, b) = host.api.postBytes("/api/dictate", audio, "audio/ogg", timeoutS = 240)
                code = c
                body = b
            } catch (e: Exception) {
                code = -1
            }
            host.runOnUiThread {
                wait?.dismiss()
                line?.let { (n, id) -> n.hideNote(id) }
                if (waitingId == mine) waiting = null
                if (host.isDestroyed || host.isFinishing) {
                    // Back or a closed screen mid-transcription (code review): the words go on the clipboard.
                    val words = body?.optString("text").orEmpty().trim()
                    if (DictationLogic.outcome(code) == DictationLogic.Outcome.TEXT && words.isNotEmpty()) {
                        copy(app, words)
                        android.widget.Toast.makeText(app, DictationLogic.COPIED, android.widget.Toast.LENGTH_LONG).show()
                    }
                    return@runOnUiThread
                }
                landed(audio, target, code, body, late = gaveUp)
            }
        }.start()
    }

    private fun landed(audio: ByteArray, target: EditText, code: Int, body: JSONObject?, late: Boolean = false) {
        val anchor: View = if (target.isAttachedToWindow) target else host.window.decorView
        if (code == -1) { offerRetry(audio, target, anchor, DictationLogic.UNREACHABLE); return }
        when (DictationLogic.outcome(code)) {
            DictationLogic.Outcome.TEXT -> {
                val words = body?.optString("text").orEmpty().trim()
                if (words.isEmpty()) { host.snack(anchor, DictationLogic.NO_MATCH); return }
                if (late) host.snackAction(anchor, DictationLogic.LATE_WORDS, DictationLogic.INSERT, 20_000) { land(target, words) }
                else land(target, words)
            }
            DictationLogic.Outcome.RETRY ->
                offerRetry(audio, target, anchor, DictationLogic.laptopLine(code, body?.optString("text")))
            DictationLogic.Outcome.PHONE_INSTEAD, DictationLogic.Outcome.SHOW ->
                host.snack(anchor, DictationLogic.laptopLine(code, body?.optString("text")))
        }
    }

    private fun offerRetry(audio: ByteArray, target: EditText, anchor: View, line: String) {
        retryAudio = audio
        host.snackAction(anchor, line, DictationLogic.RETRY, 15_000) {
            val again = retryAudio ?: return@snackAction
            if (waiting?.get() != null || recorder != null) return@snackAction
            retryAudio = null
            transcribe(again, target)
        }
    }

    /** The laptop's words at the end of the box, or on the clipboard when the box has gone (another tab, a closed
     *  sheet), so a long dictation is never lost. */
    private fun land(target: EditText, words: String) {
        if (!target.isAttachedToWindow) {
            copy(host, words)
            host.snack(host.window.decorView, DictationLogic.COPIED)
            return
        }
        val e = target.text ?: return
        e.append(DictationLogic.spanText(DictationLogic.separator(e.toString()), words))
        if (target.hasFocus()) try { target.setSelection(e.length) } catch (x: Exception) { }
    }

    /** His words on the clipboard, marked sensitive (Android 13+) so the keyboard's history and other devices skip
     *  them (security review). */
    private fun copy(c: android.content.Context, words: String) {
        try {
            val cm = c.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("Dictation", words)
            if (Build.VERSION.SDK_INT >= 33) {
                clip.description.extras = android.os.PersistableBundle().apply {
                    putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            cm.setPrimaryClip(clip)
        } catch (e: Exception) { }
    }

    // --- both ----------------------------------------------------------------------------------------------------

    /**
     * Ends the dictation now. The phone recognizer is destroyed (no late results) and the box keeps its words. A
     * recording is sent to the laptop, so leaving the screen or the lock mid-sentence keeps what he said.
     */
    fun stop() {
        recognizer?.let { r -> try { r.cancel() } catch (e: Exception) { }; try { r.destroy() } catch (e: Exception) { } }
        recognizer = null
        val target = box
        val recording = mode == Mode.RECORD && recorder != null
        val audio = if (recording) endRecording() else null
        listening(false)
        box = null
        button = null
        mode = Mode.PHONE
        if (!recording || target == null) return
        if (audio == null) {
            if (!host.isDestroyed && !host.isFinishing) host.snack(target, DictationLogic.NO_MATCH, long = false)
            return
        }
        transcribe(audio, target)   // also on Back: the words come back on the clipboard (code review)
    }

    /** Throws the recording away (Cancel, the screen closing): nothing goes to the laptop. */
    fun cancel() {
        if (mode == Mode.RECORD) {
            val r = recorder
            recorder = null
            box?.removeCallbacks(tick)
            bar?.dismiss()
            bar = null
            recNote?.let { (c, id) -> c.hideNote(id) }
            recNote = null
            if (r != null) {
                try { r.stop() } catch (e: Exception) { }
                try { r.release() } catch (e: Exception) { }
            }
            recFile?.delete()
            recFile = null
            listening(false)
            box = null
            button = null
            mode = Mode.PHONE
            return
        }
        stop()
    }

    private fun listening(on: Boolean) {
        val b = button ?: return
        val pal = Palette(host)
        b.iconTint = Ui.tint(if (on) pal.onAccentContainer else pal.muted)
        b.backgroundTintList = if (on) Ui.tint(pal.accentContainer) else baseTint[b]
        b.contentDescription = when {
            on && mode == Mode.RECORD -> "Finish dictation"
            on -> "Stop dictation"
            else -> "Dictate"
        }
        b.tooltipText = if (on) b.contentDescription else DictationLogic.MIC_LABEL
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
            if (onDevice && !onDeviceOnly && !triedDefault && DictationLogic.tryDefault(error) && len == 0) {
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
