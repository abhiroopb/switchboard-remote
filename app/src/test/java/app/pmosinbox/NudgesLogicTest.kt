package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.0 Nudges tab, Backlog only (nudges task 9, rt-24f8c2241fca). All data invented. */
class NudgesLogicTest {

    private fun bucket(b: String, count: Int, wrong: Int = 0, kinds: Int = 1) =
        NudgesLogic.Bucket(b, b.uppercase(), "help", count, wrong, (1..kinds).map { NudgesLogic.Kind("k$it", "Kind $it", 1) })

    private fun item(id: String, pending: Boolean = false, wrong: NudgesLogic.Wrong? = null) =
        NudgesLogic.Item(id, "newsletter", "Newsletters", "archive", "PM OS/Newsletters", "rule: label and archive",
            "Mon Dec 21, 7 AM MYT", "Brief Example: weekly", "A snippet", "From a@brief.example", "https://mail.google.com/mail/u/0/#all/$id",
            pending, "brief.example", false, wrong)

    @Test fun bucketsKeepTheLaptopsOrderAndHideEmptyOnes() {
        val got = NudgesLogic.shownBuckets(listOf(bucket("leave", 3), bucket("flag", 2), bucket("archive", 0), bucket("label", 1)))
        assertEquals(listOf("flag", "label", "leave"), got.map { it.bucket })
    }

    @Test fun anUnknownBucketStillShowsLast() {
        val got = NudgesLogic.shownBuckets(listOf(bucket("new", 1), bucket("flag", 1)))
        assertEquals(listOf("flag", "new"), got.map { it.bucket })
    }

    @Test fun doneTodayComesFirstAndTheRestKeepTheirOrder() {
        val done = bucket("done", 36).copy(done = true)
        val (first, rest) = NudgesLogic.splitDone(listOf(bucket("testset", 690), done, bucket("flag", 2), bucket("leave", 0)))
        assertEquals(listOf("done"), first.map { it.bucket })
        assertEquals(listOf("flag", "testset"), rest.map { it.bucket })
        val (none, all) = NudgesLogic.splitDone(listOf(bucket("g-call", 3), bucket("done", 0).copy(done = true)))
        assertEquals(emptyList<String>(), none.map { it.bucket })   // an empty Done today is left out, as any bucket
        assertEquals(listOf("g-call"), all.map { it.bucket })
    }

    @Test fun bucketLines() {
        assertEquals("ARCHIVE · 9", NudgesLogic.bucketTitle(bucket("archive", 9)))
        assertEquals("3 kinds · 1 marked Wrong", NudgesLogic.bucketLine(bucket("archive", 9, wrong = 1, kinds = 3)))
        assertEquals("1 kind", NudgesLogic.bucketLine(bucket("archive", 9)))
        assertEquals("Kind 1 · 1", NudgesLogic.kindTitle(NudgesLogic.Kind("k1", "Kind 1", 1)))
        assertEquals("Newsletters, 9 emails, in ARCHIVE. Opens the list.",
            NudgesLogic.kindSpoken(bucket("archive", 9), NudgesLogic.Kind("newsletter", "Newsletters", 9)))
        assertEquals("1 email", NudgesLogic.emails(1))
    }

    @Test fun emptyRunSaysWhy() {
        assertTrue(NudgesLogic.empty(0))
        assertFalse(NudgesLogic.empty(28))
        assertTrue(NudgesLogic.emptyLine("none").startsWith("No backlog run yet"))
        assertEquals("The backlog run found no emails.", NudgesLogic.emptyLine("open"))
    }

    @Test fun askStates() {
        assertEquals(NudgesLogic.AskShow.OPEN, NudgesLogic.askShow("open"))
        assertEquals(NudgesLogic.AskShow.SENT, NudgesLogic.askShow("sent"))
        assertEquals(NudgesLogic.AskShow.LIVE, NudgesLogic.askShow("live"))
        assertEquals(NudgesLogic.AskShow.NONE, NudgesLogic.askShow("none"))
        assertEquals(NudgesLogic.AskShow.NONE, NudgesLogic.askShow("something new"))
    }

    @Test fun theYesIsNeverHeldOffline() {
        assertNull(NudgesLogic.askBlocked(reachable = true, heldMarks = 0))
        assertNotNull(NudgesLogic.askBlocked(reachable = false, heldMarks = 0))
        assertNotNull("held Wrong marks go first", NudgesLogic.askBlocked(reachable = true, heldMarks = 1))
        assertEquals("not in this run", NudgesLogic.outboxSaid(NudgesLogic.WRONG, "", "not in this run"))
        assertEquals("", NudgesLogic.outboxSaid("/api/cos/send", "", "not in this run"))
        assertEquals("Got it", NudgesLogic.outboxSaid(NudgesLogic.WRONG, "Got it", "x"))
        assertFalse("the yes is not a queued route", NudgesLogic.APPROVE in OutboxLogic.PATHS)
    }

    @Test fun approveAnswers() {
        val ok = NudgesLogic.approveSaid(200, "")
        assertTrue(ok.ok); assertTrue(ok.reload)
        val stale = NudgesLogic.approveSaid(409, "the backlog was checked again since you opened it, so look it over again")
        assertFalse(stale.ok); assertTrue(stale.reload)
        assertEquals("The backlog was checked again since you opened it, so look it over again.", stale.text)
        assertTrue(NudgesLogic.approveSaid(403, "only a paired device can say yes").text.contains("Pair again"))
        assertFalse(NudgesLogic.approveSaid(0, "").ok)
        assertTrue("a timeout may still have landed", NudgesLogic.approveSaid(0, "").text.contains("may not have reached"))
        assertFalse(NudgesLogic.approveSaid(-1, "").ok)
    }

    @Test fun wrongLines() {
        assertNull(NudgesLogic.wrongLine(null))
        assertEquals("Marked Wrong: Show it to me.", NudgesLogic.wrongLine(NudgesLogic.Wrong("flag", "Show it to me", "email", "", true)))
        assertEquals("Marked Wrong for every email from this sender: Leave it alone. Note: keep these",
            NudgesLogic.wrongLine(NudgesLogic.Wrong("leave", "Leave it alone", "sender", "keep these", true)))
        assertEquals("Marked Wrong for every email from this sender: Label only, keep it where it is.",
            NudgesLogic.wrongLine(NudgesLogic.Wrong("label", "Label only, keep it where it is", "sender", "", false)))
        assertEquals("Marked Wrong: leave.", NudgesLogic.wrongLine(NudgesLogic.Wrong("leave", "", "email", "", true)))
    }

    @Test fun spokenRowSkipsAPendingTitle() {
        val spoken = NudgesLogic.itemSpoken(item("a", pending = true), null)
        assertTrue(spoken.startsWith("Not read from Gmail yet"))
        assertFalse(spoken.contains("A snippet"))
        val held = NudgesLogic.itemSpoken(item("b"), "Held on the phone: Wrong, Show it to me.")
        assertTrue(held.contains("Brief Example: weekly") && held.endsWith("Held on the phone: Wrong, Show it to me."))
        assertTrue(held.contains("Label PM OS/Newsletters"))
        assertFalse("no doubled stops when a line ends in one", held.contains(".."))
        assertFalse(NudgesLogic.itemSpoken(item("c"), null).contains(".."))
    }

    @Test fun sheetLeavesOutWhatTheRunAlreadyDoes() {
        val wants = listOf(NudgesLogic.Choice("flag", "Show it to me"), NudgesLogic.Choice("archive", "Label and archive"),
            NudgesLogic.Choice("label", "Label only"), NudgesLogic.Choice("leave", "Leave it alone"))
        assertEquals(listOf("flag", "label", "leave"), NudgesLogic.wantsFor("archive", wants).map { it.key })
        assertEquals(4, NudgesLogic.wantsFor("file", wants).size)
    }

    @Test fun saveChecks() {
        assertEquals("Pick what should happen instead.", NudgesLogic.saveBlocked(null, "email", "a.example", ""))
        assertNotNull(NudgesLogic.saveBlocked("flag", "sender", "", ""))
        assertNull(NudgesLogic.saveBlocked("flag", "sender", "a.example", "fine"))
        assertNotNull(NudgesLogic.saveBlocked("flag", "email", "", "x".repeat(501)))
        assertNull(NudgesLogic.saveBlocked("flag", "email", "", "x".repeat(500)))
        assertEquals("two words", NudgesLogic.note("  two \n\n words "))
        assertEquals("", NudgesLogic.note("   "))
    }

    @Test fun wrongAnswers() {
        val held = NudgesLogic.wrongSaid(0, "", clear = false, held = true)
        assertTrue(held.ok); assertFalse(held.reload); assertTrue(held.text.startsWith("Held on the phone"))
        val ok = NudgesLogic.wrongSaid(200, "", clear = false, held = false)
        assertTrue(ok.ok); assertTrue(ok.reload); assertTrue(ok.text.contains("Nothing changed in Gmail"))
        assertEquals("Mark removed.", NudgesLogic.wrongSaid(200, "", clear = true, held = false).text)
        val gone = NudgesLogic.wrongSaid(404, "not in the backlog run", clear = false, held = false)
        assertFalse(gone.ok); assertTrue(gone.reload)
        assertEquals("Note over 500 characters.", NudgesLogic.wrongSaid(400, "note over 500 characters", clear = false, held = false).text)
    }

    @Test fun heldWording() {
        assertEquals("Held on the phone: Wrong, Show it to me. It goes when the laptop is back.", NudgesLogic.heldLine(false, "Show it to me"))
        assertTrue(NudgesLogic.heldLine(true, "").contains("remove the Wrong mark"))
        // Saved in the outbox file, so no subject or sender in it.
        assertEquals("Nudges · Wrong: Show it to me", NudgesLogic.heldTitle(false, "Show it to me"))
        assertEquals("Nudges · Remove Wrong mark", NudgesLogic.heldTitle(true, ""))
        assertTrue(NudgesLogic.gmailLink("https", "mail.google.com"))
        assertFalse(NudgesLogic.gmailLink("http", "mail.google.com"))
        assertFalse(NudgesLogic.gmailLink("https", "mail.google.com.evil.example"))
        assertFalse(NudgesLogic.gmailLink(null, null))
    }

    @Test fun pages() {
        assertEquals("Label and archive", NudgesLogic.pageTitle("Label and archive", ""))
        assertEquals("Label and archive · Newsletters", NudgesLogic.pageTitle("Label and archive", "Newsletters"))
        assertEquals("Showing 40 of 120", NudgesLogic.countLine(40, 120))
        assertEquals("12 emails", NudgesLogic.countLine(12, 12))
    }

    @Test fun mergeKeepsOrderAndTakesNewerCopies() {
        val a = item("a", pending = true)
        val b = item("b")
        val a2 = item("a", pending = false)
        val c = item("c")
        val got = NudgesLogic.merge(listOf(a, b), listOf(a2, c))
        assertEquals(listOf("a", "b", "c"), got.map { it.id })
        assertFalse(got[0].pending)
    }

    @Test fun pendingRepollStops() {
        assertTrue(NudgesLogic.repoll(pending = 2, tries = 0))
        assertFalse(NudgesLogic.repoll(pending = 0, tries = 0))
        assertFalse(NudgesLogic.repoll(pending = 2, tries = NudgesLogic.PENDING_MAX_TRIES))
    }

    @Test fun sentenceEndsWithAPeriod() {
        assertEquals("Unknown want.", NudgesLogic.sentence("unknown want"))
        assertEquals("Done.", NudgesLogic.sentence("Done."))
        assertEquals("", NudgesLogic.sentence("  "))
    }

    @Test fun wrongMarksMayWaitInTheQueue() {
        assertTrue(NudgesLogic.WRONG in OutboxLogic.PATHS)
        val gone = OutboxLogic.outcome(404, "", "not in the backlog run", "", 0, NudgesLogic.WRONG)
        assertTrue(gone is OutboxLogic.Outcome.NotSent)
        assertEquals(OutboxLogic.NUDGE_GONE, (gone as OutboxLogic.Outcome.NotSent).why)
        // Other routes keep the old 404 meaning (an older laptop server): wait and try again.
        assertTrue(OutboxLogic.outcome(404, "", "", "", 0, "/api/cos/send") is OutboxLogic.Outcome.Later)
        val bad = OutboxLogic.outcome(400, "", "unknown want", "", 0, NudgesLogic.WRONG)
        assertEquals("unknown want", (bad as OutboxLogic.Outcome.NotSent).why)
        assertTrue(OutboxLogic.outcome(200, "recorded", "", "", 0, NudgesLogic.WRONG) is OutboxLogic.Outcome.Sent)
        assertTrue(OutboxLogic.outcome(0, "", "", "", 0, NudgesLogic.WRONG) is OutboxLogic.Outcome.Later)
    }
}
