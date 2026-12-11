package app.pmosinbox

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import com.google.android.material.chip.Chip

/**
 * The one composer every screen uses (Switchboard 1.4, rt-9b8284b7ed62; the owner, Dec 10 2026, with a screenshot of
 * the CoS tab: "Can you make the inbox send option look like this"): the attach-image icon on the left, one rounded
 * pill field that grows with the text, the teal send arrow on the right. Above it, the attached images as removable
 * thumbnails, and above those, optional quick-pick chips (an Inbox question's options; a tap sends that option).
 *
 * The view is built once and never rebuilt by a feed refresh, so the field keeps its focus and the keyboard stays
 * up. The draft text is kept in Prefs under `draftKey`, so a tab reload or an app restart keeps what was typed.
 */
class Composer(
    private val host: MainActivity,
    hint: String,
    private val draftKey: String?,
    /** False for a box that takes words only (1.5.6: adding a to-do): no attach button. */
    private val withImages: Boolean = true,
    private val onSend: (text: String, images: List<Attachments.Item>) -> Unit,
) {
    private val pal = Palette(host)
    private val stripHolder = FrameLayout(host)
    val attach = Attachments(host) { showStrip() }
    private val chipRow = Ui.hbox(host)
    private val chipScroll = HorizontalScrollView(host).apply {
        isHorizontalScrollBarEnabled = false
        addView(chipRow)
        visibility = View.GONE
        setPadding(Ui.dp(host, 12), Ui.dp(host, 6), Ui.dp(host, 12), 0)
        clipToPadding = false
    }
    val box = EditText(host)
    val view: LinearLayout = Ui.vbox(host)

    init {
        box.apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            maxLines = 6
            minLines = 1
            textSize = 16f
            minHeight = Ui.touch(host)
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            background = pal.rounded(pal.cardHigh, Ui.dpf(host, 24f))
            setPadding(Ui.dp(host, 18), Ui.dp(host, 12), Ui.dp(host, 18), Ui.dp(host, 12))
            if (draftKey != null) setText(host.prefs.draft(draftKey))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (draftKey != null) host.prefs.setDraft(draftKey, s?.toString() ?: "")
                }
            })
        }
        val bar = Ui.hbox(host).apply {
            gravity = Gravity.BOTTOM
            setPadding(Ui.dp(host, 8), Ui.dp(host, 8), Ui.dp(host, 8), Ui.dp(host, 10))
        }
        if (withImages) bar.addView(attach.button().apply { iconTint = Ui.tint(pal.muted) })
        bar.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(host.dictation.micButton(box))   // 1.5.5: dictate instead of typing (rt-001308af7ada)
        bar.addView(Ui.iconButton(host, R.drawable.ic_send, "Send") { send() }.apply { iconTint = Ui.tint(pal.accent) })
        stripHolder.setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
        attach.key = draftKey
        if (withImages) host.adopt(attach)   // a camera photo from before a process death lands here (rt-001308af7ada)
        view.addView(chipScroll)
        view.addView(stripHolder)
        view.addView(bar)
        showStrip()
    }

    var hint: CharSequence?
        get() = box.hint
        set(v) { box.hint = v }

    /** Quick picks above the field: label, whether it is the lean or default, and what a tap does. */
    fun setChips(chips: List<Triple<String, Boolean, () -> Unit>>) {
        chipRow.removeAllViews()
        chipScroll.visibility = if (chips.isEmpty()) View.GONE else View.VISIBLE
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
                setOnClickListener { action() }
            }
            chipRow.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = Ui.dp(host, 8)
            })
        }
    }

    private fun showStrip() {
        stripHolder.removeAllViews()
        stripHolder.addView(attach.strip())
    }

    private fun send() {
        host.dictation.stopIf(box)   // never sends on its own; a send ends the dictation first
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
