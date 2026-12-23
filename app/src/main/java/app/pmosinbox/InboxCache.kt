package app.pmosinbox

/**
 * The Inbox at once on open, and a lighter list (1.8.2, rt-ce20684405ea; Abhi on plane Wi-Fi, Sat Dec 12 2026: "inbox
 * is very slow. I can see a notification but it isn't loading").
 *
 * - The last Inbox this device drew is kept in app storage (backups and device transfer are off for the whole app) and
 *   shown dimmed the moment the tab opens, under a "Refreshing" line, until the laptop's live list replaces it. Sends,
 *   swipes and Done wait for the live list: a card shown from the saved copy may already be settled.
 * - The list is asked for with `lite=1`: each card carries what the list draws (headline, options, a short body), and a
 *   card the laptop cut says `"lite": true`. Opening one fetches it whole from /api/inbox/card. A laptop before
 *   protocol 14 ignores lite=1 and sends whole cards, which never need a fetch.
 * - 1.8.3 (rt-7b29b5cd6c1b) adds `details=1` to both: a worker question's background comes apart from the question, as
 *   `details`, drawn behind a collapsed Details on its page. A laptop before protocol 15 ignores it.
 *
 * Pure logic, so it is unit-tested without Android.
 */
object InboxCache {
    const val FILE = "inbox-cache.json"
    /** 1.9.1 (rt-f60e87695a0f) adds `groups=1`: Done comes with each card's `read_group` and the `read` list. */
    /** 1.9.2 (rt-ae8edcee21a6) adds `tabs=1`: the overview places every card in one of five tabs, Do later included.
     *  1.9.3 (rt-ef5d52d82608) adds `tabs3=1`: three tabs that fit a Pixel. A laptop without them sends the five. */
    const val FEED = "/api/inbox?lite=1&details=1&brief=1&groups=1&tabs=1&tabs3=1"
    /** A saved list older than this is not shown: a week-old Inbox misleads more than "Loading…" helps. */
    const val MAX_AGE_MS = 3L * 24 * 3600 * 1000

    /** The saved file: when the list was drawn (epoch ms), a newline, then the list as the laptop sent it. */
    fun encode(at: Long, json: String): String = "$at\n$json"

    /** The Workers lists, kept the same way (1.8.2, rt-8bb0f835075c) and shown dimmed on open while /api/workers
     *  answers. */
    const val WORKERS_FILE = "workers-cache.json"
    /** Workers go stale faster than the Inbox: a day, as the laptop's own kept copy (rt-a429e471581c). */
    const val WORKERS_MAX_AGE_MS = 24L * 3600 * 1000

    /** (when it was drawn, the list's text), or null for a file that is damaged, from the future, or too old. */
    fun decode(text: String?, now: Long, maxAgeMs: Long = MAX_AGE_MS): Pair<Long, String>? {
        if (text.isNullOrEmpty()) return null
        val nl = text.indexOf('\n')
        if (nl <= 0) return null
        val at = text.substring(0, nl).toLongOrNull() ?: return null
        val body = text.substring(nl + 1)
        if (!body.startsWith("{") || at > now + 60_000 || now - at > maxAgeMs) return null
        return at to body
    }

    /** The line over the saved list while the live one loads. `time` is already formatted for the device. */
    fun refreshingLine(time: String): String =
        if (time.isBlank()) "Refreshing. This is the list from your last visit." else "Refreshing. This is the list from $time."

    /** What a send, swipe or Done says while only the saved list is up. */
    const val WAIT_FOR_LIVE = "Refreshing the list first. Try again in a moment."

    /** The card route for one key. */
    fun cardPath(key: String): String = "/api/inbox/card?details=1&brief=1&key=" + java.net.URLEncoder.encode(key, "UTF-8")

    /** Whether an opened card must be fetched whole: the list cut it, and no whole copy of this version is here yet. */
    fun needsWhole(cut: Boolean, wholeVersion: String?, version: String): Boolean = cut && wholeVersion != version

    /** Every list saved on this device (Inbox, CoS and Workers, with a save in flight), for Forget, a revoke on the
     *  laptop and a new pairing (security review: an old laptop's list must never draw after any of them). */
    // Each .tmp before its list: a save renaming one into place mid-clear then finds its list deleted after it.
    /** What the notifications still up say (InboxWatchService.recent). */
    const val ALERTS_FILE = "alerts-cache.json"
    val SAVED = listOf(ALERTS_FILE, "$FILE.tmp", FILE, "${TodayApi.FILE}.tmp", TodayApi.FILE, "cos-cache.json.tmp", "cos-cache.json", "$WORKERS_FILE.tmp", WORKERS_FILE)

    fun clearSaved(dir: java.io.File) {
        for (name in SAVED) java.io.File(dir, name).delete()
    }

    /** The line under a cut card's text on its open page. */
    fun wholeLine(failed: Boolean): String =
        if (failed) "Shortened card: the full text did not load. Tap to try again." else "Loading the full card…"
}
