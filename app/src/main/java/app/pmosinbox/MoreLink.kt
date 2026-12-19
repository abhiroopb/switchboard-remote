package app.pmosinbox

/**
 * The More and Less link under an option whose sentence is cut (1.8.3, rt-d34c2a7ea62e; Abhi, Wed Dec 16 2026
 * 10:26 AM SGT, on an Inbox decision card: "Why is the formatting broken? The more is oddly indented").
 *
 * Up to 1.8.2 it was a Material text button: 16 dp padding each side, a 64 dp minimum width with the label centered,
 * and 6 dp insets inside a 48 dp minimum height. So "More" sat about 70 px in from the option text, on a band of its
 * own with blank space above and below. Now it is a plain link that starts at the option text's left edge, one text
 * line high, 2 dp under the text like the next line of it. Its 48 dp touch area comes from a touch delegate on the
 * option row, so a near miss of More opens the text instead of sending the option.
 *
 * It shows only when the text is really cut: the old length guess put a More that did nothing under a long
 * sentence that fit, and none under a short one that wrapped past the shown lines on a narrow screen.
 *
 * Pure logic, so it is unit-tested without Android.
 */
object MoreLink {
    /** Gap between the option text and the link, in dp: about one line's own leading at 14 sp and 1.15 spacing. */
    const val GAP_DP = 2

    /** Lines of option text shown before More: 2 on a list card, 4 on the open card. */
    fun lines(compact: Boolean): Int = if (compact) 2 else 4

    /** The guess before the text is laid out, so the first frame rarely jumps. The real check is [cut]. */
    fun likelyCut(text: String, compact: Boolean): Boolean =
        text.length > (if (compact) 110 else 260) || text.count { it == '\n' } >= lines(compact)

    /** After layout: the text needs more lines than are shown. `fullLines` is its line count with no limit. */
    fun cut(fullLines: Int, shownLines: Int): Boolean = fullLines > shownLines

    /** The link's words: More while the text is cut, Less once it is open. */
    fun label(open: Boolean): String = if (open) "Less" else "More"

    /** What TalkBack says for the link. */
    fun spoken(open: Boolean): String = if (open) "Less: show the option's first lines" else "More: show the whole option"

    /**
     * The touch area for a link at (left, top, right, bottom) inside its row, in the row's pixels: at least `touch`
     * tall, centered on the link and moved up or down to stay inside the row, and at least `touch` wide from the
     * link's left edge, kept inside the row. Returns [left, top, right, bottom].
     */
    fun touchArea(left: Int, top: Int, right: Int, bottom: Int, touch: Int, rowWidth: Int, rowHeight: Int): IntArray {
        val h = maxOf(bottom - top, touch)
        var t = top - (h - (bottom - top)) / 2
        var b = t + h
        if (b > rowHeight) { t -= b - rowHeight; b = rowHeight }
        if (t < 0) { b = minOf(rowHeight, b - t); t = 0 }
        val r = minOf(rowWidth, maxOf(right, left + touch))
        return intArrayOf(left, t, r, b)
    }
}
