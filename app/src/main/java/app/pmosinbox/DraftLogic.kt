package app.pmosinbox

import org.json.JSONObject

/**
 * What the Email and Drafts screens decide, with no Android types, so the tests run on the JVM (Switchboard 2.0.0,
 * rt-31cfdc5bba6f). The laptop's side is mail_whole.py and today_api.py.
 */
object MailLogic {
    /** A nudge's key on the reading screen: "nudge:" and its id, read through the Nudges route. */
    const val NUDGE = "nudge:"
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    fun path(key: String): String = if (key.startsWith(NUDGE)) NudgesLogic.EMAIL + "?id=" + enc(key.removePrefix(NUDGE))
        else "/api/today/message?key=" + enc(key)

    /** One message in full. `hidden` is why the text isn't here ("" when it is). */
    data class Whole(val title: String, val who: String, val at: Long, val body: String, val files: List<String>,
                     val hidden: String, val link: String, val cut: Boolean,
                     /** Shown above the text, such as a sender that may be fake. */
                     val warning: String = "")

    /** `title` is the one on the card he tapped, for a laptop that sends none. */
    fun parse(j: JSONObject, title: String = ""): Whole = Whole(
        heading(j.optString("title"), title), plain(j.optString("who")), WorkersLogic.instant(j.optString("when"))?.toEpochMilli() ?: 0L,
        plain(j.optString("body")), strings(j, "files").map { plain(it) }, plain(j.optString("hidden")), safeLink(j.optString("link")),
        j.optBoolean("cut"), plain(j.optString("warning")))

    const val NO_SUBJECT = "No subject"
    fun heading(sent: String, card: String): String = plain(sent).ifBlank { plain(card) }.ifBlank { NO_SUBJECT }

    /** The whole email, or why it isn't here. Not on the main thread. */
    fun read(api: Api, key: String, title: String): Pair<Whole?, String> = try { parse(api.getJson(path(key), 40), title) to "" }
        catch (e: Api.Failed) { null to failed(key, e.code, e.body?.let { b -> b.optString("message").ifBlank { b.optString("error") } }.orEmpty(), e.plain()) }
        catch (e: Api.Unpaired) { null to "Pair the laptop first (menu, Pair again)." }
        catch (e: Exception) { null to "Cannot reach the laptop, so the email didn't load." }

    /** What a failed read says: the laptop's own words, except a nudge that left its list. */
    fun failed(key: String, code: Int, said: String, plain: String): String =
        if (code == 404 && key.startsWith(NUDGE)) "This email is no longer on the list."
        else said.ifBlank { plain }

    /** The browser an email's web address goes to: the phone's default when it is one, never the Gmail app. */
    fun browser(browsers: List<String>, default: String?): String? {
        val real = browsers.filter { NudgesLogic.gmailInBrowser(it) }
        return default?.takeIf { it in real } ?: real.firstOrNull()
    }

    /** The one link this screen may open: the message on its own site, over https, on a host the laptop's adapters use.
     *  A link in the message itself is only ever text. */
    private val HOSTS = setOf("mail.google.com")
    fun safeLink(raw: String): String = try {
        val u = java.net.URI(raw)
        if (u.scheme == "https" && u.host in HOSTS && u.userInfo == null && u.port == -1) raw else ""
    } catch (e: Exception) { "" }

    /** Text as it is, without characters that reorder or hide words on the screen. */
    fun plain(s: String): String {
        val out = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s.codePointAt(i)
            if (shows(c)) out.appendCodePoint(c)
            i += Character.charCount(c)
        }
        return out.toString()
    }

    /** The same rule as mail_whole.clean on the laptop: controls, format marks, tags and letters that draw nothing. */
    private fun shows(c: Int): Boolean = c == '\n'.code || c == '\t'.code || !(Character.getType(c).toByte() in HIDDEN ||
        c in 0xFE00..0xFE0E || c in 0xE0000..0xE0FFF || c in BLANKS)
    private val HIDDEN = setOf(Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
        Character.PRIVATE_USE, Character.SURROGATE)
    private val BLANKS = setOf(0x034F, 0x115F, 0x1160, 0x3164, 0xFFA0, 0x2800, 0x180B, 0x180C, 0x180D, 0x180F, 0x17B4, 0x17B5)

    fun strings(j: JSONObject, name: String): List<String> {
        val a = j.optJSONArray(name) ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    }
}

/**
 * Whether words on screen may hold a sign-in code, a password or a key. The laptop hides them where they stand, but no
 * mask knows every shape, so an email or an alert that names one beside something that could be it, or where one was hidden,
 * stays out of screenshots. Everything else can be pictured (Abhi, Thu Dec 24 2026).
 */
object SecretLook {
    private const val NAME = "(?:pass(?:word|code|phrase)s?|pin|otp|(?:api|access|secret|private|licen[cs]e|product|recovery|security) keys?|token|" +
        "(?:verification|security|sign[- ]?in|log[- ]?in|one[- ]time|access|reset|confirmation|authentication|2fa|your|the|this|enter|use) codes?|codes?(?= ?(?:is|are|:|\\d)))"
    // Something with a digit in it, at least four long, that is no year, amount, date or time.
    private const val VALUE = "(?<![\\w$€£.,/:-])(?!(?:19|20)\\d\\d\\b)(?=[\\w!#@%&*+=-]*\\d)[\\w!#@%&*+=-]{4,}(?![\\w/:%]|[.,]\\d)|\\b\\d{2,4}[ -]\\d{2,4}\\b"
    private val NEAR = Regex("\\b$NAME\\b[\\s\\S]{0,60}?(?:$VALUE)|(?:$VALUE)[\\s\\S]{0,60}?\\b$NAME\\b", RegexOption.IGNORE_CASE)
    private val SAID = Regex("\\bpass(?:word|code|phrase)\\s*(?:[:=]|is\\s|\\n)\\s*\\S|\\buser(?:name|[ -]?id)?\\b[^\\n]{1,60}\\bpass(?:word|code)\\s+\\S", RegexOption.IGNORE_CASE)
    fun holds(words: String): Boolean = "[code hidden]" in words || "[hidden]" in words || SAID.containsMatchIn(words) || NEAR.containsMatchIn(words)
}

object DraftLogic {
    const val LIST = "/api/today/drafts"
    const val POST = "/api/today/draft"

    data class Draft(val id: String, val title: String, val project: String, val surface: String, val account: String,
                     val to: String, val toName: String, val cc: String, val bcc: String, val subject: String,
                     val body: String, val hidden: String, val changed: Boolean, val yours: Boolean, val missing: List<String>,
                     val fingerprint: String, val at: Long,
                     /** The laptop would send this one: an email with nothing missing, while sending is on. */
                     val canSend: Boolean = false,
                     /** What he should know before the words: who is left out, or that a newer message came. */
                     val note: String = "")

    fun parse(j: JSONObject): List<Draft> {
        val a = j.optJSONArray("drafts") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { one(it) }.filter { it.id.isNotBlank() }
    }

    fun one(d: JSONObject): Draft = Draft(
        d.optString("id"), MailLogic.plain(d.optString("title")).ifBlank { "A draft" }, MailLogic.plain(d.optString("project")),
        d.optString("surface"), MailLogic.plain(d.optString("account")), MailLogic.plain(d.optString("to")), MailLogic.plain(d.optString("to_name")),
        MailLogic.plain(d.optString("cc")), MailLogic.plain(d.optString("bcc")), MailLogic.plain(d.optString("subject")),
        MailLogic.plain(d.optString("body")), MailLogic.plain(d.optString("hidden")), d.optBoolean("changed"), d.optBoolean("yours_to_send"),
        MailLogic.strings(d, "missing"), d.optString("fingerprint"), WorkersLogic.instant(d.optString("parked_at"))?.toEpochMilli() ?: 0L,
        d.optBoolean("can_send"), MailLogic.plain(d.optString("note")))

    /** Every field a send would use, one per line, so he checks the address before the words. */
    fun fields(d: Draft): List<Pair<String, String>> = listOf(
        "To" to when {
            "unread address" in d.missing -> "${d.to.ifBlank { d.toName }} (part of this line isn't an address)"
            d.to.isNotBlank() && d.toName.isNotBlank() && !d.to.contains(d.toName) -> "${d.toName}, ${d.to}"
            d.to.isNotBlank() -> d.to
            d.toName.isNotBlank() && "address" in d.missing -> "${d.toName} (no address yet)"
            d.toName.isNotBlank() -> d.toName
            else -> "Not named yet"
        },
        "Cc" to d.cc, "Bcc" to d.bcc,
        "From" to d.account.ifBlank { "Account not named yet" },
        "Subject" to d.subject).filter { it.second.isNotBlank() }

    /** The line under the title on a closed row. */
    fun under(d: Draft): String = listOf(
        if (d.surface == "email") "Email" else d.surface.replaceFirstChar { it.uppercase() },
        d.project, if (d.changed) "You edited it" else "", if (d.yours) "You send this one" else "")
        .filter { it.isNotBlank() }.joinToString(" · ")

    fun canChange(d: Draft): Boolean = d.hidden.isBlank() && d.fingerprint.isNotBlank()

    /** The words of each write. Each carries the fingerprint of the draft he read, so it never lands on a newer one. */
    fun change(d: Draft, text: String) = mapOf("id" to d.id, "do" to "change", "text" to text, "fingerprint" to d.fingerprint)
    fun ask(d: Draft, words: String) = mapOf("id" to d.id, "do" to "ask", "text" to words, "fingerprint" to d.fingerprint)
    fun drop(d: Draft) = mapOf("id" to d.id, "do" to "drop", "fingerprint" to d.fingerprint)
    fun keep(id: String) = mapOf("id" to id, "do" to "keep")

    /** No answer came back. The laptop may still have taken it, so this never says that nothing changed. */
    const val NO_ANSWER = "No answer from the laptop. Pull down to see whether it went through."

    /** What to say after a tap. The laptop's own words when it gave some. */
    fun said(code: Int, message: String): String = MailLogic.plain(message).ifBlank {
        when {
            code in 200..299 -> "Done."
            code == 404 -> "The laptop is still on the older Switchboard server. It updates on its own shortly."
            else -> "The laptop did not take that (HTTP $code). Nothing changed."
        }
    }
}
