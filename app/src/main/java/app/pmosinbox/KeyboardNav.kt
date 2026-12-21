package app.pmosinbox

/**
 * The bottom nav while he types (1.9.3, rt-ef5d52d82608; Abhi, Mon Dec 21 2026 9:52 AM MYT, of the CoS tab: "It's
 * taking up space"). Pure logic, unit-tested; MainActivity applies it from the window insets.
 *
 * On a phone the nav hides while the keyboard is up, so the chat and the composer keep that height, and comes back
 * when it goes down. The tablet's side rail never takes height, so it stays.
 */
object KeyboardNav {
    fun visible(home: Boolean, keyboardUp: Boolean, tablet: Boolean): Boolean = home && (tablet || !keyboardUp)

    /** The keyboard counts as up only when it takes real height: a hardware keyboard's thin bar does not. */
    fun keyboardUp(imeBottom: Int, navBarBottom: Int, minPx: Int): Boolean = imeBottom - navBarBottom > minPx
}
