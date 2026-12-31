package app.pmosinbox

import app.pmosinbox.ChatLogic.Entry
import app.pmosinbox.ChatLogic.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switchboard 1.4: chat refreshes append instead of rebuilding, older turns merge, the header never says unknown. */
class ChatLogicTest {
    private fun e(id: String, h: Int = 0) = Entry(id, h)

    @Test fun firstListIsAppended() {
        assertEquals(Plan.Append(0, 0), ChatLogic.plan(emptyList(), listOf(e("a"), e("b"))))
    }

    @Test fun sameListIsSame() {
        assertEquals(Plan.Same, ChatLogic.plan(listOf(e("a"), e("b")), listOf(e("a"), e("b"))))
    }

    @Test fun newTurnsAreAppended() {
        assertEquals(Plan.Append(2, 2), ChatLogic.plan(listOf(e("a"), e("b")), listOf(e("a"), e("b"), e("c"))))
    }

    @Test fun slidingWindowKeepsWhatIsShown() {
        // The laptop sends its last 3; the phone shows 4 (one loaded from older).
        val shown = listOf(e("o"), e("a"), e("b"), e("c"))
        assertEquals(Plan.Append(4, 2), ChatLogic.plan(shown, listOf(e("b"), e("c"), e("d"))))
    }

    @Test fun aGrowingLastTurnIsReplacedOnly() {
        val shown = listOf(e("a", 1), e("b", 2))
        assertEquals(Plan.Append(1, 1), ChatLogic.plan(shown, listOf(e("a", 1), e("b", 3))))
        assertEquals(Plan.Append(1, 1), ChatLogic.plan(shown, listOf(e("a", 1), e("b", 3), e("c", 4))))
    }

    @Test fun misalignedListsRebuild() {
        assertEquals(Plan.Rebuild, ChatLogic.plan(listOf(e("a"), e("b")), listOf(e("x"), e("y"))))
        assertEquals(Plan.Rebuild, ChatLogic.plan(listOf(e("a"), e("b"), e("c")), listOf(e("b"))))
        assertEquals(Plan.Rebuild, ChatLogic.plan(listOf(e("a"), e("b")), emptyList()))
        assertEquals(Plan.Same, ChatLogic.plan(emptyList(), emptyList()))
    }

    @Test fun olderTurnsSkipDuplicates() {
        assertEquals(listOf(0, 1), ChatLogic.olderToAdd(listOf("c", "d"), listOf("a", "b", "c")))
        assertEquals(emptyList<Int>(), ChatLogic.olderToAdd(listOf("a"), listOf("a")))
    }

    @Test fun statusNeverSaysUnknown() {
        assertEquals("CoS · Working", ChatLogic.statusLine("CoS", "working", "working"))
        assertEquals("CoS · Idle", ChatLogic.statusLine("CoS", "idle", "idle"))
        assertEquals("CoS · Waiting on a prompt", ChatLogic.statusLine("CoS", "blocked", "waiting on a prompt"))
        assertEquals("CoS", ChatLogic.statusLine("CoS", "unknown", "unknown"))
        assertEquals("CoS", ChatLogic.statusLine("CoS", "none", "not found on the laptop"))
        assertEquals("CoS · Connected", ChatLogic.statusLine("CoS", "unknown", "connected"))
    }

    @Test fun typingOnlyWhileATurnIsOpen() {
        assertEquals("thinking", ChatLogic.typingWord("1", "thinking"))
        assertEquals("responding", ChatLogic.typingWord("1", "responding"))
        assertEquals("thinking", ChatLogic.typingWord("1", ""))
        assertEquals(null, ChatLogic.typingWord("", "responding"))
        assertEquals(null, ChatLogic.typingWord("0", "thinking"))
    }

    @Test fun inboxEchoDropsTheLeadTheCaptionSays() {
        assertEquals("Trip Planning: You book the 9:40 AM", ChatLogic.inboxEchoText("From Inbox · Trip Planning: You book the 9:40 AM"))
        assertEquals("plain text", ChatLogic.inboxEchoText("plain text"))
    }

    // 1.5.3 (rt-9c5526cba54b): phone messages sit at their own time with an honest state.

    @Test fun pendingNotesNeverSayDelivered() {
        for (state in listOf("queued", "sending", "typed", "checking", "unconfirmed", "expired")) {
            val note = ChatLogic.pendingNote(state)
            org.junit.Assert.assertTrue(state, note.isNotEmpty())
            org.junit.Assert.assertFalse(state, note.contains("Delivered"))
        }
        assertEquals("", ChatLogic.pendingNote("delivered"))
        assertEquals("", ChatLogic.pendingNote(""))
    }

    @Test fun onlyMissingAndExpiredReadAsWarnings() {
        assertEquals(true, ChatLogic.isWarning(ChatLogic.pendingNote("unconfirmed")))
        assertEquals(true, ChatLogic.isWarning(ChatLogic.pendingNote("expired")))
        assertEquals(false, ChatLogic.isWarning(ChatLogic.pendingNote("queued")))
        assertEquals(false, ChatLogic.isWarning(ChatLogic.pendingNote("checking")))
    }

    @Test fun localMessageGoesOnceTheFeedCarriesIt() {
        assertEquals(true, ChatLogic.localStillNeeded(null, emptySet(), null))           // still being sent
        assertEquals(true, ChatLogic.localStillNeeded("a", emptySet(), "queued"))        // feed not caught up
        assertEquals(false, ChatLogic.localStillNeeded("a", setOf("a"), "queued"))       // a turn at its own time
        assertEquals(false, ChatLogic.localStillNeeded("a", emptySet(), "delivered"))    // CoS's own turn shows it
        assertEquals(false, ChatLogic.localStillNeeded("a", emptySet(), "superseded"))
    }

    @Test fun aPendingTurnLeavingTheMiddleRebuilds() {
        // The laptop proves a message: its pending turn goes and CoS's own copy comes later in the list.
        val shown = listOf(e("a"), e("ob-x"), e("b"))
        assertEquals(Plan.Rebuild, ChatLogic.plan(shown, listOf(e("a"), e("b"), e("x-real"))))
    }

    // 1.5.4 (rt-97a6f5354f6b): delete a message that never reached CoS, send a missing one again, never a delivered one.

    @Test fun onlyMessagesThatNeverReachedCosCanBeDeleted() {
        for (state in listOf("queued", "sending", "typed", "checking", "unconfirmed", "expired")) {
            org.junit.Assert.assertTrue(state, ChatLogic.ownActions("abc123def456", state).delete)
        }
        val delivered = ChatLogic.ownActions("", "")
        assertEquals(false, delivered.delete)
        assertEquals(false, delivered.retry)
        assertEquals(ChatLogic.DELIVERED_NOTE, delivered.note)
        assertEquals(false, ChatLogic.ownActions("abc123def456", "delivered").delete)
        assertEquals(false, ChatLogic.ownActions("abc123def456", "deleted").delete)
    }

    @Test fun retryOnlyWhereItCannotSendTwice() {
        assertEquals(true, ChatLogic.ownActions("abc123def456", "unconfirmed").retry)
        assertEquals(true, ChatLogic.ownActions("abc123def456", "expired").retry)
        for (state in listOf("queued", "sending", "typed", "checking")) {
            assertEquals(state, false, ChatLogic.ownActions("abc123def456", state).retry)
        }
        assertEquals("It may already be typed into CoS.", ChatLogic.ownActions("abc123def456", "checking").note)
        assertEquals("", ChatLogic.ownActions("abc123def456", "queued").note)
    }

    @Test fun clearUnsentTakesEveryUnsentMessageAndNothingElse() {
        val turns = listOf("" to "", "a1" to "unconfirmed", "a2" to "queued", "" to "delivered", "a3" to "expired",
            "a4" to "checking", "a5" to "deleted")
        assertEquals(listOf("a1", "a2", "a3", "a4"), ChatLogic.unsentIds(turns))
    }

    @Test fun missingNotesStayWarnings() {
        for (w in ChatLogic.RETRYABLE) org.junit.Assert.assertFalse("its buttons say how (build 40)", ChatLogic.pendingNote(w).contains("Hold it"))
        org.junit.Assert.assertTrue(ChatLogic.isWarning(ChatLogic.pendingNote("unconfirmed")))
        org.junit.Assert.assertTrue(ChatLogic.isWarning(ChatLogic.pendingNote("expired")))
    }

    @Test fun aDeletedLocalMessageGoes() {
        assertEquals(false, ChatLogic.localStillNeeded("a", emptySet(), "deleted"))
    }

    // --- rt-001308af7ada: client ids and the row cap ---------------------------------------------------------------

    @Test fun clientIdIsSixteenHex() {
        val id = ChatLogic.newClientId()
        assertEquals(16, id.length)
        assertTrue(id.all { it in "0123456789abcdef" })
        assertTrue(ChatLogic.newClientId() != id)
    }

    @Test fun sameTextAfterAFailedSendKeepsItsId() {
        assertEquals("abc", ChatLogic.clientIdFor("hello", "hello" to "abc"))
    }

    @Test fun editedTextGetsAFreshId() {
        val id = ChatLogic.clientIdFor("hello there", "hello" to "abc")
        assertTrue(id != "abc" && id.length == 16)
        assertEquals(16, ChatLogic.clientIdFor("x", null).length)
    }

    @Test fun trimKeepsTheNewestRows() {
        assertEquals(0, ChatLogic.trimFront(300, loadedOlder = false))
        assertEquals(50, ChatLogic.trimFront(350, loadedOlder = false))
        assertEquals(0, ChatLogic.trimFront(900, loadedOlder = true))
    }
}
