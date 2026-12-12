package app.pmosinbox

import java.time.Instant

/**
 * Where the owner stopped reading a chat, and what is new since (Switchboard 1.6.0, rt-c92591a346dd). Pure logic,
 * unit-tested on the JVM.
 *
 * Abhi, Sat Dec 12 2026 ~4:15 AM PT, on the Pixel: "When I reopen CoS in switchboard after some time start me at the
 * last message I sent or read and clearly show a "unread" section with a dashed line kind of how Slack does it.
 * Provide a jump to bottom button".
 *
 * - The read point is the newest turn he saw on screen. His own messages (typed on the phone or at the laptop, or an
 *   Inbox answer echoed into CoS) count as read too: everything up to his last message is behind him.
 * - Only CoS's replies and report cards count as new. Tool-activity lines never make a chat unread on their own.
 * - With no read point yet (the first run of 1.6.0) nothing is unread: the chat opens at the bottom as before.
 */
object ReadLogic {

    data class Point(val id: String, val at: String)

    data class Turn(val id: String, val at: String, val role: String)

    /** "3 new messages" below the dashed line; `more` when the read point is older than every loaded turn. */
    data class Unread(val first: Int, val count: Int, val more: Boolean)

    fun own(role: String) = role == "user" || role == "inbox"

    fun counts(role: String) = role == "assistant" || role == "report"

    fun instant(at: String): Instant? = try { if (at.isBlank()) null else Instant.parse(at) } catch (e: Exception) { null }

    /** The index of the read turn in `turns`: by id, else the last turn at or before its time; -1 when the point is
     *  older than every turn; null with no point (or a point with no readable time that is not in the list). */
    fun readIndex(turns: List<Turn>, point: Point?): Int? {
        if (point == null) return null
        val byId = turns.indexOfLast { it.id == point.id }
        if (byId >= 0) return byId
        val t = instant(point.at) ?: return null
        return turns.indexOfLast { turn -> instant(turn.at)?.let { !it.isAfter(t) } ?: false }
    }

    /** Everything up to here is behind him: the read turn or (`ownIsRead`, the CoS chat) his own last message,
     *  whichever is later. In a worker's chat the user turns are its brief and CoS's steers, so they do not count. */
    fun effectiveRead(turns: List<Turn>, point: Point?, ownIsRead: Boolean = true): Int? {
        val r = readIndex(turns, point) ?: return null
        return if (ownIsRead) maxOf(r, turns.indexOfLast { own(it.role) }) else r
    }

    /** The first turn after the read point and how many new messages follow it; null when nothing is new. */
    fun unread(turns: List<Turn>, point: Point?, hasOlder: Boolean, ownIsRead: Boolean = true): Unread? {
        val eff = effectiveRead(turns, point, ownIsRead) ?: return null
        val count = (eff + 1 until turns.size).count { counts(turns[it].role) }
        if (count == 0) return null
        return Unread(eff + 1, count, more = eff < 0 && hasOlder)
    }

    /** New messages below the read point, for the jump button's badge (0 with no point). */
    fun badge(turns: List<Turn>, point: Point?, ownIsRead: Boolean = true): Int = unread(turns, point, false, ownIsRead)?.count ?: 0

    fun label(u: Unread): String = when {
        u.more -> "More than ${u.count} new"
        u.count == 1 -> "1 new message"
        else -> "${u.count} new messages"
    }

    fun badgeText(n: Int): String = if (n > 99) "99+" else n.toString()

    /** The later of two points by time. `a` (this device's) keeps a tie: an activity line and its reply share one
     *  time, and the other device's copy must never move the point back (code review). `b` wins only when it is
     *  strictly later, or when only it has a readable time. */
    fun later(a: Point?, b: Point?): Point? {
        if (a == null) return b
        if (b == null) return a
        val ta = instant(a.at) ?: return b
        val tb = instant(b.at) ?: return a
        return if (tb.isAfter(ta)) b else a
    }

    /** The point after the screen showed turn `seen`, or null when that does not move it forward. */
    fun advance(turns: List<Turn>, point: Point?, seen: Int): Point? {
        if (seen !in turns.indices) return null
        val r = readIndex(turns, point)
        if (r != null && seen <= r) return null
        val t = turns[seen]
        if (t.id.isBlank() || instant(t.at) == null) return null
        return Point(t.id, t.at)
    }

    /** The last turn the screen has reached: its top plus `need` pixels (or all of a shorter turn) are above the
     *  bottom edge. -1 when none. `tops` are in scroll content coordinates, oldest first. */
    fun lastSeen(tops: IntArray, heights: IntArray, bottom: Int, need: Int): Int {
        for (i in tops.indices.reversed()) {
            if (tops[i] + minOf(heights[i], need) <= bottom) return i
        }
        return -1
    }

    /** Where to scroll on opening: the last read turn at the top of the screen, unless that would put the dashed line
     *  lower than 60% of the way down (a long report), then just enough above the line. With no read turn loaded,
     *  the line sits near the top. */
    fun entryScroll(readTop: Int?, dividerTop: Int, viewport: Int, gap: Int): Int {
        val floor = dividerTop - (viewport * 0.6f).toInt()
        val y = if (readTop == null) dividerTop - gap else maxOf(readTop - gap, floor)
        return maxOf(0, y)
    }
}
