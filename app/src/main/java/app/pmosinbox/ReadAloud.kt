package app.pmosinbox

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.TextView
import java.util.Locale

/**
 * Read aloud (1.9.x, rt-2b6ac204e34d; the Codex phone app reads replies aloud, and the Claude app has a voice mode).
 * Long-press any CoS reply or report in a chat: next to Copy and Select all, **Read aloud** reads the message from the
 * word you pressed to its end (or just the words you selected), with the phone's own text-to-speech voice (set in
 * Android's settings; Switchboard sends nothing anywhere for it). A bar says it is reading, with Stop. It stops when
 * you leave the app (Home, another app, the screen off), when the app locks, or when another read starts.
 */
class ReadAloud(private val host: MainActivity) {

    private var tts: TextToSpeech? = null
    private var ready = false
    private var waiting: List<String>? = null
    private var bar: com.google.android.material.snackbar.Snackbar? = null
    private var run = 0

    /** Adds Read aloud, and Quote when [onQuote] is given, to a selectable text's long-press bar (beside Copy and
     *  Select all). Quote (Antigravity's "Add to chat") puts the selected words in the reply box as a quote. */
    fun attach(tv: TextView, onQuote: ((String) -> Unit)? = null) {
        tv.customSelectionActionModeCallback = object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(Menu.NONE, MENU_ID, 0, "Read aloud")
                if (onQuote != null) menu.add(Menu.NONE, QUOTE_ID, 1, "Quote")
                if (tv.tag is MdView.Rest) menu.add(Menu.NONE, WHOLE_ID, 2, "Copy this text")   // Select all is this piece only
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                val all = tv.text?.toString().orEmpty()
                if (item.itemId == QUOTE_ID && onQuote != null) {
                    val q = ReadAloudLogic.quote(all, tv.selectionStart, tv.selectionEnd)
                    mode.finish()
                    if (q.isNotEmpty()) onQuote(q)
                    return true
                }
                val rest = tv.tag as? MdView.Rest
                if (item.itemId == WHOLE_ID && rest != null) {
                    mode.finish()
                    MdView.copy(host, rest.whole())
                    return true
                }
                if (item.itemId != MENU_ID) return false
                val text = ReadAloudLogic.pick(all, tv.selectionStart, tv.selectionEnd, rest?.after?.invoke().orEmpty())
                mode.finish()
                speak(text)
                return true
            }
            override fun onDestroyActionMode(mode: ActionMode) {}
        }
    }

    fun speak(text: String) {
        val parts = ReadAloudLogic.chunks(ReadAloudLogic.speakable(text), TextToSpeech.getMaxSpeechInputLength().coerceAtMost(3900))
        if (parts.isEmpty()) return
        stop()
        val engine = tts
        if (engine == null) {
            waiting = parts
            tts = TextToSpeech(host.applicationContext) { status ->
                host.runOnUiThread {
                    if (status != TextToSpeech.SUCCESS) {
                        try { tts?.shutdown() } catch (e: Exception) { }
                        tts = null
                        waiting = null
                        host.snack(host.window.decorView, "This phone has no text-to-speech voice. Add one in Android's settings.")
                    } else {
                        ready = true
                        tts?.language = Locale.getDefault()
                        waiting?.let { w -> waiting = null; queue(w) }
                    }
                }
            }
        } else if (ready) queue(parts) else waiting = parts
    }

    private fun queue(parts: List<String>) {
        val engine = tts ?: return
        val mine = ++run
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (id == "sb-$mine-${parts.size - 1}") host.runOnUiThread { if (run == mine) hideBar() } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { host.runOnUiThread { if (run == mine) hideBar() } }
        })
        parts.forEachIndexed { i, p ->
            engine.speak(p, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "sb-$mine-$i")
        }
        showBar(mine)
    }

    /** The "Reading aloud" bar with Stop. Another message's bar replaces it for a moment, so it comes back after that
     *  one while the read goes on (review, rt-2b6ac204e34d). */
    private fun showBar(mine: Int) {
        val b = host.snackBar(host.window.decorView, "Reading aloud", com.google.android.material.snackbar.Snackbar.LENGTH_INDEFINITE)
        b.setAction("Stop") { stop() }
        b.addCallback(object : com.google.android.material.snackbar.BaseTransientBottomBar.BaseCallback<com.google.android.material.snackbar.Snackbar>() {
            override fun onDismissed(s: com.google.android.material.snackbar.Snackbar?, event: Int) {
                if (event == DISMISS_EVENT_ACTION || run != mine || bar !== b) return
                host.window.decorView.postDelayed({ if (run == mine && bar === b && tts?.isSpeaking == true) showBar(mine) }, BACK_AFTER_MS)
            }
        })
        bar = b
        b.show()
    }

    private fun hideBar() { val b = bar; bar = null; b?.dismiss() }

    fun stop() {
        run++
        waiting = null
        try { tts?.stop() } catch (e: Exception) { }
        hideBar()
    }

    fun shutdown() {
        stop()
        try { tts?.shutdown() } catch (e: Exception) { }
        tts = null
        ready = false
    }

    companion object {
        private const val MENU_ID = 0x5b01
        private const val BACK_AFTER_MS = 4000L
        private const val QUOTE_ID = 0x5b02
        private const val WHOLE_ID = 0x5b03
    }
}

/** The pure parts of Read aloud, tested. */
object ReadAloudLogic {

    /** What a Read aloud tap reads: a real selection (a few words or more) as is; otherwise from the pressed word to
     *  the end of the message, so a long-press anywhere starts reading there. `after` is what follows these words in
     *  the same message: a table, and the text under it (2.0.0). */
    fun pick(all: String, start: Int, end: Int, after: String = ""): String {
        if (all.isEmpty()) return after
        val s = start.coerceIn(0, all.length)
        val e = end.coerceIn(0, all.length)
        val a = minOf(s, e)
        val b = maxOf(s, e)
        if (b - a >= MIN_SELECTION) return all.substring(a, b)
        // Back up to the start of the pressed word so reading never starts mid-word.
        var from = a
        while (from > 0 && !all[from - 1].isWhitespace()) from--
        return if (after.isEmpty()) all.substring(from) else all.substring(from) + "\n" + after
    }

    const val MIN_SELECTION = 20

    /** Quote: the selected words (the whole message when the selection is only the word a long-press picked, under
     *  [MIN_SELECTION] characters), each line marked "> ", at most
     *  [MAX_QUOTE] characters. */
    fun quote(all: String, start: Int, end: Int): String {
        val a = minOf(start, end).coerceIn(0, all.length)
        val b = maxOf(start, end).coerceIn(0, all.length)
        var t = (if (b - a >= MIN_SELECTION) all.substring(a, b) else all).trim()
        if (t.isEmpty()) return ""
        if (t.length > MAX_QUOTE) t = t.take(MAX_QUOTE - 1).trimEnd() + "…"
        return t.lines().filter { it.isNotBlank() }.joinToString("\n") { "> " + it.trim() }
    }

    const val MAX_QUOTE = 600

    /** The reply box after a quote: what was typed, a blank line, the quote, and a new line to type on. */
    fun withQuote(box: String, quote: String): String =
        if (box.isBlank()) "$quote\n" else box.trimEnd() + "\n\n" + quote + "\n"

    /** Text shaped for speech: web links and file paths say "link" or their name, list marks and markdown symbols go. */
    fun speakable(text: String): String {
        var t = text
        t = Regex("```.*?```", RegexOption.DOT_MATCHES_ALL).replace(t, " (code) ")
        t = Regex("\\[([^\\]]+)]\\([^)]*\\)").replace(t) { it.groupValues[1] }
        t = Regex("https?://\\S+").replace(t, "link")
        t = Regex("(?m)^\\s*(#{1,6}|[-*•]|\\d+[.)])\\s+").replace(t, "")
        t = t.replace(Regex("[*_`>#|]+"), " ")
        t = Regex("(?:[A-Za-z]:)?(?:[\\w.-]+[/\\\\]){2,}([\\w.-]+)").replace(t) { it.groupValues[1] }
        return t.replace(Regex("[ \\t]+"), " ").replace(Regex(" *\\n *"), "\n").replace(Regex("\\n{2,}"), "\n").trim()
    }

    /** Splits text into pieces the speech engine takes, at sentence or line ends where it can. */
    fun chunks(text: String, max: Int): List<String> {
        if (text.isBlank()) return emptyList()
        val out = mutableListOf<String>()
        var rest = text.trim()
        while (rest.length > max) {
            val window = rest.substring(0, max)
            val cut = listOf(window.lastIndexOf(". "), window.lastIndexOf('\n'), window.lastIndexOf("? "), window.lastIndexOf("! "))
                .maxOrNull()?.takeIf { it > max / 3 }?.plus(1) ?: window.lastIndexOf(' ').takeIf { it > max / 3 } ?: max
            out.add(rest.substring(0, cut).trim())
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotBlank()) out.add(rest)
        return out.filter { it.isNotBlank() }
    }
}
