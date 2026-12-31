package app.pmosinbox

/**
 * A small Markdown parser for CoS chat turns and worker reports. Pure Kotlin, so it is unit-tested on the JVM; the
 * Android rendering (spans) is in MarkdownView. Text is never interpreted as HTML.
 *
 * Blocks: headings, paragraphs, bullet and numbered lists (nested by indent), code fences, block quotes, tables
 * (shown as rows of cells), and rules. Inline: **bold**, *italic* / _italic_, `code`, [label](url), and bare
 * https://, http://obsidian.localhost/…, obsidian:// and file:// links.
 *
 * File references (1.5.4, the owner, Dec 10 2026: "Can you add a way to open files and notes within switchboard
 * directly"): a vault path (workstreams/x/2026-12-10-note.md), a dated file name a report writes
 * (2026-12-10-note.md), a Windows path (C:\Users\…\shot.png) or a file:/// link, in plain text or alone in a code
 * span, is a link too. The laptop decides whether the phone may open it (/api/resolve).
 */
object Markdown {

    enum class Style { BOLD, ITALIC, CODE, LINK }

    data class Span(val start: Int, val end: Int, val style: Style, val url: String = "")

    data class Inline(val text: String, val spans: List<Span>)

    sealed class Block {
        data class Heading(val level: Int, val inline: Inline) : Block()
        data class Paragraph(val inline: Inline) : Block()
        data class Item(val depth: Int, val marker: String, val inline: Inline) : Block()
        data class Code(val text: String) : Block()
        data class Quote(val inline: Inline) : Block()
        data class Table(val rows: List<List<Inline>>) : Block()
        object Rule : Block()
    }

    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val ITEM = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
    private val TABLE_SEP = Regex("^\\|?\\s*:?-{3,}.*$")
    private val RULE = Regex("^(?:-{3,}|\\*{3,}|_{3,})$")

    private val STEP = Regex("(?<![^\\s])(\\d{1,2})[.)]\\s+(?=[\\p{Lu}`*\"\\[])")

    /** "1. Open Settings 2. Tap Lock" on one line, as a list: each step on its own (Abhi, Wed Dec 30 2026, of a card with its steps
     *  run together: "the formatting for this card is really messy and broken"). Only a run that counts 1, 2 and so on. */
    fun steps(line: String): List<String> {
        if ('|' in line) return listOf(line)
        val cuts = ArrayList<Int>()
        for (m in STEP.findAll(line)) if (m.groupValues[1] == "${cuts.size + 1}" && line.substring(0, m.range.first).count { it == '`' } % 2 == 0) cuts.add(m.range.first)
        if (cuts.size < 2) return listOf(line)
        return (listOf(line.substring(0, cuts[0])) + cuts.mapIndexed { n, at -> line.substring(at, cuts.getOrElse(n + 1) { line.length }) }).map { it.trimEnd() }.filter { it.isNotBlank() }
    }

    fun parse(source: String): List<Block> {
        var fenced = false
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n').flatMap { if (it.trim().startsWith("```")) fenced = !fenced; if (fenced) listOf(it) else steps(it) }
        var item = ""      // the last list item as written, while the lines under it can still belong to it
        val out = mutableListOf<Block>()
        val para = mutableListOf<String>()
        fun flush() {
            if (para.isNotEmpty()) {
                out.add(Block.Paragraph(inline(para.joinToString("\n"))))
                para.clear()
            }
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val t = line.trim()
            // An item that goes on under itself is one item, not a loose line after it.
            if (item.isNotEmpty() && t.isNotEmpty() && line.startsWith("  ") && !ITEM.matches(line) && !t.startsWith("```") && !t.startsWith("|") && !t.startsWith(">")) {
                item += " $t"
                out[out.size - 1] = (out.last() as Block.Item).copy(inline = inline(item))
                i++
                continue
            }
            item = ""
            when {
                t.startsWith("```") -> {
                    flush()
                    val code = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) { code.add(lines[i]); i++ }
                    out.add(Block.Code(code.joinToString("\n")))
                }
                t.isEmpty() -> flush()
                HEADING.matches(t) -> {
                    flush()
                    val m = HEADING.find(t)!!
                    out.add(Block.Heading(m.groupValues[1].length, inline(m.groupValues[2])))
                }
                RULE.matches(t) -> { flush(); out.add(Block.Rule) }
                (t.startsWith("|") || '|' in t && '|' in lines.getOrElse(i + 1) { "" }) && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1].trim()) -> {
                    flush()
                    val rows = mutableListOf(cells(t))
                    i += 2
                    while (i < lines.size && (if (t.startsWith("|")) lines[i].trim().startsWith("|") else '|' in lines[i])) { rows.add(cells(lines[i].trim())); i++ }
                    out.add(Block.Table(rows))
                    continue
                }
                ITEM.matches(line) -> {
                    flush()
                    val m = ITEM.find(line)!!
                    val depth = (m.groupValues[1].replace("\t", "    ").length / 2).coerceAtMost(4)
                    val raw = m.groupValues[2]
                    val marker = if (raw[0].isDigit()) raw.trimEnd('.', ')') + "." else "•"
                    item = m.groupValues[3]
                    out.add(Block.Item(depth, marker, inline(item)))
                }
                t.startsWith(">") -> {
                    flush()
                    val quoted = mutableListOf<String>()
                    while (i < lines.size && lines[i].trim().startsWith(">")) {
                        quoted.add(lines[i].trim().removePrefix(">").trim()); i++
                    }
                    out.add(Block.Quote(inline(quoted.joinToString("\n"))))
                    continue
                }
                else -> para.add(t)
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(row: String): List<Inline> =
        row.trim().trim('|').split('|').map { inline(it.trim()) }

    private val BARE_LINK = Regex("(?:https?|obsidian|file)://[^\\s<>()\"'`]+")

    private const val FILE_EXT = "(?:md|png|jpe?g|gif|webp|html?|pdf)"
    /** A vault path, a Windows path or a dated file name, ending in a file type the viewer opens. */
    // Each run is capped at 300 characters, so a long unbroken run of text costs linear time, not quadratic.
    val FILE_REF = Regex(
        "(?:(?:workstreams|outputs|projects|knowledge|notes|people|templates|docs|system|\\.amp/in)/[^\\s<>()\"'`|\\[\\]*]{1,300}?" +
            "|[A-Za-z]:[\\\\/][^\\s<>()\"'`|*?]{1,300}?" +
            "|\\d{4}-\\d{2}-\\d{2}-[\\w.-]{1,200}?)\\." + FILE_EXT + "(?![\\w/\\\\])"
    )

    /** True when the whole text is one file reference or file-ish link (a code span the app makes tappable). */
    fun isFileRef(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > 600) return false
        if (FILE_REF.matches(t)) return true
        val lower = t.lowercase()
        return (lower.startsWith("file://") || lower.startsWith("obsidian://") ||
            lower.startsWith("http://obsidian.localhost") || lower.startsWith("http://127.0.0.1")) && !t.any { it.isWhitespace() }
    }

    /** A file reference may start here: not in the middle of a word, a path or a URL. */
    private fun refBoundary(src: String, i: Int): Boolean {
        if (i == 0) return true
        val p = src[i - 1]
        return !(p.isLetterOrDigit() || p == '/' || p == '\\' || p == '-' || p == '.' || p == '_' || p == ':' || p == '=' || p == '%')
    }

    /** Inline markup to plain text plus style spans. Unclosed markers stay as written. */
    /** The characters a backslash keeps as text (nudge_tab.MD_SPECIAL). */
    const val ESCAPABLE = "\\`*_<>#|~"

    fun inline(src: String): Inline {
        val sb = StringBuilder()
        val spans = mutableListOf<Span>()
        var i = 0
        fun closing(marker: String, from: Int): Int {
            val j = src.indexOf(marker, from)
            return if (j > from) j else -1
        }
        while (i < src.length) {
            val c = src[i]
            // A backslash before a Markdown character keeps that character as text (1.9.1, rt-56f1e0e8b09b): the
            // laptop escapes email text this way (nudge_tab.md_safe), so a sender's *, _ or # never styles his card
            // and no backslash shows. Only these characters, so Windows paths keep their backslashes.
            if (c == '\\' && i + 1 < src.length && src[i + 1] in ESCAPABLE) {
                sb.append(src[i + 1]); i += 2; continue
            }
            if (c == '`') {
                val j = closing("`", i + 1)
                if (j > 0) {
                    val s = sb.length; sb.append(src, i + 1, j); spans.add(Span(s, sb.length, Style.CODE))
                    val code = src.substring(i + 1, j)
                    if (isFileRef(code)) spans.add(Span(s, sb.length, Style.LINK, code.trim()))
                    i = j + 1; continue
                }
            }
            if (src.startsWith("**", i)) {
                val j = closing("**", i + 2)
                if (j > 0) {
                    val inner = inline(src.substring(i + 2, j))
                    val s = sb.length; sb.append(inner.text)
                    inner.spans.forEach { spans.add(it.copy(start = it.start + s, end = it.end + s)) }
                    spans.add(Span(s, sb.length, Style.BOLD)); i = j + 2; continue
                }
            }
            if ((c == '*' || c == '_') && i + 1 < src.length && !src[i + 1].isWhitespace() &&
                (i == 0 || !src[i - 1].isLetterOrDigit())) {
                val j = src.indexOf(c, i + 1)
                if (j > i + 1 && !src[j - 1].isWhitespace() && (j + 1 >= src.length || !src[j + 1].isLetterOrDigit())) {
                    val inner = inline(src.substring(i + 1, j))
                    val s = sb.length; sb.append(inner.text)
                    inner.spans.forEach { spans.add(it.copy(start = it.start + s, end = it.end + s)) }
                    spans.add(Span(s, sb.length, Style.ITALIC)); i = j + 1; continue
                }
            }
            if (c == '[') {
                val close = src.indexOf("](", i + 1)
                val end = if (close > 0) src.indexOf(')', close + 2) else -1
                if (close > 0 && end > 0 && !src.substring(i + 1, close).contains('\n')) {
                    val label = src.substring(i + 1, close)
                    val url = src.substring(close + 2, end).trim().substringBefore(' ')
                    val s = sb.length; sb.append(label); spans.add(Span(s, sb.length, Style.LINK, url)); i = end + 1; continue
                }
            }
            if (c == 'h' || c == 'o' || c == 'f') {
                // A match anchored at i only: find() would scan the rest of the text at every 'h' or 'o'.
                val m = BARE_LINK.toPattern().matcher(src).region(i, src.length)
                if (m.lookingAt()) {
                    val url = m.group().trimEnd('.', ',', ';', ':', '!', '?')
                    val s = sb.length; sb.append(url); spans.add(Span(s, sb.length, Style.LINK, url)); i += url.length; continue
                }
            }
            if ((c.isLetterOrDigit() || c == '.') && refBoundary(src, i)) {
                val m = FILE_REF.toPattern().matcher(src).region(i, src.length)
                if (m.lookingAt()) {
                    val ref = m.group()
                    val s = sb.length; sb.append(ref); spans.add(Span(s, sb.length, Style.LINK, ref)); i += ref.length; continue
                }
            }
            sb.append(c)
            i++
        }
        return Inline(sb.toString(), spans)
    }
}
