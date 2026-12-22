package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Later by month, Handled by day, and what the bottom bar holds (2.0.0). */
class ListGroupsTest {
    private val zone = ZoneId.of("Asia/Kuala_Lumpur")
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

    @Test fun theBarHoldsFiveAndMoreHoldsTheRest() {
        for (today in listOf(true, false)) assertEquals(5, BarPlan.ids(today).distinct().size)
        val every = with(MainActivity) { listOf(TAB_INBOX, TAB_NUDGES, TAB_COS, TAB_WORKERS, TAB_WMUX, TAB_LATER, TAB_HANDLED) }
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
        assertEquals("/api/today/handled?offset=50&n=50&search=fern+%26+kettle", TodayApi.handled(50, 50, "fern & kettle"))
    }
}
