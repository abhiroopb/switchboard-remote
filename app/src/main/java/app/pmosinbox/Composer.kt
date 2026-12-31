package app.pmosinbox

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.chip.Chip

/**
 * The one composer every screen uses (Switchboard 1.4, rt-9b8284b7ed62; the owner, Dec 10 2026, with a screenshot of
 * the CoS tab: "Can you make the inbox send option look like this"): the attach-image icon on the left, one rounded
 * pill field that grows with the text, the teal send arrow on the right. Above it, the attached images as removable
 * thumbnails, and above those, optional quick-pick chips (an Inbox question's options; a tap sends that option).
 *
 * The view is built once and never rebuilt by a feed refresh, so the field keeps its focus and the keyboard stays
 * up. The draft text is kept in Prefs under `draftKey`, so a tab reload or an app restart keeps what was typed.
 *
 * 1.8.3 (rt-7b29b5cd6c1b; Abhi, Sat Dec 19 2026 ~2:55 PM MYT: "I had an issue with the dictation option. It was
 * covering the input and I couldn't actually send"; ~3:00 PM MYT, a question card's option buttons ran off the right
 * edge): nothing sits over the field or Send. Dictation's "Recording" and "Transcribing" line is part of the composer,
 * a row above the field ([note]), never a snackbar over it, and other snackbars sit above the composer
 * (MainActivity.makeBar). The quick picks wrap onto more lines, each at most the composer's width, never one row that
 * runs off the edge.
 */
class Composer(
    private val host: MainActivity,
    hint: String,
    private val draftKey: String?,
    /** False for a box that takes words only (1.5.6: adding a to-do): no attach button. */
    private val withImages: Boolean = true,
    /** True for a box that takes a sign-in code or a key: it goes exactly as typed (BoxKeys). */
    secret: Boolean = false,
    private val onSend: (text: String, images: List<Attachments.Item>) -> Unit,
) {
    private val pal = Palette(host)
    private val stripHolder = FrameLayout(host)
    val attach = Attachments(host) { showStrip() }
    /** The quick picks, wrapped onto as many lines as they need, left-aligned (1.8.3). */
    private val chipRow = Ui.FlowRow(host, Ui.dp(host, 8), end = false).apply {
        visibility = View.GONE
        setPadding(Ui.dp(host, 12), Ui.dp(host, 6), Ui.dp(host, 12), 0)
    }
    /** Dictation's status line, above the field (1.8.3): what it is doing, and one action (Cancel). */
    private val noteLine = Ui.text(host, "", 14f, pal.ink, maxLines = 2).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val noteAction = Ui.button(host, "", "text", compact = true) { noteOnAction?.invoke() }
    private var noteOnAction: (() -> Unit)? = null
    private val note = Ui.hbox(host).apply {
        setPadding(Ui.dp(host, 16), Ui.dp(host, 4), Ui.dp(host, 8), 0)
        minimumHeight = Ui.touch(host)
        gravity = Gravity.CENTER_VERTICAL
        addView(noteLine, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(noteAction)
        visibility = View.GONE
    }
    val box = EditText(host)
    val view: LinearLayout = Ui.vbox(host)
    /** Hears each change of the words. */
    var onText: (() -> Unit)? = null
    init { if (draftKey != null) boxes[this] = draftKey }

    companion object {
        private val boxes = java.util.WeakHashMap<Composer, String>()
        private val dropped = HashSet<String>()
        /** Drafts dropped the words of this box, or brought them back. A box made before still shows them until [reread]. Main thread. */
        fun dropped(key: String, back: Boolean = false) { if (back) dropped.remove(key) else dropped.add(key) }
        fun reread() {
            boxes.entries.toList().forEach { (box, key) -> if (key in dropped) box.box.setText("") }
            dropped.clear()
        }
    }

    private lateinit var sendButton: com.google.android.material.button.MaterialButton

    /** Send takes its color once there is something to send (2.0.0). Before that it is a quiet part of the box. */
    private fun lightSend() {
        onText?.invoke()
        if (!::sendButton.isInitialized) return
        val ready = box.text.isNotBlank() || !attach.isEmpty
        TodayLook.send(sendButton, ready)
    }

    init {
        box.apply {
            this.hint = hint
            inputType = BoxKeys.type(secret)
            imeOptions = BoxKeys.ime(secret)
            if (secret) importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO   // no password manager offers to save it
            maxLines = 6
            minLines = 1
            textSize = 16f
            typeface = TodayLook.face(host, 400)
            minHeight = Ui.touch(host)
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            if (draftKey != null) setText(host.prefs.draft(draftKey))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (draftKey != null) host.prefs.setDraft(draftKey, s?.toString().orEmpty().takeUnless(TypedSecret::says).orEmpty())     // a password stays in the box, never in a file
                    lightSend()
                }
            })
        }
        // 1.5.7 (rt-32c7f3a31907): attach, field and mic in one pill, a round send beside it.
        val leading = if (withImages) listOf<View>(attach.button().apply { iconTint = Ui.tint(pal.muted) }) else emptyList()
        sendButton = Ui.iconButton(host, R.drawable.ic_send, "Send") { send() }
        val bar = Ui.pillRow(host, box, leading, listOf(host.dictation.micButton(box)), sendButton)
        stripHolder.setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
        attach.key = draftKey
        if (withImages) host.adopt(attach)   // a camera photo from before a process death lands here (rt-001308af7ada)
        view.addView(chipRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(stripHolder)
        view.addView(note, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.addView(bar)
        showStrip()
        host.register(this)
        host.dictation.attach(box, this)
    }

    /** The slash command list above the field (1.9.5), for a box whose agent takes them. */
    fun withSlashCommands() { view.addView(SlashList(host, box).view, 0) }

    private var noteId = 0

    /** Dictation's line above the field (1.8.3), with an optional action; replaces any line already there. Returns the
     *  line's id, for noteText(id) and hideNote(id). */
    fun showNote(text: String, action: String? = null, onAction: (() -> Unit)? = null): Int {
        noteId += 1
        noteLine.text = text
        noteOnAction = onAction
        noteAction.text = action.orEmpty()
        noteAction.visibility = if (action.isNullOrEmpty()) View.GONE else View.VISIBLE
        note.visibility = View.VISIBLE
        return noteId
    }

    /** The shown line with new words (the recording's clock, "tap Send again"), its action kept. */
    fun noteText(text: String) { if (note.visibility == View.VISIBLE) noteLine.text = text }

    /** The same, only while line `id` is the one shown. */
    fun noteText(id: Int, text: String) { if (id == noteId) noteText(text) }

    /** Hides the line; with an id, only when that line is still the one shown. */
    fun hideNote(id: Int = noteId) {
        if (id != noteId) return
        note.visibility = View.GONE
        noteOnAction = null
    }

    val noteShown: Boolean get() = note.visibility == View.VISIBLE

    var hint: CharSequence?
        get() = box.hint
        set(v) { box.hint = v }

    /** Quick picks above the field: label, whether it is the lean or default, and what a tap does. */
    fun setChips(chips: List<Triple<String, Boolean, () -> Unit>>) {
        chipRow.removeAllViews()
        chipRow.visibility = if (chips.isEmpty()) View.GONE else View.VISIBLE
        for ((label, lean, action) in chips) {
            val chip = Chip(host).apply {
                text = label
                isCheckable = false
                chipBackgroundColor = Ui.tint(if (lean) pal.accentContainer else pal.cardHigh)
                setTextColor(if (lean) pal.onAccentContainer else pal.ink)
                if (lean) {
                    setChipIconResource(R.drawable.ic_check)
                    chipIconTint = Ui.tint(pal.onAccentContainer)
                    isChipIconVisible = true
                }
                contentDescription = label + if (lean) ", recommended" else ""
                // A label wider than the composer is cut with "…" at its end; the row above says it whole.
                ellipsize = android.text.TextUtils.TruncateAt.END
                setOnClickListener { action() }
            }
            chipRow.addView(chip, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun showStrip() {
        stripHolder.removeAllViews()
        stripHolder.addView(attach.strip())
        lightSend()
    }

    private fun send() {
        if (host.dictation.holdSend(box)) return   // never sends on its own; a recording's words land first
        val text = box.text.toString().trim()
        if (text.isEmpty() && attach.isEmpty) return
        box.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
            else android.view.HapticFeedbackConstants.KEYBOARD_TAP)
        val images = attach.take()
        box.setText("")
        onSend(text, images)
    }

    /** A send that failed: the text comes back (unless something new was typed) and so do the images. */
    fun restore(text: String, images: List<Attachments.Item>) {
        if (box.text.isBlank()) box.setText(text)
        attach.restore(images)
    }

    fun setVisible(on: Boolean) { view.visibility = if (on) View.VISIBLE else View.GONE }
}

/**
 * What a composer asks of the keyboard. Words get capitals and autocorrect. A sign-in code or key gets neither, since a
 * code can hold letters and the laptop passes them on as they arrive. The keyboard is also asked not to learn it, and not
 * to show it on a full screen of its own. It stays a full keyboard, since a pairing answer needs a space
 * (rt-89b25bfe9456).
 */
object BoxKeys {
    fun type(secret: Boolean): Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
        if (secret) InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT

    fun ime(secret: Boolean): Int = EditorInfo.IME_FLAG_NO_ENTER_ACTION or
        if (secret) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI else 0
}
