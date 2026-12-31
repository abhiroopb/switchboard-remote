package app.pmosinbox

/**
 * Where the tables are in a Markdown text, and how wide their columns are (2.0.0, rt-7a982e06ed4a; Abhi, Tue Dec 22 2026:
 * "Can you make sure that switchboard brings in the formatting (eg tables)"). Pure logic: MdView draws it.
 */
object TableLogic {
    enum class Align { START, CENTER, END }

    sealed class Piece {
        data class Text(val markdown: String) : Piece()
        /** Cells hold the Markdown as written. Every row has as many cells as the widest one, so nothing is dropped. */
        data class Table(val head: List<String>, val rows: List<List<String>>, val align: List<Align>) : Piece() {
            val cells: Int get() = head.size * (rows.size + 1)
        }
    }

    /** Past this many cells in one text, a table keeps the plain one-line-per-row drawing: a view per cell is slow. */
    const val MAX_CELLS = 120

    private val DASHES = Regex("^:?-+:?$")

    /** The cells of one row. A pipe after a backslash is text. */
    fun cells(row: String): List<String> {
        val out = mutableListOf<String>()
        val cell = StringBuilder()
        val t = row.trim().removePrefix("|")
        var i = 0
        while (i < t.length) {
            when {
                t[i] == '\\' && i + 1 < t.length -> {
                    if (t[i + 1] != '|') cell.append(t[i])
                    cell.append(t[i + 1])
                    i++
                }
                t[i] == '|' -> { out.add(cell.toString().trim()); cell.clear() }
                else -> cell.append(t[i])
            }
            i++
        }
        if (cell.isNotBlank()) out.add(cell.toString().trim())   // a row may end without its last pipe
        return out
    }

    /** The columns' sides when `line` is the row of dashes under a heading row, else null. */
    private fun sides(line: String): List<Align>? {
        if ('|' !in line || '-' !in line) return null
        val c = cells(line)
        if (c.isEmpty() || c.any { !DASHES.matches(it) }) return null
        return c.map {
            when {
                it.length > 1 && it.startsWith(":") && it.endsWith(":") -> Align.CENTER
                it.endsWith(":") -> Align.END
                else -> Align.START
            }
        }
    }

    private fun List<String>.filled(n: Int) = this + List(n - size) { "" }

    /** The text in order, each table on its own. One Text piece, the source itself, when there is none. */
    fun split(source: String): List<Piece> {
        if ('|' !in source) return listOf(Piece.Text(source))
        val lines = source.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<Piece>()
        val text = mutableListOf<String>()
        fun flush() {
            val t = text.joinToString("\n").trim('\n')
            if (t.isNotBlank()) out.add(Piece.Text(t))
            text.clear()
        }
        var fenced = false
        var drawn = 0
        var i = 0
        while (i < lines.size) {
            val t = lines[i].trim()
            if (t.startsWith("```")) fenced = !fenced
            val align = if (!fenced && '|' in t && i + 1 < lines.size) sides(lines[i + 1].trim()) else null
            val head = if (align != null) cells(t) else emptyList()
            if (align == null || head.size != align.size) { text.add(lines[i]); i++; continue }
            val from = i
            i += 2
            val rows = mutableListOf<List<String>>()
            // A table may come without the pipes at its sides. Then a row is any line with one in it.
            while (i < lines.size && (if (t.startsWith("|")) lines[i].trim().startsWith("|") else '|' in lines[i])) { rows.add(cells(lines[i])); i++ }
            val n = maxOf(head.size, rows.maxOfOrNull { it.size } ?: 0)
            val table = Piece.Table(head.filled(n), rows.map { it.filled(n) }, align + List(n - align.size) { Align.START })
            if (drawn + table.cells > MAX_CELLS) { text.addAll(lines.subList(from, i)); continue }
            drawn += table.cells
            flush()
            out.add(table)
        }
        flush()
        return if (out.none { it is Piece.Table }) listOf(Piece.Text(source)) else out
    }

    /** A cell's words and marks. Never the block rules: at the start of a cell, ">", "-" and "#" are what he should read. */
    fun words(cell: String): Markdown.Inline = Markdown.inline(cell)

    /** A report this short shows whole, its table with it. A longer one starts folded. */
    fun short(source: String): Boolean = source.length <= 400 && source.lines().count { it.isNotBlank() } <= 7

    fun has(source: String): Boolean = split(source).any { it is Piece.Table }

    /**
     * Column widths. As wide as the words when that fits. Else the wide columns give way first and their words wrap, down
     * to `floor`. When even that is too wide, the table is wider than `room` and scrolls sideways by itself.
     */
    fun widths(natural: List<Int>, room: Int, floor: Int): List<Int> {
        if (natural.sum() <= room) return natural
        val least = natural.map { minOf(it, floor) }
        val spare = room - least.sum()
        if (spare < 0) return natural.map { minOf(it, maxOf(floor, room * 3 / 5)) }
        val want = natural.zip(least) { a, b -> (a - b).toLong() }
        val all = want.sum()
        return least.zip(want) { a, b -> a + (spare * b / all).toInt() }
    }

    /** A table as plain text to copy: a line for each row. */
    fun copied(t: Piece.Table): String = (listOf(t.head) + t.rows).joinToString("\n") { row -> row.joinToString(" | ") { words(it).text } }

    /** A table as Read aloud says it, from row `from` on: each value with its column. Empty cells are passed over. */
    fun aloud(t: Piece.Table, from: Int = 0): String {
        val heads = t.head.map { words(it).text }
        if (t.rows.isEmpty()) return heads.filter { it.isNotBlank() }.joinToString(", ")
        return t.rows.drop(from).map { row ->
            row.mapIndexed { c, cell -> words(cell).text.let { if (it.isBlank()) "" else spoken(heads[c], it) } }.filter { it.isNotEmpty() }
        }.filter { it.isNotEmpty() }.joinToString("\n") { it.joinToString(", ") + "." }
    }

    /** What TalkBack says for a cell: its column first. */
    fun spoken(head: String, cell: String): String = when {
        cell.isBlank() -> if (head.isBlank()) "Empty" else "$head: empty"
        head.isBlank() -> cell
        else -> "$head: $cell"
    }
}
