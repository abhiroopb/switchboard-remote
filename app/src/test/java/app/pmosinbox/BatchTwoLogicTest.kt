package app.pmosinbox

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batch 2 (rt-8d9e79bee53a): Run later times, the Scheduled lines, and the comment text the viewer sends. Wrong impls
 * these catch: a Run later sent in the laptop's zone or with seconds, a time in the past accepted, a Scheduled line
 * that promises an exact minute, a selection read back with its JSON quoting, and a quote that spans many lines.
 */
class BatchTwoLogicTest {
    private val east = ZoneId.of("Etc/GMT-8")
    private fun at(h: Int, m: Int, day: Int = 21) = ZonedDateTime.of(2026, 12, day, h, m, 17, 0, east)

    @Test fun suggestedIsTheNextHalfHourAnHourOut() {
        assertEquals(at(13, 30).withSecond(0), ScheduleLogic.suggested(at(12, 10)))
        assertEquals(at(13, 0).withSecond(0), ScheduleLogic.suggested(at(12, 0)))
        assertEquals(ZonedDateTime.of(2026, 12, 22, 9, 0, 0, 0, east), ScheduleLogic.suggested(at(21, 5)))
    }

    @Test fun refusals() {
        val now = at(12, 0)
        assertTrue(ScheduleLogic.refusal(at(12, 3), now)!!.contains("at least 5 minutes"))
        assertTrue(ScheduleLogic.refusal(at(11, 0), now)!!.contains("at least 5 minutes"))
        assertTrue(ScheduleLogic.refusal(now.plusDays(61), now)!!.contains("60 days"))
        assertNull(ScheduleLogic.refusal(at(12, 6), now))
    }

    @Test fun isoKeepsThePhonesOffsetToTheMinute() {
        assertEquals("2026-12-21T15:00:00+08:00", ScheduleLogic.iso(at(15, 0)))
    }

    @Test fun confirmLines() {
        val now = at(12, 0).toInstant()
        assertEquals("", ScheduleLogic.confirmLines(null, false, now))
        assertEquals("Runs later: 3:00 PM, within 30 minutes of it.\nPlan first: it's asked to send its plan to your Inbox and wait for your Go.",
            ScheduleLogic.confirmLines(at(15, 0).withSecond(0), true, now))
    }

    @Test fun whenLine() {
        val now = Instant.parse("2026-12-21T04:00:00Z")   // 12:00 PM eight hours ahead of UTC
        assertEquals("Starts Tomorrow 9:00 AM, within 30 min of it",
            ScheduleLogic.whenLine("scheduled", "2026-12-22T01:00:00Z", 30, now, east))
        assertEquals("Starting now", ScheduleLogic.whenLine("starting", "2026-12-22T01:00:00Z", 30, now, east))
        assertEquals("Starting now", ScheduleLogic.whenLine("scheduled", "2026-12-21T03:59:00Z", 30, now, east))
        assertEquals("Start time unknown", ScheduleLogic.whenLine("scheduled", "", 30, now, east))
        assertEquals("Didn't start. Start it again from New worker, or ask CoS",
            ScheduleLogic.whenLine("failed", "2026-12-21T03:00:00Z", 30, now, east))
    }

    @Test fun sectionNote() {
        assertEquals("Scheduled · 2", ScheduleLogic.sectionNote(2))
        assertTrue(ScheduleLogic.sectionNote(0).startsWith("Nothing scheduled"))
    }

    @Test fun quoteFromJsDecodesTheStringLiteral() {
        assertEquals("Ship it \"Friday\" ok", CommentLogic.quoteFromJs("\"Ship it \\\"Friday\\\"\\n ok\""))
        assertEquals("café ✓", CommentLogic.quoteFromJs("\"caf\\u00e9 \\u2713\""))
        assertEquals("a\\b", CommentLogic.quoteFromJs("\"a\\\\b\""))
        assertEquals("", CommentLogic.quoteFromJs("null"))
        assertEquals("", CommentLogic.quoteFromJs(null))
        assertEquals("", CommentLogic.quoteFromJs("\"\""))
    }

    @Test fun quoteIsCutAtTheCap() {
        val long = "\"" + "word ".repeat(300) + "\""
        val q = CommentLogic.quoteFromJs(long)
        assertEquals(CommentLogic.QUOTE_MAX, q.length)
        assertTrue(q.endsWith("…"))
    }

    @Test fun commentRefusalsAndSentLines() {
        assertEquals("Write a comment first.", CommentLogic.refusal("  "))
        assertTrue(CommentLogic.refusal("x".repeat(2001))!!.contains("2,000"))
        assertNull(CommentLogic.refusal("Make it Monday"))
        assertEquals("Comment sent.", CommentLogic.sentLine(202, ""))
        assertEquals(CommentLogic.OLD_LAPTOP, CommentLogic.sentLine(404, ""))
        assertEquals("This note stays on the laptop.", CommentLogic.sentLine(403, "This note stays on the laptop."))
        assertEquals("Not sent (HTTP 500).", CommentLogic.sentLine(500, ""))
    }
}
