package app.pmosinbox

import android.content.Context
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * How Switchboard 2.0.0 looks (rt-f807c2155168). Abhi, Tue Dec 22 2026: "It doesn't look like a professionally developed
 * app. The overall structure and approach is fine. I'm mostly concerned about the UI." One place for color, type,
 * corners, spacing and the button grid, so every screen gets the same answer.
 *
 * Neutral surfaces carry the page. A section's color shows only on small things: its icon, its count, a button. Spacing
 * steps are 4, 8, 12, 16, 24 and 32 dp. He picked this look, quiet cards, on Tue Dec 22 2026. The theme's colors.xml holds
 * the same scale for the parts Material draws.
 */
object TodayLook {

    /** `head` and `onHead` for a filled button or label, `body` for a tint behind an icon or a quiet button, `word` for
     *  colored words on a surface or on `body`, `line` for a rule. */
    data class Tone(val head: Int, val onHead: Int, val body: Int, val word: Int, val line: Int)

    /** The neutral scale and the measures. `radius` is a card, `button` a button, `small` a tile. */
    data class Skin(val bg: Int, val surface: Int, val high: Int, val higher: Int, val line: Int, val ink: Int, val quiet: Int,
                    val accent: Int, val onAccent: Int, val sheet: Int, val radius: Float, val button: Float, val small: Float,
                    val margin: Int)

    private fun c(v: Long) = v.toInt()

    // --- color ----------------------------------------------------------------------------------------------------------

    private val NIGHT = Skin(c(0xFF0F1113), c(0xFF1A1D20), c(0xFF262A2E), c(0xFF33383D), c(0xFF2B3034), c(0xFFF2F4F5), c(0xFFB4BBC0),
        c(0xFF86D3CF), c(0xFF00312F), c(0xFF1A1D20), 20f, 14f, 13f, 16)
    private val DAY = Skin(c(0xFFF1F3F4), c(0xFFFFFFFF), c(0xFFE8EBED), c(0xFFDCE0E3), c(0xFFDFE3E6), c(0xFF14171A), c(0xFF4E565C),
        c(0xFF0F6764), c(0xFFFFFFFF), c(0xFFFFFFFF), 20f, 14f, 13f, 16)
    fun skin(dark: Boolean): Skin = if (dark) NIGHT else DAY

    private val DARK = mapOf(
        TodayLogic.Tier.URGENT to Tone(c(0xFFFF8878), c(0xFF350702), c(0xFF66302A), c(0xFFFFA092), c(0xFF5B302A)),
        TodayLogic.Tier.TODO to Tone(c(0xFFF7C25C), c(0xFF342300), c(0xFF51401D), c(0xFFF8CC78), c(0xFF524425)),
        TodayLogic.Tier.WORKING to Tone(c(0xFF86D3CF), c(0xFF00312F), c(0xFF1F4644), c(0xFF9BE0DC), c(0xFF2A4947)),
        TodayLogic.Tier.READ to Tone(c(0xFF90BDFF), c(0xFF04224A), c(0xFF27436A), c(0xFFA9CBFF), c(0xFF304463)),
        TodayLogic.Tier.LATER to Tone(c(0xFF7FD8A8), c(0xFF002E19), c(0xFF234A36), c(0xFF93E0B7), c(0xFF2B4D3A)),
        TodayLogic.Tier.HANDLED to Tone(c(0xFFB3BDC3), c(0xFF1A1F22), c(0xFF394147), c(0xFFC9D1D6), c(0xFF3A4146)),
    )
    private val LIGHT = mapOf(
        TodayLogic.Tier.URGENT to Tone(c(0xFFBF3322), c(0xFFFFFFFF), c(0xFFFFE4DF), c(0xFF9F2616), c(0xFFF3CCC5)),
        TodayLogic.Tier.TODO to Tone(c(0xFFF3B843), c(0xFF342300), c(0xFFFFEFCF), c(0xFF7D5200), c(0xFFEBD8AE)),
        TodayLogic.Tier.WORKING to Tone(c(0xFF0F6764), c(0xFFFFFFFF), c(0xFFDAF1EF), c(0xFF0B5552), c(0xFFB9DCDA)),
        TodayLogic.Tier.READ to Tone(c(0xFF2461BD), c(0xFFFFFFFF), c(0xFFE1ECFF), c(0xFF17509F), c(0xFFC5D8F5)),
        TodayLogic.Tier.LATER to Tone(c(0xFF1E7648), c(0xFFFFFFFF), c(0xFFDDF4E7), c(0xFF145B36), c(0xFFBCE0CC)),
        TodayLogic.Tier.HANDLED to Tone(c(0xFF566168), c(0xFFFFFFFF), c(0xFFE8ECEE), c(0xFF454F55), c(0xFFD2D9DD)),
    )
    val BRIEF_DARK = Tone(c(0xFFCDB2FF), c(0xFF28104C), c(0xFF483A6B), c(0xFFD9C4FF), c(0xFF463A62))
    val BRIEF_LIGHT = Tone(c(0xFF6A41B8), c(0xFFFFFFFF), c(0xFFEFE7FF), c(0xFF55309C), c(0xFFDCCFF5))

    fun tone(tier: TodayLogic.Tier, dark: Boolean): Tone = (if (dark) DARK else LIGHT).getValue(tier)
    fun brief(dark: Boolean): Tone = if (dark) BRIEF_DARK else BRIEF_LIGHT

    /** Second buttons: the same grey in every section, so one button leads. */
    fun side(dark: Boolean): Tone = skin(dark).let { Tone(it.high, it.ink, it.high, it.ink, it.line) }

    /** The main button in an item: one color for "go" everywhere, so red only ever means urgent. */
    fun main(t: Tone, dark: Boolean): Tone = skin(dark).let { t.copy(head = it.accent, onHead = it.onAccent) }

    fun dark(c: Context): Boolean =
        c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    // --- type --------------------------------------------------------------------------------------------------------------

    private val faces = HashMap<Int, Typeface>()

    /** The app's own face at a weight, from its one variable font file. */
    fun face(c: Context, weight: Int): Typeface = faces.getOrPut(weight) {
        val family = try { c.resources.getFont(R.font.switchboard) } catch (e: RuntimeException) { Typeface.SANS_SERIF }
        Typeface.create(family, weight, false)
    }

    /** What dims the page under an open item. */
    val SCRIM = c(0xA6000000)

    // --- the shell --------------------------------------------------------------------------------------------------------------

    /** The window's ground: the page, with its own color under the system bar at the foot. */
    class Edges : Drawable() {
        private val paint = android.graphics.Paint()
        private var top = 0
        private var bottom = 0
        var foot = 0
            set(v) { if (field != v) { field = v; invalidateSelf() } }
        fun set(top: Int, bottom: Int) { if (this.top != top || this.bottom != bottom) { this.top = top; this.bottom = bottom; invalidateSelf() } }
        override fun draw(canvas: android.graphics.Canvas) {
            canvas.drawColor(top)
            paint.color = bottom
            canvas.drawRect(0f, (bounds.bottom - foot).toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(f: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    fun navGround(c: Context): Int = skin(dark(c)).surface

    /** The tab bar: the chosen tab sits on a quiet pill. */
    fun nav(v: com.google.android.material.navigation.NavigationBarView) {
        val c = v.context
        val s = skin(dark(c))
        v.setBackgroundColor(navGround(c))
        v.elevation = 0f
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        v.itemIconTintList = android.content.res.ColorStateList(states, intArrayOf(s.ink, s.quiet))
        v.itemTextColor = android.content.res.ColorStateList(states, intArrayOf(s.ink, s.quiet))
        v.itemActiveIndicatorColor = Ui.tint(s.higher)
        fun walk(x: View) { if (x is TextView) x.typeface = face(c, 600) else if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i)) }
        v.post { walk(v) }
    }

    // --- pieces ---------------------------------------------------------------------------------------------------------------

    /** An item's emoji on a tinted tile, one shape for every section. Decoration only, the title says what it is. */
    fun icon(c: Context, emoji: String, tone: Tone, sizeDp: Int = 44): TextView = TextView(c).apply {
        text = emoji
        gravity = Gravity.CENTER
        includeFontPadding = false
        // A fixed size on purpose: the tile is fixed, so its emoji never outgrows it at 200% text.
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, sizeDp * 0.5f)
        background = round(c, tone.body, skin(true).small * sizeDp / 44f)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(Ui.dp(c, sizeDp), Ui.dp(c, sizeDp))
    }

    fun round(c: Context, color: Int, radiusDp: Float) = GradientDrawable().apply { setColor(color); cornerRadius = Ui.dpf(c, radiusDp) }

    /** Send takes its color once there is something to send. */
    fun send(b: com.google.android.material.button.MaterialButton, ready: Boolean) {
        val s = skin(dark(b.context))
        b.backgroundTintList = Ui.tint(if (ready) s.accent else s.high)
        b.iconTint = Ui.tint(if (ready) s.onAccent else s.quiet)
    }

    /** A place to type in an item: hollow and outlined, so it never reads as one more button. */
    fun field(c: Context): GradientDrawable = skin(dark(c)).let { s ->
        round(c, if (dark(c)) s.bg else s.surface, s.button).apply { setStroke(Ui.dp(c, 1), edge(dark(c))) } }

    /** The outline of a place to type: 3:1 on the sheet, as a control needs. */
    fun edge(dark: Boolean): Int = if (dark) c(0xFF737C83) else c(0xFF7F888E)

    /** One part of a switch at the top of a page: the open one is filled and heavier, the others are quiet. */
    fun segment(b: com.google.android.material.button.MaterialButton) {
        val night = dark(b.context)
        val s = skin(night)
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        b.backgroundTintList = android.content.res.ColorStateList(states, intArrayOf(s.higher, s.surface))
        b.setTextColor(android.content.res.ColorStateList(states, intArrayOf(s.ink, s.quiet)))
        b.strokeColor = Ui.tint(edge(night))
        b.typeface = face(b.context, 500)
        b.addOnCheckedChangeListener { v, on -> v.typeface = face(v.context, if (on) 600 else 500) }
    }

    /** Two or three lines that end evenly, with no word left alone. */
    fun balance(v: TextView) { v.breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED; v.hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE }

    /** A card's ground, with its own corners at the top and the bottom, for rows that sit in one group. */
    fun part(c: Context, color: Int, top: Float, bottom: Float) = GradientDrawable().apply {
        setColor(color)
        val t = Ui.dpf(c, top); val b = Ui.dpf(c, bottom)
        cornerRadii = floatArrayOf(t, t, t, t, b, b, b, b)
    }

    /** A flat ground that answers a touch. */
    fun pressable(color: Int, shape: GradientDrawable): Drawable {
        val mask = shape.constantState!!.newDrawable().mutate() as GradientDrawable
        mask.setColor(-1)
        return RippleDrawable(Ui.tint(color and 0x00FFFFFF or 0x26000000), shape, mask)
    }

    /** A button: filled in the section's color, or on its quiet tint. Never outlined, one corner for all, one line where it
     *  fits and three at most. */
    fun button(c: Context, label: String, tone: Tone, filled: Boolean, sp: Float, minDp: Int = 48, onClick: (View) -> Unit): TextView =
        TextView(c).apply {
            text = label
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp)
            typeface = face(c, 600)
            setTextColor(if (filled) tone.onHead else tone.word)
            gravity = Gravity.CENTER
            includeFontPadding = false
            minHeight = Ui.dp(c, minDp)
            minWidth = Ui.dp(c, 64)
            maxLines = 3
            setPadding(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8))
            background = pressable(if (filled) tone.onHead else tone.word, round(c, if (filled) tone.head else tone.body, skin(true).button))
            isClickable = true
            isFocusable = true
            androidx.core.view.ViewCompat.setAccessibilityDelegate(this, ButtonRole)
            setOnClickListener(onClick)
        }

    /** The verb at the end of a row. Every one is as wide as the next, so they make one column. */
    fun verb(c: Context, label: String, tone: Tone, filled: Boolean, scale: Float, onClick: (View) -> Unit): View =
        button(c, label, tone, filled, 15f * scale, 40, onClick).apply {
            maxLines = 1
            setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0)
        }
    fun verbSize(c: Context, scale: Float) = LinearLayout.LayoutParams(Ui.dp(c, 80.times(maxOf(1f, scale)).toInt()), Ui.dp(c, 40))


    /** A row that only opens. */
    fun chevron(c: Context, color: Int): View = ImageView(c).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = Ui.tint(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 24), Ui.dp(c, 24))
    }

    /**
     * Second buttons, always in the same grid: two equal halves to a line, all as tall as the tallest. An odd one out takes
     * the whole last line, and so does every one when a label would need a third line in half the width.
     */
    class Grid(c: Context, private val gap: Int) : ViewGroup(c) {
        private var cols = 2
        private var cell = 0

        override fun onMeasure(w: Int, h: Int) {
            val width = MeasureSpec.getSize(w)
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val half = MeasureSpec.makeMeasureSpec((width - gap) / 2, MeasureSpec.EXACTLY)
            val kids = (0 until childCount).map { getChildAt(it) }
            kids.forEach { it.measure(half, free) }
            cols = if (kids.size < 2 || kids.any { (it as? TextView)?.lineCount ?: 1 > 2 }) 1 else 2
            fun wide(i: Int) = cols == 1 || (i == kids.lastIndex && kids.size % 2 == 1)
            fun spec(i: Int) = if (wide(i)) MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY) else half
            kids.forEachIndexed { i, k -> k.measure(spec(i), free) }
            cell = kids.maxOfOrNull { it.measuredHeight } ?: 0
            kids.forEachIndexed { i, k -> k.measure(spec(i), MeasureSpec.makeMeasureSpec(cell, MeasureSpec.EXACTLY)) }
            val lines = (kids.size + cols - 1) / cols
            setMeasuredDimension(width, lines * cell + (lines - 1).coerceAtLeast(0) * gap)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            for (i in 0 until childCount) {
                val k = getChildAt(i)
                val y = i / cols * (cell + gap)
                val start = if (i % cols == 0) 0 else r - l - k.measuredWidth
                val x = if (rtl) r - l - k.measuredWidth - start else start
                k.layout(x, y, x + k.measuredWidth, y + k.measuredHeight)
            }
        }
    }

    /** Added to the laptop's stylesheet for a note, so it reads as a page of this app: the same grounds, ink, link color and
     *  type. `:root:root` outranks the laptop's own light and dark rules, since the app may be set apart from the phone. */
    fun noteCss(dark: Boolean): String = skin(dark).let { s ->
        fun hex(v: Int) = "#%06x".format(v and 0xFFFFFF)
        "\n@font-face{font-family:Switchboard;font-display:swap;src:url($NOTE_FONT);font-weight:100 900}" +
            ":root:root{--bg:${hex(s.bg)};--card:${hex(s.surface)};--ink:${hex(s.ink)};--muted:${hex(s.quiet)};--line:${hex(s.line)};" +
            "--accent:${hex(s.accent)};font-family:Switchboard,system-ui,sans-serif}" +
            "main{padding:8px 20px 48px}h1{font-size:26px;font-weight:700;line-height:1.2}h2{font-size:20px;font-weight:600;margin-top:28px}" +
            "h3,h4{font-weight:600}b,strong,th{font-weight:600}img{border-radius:14px}pre{border-radius:14px;border:0;padding:14px}" +
            "table{border-collapse:separate;border-spacing:0;background:var(--card);border-radius:14px;overflow:hidden}" +
            "td,th{border:0;border-bottom:1px solid var(--line);padding:10px 14px;text-align:left}tr:last-child td{border-bottom:0}"
    }

    /** Where a note's page asks for the app's typeface. The viewer answers it from the app itself. */
    const val NOTE_FONT = "/switchboard-font.ttf"

    /** Says "button" for a text that acts as one. */
    object ButtonRole : androidx.core.view.AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }

    /** A page with no list on it: a picture, what is so, and one line about it. */
    fun blank(c: Context, scale: Float, picture: String, name: String, words: String): LinearLayout = skin(dark(c)).let { s ->
        Ui.vbox(c, 32, 0).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(paddingLeft, Ui.dp(c, 104), paddingRight, Ui.dp(c, 40))
            addView(Ui.text(c, picture, 64f, s.ink).apply { gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(Ui.text(c, name, 28f * scale, s.ink).apply {
                typeface = face(c, 700)
                gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 6))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            addView(Ui.text(c, words, 16f * scale, s.quiet).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) })
        }
    }

    /** The same page when something went wrong, with the way to try again. */
    fun trouble(c: Context, scale: Float, name: String, words: String, mark: String = "🔌", label: String = "Try again", again: () -> Unit): LinearLayout =
        blank(c, scale, mark, name, words).apply {
            addView(button(c, label, main(side(dark(c)), dark(c)), filled = true, sp = 16f * scale, minDp = 56) { again() }, wide(Ui.dp(c, 28)))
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
