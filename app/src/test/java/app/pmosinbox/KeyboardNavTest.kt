package app.pmosinbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardNavTest {
    @Test fun phoneNavHidesWhileTheKeyboardIsUp() {
        assertFalse(KeyboardNav.visible(home = true, keyboardUp = true, tablet = false))
        assertTrue(KeyboardNav.visible(home = true, keyboardUp = false, tablet = false))
    }

    @Test fun tabletRailStaysAndSetupNeverShowsIt() {
        assertTrue(KeyboardNav.visible(home = true, keyboardUp = true, tablet = true))
        assertFalse(KeyboardNav.visible(home = false, keyboardUp = false, tablet = false))
    }

    @Test fun aThinKeyboardBarDoesNotCount() {
        assertFalse(KeyboardNav.keyboardUp(imeBottom = 140, navBarBottom = 120, minPx = 100))
        assertTrue(KeyboardNav.keyboardUp(imeBottom = 900, navBarBottom = 120, minPx = 100))
        assertFalse(KeyboardNav.keyboardUp(imeBottom = 0, navBarBottom = 120, minPx = 100))
    }
}
