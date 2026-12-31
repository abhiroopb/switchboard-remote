package app.pmosinbox

import android.content.Context
import android.text.method.LinkMovementMethod
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import org.json.JSONObject

/**
 * One card shape for every summary Switchboard shows: Inbox cards and Nudges (Switchboard 1.9.x; rt-56f1e0e8b09b with
 * the card-brief worker rt-420b8c5554fa, one renderer for both).
 *
 * Abhi, Sun Dec 20 2026 ~8:45 AM MYT, on the Inbox cards: "subheading that summarizes what's going on in a few
 * sentences; clear sections and bullet points of what happened, what's the next step, and options; details are in a
 * more expandable section [...] The key is I need to be able to quickly understand what you did and what the options
 * will do." And on Nudges the same morning: "I can't read enough of the emails in the little summary you have."
 *
 * In order, each part only when it has text:
 *   title      a plain question or headline
 *   summary    two or three sentences, the subheading
 *   happened   "What happened", up to four one-line bullets
 *   next       "Next step", one line
 *   verbatim   text he approves word for word (a draft, a command): quoted, never folded or rewritten
 *   options    "Options", rows the caller builds (Inbox: its option rows with Recommended and send on tap; Nudges:
 *              its own), each saying in one line what happens if he taps it
 *   details    a collapsed "Details" fold (Markdown), plus anything the caller adds inside it (Nudges: the whole email)
 *
 * The look follows the CoS message Abhi called "perfectly formatted" (Sun Dec 20 2026 ~9:17 AM MYT: "Inbox and nudges
 * and everything else should look similar to this"): a bold headline, one or two plain sentences under it, bold section
 * headings in plain words, and bullets that open with a bold one-to-three-word lead and a colon (the laptop writes
 * "**Lead:** text", drawn as Markdown here), with details last and folded.
 *
 * The laptop enforces the caps (system/scripts/card_brief.py: title 160, summary 300, bullet 160, four bullets, next
 * 200, outcome 140), and every field arrives phone-masked. This file has no Nudges or Inbox code, so both tabs share
 * the same bytes. The pure part (`parse`, `has`) is unit tested in BriefCardTest.
 */
object BriefCard {

    data class Brief(
        val title: String = "",
        val summary: String = "",
        val happened: List<String> = emptyList(),
        val next: String = "",
        val verbatim: String = "",
        val details: String = "",
        val shaped: Boolean = false,
    ) {
        /** True when there is anything above the fold to draw. */
        val hasTop: Boolean get() = summary.isNotBlank() || happened.isNotEmpty() || next.isNotBlank() || verbatim.isNotBlank()
    }

    /** At most this many "What happened" bullets are drawn, whatever arrives (the laptop sends at most four). */
    const val HAPPENED_SHOWN = 4

    /** Section headings (and the Details fold) sit a clear step above the 16sp body (designer review, 1.9.1). */
    const val HEADING_SP = 18f

    /** What TalkBack names the fold: the label alone. "Expanded" or "Collapsed" comes from the state description. */
    fun foldSpoken(title: String, open: Boolean): String = if (open) "Hide ${title.lowercase()}" else title

    /** A brief from the laptop's JSON, or null when the object is missing or has nothing in it. */
    fun parse(o: JSONObject?): Brief? {
        if (o == null) return null
        val arr = o.optJSONArray("happened")
        val happened = (0 until (arr?.length() ?: 0)).map { i -> arr!!.optString(i) }
        return of(o.optString("title"), o.optString("summary"), happened, o.optString("next"), o.optString("verbatim"),
            o.optString("details"), o.optBoolean("shaped"))
    }

    /** The fields tidied (blank bullets dropped, at most HAPPENED_SHOWN), or null when nothing is left. Pure. */
    fun of(title: String, summary: String, happened: List<String>, next: String, verbatim: String, details: String,
           shaped: Boolean = false): Brief? {
        val b = Brief(title.trim(), summary.trim(), happened.map { it.trim() }.filter { it.isNotEmpty() }.take(HAPPENED_SHOWN),
            next.trim(), verbatim.trimEnd(), details.trim(), shaped)
        return if (b.title.isBlank() && !b.hasTop && b.details.isBlank()) null else b
    }

    /** What TalkBack reads for the part above the fold, as one line. */
    fun spoken(b: Brief): String = listOfNotNull(
        b.title.takeIf { it.isNotBlank() },
        b.summary.takeIf { it.isNotBlank() },
        if (b.happened.isNotEmpty()) "What happened: " + b.happened.joinToString("; ") else null,
        b.next.takeIf { it.isNotBlank() }?.let { "Next step: $it" },
    ).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ") { if (it.last() in ".?!") it else "$it." }

    /**
     * The card body. `options` are drawn by `optionRow`, under an "Options" heading, between the verbatim text and
     * Details. `foldKey` names this card's Details fold in `openFolds`, so the fold stays open across a redraw.
     * `detailsExtra` goes inside the fold, under the Markdown, and `onDetails` hears each open and close.
     */
    fun <T> build(
        ctx: Context,
        pal: Palette,
        brief: Brief,
        scale: Float,
        onLink: (String) -> Unit,
        options: List<T> = emptyList(),
        optionRow: (T) -> View = { View(ctx) },
        optionsTitle: String = "Options",
        showTitle: Boolean = true,
        foldKey: String = "",
        openFolds: MutableSet<String> = HashSet(),
        detailsExtra: View? = null,
        onDetails: ((Boolean) -> Unit)? = null,
        detailsHint: String = "",
    ): LinearLayout {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        if (showTitle && brief.title.isNotBlank()) box.addView(Ui.text(ctx, brief.title, 20f * scale, pal.ink, bold = true).apply {
            isAccessibilityHeading = true
            setLineSpacing(0f, 1.1f)
        })
        if (brief.summary.isNotBlank()) box.addView(MdView.of(ctx, pal, brief.summary, onLink) {
            Ui.text(ctx, md(ctx, pal, it, onLink), 16f * scale, pal.ink).apply {
                setLineSpacing(0f, 1.2f)
                linksOn()
            }
        }.apply { setPadding(0, Ui.dp(ctx, if (showTitle && brief.title.isNotBlank()) 8 else 0), 0, 0) })
        if (brief.happened.isNotEmpty()) {
            box.addView(section(ctx, pal, "What happened", scale))
            for (line in brief.happened) box.addView(bullet(ctx, pal, line, scale, onLink))
        }
        if (brief.next.isNotBlank()) {
            box.addView(section(ctx, pal, "Next step", scale))
            box.addView(bullet(ctx, pal, brief.next, scale, onLink))      // several steps draw as a list of their own
        }
        if (brief.verbatim.isNotBlank()) box.addView(Ui.text(ctx, brief.verbatim, 14f * scale, pal.ink).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            background = pal.rounded(pal.code, Ui.dpf(ctx, 8f))
            setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 10))
            setTextIsSelectable(true)
            contentDescription = "Word for word: ${brief.verbatim}"
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(ctx, 10)
        })
        if (options.isNotEmpty()) {
            box.addView(section(ctx, pal, optionsTitle, scale))
            for (o in options) box.addView(optionRow(o))
        }
        if (brief.details.isNotBlank() || detailsExtra != null) {
            box.addView(detailsFold(ctx, pal, "Details", brief.details, scale, onLink, foldKey, openFolds, detailsExtra, onDetails, detailsHint))
        }
        return box
    }

    /**
     * The collapsed Details fold: a bold heading like the other sections, with a chevron, a touch-high row, and Expanded
     * or Collapsed for TalkBack. The body is Markdown, plus `extra` under it. Also used for a CoS chat
     * `<details>` block.
     */
    fun detailsFold(
        ctx: Context,
        pal: Palette,
        title: String,
        markdown: String,
        scale: Float,
        onLink: (String) -> Unit,
        key: String,
        openFolds: MutableSet<String>,
        extra: View? = null,
        onToggle: ((Boolean) -> Unit)? = null,
        hint: String = "",
    ): View {
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        var built = markdown.isBlank()
        fun build() {   // when it first opens: a long table is one view per cell
            if (built) return
            built = true
            body.addView(MdView.of(ctx, pal, markdown, onLink) {
                Ui.text(ctx, md(ctx, pal, it, onLink), 15f * scale, pal.muted).apply {
                    setLineSpacing(0f, 1.2f)
                    linksOn()
                }
            }.apply { setPadding(0, Ui.dp(ctx, 8), 0, 0) }, 0)
        }
        if (extra != null) {
            (extra.parent as? ViewGroup)?.removeView(extra)
            body.addView(extra)
        }
        // A thin rule above the fold, so it reads as a control and not an empty heading (designer review, 1.9.1).
        col.addView(View(ctx).apply { setBackgroundColor(pal.line) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(ctx, 1))).apply { topMargin = Ui.dp(ctx, 16) })
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = Ui.touch(ctx)
            setPadding(0, Ui.dp(ctx, 4), 0, 0)
            isClickable = true
            isFocusable = true
            val ta = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            foreground = ta.getDrawable(0)
            ta.recycle()
        }
        val label = Ui.text(ctx, "", HEADING_SP * scale, pal.ink, bold = true).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val note = Ui.text(ctx, hint.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "", 15f * scale, pal.muted, maxLines = 1).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val chevron = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_expand_more)
            imageTintList = Ui.tint(pal.ink)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        head.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        head.addView(note, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chevron, LinearLayout.LayoutParams(Ui.dp(ctx, 24), Ui.dp(ctx, 24)))
        // TalkBack says the name once, "button", then Expanded or Collapsed from the state description.
        ViewCompat.setAccessibilityDelegate(head, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        })
        fun draw() {
            val open = key in openFolds
            if (open) build()
            label.text = if (open) "Hide ${title.lowercase()}" else title
            note.visibility = if (open) View.GONE else View.VISIBLE
            chevron.rotation = if (open) 180f else 0f
            body.visibility = if (open) View.VISIBLE else View.GONE
            head.contentDescription = foldSpoken(title, open)
            ViewCompat.setStateDescription(head, if (open) "Expanded" else "Collapsed")
        }
        head.setOnClickListener {
            if (!openFolds.add(key)) openFolds.remove(key)
            draw()
            onToggle?.invoke(key in openFolds)
        }
        draw()
        col.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(body)
        return col
    }

    private fun md(ctx: Context, pal: Palette, src: String, onLink: (String) -> Unit): CharSequence =
        Render.markdown(src, onLink, pal.accent, pal.code, ctx.resources.displayMetrics.density)

    private fun TextView.linksOn() {
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
    }

    /** A section heading as in the CoS message: bold, in the text colour, a step above the body. */
    private fun section(ctx: Context, pal: Palette, text: String, scale: Float) =
        Ui.text(ctx, text, HEADING_SP * scale, pal.ink, bold = true).apply {
            setPadding(0, Ui.dp(ctx, 20), 0, Ui.dp(ctx, 4))
            isAccessibilityHeading = true
        }

    /** Text that is more than one line of words (steps, a list, a table) has marks of its own, so it gets no bullet over them. Pure. */
    fun blocks(text: String): Boolean = TableLogic.has(text) || Markdown.parse(text).size > 1

    private fun bullet(ctx: Context, pal: Palette, text: String, scale: Float, onLink: (String) -> Unit): View {
        if (blocks(text)) return MdView.of(ctx, pal, text, onLink) {
            Ui.text(ctx, md(ctx, pal, it, onLink), 16f * scale, pal.ink).apply { setLineSpacing(0f, 1.2f); linksOn() }
        }.apply { setPadding(0, Ui.dp(ctx, 4), 0, 0) }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, Ui.dp(ctx, 4), 0, 0) }
        row.addView(Ui.text(ctx, "•", 16f * scale, pal.muted).apply {
            typeface = android.graphics.Typeface.DEFAULT
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(Ui.dp(ctx, 16), ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(Ui.text(ctx, md(ctx, pal, text, onLink), 16f * scale, pal.ink).apply {
            setLineSpacing(0f, 1.2f)
            linksOn()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return row
    }
}
