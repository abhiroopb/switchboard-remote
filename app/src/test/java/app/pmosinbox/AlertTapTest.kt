package app.pmosinbox

import app.pmosinbox.AlertTap.Asked
import app.pmosinbox.AlertTap.Found
import app.pmosinbox.AlertTap.Step
import app.pmosinbox.AlertTap.Where
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertTapTest {
    private fun alert(kind: String, key: String = "", id: Long = 1797143473921L, items: List<Alert> = emptyList()) =
        Alert(id, kind, key, "Title of $kind", "Words", items)

    private val cards = listOf(
        TapTarget.Card("cd:0123456789ab", "", kind = "cos_dialog"),
        TapTarget.Card("q:rt-0123456789ab:q2", "rt-0123456789ab", kind = "question"),
        TapTarget.Card("r:7f3a:evening", "", todoId = "7f3a", kind = "reminder"),
        TapTarget.Card("msg:gmail:0123456789abcdef", "", covers = setOf("n:0123456789", "msg:gmail:0123456789abcdef")),
    )

    @Test fun everyKindGoesSomewhere() {
        assertEquals(Where.CARD, AlertTap.where(alert("question", "task:rt-0123456789ab")))
        assertEquals(Where.CARD, AlertTap.where(alert("cos-dialog", "cd:0123456789ab")))
        assertEquals("a laptop that names no card", Where.CARD, AlertTap.where(alert("cos-dialog")))
        assertEquals(Where.COS, AlertTap.where(alert("cos-draft")))
        assertEquals(Where.COS, AlertTap.where(alert("cos-stuck")))
        assertEquals(Where.COS, AlertTap.where(alert("nudge", AlertTap.COS)))
        assertEquals(Where.WORDS, AlertTap.where(alert("tailscale")))
        assertEquals(Where.WORDS, AlertTap.where(alert("a kind from a later laptop")))
        assertEquals(Where.LIST, AlertTap.where(alert("summary", items = listOf(alert("question")))))
    }

    @Test fun theChoiceCosWaitsOnIsFoundWithAndWithoutItsKey() {
        assertEquals("cd:0123456789ab", TapTarget.find(cards, alert("cos-dialog", "cd:0123456789ab")))
        assertEquals("cd:0123456789ab", TapTarget.find(cards, alert("cos-dialog")))
        assertNull("another choice is never opened for this one", TapTarget.find(cards, alert("cos-dialog", "cd:ffffffffffff")))
        assertNull(TapTarget.find(cards, alert("nudge")))
    }

    @Test fun aCardIsFoundByTaskByTodoAndByWhatItCovers() {
        assertEquals("q:rt-0123456789ab:q2", TapTarget.find(cards, alert("question", "task:rt-0123456789ab")))
        assertEquals("r:7f3a:evening", TapTarget.find(cards, alert("reminder", "todo:7f3a")))
        assertEquals("msg:gmail:0123456789abcdef", TapTarget.find(cards, alert("nudge", "n:0123456789")))
        assertEquals("the ongoing notification names the card itself", "q:rt-0123456789ab:q2",
            TapTarget.find(cards, alert(AlertTap.WAITING, "q:rt-0123456789ab:q2")))
        assertNull(TapTarget.find(cards, alert("reminder", "todo:9999")))
    }

    @Test fun theNewKeysAreKept() {
        for (k in listOf("cd:0123456789ab", "n:0123456789", "todo:7f3a-99", AlertTap.COS)) assertEquals(k, TapTarget.clean(k))
        for (k in listOf("cd:xyz", "n:", "todo:../x", "todo:a b", "tab:wmux")) assertEquals(k, "", TapTarget.clean(k))
    }

    @Test fun aFoldListsEachAlertOnceNewestFirst() {
        val away = alert("summary", id = 5, items = listOf(alert("question", id = 3), alert("nudge", id = 4)))
        val fold = AlertTap.fold(listOf(alert("ruling", id = 9), alert("ruling", id = 9), away, alert("done", id = 6)))
        assertEquals(listOf(9L, 6L, 4L, 3L), fold.items.map { it.id })
        assertEquals(Where.LIST, AlertTap.where(fold))
        assertEquals("one alone opens itself", alert("ruling", id = 9), AlertTap.fold(listOf(alert("ruling", id = 9))))
        assertEquals(AlertTap.MOST, AlertTap.fold((1L..50L).map { alert("done", id = it) }).items.size)
    }

    private fun step(found: Found, asked: Asked = Asked.NOTHING, problem: String = "", age: Long = 1_000, here: Long = 1_000) =
        AlertTap.step(found, asked, problem, age, here)

    @Test fun anOlderCardOfTheSameTaskNeverOpens() {
        val task = alert("blocked", "task:rt-0123456789ab", id = 5_000)
        assertTrue("a saved list may hold an older question of that task", AlertTap.wide(task))
        assertTrue(AlertTap.wide(alert("cos-dialog")))
        assertFalse(AlertTap.wide(alert("question", "q:rt-0123456789ab:q2")))
        assertTrue("closed before the alert", AlertTap.older(task, 4_000))
        assertFalse("closed since", AlertTap.older(task, 6_000))
        assertFalse(AlertTap.older(task, null))
        assertFalse("the very card it names", AlertTap.older(alert("question", "q:rt-0123456789ab:q2", id = 5_000), 4_000))
    }

    @Test fun onlyTheListSentAfterTheTapSettlesIt() {
        assertTrue(AlertTap.settles(saved = false, listAt = 5_000, tappedAt = 5_000))
        assertFalse("in hand from before the tap", AlertTap.settles(saved = false, listAt = 4_999, tappedAt = 5_000))
        assertFalse(AlertTap.settles(saved = true, listAt = 9_000, tappedAt = 5_000))
    }

    @Test fun twoAlertsThatShareAnIdBothStay() {
        val a = alert("nudge", "n:0123456789", id = 9)
        val b = alert("nudge", "n:abcdef0123", id = 9)
        assertEquals(listOf(a, b), AlertTap.fold(listOf(a, b, a)).items)
    }

    @Test fun yesterdaysReminderNeverOpensForTodays() {
        val old = TapTarget.Card("r:7f3a:mon", "", todoId = "7f3a", closedAt = 4_000)
        val new = TapTarget.Card("r:7f3a:tue", "", todoId = "7f3a")
        val a = alert("reminder", "todo:7f3a", id = 5_000)
        assertNull(TapTarget.find(listOf(old), a))
        assertEquals("r:7f3a:tue", TapTarget.find(listOf(old, new), a))
        assertEquals("named exactly, a settled one opens with what happened", "r:7f3a:mon",
            TapTarget.find(listOf(old, new), alert("reminder", "r:7f3a:mon", id = 5_000)))
    }

    @Test fun onlyAnAlertThatHoldsACodeStaysOutOfScreenshots() {
        for (a in listOf(alert("cos-dialog"), alert("question", "o:cd-0123456789"), alert("nudge", "msg:gmail:0123456789abcdef"),
                alert("done", "d:task:rt-0123456789ab").copy(title = "The code review is done", body = "3 findings")))
            assertFalse(a.kind, AlertTap.private(alert("fold", items = listOf(alert("done"), a))))
        for (body in listOf("Enter code 4821-77 on the TV", "Your PIN is 9034", "Code: KX7Q2", "code 482 913"))
            assertTrue(body, AlertTap.private(alert("fold", items = listOf(alert("question").copy(body = body)))))
    }

    @Test fun loadingIsNeverCalledSettled() {
        assertEquals(Step.LOADING, step(Found.UNKNOWN, Asked.NO))
        assertEquals(Step.SLOW, step(Found.UNKNOWN, Asked.NO, here = AlertTap.SLOW_MS))
        assertEquals(Step.LOADING, step(Found.ABSENT, Asked.WAITING, age = 9_999_999))
    }

    @Test fun aCardNewerThanTheListIsOnItsWay() {
        // Dec 23 2026: the alert came at 11:31:29, and the list was still the one from before it.
        assertEquals(Step.LOOKING, step(Found.ABSENT, age = 40_000))
        assertEquals(Step.SETTLED, step(Found.ABSENT, age = AlertTap.FRESH_MS))
        assertEquals("a phone clock that runs behind", Step.SETTLED, step(Found.ABSENT, age = -60_000, here = AlertTap.LOOK_MS))
        assertEquals(Long.MAX_VALUE, AlertTap.age(alert(AlertTap.WAITING, "q:x", id = 100), 200))
        assertEquals(100L, AlertTap.age(alert("question", id = 100), 200))
    }

    @Test fun aFailedLoadSaysSoAndOffersAnotherTry() {
        assertEquals(Step.FAILED, step(Found.UNKNOWN, Asked.NO, problem = "The laptop is out of reach."))
        assertTrue(AlertTap.canRetry(Step.FAILED))
        assertFalse(AlertTap.canRetry(Step.SETTLED))
        assertTrue(AlertTap.line(Step.FAILED, alert("question"), "The laptop is out of reach.").contains("out of reach"))
        assertEquals("a card on the saved list opens with no laptop", Step.OPENED, step(Found.OPENED, problem = "No network"))
    }

    @Test fun everyStepButOpenedHasWords() {
        for (s in Step.values()) for (key in listOf("", "cd:0123456789ab", "n:0123456789", "todo:7f3a", "task:rt-0123456789ab", "al:5",
            "msg:gmail:0123456789abcdef", "o:cd-0123456789", "quiet:briefing:2030-06-11:am")) {
            assertEquals("$s $key", s == Step.OPENED, AlertTap.line(s, alert("cos-dialog", key), "").isEmpty())
        }
    }
}
