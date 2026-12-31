package app.pmosinbox

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The Today page's rules (Switchboard 2.0.0, rt-624f8eaf02a3), design B of the redesign plan. Abhi, Tue Dec 22 2026:
 * "clear separations between different sections, colors, emojis etc" and "decisions at a glance". The laptop decides
 * what is on the page and in which section (one_list.py); this decides what the phone shows for it. Pure logic, so it
 * is unit tested.
 */
object TodayLogic {

    /** Whether to ask the laptop again if it has a Today page: once as the app starts (`saidAt` 0), then half an hour after
     *  it last said no. */
    fun askAgain(saidAt: Long, now: Long): Boolean = saidAt == 0L || now - saidAt > 30 * 60_000L

    data class DraftPrivacy(val holds: Set<String>, val type: String, val sensitive: Boolean)

    /** Details of the current draft sheet opening. A reply from an earlier opening cannot fill this one. */
    class DraftDetails<T : Any> {
        class Request internal constructor(val version: String, val refs: List<String>)

        private var paused = false
        private var pending: Request? = null
        var card: T? = null
            private set
        var failed: Boolean = false
            private set

        fun begin(version: String, refs: List<String>): Request? {
            if (paused || pending != null || card != null || failed) return null
            return Request(version, refs.toList()).also { pending = it }
        }

        fun finish(request: Request, result: T?, version: String?, refs: List<String>): Boolean {
            if (pending !== request) return false
            pending = null
            card = result?.takeIf { !version.isNullOrBlank() && version == request.version && refs == request.refs }
            failed = card == null
            return true
        }

        fun pause() {
            paused = true
            reset()
        }

        fun resume(): Boolean {
            if (!paused) return false
            paused = false
            return true
        }

        fun retry(): Boolean {
            if (!failed) return false
            failed = false
            return true
        }

        fun reset() {
            pending = null
            card = null
            failed = false
        }
    }

    /** What a tap on an option does. The laptop's `outcome` is one short sentence, so an approval shows the option's whole
     *  `body` instead: every term he agrees to is on the screen with its button. */
    fun does(name: String, outcome: String?, body: String, sentence: String, approval: Boolean): String {
        fun plain(s: String) = s.replace("**", "").replace("`", "").trim()
        val whole = plain(body).let { if (it.startsWith("$name:", ignoreCase = true)) it.drop(name.length + 1).trim() else it }
        val said = if (approval && whole.isNotEmpty()) whole else plain(outcome ?: body.ifBlank { sentence })
        return if (said == name) "" else said.replaceFirstChar { it.uppercase() }
    }

    enum class Tier(val id: String, val title: String, val emoji: String) {
        URGENT("urgent", "Urgent", "🔥"),
        TODO("todo", "To do", "📝"),
        /** He asked for something on it, and PM OS isn't done with all of it. */
        WORKING("working", "PM OS is on these", "⏳"),
        READ("read", "To read", "📖"),
        LATER("later", "Later", "🗓️"),
        HANDLED("handled", "Handled", "🗂️");

        companion object {
            /** A name this app doesn't know lands in To do, where it is seen, and never in Urgent. */
            fun of(id: String): Tier = values().firstOrNull { it.id == id } ?: TODO
        }
    }

    /** The sections on the page, in order: only what needs him. What PM OS has in hand is at the end of Later (Abhi, Thu Dec 24
     *  2026: "Why is working on it in the middle here?"; Wed Dec 30 2026: "Working on should be replaced by Later"). */
    val PAGE = listOf(Tier.URGENT, Tier.TODO, Tier.READ)
    /** Everything still on, whichever of the two pages has it. */
    val ON = PAGE + Tier.WORKING

    /** The laptop's words for an item whose every part is done (item_work.DONE_WHY). */
    const val ALL_DONE = "Everything you asked for on it is done"

    /** Whether something he asked for finished after he last looked at Handled. Before the first look, the last day counts. */
    fun isNew(why: String, closedAt: Long, looked: Long, now: Long): Boolean =
        why.startsWith(ALL_DONE) && closedAt > (if (looked > 0) looked else now - 24 * 3600_000L)

    /** What he answered, and what is happening now: two lines under its row on Later. */
    fun working(asked: List<String>, doing: String, since: String): String = listOf(
        asked.map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }.joinToString("; ").let { if (it.isEmpty()) "" else "You asked: $it" },
        doing.trim().trimEnd('.').ifEmpty { "PM OS is on it" } + if (since.isEmpty()) "" else ", $since").filter { it.isNotEmpty() }.joinToString("\n")

    /** "since 11:20 AM", "since yesterday, 4 PM", "since Dec 20". "" when the laptop sent no time. */
    fun since(at: Long, now: Long, zone: ZoneId, h24: Boolean = false): String {
        if (at <= 0L || at > now + 60_000L) return ""
        return when (ChronoUnit.DAYS.between(day(at, zone), day(now, zone))) {
            0L -> "since ${clock(at, zone, h24)}"
            1L -> "since yesterday, ${clock(at, zone, h24)}"
            else -> "since " + DateTimeFormatter.ofPattern("MMM d", Locale.US).format(Instant.ofEpochMilli(at).atZone(zone))
        }
    }

    /** PM OS looking after itself: under Workers, never among the jobs running for him. The laptop leaves the workstream's
     *  own id out of what it sends the phone (phone_workers.lean), so its name says it (code review). */
    fun upkeep(workstream: String, name: String): Boolean =
        workstream == "pm-os-maintenance" || workstream.isEmpty() && name.trim().equals("PM OS Maintenance", ignoreCase = true)

    /** Where an item with something he asked for on it goes (item_work.py). `work` is its state, null when he asked for
     *  nothing. Only "done" lets it leave: work under way has its own section, and a state that is missing, unknown or
     *  says it stopped is his step again, whatever section the laptop named. */
    fun place(tier: Tier, work: String?): Tier = when {
        work == null || work == "done" -> tier
        tier == Tier.URGENT || tier == Tier.TODO -> tier
        work == "working" -> Tier.WORKING
        else -> Tier.TODO
    }

    /** One item, as far as the rules read it. */
    data class Row(
        val key: String,
        val tier: Tier,
        val title: String = "",
        val why: String = "",
        /** His own step. False on everything that is only to read. */
        val needsYou: Boolean = true,
        /** Epoch ms, 0 for none. */
        val dueAt: Long = 0L,
        /** Every old card this item stands for, its own key included. */
        val covers: Set<String> = emptySet(),
        val options: Int = 0,
        /** Options that carry a picture. */
        val pictures: Int = 0,
        /** A purchase, a delete or an admin change: a yes with its own checks on the laptop. */
        val approval: Boolean = false,
        /** Takes typed words. */
        val typed: Boolean = false,
        /** A person waits on his answer. */
        val person: String = "",
    ) {
        /** His step, so Done and answers belong on it. */
        val step: Boolean get() = needsYou && tier != Tier.READ && tier != Tier.HANDLED && tier != Tier.WORKING
    }

    /** What is on the page: the laptop's order kept, without anything answered or cleared here. */
    fun section(rows: List<Row>, tier: Tier, gone: Set<String>): List<Row> =
        rows.filter { r -> r.tier == tier && r.key !in gone && r.covers.none { it in gone } }

    /** The briefing sits under Urgent, or on top when nothing is urgent: the number of sections drawn before it. */
    fun stripAfter(urgent: Int): Int = if (urgent > 0) 1 else 0

    // --- a row -----------------------------------------------------------------------------------------------------

    /** The word on a row's button. Every one opens the item, so it says what waits there. */
    fun button(r: Row): String = when {
        !r.step -> "Open"
        r.approval -> "Review"
        r.options > 1 -> "Pick"
        r.person.isNotEmpty() || r.typed -> "Answer"
        r.options == 1 -> "Review"
        else -> "Open"
    }

    /** The line under a title: when it is due, else how many pictures to choose from, else why it is here. */
    fun line(r: Row, now: Long, zone: ZoneId, h24: Boolean = false): String {
        val due = if (r.step && r.dueAt > 0) dueWords(r.dueAt, now, zone, h24) else ""
        return due.ifEmpty { if (r.step && r.pictures > 1) "${r.pictures} pictures" else r.why.trim().trimEnd('.') }
    }

    /** The line under a row on Later. It always says the day first, or that there is none, then why it is there when it isn't his step. */
    fun laterLine(r: Row, now: Long, zone: ZoneId, h24: Boolean = false): String {
        val why = r.why.trim().trimEnd('.')
        val day = dueWords(r.dueAt, now, zone, h24).ifEmpty { NO_DATE }
        return if (why.isEmpty() || why.startsWith(NO_DATE) || r.step && r.dueAt > 0) day else "$day. $why"
    }
    private const val NO_DATE = "No date"

    /** "By 4 PM", "Due today", "Due Thursday", "Due Jan 12", "Overdue". A due time at the end of a day is that day. */
    fun dueWords(due: Long, now: Long, zone: ZoneId, h24: Boolean = false): String {
        if (due <= 0L) return ""
        if (due < now) return "Overdue"
        val at = Instant.ofEpochMilli(due).atZone(zone)
        val days = ChronoUnit.DAYS.between(day(now, zone), at.toLocalDate())
        val timed = !(at.hour == 23 && at.minute >= 58)
        return when {
            days == 0L -> if (timed) "By ${clock(due, zone, h24)}" else "Due today"
            days == 1L -> if (timed) "Tomorrow by ${clock(due, zone, h24)}" else "Due tomorrow"
            days < 7 -> "Due ${name(at.dayOfWeek)}"
            else -> "Due " + DateTimeFormatter.ofPattern("MMM d", Locale.US).format(at)
        }
    }

    /** "4 PM", "3:30 PM", "16:00". */
    fun clock(at: Long, zone: ZoneId, h24: Boolean = false): String {
        val t = Instant.ofEpochMilli(at).atZone(zone)
        return DateTimeFormatter.ofPattern(if (h24) "HH:mm" else if (t.minute == 0) "h a" else "h:mm a", Locale.US).format(t)
    }

    private fun day(at: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    private fun name(d: DayOfWeek): String = d.getDisplayName(TextStyle.FULL, Locale.US)

    /** What a screen reader says for a row: the title, its line, and whether it is his step. */
    fun spoken(r: Row, line: String): String {
        val end = if (r.tier == Tier.HANDLED) "Handled" else if (r.tier == Tier.WORKING) "PM OS is working on it" else if (r.step) "Your step" else "Nothing to do, only to read"
        return listOf(r.title, line, end).filter { it.isNotBlank() }.joinToString(" ") { if (it.last() in ".?!") it else "$it." }
    }

    // --- buttons on an opened item ------------------------------------------------------------------------------------

    /** A button the laptop sent for this item. `asks` is the question to answer first, "" when it needs no words. */
    data class Button(val id: String, val label: String, val asks: String = "")

    const val ELSE = "else"
    /** Done with an open email: Clear, by the name the laptop gives it. */
    const val HANDLED = "handled"
    /** The most an email's bar holds before the ways to Gmail. */
    const val MOST_BAR = 4

    /** The laptop's choices for an open email, or the ones it put behind More. The same check on each as `buttons`. */
    fun bar(sent: List<Button>): List<Button> = shown(sent).filter { it.id != ELSE }.take(MOST_BAR)

    /** The one drawn as the main button: the laptop's first. None on an email that asks whether it was him, since no answer is
     *  drawn as the likely one, and none on one that is finished or in a worker's hands. */
    fun leads(bar: List<Button>, tier: Tier): Button? = if (asksWho(bar) || tier == Tier.HANDLED || tier == Tier.WORKING) null else bar.firstOrNull()

    private fun shown(sent: List<Button>) = sent.filter { ACTION.matches(it.id) && it.label.isNotBlank() }
        .map { it.copy(label = it.label.trim().take(48)) }.distinctBy { it.id }

    const val MOST_BUTTONS = 3
    /** The laptop's button that asks for a day (ActionSheet.later). */
    const val LATER = "later"
    /** The older ways to put a step off, for 3 hours or with no day. */
    val PUT_OFF = setOf("do_later", "later_v7", "snooze")

    /** The laptop's buttons that may show: a known shape of id, a short label, at most three, and Something else last.
     *  It is always there, even when the laptop sent nothing. The labels are the laptop's own fixed words, and they are
     *  only ever shown as plain text. */
    fun buttons(sent: List<Button>): List<Button> {
        val ok = shown(sent)
        val other = ok.firstOrNull { it.id == ELSE } ?: Button(ELSE, "Something else", "What should happen with this?")
        return ok.filter { it.id != ELSE }.take(MOST_BUTTONS) + other.copy(asks = other.asks.ifBlank { "What should happen with this?" })
    }

    /** The laptop asks whether an account change was his. Only one of these answers closes it: Done and Got it would say
     *  "that was me" for him, so neither shows, and no answer is drawn as the likely one. */
    fun asksWho(buttons: List<Button>): Boolean = buttons.any { it.id in WHO }
    private val WHO = setOf("was-me", "not-me", "mine", "check")

    /** A handled row's line: what was done with it, in plain words, else how it closed, else why it was there. */
    fun handledLine(did: String, closed: String, why: String): String =
        listOf(did, closed, why).map { it.trim().trimEnd('.') }.firstOrNull { it.isNotEmpty() }.orEmpty()

    /** The one button a handled row may carry: the laptop's best fit, when a tap alone does it. The rest are inside,
     *  where he can read the item first. Null means the row only opens. An account alert's row only opens too, since
     *  "That was me" is his answer and one stray tap must not give it (security review). */
    fun handledMain(buttons: List<Button>): Button? = if (asksWho(buttons)) null else buttons.firstOrNull()?.takeIf { it.id != ELSE && it.asks.isEmpty() }

    /** The laptop's buttons that finish an item by themselves, and those that take one off Handled. */
    private val ENDS = setOf("was-me", "mine", "expected", "always-fine", HANDLED)
    private val RETURNS = setOf("reopen", "unread")

    /** Whether the item leaves its page at the tap, before the laptop has saved it (Abhi, Thu Dec 24 2026: "When I clicked
     *  handled it didn't do anything for a few seconds. Just showed me the toast"). It comes back when saving fails. */
    fun leaves(id: String, typed: Boolean, handled: Boolean): Boolean = !typed && id in (if (handled) RETURNS else ENDS + RETRIES)

    /** Try again: the work goes on without him, so the item leaves To do at the tap and is not done with either (Abhi, Thu Dec 31 2026:
     *  "When trying again the card just stays. It should close and the try again should happen in the background. If it doesn't
     *  work then bring it back"). */
    private val RETRIES = setOf("again", "job-retry")
    fun retries(id: String): Boolean = id in RETRIES
    /** A button that hands the card to CoS or a worker (today_actions.py's `worker`): the card closes at the tap. */
    private val HANDS = RETRIES + setOf("do_it", "reply", "track", "calendar", "real", "check")
    fun hands(id: String): Boolean = id in HANDS

    /** Whether a finished item still stays off its page. `takenAgo` is how long since the laptop saved it, null while it
     *  saves. A list that is still on its way may carry the old one, so that counts for a minute, and never for an item that
     *  changed since. `there` is whether this row is on the side it left: the laptop keeps an item's version when it moves to
     *  Handled or back, so a row on the other side is the news itself (code review). */
    fun hides(tapped: String, now: String, there: Boolean, takenAgo: Long?): Boolean = there && tapped == now && (takenAgo == null || takenAgo < AnswerLogic.TAKEN_MS)

    /** Whether a row is still where the tap took it from. One handed over that the laptop has moved shows in its new place at once. */
    fun there(from: Tier?, handled: Boolean, now: Tier): Boolean = if (from != null) now == from else handled == (now == Tier.HANDLED)

    /** An answer after which the item is done with, so Handled can show it at once. `label` is the option's: a reminder's
     *  Snooze and Not yet keep it on. */
    fun closes(path: String, action: String, letter: String, label: String = ""): Boolean =
        path == TodayApi.CLEAR || path == TodayApi.DROP || path == "/api/inbox/answer" && letter.isNotEmpty() && !STAYS.containsMatchIn(label) || action in setOf("done", "not_needed", "dismiss")

    /** "Snooze 1 hour" and "Snooze until tomorrow" are what a reminder really says (owner_reminders.py). */
    private val STAYS = Regex("^\\s*(snooze|not yet|later)\\b", RegexOption.IGNORE_CASE)
    private val ACTION = Regex("^[a-z][a-z0-9-]{1,23}$")

    /** The card's own actions that fit on its page. Done and the ways to put a step off are only for his steps: a card
     *  that is only to read has Got it instead. */
    fun fits(id: String, step: Boolean): Boolean = step && id !in NEVER
    /** Never drawn: Got it does the first two, and Later has its own way back (Abhi, Wed Dec 30 2026: "Never show the "back to
     *  inbox" option"). */
    private val NEVER = setOf("mark_read", "unread", "undo_later")

    /** The one filled button on a step with no options: Do it for me when a person waits on him and the laptop offers it,
     *  else Done, else whatever comes first. -1 when there are none. */
    fun mainAction(ids: List<String>, person: Boolean): Int {
        val doIt = if (person) ids.indexOf("do_it") else -1
        val done = ids.indexOf("done")
        return if (doIt >= 0) doIt else if (done >= 0) done else if (ids.isEmpty()) -1 else 0
    }

    /** How many of the laptop's buttons still fit beside the card's own `own` side actions. Something else is extra. */
    fun room(own: Int): Int = (MOST_BUTTONS - own).coerceAtLeast(0)

    /** The option to draw filled: the recommended one, else the default, else none, so no option looks chosen for him. */
    fun filled(leans: List<Boolean>, defaults: List<Boolean>): Int {
        val lean = leans.indexOf(true)
        return if (lean >= 0) lean else defaults.indexOf(true)
    }

    /** What a tap on a laptop button comes to while the laptop is away. `asked` is whether it was sent and no reply came. */
    enum class Away { HOLD, NOT_DONE, UNKNOWN }

    fun away(typed: Boolean, asked: Boolean): Away = if (typed) Away.HOLD else if (asked) Away.UNKNOWN else Away.NOT_DONE

    // --- text from messages ---------------------------------------------------------------------------------------------

    /**
     * Text that may quote someone's message, with every named link spelled out, since a name alone can hide where it goes
     * (security review): "[your bill](https://pay.example)" becomes "your bill (pay.example)". Markdown.inline makes a
     * named link only from "](", so no "](" is ever left in what comes back, whatever is around it. Bare addresses stay:
     * they show themselves.
     */
    fun plain(text: String): String {
        val out = StringBuilder()
        var i = 0
        while (true) {
            val cut = text.indexOf("](", i)
            if (cut < 0) { out.append(text, i, text.length); break }
            out.append(text, i, cut)
            val open = out.lastIndexOf("[")
            if (open > out.lastIndexOf("\n")) out.deleteCharAt(open)
            val end = text.indexOf(')', cut + 2)
            val url = (if (end < 0) text.substring(cut + 2) else text.substring(cut + 2, end)).trim().substringBefore(' ')
            val to = site(url)
            if (to.isNotEmpty()) out.append(" (").append(to).append(')')
            if (end < 0) break
            i = end + 1
        }
        return out.toString().replace("](", "] (")
    }

    /** Where a link goes, for him to read: the site of a web address, "" for the laptop's own pages, else the address as
     *  it is, so one that can't be read is never passed off as safe. */
    fun site(url: String): String {
        val u = url.trim()
        if (u.isEmpty() || (u.startsWith("/") && !u.startsWith("//") && !u.contains('\\'))) return ""
        val uri = try { java.net.URI(u) } catch (e: Exception) { return u.take(80) }
        val host = uri.host?.lowercase().orEmpty()
        return when (uri.scheme?.lowercase()) {
            "https", "http" -> if (host == "obsidian.localhost") "" else host.ifEmpty { u.take(80) }
            "obsidian" -> ""
            else -> u.take(80)
        }
    }

    /** A link's name on its row, with the site when it leaves the laptop. Only a name that is exactly the site, or an
     *  address on it, stands alone. */
    fun linkLabel(label: String, url: String): String {
        val to = site(url)
        val name = label.trim().ifBlank { "Open" }
        // An address stands alone only when the site is the first thing in it: "https://bank.example@bad.example" is not.
        val shown = name.substringAfter("://", "").lowercase()
        val same = name.equals(to, ignoreCase = true) || (!name.contains(' ') && name.substringBefore("://").lowercase() in setOf("http", "https") &&
            shown.startsWith(to) && (shown.length == to.length || shown[to.length] in "/?#"))
        return if (to.isEmpty() || same) name else "$name · $to"
    }

    // --- One by one -----------------------------------------------------------------------------------------------------

    /**
     * Going through his steps one at a time. The order is the page's when he started, and what arrives meanwhile joins at
     * the end. What he undoes comes back in front of him. One the laptop gave back (a refused answer) comes right after
     * the one he is on, so nothing swaps under his finger (code review).
     */
    class Walk(keys: List<String>, start: String? = null) {
        private val order = keys.distinct().toMutableList()
        private val done = LinkedHashSet<String>()
        private val skipped = LinkedHashSet<String>()
        var at: String? = start?.takeIf { it in order } ?: order.firstOrNull()
            private set

        val total: Int get() = order.size
        /** "2 of 5", counting the ones already finished. */
        val place: String get() = at?.let { "${order.indexOf(it) + 1} of ${order.size}" }.orEmpty()
        /** What comes after this one, or null when it is the last. */
        val following: String? get() = at?.let { next(it) }
        /** Another one he has not seen to in any way. Without one, handing a card over ends the round. */
        val more: Boolean get() = order.any { it != at && it !in done && it !in skipped }
        val finished: Int get() = done.size
        val left: Int get() = order.count { it !in done }

        /** After this one: the next not yet seen to, then the ones he skipped, in their order. */
        private fun next(from: String): String? {
            val i = order.indexOf(from)
            val rest = order.drop(i + 1) + order.take(i.coerceAtLeast(0))
            return rest.firstOrNull { it !in done && it !in skipped } ?: rest.firstOrNull { it !in done && it != from }
        }

        /** He answered it, or it was answered elsewhere. */
        fun finish(key: String) {
            if (key !in order) return
            done.add(key)
            skipped.remove(key)
            if (at == key) at = next(key)
        }

        /** A step whose key changed (a new message in its thread) keeps its place. */
        fun replace(old: String, new: String) {
            if (old !in order || old == new) return
            order.remove(new)
            order[order.indexOf(old)] = new
            if (done.remove(old)) done.add(new)
            if (skipped.remove(old)) skipped.add(new)
            if (at == old) at = new
        }

        /** The cards he can go through sideways, in the page's order: every one not finished yet. */
        private val open: List<String> get() = order.filter { it !in done }
        /** The next card (1) or the one before (-1), null at either end. Nothing is skipped, dropped or answered by going there. */
        fun beside(step: Int): String? = open.let { o -> o.indexOf(at).let { if (it < 0) null else o.getOrNull(it + step) } }
        fun go(step: Int): Boolean { at = beside(step) ?: return false; return true }

        /** Not now. It comes round again after the others. */
        fun skip() {
            val key = at ?: return
            skipped.add(key)
            next(key)?.let { at = it }
        }

        /** The live list, in the page's order. New steps join, answered ones leave, and an undone one returns to view. */
        fun sync(live: List<String>, undone: Set<String> = emptySet()) {
            val here = live.toSet()
            for (k in live) if (k !in order) order.add(k)
            val back = done.filter { it in here }
            done.removeAll(back.toSet())
            for (k in order.toList()) if (k !in here && k !in done) finish(k)
            val his = back.lastOrNull { it in undone }
            if (his != null) at = his
            val cur = at
            if (cur != null) for (k in back.filter { it !in undone }.reversed()) { order.remove(k); order.add(order.indexOf(cur) + 1, k) }
            if (at == null) at = order.firstOrNull { it !in done }
        }
    }

    // --- the clear page ---------------------------------------------------------------------------------------------------

    /** What the finish does. `had` is how many were on the page before this draw, `live` whether the list is the
     *  laptop's own, and `motion` whether the phone's animations are on. */
    enum class Finish { NONE, STILL, CELEBRATE }

    fun finish(had: Int, left: Int, live: Boolean, motion: Boolean): Finish = when {
        left > 0 || !live -> Finish.NONE
        had > 0 && motion -> Finish.CELEBRATE
        else -> Finish.STILL
    }

    /** "Next up is the call at 3:30 PM.", or a line that asks for nothing. */
    fun nextLine(title: String, at: Long, now: Long, zone: ZoneId, h24: Boolean = false): String {
        if (title.isBlank() || at <= now) return "Nothing waits for you."
        val t = title.trim().trimEnd('.')
        val days = ChronoUnit.DAYS.between(day(now, zone), day(at, zone))
        val on = when { days == 0L -> ""; days == 1L -> " tomorrow"; else -> " on ${name(Instant.ofEpochMilli(at).atZone(zone).dayOfWeek)}" }
        return "Next up: $t at ${clock(at, zone, h24)}$on."
    }

    // --- handled rows ------------------------------------------------------------------------------------------------------

    /** Evening by its name, so the strip shows a moon. */
    fun evening(title: String): Boolean = Regex("\\b(evening|night)\\b", RegexOption.IGNORE_CASE).containsMatchIn(title)
}
