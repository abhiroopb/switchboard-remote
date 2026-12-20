package app.pmosinbox

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Telephony
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads the phone's texts for Nudges, read only (rt-28475dbb799d). Rules and the owner's words: SmsRules.
 *
 * - Only ContentResolver.query on the SMS inbox, MMS inbox text parts and the SMS sent box's thread and time. Nothing
 *   here inserts, updates or deletes, so nothing is sent, deleted or marked read.
 * - No timer, alarm or job of its own: a run rides the app's existing moments (the app opening, the inbox watch's
 *   cycle), at most every 5 minutes, one run at a time on one background thread.
 * - The first run sends the last 30 days, marked as the test set. Later runs send what came after the cursors, which
 *   move only when the laptop took the texts, so a failed post is sent again next time.
 * - Texts are never written to the phone's own storage by this app: read, sent, dropped.
 */
object SmsReader {
    private val running = AtomicBoolean(false)
    @Volatile private var lastTry = 0L
    private val exec: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "sms-reader").apply { isDaemon = true } }
    }

    fun allowed(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

    /** A moment to read: does nothing unless paired, allowed and 5 minutes since the last try (`now` skips the wait,
     *  right after he allows it). */
    fun moment(ctx: Context, now: Boolean = false) {
        val app = ctx.applicationContext
        val prefs = Prefs(app)
        if (!prefs.paired || Api.preview != null || PhoneFeed.testBuild()) return
        if (!now && SystemClock.elapsedRealtime() - lastTry < SmsRules.EVERY_MS && lastTry != 0L) return
        if (!running.compareAndSet(false, true)) return
        lastTry = SystemClock.elapsedRealtime()
        exec.execute {
            try {
                if (allowed(app)) run(app, prefs) else revoked(app, prefs)
            } catch (e: Exception) {
                // a provider or network failure: the cursors stay, the next moment tries again
            } finally {
                running.set(false)
            }
        }
    }

    /** Access was taken away after texts went to the laptop: tell it once, so the tab says so. */
    private fun revoked(app: Context, prefs: Prefs) {
        if (prefs.smsLastPost == 0L || prefs.smsToldRevoked) return
        val body = JSONObject().put("protocol", 1).put("backfill", false).put("done", false).put("granted", false)
            .put("messages", JSONArray()).put("sent", JSONArray())
        val code = try { Api(prefs).postJson("/api/sms", body, 20).first } catch (e: Exception) { 0 }
        if (code in 200..299) prefs.smsToldRevoked = true
    }

    /**
     * One run. Two cursors, so neither kind of text can push the other past what was read:
     * - SMS: the date of the newest SMS the laptop took, and the ids at that millisecond. It moves after each batch.
     * - MMS: the highest MMS row id read, moved only when the whole run went through, plus a short list of MMS still
     *   downloading (a row with no text yet), checked again each run for up to 6 hours.
     * The 30 days count as all sent only when neither read hit its cap. His replies (sent box, thread and time only)
     * go whenever there is a newer one, so a reply never waits for the next incoming text.
     */
    private fun run(app: Context, prefs: Prefs) {
        // Ids are salted hashes. If the salt can't be kept, every run would make new ids and the laptop could not
        // tell a text it already has, nor match his replies to their threads: skip until it can.
        hash(app, "salt-check")
        if (File(app.noBackupFilesDir, "phone-feed-salt").length() != 32L) return
        prefs.smsToldRevoked = false
        val backfill = !prefs.smsBackfillDone
        val start = backfill && prefs.smsLastPost == 0L
        val nowMs = System.currentTimeMillis()
        val cursor = prefs.smsCursor
        val atCursor = prefs.smsCursorIds
        val sms = readSms(app, SmsRules.since(cursor, nowMs))
        val mms = readMms(app, prefs.smsMmsLastId, nowMs - SmsRules.BACKFILL_MS, prefs.smsMmsPending, nowMs)
        val msgs = (sms.msgs.filter { SmsRules.fresh(it.dateMs, it.rawId, cursor, atCursor) } + mms.msgs)
            .sortedBy { it.dateMs }
        val complete = !sms.capped && !mms.capped
        val (sent, newestSent) = readSent(app, maxOf(nowMs - SmsRules.BACKFILL_MS, prefs.smsSentPosted + 1))
        val mmsMoved = mms.lastId != prefs.smsMmsLastId || mms.pending != prefs.smsMmsPending
        if (msgs.isEmpty() && !backfill && newestSent == 0L && !mmsMoved &&
            nowMs - prefs.smsLastPost < SmsRules.HEARTBEAT_MS) return
        val api = Api(prefs)
        val batches = SmsRules.pack(msgs, { it.json.toString().toByteArray(Charsets.UTF_8).size },
            first = sent.toString().toByteArray(Charsets.UTF_8).size)
        for ((i, b) in batches.withIndex()) {
            val last = i == batches.lastIndex
            val body = SmsRules.post(b, if (i == 0) sent else JSONArray(), backfill, done = backfill && complete && last)
            if (i == 0 && start) body.put("start", true)   // a fresh 30 days: the laptop replaces any earlier set
            val code = try { api.postJson("/api/sms", body, 30).first } catch (e: Exception) { 0 }
            if (code !in 200..299) return   // the SMS cursor stays at the last batch taken, the MMS cursor where it was
            prefs.smsLastPost = nowMs
            if (i == 0 && newestSent > 0L) prefs.smsSentPosted = newestSent
            val smsIn = b.filter { it.rawId.startsWith("s") }
            smsIn.maxByOrNull { it.dateMs }?.let { top ->
                prefs.smsCursorIds = smsIn.filter { it.dateMs == top.dateMs }.map { it.rawId }.toSet() +
                    (if (top.dateMs == prefs.smsCursor) prefs.smsCursorIds else emptySet())
                prefs.smsCursor = top.dateMs
            }
        }
        prefs.smsMmsLastId = mms.lastId
        prefs.smsMmsPending = mms.pending
        if (backfill && complete) {
            if (prefs.smsCursor == 0L) prefs.smsCursor = nowMs - SmsRules.BACKFILL_MS
            prefs.smsBackfillDone = true
        }
    }

    private fun hash(ctx: Context, key: String) = PhoneFeed.keyHash(ctx, key)

    private fun message(ctx: Context, raw: String, thread: String, dateMs: Long, address: String?, body: String, via: String): SmsRules.Msg {
        val kind = SmsRules.senderKind(address)
        return SmsRules.Msg(raw, dateMs, JSONObject().put("id", hash(ctx, "sms|$raw")).put("thread", hash(ctx, "sms-thread|$thread"))
            .put("at", dateMs).put("sender_kind", kind).put("sender", SmsRules.senderValue(kind, address))
            .put("via", via).put("body", SmsRules.body(body)))
    }

    private class Read(val msgs: List<SmsRules.Msg>, val capped: Boolean, val lastId: Long = 0L,
                       val pending: Set<String> = emptySet())

    /** The SMS inbox from `since`, oldest first, at most READ_MAX rows. */
    private fun readSms(ctx: Context, since: Long): Read {
        val out = ArrayList<SmsRules.Msg>()
        var rows = 0
        val cols = arrayOf(Telephony.Sms._ID, Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS, Telephony.Sms.DATE, Telephony.Sms.BODY)
        ctx.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI, cols, "${Telephony.Sms.DATE} >= ?",
            arrayOf(since.toString()), "${Telephony.Sms.DATE} ASC")?.use { c ->
            while (rows < SmsRules.READ_MAX && c.moveToNext()) {
                rows++
                out.add(message(ctx, "s" + c.getLong(0), c.getLong(1).toString(), c.getLong(3), c.getString(2), c.getString(4) ?: "", "sms"))
            }
        }
        return Read(out, capped = rows >= SmsRules.READ_MAX)
    }

    /** MMS inbox rows after `afterId` and from `sinceMs`, by row id, at most MMS_MAX, plus the ones still downloading
     *  last time. A row with no text yet stays on the pending list for PENDING_MS. RCS shows here only where the system
     *  provider holds it; Google Messages keeps most RCS chats to itself. */
    private fun readMms(ctx: Context, afterId: Long, sinceMs: Long, pendingBefore: Set<String>, nowMs: Long): Read {
        val out = ArrayList<SmsRules.Msg>()
        val pending = HashSet<String>()
        var lastId = afterId
        var rows = 0
        val cols = arrayOf(Telephony.Mms._ID, Telephony.Mms.THREAD_ID, Telephony.Mms.DATE)
        try {
            for (id in pendingBefore.mapNotNull { it.toLongOrNull() }) {
                ctx.contentResolver.query(Telephony.Mms.Inbox.CONTENT_URI, cols, "${Telephony.Mms._ID} = ?",
                    arrayOf(id.toString()), null)?.use { c ->
                    if (c.moveToFirst()) {
                        val dateMs = c.getLong(2) * 1000
                        val text = mmsText(ctx, id)
                        if (text.isNotBlank()) out.add(message(ctx, "m$id", c.getLong(1).toString(), dateMs, mmsFrom(ctx, id), text, "mms"))
                        else if (nowMs - dateMs < SmsRules.PENDING_MS) pending.add(id.toString())
                    }
                }
            }
            val found = ArrayList<SmsRules.MmsRow>()
            val texts = HashMap<Long, Triple<String, String, Long>>()   // id to text, thread, date
            ctx.contentResolver.query(Telephony.Mms.Inbox.CONTENT_URI, cols,
                "${Telephony.Mms._ID} > ? AND ${Telephony.Mms.DATE} >= ?",
                arrayOf(afterId.toString(), (sinceMs / 1000).toString()), "${Telephony.Mms._ID} ASC")?.use { c ->
                while (rows < SmsRules.MMS_MAX && c.moveToNext()) {
                    rows++
                    val id = c.getLong(0)
                    val dateMs = c.getLong(2) * 1000
                    val text = mmsText(ctx, id)
                    found.add(SmsRules.MmsRow(id, dateMs, text.isNotBlank()))
                    if (text.isNotBlank()) texts[id] = Triple(text, c.getLong(1).toString(), dateMs)
                }
            }
            val scan = SmsRules.mmsScan(found, afterId, nowMs, pending.size, readCapped = rows >= SmsRules.MMS_MAX)
            for (id in scan.send) {
                val (text, thread, dateMs) = texts[id] ?: continue
                out.add(message(ctx, "m$id", thread, dateMs, mmsFrom(ctx, id), text, "mms"))
            }
            scan.pending.forEach { pending.add(it.toString()) }
            lastId = scan.lastId
            return Read(out, capped = scan.capped, lastId = lastId, pending = pending)
        } catch (e: Exception) {   // an MMS store some phones lock down: SMS still go, MMS try again next run
            return Read(emptyList(), capped = false, lastId = afterId, pending = pendingBefore)
        }
    }

    private fun mmsText(ctx: Context, id: Long): String {
        val sb = StringBuilder()
        ctx.contentResolver.query(Uri.parse("content://mms/part"), arrayOf("text"), "mid = ? AND ct = 'text/plain'",
            arrayOf(id.toString()), null)?.use { c ->
            while (c.moveToNext() && sb.length < SmsRules.BODY_MAX) sb.append(c.getString(0) ?: "").append('\n')
        }
        return sb.toString().trim()
    }

    /** The sender (address type 137, "from"). */
    private fun mmsFrom(ctx: Context, id: Long): String? =
        ctx.contentResolver.query(Uri.parse("content://mms/$id/addr"), arrayOf("address"), "type = 137", null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** When he last texted each thread from `since`: thread hash and time, no text and no number. Also the newest. */
    private fun readSent(ctx: Context, since: Long): Pair<JSONArray, Long> {
        val last = HashMap<String, Long>()
        ctx.contentResolver.query(Telephony.Sms.Sent.CONTENT_URI, arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.DATE),
            "${Telephony.Sms.DATE} >= ?", arrayOf(since.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val t = c.getLong(0).toString()
                val d = c.getLong(1)
                if (d > (last[t] ?: 0L)) last[t] = d
            }
        }
        val marks = last.entries.sortedByDescending { it.value }.take(SmsRules.SENT_MAX)
        val arr = JSONArray()
        marks.forEach { arr.put(JSONObject().put("thread", hash(ctx, "sms-thread|${it.key}")).put("at", it.value)) }
        return arr to (marks.firstOrNull()?.value ?: 0L)
    }
}
