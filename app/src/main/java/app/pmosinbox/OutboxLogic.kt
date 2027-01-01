package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject

/**
 * The offline queue's rules (Switchboard 1.8.4, rt-24fa529a1991). Abhi, Sat Dec 19 2026 ~3:00 PM MYT: "if my laptop is
 * offline tasks should be able to be queued for later". While the laptop cannot be reached, what he sends (a CoS
 * message, an Inbox answer or button, a to-do, a message to a worker, a new worker) waits on the phone as "Held on the
 * phone", where he can edit or cancel it, and goes in the order he sent it once the laptop answers. Each keeps the
 * client id it got when he pressed Send, and the laptop keeps every id it accepted for 7 days (inbox_server
 * remember_sent), so a send that got through just as the link dropped is never done twice. An answer to a card that
 * changed or closed meanwhile is refused by the laptop (it checks the card's version) and shows here as "Not sent",
 * never applied to the newer card. Pure logic, so it is unit tested; Outbox keeps the items and sends them.
 */
object OutboxLogic {
    /** At most this many items wait at once; Send then says the queue is full instead of holding more. */
    const val MAX_ITEMS = 40
    /** A sent item stays in the list this long as "Sent", so he sees it went. */
    const val SENT_SHOWN_MS = 10 * 60_000L
    /** A "Not sent" item stays until he removes it, or this long. */
    const val FLAGGED_KEPT_MS = 7 * 24 * 3600_000L
    /** An item held longer than this is flagged, never sent: the laptop keeps sent ids for 7 days, so an older
     *  resend could run twice, and the text is likely out of date (security review). */
    const val HELD_MAX_MS = 6 * 24 * 3600_000L
    const val TOO_OLD = "Held for more than 6 days, so it was not sent. Check it and send it again if it still applies."
    /** Each waiting item carries its images on the phone, at most this many. */
    const val MAX_IMAGES = 10
    /** Tries that got an answer from the laptop (busy, refused, an error) before the item is flagged instead of
     *  tried again, so one item the laptop keeps refusing never holds up everything behind it (code review). */
    const val MAX_ANSWERED_TRIES = 5
    /** The wait after a try that got no answer: the next poll or app action that reaches the laptop sends it. */
    const val NO_ANSWER_WAIT_MS = 30_000L
    /** Images uploaded for an item are named again on later tries for this long (the laptop keeps them 30 days),
     *  so retries never use up the laptop's hourly image allowance. */
    const val UPLOAD_REUSE_MS = 3 * 24 * 3600_000L

    const val QUEUED = "queued"
    const val SENDING = "sending"
    const val SENT = "sent"
    const val NOT_SENT = "not_sent"

    /** The part of a held item the rules read (plain values, so the unit tests need no JSON). */
    interface Line {
        val title: String
        val createdAt: Long
        val state: String
        val note: String
        val tries: Int
        val nextTryAt: Long
        val doneAt: Long
        val tookAt: Long get() = 0L
        val waiting: Boolean get() = state == QUEUED || state == SENDING
    }

    /** What he sent and where it goes. `field` is the body's editable text ("text" or "brief"), empty when the item is
     *  a button or option that cannot be edited. `card` is the Inbox card key an answer is for. */
    data class Item(
        val id: String,
        val kind: String,
        val path: String,
        val body: JSONObject,
        override val title: String,
        val textField: String,
        override val createdAt: Long,
        override var state: String = QUEUED,
        override var note: String = "",
        override var tries: Int = 0,
        override var nextTryAt: Long = 0L,
        override var doneAt: Long = 0L,
        var images: List<String> = emptyList(),
        val card: String = "",
        var resultId: String = "",
        var uploaded: List<String> = emptyList(),
        var uploadedAt: Long = 0L,
        /** When he tapped (2.0.0): never changed by holding, editing or sending again. Null for what carries none. */
        val tap: AnswerLogic.Tap? = null,
        /** When the laptop took it, for one the phone called unsent until the laptop said it had it (build 40). */
        override var tookAt: Long = 0L,
    ) : Line {
        val text: String get() = if (textField.isEmpty()) "" else body.optString(textField)
        val editable: Boolean get() = textField.isNotEmpty() && state == QUEUED
        val cancellable: Boolean get() = state == QUEUED || state == NOT_SENT || state == SENT

        fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("path", path).put("body", body)
            .put("title", title).put("field", textField).put("created_at", createdAt).put("state", state).put("note", note)
            .put("tries", tries).put("next_try_at", nextTryAt).put("done_at", doneAt).put("images", JSONArray(images))
            .put("card", card).put("result_id", resultId)
            .put("uploaded", JSONArray(uploaded)).put("uploaded_at", uploadedAt)
            .put("tap", tap?.text().orEmpty()).put("took_at", tookAt)

        companion object {
            /** An item read back from the phone's file; null when it is not one this app wrote. */
            fun fromJson(j: JSONObject): Item? {
                val id = j.optString("id")
                val path = j.optString("path")
                if (!ID.matches(id) || path !in PATHS) return null
                val body = j.optJSONObject("body") ?: return null
                val imgs = j.optJSONArray("images")
                val images = (0 until (imgs?.length() ?: 0)).map { imgs!!.optString(it) }.filter { IMAGE.matches(it) }
                return Item(id, j.optString("kind"), path, body, j.optString("title"), j.optString("field"),
                    j.optLong("created_at"), j.optString("state", QUEUED).let { if (it == SENDING) QUEUED else it },
                    j.optString("note"), j.optInt("tries"), j.optLong("next_try_at"), j.optLong("done_at"),
                    images.take(MAX_IMAGES), j.optString("card"), j.optString("result_id"),
                    strings(j.optJSONArray("uploaded")).filter { UPLOAD_ID.matches(it) }.take(MAX_IMAGES),
                    j.optLong("uploaded_at"),
                    AnswerLogic.Tap.parse(j.optString("tap")), j.optLong("took_at"))
            }
        }
    }

    /** The routes a held item may go to: the same ones the laptop keeps client ids for. */
    val PATHS = setOf("/api/cos/send", "/api/inbox/answer", "/api/inbox/dismiss", "/api/inbox/act", "/api/inbox/todo",
        "/api/session/send", "/api/workers/new",
        // 1.9.0: a Wrong mark in the Nudges tab. The same mark twice is the same state on the laptop, so a resend is
        // harmless. His yes to labels and archive is never held: it is for the run on screen (NudgesLogic.askBlocked).
        NudgesLogic.WRONG,
        // 2.0.0: Got it and his typed words on a Today item, and Undo of Got it. Other buttons are never held (ActionSheet).
        // The laptop has to keep their client ids (QUEUEABLE in inbox_server.py), as for every route here.
        TodayApi.CLEAR, TodayApi.ACTION, TodayApi.BACK,
        // Build 40: Drop. It never answers, and the laptop refuses one for a card that changed.
        TodayApi.DROP,
        // 1.9.1: his own words on one nudge. The laptop keeps the same words once, so a resend is harmless.
        NudgesLogic.ANSWER)
    private val ID = Regex("^[A-Za-z0-9_-]{8,64}$")
    private val UPLOAD_ID = Regex("^[0-9]{8}-[0-9]{6}-[0-9a-f]{8}$")
    private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
    private val IMAGE = Regex("^[A-Za-z0-9_-]{8,64}-\\d{1,2}\\.jpg$")

    /** Hold a new send instead of trying it now: the laptop missed its last check, or something already waits (so the
     *  order he sent things in holds). */
    fun holdFirst(lastOkAt: Long, failSince: Long, waiting: Int): Boolean =
        waiting > 0 || (failSince > 0 && failSince >= lastOkAt)

    /** What one try at sending an item came to. */
    sealed class Outcome {
        /** The laptop took it (or had already taken it: the same client id again). */
        class Sent(val resultId: String) : Outcome()
        /** The laptop said no for good: a card that changed or closed, a refused line. Never tried again. */
        class NotSent(val why: String, /** Only errors came back, so the laptop may still have it: ask before saying so. */ val unsure: Boolean = false) : Outcome()
        /** Try again after `waitMs`, and stop for now: later items wait behind it, in order. */
        class Later(val why: String, val waitMs: Long) : Outcome()
    }

    /**
     * Sorts the laptop's answer. `code` is the HTTP status, 0 when no answer came (no network, a timeout), -1 when the
     * laptop says this device is no longer paired. The texts are the laptop's own when it gave one.
     */
    fun outcome(code: Int, state: String, text: String, id: String, tries: Int, path: String = ""): Outcome {
        val said = text.trim()
        return when {
            code in 200..299 -> Outcome.Sent(id)
            // A Wrong mark for an email the backlog run no longer has (it was run again meanwhile): kept is pointless.
            path == NudgesLogic.WRONG && code == 404 -> Outcome.NotSent(NUDGE_GONE)
            path == NudgesLogic.ANSWER && code == 404 -> Outcome.NotSent(ANSWER_GONE)
            code == 0 -> Outcome.Later("The laptop did not answer.", NO_ANSWER_WAIT_MS)
            code == -1 -> Outcome.Later("Not paired. Pair again from Settings; it sends after that.", 0L)
            // Answered with a wait or an error MAX_ANSWERED_TRIES times: flagged, so the items behind it go.
            tries + 1 >= MAX_ANSWERED_TRIES && (code == 429 || code == 404 || code == 403 || code >= 500 ||
                state == "full" || state == "limited") ->
                Outcome.NotSent(said.ifBlank { gaveUp(code) }, unsure = true)
            // Rate limits and a full CoS outbox clear on their own: wait, then try again.
            code == 429 || state == "full" || state == "limited" -> Outcome.Later(said.ifBlank { "The laptop is busy." }, backoff(tries))
            code == 409 && state == "busy" -> Outcome.NotSent(said.ifBlank { "That ask was already answered. Nothing more was sent." })
            code == 409 -> Outcome.NotSent(said.ifBlank { GONE })
            code == 404 -> Outcome.Later("The laptop's server is older than this app. It sends once the laptop updates.", backoff(tries))
            code == 403 -> Outcome.Later("The laptop refused the request for now. It tries again.", backoff(tries))
            code >= 500 -> Outcome.Later("The laptop is busy (HTTP $code).", backoff(tries))
            else -> Outcome.NotSent(said.ifBlank { "The laptop did not take it (HTTP $code). Nothing was sent." })
        }
    }

    // --- a message that says it didn't send (build 40, rt-5400e1978211) ---------------------------------------------
    // Abhi, Thu Dec 31 2026 ~7:55 AM PT: "This old message is stuck and no way to send it". CoS had read it hours before: the
    // laptop took it, only errors came back, and after five of them the phone called it unsent for good.

    fun gaveUp(code: Int): String = "The laptop kept answering with an error (HTTP $code), so the phone can't tell if this arrived. Send again never puts it in twice."
    /** An ISO time in ms, 0 when it is none. */
    fun millis(at: String): Long = try { java.time.OffsetDateTime.parse(at).toInstant().toEpochMilli() } catch (e: Exception) { 0L }
    const val NOT_THERE = "The laptop doesn't have it."
    const val ALREADY = "The laptop already has this one, so nothing was sent again."
    const val OUT_OF_DATE = "This is more than 6 days old, so it can't go by itself. Copy it and send it as a new message."

    // An edit he made after his first words arrived (2.0.1, rt-16a71f85f984).
    const val EDITED = "Your first words reached the laptop, and this edit didn't. Send again sends it as a new message."
    const val EDITED_STUCK = "Your first words reached the laptop, so this edit wasn't sent. Copy it and send it on its own."
    /** Plain messages. Anything else (an answer to a card, a new worker) would act a second time. */
    private val AS_NEW = setOf("/api/cos/send", "/api/session/send")
    fun asNew(path: String): Boolean = path in AS_NEW
    /** `old`: Send again refuses it by then. */
    fun editNote(path: String, old: Boolean = false): String = if (asNew(path) && !old) EDITED else EDITED_STUCK

    /** What the laptop says about a client id: it has it with these words (since `at`), it has it with other words, it doesn't have it,
     *  it can't say (busy, or an older server), or nothing came back. */
    sealed class Known {
        class Yes(val id: String, val at: Long) : Known()
        object No : Known()
        object Other : Known()
        object Unsaid : Known()
        object Silent : Known()
    }

    /** `GET /api/sent?path=&client_id=&words=`: a question only, nothing is sent. A 404 is a laptop without it. */
    const val SENT_ROUTE = "/api/sent"
    /** `same`: the yes names the words it was asked about. A laptop from before 2.0.1 goes by the id alone, and its yes may be for his
     *  first words, so it says nothing: Send again is safe there, since the same id never goes in twice. */
    fun known(code: Int, has: Any?, id: String, at: Long, other: Boolean = false, same: Boolean = true): Known = when {
        code != 200 || has !is Boolean || has && !same -> Known.Unsaid
        has -> Known.Yes(id, at)
        other -> Known.Other
        else -> Known.No
    }

    /** The words of a message as the laptop tells them apart (inbox_server._words_hash): spacing doesn't count, and only this leaves the
     *  phone with the question. */
    fun wordsHash(body: JSONObject): String {
        val words = body.opt("text") as? String ?: body.opt("brief") as? String ?: ""
        val even = words.split { it.isWhitespace() || it == '\u0085' }.joinToString(" ")
        return java.security.MessageDigest.getInstance("SHA-256").digest(even.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }
    private inline fun String.split(gap: (Char) -> Boolean): List<String> {
        val out = mutableListOf<String>()
        var from = -1
        for (i in indices) if (gap(this[i])) { if (from >= 0) out.add(substring(from, i)); from = -1 } else if (from < 0) from = i
        if (from >= 0) out.add(substring(from))
        return out
    }

    /** With no answer at all to this many in a row the laptop is gone, and the rest wait for the next round. One never ends it. */
    const val SILENT_MAX = 3
    fun <T> round(items: List<T>, ask: (T) -> Known, take: (T, Known) -> Unit) {
        var silent = 0
        for (item in items) {
            val k = ask(item)
            silent = if (k == Known.Silent) silent + 1 else 0
            if (silent >= SILENT_MAX) return
            take(item, k)
        }
    }

    /** The same words and pictures as a message of its own: a new id, and written now, when he tapped. */
    fun fresh(item: Item, id: String, now: Long): Item = Item(id, item.kind, item.path, JSONObject(item.body.toString()).put("client_id", id),
        item.title, item.textField, now, images = item.images, uploaded = item.uploaded, uploadedAt = item.uploadedAt)

    /** Ask about it when the laptop is back: it says it didn't send, and the laptop still keeps its id. */
    fun askAbout(item: Line, now: Long): Boolean = item.state == NOT_SENT && now - item.createdAt < KNOWN_MS
    /** The laptop keeps an id for 7 days. A little less, so its answer is still about this one. */
    private const val KNOWN_MS = HELD_MAX_MS + 20 * 3600_000L

    /** Whether an unsent message is still drawn at its place: one the laptop turned out to have goes as soon as the chat shows it. */
    fun drawn(item: Line, words: String, resultId: String, now: Long, inFeed: Set<String>, his: List<Pair<String, Long>>): Boolean =
        item.state == NOT_SENT || item.state == SENT && now - item.doneAt < SHOWN_MS && (resultId.isEmpty() || resultId !in inFeed) && inChat(words, item.createdAt, his) == null
    const val SHOWN_MS = 30_000L

    /** Only words are compared here, so a message with a picture, or one the laptop said it doesn't have, is never settled this way. */
    fun byWords(state: String, note: String, images: Int): Boolean = state == NOT_SENT && images == 0 && note != NOT_THERE

    /** Asked once when the laptop answers again, then at most this often. */
    const val ASK_EVERY_MS = 10 * 60_000L

    /** The time a CoS chat already shows these exact words of his, when a laptop can't be asked: a turn of his since he wrote it.
     *  Short ones ("yes") are left alone, since he may have typed the same again about something else. */
    fun inChat(words: String, createdAt: Long, his: List<Pair<String, Long>>): Long? {
        val w = words.trim()
        if (w.length < 20) return null
        return his.firstOrNull { (said, at) -> at >= createdAt - 60_000L && (said.trim() == w || said.trim() == "(phone) $w") }?.second
    }

    /** Where it sits among the chat's turns (their times, 0 for one without): before the first later one, or after all of them. */
    fun place(at: Long, turns: List<Long>): Int = turns.indexOfFirst { it > at }.let { if (it < 0) turns.size else it }

    /** The ones the CoS chat shows at their own time: unsent, and any the laptop turned out to have. */
    fun atItsTime(item: Line): Boolean = item.state == NOT_SENT || item.state == SENT && item.tookAt > 0

    const val ANSWER_GONE = "The laptop could not place your words on that nudge. Say them to CoS instead."
    const val NUDGE_GONE = "That email is no longer in the backlog run, so the Wrong mark was not kept. Open Nudges to see the latest run."

    const val GONE = "The card changed or closed while this waited, so nothing was sent. Open the Inbox to answer the card as it is now."

    /** 30 s, 1, 2, 4 min, then every 5 min. */
    fun backoff(tries: Int): Long = (30_000L shl tries.coerceIn(0, 4)).coerceAtMost(300_000L)

    /** The next item to send, in the order he sent them: the first one waiting. Null when there is none, or when it
     *  must wait out its backoff (the ones behind it wait too). `force` (Send now) skips the backoff. */
    fun <T : Line> next(items: List<T>, now: Long, force: Boolean): T? {
        val first = items.firstOrNull { it.state == QUEUED } ?: return null
        return if (force || first.nextTryAt <= now) first else null
    }

    /** A waiting item held past HELD_MAX_MS. */
    fun tooOld(item: Line, now: Long): Boolean = item.state == QUEUED && now - item.createdAt > HELD_MAX_MS

    /** Whether Try again may send it once more: it waits, or it was refused and isn't out of date. The same client id goes, so
     *  nothing runs twice, and the laptop checks the card again. */
    fun canRetry(item: Line, now: Long): Boolean = item.state == QUEUED || item.state == NOT_SENT && now - item.createdAt < HELD_MAX_MS

    /** The words he typed that a body carries, whichever screen made it. */
    fun words(body: org.json.JSONObject): List<String> = listOf("text", "brief", "note", "comment").map { body.optString(it) }.filter { it.isNotBlank() }

    /** The card a held item answers, "" for a message that answers none. A typed ask on a card names it only in its body. */
    fun answers(item: Item): String = item.card.ifEmpty { if (item.path.startsWith("/api/today/") || item.path in setOf("/api/inbox/answer", "/api/inbox/act")) item.body.optString("key").ifEmpty { item.body.optString("id") } else "" }

    /** Drops sent items after SENT_SHOWN_MS and "Not sent" ones after FLAGGED_KEPT_MS. */
    fun <T : Line> prune(items: List<T>, now: Long): List<T> = items.filter {
        when (it.state) {
            SENT -> now - it.doneAt < SENT_SHOWN_MS
            NOT_SENT -> now - it.doneAt < FLAGGED_KEPT_MS
            else -> true
        }
    }

    /** One line for an item's state, the same in the list, a CoS bubble and an Inbox card's place. */
    fun stateLine(item: Line, now: Long, clock: (Long) -> String): String = when (item.state) {
        QUEUED -> "Held on the phone since ${clock(item.createdAt)}. It sends when the laptop is back." +
            (if (item.tries > 0 && item.note.isNotBlank()) " Last try: ${item.note}" else "")
        SENDING -> "Sending now…"
        SENT -> "Sent at ${clock(if (item.tookAt > 0) item.tookAt else item.doneAt)}."
        else -> "Not sent: ${item.note.ifBlank { GONE }}"
    }

    /** The header's short count: "2 held" while something waits, "1 not sent" when only refusals are left. */
    fun headerCount(items: List<Line>): String {
        val held = items.count { it.waiting }
        val notSent = items.count { it.state == NOT_SENT }
        return listOfNotNull(if (held > 0) "$held held" else null, if (notSent > 0) "$notSent not sent" else null)
            .joinToString(" · ")
    }

    /** A held Inbox answer's title, from the line the Inbox showed when it was sent ("Sending to Nudges: b · Weekly")
     *  and the card's own title, so the Held list says what it answers. */
    fun titleFor(line: String, card: String): String {
        val l = line.trim()
        val head = when {
            l.startsWith("Sending your answer") -> "Your answer" + l.removePrefix("Sending your answer")
            l.startsWith("Sending to ") -> "To " + l.removePrefix("Sending to ")
            l.startsWith("Closing ") -> "Close " + l.removePrefix("Closing ")
            l.startsWith("Marking ") -> "Mark " + l.removePrefix("Marking ")
            else -> l
        }.removeSuffix("…")
        val c = card.trim().lineSequence().firstOrNull().orEmpty().take(80)
        return if (c.isEmpty() || head.contains(c)) head else "$head · $c"
    }

    /** The edited text, cut the way the box that wrote it cuts. Null when it is empty (cancel it instead). */
    fun edited(field: String, text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        return t.take(if (field == "brief") 4000 else 2000)
    }

    /** What a sent run tells him in one notification, or null for none (all of it went within 2 minutes, while he
     *  watched). */
    fun summary(sent: List<Line>, notSent: List<Line>, now: Long): Pair<String, String>? {
        val late = sent.filter { now - it.createdAt > 120_000L }
        return when {
            notSent.isNotEmpty() -> (if (notSent.size == 1) "1 held item was not sent" else "${notSent.size} held items were not sent") to
                notSent.joinToString("\n") { "${it.title}: ${it.note.ifBlank { GONE }}" }
            late.isNotEmpty() -> (if (late.size == 1) "Sent 1 held item" else "Sent ${late.size} held items") to
                late.joinToString("\n") { it.title }
            else -> null
        }
    }
}
