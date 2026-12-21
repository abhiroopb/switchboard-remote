package app.pmosinbox

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Batch 2 (rt-8d9e79bee53a, laptop protocol 17): the words and rules behind Scheduled work, Run later and Plan first on
 * Workers, kept apart from the views for unit tests. The laptop's worker_schedule hands an entry to the router every
 * 30 minutes, so a Run later time is a "not before", and every line says "within 30 minutes of it".
 */
object ScheduleLogic {
    /** Earlier than this is a start now (phone_schedule.SOONEST on the laptop). */
    const val SOONEST_MIN = 5L
    /** The laptop refuses a time further out (phone_schedule.LATEST). */
    const val LATEST_DAYS = 60L
    const val TICK_MIN = 30

    /** The sheet's first suggestion: the next half hour at least an hour out, or 9 AM tomorrow late in the evening. */
    fun suggested(now: ZonedDateTime): ZonedDateTime {
        val base = now.truncatedTo(ChronoUnit.MINUTES)
        if (base.hour >= 21) return base.toLocalDate().plusDays(1).atTime(9, 0).atZone(base.zone)
        val ahead = base.plusMinutes(60)
        val pad = (30 - ahead.minute % 30) % 30
        return ahead.plusMinutes(pad.toLong())
    }

    /** Why this time can't be picked, or null. */
    fun refusal(at: ZonedDateTime, now: ZonedDateTime): String? = when {
        at.isBefore(now.plusMinutes(SOONEST_MIN)) -> "Pick a time at least $SOONEST_MIN minutes from now, or turn Run later off."
        at.isAfter(now.plusDays(LATEST_DAYS)) -> "Pick a time within the next $LATEST_DAYS days."
        else -> null
    }

    /** "2026-12-22T15:00:00+08:00": the phone's own zone, which the laptop reads as it is. */
    fun iso(at: ZonedDateTime): String =
        at.truncatedTo(ChronoUnit.MINUTES).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)

    /** The picked time on the sheet's button: "Tomorrow 9:00 AM". */
    fun label(at: ZonedDateTime, now: Instant): String = WorkersLogic.clock(at.toInstant(), now, at.zone)

    /** The confirm dialog's extra lines for Run later and Plan first; "" when neither is on. */
    fun confirmLines(runAt: ZonedDateTime?, planFirst: Boolean, now: Instant): String {
        val lines = mutableListOf<String>()
        if (runAt != null) lines += "Runs later: ${label(runAt, now)}, within $TICK_MIN minutes of it."
        // Security review: Plan first is an instruction to the worker, not a lock, so the words say "asked to".
        if (planFirst) lines += "Plan first: it's asked to send its plan to your Inbox and wait for your Go."
        return lines.joinToString("\n")
    }

    /** One Scheduled card's time line: "Starts Tomorrow 9:00 AM, within 30 min of it", or "Starting now". */
    fun whenLine(state: String, dueIso: String?, tickMin: Int, now: Instant, zone: ZoneId): String {
        // Code review: a start the router refused stays on the list for three days instead of vanishing.
        if (state == "failed") return "Didn't start. Start it again from New worker, or ask CoS"
        val at = WorkersLogic.instant(dueIso) ?: return "Start time unknown"
        if (state == "starting" || !at.isAfter(now)) return "Starting now"
        return "Starts " + WorkersLogic.clock(at, now, zone) + ", within ${if (tickMin > 0) tickMin else TICK_MIN} min of it"
    }

    /** The line over the Scheduled section. */
    fun sectionNote(count: Int): String =
        if (count == 0) "Nothing scheduled. Use Run later on New worker to add one." else "Scheduled · $count"
}

/**
 * Comment on a note (batch 2, rt-8d9e79bee53a, laptop protocol 17): the selected words and the comment, cleaned the
 * way the laptop cleans them, so what the sheet shows is what goes.
 */
object CommentLogic {
    const val QUOTE_MAX = 600
    const val TEXT_MAX = 2000

    /** The selected text from the viewer's one-off `getSelection()` call: a JSON string literal, or "null". */
    fun quoteFromJs(result: String?): String {
        val raw = result?.trim() ?: return ""
        if (raw.length < 2 || raw[0] != '"' || raw[raw.length - 1] != '"') return ""
        val out = StringBuilder()
        var i = 1
        while (i < raw.length - 1) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length - 1) {
                when (val e = raw[i + 1]) {
                    'n', 'r', 't' -> { out.append(' '); i += 2 }
                    'u' -> {
                        val hex = raw.substring(i + 2, minOf(i + 6, raw.length - 1))
                        val code = hex.toIntOrNull(16)
                        if (hex.length == 4 && code != null) out.append(code.toChar())
                        i += 6
                    }
                    else -> { out.append(e); i += 2 }
                }
            } else {
                out.append(c); i++
            }
        }
        return clean(out.toString(), QUOTE_MAX)
    }

    /** One line, spaces collapsed, cut at `max` characters with an ellipsis. */
    fun clean(text: String, max: Int): String {
        val one = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (one.length > max) one.take(max - 1).trimEnd() + "…" else one
    }

    /** Why the comment can't go yet, or null. */
    fun refusal(text: String): String? = when {
        text.isBlank() -> "Write a comment first."
        text.length > TEXT_MAX -> "Keep the comment under 2,000 characters."
        else -> null
    }

    /** The sheet's line on where it goes before the laptop answers, and when it can't say. */
    const val ROUTING = "Checking who wrote it…"
    const val ROUTE_UNKNOWN = "Goes to the worker that wrote it, or CoS when that worker is done."
    const val OLD_LAPTOP = "The laptop is on an older server. Comments work once it updates."

    /** The snack after Send. */
    fun sentLine(code: Int, text: String): String = when {
        code == 202 -> "Comment sent."
        code == 404 -> OLD_LAPTOP
        text.isNotBlank() -> text
        else -> "Not sent (HTTP $code)."
    }
}
