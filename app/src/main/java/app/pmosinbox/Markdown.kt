package app.pmosinbox

/**
 * A small Markdown parser for CoS chat turns and worker reports. Pure Kotlin, so it is unit-tested on the JVM; the
 * Android rendering (spans) is in MarkdownView. Text is never interpreted as HTML.
 *
 * Blocks: headings, paragraphs, bullet and numbered lists (nested by indent), code fences, block quotes, tables
 * (shown as rows of cells), and rules. Inline: **bold**, *italic* / _italic_, `code`, [label](url), and bare
 * https://, http://obsidian.localhost/… and obsidian:// links.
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

    fun parse(source: String): List<Block> {
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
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
                t.startsWith("|") && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1].trim()) -> {
                    flush()
                    val rows = mutableListOf(cells(t))
                    i += 2
                    while (i < lines.size && lines[i].trim().startsWith("|")) { rows.add(cells(lines[i].trim())); i++ }
                    out.add(Block.Table(rows))
                    continue
                }
                ITEM.matches(line) -> {
                    flush()
                    val m = ITEM.find(line)!!
                    val depth = (m.groupValues[1].replace("\t", "    ").length / 2).coerceAtMost(4)
                    val raw = m.groupValues[2]
                    val marker = if (raw[0].isDigit()) raw.trimEnd('.', ')') + "." else "•"
                    out.add(Block.Item(depth, marker, inline(m.groupValues[3])))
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

    private val BARE_LINK = Regex("(?:https?|obsidian)://[^\\s<>()\"'`]+")

    /** Inline markup to plain text plus style spans. Unclosed markers stay as written. */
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
            if (c == '`') {
                val j = closing("`", i + 1)
                if (j > 0) {
                    val s = sb.length; sb.append(src, i + 1, j); spans.add(Span(s, sb.length, Style.CODE)); i = j + 1; continue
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
            if (c == 'h' || c == 'o') {
                // A match anchored at i only: find() would scan the rest of the text at every 'h' or 'o'.
                val m = BARE_LINK.toPattern().matcher(src).region(i, src.length)
                if (m.lookingAt()) {
                    val url = m.group().trimEnd('.', ',', ';', ':', '!', '?')
                    val s = sb.length; sb.append(url); spans.add(Span(s, sb.length, Style.LINK, url)); i += url.length; continue
                }
            }
            sb.append(c)
            i++
        }
        return Inline(sb.toString(), spans)
    }
}
