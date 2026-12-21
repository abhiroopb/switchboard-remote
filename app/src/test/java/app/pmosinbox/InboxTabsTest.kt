package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 1.9.2 Inbox tabs (rt-ae8edcee21a6). Invented data only. */
class InboxTabsTest {

    @Test fun fiveTabsInOrderOpeningOnAction() {
        assertEquals(listOf("action", "to_read", "coming", "do_later", "other"), InboxTabs.ORDER)
        assertEquals("read", InboxTabs.ovId("to_read"))   // the laptop's id, apart from the older Read list's "read"
        assertEquals("coming", InboxTabs.ovId("coming"))
        assertEquals("action", InboxTabs.settle(""))
        assertEquals("action", InboxTabs.settle("needs"))   // a 1.9.1 segment id lands on Action
        assertEquals("do_later", InboxTabs.settle("do_later"))
        assertEquals("read_list", InboxTabs.settle("read_list"))
        assertEquals(listOf("Action", "To read", "Coming up", "Do later", "Other"), InboxTabs.ORDER.map { InboxTabs.LABELS[it] })
    }

    @Test fun tabsOnlyWhenTheLaptopSendsThem() {
        assertTrue(InboxTabs.isTabs(true, listOf("action", "read", "coming", "do_later", "other")))
        assertFalse(InboxTabs.isTabs(false, listOf("action", "read", "coming", "do_later", "other")))
        assertFalse(InboxTabs.isTabs(true, listOf("action", "read", "coming", "other")))   // a 1.9.1 overview
    }

    @Test fun listsFromOtherGoBackToOther() {
        assertEquals("other", InboxTabs.parentOf("read_list"))
        assertEquals("other", InboxTabs.parentOf("todo_list"))
        assertEquals("coming", InboxTabs.parentOf("coming"))
        assertEquals("action", InboxTabs.parentOf("dismissed"))
    }

    @Test fun chipShowsCountAndDueOnDoLater() {
        assertEquals("Action · 3", InboxTabs.chip("Action", 3, large = false))
        assertEquals("Action\n3", InboxTabs.chip("Action", 3, large = true))
        assertEquals("Do later · 2 (1 due)", InboxTabs.chip("Do later", 2, large = false, due = 1))
        assertEquals("Do later\n2 (1 due)", InboxTabs.chip("Do later", 2, large = true, due = 1))
    }

    @Test fun talkBackNamesTabPosition() {
        assertEquals("Action, 3 cards, tab 1 of 5", InboxTabs.spoken("Action", 3, 0))
        assertEquals("To read, 1 card, tab 2 of 5", InboxTabs.spoken("To read", 1, 1))
        assertEquals("Do later, 2 cards, 1 due, tab 4 of 5", InboxTabs.spoken("Do later", 2, 3, due = 1))
        assertEquals("Other, nothing here", InboxTabs.spoken("Other", 0))
    }

    @Test fun sendLinesSayWhatTheButtonDoes() {
        assertEquals("Dismissing: Renew the car registration",
            InboxTabs.sendLine("dismiss", "Dismiss", "Renew the car registration.", "todo", "Car"))
        assertEquals("Moving to Do later: Compare two plans", InboxTabs.sendLine("do_later", "Do later", "Compare two plans", "report", "Trip"))
        assertEquals("Back to the Inbox: Compare two plans", InboxTabs.sendLine("undo_later", "Back to the Inbox", "Compare two plans", "report", "Trip"))
        assertEquals("Marking done: Return the charger", InboxTabs.sendLine("done", "Done", "Return the charger", "todo", "Returns"))
        assertEquals("Done: Tablet photo sync", InboxTabs.sendLine("done", "Done", "Tablet photo sync", "report", "Phone"))
        assertEquals("Done: Phone", InboxTabs.sendLine("done", "Done", "", "report", "Phone"))
        assertEquals("Sending to Trip: Approve", InboxTabs.sendLine("approve", "Approve", "x", "purchase", "Trip"))
    }

    @Test fun linkLineIsTheFirstLineOnlyWhenItIsAllLinks() {
        assertEquals("[See the 3 images](/view?ref=a.html) · [Open the note](/view?ref=b.md)",
            InboxTabs.linkLine("[See the 3 images](/view?ref=a.html) · [Open the note](/view?ref=b.md)\n\nIt runs nightly."))
        assertEquals("[Open the plan](/file?ref=p.pdf)", InboxTabs.linkLine("  [Open the plan](/file?ref=p.pdf)"))
        // Only the laptop's own pages open from the list (security review): anything else stays on the open page.
        assertEquals("", InboxTabs.linkLine("[Open the plan](https://example.com/p)"))
        assertEquals("", InboxTabs.linkLine("[See it](/view?ref=a.html) · [Elsewhere](https://example.com/x)"))
        assertEquals("", InboxTabs.linkLine("[Run](javascript:alert(1))"))
        assertEquals("", InboxTabs.linkLine("It runs nightly. [Open the note](/view?ref=b.md)"))
        assertEquals("", InboxTabs.linkLine("**What happened:** a fix"))
        assertEquals("", InboxTabs.linkLine(""))
    }

    @Test fun movedLine() {
        assertEquals("Moved here Dec 19, 4:10 PM", InboxTabs.movedLine("Dec 19, 4:10 PM"))
        assertEquals("", InboxTabs.movedLine(""))
    }

    @Test fun otherGroupsInOrderWithHistoryLast() {
        val lines = listOf(
            InboxTabs.Group("later", "Later to-dos", 4, "A later date"),
            InboxTabs.Group("fyi", "Upkeep", 5, "Done with nothing to read"),
            InboxTabs.Group("answers", "Answers sent", 2, "2 in the last day"),
            InboxTabs.Group("waiting", "Waiting on others", 0, ""),
            InboxTabs.Group("workers", "Workers", 3, "2 running, 1 queued"),
        )
        val out = InboxTabs.otherGroups(lines, dismissed = 2, read = 3)
        assertEquals(listOf("fyi", "workers", "later", "answers", "dismissed", "read"), out.map { it.id })
        assertTrue(InboxTabs.otherGroups(emptyList(), 0, 0).isEmpty())
    }

    @Test fun countInLaptopLine() {
        assertEquals(5, InboxTabs.countIn("5 done with nothing to read"))
        assertEquals(1, InboxTabs.countIn("Waiting"))
    }

    @Test fun everyTabHasAnEmptyLine() {
        for (tab in InboxTabs.ORDER + listOf("read_list", "todo_list")) {
            val (title, line) = InboxTabs.empty(tab)
            assertTrue(title.isNotBlank() && line.isNotBlank())
        }
        assertEquals("Nothing saved for later", InboxTabs.empty("do_later").first)
    }

    // 1.9.3 (rt-ef5d52d82608; Abhi: "The tabs don't fit"): three tabs that share the row.
    @Test fun threeTabsWhenTheLaptopSendsThem() {
        assertTrue(InboxTabs.isTabs3(true, listOf("action", "read", "later", "other")))
        assertFalse(InboxTabs.isTabs3(false, listOf("action", "read", "later", "other")))
        assertFalse(InboxTabs.isTabs3(true, listOf("action", "read", "coming", "do_later", "other")))
        assertEquals(listOf("action", "to_read", "later"), InboxTabs.order(true))
        assertEquals(InboxTabs.ORDER, InboxTabs.order(false))
        assertEquals("Later", InboxTabs.LABELS[InboxTabs.LATER_ALL])
    }

    @Test fun aTabFromTheOtherLayoutLandsOnItsNearest() {
        assertEquals(InboxTabs.LATER_ALL, InboxTabs.settle(InboxTabs.COMING, three = true))
        assertEquals(InboxTabs.LATER_ALL, InboxTabs.settle(InboxTabs.LATER, three = true))
        assertEquals(InboxTabs.READ, InboxTabs.settle(InboxTabs.OTHER, three = true))
        assertEquals(InboxTabs.LATER_ALL, InboxTabs.settle(InboxTabs.TODO_LIST, three = true))
        assertEquals(InboxTabs.READ_LIST, InboxTabs.settle(InboxTabs.READ_LIST, three = true))
        assertEquals(InboxTabs.COMING, InboxTabs.settle(InboxTabs.LATER_ALL))
        assertEquals(InboxTabs.ACTION, InboxTabs.settle("nonsense", three = true))
    }

    @Test fun readOpensFromToReadAndGoesBackThere() {
        assertEquals(InboxTabs.READ, InboxTabs.parentOf(InboxTabs.READ_LIST, three = true))
        assertEquals(InboxTabs.OTHER, InboxTabs.parentOf(InboxTabs.READ_LIST))
        assertEquals("Back to To read", InboxTabs.backTo(true))
        assertEquals("Back to Other", InboxTabs.backTo(false))
        assertEquals("Later, 24 cards, tab 3 of 3", InboxTabs.spoken("Later", 24, 2, of = 3))
    }

    @Test fun laterFoldsInOrderWithWaitingLast() {
        assertEquals(listOf("after", "nodate", "saved", "waiting"), InboxTabs.LATER_FOLDS)
        val (title, line) = InboxTabs.empty(InboxTabs.LATER_ALL)
        assertEquals("Nothing for later", title)
        assertTrue(line.contains("Add one below"))
    }
}
