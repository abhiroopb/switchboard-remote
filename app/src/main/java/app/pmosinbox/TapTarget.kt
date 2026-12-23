package app.pmosinbox

/**
 * Which Inbox card a tapped push opens (1.8.1, rt-d5c9e71ed406; Abhi, Sun Dec 13 2026: "I got a switchboard
 * notification for the syncback alert but when I opened switchboard I couldn't see it. Where did it go?").
 *
 * A push event from the laptop (protocol 12 and later) may carry a `key`:
 * - `al:<event id>`: an alert's own card (SyncBack, travel mode, remote access, Tailscale), kept in Needs you under
 *   Alerts until he dismisses it or the laptop resolves it;
 * - `task:rt-<12 hex>`: the task the push was about; the tap opens that task's card, a live ask before its report.
 *
 * Anything else is ignored and the tap opens the alert's own words (AlertTap). Pure logic, so it is unit-tested without
 * Android.
 */
object TapTarget {
    private val ALERT = Regex("^al:\\d{1,20}$")
    /** 2.0.0: a briefing push opens the briefing. */
    private val BRIEFING = Regex("^quiet:briefing:\\d{4}-\\d{2}-\\d{2}:[ap]m$")
    /** 2.0.0: an alert about one email opens that email's item. */
    private val MAIL = Regex("^msg:gmail:[0-9a-f]{8,24}$")
    /** 2.0.0: a card CoS raised itself, such as an admin approval. */
    private val DECISION = Regex("^o:cd-[0-9a-f]{10}$")
    /** 2.0.0: the choice CoS is stopped on, and one nudge. */
    private val DIALOG = Regex("^cd:[0-9a-f]{12}$")
    private val NUDGE = Regex("^n:[0-9a-f]{10}$")
    private val TASK = Regex("^task:(rt-[0-9a-f]{12})$")
    /** 2.0.0: a to-do by its id, since its card's own key changes with each reminder. */
    private val TODO = Regex("^todo:([0-9A-Za-z-]{4,64})$")
    private val KNOWN = listOf(ALERT, TASK, BRIEFING, MAIL, DECISION, DIALOG, NUDGE, TODO)

    /** The key a notification may carry, or "" when it is not one this app opens. */
    fun clean(key: String?): String {
        val k = key.orEmpty().trim()
        return if (k == AlertTap.COS || KNOWN.any { it.matches(k) }) k else ""
    }

    private val CARD = Regex("^[a-z]{1,5}:[A-Za-z0-9][A-Za-z0-9:._-]{0,119}$")

    /** What one event is about. A laptop from 2.0.0 on also names the exact `card` when `key` is wider: one question of a
     *  task. It is only ever compared with the list's keys and asked for by name. */
    fun event(card: String?, key: String?): String = card.orEmpty().trim().takeIf { CARD.matches(it) } ?: clean(key)

    /** One card in the live list: its key, its task id ("" for cards with no task), and the other keys it stands for. */
    data class Card(val key: String, val taskId: String, val todoId: String = "", val kind: String = "",
                    val covers: Set<String> = emptySet(), val closedAt: Long? = null)

    /** The card one alert is about, or null. */
    fun find(all: List<Card>, a: Alert): String? {
        val cards = all.filter { !AlertTap.older(a, it.closedAt) }   // a list carries the latest settled ones too
        if (a.key.isEmpty()) return if (a.kind == AlertTap.DIALOG) cards.firstOrNull { it.kind == "cos_dialog" }?.key else null
        (cards.firstOrNull { it.key == a.key } ?: cards.firstOrNull { a.key in it.covers })?.let { return it.key }
        TODO.find(a.key)?.groupValues?.get(1)?.let { id -> return cards.firstOrNull { it.todoId == id }?.key }
        return pick(cards, a.key)
    }

    /** The card to open: the exact key, or for a task the first of its cards in the order given (Needs you, then
     *  Done for you, then Dismissed). Null when nothing in the list matches. */
    fun pick(cards: List<Card>, key: String): String? {
        val k = clean(key)
        if (k.isEmpty()) return null
        cards.firstOrNull { it.key == k }?.let { return it.key }
        val task = TASK.find(k)?.groupValues?.get(1) ?: return null
        return cards.firstOrNull { it.taskId == task }?.key
    }

    /** What the Inbox says when the card is gone. */
    fun goneLine(key: String): String = when {
        key.startsWith("al:") -> "That alert has left the Inbox: it was resolved or dismissed."
        key.startsWith("quiet:briefing:") -> "You already opened that briefing, or a newer one took its place."
        key.startsWith("task:") || key.startsWith("d:task:") -> "Nothing from that task is waiting now. Its report is under Done for you once it lands."
        else -> "That question has left the Inbox: it was answered or settled elsewhere."
    }

    /** A request code per notification, so each tap keeps its own key (PendingIntents with one code share extras). */
    // Event ids are epoch milliseconds, so codes repeat only after about 23 days, long after a push leaves the shade.
    fun requestCode(eventId: Long): Int = 1_000 + (Math.floorMod(eventId, 2_000_000_000L)).toInt()
}
