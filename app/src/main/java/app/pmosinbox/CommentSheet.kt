package app.pmosinbox

import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONObject

/**
 * Comment on a note (batch 2, rt-8d9e79bee53a; spec rank 2). The viewer opens this sheet from its Comment button, or
 * from Comment in the text-selection bar with the selected words as the quote. The laptop says where the comment goes
 * (GET /api/notes/comment: the live worker that wrote the note, or CoS once that worker is done), and Send posts it
 * (POST /api/notes/comment). Nothing is sent before Send. A laptop before protocol 17 answers 404, and the sheet says
 * the laptop needs to update instead of offering Send.
 */
class CommentSheet(private val activity: LockedActivity, private val api: Api, private val ref: String,
                   private val anchor: View) {

    private var quote = ""


    private val pal = Palette(activity)
    private var draft = ""
    private var clientId = newId()

    private fun newId() = java.util.UUID.randomUUID().toString().replace("-", "")

    /** Opens the sheet; `selected` is the quote (empty for the whole note). A comment that did not send comes back. */
    fun show(selected: String) {
        quote = selected
        if (!activity.canShowDialog()) return
        val d = BottomSheetDialog(activity)
        var sent = false
        val box = Ui.vbox(activity, 24, 20)
        box.addView(Ui.text(activity, "Comment on this note", 22f, pal.ink, bold = true))
        val route = Ui.text(activity, CommentLogic.ROUTING, 14f, pal.muted).apply { setPadding(0, Ui.dp(activity, 4), 0, Ui.dp(activity, 12)) }
        box.addView(route)
        val quoteRow = Ui.hbox(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        val quoteText = TextView(activity).apply {
            text = quote
            textSize = 15f
            setTypeface(typeface, Typeface.ITALIC)
            setTextColor(pal.ink)
            maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(Ui.dp(activity, 12), Ui.dp(activity, 8), Ui.dp(activity, 8), Ui.dp(activity, 8))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(pal.cardHigh)
                cornerRadius = Ui.dp(activity, 8).toFloat()
            }
            contentDescription = "Selected text: $quote"
        }
        quoteRow.addView(quoteText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        quoteRow.addView(Ui.iconButton(activity, R.drawable.ic_close, "Comment on the whole note instead") {
            quote = ""
            quoteRow.visibility = View.GONE
        }.apply { iconTint = Ui.tint(pal.muted) })
        quoteRow.visibility = if (quote.isBlank()) View.GONE else View.VISIBLE
        box.addView(quoteRow)
        val layout = TextInputLayout(activity, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = "Your comment"
            isCounterEnabled = true
            counterMaxLength = CommentLogic.TEXT_MAX
            setPadding(0, Ui.dp(activity, 12), 0, 0)
        }
        val input = TextInputEditText(layout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setText(draft)
        }
        layout.addView(input)
        box.addView(layout)
        val actions = Ui.hbox(activity).apply { gravity = Gravity.END; setPadding(0, Ui.dp(activity, 16), 0, 0) }
        actions.addView(Ui.button(activity, "Cancel", "text", compact = true) { d.dismiss() })
        val send = Ui.button(activity, "Send", "filled", R.drawable.ic_send, compact = true) {
            val text = input.text?.toString()?.trim() ?: ""
            CommentLogic.refusal(text)?.let { layout.error = it; return@button }
            sent = true
            d.dismiss()
            post(text)
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = Ui.dp(activity, 8); isEnabled = false }
        actions.addView(send)
        box.addView(actions)
        d.setContentView(ScrollView(activity).apply { addView(box); setPadding(0, 0, 0, Ui.dp(activity, 40)); clipToPadding = false })
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        activity.track(d) { if (!sent) draft = input.text?.toString() ?: "" }
        d.show()
        input.requestFocus()
        Thread {
            var code = 200
            val got = try {
                api.getJson("/api/notes/comment?ref=" + java.net.URLEncoder.encode(ref, "UTF-8"), 20)
            } catch (e: Api.Failed) {
                code = e.code; e.body
            } catch (e: Exception) {
                code = 0; null
            }
            activity.runOnUiThread {
                if (!d.isShowing) return@runOnUiThread
                when {
                    code == 200 && got != null -> { route.text = got.optString("label").ifBlank { CommentLogic.ROUTE_UNKNOWN }; send.isEnabled = true }
                    code == 404 -> route.text = CommentLogic.OLD_LAPTOP
                    // 403: not a note, or one that stays on the laptop. Send would be refused the same way.
                    code == 403 -> route.text = got?.optString("text")?.ifBlank { null } ?: CommentLogic.ROUTE_UNKNOWN
                    // Anything else (still checking, a laptop hiccup, no answer): Send stays on and the laptop decides.
                    else -> { route.text = got?.optString("text")?.ifBlank { null } ?: CommentLogic.ROUTE_UNKNOWN; send.isEnabled = true }
                }
            }
        }.start()
    }

    private fun post(text: String) {
        // One id per draft (code review): Send again after a lost answer is the same comment, and the laptop answers
        // with the first result instead of delivering it twice. A new id only after it went through.
        val body = JSONObject().put("ref", ref).put("quote", quote).put("text", text).put("client_id", clientId)
        Thread {
            val (code, json) = try {
                api.postJson("/api/notes/comment", body, 20)
            } catch (e: Exception) {
                0 to JSONObject().put("text", "Not sent: cannot reach the laptop. Is Tailscale on?")
            }
            activity.runOnUiThread {
                if (code != 202) draft = text else clientId = newId()
                if (!activity.isFinishing && !activity.isDestroyed) {
                    com.google.android.material.snackbar.Snackbar.make(anchor, CommentLogic.sentLine(code, json.optString("text")),
                        com.google.android.material.snackbar.Snackbar.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}
