package app.pmosinbox

import android.text.InputType
import android.view.Gravity
import android.view.WindowManager
import android.widget.EditText
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * A box for his own words, for a choice that needs some, on a screen that has no box of its own (MailBar). What he typed is
 * kept in memory while the app runs, so an Undo or a send that failed never loses it. Words that wait for the laptop are held
 * on the phone like any other answer (Outbox), except ones that look like a code, a password or a key (ActionSheet.run).
 */
object WordsSheet {
    private const val MOST = 1000      // what the laptop reads
    private val drafts = HashMap<String, String>()
    fun forget() = drafts.clear()

    /** `about` is the email they are for. `go` gets the words, and what to call when they were not sent. */
    fun show(a: LockedActivity, key: String, title: String, about: String, asks: String, go: (text: String, back: () -> Unit) -> Unit) {
        if (!a.canShowDialog()) return
        val pal = Palette(a)
        val d = BottomSheetDialog(a)
        // This window is its own, so it takes the screen's own block with it.
        if (a.contentSecure || Api.guards && SecretLook.holds(about)) d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val scale = a.prefs.textPercent / 100f
        val box = Ui.vbox(a, 24, 20)
        box.addView(Ui.text(a, title, 20f * scale, pal.ink, bold = true).apply { isAccessibilityHeading = true })
        if (about.isNotBlank()) box.addView(Ui.text(a, about, 15f * scale, pal.muted).apply { setPadding(0, Ui.dp(a, 4), 0, 0) })
        val input = EditText(a).apply {
            hint = asks.ifBlank { "What should happen with this?" }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            minLines = 2
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            filters = arrayOf(android.text.InputFilter.LengthFilter(MOST))
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            background = TodayLook.field(a)
            setPadding(Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14), Ui.dp(a, 12))
            textSize = 16f * scale
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (Api.guards && SecretLook.says(s.toString())) d.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            })
            setText(drafts[key].orEmpty())
            setSelection(text.length)
        }
        box.addView(input, TodayLook.wide(Ui.dp(a, 12)))
        var sent = false
        val row = Ui.hbox(a).apply { gravity = Gravity.END; setPadding(0, Ui.dp(a, 16), 0, 0) }
        row.addView(Ui.button(a, "Cancel", "text", compact = true) { d.dismiss() })
        row.addView(Ui.button(a, "Send", "filled", R.drawable.ic_send, compact = true) {
            val text = input.text.toString().trim()
            if (text.isEmpty()) { input.error = "Say what you want first."; return@button }
            sent = true
            drafts.remove(key)
            d.dismiss()
            go(text) { drafts[key] = text }
        })
        box.addView(row)
        d.setContentView(androidx.core.widget.NestedScrollView(a).apply { addView(box) })     // Send stays in reach at the largest text
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        a.track(d) { if (!sent) input.text.toString().let { if (it.isBlank()) drafts.remove(key) else drafts[key] = it } }
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        d.show()
        input.requestFocus()
    }
}
