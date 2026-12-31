package app.pmosinbox

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import kotlin.math.abs
import kotlin.math.ceil

/** Markdown with its tables drawn as tables (2.0.0). The words between them, and in each cell, are the caller's own text. */
object MdView {

    /** `make` draws a stretch of Markdown the way this screen does. With no table in `src` the answer is `make(src)` itself. */
    fun of(ctx: Context, pal: Palette, src: String, onLink: (String) -> Unit, make: (String) -> TextView): View {
        val pieces = TableLogic.split(src)
        if (pieces.none { it is TableLogic.Piece.Table }) return make(src)
        val copied = ArrayList<() -> String>()
        val aloud = ArrayList<() -> String>()
        return Ui.vbox(ctx).apply {
            pieces.forEachIndexed { n, p ->
                val rest = Rest({ aloud.drop(n + 1).joinToString("\n") { it() } }, { copied.joinToString("\n\n") { it() } })
                val view = when (p) {
                    is TableLogic.Piece.Text -> make(p.markdown).apply {
                        tag = rest
                        copied.add { text.toString() }
                        aloud.add { text.toString() }
                    }
                    is TableLogic.Piece.Table -> {
                        copied.add { TableLogic.copied(p) }
                        aloud.add { TableLogic.aloud(p) }
                        Scroller(ctx, Grid(ctx, pal, p, rest, onLink, make))
                    }
                }
                addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (n > 0) topMargin = Ui.dp(ctx, 10)
                })
            }
        }
    }

    /** On each piece of a message with a table: the words after it, so Read aloud goes on to the end, and the whole text. A
     *  message with a fold in it is more than one text, so the menus say "Copy this text". */
    class Rest(val after: () -> String, val whole: () -> String)

    fun copy(ctx: Context, text: String) {
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("", text)) ?: return
        // Android 13 and later show what was copied by themselves.
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
    }

    /** A cell he can hold. After a hold, lifting the finger opens no link under it. */
    @SuppressLint("AppCompatCustomView", "ViewConstructor", "ClickableViewAccessibility")
    private class Cell(ctx: Context) : TextView(ctx) {
        private var held = false
        override fun performLongClick(): Boolean { held = true; parent?.requestDisallowInterceptTouchEvent(true); return super.performLongClick() }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) held = false
            if (!held) return super.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_CANCEL) return super.onTouchEvent(event)   // the page took the drag
            if (event.actionMasked == MotionEvent.ACTION_UP) MotionEvent.obtain(event).let {
                it.action = MotionEvent.ACTION_CANCEL
                super.onTouchEvent(it)
                it.recycle()
            }
            return true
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
        /** This drag is the card's: the table can't go that way. */
        private var passed = false
        /** Where the table stood when the finger came down. One it has moved keeps the drag to the end. */
        private var from = 0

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

        /** A sideways drag on a wide table is the table's, not a card's swipe, while the table can still go that way. An up or down
         *  one goes to the page. */
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) passed = false
            if (canScrollHorizontally(1) || canScrollHorizontally(-1)) when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { held = false; from = scrollX; x0 = ev.x; y0 = ev.y; parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> if (!held && !passed && scrollX == from && MoveLogic.passes(ev.x - x0, ev.y - y0, slop, canScrollHorizontally(if (ev.x < x0) 1 else -1))) {
                    passed = true
                    MotionEvent.obtain(ev).let { it.action = MotionEvent.ACTION_CANCEL; super.dispatchTouchEvent(it); it.recycle() }
                    parent?.requestDisallowInterceptTouchEvent(false)
                } else if (!held && abs(ev.y - y0) > slop / 2f && abs(ev.y - y0) > abs(ev.x - x0))
                    parent?.requestDisallowInterceptTouchEvent(false)
            }
            return passed && ev.actionMasked != MotionEvent.ACTION_DOWN || super.dispatchTouchEvent(ev)
        }
    }

    @SuppressLint("ViewConstructor")
    private class Grid(ctx: Context, pal: Palette, private val table: TableLogic.Piece.Table, private val rest: Rest,
                       onLink: (String) -> Unit, make: (String) -> TextView) : ViewGroup(ctx) {
        private val cols = table.head.size
        private val line = Paint().apply { color = pal.line; strokeWidth = maxOf(1, Ui.dp(ctx, 1)).toFloat() }
        private val shade = Paint().apply { color = pal.code }
        private val heights = IntArray(table.rows.size + 1)
        private var widths = List(cols) { 0 }
        private var room = 0
        private val floor: Int
        private var menu: PopupMenu? = null
        /** This screen reads its text aloud (ReadAloud.attach), so its tables do too. */
        private val reads: Boolean

        init {
            setWillNotDraw(false)
            val padH = Ui.dp(ctx, 8)
            val padV = Ui.dp(ctx, 6)
            val look = make("")
            reads = look.customSelectionActionModeCallback != null
            val heads = table.head.map { TableLogic.words(it).text }
            (listOf(table.head) + table.rows).forEachIndexed { r, row ->
                row.forEachIndexed { c, cell ->
                    val words = Render.cell(cell, onLink, pal.accent, pal.code)
                    val link = !(words as? Spanned)?.getSpans(0, words.length, Render.Link::class.java).isNullOrEmpty()
                    addView(light(ctx, look).apply {
                        if (link) movementMethod = LinkMovementMethod.getInstance()
                        text = words
                        setOnLongClickListener { options(it as TextView, r); true }
                        ViewCompat.replaceAccessibilityAction(this, AccessibilityActionCompat.ACTION_LONG_CLICK, "Copy", null)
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
         *  on the emulator. */
        private fun light(ctx: Context, look: TextView): TextView = Cell(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, look.textSize)
            setTextColor(look.textColors)
            typeface = look.typeface
            setLineSpacing(look.lineSpacingExtra, look.lineSpacingMultiplier)
        }

        /** Holding a cell: copy it, copy the whole text it stands in, or read on from its row. */
        private fun options(cell: TextView, row: Int) {
            menu?.dismiss()
            menu = PopupMenu(context, cell).apply {
                if (cell.text.isNotBlank()) menu.add("Copy cell").setOnMenuItemClickListener { copy(context, cell.text.toString()); true }
                menu.add("Copy this text").setOnMenuItemClickListener { copy(context, rest.whole()); true }
                if (reads) menu.add("Read aloud").setOnMenuItemClickListener {
                    (context as? MainActivity)?.readAloud?.speak(TableLogic.aloud(table, maxOf(0, row - 1)) + "\n" + rest.after())
                    true
                }
                (context as? MainActivity)?.track(this)   // closed with the app's other menus when he leaves
                show()
            }
        }

        /** The menu goes when he leaves the app or the page. */
        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility != View.VISIBLE) { menu?.dismiss(); menu = null }
        }

        /** Each column's widest cell on one line, with a little room for a slanted last letter. The words never change, so
         *  this is asked once. */
        private val natural by lazy {
            MutableList(cols) { 0 }.also { w ->
                for (i in 0 until childCount) (getChildAt(i) as TextView).let {
                    w[i % cols] = maxOf(w[i % cols], ceil(Layout.getDesiredWidth(it.text, it.paint) + it.textSize / 10).toInt() + it.paddingLeft + it.paddingRight)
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
