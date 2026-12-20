package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.0: the short menu and the Settings screen's lines (Abhi, Sat Dec 19 2026: "simplify the three dot menu"). */
class MenuPlanTest {

    @Test fun headerTabsGetRefreshAndSettingsOnly() {
        // Files already has its own button in the header there.
        assertEquals(listOf("Refresh", "Settings"), MenuPlan.items(paired = true, headerHidden = false))
    }

    @Test fun wmuxTabAlsoGetsFiles() {
        assertEquals(listOf("Files", "Refresh", "Settings"), MenuPlan.items(paired = true, headerHidden = true))
    }

    @Test fun unpairedGetsSettingsOnly() {
        assertEquals(listOf("Settings"), MenuPlan.items(paired = false, headerHidden = false))
        assertEquals(listOf("Settings"), MenuPlan.items(paired = false, headerHidden = true))
    }

    @Test fun setOnceItemsNeverInTheMenu() {
        val all = MenuPlan.items(true, true) + MenuPlan.items(true, false) + MenuPlan.items(false, false)
        for (gone in listOf("Pair again (scan QR)", "Pair wmux (scan its QR)", "Battery: keep running", "Notification settings",
                "Phone feed", "Lock now", "Forget this laptop", "Clear unsent messages", "Page up", "Page down")) {
            assertFalse(gone, gone in all)
        }
    }

    @Test fun headerHasFilesAndAGearOnly() {
        // 1.9.x (Abhi picked "Drop the three-dot menu on Inbox, CoS and Workers for a gear button"): no menu and no
        // Refresh in the header; refresh is a pull down or a tap on the open tab.
        assertEquals(listOf("Files", "Settings"), MenuPlan.HEADER_BUTTONS)
        assertFalse("Refresh" in MenuPlan.HEADER_BUTTONS)
        assertFalse("Menu" in MenuPlan.HEADER_BUTTONS)
    }

    @Test fun oneScanTakesEitherCode() {
        assertEquals(MenuPlan.Scanned.SWITCHBOARD, MenuPlan.scanned(isPairLink = true, wmuxCode = false, paired = true))
        assertEquals(MenuPlan.Scanned.SWITCHBOARD, MenuPlan.scanned(isPairLink = true, wmuxCode = false, paired = false))
        assertEquals(MenuPlan.Scanned.WMUX, MenuPlan.scanned(isPairLink = false, wmuxCode = true, paired = true))
        assertEquals(MenuPlan.Scanned.WMUX_FIRST, MenuPlan.scanned(isPairLink = false, wmuxCode = true, paired = false))
        assertEquals(MenuPlan.Scanned.OTHER, MenuPlan.scanned(isPairLink = false, wmuxCode = false, paired = true))
    }

    @Test fun weakeningTheLockNeedsTheUnlock() {
        assertTrue(MenuPlan.needsUnlock(lockOn = true, turningOff = true, oldMin = 5, newMin = 5))
        assertTrue(MenuPlan.needsUnlock(lockOn = true, turningOff = false, oldMin = 1, newMin = 15))
        assertFalse(MenuPlan.needsUnlock(lockOn = true, turningOff = false, oldMin = 15, newMin = 1))
        assertFalse(MenuPlan.needsUnlock(lockOn = true, turningOff = false, oldMin = 5, newMin = 5))
        assertFalse(MenuPlan.needsUnlock(lockOn = false, turningOff = false, oldMin = 0, newMin = 60))
    }

    @Test fun lines() {
        assertEquals("5 minutes", MenuPlan.timeoutLabel(5))
        assertEquals("Every time", MenuPlan.timeoutLabel(0))
        assertEquals("1 hour", MenuPlan.timeoutLabel(60))
        assertTrue(MenuPlan.batteryLine(false).startsWith("Off"))
        assertEquals("Paused. Nothing is read.", MenuPlan.feedLine(paused = true, apps = 2))
        assertEquals("On for 1 app.", MenuPlan.feedLine(paused = false, apps = 1))
        assertEquals("On for 3 apps.", MenuPlan.feedLine(paused = false, apps = 3))
        assertEquals("Pair again", MenuPlan.pairTitle(true))
        assertEquals("Needs a screen lock on this phone first.", MenuPlan.lockLine(on = false, secure = false))
    }
}
