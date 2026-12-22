package app.pmosinbox

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.Spanned
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.ceil

/** Markdown with its tables drawn as tables (2.0.0). The words between them, and in each cell, are the caller's own text. */
object MdView {

    /** `make` draws a stretch of Markdown the way this screen does. With no table in `src` the answer is `make(src)` itself. */
    fun of(ctx: Context, pal: Palette, src: String, onLink: (String) -> Unit, make: (String) -> TextView): View {
        val pieces = TableLogic.split(src)
        if (pieces.none { it is TableLogic.Piece.Table }) return make(src)
        return Ui.vbox(ctx).apply {
            pieces.forEachIndexed { n, p ->
                val view = when (p) {
                    is TableLogic.Piece.Text -> make(p.markdown)
                    is TableLogic.Piece.Table -> Scroller(ctx, Grid(ctx, pal, p, onLink, make))
                }
                addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (n > 0) topMargin = Ui.dp(ctx, 10)
                })
            }
        }
    }

    /** Sideways scroll for a table wider than the page. The page itself never moves sideways. */
    @SuppressLint("ViewConstructor")
    private class Scroller(ctx: Context, private val grid: Grid) : HorizontalScrollView(ctx) {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var x0 = 0f
        private var y0 = 0f
        /** A cell holds the drag: he is selecting words in it. */
        private var held = false

        init {
            isScrollbarFadingEnabled = false       // the bar shows only when there is more to the side
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(Ui.dp(ctx, 24))
            scrollBarSize = Ui.dp(ctx, 3)
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(grid, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            grid.fit(if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) resources.displayMetrics.widthPixels
                else MeasureSpec.getSize(widthMeasureSpec))
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val under = if (grid.measuredWidth > measuredWidth) Ui.dp(context, 8) else 0   // the bar's own room, off the words
            if (paddingBottom != under) { setPadding(0, 0, 0, under); super.onMeasure(widthMeasureSpec, heightMeasureSpec) }
        }

        override fun requestDisallowInterceptTouchEvent(disallow: Boolean) {
            held = disallow
            super.requestDisallowInterceptTouchEvent(disallow)
        }

        /** A sideways drag on a wide table is the table's, not a card's swipe. An up or down one goes to the page. */
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (canScrollHorizontally(1) || canScrollHorizontally(-1)) when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { held = false; x0 = ev.x; y0 = ev.y; parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> if (!held && abs(ev.y - y0) > slop / 2f && abs(ev.y - y0) > abs(ev.x - x0))
                    parent?.requestDisallowInterceptTouchEvent(false)
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    @SuppressLint("ViewConstructor")
    private class Grid(ctx: Context, pal: Palette, table: TableLogic.Piece.Table, onLink: (String) -> Unit, make: (String) -> TextView) :
        ViewGroup(ctx) {
        private val cols = table.head.size
        private val line = Paint().apply { color = pal.line; strokeWidth = maxOf(1, Ui.dp(ctx, 1)).toFloat() }
        private val shade = Paint().apply { color = pal.code }
        private val heights = IntArray(table.rows.size + 1)
        private var widths = List(cols) { 0 }
        private var room = 0
        private val floor: Int

        init {
            setWillNotDraw(false)
            val padH = Ui.dp(ctx, 8)
            val padV = Ui.dp(ctx, 6)
            val look = make("")
            val heads = table.head.map { TableLogic.words(it).text }
            (listOf(table.head) + table.rows).forEachIndexed { r, row ->
                row.forEachIndexed { c, cell ->
                    val words = Render.cell(cell, onLink, pal.accent, pal.code)
                    val link = !(words as? Spanned)?.getSpans(0, words.length, Render.Link::class.java).isNullOrEmpty()
                    addView((if (link) make("") else light(ctx, look)).apply {
                        text = words
                        setPadding(padH, padV, padH, padV)
                        gravity = Gravity.TOP or when (table.align[c]) {
                            TableLogic.Align.CENTER -> Gravity.CENTER_HORIZONTAL
                            TableLogic.Align.END -> Gravity.END
                            else -> Gravity.START
                        }
                        if (r == 0) setTypeface(typeface, Typeface.BOLD)
                        // A cell with a link keeps its own words, so TalkBack can still open the link.
                        else if (!link) contentDescription = TableLogic.spoken(heads[c], words.toString())
                    })
                }
            }
            // About nine letters of this screen's own text, so large text keeps readable columns too.
            floor = (look.textSize * 5.5f).toInt() + 2 * padH
        }

        /** A cell with this screen's own look and none of the cost of selectable text: 240 of those took seconds to draw
         *  on the emulator. Holding a cell copies it. */
        private fun light(ctx: Context, look: TextView) = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, look.textSize)
            setTextColor(look.textColors)
            typeface = look.typeface
            setLineSpacing(look.lineSpacingExtra, look.lineSpacingMultiplier)
            setOnLongClickListener {
                ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("", text.toString()))
                true
            }
        }

        /** Each column's widest cell on one line. The words never change, so this is asked once. */
        private val natural by lazy {
            MutableList(cols) { 0 }.also { w ->
                for (i in 0 until childCount) (getChildAt(i) as TextView).let {
                    w[i % cols] = maxOf(w[i % cols], ceil(Layout.getDesiredWidth(it.text, it.paint)).toInt() + 1 + it.paddingLeft + it.paddingRight)
                }
            }
        }

        fun fit(px: Int) { if (px != room) { room = px; forceLayout() } }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            widths = TableLogic.widths(natural, room, floor)
            heights.fill(0)
            for (i in 0 until childCount) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(widths[i % cols], MeasureSpec.EXACTLY), free)
                heights[i / cols] = maxOf(heights[i / cols], getChildAt(i).measuredHeight)
            }
            setMeasuredDimension(widths.sum(), heights.sum())
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var y = 0
            for (row in heights.indices) {
                var x = 0
                for (c in 0 until cols) {
                    val v = getChildAt(row * cols + c)
                    val left = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) width - x - widths[c] else x
                    v.layout(left, y, left + widths[c], y + v.measuredHeight)
                    x += widths[c]
                }
                y += heights[row]
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawRect(0f, 0f, width.toFloat(), heights[0].toFloat(), shade)
            var y = 0
            for (h in heights) {
                y += h
                if (y < height) canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), line)
            }
        }
    }
}
