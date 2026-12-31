package app.pmosinbox

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How the Later and Handled pages are grouped, and what the bottom bar holds (Switchboard 2.0.0, rt-7a982e06ed4a). Pure
 * logic, unit-tested. The laptop's order is kept inside each group.
 */
object ListGroups {
    const val NO_DATE = "No date"
    const val EARLIER = "Earlier"

    /** Later, by the month something is due: this month first, and what has no date last. A date already past belongs to
     *  this month, where it is seen first. */
    fun <T> months(items: List<T>, now: Long, zone: ZoneId, due: (T) -> Long): List<Pair<String, List<T>>> {
        val here = YearMonth.from(day(now, zone))
        return items.groupBy { i -> due(i).takeIf { it > 0 }?.let { maxOf(here, YearMonth.from(day(it, zone))) } }
            .entries.sortedWith(compareBy(nullsLast()) { it.key })
            .map { (m, rows) -> (m?.format(if (m.year == here.year) MONTH else MONTH_YEAR) ?: NO_DATE) to rows }
    }

    /** Handled, by the day it closed, in the order given (newest first). */
    fun <T> days(items: List<T>, now: Long, zone: ZoneId, at: (T) -> Long): List<Pair<String, List<T>>> {
        val today = day(now, zone)
        return items.groupBy { i -> at(i).takeIf { it > 0 }?.let { dayName(day(it, zone), today) } ?: EARLIER }.toList()
    }

    /** One group on the page. `named` is one the laptop named, which opens and closes. */
    data class Part<T>(val name: String, val rows: List<T>, val named: Boolean = false, val collapsed: Boolean = false)

    /** The laptop's own groups, in the order their first rows came, then `rest` for the rows it named none for. So both
     *  pages can be regrouped from the laptop, and one that sends no heading looks as it always did. */
    fun <T> parts(items: List<T>, heading: (T) -> String, collapsed: (T) -> Boolean, rest: (List<T>) -> List<Pair<String, List<T>>>): List<Part<T>> {
        val (named, plain) = items.partition { heading(it).isNotBlank() }
        return named.groupBy { heading(it).trim().take(HEADING_MAX) }.map { (n, rows) -> Part(n, rows, named = true, collapsed = collapsed(rows.first())) } +
            rest(plain).map { (n, rows) -> Part(n, rows) }
    }
    private const val HEADING_MAX = 80

    /** The count beside a heading. A laptop that sends one means the whole group, which can be longer than the rows here, and 0
     *  means none is drawn. Without one (`sent` below 0) it is the rows on the page. */
    fun count(sent: Int, rows: Int): Int = if (sent < 0) rows else sent

    /** Whether the page makes its own "New since you looked": only when the laptop named no group, or it would show twice. */
    fun ownNew(headings: List<String>): Boolean = headings.none { it.isNotBlank() }

    private fun dayName(d: LocalDate, today: LocalDate): String = when {
        !d.isBefore(today) -> "Today"   // a laptop clock a minute ahead is still today
        d == today.minusDays(1) -> "Yesterday"
        else -> d.format(if (d.year == today.year) DAY else DAY_YEAR)
    }

    private fun day(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()

    private val MONTH = DateTimeFormatter.ofPattern("MMMM", Locale.US)
    private val MONTH_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("EEEE, MMM d", Locale.US)
    private val DAY_YEAR = DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy", Locale.US)
}

/**
 * The bottom bar. Abhi, Tue Dec 22 2026 3:05 PM MYT: "there was no longer a workers or Wmux tab. I use these least so that
 * is fine. I do not need them to be tabs, but perhaps they can live in a more menu". With New Today page off, the five
 * tabs of 1.9.x stand as they were. Later has Working on's place, and what PM OS has in hand is Later's last group.
 * Nudges left More too, and opens from its line in To read (Abhi, Wed Dec 30 2026: "The nudges tab (in more) can be removed").
 */
object BarPlan {
    const val MORE = 100   // a place in the bar that opens a sheet, never a tab

    fun ids(today: Boolean): List<Int> = with(MainActivity) {
        if (today) listOf(TAB_INBOX, TAB_LATER, TAB_HANDLED, TAB_COS, MORE)
        else listOf(TAB_INBOX, TAB_NUDGES, TAB_COS, TAB_WORKERS, TAB_WMUX)
    }

    /** What More opens, in order. Files and Settings are its last two rows. */
    val MORE_TABS: List<Int> = with(MainActivity) { listOf(TAB_WORKERS, TAB_WMUX) }

    /** The size the labels take so the longest fits its place, in the unit `usual` and `longest` were measured in. One size
     *  for all of them, and never under `least`. */
    fun labelSize(usual: Float, longest: Float, place: Float, least: Float): Float =
        if (longest <= place || longest <= 0f) usual else (usual * place / longest).coerceIn(least, usual)

    /** The place in the bar lit for a tab: its own, or More for one that opened from there. */
    fun lit(tab: Int, today: Boolean): Int = if (tab in ids(today)) tab else MORE

    /** Whether a tab can be on screen at all: Later and Handled belong to the new page. */
    fun reachable(tab: Int, today: Boolean): Boolean = today || tab in ids(false)
}
