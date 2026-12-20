package app.pmosinbox

/**
 * The Inbox as top tabs (1.9.2, rt-ae8edcee21a6). Pure logic, unit-tested; InboxTab draws it.
 *
 * Abhi on the phone, Sun Dec 20 2026 3:38 PM MYT: "Instead of putting everything in the needs you. Create relevant
 * tabs across the top and distribute across all of them. Rebuild this entire Inbox tab as I had asked". And at
 * 3:39 PM: "The buttons and the drop down menu is too confusing. Instead just have a done, dismiss or do later (and
 * create a section for do later which I can review later)".
 *
 * - Five tabs, each with its count, in this order: Action, To read, Coming up, Do later, Other. The app opens on Action.
 * - The laptop places every card (its `overview` with `tabs: true`, asked for with `tabs=1`). The app only draws
 *   what each tab's keys name, minus what this device has just sent, swiped or holds, so a count always matches
 *   the cards on screen.
 * - Every card's buttons are the laptop's own (`actions`): Done, Dismiss and Do later, a decision's options plus Do
 *   later, and Done, Dismiss and Back to the Inbox under Do later. No overflow menu and no swipes.
 * - Two lists open from Other and come back to it: Read (the last two days) and the full to-do list, which keeps the
 *   Add a to-do box.
 */
object InboxTabs {
    const val ACTION = "action"
    /** "to_read" on the phone ("read" is the older Read list's id here); the laptop's overview calls it "read". */
    const val READ = "to_read"
    const val COMING = "coming"
    const val LATER = "do_later"
    const val OTHER = "other"
    /** Lists that open from Other, with a way back to it. */
    const val READ_LIST = "read_list"
    const val TODO_LIST = "todo_list"

    val ORDER = listOf(ACTION, READ, COMING, LATER, OTHER)

    /** The tab names when the laptop sends none. */
    val LABELS = mapOf(ACTION to "Action", READ to "To read", COMING to "Coming up", LATER to "Do later", OTHER to "Other")

    /** One tab's label on its chip: the count after the name, or under it at large text sizes. `due` (Do later only)
     *  is how many parked to-dos are overdue or P0: a parked deadline never goes quiet (skeptic review). */
    fun chip(name: String, count: Int, large: Boolean, due: Int = 0): String {
        val n = if (due > 0) "$count ($due due)" else "$count"
        return if (large) "$name\n$n" else "$name · $n"
    }

    /** What TalkBack says for a tab chip ("Action, 3 cards, tab 1 of 5"). */
    fun spoken(name: String, count: Int, index: Int = -1, due: Int = 0): String {
        val what = when (count) { 0 -> "nothing here"; 1 -> "1 card"; else -> "$count cards" }
        val late = if (due > 0) ", $due due" else ""
        val pos = if (index >= 0) ", tab ${index + 1} of ${ORDER.size}" else ""
        return "$name, $what$late$pos"
    }

    /** The overview's section id for a tab. */
    fun ovId(tab: String): String = if (tab == READ) "read" else tab

    /** True when the laptop sends the Inbox as tabs (protocol with `overview.tabs`). */
    fun isTabs(overviewTabs: Boolean, sectionIds: List<String>): Boolean = overviewTabs && LATER in sectionIds

    /** The tab a sub-list belongs to: Back and the chip row's highlight follow it. */
    fun parentOf(section: String): String = when (section) {
        READ_LIST, TODO_LIST -> OTHER
        in ORDER -> section
        else -> ACTION
    }

    /** The tab to show: the one asked for, or Action (the app opens there, and an unknown id lands there too). */
    fun settle(section: String): String = if (section in ORDER || section == READ_LIST || section == TODO_LIST) section else ACTION

    /** The line that shows at once while an answer goes: what the button does, in his words. */
    fun sendLine(action: String, label: String, title: String, kind: String, who: String): String {
        val what = title.ifBlank { who }.trim().trimEnd('.')
        return when (action) {
            "done" -> if (kind == "todo") "Marking done: $what" else "Done: $what"
            "dismiss" -> "Dismissing: $what"
            "do_later" -> "Moving to Do later: $what"
            "undo_later" -> "Back to the Inbox: $what"
            else -> "Sending to $who: $label"
        }
    }

    /** The tab a card moved to, by name, for the line on its open page ("This card is now in Do later"). */
    fun tabName(id: String, labels: Map<String, String> = LABELS): String = labels[id] ?: LABELS[id] ?: id

    // Only the laptop's own pages (security review): a link to anywhere else stays on the open page, where its whole
    // text shows, and never opens from one tap on the list.
    private val MD_LINK = Regex("\\[[^\\]\\n]{1,200}\\]\\(/(?:view|file)\\?[^)\\s]{1,2000}\\)")
    private val LINK_LINE = Regex("^\\s*${MD_LINK.pattern}(?:\\s*·\\s*${MD_LINK.pattern})*\\s*$")

    /** The card's line of links ("[See the 3 images](/view?...) · [Open the note](/view?...)"), the first line of its
     *  text when the laptop put them there and every one is the laptop's own page, or "". The list card shows it
     *  under the summary. */
    fun linkLine(body: String): String {
        val first = body.trimStart().lineSequence().firstOrNull().orEmpty()
        return if (LINK_LINE.matches(first)) first.trim() else ""
    }

    /** "Moved here Sat Dec 19" style stamp under a Do later card, from the laptop's time; "" when it has none. */
    fun movedLine(stamp: String): String = if (stamp.isBlank()) "" else "Moved here $stamp"

    /** One folded group under Other. */
    data class Group(val id: String, val title: String, val count: Int, val line: String)

    /** Other's groups, in order, from the laptop's lines and what the app holds. Empty groups are left out. History
     *  (Dismissed and Read) comes last and is not part of the tab's count. */
    fun otherGroups(lines: List<Group>, dismissed: Int, read: Int): List<Group> {
        val known = listOf("fyi", "workers", "waiting", "later", "closed", "answers")
        val out = lines.filter { it.count > 0 }.sortedBy { known.indexOf(it.id).let { i -> if (i < 0) known.size else i } }
            .toMutableList()
        if (dismissed > 0) out.add(Group("dismissed", "Dismissed", dismissed, "Removed lately. Open one to bring it back."))
        if (read > 0) out.add(Group("read", "Read", read, "Marked done in the last two days."))
        return out
    }

    /** An empty tab's title and line: what lands there (design review). */
    fun empty(tab: String): Pair<String, String> = when (tab) {
        READ -> "Nothing new to read" to "Finished work you asked about shows up here."
        COMING -> "Nothing due this week" to "Your to-dos due in the next seven days show here. Add one below."
        LATER -> "Nothing saved for later" to "Tap Do later on any card to keep it here. No reminders."
        OTHER -> "Nothing else" to "Upkeep, workers and history show here."
        READ_LIST -> "Nothing read lately" to "What you marked done stays here for two days."
        TODO_LIST -> "Nothing on your to-do list" to "Your own steps show here: book, buy, sign, restart. Add one below."
        else -> "Nothing waits on you" to "New asks show up here and as a notification."
    }

    /** The number in a line the laptop wrote ("5 done with nothing to read"), or 1 when it names none. */
    fun countIn(short: String): Int = Regex("\\d+").find(short)?.value?.toIntOrNull() ?: 1
}
