package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Workers card words (rt-7e620f9acdb4). Wrong impls: a negative or raw-minute duration, a confident "left" past the
 *  typical length, a start time in UTC instead of the phone's zone, a hidden row that still shows. */
class WorkersLogicTest {
    private val now = Instant.parse("2026-12-11T17:00:00Z")
    private val pt = ZoneId.of("America/Los_Angeles")
    private val sg = ZoneId.of("Asia/Singapore")

    @Test fun durations() {
        assertEquals("under a minute", WorkersLogic.duration(0))
        assertEquals("42 min", WorkersLogic.duration(42))
        assertEquals("1 h", WorkersLogic.duration(60))
        assertEquals("1 h 5 min", WorkersLogic.duration(65))
        assertEquals("2 d 3 h", WorkersLogic.duration(2 * 1440 + 180))
        assertEquals("under a minute", WorkersLogic.duration(-5))
        assertEquals("30 min", WorkersLogic.elapsed("2026-12-11T16:30:00Z", now))
        assertEquals("", WorkersLogic.elapsed("", now))
    }

    @Test fun remaining() {
        assertEquals("About 15 min left (usually about 40 min)", WorkersLogic.remaining("working", "2026-12-11T16:35:00Z", 40, now))
        assertEquals("Should finish soon (usually about 40 min)", WorkersLogic.remaining("working", "2026-12-11T16:20:00Z", 40, now))
        assertTrue(WorkersLogic.remaining("working", "2026-12-11T08:00:00Z", 40, now).startsWith("Time left unknown"))
        assertEquals("Waiting on you, so the clock is paused", WorkersLogic.remaining("blocked", "2026-12-11T16:35:00Z", 40, now))
        assertEquals("Time left unknown", WorkersLogic.remaining("working", null, 40, now))
    }

    @Test fun startAndFinishInPhoneZone() {
        assertEquals("May start any minute", WorkersLogic.startLine("2026-12-11T17:01:00Z", now, pt))
        assertEquals("May start about 9:40 AM", WorkersLogic.startLine("2026-12-11T17:40:00Z", now, pt))
        assertEquals("May start about 1:40 AM", WorkersLogic.startLine("2026-12-11T17:40:00Z", now, sg))
        assertEquals("Start time unknown", WorkersLogic.startLine("", now, pt))
        assertEquals("Yesterday 11:00 PM", WorkersLogic.finishedAt("2026-12-11T07:00:00Z", now, pt))
        assertEquals("Wed Dec 9, 4:00 AM", WorkersLogic.finishedAt("2026-12-09T12:00:00Z", now, pt))
    }

    @Test fun hiddenRows() {
        assertTrue(WorkersLogic.shows(false, false, false))
        assertFalse(WorkersLogic.shows(true, false, false))
        assertFalse(WorkersLogic.shows(false, true, false))
        assertTrue(WorkersLogic.shows(true, true, true))
    }

    /** 1.8.2 (rt-8bb0f835075c): the laptop sends at most 60 finished rows, so a full list never claims all 7 days. */
    @Test fun finishedNoteSaysNewest60OnceFull() {
        assertEquals("Nothing finished in the last 7 days.", WorkersLogic.finishedNote(0, 0))
        assertEquals("Last 7 days · 12 finished. Older ones clear on their own.", WorkersLogic.finishedNote(12, 12))
        assertEquals("Last 7 days · 10 finished. Older ones clear on their own.", WorkersLogic.finishedNote(12, 10))
        assertEquals("Newest 60 finished. Older ones stay on the laptop.", WorkersLogic.finishedNote(60, 60))
        assertEquals("Newest 60 finished, 3 hidden. Older ones stay on the laptop.", WorkersLogic.finishedNote(60, 57))
        assertFalse(WorkersLogic.finishedNote(60, 60).contains("7 days"))
        assertEquals(60, WorkersLogic.FINISHED_MAX)
        // A laptop from before the cap sent up to 150 rows: the note names what it got, never a wrong 60.
        assertEquals("Newest 100 finished. Older ones stay on the laptop.", WorkersLogic.finishedNote(100, 100))
    }

    @Test fun problemLineKeepsSavedListsMarkedOld() {
        assertEquals("Reconnecting…", WorkersLogic.problemLine("Reconnecting…", false, "9:41 AM"))
        assertEquals("Reconnecting… This is the list from 9:41 AM.", WorkersLogic.problemLine("Reconnecting…", true, "9:41 AM"))
        assertTrue(WorkersLogic.problemLine("Reconnecting…", true, "").endsWith("from your last visit."))
    }
}
