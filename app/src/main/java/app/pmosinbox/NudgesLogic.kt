package app.pmosinbox

/**
 * The Nudges tab's rules (Switchboard 1.9.0, nudges task 9, rt-24f8c2241fca). Abhi, Sat Dec 19 2026 ~6:55 PM MYT: "Why
 * will the review tab take so long?" So 1.9.0 ships one segment, Backlog: the shadow run of his Gmail backlog in six
 * buckets, Wrong with one correction sheet on every email, and the one ask, "Turn on labels and archive". Tonight, This
 * week, Rules, Undo in the tab, narrow rules, Do it and Tomorrow, and the badge come in 1.9.1.
 *
 * The laptop's feed is described in workstreams/nudges/2026-12-19-nudges-tab-feed-contract.md (pm-os). Every text
 * field arrives already phone-masked and is shown as given. Nothing here changes Gmail: a Wrong mark is recorded only,
 * and his yes is parked for CoS, which turns labels and archive on.
 *
 * Pure logic on plain values, so it is unit tested; NudgesTab reads the JSON and draws.
 */
object NudgesLogic {
    const val OVERVIEW = "/api/nudges"
    const val ITEMS = "/api/nudges/items"
    const val WRONG = "/api/nudges/wrong"
    const val APPROVE = "/api/nudges/approve"
    /** 1.9.1 (rt-56f1e0e8b09b): the whole email, read now on the laptop, and his own words on one nudge. */
    const val EMAIL = "/api/nudges/email"
    const val ANSWER = "/api/nudges/answer"
    /** His own words on one nudge, at most this many characters (the laptop refuses longer). */
    const val ANSWER_MAX = 1000
    /** The feed protocol this app reads. A newer laptop still answers in this shape for the fields used here. */
    const val PROTOCOL = 1
    /** A bucket page asks for this many emails at a time (the laptop allows up to 100). */
    const val PAGE = 40
    /** The note on a Wrong mark, at most this many characters (the laptop refuses longer). */
    const val NOTE_MAX = 500
    /** While a page has emails not read from Gmail yet, ask again after this long. */
    const val PENDING_REPOLL_MS = 3_000L
    /** And stop asking after this many tries, so a page whose emails can't be read never polls for ever. */
    const val PENDING_MAX_TRIES = 20

    /** The six buckets, always in this order. */
    val BUCKETS = listOf("flag", "archive", "label", "file", "later", "leave")

    data class Kind(val kind: String, val name: String, val count: Int)
    data class Bucket(val bucket: String, val name: String, val help: String, val count: Int, val wrong: Int,
                      val kinds: List<Kind>,
                      /** 1.9.3: the laptop's Done today bucket (`"done": true`), drawn first in the tab. */
                      val done: Boolean = false)
    data class Ask(val key: String, val title: String, val button: String, val body: String, val state: String,
                   val line: String, val runAt: String, val archive: Int = -1, val label: Int = -1, val skipped: Int = -1)
    data class Choice(val key: String, val name: String)
    data class Wrong(val want: String, val wantName: String, val scope: String, val note: String, val own: Boolean)
    data class Item(val id: String, val kind: String, val kindName: String, val bucket: String, val label: String,
                    val why: String, val received: String, val title: String, val summary: String, val meta: String,
                    val link: String, val pending: Boolean, val from: String, val sensitive: Boolean, val wrong: Wrong?,
                    /** 1.9.1: the card shape, its options, whether the whole email can be read here, his last words. */
                    val brief: BriefCard.Brief? = null, val options: List<Option> = emptyList(),
                    val readable: Boolean = false, val answered: String = "", val chat: Boolean = false,
                    /** The desktop Gmail address for the email (nudge_tab.gmail_links), handed to the Gmail app. */
                    val webLink: String = "")
    /** One option on a nudge's card: what he can tap, and in one line what it does. */
    data class Option(val key: String, val label: String, val outcome: String)
    /** One source Nudges reads (Gmail, WhatsApp, Messages): whether it is read now, why not, and the phone screen that
     *  turns it on ("phone_feed") when the phone can. */
    data class Source(val source: String, val name: String, val on: Boolean, val line: String, val fix: String)

    // --- the overview ------------------------------------------------------------------------------------------------

    /** The buckets to draw: in the laptop's order, any with no emails left out. */
    fun shownBuckets(all: List<Bucket>): List<Bucket> =
        BUCKETS.mapNotNull { b -> all.firstOrNull { it.bucket == b } }.filter { it.count > 0 } +
            all.filter { it.bucket !in BUCKETS && it.count > 0 }

    /**
     * 1.9.3 (rt-653a6d27828a; Abhi, Mon Dec 21 2026 ~12:00 PM MYT: "Where is the list of nudges to review? The nudges
     * tab has the full backlog"): the Done today bucket goes on top of the tab, above the chats and texts, and the
     * rest stay where they were. First the Done ones, then the others, each in shownBuckets order.
     */
    fun splitDone(all: List<Bucket>): Pair<List<Bucket>, List<Bucket>> = shownBuckets(all).partition { it.done }

    /** "Label and archive · 9" for the bucket's heading. */
    fun bucketTitle(b: Bucket): String = "${b.name} · ${b.count}"

    /** The line under a bucket's heading: "3 kinds · 1 marked Wrong". */
    fun bucketLine(b: Bucket): String = listOfNotNull(
        when (b.kinds.size) { 0 -> null; 1 -> "1 kind"; else -> "${b.kinds.size} kinds" },
        if (b.wrong > 0) "${b.wrong} marked Wrong" else null,
    ).joinToString(" · ")

    /** One kind's row: "Newsletters · 9". */
    fun kindTitle(k: Kind): String = "${k.name} · ${k.count}"

    /** What TalkBack reads for a kind row. */
    fun kindSpoken(bucket: Bucket, k: Kind): String =
        "${k.name}, ${emails(k.count)}, in ${bucket.name}. Opens the list."

    fun emails(n: Int): String = if (n == 1) "1 email" else "$n emails"

    /** Nothing to show: no run yet, or a run with no emails. */
    fun empty(total: Int): Boolean = total <= 0

    /** The empty line, plain words. */
    fun emptyLine(askState: String): String =
        if (askState == "none") "No backlog run yet. CoS runs it again before your review, and it shows here."
        else "The backlog run found no emails."

    // --- the ask -----------------------------------------------------------------------------------------------------

    /** How the ask shows. NONE hides it; OPEN has the button; SENT and LIVE show the line only. */
    enum class AskShow { NONE, OPEN, SENT, LIVE }

    fun askShow(state: String): AskShow = when (state) {
        "open" -> AskShow.OPEN
        "sent" -> AskShow.SENT
        "live" -> AskShow.LIVE
        else -> AskShow.NONE
    }

    /** The button can be pressed only while the laptop answers: his yes is for the run on screen, so it is never
     *  held on the phone (the contract: "Do not queue it offline"). Nor while his Wrong marks wait on the phone: the yes
     *  would cover emails he said to leave alone. Null when it can be pressed, else why not. */
    fun askBlocked(reachable: Boolean, heldMarks: Int): String? = when {
        !reachable -> "The laptop can't be reached. Your yes is for the run on screen, so it isn't held. Try again when the laptop is back."
        heldMarks > 0 -> "Your Wrong marks are still on the phone. Say yes once they reach the laptop."
        else -> null
    }

    /** What the laptop said about a held item: the Nudges routes say why in "error" (nudge_tab.py), the others in "text". */
    fun outboxSaid(path: String, text: String, error: String): String =
        text.ifBlank { if (path == WRONG || path == ANSWER) error else "" }

    /** What the phone says after his tap, from the laptop's answer. `ok` is true when the yes was recorded. */
    data class Said(val ok: Boolean, val text: String, val reload: Boolean)

    fun approveSaid(code: Int, error: String): Said = when {
        code in 200..299 -> Said(true, "Sent to CoS. Labels and archive turn on once CoS sets them, and nothing changes before that.", true)
        code == 409 -> Said(false, error.ifBlank { "The backlog was checked again since you opened it, so look it over again." }
            .let { sentence(it) }, true)
        code == 403 -> Said(false, sentence(error.ifBlank { "Only a paired device can say yes." }) + " Pair again from Settings.", false)
        code == 0 -> Said(false, "The laptop did not answer, so your yes may not have reached it. Try again when it's back.", false)
        code == -1 -> Said(false, "Not paired. Open Settings and pick Pair again.", false)
        code == 404 -> Said(false, "The laptop is still on the older server. Try again once it updates.", false)
        else -> Said(false, sentence(error.ifBlank { "The laptop did not take it (HTTP $code)" }), true)
    }

    // --- an email ----------------------------------------------------------------------------------------------------

    /** The line under the title: when it came and why the run put it here. */
    fun itemLine(i: Item): String = listOf(i.received, i.why).filter { it.isNotBlank() }.joinToString(" · ")

    /** The Wrong line on an email, or null when it has none. */
    fun wrongLine(w: Wrong?): String? {
        if (w == null) return null
        val name = w.wantName.ifBlank { w.want }
        val head = if (!w.own || w.scope == "sender") "Marked Wrong for every email from this sender: $name"
            else "Marked Wrong: $name"
        return head + "." + (if (w.note.isNotBlank()) " Note: ${w.note}" else "")
    }

    /** What TalkBack reads for an email row. */
    fun itemSpoken(i: Item, held: String?): String = listOfNotNull(
        if (i.pending) "Not read from Gmail yet" else i.title,
        i.summary.takeIf { it.isNotBlank() && !i.pending },
        itemLine(i).takeIf { it.isNotBlank() },
        if (i.label.isNotBlank()) "Label ${i.label}" else null,
        held ?: wrongLine(i.wrong),
    ).map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }.joinToString(". ", postfix = ".")

    /** The choices on the correction sheet: what should happen instead. The email's own bucket is left out, since
     *  that is what the run already does. */
    fun wantsFor(bucket: String, wants: List<Choice>): List<Choice> = wants.filter { it.key != bucket }

    /** "Every email from this sender" needs a sender the run could read; a private sender is marked one at a time. */
    fun senderScopeOk(from: String): Boolean = from.isNotBlank()

    /** The note as the laptop keeps it (spaces collapsed), or null when it is too long. */
    fun note(raw: String): String? {
        val n = raw.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        return if (n.length > NOTE_MAX) null else n
    }

    /** The sheet can save once a want is picked and the note fits. Null when it can, else the reason. */
    fun saveBlocked(want: String?, scope: String, from: String, note: String): String? = when {
        want.isNullOrBlank() -> "Pick what should happen instead."
        scope == "sender" && !senderScopeOk(from) -> "This email's sender is kept private, so mark just this email."
        note(note) == null -> "Keep the note under $NOTE_MAX characters."
        else -> null
    }

    /** After a Wrong mark or a clear: the line, and whether the page reloads. `held` is true when it waits on the phone. */
    fun wrongSaid(code: Int, error: String, clear: Boolean, held: Boolean): Said = when {
        held -> Said(true, if (clear) "Held on the phone. The mark comes off when the laptop is back."
            else "Held on the phone. It's recorded when the laptop is back. Nothing changes in Gmail.", false)
        code in 200..299 -> Said(true, if (clear) "Mark removed." else "Marked Wrong. Nothing changed in Gmail.", true)
        code == 404 -> Said(false, "That email is no longer in the backlog run. Pull down to see the latest.", true)
        code == 400 -> Said(false, sentence(error.ifBlank { "The laptop didn't take that mark" }), false)
        code == -1 -> Said(false, "Not paired. Open Settings and pick Pair again.", false)
        else -> Said(false, sentence(error.ifBlank { "The laptop did not take it (HTTP $code)" }), false)
    }

    /** A held mark's line on its email, until it is sent. */
    fun heldLine(clear: Boolean, wantName: String): String =
        if (clear) "Held on the phone: remove the Wrong mark. It goes when the laptop is back."
        else "Held on the phone: Wrong, ${wantName.ifBlank { "a change" }}. It goes when the laptop is back."

    /** The Held list's title for a mark that waits. */
    /** The held item's title. It is saved in the outbox file, so it never carries mail text: the mark itself names
     *  the email only by its id. */
    fun heldTitle(clear: Boolean, wantName: String): String =
        "Nudges · " + if (clear) "Remove Wrong mark" else "Wrong: ${wantName.ifBlank { "a change" }}"

    /** The one Gmail host "Open in Gmail" hands on. */
    fun gmailLink(scheme: String?, host: String?): Boolean = scheme == "https" && host == "mail.google.com"

    // --- 1.9.1: the card, his own words, sources (rt-56f1e0e8b09b) -------------------------------------------------

    /** What a tap on an option does: nothing ("Looks right" on an email with no mark), take a mark off, mark it Wrong
     *  with that want, or open the box for his own words. */
    sealed class Tap {
        object Nothing : Tap()
        object Clear : Tap()
        data class Mark(val want: String) : Tap()
        object Own : Tap()
    }

    fun tap(option: String, wants: List<Choice>, marked: Boolean): Tap = when {
        option == "own" -> Tap.Own
        option == "ok" -> if (marked) Tap.Clear else Tap.Nothing
        wants.any { it.key == option } -> Tap.Mark(option)
        else -> Tap.Nothing
    }

    /** The options to draw: the laptop's, or for an older laptop the same set built here. */
    fun optionsFor(i: Item, wants: List<Choice>): List<Option> = i.options.ifEmpty {
        if (i.chat) listOf(Option("own", "Something else", "Say in your own words what should happen."))
        else listOf(Option("ok", "Looks right", "Nothing to do. It stays as your rules have it.")) +
            wantsFor(i.bucket, wants).map { Option(it.key, it.name, "Marks it Wrong: ${it.name.lowercase()}. Nothing changes in Gmail now.") } +
            Option("own", "Something else", "Say in your own words what should happen.")
    }

    /** Which option is his current choice, for the tick: his own Wrong mark, else "Looks right". */
    fun chosen(i: Item): String = i.wrong?.takeIf { it.own }?.want ?: if (i.wrong == null) "ok" else ""

    /** The words can go once there are some and they fit. Null when they can, else why not. */
    fun answerBlocked(text: String): String? = when {
        text.isBlank() -> "Say what should happen."
        text.trim().length > ANSWER_MAX -> "Keep it under $ANSWER_MAX characters."
        else -> null
    }

    /** `line` (1.9.3, rt-12bfd55570dd): what the laptop did with his typed words when it could apply them at once,
     *  such as "Every new email from example.org is labelled and archived." Blank when a worker takes them. */
    fun answerSaid(code: Int, error: String, held: Boolean, line: String = ""): Said = when {
        held -> Said(true, "Held on the phone. Your words go to the Nudges worker when the laptop is back.", false)
        code in 200..299 && line.isNotBlank() -> Said(true, "Done. " + line.trim().take(LINE_MAX), true)
        code in 200..299 -> Said(true, "Sent. A Nudges worker acts on it or learns from it.", true)
        code == 404 -> Said(false, "That nudge is no longer here. Pull down to see the latest.", true)
        code == 400 -> Said(false, sentence(error.ifBlank { "The laptop didn't take that" }), false)
        code == -1 -> Said(false, "Not paired. Open Settings and pick Pair again.", false)
        else -> Said(false, sentence(error.ifBlank { "The laptop did not take it (HTTP $code)" }), false)
    }

    /** The longest laptop line the snack shows after his typed words. */
    const val LINE_MAX = 300

    /** His last words on a nudge, as the card shows them. */
    fun answeredLine(text: String): String? = text.trim().takeIf { it.isNotEmpty() }?.let { "You said: $it" }

    /** The held item's title, saved in the outbox file: never his words or the email's text. */
    const val ANSWER_HELD_TITLE = "Nudges · Your own words"

    /** The sources line under the Backlog heading: which are read, which are not. */
    fun sourcesLine(all: List<Source>): String {
        if (all.isEmpty()) return ""
        val on = all.filter { it.on }.map { it.name }
        val off = all.filter { !it.on }.map { it.name }
        return listOfNotNull(
            if (on.isNotEmpty()) "Reading ${names(on)}." else null,
            if (off.isNotEmpty()) "${names(off)} ${if (off.size == 1) "is" else "are"} off." else null,
        ).joinToString(" ")
    }

    private fun names(n: List<String>): String = when (n.size) {
        1 -> n[0]
        2 -> "${n[0]} and ${n[1]}"
        else -> n.dropLast(1).joinToString(", ") + " and " + n.last()
    }

    /** The browser half of "Open in Gmail": any browser but the Gmail app itself or the chooser. The phone's Gmail
     *  site opens the conversation (nudge_tab.gmail_links). */
    fun gmailInBrowser(pkg: String?): Boolean = pkg != null && pkg != GMAIL_APP && pkg != "android"
    const val GMAIL_APP = "com.google.android.gm"

    /** What "Open in Gmail" hands the Gmail app first (Abhi asked for the app, rt-c287ac448c12): the desktop address
     *  for the email, the form Gmail's own links take, else the phone address. Gmail documents no way in to one
     *  thread, so the app may show its inbox. "Open in browser" on the card is the sure path. Empty: no Gmail link. */
    fun gmailAppLink(link: String, webLink: String): String = listOf(webLink, link).firstOrNull {
        val u = runCatching { java.net.URI(it) }.getOrNull()
        u != null && gmailLink(u.scheme, u.host)
    }.orEmpty()

    /** The chats heading: "WhatsApp and Messages · 2". */
    fun chatsTitle(n: Int): String = "WhatsApp and Messages · $n"

    // --- 1.9.x: texts, the 30-day test set (rt-28475dbb799d) -----------------------------------------------------------

    /** A test-set text, by the laptop's id for it. */
    fun isText(id: String): Boolean = id.startsWith("sms-")

    fun textsTitle(eyes: Int): String = "Texts · $eyes ${if (eyes == 1) "needs" else "need"} your eyes"

    /** wrongSaid for a text: his answer is recorded, and nothing on the phone changes (never "Gmail" or "Wrong"). */
    fun forText(s: Said, held: Boolean): Said = when {
        held -> s.copy(text = "Held on the phone. It's recorded when the laptop is back.")
        s.ok -> s.copy(text = "Recorded. Nothing changes on your phone.")
        s.text.startsWith("That email") -> s.copy(text = "That text left the test set. Pull down to see the latest.")
        else -> s
    }

    /** His answer on a test-set text, in his words' own label. */
    fun textMarkLine(w: Wrong?): String? = w?.let { "You said: ${it.wantName.ifBlank { it.want }}." }

    /** What the Texts section says before any texts reached the laptop. */
    fun textsWaiting(laptopKnows: Boolean): String =
        if (laptopKnows) "Reading your texts. The last 30 days arrive over the next few minutes."
        else "Reading your texts. They show here once the laptop's Nudges are updated."

    // --- a bucket page -----------------------------------------------------------------------------------------------

    /** The page's heading: "Label and archive" or "Label and archive · Newsletters". */
    fun pageTitle(bucketName: String, kindName: String): String =
        if (kindName.isBlank()) bucketName else "$bucketName · $kindName"

    /** A next page appended under what is shown: one row per email, the newer copy of a repeat kept. */
    fun merge(shown: List<Item>, more: List<Item>): List<Item> {
        val fresh = more.associateBy { it.id }
        val kept = shown.map { fresh[it.id] ?: it }
        val ids = kept.map { it.id }.toSet()
        return kept + more.filter { it.id !in ids }
    }

    /** Ask again for a page while emails on it are still being read, a bounded number of times. */
    fun repoll(pending: Int, tries: Int): Boolean = pending > 0 && tries < PENDING_MAX_TRIES

    /** The line at the end of a page: "Showing 40 of 120". */
    fun countLine(shown: Int, total: Int): String =
        if (total <= shown) emails(total) else "Showing $shown of $total"

    /** "Ends with a period." for a laptop line that may not. */
    fun sentence(s: String): String {
        val t = s.trim()
        if (t.isEmpty()) return t
        val c = t.replaceFirstChar { it.uppercaseChar() }
        return if (c.last() in ".!?") c else "$c."
    }
}
