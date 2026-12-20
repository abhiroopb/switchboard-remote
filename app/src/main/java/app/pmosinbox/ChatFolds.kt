package app.pmosinbox

/**
 * HTML in a CoS or worker chat turn (1.9.1, rt-420b8c5554fa; CoS steer for Abhi, Sun Dec 20 2026 ~9:05 AM MYT: he saw
 * raw "<details><summary>Details" text in the CoS chat). A `<details><summary>Title</summary>…</details>` block becomes
 * a fold, drawn collapsed with the same look as an Inbox card's Details (BriefCard.detailsFold). Any other HTML tag is
 * taken out, keeping its text: `<br>` is a line break, `<b>`/`<strong>` bold, `<i>`/`<em>` italic, `<code>` code.
 *
 * Only real HTML tag names count, so a placeholder such as `--path <path>` or `<task id>` stays as typed. Code fences
 * and `code spans` are left exactly as they are. A fold still open when the turn ends (a reply still streaming) runs
 * to the end. Pure Kotlin, unit-tested in ChatFoldsTest.
 */
object ChatFolds {

    sealed class Part {
        data class Text(val markdown: String) : Part()
        data class Fold(val title: String, val markdown: String) : Part()
    }

    const val DEFAULT_TITLE = "Details"

    private val TAGS = setOf("details", "summary", "br", "p", "div", "span", "b", "strong", "i", "em", "u", "s", "del",
        "ins", "mark", "code", "pre", "kbd", "samp", "sub", "sup", "small", "big", "a", "img", "hr", "ul", "ol", "li",
        "dl", "dt", "dd", "table", "thead", "tbody", "tfoot", "tr", "td", "th", "caption", "h1", "h2", "h3", "h4", "h5",
        "h6", "blockquote", "font", "center", "section", "article", "aside", "header", "footer", "nav", "figure",
        "figcaption", "abbr", "cite", "q", "time", "picture", "source", "video", "audio", "iframe", "input", "label",
        "button", "form", "select", "option", "textarea", "wbr", "tt", "strike")

    private val TAG = Regex("</?([A-Za-z][A-Za-z0-9]*)(?:\\s[^<>]*)?/?>")
    private val FENCE = Regex("(?ms)^[ \\t]*```.*?(?:^[ \\t]*```[^\\n]*$|\\z)")
    private val SPAN = Regex("`[^`\\n]+`")
    private const val MARK = '\u0000'
    private val HTML_HINT = Regex("<details[\\s>]|</[A-Za-z][A-Za-z0-9]*\\s*>|<br\\s*/?>", RegexOption.IGNORE_CASE)

    /** The turn's parts in order: plain Markdown and folds. A turn with no `<details>` is one Text part. */
    fun split(input: String): List<Part> {
        if ('<' !in input) return listOf(Part.Text(input))
        // The placeholder character can never come from the turn itself (security review: a crafted turn with it
        // could crash the chat view on every open).
        val text = input.replace(MARK.toString(), "")
        val kept = mutableListOf<String>()
        fun keep(m: MatchResult): String { kept.add(m.value); return "$MARK${kept.size - 1}$MARK" }
        val masked = SPAN.replace(FENCE.replace(text) { keep(it) }) { keep(it) }
        fun restore(s: String): String = Regex("$MARK(\\d+)$MARK").replace(s) { m ->
            m.groupValues[1].toIntOrNull()?.let { kept.getOrNull(it) } ?: ""
        }

        // Tags come out only when the turn really holds HTML: a fold, a closing tag or a line break. A turn with only
        // placeholders like `--option <option>` or "Reply <a> or <b>" stays exactly as typed (code review).
        if (!HTML_HINT.containsMatchIn(masked)) return listOf(Part.Text(text))

        val out = mutableListOf<Part>()
        var i = 0
        while (i < masked.length) {
            val open = Regex("<details(?:\\s[^<>]*)?>", RegexOption.IGNORE_CASE).find(masked, i)
            if (open == null) { addText(out, restore(clean(masked.substring(i)))); break }
            addText(out, restore(clean(masked.substring(i, open.range.first))))
            // The matching close, counting any <details> nested inside.
            var depth = 1
            var j = open.range.last + 1
            var end = masked.length
            var after = masked.length
            while (j < masked.length) {
                val next = Regex("</?details(?:\\s[^<>]*)?>", RegexOption.IGNORE_CASE).find(masked, j) ?: break
                depth += if (masked.startsWith("</", next.range.first)) -1 else 1
                j = next.range.last + 1
                if (depth == 0) { end = next.range.first; after = j; break }
            }
            if (depth != 0) {
                // Never closed (a reply still streaming, or quoted email HTML): shown as text, so nothing after it
                // folds away out of sight (security review).
                addText(out, restore(clean(masked.substring(open.range.first))))
                break
            }
            var inner = masked.substring(open.range.last + 1, end)
            var title = ""
            Regex("^\\s*<summary(?:\\s[^<>]*)?>(.*?)</summary>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(inner)?.let { m ->
                    title = squash(restore(strip(m.groupValues[1])))
                    inner = inner.substring(m.range.last + 1)
                }
            // A fold inside a fold is flattened: its title in bold, then its text.
            inner = Regex("<details(?:\\s[^<>]*)?>\\s*(?:<summary(?:\\s[^<>]*)?>(.*?)</summary>)?",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).replace(inner) { m ->
                val t = m.groupValues[1].trim()
                if (t.isEmpty()) "\n\n" else "\n\n**${strip(t).trim()}**\n\n"
            }
            out.add(Part.Fold(title.ifBlank { DEFAULT_TITLE }.replace("*", ""), restore(clean(inner)).trim()))
            i = after
        }
        return out.ifEmpty { listOf(Part.Text("")) }
    }

    /** The turn with every HTML tag taken out (no folds), for a copy, a notification or a spoken line. */
    fun plain(text: String): String = split(text).joinToString("\n\n") {
        when (it) { is Part.Text -> it.markdown; is Part.Fold -> "**${it.title}**\n\n${it.markdown}" }
    }.trim()

    private fun addText(out: MutableList<Part>, s: String) {
        if (s.isNotBlank()) out.add(Part.Text(s.trim('\n')))
    }

    private fun squash(s: String) = s.replace(Regex("\\s+"), " ").trim()

    /** HTML tags out of Markdown that is already masked (no fences or spans in it), blank lines tidied. */
    private fun clean(s: String): String = strip(s).replace(Regex("\n{3,}"), "\n\n")

    private fun strip(s: String): String = TAG.replace(s) { m ->
        val name = m.groupValues[1].lowercase()
        if (name !in TAGS) return@replace m.value
        val closing = m.value.startsWith("</")
        when (name) {
            "br", "wbr" -> if (name == "br") "\n" else ""
            "p", "div", "pre", "blockquote", "ul", "ol", "table", "tr", "section", "article", "header", "footer",
            "h1", "h2", "h3", "h4", "h5", "h6", "dl", "figure", "details", "summary", "hr" -> "\n\n"
            "li" -> if (closing) "" else "\n- "
            "b", "strong" -> "**"
            "i", "em" -> "*"
            "code", "kbd", "samp", "tt" -> "`"
            "td", "th" -> if (closing) " " else ""
            else -> ""
        }
    }
}
