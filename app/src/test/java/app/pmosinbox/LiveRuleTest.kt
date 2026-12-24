package app.pmosinbox

import app.pmosinbox.LiveRule.Card
import app.pmosinbox.LiveRule.Choice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which taps go while the list is being refreshed (rt-734e699943a0). Every word here is invented. */
class LiveRuleTest {
    private fun choice(id: String, label: String, vararg says: String) = Choice(id, label, listOf(label) + says)
    private fun card(vararg options: Choice, whole: Boolean = false, actions: List<Choice> = emptyList()) = Card(whole, options.toList(), actions)
    private val plain = card(choice("a", "Keep the blue pot"), choice("b", "Hold"), actions = listOf(choice("reply", "Have a reply drafted")))

    @Test fun ordinaryChoicesGoAtOnce() {
        for (said in listOf("Keep the blue pot", "Hold", "Yes", "Do it later", "The second one", "Skip this week"))
            assertFalse(said, LiveRule.waits(card(choice("a", said)), letter = "a"))
        assertFalse(LiveRule.waits(plain, action = "reply"))
        assertFalse(LiveRule.waits(plain, text = "The green one, please"))
        assertFalse(LiveRule.marks(plain, listOf("Make a to-do", "Got it")))
    }

    @Test fun whatSendsSpendsOrDeletesWaitsAndSaysSo() {
        for (said in listOf("Send it", "Go ahead and send it", "Approve once", "Buy the kettle", "Move both to trash", "Cancel the plan", "Publish 9.9.9", "Allow")) {
            val c = card(choice("a", "Hold"), choice("b", said))
            assertTrue(said, LiveRule.waits(c, letter = "b"))
            assertFalse(said, LiveRule.waits(c, letter = "a"))
            assertTrue(said, LiveRule.waits(c, text = "The other way round"))
            assertTrue(said, LiveRule.marks(c, emptyList()))
        }
    }

    @Test fun whatAChoiceDoesCountsToo() {
        for (does in listOf("Sends the invented note to Sam", "Publishes 9.9.9", "Trashes both", "Replies to Sam", "Presses Yes on the prompt"))
            assertTrue(does, LiveRule.waits(card(choice("a", "Yes", "", does)), letter = "a"))
        assertFalse(LiveRule.waits(card(choice("a", "Yes", "", "Keeps the blue pot")), letter = "a"))
    }

    /** Security review. Wrong impl: an option with no outcome line shows its body, and the rule never reads it. */
    @Test fun itIsJudgedByTheWordsHeIsShown() {
        fun waits(outcome: String, body: String) = LiveRule.waits(card(Choice("a", "Yes", LiveRule.words("Yes", "", outcome, "", body))), letter = "a")
        assertTrue(waits("", "Sends the invented note to Sam"))
        assertTrue(waits("Sends it", ""))
        assertFalse(waits("Keeps the blue pot", "The long text about an order, folded away"))
    }

    @Test fun aPriceInFrontOfTheVerbStillWaits() {
        assertTrue(LiveRule.waits(card(choice("a", "The yearly plan", "$20 a month: Buy the yearly plan")), letter = "a"))
    }

    @Test fun anApprovalOrACodeCardWaitsWhole() {
        val c = card(choice("a", "Hold"), whole = true)
        assertTrue(LiveRule.waits(c, letter = "a"))
        assertTrue(LiveRule.waits(c, action = "done"))
        assertTrue(LiveRule.waits(c, text = "Hello"))
        assertTrue(LiveRule.waits(c))
        assertTrue(LiveRule.marks(c, emptyList()))
    }

    @Test fun oneItCannotJudgeWaits() {
        assertTrue(LiveRule.waits(plain, letter = "c"))
        assertTrue(LiveRule.waits(plain, action = "something_new"))
        for (id in listOf("done", "dismiss", "do_later", "later_v7", "mark_read")) assertFalse(id, LiveRule.waits(plain, action = id))
    }

    /** The laptop makes a card's one option a button, and "Go ahead" is its name when it has none of its own. */
    @Test fun aLoneOptionIsJudgedAsTheOptionItIs() {
        for ((label, does) in listOf("Go ahead" to "Starts it", "Confirm the booking" to "Books the table.", "Yes" to "Buys the kettle.")) {
            val c = card(actions = listOf(choice("only_option", label, does)))
            assertTrue(label, LiveRule.waits(c, action = "only_option"))
            assertTrue(label, LiveRule.marks(c, emptyList()))
        }
        val away = card(actions = listOf(choice("dismiss", "Dismiss", "Removes it from the list")))
        assertFalse(LiveRule.waits(away, action = "dismiss"))
        assertFalse(LiveRule.marks(away, emptyList()))
    }

    @Test fun wordsThatAskForASendWait() {
        assertTrue(LiveRule.waits(plain, text = "send it Friday"))
        assertEquals(false, LiveRule.waits(plain))       // a clear posts nothing to judge
    }

    @Test fun aButtonThatOnlyStartsWorkGoesAtOnce() {
        for (label in listOf("Have a reply drafted", "Make a to-do", "Handled", "Done", "That was me", "Remind me tomorrow", "Got it"))
            assertFalse(label, LiveRule.button(label))
        assertTrue(LiveRule.button("OK to trash"))
        assertTrue(LiveRule.marks(plain, listOf("OK to trash")))
    }
}
