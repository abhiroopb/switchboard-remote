package app.pmosinbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which taps go while the list is being refreshed (rt-734e699943a0). Every word here is invented. */
class LiveRuleTest {
    @Test fun ordinaryChoicesGoAtOnce() {
        for (said in listOf("Keep the blue pot", "Hold", "Yes", "Do it later", "The second one", "Skip this week"))
            assertFalse(said, LiveRule.option(said))
    }

    @Test fun whatSendsSpendsOrDeletesWaits() {
        for (said in listOf("Send it", "Go ahead and send it", "Approve once", "Buy the kettle", "Move both to trash", "Cancel the plan", "Publish 9.9.9"))
            assertTrue(said, LiveRule.option(said))
    }

    @Test fun whatAChoiceDoesCountsToo() {
        assertTrue(LiveRule.option("Yes", "", "Sends the invented note to Sam", ""))
        assertFalse(LiveRule.option("Yes", "", "Keeps the blue pot", ""))
    }

    @Test fun aPriceInFrontOfTheVerbStillWaits() {
        assertTrue(LiveRule.option("The yearly plan", "$20 a month: Buy the yearly plan"))
    }

    @Test fun aButtonThatOnlyStartsWorkGoesAtOnce() {
        for (label in listOf("Have a reply drafted", "Make a to-do", "Handled", "Done", "That was me", "Remind me tomorrow", "Got it"))
            assertFalse(label, LiveRule.button(label))
        assertTrue(LiveRule.button("OK to trash"))
    }
}
