package app.pmosinbox

import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.pmosinbox.AnswerLogic.Outcome
import app.pmosinbox.AnswerLogic.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answering a card: the outcomes InboxTab always had, and the tap time (Switchboard 2.0.0), on invented cards. */
class AnswerLogicTest {
    @Test fun aHeldGotItSaysHowOldItsTapIs() {
        val tap = AnswerLogic.Tap(at = 5_000L, up = 1_000L, boot = 3)
        assertEquals(mapOf("tapped_at" to 5_000L, "tap_age_ms" to 9_000L), AnswerLogic.times(TodayApi.CLEAR, tap, 10_000L, 3))
        assertTrue(AnswerLogic.times(TodayApi.BACK, tap, 10_000L, 3).isEmpty())
    }

    @Test fun aCodeOrKeyGoesExactlyAsTyped() {
        val changes = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_CAP_WORDS or
            InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
        assertEquals("no capitals or autocorrect", 0, BoxKeys.type(true) and changes)
        assertTrue("no suggestions", BoxKeys.type(true) and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0)
        assertEquals("letters and a space stay", InputType.TYPE_CLASS_TEXT, BoxKeys.type(true) and InputType.TYPE_MASK_CLASS)
        assertTrue("the keyboard doesn't learn it", BoxKeys.ime(true) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0)
        assertTrue("nor shows it on a full screen of its own", BoxKeys.ime(true) and EditorInfo.IME_FLAG_NO_EXTRACT_UI != 0)
        assertEquals("words are as they were", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT, BoxKeys.type(false))
        assertEquals(EditorInfo.IME_FLAG_NO_ENTER_ACTION, BoxKeys.ime(false))
    }

    @Test fun onlyACardThatAsksForACodeIsSecret() {
        assertTrue(AnswerLogic.secret(""))
        assertTrue(AnswerLogic.secret("key"))
        assertTrue(AnswerLogic.secret("port-and-code"))
        assertFalse("it shows him a code", AnswerLogic.secret("device"))
        assertFalse("no code on the card", AnswerLogic.secret(null))
    }

    // --- how long an answer's own line stays ---

    @Test fun aClearedCardStopsHidingItsThread() {
        fun s(listed: Boolean, ago: Long?) = AnswerLogic.stays(held = false, answered = false, checking = false, listed = listed, takenAgo = ago)
        assertTrue("the list came before the laptop moved it", s(listed = true, ago = 2_000L))
        assertFalse("it moved to Handled", s(listed = false, ago = 2_000L))
        assertFalse("a new message covers the old key", s(listed = true, ago = 61_000L))
        assertTrue("not taken yet", s(listed = true, ago = null))
    }

    @Test fun anUndoOrACheckNeverEndsEarly() {
        assertTrue(AnswerLogic.stays(held = true, answered = false, checking = false, listed = false, takenAgo = null))
        assertTrue(AnswerLogic.stays(held = false, answered = false, checking = true, listed = false, takenAgo = null))
        assertFalse("the laptop's own row took over", AnswerLogic.stays(held = false, answered = true, checking = true, listed = true, takenAgo = null))
    }

    private val at = 1_797_000_000_000L
    private val tap = AnswerLogic.Tap(at = at, up = 500_000L, boot = 7)

    // --- the outcomes, as they were in InboxTab ---

    @Test fun aTakenAnswerIsTaken() {
        for (code in listOf(200, 202, 204)) assertEquals(Outcome.TAKEN, AnswerLogic.outcome(code, lost = false, seen = false, todo = false))
        assertEquals("after a lost reply too", Outcome.TAKEN, AnswerLogic.outcome(202, lost = true, seen = true, todo = true))
    }

    @Test fun theLaptopsOwnLineEndsTheWait() {
        assertEquals(Outcome.SEEN, AnswerLogic.outcome(0, lost = true, seen = true, todo = false))
        assertEquals(Outcome.SEEN, AnswerLogic.outcome(409, lost = true, seen = true, todo = false))
    }

    @Test fun aConflictIsNeverSentAgain() {
        assertEquals(Outcome.ELSEWHERE, AnswerLogic.outcome(409, lost = false, seen = false, todo = false))
        assertEquals(Outcome.TODO_CHANGED, AnswerLogic.outcome(409, lost = false, seen = false, todo = true))
        assertFalse(AnswerLogic.again(409, lost = true, attempt = 0))
    }

    @Test fun noAnswerIsHeldAndARefusalIsShown() {
        assertEquals(Outcome.HOLD, AnswerLogic.outcome(0, lost = true, seen = false, todo = false))
        assertEquals("an error page after a lost reply", Outcome.HOLD, AnswerLogic.outcome(502, lost = true, seen = false, todo = false))
        assertEquals("an error page as the first answer", Outcome.REFUSED, AnswerLogic.outcome(502, lost = false, seen = false, todo = false))
        assertEquals("an expired approval", Outcome.REFUSED, AnswerLogic.outcome(400, lost = false, seen = false, todo = false))
        assertEquals("not paired", Outcome.REFUSED, AnswerLogic.outcome(-1, lost = false, seen = false, todo = false))
    }

    @Test fun asksAgainOnlyWhileTheReplyIsUnknown() {
        assertFalse("no answer goes to the queue", AnswerLogic.again(0, lost = true, attempt = 0))
        assertFalse(AnswerLogic.again(502, lost = false, attempt = 0))
        assertTrue(AnswerLogic.again(502, lost = true, attempt = 0))
        assertTrue(AnswerLogic.again(502, lost = true, attempt = 3))
        assertFalse("four waits, then it stops", AnswerLogic.again(502, lost = true, attempt = 4))
    }

    // --- the tap time ---

    @Test fun everyTimedRouteCarriesTheTapAndItsAge() {
        for (path in listOf("/api/inbox/answer", "/api/inbox/act"))
            assertEquals(mapOf("tapped_at" to at, "tap_age_ms" to 4_000L), AnswerLogic.times(path, tap, 504_000L, 7))
    }

    @Test fun theTapNeverMovesButItsAgeDoes() {
        val later = AnswerLogic.times("/api/inbox/answer", tap, 7_704_000L, 7)
        assertEquals(mapOf("tapped_at" to at, "tap_age_ms" to 7_204_000L), later)
    }

    @Test fun anAgeIsLeftOutAfterARestart() {
        assertNull("another boot", AnswerLogic.ageMs(tap, 900_000L, 8))
        assertNull("the clock went back", AnswerLogic.ageMs(tap, 100L, 7))
        assertEquals(mapOf("tapped_at" to at), AnswerLogic.times("/api/inbox/act", tap, 900_000L, 8))
    }

    @Test fun otherRoutesAndUntimedItemsSayNothing() {
        assertTrue(AnswerLogic.times("/api/inbox/todo", tap, 504_000L, 7).isEmpty())
        assertTrue(AnswerLogic.times("/api/inbox/answer", null, 504_000L, 7).isEmpty())
    }

    // --- a pick from a notification ---

    @Test fun aFreshPickGoes() {
        assertEquals(Pick.SEND, AnswerLogic.pick(0L, "v1", "v1", waiting = false))
        assertEquals("just inside two minutes", Pick.SEND, AnswerLogic.pick(120_000L, "v1", "v1", waiting = false))
    }

    @Test fun anOldChangedOrAnsweredPickNeverGoes() {
        assertEquals(Pick.OLD, AnswerLogic.pick(120_001L, "v1", "v1", waiting = false))
        assertEquals("the age is not known", Pick.OLD, AnswerLogic.pick(null, "v1", "v1", waiting = false))
        assertEquals(Pick.CHANGED, AnswerLogic.pick(1_000L, "v1", "v2", waiting = false))
        assertEquals("a notification that named no version", Pick.CHANGED, AnswerLogic.pick(1_000L, "", "v1", waiting = false))
        assertEquals("no version on either side", Pick.CHANGED, AnswerLogic.pick(1_000L, "", "", waiting = false))
        assertEquals(Pick.WAITING, AnswerLogic.pick(1_000L, "v1", "v1", waiting = true))
        assertEquals("waiting comes first", Pick.WAITING, AnswerLogic.pick(null, "v1", "v2", waiting = true))
    }

    @Test fun everyDroppedPickSaysWhy() {
        for (p in Pick.values()) assertEquals(p == Pick.SEND, AnswerLogic.pickLine(p).isEmpty())
    }

    // --- the opened card after a refusal ---

    @Test fun anExpiredLineChangesTheFaceAndDropsTheWholeCopy() {
        val then = AnswerLogic.face("Buy the train tickets?", "Buy the train tickets?", "Two seats on Saturday.")
        val now = AnswerLogic.face("Approval expired, tap again: Buy the train tickets?",
            "Approval expired, tap again: Buy the train tickets?", "You tapped too long ago. Two seats on Saturday.")
        assertTrue(AnswerLogic.wholeStands("v1", "v1", then, then))
        assertFalse(AnswerLogic.wholeStands("v1", "v1", then, now))
        assertFalse(AnswerLogic.wholeStands("v1", "v2", then, then))
        assertFalse("none fetched", AnswerLogic.wholeStands(null, "v1", null, then))
        assertEquals("a card with no brief", "Water the ferns?\n\n", AnswerLogic.face("Water the ferns?", null, null))
    }

    // --- held on the phone ---

    @Test fun aHeldTapReadsBackAsItWas() {
        assertEquals(tap, AnswerLogic.Tap.parse(tap.text()))
        for (bad in listOf("", "1:2", "1:2:x", "a:b:c", "1:2:3:4")) assertNull(bad, AnswerLogic.Tap.parse(bad))
    }
}
