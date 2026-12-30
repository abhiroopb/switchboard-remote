package app.pmosinbox

import android.app.DatePickerDialog
import android.view.View
import android.widget.PopupMenu
import java.time.LocalDate
import java.time.ZoneId

/**
 * The one list of days, for Set a date, Do later and Save for later (rt-185ee517a889). Abhi, Thu Dec 24 2026: "Yes have do later
 * ask for a date" and "There needs to be a save for later option on to read cards".
 */
object DayPicker {
    /** The laptop's days for seeing something again, from its last list. In memory only. An email opened from an alert can come
     *  before any list, and then there is a calendar and No date. Main thread. */
    var again: List<DateLogic.Day> = emptyList()

    val zone: ZoneId get() = ZoneId.systemDefault()

    /** The days at the button he tapped, with Pick a date after them and No date last. `picked` never runs when he backs out. */
    fun open(a: LockedActivity, v: View, days: List<DateLogic.Day>, from: LocalDate, picked: (DateLogic.Day) -> Unit) {
        val (none, dated) = days.partition { it.date.isEmpty() }
        val menu = PopupMenu(a, v)
        dated.forEachIndexed { n, d -> menu.menu.add(0, n, n, d.label) }
        menu.menu.add(0, PICK, PICK, "Pick a date")
        none.firstOrNull()?.let { menu.menu.add(0, NONE, NONE, it.label) }
        menu.setOnMenuItemClickListener { m ->
            when (m.itemId) {
                PICK -> calendar(a, from, picked)
                NONE -> picked(none.first())
                else -> dated.getOrNull(m.itemId)?.let(picked)
            }
            true
        }
        a.track(menu).show()
    }

    private fun calendar(a: LockedActivity, from: LocalDate, picked: (DateLogic.Day) -> Unit) {
        val d = DatePickerDialog(a, { _, y, m, day -> picked(DateLogic.Day("", LocalDate.of(y, m + 1, day).toString(), "", "")) },
            from.year, from.monthValue - 1, from.dayOfMonth)
        d.datePicker.minDate = from.atStartOfDay(zone).toInstant().toEpochMilli()
        a.track(d) {}
        d.show()
    }

    private const val PICK = 100
    private const val NONE = 101
}
