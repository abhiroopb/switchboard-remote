package app.pmosinbox

import android.graphics.Paint
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.LeadingMarginSpan
import android.text.style.QuoteSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.view.View

/** Markdown blocks (Markdown.kt) as styled text for a TextView. Links call `onLink`; nothing opens by itself. */
object Render {

    class Link(val url: String, private val onLink: (String) -> Unit, private val color: Int) : ClickableSpan() {
        override fun onClick(widget: View) = onLink(url)
        override fun updateDrawState(ds: TextPaint) {
            ds.color = color
            ds.isUnderlineText = true
        }
    }

    /** A list's bullet or number, as wide as the indent of its wrapped lines, so every line starts at one edge. The bullet
     *  is the system font's round one. */
    private class Marker(private val width: Int, private val mark: String) : android.text.style.ReplacementSpan() {
        private fun Paint.own(): Paint = if (mark == "•") Paint(this).apply { typeface = Typeface.SANS_SERIF } else this
        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
            if (fm != null) paint.getFontMetricsInt(fm)
            return maxOf(width, kotlin.math.ceil(paint.own().measureText("$mark ")).toInt())
        }
        override fun draw(canvas: android.graphics.Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) =
            canvas.drawText(mark, x, y.toFloat(), paint.own())
    }

    /** One table cell: bold, code and links, and no block marks, so "> 90%", "- 5" and "# 1" keep their first character. */
    fun cell(src: String, onLink: (String) -> Unit, linkColor: Int, codeBg: Int): CharSequence =
        SpannableStringBuilder().also { inline(it, TableLogic.words(src), onLink, linkColor, codeBg) }

    fun markdown(src: String, onLink: (String) -> Unit, linkColor: Int, codeBg: Int, dp: Float): CharSequence {
        val out = SpannableStringBuilder()
        val blocks = Markdown.parse(src)
        blocks.forEachIndexed { n, block ->
            if (n > 0) {
                val gap = !(block is Markdown.Block.Item && blocks[n - 1] is Markdown.Block.Item)
                out.append(if (gap) "\n\n" else "\n")
                // Half a line between paragraphs. A copy still has the whole empty line.
                if (gap) out.setSpan(RelativeSizeSpan(0.5f), out.length - 1, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val start = out.length
            when (block) {
                is Markdown.Block.Heading -> {
                    inline(out, block.inline, onLink, linkColor, codeBg)
                    out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val size = when (block.level) { 1 -> 1.3f; 2 -> 1.2f; 3 -> 1.1f; else -> 1.0f }
                    out.setSpan(RelativeSizeSpan(size), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is Markdown.Block.Paragraph -> inline(out, block.inline, onLink, linkColor, codeBg)
                is Markdown.Block.Item -> {
                    out.append(block.marker).append(" ")
                    inline(out, block.inline, onLink, linkColor, codeBg)
                    val indent = ((block.depth * 16 + 4) * dp).toInt()
                    val hang = ((if (block.marker.length > 1) 22 else 16) * dp).toInt()
                    out.setSpan(Marker(hang, block.marker), start, start + block.marker.length + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(LeadingMarginSpan.Standard(indent, indent + hang), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is Markdown.Block.Code -> {
                    out.append(block.text)
                    out.setSpan(TypefaceSpan("monospace"), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(codeBg), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(RelativeSizeSpan(0.9f), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is Markdown.Block.Quote -> {
                    inline(out, block.inline, onLink, linkColor, codeBg)
                    out.setSpan(QuoteSpan(linkColor), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is Markdown.Block.Table -> {
                    block.rows.forEachIndexed { r, row ->
                        if (r > 0) out.append("\n")
                        val rowStart = out.length
                        row.forEachIndexed { c, cell ->
                            if (c > 0) out.append("  ·  ")
                            inline(out, cell, onLink, linkColor, codeBg)
                        }
                        if (r == 0) out.setSpan(StyleSpan(Typeface.BOLD), rowStart, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                Markdown.Block.Rule -> out.append("———")
            }
        }
        return out
    }

    private fun inline(out: SpannableStringBuilder, inl: Markdown.Inline, onLink: (String) -> Unit, linkColor: Int, codeBg: Int) {
        val base = out.length
        out.append(inl.text)
        for (s in inl.spans) {
            val a = base + s.start
            val b = base + s.end
            if (a >= b) continue
            when (s.style) {
                Markdown.Style.BOLD -> out.setSpan(StyleSpan(Typeface.BOLD), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                Markdown.Style.ITALIC -> out.setSpan(StyleSpan(Typeface.ITALIC), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                // A file's name is a link in the page's own type. Code stays code.
                Markdown.Style.CODE -> if (inl.spans.none { it.style == Markdown.Style.LINK && it.start == s.start && it.end == s.end }) {
                    out.setSpan(TypefaceSpan("monospace"), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    out.setSpan(BackgroundColorSpan(codeBg), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                Markdown.Style.LINK -> out.setSpan(Link(s.url, onLink, linkColor), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
}
