package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Later by month, Handled by day, and what the bottom bar holds (2.0.0). */
class ListGroupsTest {
    private val zone = ZoneId.of("Etc/GMT-8")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = ZonedDateTime.of(y, m, d, h, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val now = at(2030, 12, 22)

    @Test fun laterGoesByMonthWithNoDateLast() {
        val got = ListGroups.months(listOf("none" to 0L, "feb" to at(2031, 2, 1), "dec" to at(2030, 12, 31, 23), "late" to at(2030, 11, 2), "dec2" to at(2030, 12, 30)), now, zone) { it.second }
        assertEquals(listOf("December", "February 2031", "No date"), got.map { it.first })
        assertEquals("a date gone by sits in this month, and the laptop's order stays", listOf("dec", "late", "dec2"), got[0].second.map { it.first })
        assertTrue(ListGroups.months(emptyList<Long>(), now, zone) { it }.isEmpty())
    }

    @Test fun handledGoesByDayInTheZoneOfThePhone() {
        val got = ListGroups.days(listOf(now + 60_000, at(2030, 12, 22, 0), at(2030, 12, 21, 23), at(2030, 12, 16), at(2029, 12, 30), 0L), now, zone) { it }
        assertEquals(listOf("Today", "Yesterday", "Monday, Dec 16", "Sunday, Dec 30, 2029", "Earlier"), got.map { it.first })
        assertEquals(2, got[0].second.size)
    }

    @Test fun labelsShrinkTogetherUntilTheLongestFits() {
        assertEquals("five places had room to spare", 12f, BarPlan.labelSize(12f, 60f, 78f, 9f), 0f)
        assertEquals(11f, BarPlan.labelSize(12f, 60f, 55f, 9f), 0.01f)
        assertEquals("never too small to read", 9f, BarPlan.labelSize(12f, 60f, 20f, 9f), 0f)
        assertEquals("no labels yet", 12f, BarPlan.labelSize(12f, 0f, 0f, 9f), 0f)
    }

    @Test fun theBarHoldsFiveAndMoreHoldsTheRest() {
        for (today in listOf(true, false)) assertTrue(BarPlan.ids(today).distinct().size.let { it == BarPlan.ids(today).size && it <= 5 })
        val every = with(MainActivity) { listOf(TAB_INBOX, TAB_NUDGES, TAB_COS, TAB_WORKERS, TAB_WMUX, TAB_LATER, TAB_HANDLED, TAB_WORKING) }
        // Later has the place Working on had. Material's bar throws on a sixth.
        assertEquals(with(MainActivity) { listOf(TAB_INBOX, TAB_LATER, TAB_HANDLED, TAB_COS, BarPlan.MORE) }, BarPlan.ids(true))
        assertTrue("nothing is in both places", BarPlan.MORE_TABS.none { it in BarPlan.ids(true) })
        assertEquals("a link or a kept last tab lights Later's own place", MainActivity.TAB_LATER, BarPlan.lit(MainActivity.TAB_LATER, today = true))
        assertEquals("a last tab kept by the version before still opens Later", 5, MainActivity.TAB_LATER)
        assertEquals("no other tab changed its number", listOf(0, 1, 2, 3, 4, 5, 6, 7), every.sorted())
        assertFalse(BarPlan.reachable(MainActivity.TAB_WORKING, today = false))
        assertEquals("Working on is first in More, and lights it", MainActivity.TAB_WORKING, BarPlan.MORE_TABS.first())
        assertEquals(BarPlan.MORE, BarPlan.lit(MainActivity.TAB_WORKING, today = true))
        assertEquals("a last tab kept by the version before still opens Working on", 7, MainActivity.TAB_WORKING)
        assertTrue(BarPlan.reachable(MainActivity.TAB_WORKING, today = true))
        for (t in every) assertTrue("$t has a way in", t in BarPlan.ids(true) || t in BarPlan.MORE_TABS)
        assertEquals(BarPlan.MORE, BarPlan.lit(MainActivity.TAB_WMUX, today = true))
        assertEquals(MainActivity.TAB_WMUX, BarPlan.lit(MainActivity.TAB_WMUX, today = false))
        assertFalse("the new page's faces go with it", BarPlan.reachable(MainActivity.TAB_LATER, today = false))
        assertTrue(BarPlan.reachable(MainActivity.TAB_WORKERS, today = false))
    }

    @Test fun aHandledRowSaysHandledAloud() {
        assertEquals("Lamp ordered. Filed in Orders. Handled.",
            TodayLogic.spoken(TodayLogic.Row("a", TodayLogic.Tier.HANDLED, title = "Lamp ordered"), "Filed in Orders"))
    }

    @Test fun theHandledRequestCarriesHisWordsSafely() {
        assertEquals("/api/today/handled?stacked=1&offset=50&n=50&search=fern+%26+kettle", TodayApi.handled(50, 50, "fern & kettle"))
    }

    @Test fun aHeadingCountsWhatTheLaptopSaysAndNewSinceYouLookedNeverShowsTwice() {
        assertEquals("an older laptop sends none", 7, ListGroups.count(-1, 7))
        assertEquals("the group is longer than the page", 63, ListGroups.count(63, 50))
        assertEquals("0 draws no count", 0, ListGroups.count(0, 50))
        assertTrue(ListGroups.ownNew(listOf("", " ")))
        assertFalse(ListGroups.ownNew(listOf("", "New since you looked")))
    }

    /** CoS, Thu Dec 24 2026: both pages can be regrouped from the laptop, and look as before when it names no group. */
    @Test fun theLaptopsOwnHeadingsComeFirstAndTheRestKeepTheirDays() {
        data class R(val id: String, val heading: String = "", val closed: Boolean = false)
        fun parts(vararg r: R) = ListGroups.parts(r.toList(), { it.heading }, { it.closed }) { rest -> if (rest.isEmpty()) emptyList() else listOf("Today" to rest) }
        val plain = parts(R("a"), R("b"))
        assertEquals(listOf("Today"), plain.map { it.name })
        assertEquals(listOf(false, false), listOf(plain[0].named, plain[0].collapsed))
        val mixed = parts(R("a"), R("b", "Waiting on others", closed = true), R("c", "At home"), R("d", " Waiting on others "), R("e", "  "))
        assertEquals(listOf("Waiting on others", "At home", "Today"), mixed.map { it.name })
        assertEquals(listOf("b", "d"), mixed[0].rows.map { it.id })
        assertEquals(listOf(true, false, false), mixed.map { it.collapsed })
        assertEquals(listOf("a", "e"), mixed[2].rows.map { it.id })
        assertEquals(emptyList<String>(), parts().map { it.name })
    }
}
