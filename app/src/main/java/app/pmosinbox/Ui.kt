package app.pmosinbox

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

/**
 * Colors and type for every screen: the neutral scale from TodayLook and the Material 3 roles from the theme, plus the
 * three state colors for workers. Gold means something waits on him, so an ordinary second button is neutral. Every screen reads color through here so dark and light stay consistent.
 */
class Palette(private val context: Context) {
    val night = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
    private fun attr(id: Int) = MaterialColors.getColor(context, id, 0)
    private fun res(id: Int) = ContextCompat.getColor(context, id)

    private val skin = TodayLook.skin(night)
    val bg get() = skin.bg
    val surface get() = skin.bg
    val card get() = skin.surface
    val cardHigh get() = skin.high
    val ink get() = skin.ink
    val muted get() = skin.quiet
    val line get() = skin.line
    val accent get() = skin.accent
    val onAccent get() = skin.onAccent
    val accentContainer get() = attr(com.google.android.material.R.attr.colorPrimaryContainer)
    val onAccentContainer get() = attr(com.google.android.material.R.attr.colorOnPrimaryContainer)
    private val waits = TodayLook.tone(TodayLogic.Tier.TODO, night)
    val gold get() = waits.word
    val goldContainer get() = waits.body
    val onGoldContainer get() = waits.word
    /** Red words for an account alert, on a card. */
    val alarm get() = TodayLook.tone(TodayLogic.Tier.URGENT, night).word
    val error get() = attr(androidx.appcompat.R.attr.colorError)
    val mine get() = res(R.color.chat_mine)
    val mineInk get() = res(R.color.chat_mine_ink)
    val report get() = res(R.color.chat_report)
    val code get() = skin.high
    val running get() = res(R.color.state_running)
    val waiting get() = res(R.color.state_waiting)
    val idle get() = res(R.color.state_idle)

    fun rounded(color: Int, radiusPx: Float, stroke: Int = 0, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusPx
            if (stroke > 0) setStroke(stroke, strokeColor)
        }

    fun stateColor(state: String): Int = when (state) {
        "working" -> running
        "blocked" -> waiting
        else -> idle
    }
}

/** Layout helpers: phone or tablet, a centered max-width column, cards, text. */
object Ui {
    fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()
    fun dpf(c: Context, v: Float): Float = v * c.resources.displayMetrics.density

    /** The Galaxy Tab and other large screens get the navigation rail and two panes. */
    fun isTablet(c: Context): Boolean = c.resources.configuration.smallestScreenWidthDp >= 600
    /** Wide enough for list and detail side by side in both orientations (the Tab; a phone or a small tablet never).
     *  By the smallest width, so rotating never leaves a layout built for the other orientation (code review). */
    fun twoPane(c: Context): Boolean = c.resources.configuration.smallestScreenWidthDp >= 700
    /** Touch targets: 48 dp on a phone, 56 dp on a tablet (the owner, Dec 9 2026: "larger touch targets"). */
    fun touch(c: Context): Int = dp(c, if (isTablet(c)) 56 else 48)

    /** A column that never grows past `maxDp` and sits centered in wider space (no stretched full-width cards). */
    fun column(child: View, maxDp: Int): FrameLayout = MaxWidth(child.context, dp(child.context, maxDp)).apply {
        addView(child, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    class MaxWidth(context: Context, private val maxPx: Int) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            if (w > maxPx) {
                val pad = (w - maxPx) / 2
                setPadding(pad, paddingTop, pad, paddingBottom)
            } else if (paddingLeft != 0 || paddingRight != 0) {
                setPadding(0, paddingTop, 0, paddingBottom)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    fun text(c: Context, value: CharSequence, sp: Float, color: Int, bold: Boolean = false, maxLines: Int = 0): TextView =
        TextView(c).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            typeface = TodayLook.face(c, if (bold) 600 else 400)
            if (maxLines > 0) {
                this.maxLines = maxLines
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
        }

    /** A filled card on the low surface, with the look's corners and no shadow. */
    fun card(c: Context, pal: Palette): MaterialCardView = MaterialCardView(c).apply {
        radius = dpf(c, TodayLook.skin(TodayLook.dark(c)).radius)
        cardElevation = 0f
        strokeWidth = 0
        setCardBackgroundColor(pal.card)
        useCompatPadding = false
        isClickable = true
        isFocusable = true
    }

    /** One card that holds a list of rows, with a hair between them. */
    fun group(c: Context): LinearLayout = vbox(c).apply {
        val skin = TodayLook.skin(TodayLook.dark(c))
        background = TodayLook.round(c, skin.surface, skin.radius)
        clipToOutline = true
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setColor(skin.line); setSize(0, dp(c, 1)) }
        dividerPadding = dp(c, 16)
    }

    fun vbox(c: Context, padH: Int = 0, padV: Int = 0) = LinearLayout(c).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(c, padH), dp(c, padV), dp(c, padH), dp(c, padV))
    }

    fun hbox(c: Context) = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    /** A Material button in one of the M3 styles: "filled", "tonal", "outlined" or "text". */
    fun button(c: Context, label: String, style: String = "tonal", icon: Int = 0, compact: Boolean = false,
               onClick: (View) -> Unit): MaterialButton {
        val attr = when (style) {
            "text" -> androidx.appcompat.R.attr.borderlessButtonStyle
            else -> 0   // filled; "tonal" and "outlined" are the one neutral second button
        }
        val b = if (attr == 0) MaterialButton(c) else MaterialButton(c, null, attr)
        if (style == "tonal" || style == "outlined") {
            val pal = Palette(c)
            b.backgroundTintList = tint(pal.cardHigh)
            b.setTextColor(pal.ink)
            b.iconTint = tint(pal.ink)
        }
        b.text = label
        b.isAllCaps = false
        b.typeface = TodayLook.face(c, 600)
        if (compact) {
            // Standard Material 3 size (the owner, Dec 9 2026, on the Tab: the inbox buttons were "weirdly too big"):
            // a 40 dp button inside the default 48 dp touch area, label 14 sp, standard padding.
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            b.setPadding(dp(c, 16), b.paddingTop, dp(c, if (icon != 0) 20 else 16), b.paddingBottom)
        } else {
            b.minHeight = touch(c)
            b.minimumHeight = touch(c)
            b.insetTop = 0
            b.insetBottom = 0
        }
        if (icon != 0) {
            b.setIconResource(icon)
            b.iconPadding = dp(c, 8)
        }
        b.setOnClickListener(onClick)
        return b
    }

    /** An icon-only button with a spoken label (accessibility) and a 48 dp target. */
    fun iconButton(c: Context, icon: Int, label: String, onClick: (View) -> Unit): MaterialButton =
        MaterialButton(c, null, com.google.android.material.R.attr.materialIconButtonStyle).apply {
            setIconResource(icon)
            iconTint = tint(Palette(c).muted)
            contentDescription = label
            tooltipText = label
            minWidth = touch(c)
            minimumWidth = touch(c)
            minHeight = touch(c)
            minimumHeight = touch(c)
            setOnClickListener(onClick)
        }

    /** A card's three-dot button at the end of its top row. It reaches into the card's own padding, so the row keeps the
     *  height of its words. Android gives a view no touch outside its parent, so the card passes on the ones that land there. */
    fun corner(top: LinearLayout, dots: View) {
        val c = top.context
        top.addView(dots, LinearLayout.LayoutParams(touch(c), touch(c)).apply {
            topMargin = -dp(c, 12); bottomMargin = -dp(c, 12); marginEnd = -dp(c, 12) })
        dots.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val card = top.parent as? ViewGroup ?: return@addOnLayoutChangeListener
            val area = android.graphics.Rect(0, 0, v.width, v.height)
            card.offsetDescendantRectToMyCoords(v, area)
            card.touchDelegate = android.view.TouchDelegate(area, v)
        }
    }

    /** A small rounded label: a state, a "Lean" marker, a count. */
    fun pill(c: Context, value: String, bg: Int, fg: Int): TextView = TextView(c).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(fg)
        typeface = TodayLook.face(c, 600)
        background = GradientDrawable().apply { setColor(bg); cornerRadius = dpf(c, 8f) }
        setPadding(dp(c, 8), dp(c, 2), dp(c, 8), dp(c, 2))
    }

    /** Children in rows that wrap, each row pushed to the end (option buttons sit at the card's end). */
    class FlowRow(context: Context, private val gapPx: Int, private val end: Boolean = true) : ViewGroup(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val max = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
            var x = 0; var y = 0; var rowH = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                if (ch.visibility == GONE) continue
                ch.measure(MeasureSpec.makeMeasureSpec(max, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                if (x > 0 && x + ch.measuredWidth > max) { y += rowH + gapPx; x = 0; rowH = 0 }
                x += ch.measuredWidth + gapPx
                rowH = maxOf(rowH, ch.measuredHeight)
            }
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), y + rowH + paddingTop + paddingBottom)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val max = r - l - paddingLeft - paddingRight
            val rows = mutableListOf<MutableList<View>>(mutableListOf())
            var x = 0
            for (i in 0 until childCount) {
                val ch = getChildAt(i)
                if (ch.visibility == GONE) continue
                if (x > 0 && x + ch.measuredWidth > max) { rows.add(mutableListOf()); x = 0 }
                rows.last().add(ch)
                x += ch.measuredWidth + gapPx
            }
            var y = paddingTop
            val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
            for (row in rows) {
                val w = row.sumOf { it.measuredWidth } + gapPx * (row.size - 1).coerceAtLeast(0)
                var cx = paddingLeft + if (end != rtl) max - w else 0
                val h = row.maxOfOrNull { it.measuredHeight } ?: 0
                for (ch in row) { ch.layout(cx, y, cx + ch.measuredWidth, y + ch.measuredHeight); cx += ch.measuredWidth + gapPx }
                y += h + gapPx
            }
        }
    }

    fun tint(color: Int): ColorStateList = ColorStateList.valueOf(color)

    /**
     * The one composer shape (1.5.7, rt-32c7f3a31907; Abhi, Dec 11 2026, with Google Messages as the reference: "In
     * CoS incorporate the image mic and send buttons into the text box"): one rounded pill holding the leading
     * buttons (attach, keys), the text field and the trailing buttons (mic), with one round send button beside it.
     * The field keeps its own padding but loses its background: the pill is the box.
     */
    fun pillRow(c: Context, box: EditText, leading: List<View>, trailing: List<View>, send: MaterialButton): LinearLayout {
        val pal = Palette(c)
        val pill = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            background = TodayLook.field(c)
            setPadding(dp(c, 2), 0, dp(c, 2), 0)
            minimumHeight = touch(c)
        }
        for (v in leading + trailing) fullIcon(c, v)
        for (v in leading) pill.addView(v, LinearLayout.LayoutParams(touch(c), touch(c)))
        box.background = null
        box.setPadding(if (leading.isEmpty()) dp(c, 16) else dp(c, 2), dp(c, 12), dp(c, 2), dp(c, 12))
        pill.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (v in trailing) pill.addView(v, LinearLayout.LayoutParams(touch(c), touch(c)))
        fullIcon(c, send)
        send.backgroundTintList = tint(pal.accent)
        send.iconTint = tint(pal.onAccent)
        send.cornerRadius = touch(c) / 2   // a circle at 48 dp, and at 56 dp on a tablet
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(c, 16), dp(c, 4), dp(c, 12), dp(c, 6))
        }
        row.addView(pill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(send, LinearLayout.LayoutParams(touch(c), touch(c)).apply { marginStart = dp(c, 6) })
        return row
    }

    /** A composer button's icon at full size (1.5.8; Abhi, Dec 11 2026: "The image and mic icons are oddly small"):
     *  a 24 dp icon centred in a 48 dp target, like send. In the old 44 dp slot Material shrank it to about 17 dp. */
    fun fullIcon(c: Context, v: View) {
        val b = v as? MaterialButton ?: return
        b.iconSize = dp(c, 24)
        b.iconPadding = 0
        b.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
        // The style's 4 dp insets stay on all four sides, so send's fill stays a circle (zeroing only top and bottom
        // made it a tall oval) and the 48 dp touch target is unchanged.
        val side = (touch(c) - dp(c, 24)) / 2
        b.setPadding(side, 0, side, 0)
    }

    /** Window insets on Android 10 too (WindowInsets.Type is API 30; minSdk is 29). */
    fun barInsets(insets: android.view.WindowInsets, withIme: Boolean): android.graphics.Insets =
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val types = android.view.WindowInsets.Type.systemBars() or
                (if (withIme) android.view.WindowInsets.Type.ime() else 0)
            insets.getInsets(types)
        } else {
            @Suppress("DEPRECATION")
            insets.systemWindowInsets
        }

    fun consumed(insets: android.view.WindowInsets): android.view.WindowInsets =
        if (android.os.Build.VERSION.SDK_INT >= 30) android.view.WindowInsets.CONSUMED
        else @Suppress("DEPRECATION") insets.consumeSystemWindowInsets()
}
