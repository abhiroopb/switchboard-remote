package app.pmosinbox

import org.json.JSONObject

/**
 * Sending one email reply (Switchboard 2.0.0, rt-7a982e06ed4a), the part with no Android types. The laptop's side is
 * phone_send.py: GET says exactly what would go out, he reads it, and his fingerprint signs those same words. The
 * laptop sends only the email the signature covers. Nothing here is ever held on the phone or sent again by itself.
 */
object SendLogic {
    const val SEND = "/api/today/send"
    const val KEY = "/api/today/send-key"
    private const val MINUTES = 10       // the longest an approval lives, whatever the laptop says
    fun look(draft: String): String = SEND + "?id=" + java.net.URLEncoder.encode(draft, "UTF-8")
    /** What his Sent folder holds for this draft. It only reads. */
    fun folder(draft: String): String = "/api/today/sent?id=" + java.net.URLEncoder.encode(draft, "UTF-8")

    /** In the order phone_key.FIELDS signs them. */
    val FIELDS = listOf("from", "to", "cc", "bcc", "subject", "body", "links", "attachments")
    private val NAMES = mapOf("from" to "From", "to" to "To", "cc" to "Cc", "bcc" to "Bcc", "subject" to "Subject",
        "links" to "Links", "attachments" to "Attachments")

    data class Email(val draft: String, val nonce: String, val replyTo: String, val fields: Map<String, String>, val minutes: Int,
                     val answersFrom: String, val answersSubject: String, val answersDate: String, val note: String) {
        val body: String get() = fields.getValue("body")

        /** Every line above the text. All of them are shown before he can approve, an empty one as "None". */
        val lines: List<Pair<String, String>> get() = FIELDS.filter { it != "body" }
            .map { NAMES.getValue(it) to fields.getValue(it).ifEmpty { "None" } }
    }

    /** The email the laptop would send for `draft`, or null when any part is missing, belongs to another draft, or holds a
     *  character this screen would hide: he only ever signs what he can see. */
    fun email(top: Map<String, Any?>, f: Map<String, Any?>, answers: Map<String, Any?>, draft: String): Email? {
        val nonce = top["nonce"] as? String ?: return null
        val replyTo = top["reply_to"] as? String ?: return null
        if (top["ok"] != true || top["draft"] != draft || nonce.length < 24 || replyTo.isEmpty() || f.keys != FIELDS.toSet()) return null
        val fields = FIELDS.associateWith { f[it] as? String ?: return null }
        if (fields.values.any { v -> MailLogic.plain(v) != v || v.codePoints().anyMatch { Character.getType(it) == Character.UNASSIGNED.toInt() } } || fields.getValue("to").isBlank() || fields.getValue("body").isBlank()) return null
        fun words(m: Map<String, Any?>, name: String) = MailLogic.plain(m[name] as? String ?: "")
        return Email(draft, nonce, replyTo, fields, ((top["minutes"] as? Number)?.toInt() ?: MINUTES).coerceIn(1, MINUTES),
            words(answers, "from"), words(answers, "subject"), words(answers, "date"), words(top, "note"))
    }

    fun parse(j: JSONObject, draft: String): Email? =
        email(map(j), map(j.optJSONObject("fields")), map(j.optJSONObject("answers")), draft)

    private fun map(j: JSONObject?): Map<String, Any?> = j?.keys()?.asSequence()?.associateWith { j.opt(it) } ?: emptyMap()

    enum class Page { EMAIL, SET_UP, WAITING, NO }

    /** What the page shows. `code` is what the laptop has for this phone, `own` is the phone's own key now ("" for none).
     *  He is only ever shown the phone's own code, and only when the laptop holds that same key. */
    fun page(ok: Boolean, key: String, code: String, own: String): Page = when {
        ok -> if (own.isEmpty()) Page.SET_UP else Page.EMAIL
        key == "waiting" && own.isNotEmpty() && own == code -> Page.WAITING
        key == "none" || key == "waiting" -> Page.SET_UP
        else -> Page.NO
    }

    /** Who it goes to, for the line above the button. */
    fun terms(e: Email): String = listOf("to" to "To ", "cc" to "Cc ", "bcc" to "Bcc ")
        .filter { e.fields.getValue(it.first).isNotEmpty() }.joinToString("\n") { it.second + e.fields.getValue(it.first) }

    /** Letters from another alphabet can look like ours, so they are named. "" when there are none. */
    fun odd(e: Email): String {
        val seen = LinkedHashSet<String>()
        for (name in listOf("to", "cc", "bcc", "subject", "body", "links")) e.fields.getValue(name).codePoints().forEach { c ->
            if (Character.isLetter(c) && Character.UnicodeScript.of(c) !in OURS) seen.add(String(Character.toChars(c)))
        }
        return if (seen.isEmpty()) "" else "It has letters from another alphabet: " + seen.take(8).joinToString(" ") + (if (seen.size > 8) " and more" else "") + "."
    }
    private val OURS = setOf(Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED)

    /** What the Sent folder holds: the laptop's words, and each email there as (subject, time). */
    data class Held(val message: String, val rows: List<Pair<String, Long>>, val missing: Boolean, val sent: Boolean)

    fun held(j: JSONObject): Held {
        val a = j.optJSONArray("rows")
        return Held(MailLogic.plain(j.optString("message")), (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
            .map { MailLogic.plain(it.optString("subject")).ifBlank { "No subject" } to it.optLong("at") }, j.optString("state") == "missing", j.opt("ok") == true && j.optString("state") == "sent")
    }

    /** What he sends CoS, word for word. The laptop looks for it in his own message (gmail_send_guard.says_phone). */
    fun line(code: String): String = "Let this phone send: $code"

    /** This phone's key as 16 letters and digits, the same ones the laptop works out (phone_key.code). */
    fun code(public: String): String = java.security.MessageDigest.getInstance("SHA-384").digest(public.toByteArray())
        .joinToString("") { "%02x".format(it) }.take(16).chunked(4).joinToString(" ")

    /** The bytes his fingerprint signs, the same as phone_key.statement: each part with its length in front. */
    fun statement(e: Email): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("switchboard-send-v1\n".toByteArray())
        val parts = listOf("nonce" to e.nonce, "draft" to e.draft, "reply_to" to e.replyTo) + FIELDS.map { it to e.fields.getValue(it) }
        for ((name, value) in parts) {
            val raw = value.toByteArray(Charsets.UTF_8)
            out.write("$name:${raw.size}\n".toByteArray())
            out.write(raw)
            out.write('\n'.code)
        }
        return out.toByteArray()
    }

    /** One approval, for one POST. It carries no client id and no time, so nothing can hold it for later. */
    fun request(e: Email, signature: ByteArray): Map<String, String> = mapOf("id" to e.draft, "nonce" to e.nonce,
        "signature" to java.util.Base64.getEncoder().encodeToString(signature))

    enum class End { SENT, UNKNOWN, REFUSED }

    /** What came of it. No answer, or one that doesn't say, is never "not sent". */
    fun end(code: Int, ok: Boolean?, state: String): End = when {
        code == 200 && ok == true -> End.SENT
        code in 400..499 && ok == false && state != "unknown" -> End.REFUSED
        else -> End.UNKNOWN
    }

    fun end(code: Int, j: JSONObject?): End = end(code, j?.opt("ok") as? Boolean, j?.optString("state").orEmpty())

    const val UNKNOWN_LINE = "The laptop didn't say whether it went out. Check your Sent folder before you do anything else."
}
