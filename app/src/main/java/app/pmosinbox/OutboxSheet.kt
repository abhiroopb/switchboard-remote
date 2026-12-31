package app.pmosinbox

import android.text.InputType
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/**
 * "Held on the phone" (Switchboard 1.8.4, rt-24fa529a1991): every send waiting for the laptop, oldest first, in the
 * order it will go. Each says what it is and where it goes, when it was written, and its state. One not yet sent can
 * be edited (typed words only, never a picked option) or cancelled; Send now tries at once. A "Not sent" item says why
 * (usually the card changed or closed meanwhile) and can be copied or removed. Opened from the header's "N held", the
 * menu, or the notification after a run.
 */
class OutboxSheet(private val host: MainActivity) {
    private val pal = Palette(host)
    private val sheet = BottomSheetDialog(host)
    private val list = Ui.vbox(host, 20, 4)
    private val changed: () -> Unit = { draw() }

    fun show() {
        if (!host.canShowDialog()) return
        sheet.setContentView(ScrollView(host).apply { addView(list); setPadding(0, 0, 0, Ui.dp(host, 32)); clipToPadding = false })
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        host.outbox.listen(changed)
        host.track(sheet) { host.outbox.unlisten(changed) }
        draw()
        sheet.show()
    }

    private fun clock(at: Long): String {
        val day = android.text.format.DateUtils.isToday(at)
        val time = android.text.format.DateFormat.getTimeFormat(host).format(java.util.Date(at))
        return if (day) time else android.text.format.DateFormat.format("EEE", at).toString() + " " + time
    }

    private fun draw() {
        list.removeAllViews()
        val items = host.outbox.all()
        list.addView(Ui.text(host, "Held on the phone", 22f, pal.ink, bold = true).apply {
            isAccessibilityHeading = true
            setPadding(0, Ui.dp(host, 16), 0, 0)
        })
        val waiting = items.count { it.waiting }
        list.addView(Ui.text(host, when {
            items.isEmpty() -> "Nothing is waiting. What you send while the laptop can't be reached waits here."
            waiting > 0 -> "These go to the laptop in this order once it answers, with the time you wrote them. " +
                "Nothing is sent twice."
            else -> "Nothing is waiting."
        }, 14f, pal.muted).apply { setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 8)) })
        if (waiting > 0) list.addView(Ui.button(host, "Send now", "filled", compact = true) {
            host.outbox.kick(force = true)
            host.snack(list, "Trying the laptop now.")
        }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT) })
        val now = System.currentTimeMillis()
        items.forEachIndexed { i, item -> list.addView(row(i + 1, item, now)) }
    }

    private fun row(n: Int, item: OutboxLogic.Item, now: Long): LinearLayout {
        val box = Ui.vbox(host).apply {
            setPadding(Ui.dp(host, 14), Ui.dp(host, 12), Ui.dp(host, 14), Ui.dp(host, 8))
            background = pal.rounded(if (item.state == OutboxLogic.NOT_SENT) pal.goldContainer else pal.card, Ui.dpf(host, 14f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = Ui.dp(host, 10) }
        }
        val lead = if (item.waiting) "$n. " else ""
        box.addView(Ui.text(host, lead + item.title, 15f, pal.ink, bold = true, maxLines = 3))
        if (item.text.isNotBlank()) box.addView(Ui.text(host, item.text, 15f, pal.ink, maxLines = 8).apply {
            setPadding(0, Ui.dp(host, 4), 0, 0)
            setTextIsSelectable(true)
        })
        if (item.images.isNotEmpty()) box.addView(Ui.text(host,
            "+ ${item.images.size} image${if (item.images.size > 1) "s" else ""}", 13f, pal.muted))
        box.addView(Ui.text(host, OutboxLogic.stateLine(item, now, ::clock), 13f,
            if (item.state == OutboxLogic.NOT_SENT) pal.onGoldContainer else pal.muted).apply { setPadding(0, Ui.dp(host, 6), 0, 0) })
        val actions = Ui.FlowRow(host, Ui.dp(host, 4), end = true)
        if (item.editable) actions.addView(Ui.button(host, "Edit", "text", compact = true) { edit(item) })
        if (item.text.isNotBlank() && !item.waiting) actions.addView(Ui.button(host, "Copy", "text", compact = true) { copy(item.text) })
        if (item.state == OutboxLogic.NOT_SENT) actions.addView(Ui.button(host, "Send again", "text", compact = true) {
            host.outbox.sendAgain(host.api, item.id) { why -> if (sheet.isShowing) host.snack(list, why.ifEmpty { "Sending again." }) }
        })
        if (item.cancellable) actions.addView(Ui.button(host, if (item.waiting) "Cancel" else if (item.state == OutboxLogic.NOT_SENT) "Delete" else "Remove", "text", compact = true) {
            if (item.waiting) confirmCancel(item) else host.outbox.cancel(item.id)
        })
        if (actions.childCount > 0) box.addView(actions, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return box
    }

    private fun confirmCancel(item: OutboxLogic.Item) {
        host.track(MaterialAlertDialogBuilder(host)
            .setTitle("Cancel this?")
            .setMessage("It never goes to the laptop.")
            .setPositiveButton("Cancel it") { _, _ ->
                if (!host.outbox.cancel(item.id)) host.snack(list, "It is sending right now. Look again in a moment.")
            }
            .setNegativeButton("Keep it", null)
            .show())
    }

    private fun edit(item: OutboxLogic.Item) {
        val layout = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            setPadding(Ui.dp(host, 20), Ui.dp(host, 8), Ui.dp(host, 20), 0)
        }
        val box = TextInputEditText(layout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            minLines = 3
            maxLines = 10
            setText(item.text)
        }
        layout.addView(box)
        host.track(MaterialAlertDialogBuilder(host)
            .setTitle("Edit before it goes")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val ok = host.outbox.edit(item.id, box.text?.toString().orEmpty())
                if (!ok) host.snack(list, if (box.text.isNullOrBlank()) "Empty: cancel it instead." else if (TypedSecret.says(box.text.toString())) "Not saved. Words with a code or a password don't wait on the phone." else "It already went, or is sending now.")
            }
            .setNegativeButton("Back", null)
            .show())
    }

    private fun copy(text: String) {
        val cm = host.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Held text", text))
        host.snack(list, "Copied", long = false)
    }
}
