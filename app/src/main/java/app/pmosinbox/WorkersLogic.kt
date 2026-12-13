package app.pmosinbox

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The words on Workers cards (1.5.6, rt-7e620f9acdb4): how long a worker has run, roughly how long it has left, when a
 * queued one may start and when a finished one ended. Pure Kotlin, unit-tested on the JVM. The laptop sends times in
 * UTC and a typical length; the phone works out the labels against its own clock and zone, which is the owner's
 * zone while he travels, so nothing on the laptop has to change once a minute.
 */
object WorkersLogic {

    private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val DAY_TIME = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)

    fun instant(iso: String?): Instant? = try { if (iso.isNullOrBlank()) null else Instant.parse(iso) } catch (e: Exception) { null }

    /** "12 min", "1 h 5 min", "2 d 3 h". */
    fun duration(minutes: Long): String {
        val m = minutes.coerceAtLeast(0)
        return when {
            m < 1 -> "under a minute"
            m < 60 -> "$m min"
            m < 24 * 60 -> if (m % 60 == 0L) "${m / 60} h" else "${m / 60} h ${m % 60} min"
            else -> { val h = (m / 60) % 24; if (h == 0L) "${m / 1440} d" else "${m / 1440} d $h h" }
        }
    }

    /** "Running 42 min" from the start time; "" when the laptop sent none. */
    fun elapsed(startedIso: String?, now: Instant): String {
        val start = instant(startedIso) ?: return ""
        return duration(ChronoUnit.MINUTES.between(start, now))
    }

    /** Rounded for an estimate: nearest 5 minutes under 2 hours, nearest 15 above. */
    private fun rough(minutes: Long): Long = when {
        minutes <= 5 -> 5
        minutes < 120 -> ((minutes + 2) / 5) * 5
        else -> ((minutes + 7) / 15) * 15
    }

    /**
     * Roughly how long is left, said honestly: "About 25 min left" while the run is inside its workstream's typical
     * length, "Time left unknown" once it is past it (with the typical length, so the owner can judge), and the
     * waiting line when it is parked on him.
     */
    fun remaining(state: String, startedIso: String?, typicalMin: Int, now: Instant): String {
        if (state == "blocked") return "Waiting on you, so the clock is paused"
        val start = instant(startedIso)
        if (start == null || typicalMin <= 0) return "Time left unknown"
        val ran = ChronoUnit.MINUTES.between(start, now)
        val usual = "usually about ${duration(rough(typicalMin.toLong()))}"
        val left = typicalMin - ran
        return when {
            left >= 3 -> "About ${duration(rough(left))} left ($usual)"
            left > -typicalMin / 4 -> "Should finish soon ($usual)"
            else -> "Time left unknown: running longer than usual ($usual)"
        }
    }

    /** "May start about 2:40 PM", "May start any minute", or "Start time unknown". */
    fun startLine(startIso: String?, now: Instant, zone: ZoneId): String {
        val at = instant(startIso) ?: return "Start time unknown"
        if (!at.isAfter(now.plusSeconds(120))) return "May start any minute"
        return "May start about " + clock(at, now, zone)
    }

    /** "2:40 PM" today, "Tomorrow 9:10 AM", else "Sat Dec 12, 9:10 AM", in the phone's zone. */
    fun clock(at: Instant, now: Instant, zone: ZoneId): String {
        val then = ZonedDateTime.ofInstant(at, zone)
        val today = ZonedDateTime.ofInstant(now, zone).toLocalDate()
        return when (then.toLocalDate()) {
            today -> TIME.format(then)
            today.plusDays(1) -> "Tomorrow " + TIME.format(then)
            today.minusDays(1) -> "Yesterday " + TIME.format(then)
            else -> DAY_TIME.format(then)
        }
    }

    /** "Finished 3:15 PM" style stamp for a finished card. */
    fun finishedAt(iso: String?, now: Instant, zone: ZoneId): String {
        val at = instant(iso) ?: return ""
        return clock(at, now, zone)
    }

    /** The most finished rows the laptop sends (FINISHED_MAX in phone_workers.py, rt-a429e471581c). */
    const val FINISHED_MAX = 60

    /**
     * The line over the Finished list. The laptop keeps 7 days but sends only the newest 60 (rt-a429e471581c), so once
     * the list is full it says so instead of "Last 7 days" (1.8.2, rt-8bb0f835075c). `total` counts every row sent,
     * `visible` the ones not hidden. It names the count it got, so a laptop with another cap is never misdescribed.
     */
    fun finishedNote(total: Int, visible: Int, cap: Int = FINISHED_MAX): String = when {
        total <= 0 -> "Nothing finished in the last 7 days."
        total >= cap -> "Newest $total finished" + (if (visible < total) ", ${total - visible} hidden" else "") +
            ". Older ones stay on the laptop."
        else -> "Last 7 days · $visible finished. Older ones clear on their own."
    }

    /** A problem line while only the saved lists are up still says they are old (1.8.2). */
    fun problemLine(problem: String, fromSaved: Boolean, time: String): String = when {
        !fromSaved -> problem
        time.isBlank() -> "$problem This is the list from your last visit."
        else -> "$problem This is the list from $time."
    }

    /** Whether a row shows: hidden on the laptop or here, unless the owner asked to see hidden rows. */
    fun shows(dismissedOnLaptop: Boolean, hiddenHere: Boolean, showHidden: Boolean): Boolean =
        showHidden || !(dismissedOnLaptop || hiddenHere)
}
