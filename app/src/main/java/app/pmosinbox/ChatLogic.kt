package app.pmosinbox

/**
 * Pure list logic for the chat views (Switchboard 1.4, rt-9b8284b7ed62), unit-tested on the JVM.
 *
 * The owner, Dec 10 2026: "The CoS input box loses focus sometimes", and "I need the CoS and workers tab to replicate
 * the outputs from Wmux ... Right now it's very slow and far behind". Every refresh used to remove and rebuild all 80
 * bubbles and jump to the end with fullScroll, which moves focus to the last selectable bubble and closes the
 * keyboard. Now a refresh appends only the new turns and replaces only the turns whose text changed (the last one,
 * while CoS is still writing it).
 */
object ChatLogic {

    /** A shown turn: its id, a hash of what is drawn, and (1.6.0) its time and role for the read point. */
    data class Entry(val id: String, val hash: Int, val at: String = "", val role: String = "")

    sealed class Plan {
        /** Nothing changed. */
        object Same : Plan()

        /** Remove the shown views from index `dropFrom` on, then add fresh[addFrom until fresh.size]. */
        data class Append(val dropFrom: Int, val addFrom: Int) : Plan()

        /** The lists do not line up: clear and show `fresh`. */
        object Rebuild : Plan()
    }

    /** How to turn the shown turns into the fresh window the laptop sent (its last N turns). */
    fun plan(shown: List<Entry>, fresh: List<Entry>): Plan {
        if (fresh.isEmpty()) return if (shown.isEmpty()) Plan.Same else Plan.Rebuild
        if (shown.isEmpty()) return Plan.Append(0, 0)
        val k = shown.indexOfFirst { it.id == fresh[0].id }
        if (k < 0) return Plan.Rebuild
        val overlap = shown.size - k
        if (overlap > fresh.size) return Plan.Rebuild   // turns vanished from the end: start again
        for (i in 0 until overlap) if (shown[k + i].id != fresh[i].id) return Plan.Rebuild
        val changed = (0 until overlap).firstOrNull { shown[k + it].hash != fresh[it].hash }
        return when {
            changed != null -> Plan.Append(k + changed, changed)
            overlap == fresh.size -> Plan.Same
            else -> Plan.Append(shown.size, overlap)
        }
    }

    /** Indices of `older` to put before the shown turns: the ones not already shown, in order. */
    fun olderToAdd(shownIds: List<String>, older: List<String>): List<Int> {
        val seen = shownIds.toHashSet()
        return older.indices.filter { older[it] !in seen }
    }

    /**
     * Switchboard 1.5.3 (rt-9c5526cba54b; Abhi, Dec 10 2026: "Looks like something is still broken with switchboard").
     * The laptop now puts each phone message CoS has not shown yet among the turns at the time it was sent, with its
     * state in `pending`, instead of the app drawing them under every turn (which pinned three old messages under all
     * of CoS's later replies). "Delivered" is never shown for a message the laptop has not found in the CoS transcript:
     * a delivered message is CoS's own turn.
     */
    fun pendingNote(state: String): String = when (state) {
        "queued" -> "Waiting, CoS is busy"
        "sending" -> "Typing into CoS…"
        "typed", "checking" -> "Checking CoS got it…"
        "unconfirmed" -> "Not in CoS. Hold it to send again or delete"
        "expired" -> "Not delivered, CoS stayed busy. Hold it to send again or delete"
        else -> ""
    }

    /** Whether a note reads as a problem (red): not delivered, not in CoS, not sent. */
    fun isWarning(note: String): Boolean = note.startsWith("Not") || note.contains("did not confirm")

    /** A message this device sent is drawn by itself (below the turns) only until the laptop's feed carries it: as a
     *  turn of its own (`outbox_id`), or delivered (CoS's own turn then shows it). */
    fun localStillNeeded(localId: String?, feedOutboxIds: Set<String>, rowState: String?): Boolean = when {
        localId == null -> true
        localId in feedOutboxIds -> false
        rowState == "delivered" || rowState == "superseded" || rowState == "deleted" -> false
        else -> true
    }

    /**
     * 1.5.4 (rt-97a6f5354f6b; Abhi, Dec 10 2026: "Can you get rid of the unsent messages from CoS. Or give me like a
     * delete option"). What a long-press on one of your own messages offers. A message that never reached CoS (it
     * carries an outbox id and a pending state) can be deleted; one the transcript shows missing, or that expired,
     * can also be sent again. A delivered message is CoS's own turn, part of its history: it can't be deleted.
     */
    data class OwnActions(val delete: Boolean, val retry: Boolean, val note: String)

    val DELETABLE = setOf("queued", "sending", "typed", "checking", "unconfirmed", "expired")
    val RETRYABLE = setOf("unconfirmed", "expired")
    const val DELIVERED_NOTE = "Delivered messages are part of CoS history and can't be deleted."

    fun ownActions(outboxId: String, pending: String): OwnActions = when {
        outboxId.isBlank() || pending.isBlank() || pending == "delivered" -> OwnActions(false, false, DELIVERED_NOTE)
        pending in RETRYABLE -> OwnActions(true, true, "")
        pending in DELETABLE -> OwnActions(true, false,
            if (pending == "queued") "" else "It may already be typed into CoS.")
        else -> OwnActions(false, false, "")
    }

    /** Outbox ids of the turns "Clear unsent" deletes: every message of yours that never reached CoS. */
    fun unsentIds(turns: List<Pair<String, String>>): List<String> =
        turns.filter { (id, pending) -> id.isNotBlank() && pending in DELETABLE }.map { it.first }

    /**
     * The client id a CoS send carries (rt-001308af7ada): 16 random hex characters. A send whose answer was lost (the
     * laptop's server restarted, or the phone switched networks, after the message arrived) restores the composer;
     * Send again then carries the same id, and the laptop answers with the message it already queued instead of
     * typing it into CoS twice.
     */
    fun newClientId(): String {
        val b = ByteArray(8)
        java.security.SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** The id for this send: the one kept from a failed send of the same text, else a fresh one. */
    fun clientIdFor(text: String, kept: Pair<String, String>?): String =
        kept?.takeIf { it.first == text }?.second ?: newClientId()

    /** Most turns a chat keeps in memory (rt-001308af7ada): a CoS tab left open for a busy day grew without limit. */
    const val MAX_ROWS = 300

    /** How many of the oldest shown turns to drop after an append: none once the owner paged back in this session. */
    fun trimFront(size: Int, loadedOlder: Boolean, max: Int = MAX_ROWS): Int =
        if (loadedOlder || size <= max) 0 else size - max

    /** "thinking" or "responding" while the laptop says a turn is open (`typing` "1"); null otherwise. */
    fun typingWord(typing: String, activity: String): String? {
        if (typing != "1" && typing != "true") return null
        return when (activity) { "responding" -> "responding"; else -> "thinking" }
    }

    /** An Inbox echo turn reads "From Inbox · <name>: <title>"; the caption already says From Inbox. */
    fun inboxEchoText(text: String): String {
        val t = text.trimStart()
        for (lead in listOf("From Inbox · ", "From Inbox: ", "From Inbox ")) if (t.startsWith(lead)) return t.removePrefix(lead)
        return t
    }

    /** The CoS header: "CoS · Working"; plain "CoS" when the state is unknown, never the word "unknown". */
    fun statusLine(name: String, state: String, label: String): String {
        val word = when (state) {
            "working" -> "Working"
            "idle" -> "Idle"
            "blocked" -> "Waiting on a prompt"
            else -> label.takeIf { it.isNotBlank() && it != "unknown" && state != "none" }?.replaceFirstChar { it.uppercase() }
        }
        return if (word.isNullOrBlank()) name else "$name · $word"
    }
}

