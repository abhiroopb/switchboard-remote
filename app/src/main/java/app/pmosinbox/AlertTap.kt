package app.pmosinbox

/**
 * What a tap on a notification opens (2.0.0, rt-8bc4d183cd7d). On Wed Dec 23 2026 a tapped one opened an empty Inbox.
 *
 * That alert was "CoS is waiting on a choice". It named no card, so the tap only opened the Inbox. Now every notification
 * carries its own words, and a tap opens its card, the CoS chat, a list of what a fold holds, or a page with the alert's
 * words that says why there is no card. Pure, so it is unit tested. AlertScreen draws it.
 */
data class Alert(
    /** The laptop's event id: the time it was written, in ms. */
    val id: Long,
    val kind: String,
    /** The card it is about (TapTarget), or "". */
    val key: String,
    val title: String,
    val body: String,
    /** What a fold, or "9 more while you were away", stands for. */
    val items: List<Alert> = emptyList(),
)

object AlertTap {
    enum class Where { CARD, COS, LIST, WORDS }

    /** The key of an alert about the CoS chat itself. */
    const val COS = "tab:cos"
    const val DIALOG = "cos-dialog"
    /** The ongoing notification's one question. It was on the list already, so a missing card has left it. */
    const val WAITING = "waiting"
    private val COS_KINDS = setOf("cos-stuck", "cos-draft")

    fun where(a: Alert): Where = when {
        a.items.isNotEmpty() -> Where.LIST
        a.key == COS || a.key.isEmpty() && a.kind in COS_KINDS -> Where.COS
        a.key.isNotEmpty() || a.kind == DIALOG -> Where.CARD   // a laptop that names no card for it: found by its kind
        else -> Where.WORDS
    }

    const val MOST = 20

    /** What a fold opens: its alerts, newest first, each once, with what "9 more" stands for in its place. One alone opens
     *  itself. */
    fun fold(all: List<Alert>): Alert {
        val rows = all.flatMap { it.items.ifEmpty { listOf(it) } }.distinctBy { it.id to it.key }.sortedByDescending { it.id }.take(MOST)
        return rows.singleOrNull() ?: Alert(rows.firstOrNull()?.id ?: 0L, "fold", "", "${rows.size} alerts", "", rows)
    }

    /** What the page's list says about the card. UNKNOWN: no list straight from the laptop yet. */
    enum class Found { OPENED, ANSWERED, ABSENT, UNKNOWN }

    /** Whether the laptop was asked for the card by name, which finds one that is settled. */
    enum class Asked { NO, WAITING, NOTHING }

    enum class Step { OPENED, ANSWERED, LOADING, SLOW, LOOKING, SETTLED, FAILED }

    /** A list can be older than the alert: on Dec 23 the laptop took 14 to 42 seconds to rebuild it. Until then a missing
     *  card is on its way, not settled. */
    const val FRESH_MS = 120_000L
    const val LOOK_MS = 90_000L
    const val SLOW_MS = 12_000L

    /** It names a task, a to-do or nothing, so it fits more than one card: an older one of the same task must never open
     *  for it. Only a live list may answer, and never a card that closed before the alert was sent. */
    fun wide(a: Alert): Boolean = a.key.isEmpty() || a.key.startsWith("task:") || a.key.startsWith("todo:")
    /** Whether the list may say that a card is not on it, or answer for a wide key: one straight from the laptop, sent
     *  after the tap. The one in hand can be a minute older than the alert. Both times are since the phone started. */
    fun settles(saved: Boolean, listAt: Long, tappedAt: Long): Boolean = !saved && listAt >= tappedAt
    fun older(a: Alert, closedAt: Long?): Boolean = wide(a) && closedAt != null && closedAt < a.id

    /** Its words stay out of screenshots, as its card does: an approval, an email, or what CoS asks to do. */
    fun private(a: Alert): Boolean = a.kind == DIALOG || listOf("cd:", "o:", "msg:").any { a.key.startsWith(it) } || a.items.any { private(it) }

    fun age(a: Alert, now: Long): Long = if (a.kind == WAITING) Long.MAX_VALUE else now - a.id

    /** `age` is the alert's, `here` is how long he has looked at this page. */
    fun step(found: Found, asked: Asked, problem: String, age: Long, here: Long): Step = when {
        found == Found.OPENED -> Step.OPENED
        found == Found.ANSWERED -> Step.ANSWERED
        problem.isNotEmpty() -> Step.FAILED
        found == Found.UNKNOWN || asked != Asked.NOTHING -> if (here >= SLOW_MS) Step.SLOW else Step.LOADING
        age < FRESH_MS && here < LOOK_MS -> Step.LOOKING
        else -> Step.SETTLED
    }

    /** The line under the alert's words. */
    fun line(step: Step, a: Alert, problem: String): String = when (step) {
        Step.OPENED -> ""
        Step.LOADING -> "Loading its card…"
        Step.SLOW -> "Still loading its card. The laptop is slow to answer."
        Step.LOOKING -> "Its card isn't on the list yet. Looking again…"
        Step.ANSWERED -> "You answered this on this phone. The answer is on its way."
        Step.FAILED -> "Its card didn't load. $problem".trim()
        Step.SETTLED -> gone(a)
    }

    private fun gone(a: Alert): String = when {
        a.kind == DIALOG || a.key.startsWith("cd:") -> "CoS isn't waiting on this any more. It was answered, or it went away."
        a.key.startsWith("n:") -> "This nudge is settled, or its time has passed."
        a.key.startsWith("todo:") -> "This to-do is done, or it isn't due now."
        a.key.startsWith("msg:") -> "This message has left the list: it was handled or filed."
        else -> TapTarget.goneLine(a.key)
    }

    fun canRetry(step: Step): Boolean = step == Step.FAILED || step == Step.SLOW
}
