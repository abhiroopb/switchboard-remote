package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject

/**
 * Text reading for Nudges, the parts with no Android in them (rt-28475dbb799d). The owner tapped (a) "Add SMS
 * reading", Sun Dec 20 2026: "A worker adds read-only text reading to Switchboard, and 30 days of texts come in after
 * you allow SMS access once. Some RCS chats may stay unreadable."
 *
 * READ_SMS only. The reader queries the SMS inbox, MMS text parts and when he last texted each thread, and never
 * writes to any of them: no send, reply, delete or mark read. A phone number never leaves the phone: ids and threads
 * go as salted hashes, and only a brand's letter sender id ("GRAB") goes as it is.
 */
object SmsRules {
    const val DAY_MS = 24L * 60 * 60 * 1000
    /** The first read: the last 30 days, a test set on the laptop (never acted on). */
    const val BACKFILL_MS = 30 * DAY_MS
    const val BODY_MAX = 1000
    const val SENDER_MAX = 20
    /** One POST stays under the laptop's 16 KB app body cap. */
    const val BATCH_BYTES = 12_000
    const val BATCH_ITEMS = 50
    const val SENT_MAX = 150
    /** The most texts one run reads, oldest first; the rest wait for the next run. */
    const val READ_MAX = 3000
    const val MMS_MAX = 300
    /** Runs ride the app's existing moments (open, the inbox watch cycle) at most this often. */
    const val EVERY_MS = 5L * 60 * 1000
    /** A run with nothing new still tells the laptop it is reading, this often, so the tab never says "off". */
    const val HEARTBEAT_MS = 12L * 60 * 60 * 1000

    private val SHORT_CODE = Regex("^\\+?[\\d\\s-]{3,8}$")
    private val HAS_LETTER = Regex("[A-Za-z]")
    private val ALPHA_OK = Regex("[^A-Za-z0-9 .&'-]")

    /** "shortcode" (3 to 8 digits), "alpha" (a brand's letter id) or "number" (a person or a long number). */
    fun senderKind(address: String?): String {
        val a = (address ?: "").trim()
        return when {
            a.isEmpty() -> "number"
            // a business name; a number with a letter in it (five digits or more) is still a number
            HAS_LETTER.containsMatchIn(a) && !a.contains('@') && a.count { it.isDigit() } < 5 -> "alpha"
            SHORT_CODE.matches(a) -> "shortcode"
            else -> "number"
        }
    }

    /** The letter id itself, cleaned, for "alpha" only. Never a number or an email address. */
    fun senderValue(kind: String, address: String?): String =
        if (kind != "alpha") "" else ALPHA_OK.replace((address ?: "").trim(), "").take(SENDER_MAX).trim()

    fun body(text: String?): String = (text ?: "").replace("\u0000", "").take(BODY_MAX)

    /** Where the next run starts: the cursor (0 before the first batch), but never more than 30 days back. */
    fun since(cursor: Long, nowMs: Long): Long = maxOf(cursor, nowMs - BACKFILL_MS)

    /** An MMS row with no text yet (still downloading) is looked at again for this long, at most this many at once. */
    const val PENDING_MS = 6 * 60 * 60 * 1000L
    const val PENDING_MAX = 20

    /** One MMS inbox row as read: its id, date and whether it has text yet. */
    data class MmsRow(val id: Long, val dateMs: Long, val hasText: Boolean)
    data class MmsScan(val send: List<Long>, val lastId: Long, val pending: List<Long>, val capped: Boolean)

    /** What a run does with the MMS rows after the id cursor, in id order: rows with text go; a row still downloading
     *  goes on the pending list (up to PENDING_MAX with the `pendingKept` already there) and the cursor passes it; an
     *  old row with no text is passed. When the pending list is full, the cursor stops before that row, so it is read
     *  again next run, and the run counts as capped (the 30 days aren't all sent). */
    fun mmsScan(rows: List<MmsRow>, afterId: Long, nowMs: Long, pendingKept: Int, readCapped: Boolean): MmsScan {
        val send = ArrayList<Long>()
        val pending = ArrayList<Long>()
        var lastId = afterId
        for (r in rows.sortedBy { it.id }) {
            when {
                r.hasText -> send.add(r.id)
                nowMs - r.dateMs < PENDING_MS -> {
                    if (pendingKept + pending.size >= PENDING_MAX) return MmsScan(send, lastId, pending, capped = true)
                    pending.add(r.id)
                }
            }
            lastId = maxOf(lastId, r.id)
        }
        return MmsScan(send, lastId, pending, readCapped)
    }

    /** The 30 days are all sent only when neither read stopped short. */
    fun complete(smsRows: Int, mms: MmsScan): Boolean = smsRows < READ_MAX && !mms.capped

    /** A text read again at the cursor's own millisecond is skipped when its id went already. */
    fun fresh(dateMs: Long, rawId: String, cursor: Long, atCursor: Set<String>): Boolean =
        dateMs > cursor || (dateMs == cursor && rawId !in atCursor)

    /** One text as it goes: its raw provider id (kept on the phone for the cursor only), its date, its JSON. */
    data class Msg(val rawId: String, val dateMs: Long, val json: JSONObject)

    /** Items packed in order into batches under BATCH_BYTES and BATCH_ITEMS; `first` bytes (the sent marks, which
     *  ride the first batch) count against the first. Always at least one batch, so an empty run still posts. */
    fun <T> pack(items: List<T>, bytes: (T) -> Int, first: Int = 0): List<List<T>> {
        val out = ArrayList<List<T>>()
        var cur = ArrayList<T>()
        var size = first
        for (item in items) {
            val n = bytes(item) + 1
            if (cur.isNotEmpty() && (size + n > BATCH_BYTES || cur.size >= BATCH_ITEMS)) {
                out.add(cur); cur = ArrayList(); size = 0
            }
            cur.add(item); size += n
        }
        if (cur.isNotEmpty() || out.isEmpty()) out.add(cur)
        return out
    }

    /** One POST /api/sms body. */
    fun post(batch: List<Msg>, sent: JSONArray, backfill: Boolean, done: Boolean): JSONObject =
        JSONObject().put("protocol", 1).put("backfill", backfill).put("done", done).put("granted", true)
            .put("messages", JSONArray().also { a -> batch.forEach { a.put(it.json) } }).put("sent", sent)

    /** The card on the Nudges tab before access: the words he reads before Android's own prompt. */
    const val ASK_TITLE = "Read your texts for Nudges"
    const val ASK_BODY = "Switchboard can read the texts on this phone, read only, so Nudges sorts them like email. " +
        "It never sends, replies, deletes or marks anything read. The last 30 days come in first as a test set, then new " +
        "texts. Some RCS chats may stay unreadable."
    const val ASK_SETTINGS = "If Android didn't show its question, allow it in App info: open it, tap Permissions, " +
        "then SMS, then Allow. If SMS is greyed out, use the three-dot menu, Allow restricted settings, first."
    const val READING = "Reading your texts, read only. Turn it off in App info, Permissions, SMS."

    /** What the card offers after a prompt: Android may refuse without asking (denied for good, or a restricted
     *  setting on a sideloaded app); then only App info can change it. */
    fun settingsNext(granted: Boolean, rationaleBefore: Boolean, rationaleAfter: Boolean): Boolean =
        !granted && !rationaleBefore && !rationaleAfter
}
