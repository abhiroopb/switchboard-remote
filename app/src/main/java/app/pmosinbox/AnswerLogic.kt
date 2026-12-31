package app.pmosinbox

/**
 * The rules behind an Inbox answer, shared by the old Inbox and the Today page (Switchboard 2.0.0, rt-624f8eaf02a3).
 * Taken out of InboxTab unchanged, plus the tap time (the laptop's tap_time.py, rt-0d82fab782af): an approval counts
 * from his tap, so every answer says when he tapped, and a pick from a notification stops counting after two minutes.
 * Pure logic, so it is unit tested. CardAnswers does the sending.
 */
object AnswerLogic {

    /** When he tapped: the phone's clock (ms since 1970), and the clock that counts sleep and ignores clock changes,
     *  which starts over at each restart, so it carries the restart it belongs to. */
    data class Tap(val at: Long, val up: Long, val boot: Int) {
        /** As the queue keeps it on the phone. */
        fun text(): String = "$at:$up:$boot"

        companion object {
            fun parse(text: String): Tap? {
                val p = text.split(':')
                if (p.size != 3) return null
                return Tap(p[0].toLongOrNull() ?: return null, p[1].toLongOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
            }
        }
    }

    /** A card that asks him for a sign-in code or key, by its code format (null when it has none). What he types there is
     *  never kept on the phone: no draft, no queue. A "device" card only shows him a code. */
    fun secret(codeFormat: String?): Boolean = codeFormat != null && codeFormat != "device"

    /** How long an answer the laptop took keeps its local line on a list that has no answer row for it. */
    const val TAKEN_MS = 60_000L

    /**
     * Whether an answer sent from this phone still hides its card and shows its line, after a new list. It stays through
     * its Undo and while a lost reply is checked. The laptop's own answer row ends it, and so does the card leaving the
     * list (`listed` false). `takenAgo` is how long ago the laptop took it, null when it has not: Got it and Do later
     * make no answer row, so without an end a later message in the same thread would stay hidden (code review).
     */
    fun stays(held: Boolean, answered: Boolean, checking: Boolean, listed: Boolean, takenAgo: Long?): Boolean = when {
        held -> true
        answered -> false
        checking -> true
        takenAgo != null && takenAgo > TAKEN_MS -> false
        else -> listed
    }

    /** Every route an approval can go by, and Got it or Done on a Today item, which may wait on the phone for days. The
     *  laptop reads the tap time on these. */
    val TIMED = setOf("/api/inbox/answer", "/api/inbox/act", "/api/today/action", "/api/today/clear", "/api/today/date", "/api/today/later", "/api/today/drop", "/api/today/error")

    /** A pick made on a notification older than this is dropped, and the card opens instead. */
    const val PICK_MAX_MS = 120_000L

    /** How long ago the tap was by the clock that counts sleep, or null when the phone restarted since. */
    fun ageMs(tap: Tap, upNow: Long, boot: Int): Long? = (upNow - tap.up).takeIf { tap.boot == boot && it >= 0 }

    /** What one try at sending says about the tap: when he tapped, and how long ago that is at this very try. */
    fun times(path: String, tap: Tap?, upNow: Long, boot: Int): Map<String, Long> {
        if (tap == null || path !in TIMED) return emptyMap()
        val age = ageMs(tap, upNow, boot) ?: return mapOf("tapped_at" to tap.at)
        return mapOf("tapped_at" to tap.at, "tap_age_ms" to age)
    }

    /** What to do with a pick that came from a notification. */
    enum class Pick { SEND, OLD, CHANGED, WAITING }

    /** `version` is the card's version the notification was made from, `live` the card's now, and `waiting` whether an
     *  answer to this card already waits on the phone. Only a pick known to be fresh, for the card as it is now, goes:
     *  one with no known age is old, and one that names no version counts as changed. */
    fun pick(ageMs: Long?, version: String, live: String, waiting: Boolean): Pick = when {
        waiting -> Pick.WAITING
        ageMs == null || ageMs > PICK_MAX_MS -> Pick.OLD
        version.isEmpty() || version != live -> Pick.CHANGED
        else -> Pick.SEND
    }

    fun pickLine(p: Pick): String = when (p) {
        Pick.OLD -> "That pick was more than 2 minutes old, so nothing was sent. Pick again here."
        Pick.CHANGED -> "That card changed since the notification, so nothing was sent. Look again."
        Pick.WAITING -> "Your answer to that one is already on its way."
        Pick.SEND -> ""
    }

    // --- a send's outcome ----------------------------------------------------------------------------------------

    /** Waits between tries while the laptop's reply is unknown. */
    val WAITS = longArrayOf(2_000, 5_000, 10_000, 20_000)

    /** Ask again with the same client id? Only an error page after a reply went missing is unknown and worth asking
     *  again here. No answer at all (0) goes to the held queue, which does the retrying. */
    fun again(code: Int, lost: Boolean, attempt: Int): Boolean = code != 0 && lost && code >= 500 && attempt < WAITS.size

    enum class Outcome {
        /** The laptop took it. */
        TAKEN,
        /** The laptop's own line for this answer already showed. */
        SEEN,
        /** A to-do that changed or closed elsewhere. */
        TODO_CHANGED,
        /** Answered elsewhere: nothing was sent. */
        ELSEWHERE,
        /** No answer, so it waits on the phone. */
        HOLD,
        /** The laptop said no, with its reason. */
        REFUSED,
    }

    fun outcome(code: Int, lost: Boolean, seen: Boolean, todo: Boolean): Outcome = when {
        code in 200..299 -> Outcome.TAKEN
        seen -> Outcome.SEEN
        code == 409 && todo -> Outcome.TODO_CHANGED
        code == 409 -> Outcome.ELSEWHERE
        code == 0 || (lost && code >= 500) -> Outcome.HOLD
        else -> Outcome.REFUSED
    }

    /** The words a card opens with. A refused approval changes these and keeps the card's version, so a whole copy
     *  fetched before the refusal is told apart by them. */
    fun face(situation: String, title: String?, summary: String?): String =
        listOf(situation, title.orEmpty(), summary.orEmpty()).joinToString("\n")

    /** The saved whole copy still stands for the card in the list: the same version, and the same words since. */
    fun wholeStands(wholeVersion: String?, version: String, faceThen: String?, faceNow: String): Boolean =
        wholeVersion != null && wholeVersion == version && (faceThen == null || faceThen == faceNow)
}
