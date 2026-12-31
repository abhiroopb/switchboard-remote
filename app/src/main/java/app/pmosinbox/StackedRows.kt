package app.pmosinbox

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import org.json.JSONObject

/**
 * One thing PM OS handled, as a stacked row: the message on top, and what was done with it under that, with a small icon. Abhi
 * picked this look on Tue Dec 29 2026. The laptop writes the words (handled_rows.py) and says what was done, so nothing here
 * decides or guesses that. They are other people's words: drawn as plain text, never as markup, so a message can't add a link.
 */
object StackedRows {

    data class Row(val state: String, val icon: String, val who: String, val app: String, val time: String, val said: String, val did: String) {
        /** "Email · 3:15 PM", whichever of the two there is. */
        val meta: String get() = listOf(app, time).filter { it.isNotBlank() }.joinToString(" · ")
        /** The whole row for a screen reader. */
        val spoken: String get() = listOf(listOf(who, app, time).filter { it.isNotBlank() }.joinToString(", "), said, did)
            .filter { it.isNotBlank() }.joinToString(" ") { if (it.last() in ".?!") it else "$it." }
    }

    /** Null when the laptop sent no stack for it. */
    fun row(j: JSONObject?): Row? {
        val said = j?.optString("said").orEmpty()
        val did = j?.optString("did").orEmpty()
        if (j == null || said.isBlank() && did.isBlank()) return null
        return Row(j.optString("state"), j.optString("icon"), j.optString("who"), j.optString("app"), j.optString("time"), said, did.ifBlank { "Not recorded." })
    }

    // --- drawing ----------------------------------------------------------------------------------------------------------------

    private fun picture(icon: String): Int = when (icon) {
        "archive" -> R.drawable.ic_archive
        "save" -> R.drawable.ic_folder
        "out" -> R.drawable.ic_move_out
        "trash" -> R.drawable.ic_trash
        "done" -> R.drawable.ic_check
        "needs" -> R.drawable.ic_error
        "left" -> R.drawable.ic_left_alone
        else -> R.drawable.ic_not_recorded
    }

    private fun color(state: String, dark: Boolean): Int = when (state) {
        "done" -> TodayLook.tone(TodayLogic.Tier.LATER, dark).word
        "needs" -> TodayLook.tone(TodayLogic.Tier.URGENT, dark).word
        "none" -> TodayLook.tone(TodayLogic.Tier.TODO, dark).word
        else -> TodayLook.skin(dark).quiet
    }

    private fun mark(c: Context, icon: String, color: Int, scale: Float) = ImageView(c).apply {
        val d = Ui.dp(c, (21 * scale).toInt())
        setImageResource(picture(icon))
        imageTintList = Ui.tint(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(d, d).apply { marginEnd = Ui.dp(c, 12); topMargin = Ui.dp(c, 1) }
    }

    private fun quietly(v: View) { v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** One message and what was done with it. Nothing in it is cut short. */
    fun view(c: Context, r: Row, scale: Float, open: () -> Unit): View {
        val dark = TodayLook.dark(c)
        val s = TodayLook.skin(dark)
        return Ui.vbox(c, 14, 12).apply {
            minimumHeight = Ui.touch(c)
            contentDescription = r.spoken
            isFocusable = true
            isClickable = true
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            setOnClickListener { open() }
            background = TodayLook.pressable(s.ink, TodayLook.round(c, s.high, 14f))
            // Side by side they would squeeze each other at large text, so then the app and the time go under the name.
            val wide = scale * c.resources.configuration.fontScale < 1.3f && r.who.length + r.meta.length < 40
            val who = Ui.text(c, r.who, 14.5f * scale, s.quiet).apply(::quietly)
            val meta = Ui.text(c, r.meta, 14.5f * scale, s.quiet).apply(::quietly)
            if (wide) addView(Ui.hbox(c).apply {
                addView(who, TodayLook.fill())
                addView(meta, TodayLook.wrap().apply { marginStart = Ui.dp(c, 10) })
            }, TodayLook.wide()) else {
                if (r.who.isNotBlank()) addView(who, TodayLook.wide())
                if (r.meta.isNotEmpty()) addView(meta, TodayLook.wide())
            }
            if (r.said.isNotBlank()) addView(Ui.text(c, r.said, 17f * scale, s.accent, bold = true).apply(::quietly), TodayLook.wide(Ui.dp(c, 2)))
            addView(View(c).apply { setBackgroundColor(s.higher) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxOf(1, Ui.dp(c, 1))).apply { topMargin = Ui.dp(c, 10); bottomMargin = Ui.dp(c, 10) })
            addView(Ui.hbox(c).apply {
                gravity = Gravity.TOP
                addView(mark(c, r.icon, color(r.state, dark), scale))
                addView(Ui.text(c, r.did, 16f * scale, s.ink).apply(::quietly), TodayLook.fill())
            }, TodayLook.wide())
        }
    }

    /** A name and its count as one text, so the count wraps with a long name and never loses its room. */
    fun counted(name: String, count: Int, color: Int): CharSequence = android.text.SpannableString("$name  $count").apply {
        setSpan(android.text.style.ForegroundColorSpan(color), name.length, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /** A line that opens and closes what is under it: a folded row, the rest of a day, or a group at the end. `icon` and `said` may be "". */
    fun fold(c: Context, icon: String, name: String, count: Int?, said: String, scale: Float, open: Boolean, tap: () -> Unit): View {
        val s = TodayLook.skin(TodayLook.dark(c))
        return Ui.hbox(c).apply {
            setPadding(Ui.dp(c, 14), Ui.dp(c, 12), Ui.dp(c, 14), Ui.dp(c, 12))
            minimumHeight = Ui.dp(c, 56)
            contentDescription = listOf(if (count == null) name else "$name, $count", said, if (open) "Open. Tap to close" else "Closed. Tap to open").filter { it.isNotBlank() }.joinToString(". ")
            isFocusable = true
            isClickable = true
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            setOnClickListener { tap() }
            TodayLook.ripple(this)
            if (icon.isNotEmpty()) addView(mark(c, icon, s.quiet, scale))
            addView(Ui.vbox(c).apply {
                addView(Ui.text(c, if (count == null) name else counted(name, count, s.quiet), 16f * scale, s.ink, bold = true).apply(::quietly), TodayLook.wide())
                if (said.isNotBlank()) addView(Ui.text(c, said, 14.5f * scale, s.quiet).apply(::quietly), TodayLook.wide(Ui.dp(c, 2)))
            }, TodayLook.fill())
            addView(TodayLook.chevron(c, s.quiet).apply { rotation = if (open) -90f else 90f; quietly(this) })
        }
    }

    /** Rows on one card with even gaps. `inside` is a folded row that is open in a day's own card, so it has a line around it. */
    fun box(c: Context, rows: List<View>, inside: Boolean = false): LinearLayout = Ui.vbox(c, 8, 8).apply {
        val s = TodayLook.skin(TodayLook.dark(c))
        background = TodayLook.round(c, s.surface, if (inside) 14f else s.radius).apply { if (inside) setStroke(Ui.dp(c, 1), s.higher) }
        rows.forEachIndexed { i, v -> addView(v, TodayLook.wide(if (i == 0) 0 else Ui.dp(c, 8))) }
    }
}
