package app.pmosinbox

/**
 * The menu and the Settings screen (Switchboard 1.9.0; Abhi, Sat Dec 19 2026 ~7:00 PM MYT: "Can you simplify the three
 * dot menu as well as all the settings options"). The menu keeps only what is used day to day: the tab's own items
 * (wmux: text size), Files where the header's Files button is hidden, Refresh and Settings. Everything set once
 * (pairing, battery, notifications, phone feed, the lock, forgetting the laptop) lives on the Settings screen, in a few
 * plain sections with one line each, rarely used and risky items last.
 *
 * Gone as duplicates: Settings' second home in wmux (its gear, now hidden; its theme and language open from Settings),
 * Pair wmux (Pair again takes either QR code), Clear unsent messages (the Held list, and Delete on a held-down message,
 * which offers Delete all when more than one waits), Page up and Page down (a swipe on the pane, or wmux's keys).
 * 1.9.x: the header's three-dot menu itself (a gear for Settings; refresh by pull or a tap on the open tab).
 */
object MenuPlan {
    const val FILES = "Files"
    const val REFRESH = "Refresh"
    const val SETTINGS = "Settings"

    /** The menu's own items, after the tab's. Files only where the header, and its Files button, is hidden. Since
     *  1.9.x only the wmux tab has a menu (its own button), so in practice headerHidden is true. */
    fun items(paired: Boolean, headerHidden: Boolean): List<String> =
        listOfNotNull(FILES.takeIf { paired && headerHidden }, REFRESH.takeIf { paired }, SETTINGS)

    /**
     * 1.9.x (rt-97a3351c23b0; Abhi picked "Drop the three-dot menu on Inbox, CoS and Workers for a gear button, with
     * refresh by pull or by tapping the tab again", Sun Dec 20 2026 MYT): the header has no menu. Its buttons, left to
     * right, are Files and a gear that opens Settings. Refresh is a pull down on the list or chat, or a tap on the tab
     * that is already open. The wmux tab hides the header and keeps its own menu button.
     */
    val HEADER_BUTTONS = listOf(FILES, SETTINGS)

    /** "Ask again after" choices, in minutes. */
    val TIMEOUTS = listOf(0, 1, 5, 15, 60)

    /** A change that weakens the app lock needs the same unlock as the lock: turning it off, or asking less often. */
    fun needsUnlock(lockOn: Boolean, turningOff: Boolean, oldMin: Int, newMin: Int): Boolean =
        lockOn && (turningOff || newMin > oldMin)

    fun timeoutLabel(min: Int): String = when (min) {
        0 -> "Every time"
        1 -> "1 minute"
        60 -> "1 hour"
        else -> "$min minutes"
    }

    fun lockLine(on: Boolean, secure: Boolean): String = when {
        !secure -> "Needs a screen lock on this phone first."
        on -> "On. Fingerprint, face or PIN when Switchboard opens."
        else -> "Off. Fingerprint, face or PIN when Switchboard opens."
    }

    fun batteryLine(exempt: Boolean): String =
        if (exempt) "On. Alerts keep coming with the screen off." else "Off, so alerts may stop. Tap to turn it on."

    fun feedLine(paused: Boolean, apps: Int): String = when {
        paused -> "Paused. Nothing is read."
        apps == 0 -> "Off. Which phone apps' alerts go to the laptop."
        apps == 1 -> "On for 1 app."
        else -> "On for $apps apps."
    }

    fun pairTitle(paired: Boolean): String = if (paired) "Pair again" else "Pair with the laptop"

    fun pairLine(paired: Boolean): String =
        if (paired) "Scan a QR code from the laptop, for Switchboard or for the wmux tab."
        else "Scan the QR code that inbox_server.py pair shows on the laptop."

    /** The one QR scan behind Pair again: what a scanned code is for. */
    enum class Scanned { SWITCHBOARD, WMUX, WMUX_FIRST, OTHER }

    fun scanned(isPairLink: Boolean, wmuxCode: Boolean, paired: Boolean): Scanned = when {
        isPairLink -> Scanned.SWITCHBOARD
        wmuxCode && paired -> Scanned.WMUX
        wmuxCode -> Scanned.WMUX_FIRST
        else -> Scanned.OTHER
    }
}
