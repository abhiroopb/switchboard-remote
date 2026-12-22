package app.pmosinbox

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * How the Today page looks (Switchboard 2.0.0, rt-624f8eaf02a3): design B, one color, one icon shape and one name per
 * section, so a section reads by any of the three (the plan: "Works in greyscale too"). The dark colors are the
 * design's own. The light ones keep the same heads over pale bodies.
 */
object TodayLook {

    /** `head` and `onHead` for the bar and filled buttons, `body` under the rows, `word` for colored words on the body,
     *  `line` between rows. */
    data class Tone(val head: Int, val onHead: Int, val body: Int, val word: Int, val line: Int)

    enum class Shape { OCTAGON, CIRCLE, PAGE, SUN, SQUARE }

    private fun c(v: Long) = v.toInt()

    private val DARK = mapOf(
        TodayLogic.Tier.URGENT to Tone(c(0xFFFF6B5E), c(0xFF3A0400), c(0xFF3B1613), c(0xFFFF8A7F), c(0xFF55302C)),
        TodayLogic.Tier.TODO to Tone(c(0xFFFFC14D), c(0xFF3A2600), c(0xFF33270D), c(0xFFFFC14D), c(0xFF4C3E20)),
        TodayLogic.Tier.READ to Tone(c(0xFF7DB8FF), c(0xFF00254D), c(0xFF132640), c(0xFF7DB8FF), c(0xFF22304A)),
        TodayLogic.Tier.LATER to Tone(c(0xFF6FDC9F), c(0xFF00311A), c(0xFF11301F), c(0xFF6FDC9F), c(0xFF22452F)),
        TodayLogic.Tier.HANDLED to Tone(c(0xFF9AA7A4), c(0xFF16201E), c(0xFF1B2321), c(0xFFC3CFCC), c(0xFF26302E)),
    )
    private val LIGHT = mapOf(
        TodayLogic.Tier.URGENT to Tone(c(0xFFFF6B5E), c(0xFF3A0400), c(0xFFFFE9E6), c(0xFF9C2116), c(0xFFF2CBC6)),
        TodayLogic.Tier.TODO to Tone(c(0xFFFFC14D), c(0xFF3A2600), c(0xFFFFF3DC), c(0xFF6F4A00), c(0xFFEEDDB8)),
        TodayLogic.Tier.READ to Tone(c(0xFF7DB8FF), c(0xFF00254D), c(0xFFE6F0FF), c(0xFF0B4A94), c(0xFFC6D8F0)),
        TodayLogic.Tier.LATER to Tone(c(0xFF6FDC9F), c(0xFF00311A), c(0xFFE3F7EB), c(0xFF0F5A34), c(0xFFC0E3CF)),
        TodayLogic.Tier.HANDLED to Tone(c(0xFF9AA7A4), c(0xFF16201E), c(0xFFEDF1F0), c(0xFF3E4A47), c(0xFFD3DBD9)),
    )
    /** The briefing's violet. */
    val BRIEF_DARK = Tone(c(0xFFD3A6FF), c(0xFF2D0A4F), c(0xFF291B3A), c(0xFFD3A6FF), c(0xFF3A2650))
    val BRIEF_LIGHT = Tone(c(0xFFD3A6FF), c(0xFF2D0A4F), c(0xFFF4EAFF), c(0xFF5B2A91), c(0xFFE0CDF5))

    /** The words on a section's body: the title, then the quieter line under it. */
    val INK_DARK = c(0xFFECF2F0)
    val QUIET_DARK = c(0xFFB9C6C3)
    val INK_LIGHT = c(0xFF171D1D)
    val QUIET_LIGHT = c(0xFF44504E)

    fun tone(tier: TodayLogic.Tier, dark: Boolean): Tone = (if (dark) DARK else LIGHT).getValue(tier)
    fun brief(dark: Boolean): Tone = if (dark) BRIEF_DARK else BRIEF_LIGHT

    fun shape(tier: TodayLogic.Tier): Shape = when (tier) {
        TodayLogic.Tier.URGENT -> Shape.OCTAGON
        TodayLogic.Tier.TODO -> Shape.CIRCLE
        TodayLogic.Tier.READ -> Shape.PAGE
        else -> Shape.SQUARE
    }

    fun dark(c: Context): Boolean =
        c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    // --- drawing ------------------------------------------------------------------------------------------------------

    /** An octagon, for Urgent alone: no other section has corners cut like a stop sign. */
    private class Octagon(color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        private val path = Path()
        override fun onBoundsChange(b: android.graphics.Rect) {
            val r = RectF(b)
            val x = r.width() * 0.3f
            val y = r.height() * 0.3f
            path.rewind()
            path.moveTo(r.left + x, r.top); path.lineTo(r.right - x, r.top); path.lineTo(r.right, r.top + y)
            path.lineTo(r.right, r.bottom - y); path.lineTo(r.right - x, r.bottom); path.lineTo(r.left + x, r.bottom)
            path.lineTo(r.left, r.bottom - y); path.lineTo(r.left, r.top + y); path.close()
        }
        override fun draw(canvas: Canvas) = canvas.drawPath(path, paint)
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(f: ColorFilter?) { paint.colorFilter = f }
        @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** An item's icon: its emoji on the section's shape. Decoration only, the title says what it is. */
    fun icon(c: Context, emoji: String, shape: Shape, color: Int, sizeDp: Int = 42): TextView = TextView(c).apply {
        text = emoji
        gravity = Gravity.CENTER
        includeFontPadding = false
        // A fixed size on purpose: the tile is fixed, so its emoji never outgrows it at 200% text.
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, sizeDp * 0.45f)
        fun r(v: Float) = Ui.dpf(c, v)
        background = if (shape == Shape.OCTAGON) Octagon(color) else GradientDrawable().apply {
            setColor(color)
            cornerRadii = when (shape) {
                Shape.PAGE -> floatArrayOf(r(6f), r(6f), r(16f), r(16f), r(6f), r(6f), r(6f), r(6f))
                Shape.SUN -> floatArrayOf(r(21f), r(21f), r(21f), r(21f), r(8f), r(8f), r(8f), r(8f))
                Shape.SQUARE -> FloatArray(8) { r(10f) }
                else -> FloatArray(8) { r(sizeDp / 2f) }
            }
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(Ui.dp(c, sizeDp), Ui.dp(c, sizeDp))
    }

    /** A pill button in a section's color: filled, or outlined 2 dp. At least 48 dp high, and its label may wrap. */
    fun button(c: Context, label: String, tone: Tone, filled: Boolean, sp: Float, minDp: Int = 48, onClick: (View) -> Unit): TextView =
        TextView(c).apply {
            text = label
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            setTextColor(if (filled) tone.onHead else tone.word)
            gravity = Gravity.CENTER
            minHeight = Ui.dp(c, minDp)
            minWidth = Ui.dp(c, 64)
            setPadding(Ui.dp(c, 16), Ui.dp(c, 8), Ui.dp(c, 16), Ui.dp(c, 8))
            val shape = GradientDrawable().apply {
                cornerRadius = Ui.dpf(c, 28f)
                if (filled) setColor(tone.head) else { setColor(0); setStroke(Ui.dp(c, 2), tone.word) }
            }
            val mask = GradientDrawable().apply { cornerRadius = Ui.dpf(c, 28f); setColor(-1) }
            background = RippleDrawable(Ui.tint((if (filled) tone.onHead else tone.word) and 0x00FFFFFF or 0x33000000), shape, mask)
            isClickable = true
            isFocusable = true
            androidx.core.view.ViewCompat.setAccessibilityDelegate(this, ButtonRole)
            setOnClickListener(onClick)
        }

    /** Says "button" for a text that acts as one. */
    object ButtonRole : androidx.core.view.AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }

    fun ripple(v: View) {
        val ta = v.context.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
        v.foreground = ta.getDrawable(0)
        ta.recycle()
    }

    fun wide(top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = top }
    fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun fill() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
}
