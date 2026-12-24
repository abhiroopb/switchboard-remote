package app.pmosinbox

import org.json.JSONObject

/**
 * What the Email and Drafts screens decide, with no Android types, so the tests run on the JVM (Switchboard 2.0.0,
 * rt-31cfdc5bba6f). The laptop's side is mail_whole.py and today_api.py.
 */
object MailLogic {
    /** A nudge's key on the reading screen: "nudge:" and its id, read through the Nudges route. */
    const val NUDGE = "nudge:"
    /** An email named by an "Open the email" link: "mail:" and its id. */
    const val LINKED = "mail:"
    private val LINK_REF = Regex("pm-os:card:mail:([0-9a-f]{8,24})")
    /** The reading screen's key for the page such a link names (card_page.py), or "" for any other page. */
    fun linked(ref: String): String = LINK_REF.matchEntire(ref)?.let { LINKED + it.groupValues[1] }.orEmpty()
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

    /** An older laptop has no way to open an "Open the email" link here, and says it like this (message_sources.whole). */
    fun olderLaptop(key: String, why: String): Boolean = key.startsWith("mail:") && why == "That message isn't one the phone can open."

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
 * mask knows every shape, so words that still seem to hold one stay out of screenshots. Everything else can be pictured
 * (Abhi, Thu Dec 24 2026). The words are a stranger's and this runs as a card opens, so every repeat below is bounded and
 * the time grows with the length alone (both reviews).
 */
object SecretLook {
    private const val PASS = "(?:pass(?:word|code|phrase)s?|passwd|pwd)"
    private const val NOT_A_CODE = "(?<!zip |post |postal |area |error |promo |discount |coupon |voucher |status |country |dress |source )"
    /** One said outright: its name, then the thing itself. */
    private val SAID = listOf(
        "\\b(?:$PASS|pass|pw)[ \\t]{0,3}(?:\\([^()\\n]{0,30}\\)[ \\t]{0,3})?[:=][ \\t\\n]{0,6}\\S",
        "\\b(?:$PASS|pw)[ \\t]{1,3}[-\u2013\u2014][ \\t]{1,3}\\S",
        "\\b$PASS[ \\t]{1,3}is[ \\t]{1,3}(?!(?:now|not|being|about|required|incorrect|wrong|changed|case|at|no|the|a|an|too|set|reset|updated|expired|expiring|due|safe|still)\\b)\\S",
        "(?m)^[ \\t]{0,6}(?:(?:new|temporary|your|current) ){0,2}$PASS[ \\t]{0,3}\\n[ \\t\\n]{0,6}\\S{3,64}[ \\t]{0,3}$",
        "\\buser(?:name|[ -]?id)?[ \\t:]{1,3}(?!(?:or|and)\\b)\\S{2,40}[ \\t,;]{1,4}$PASS[ \\t:]{1,3}\\S{3}",
        "\\b$NOT_A_CODE(?:codes?|pin|otp)[ \\t]{0,3}(?:is|are|:|=)[ \\t\\n]{0,6}\\d{3,10}\\b",
        "\\b$NOT_A_CODE(?:codes?|pin|otp|cvv|cvc)[ \\t\\n#-]{1,4}(?!(?:19|20)\\d\\d\\b)\\d{3,10}\\b",
        "\\b$NOT_A_CODE(?:codes?|pin|otp)[ \\t]{0,3}(?:is|are|:|=)[ \\t\\n]{0,6}(?-i:(?=[A-Z0-9-]{4,40}\\b)[A-Z0-9]{2,12}(?:-[A-Z0-9]{2,12}){0,5})\\b",
        "\\b(?:enter|use|type)[ \\t\\n]{1,3}\\d[\\d -]{2,8}\\d[ \\t\\n]{1,3}(?:to|as|when|on|at|in)\\b",
        "\\b(?:recovery|seed|secret|backup)[ \\t]{1,3}(?:phrase|words)[ \\t]{0,3}(?::|is\\b|\\n)",
        "\\bkeys?[ \\t]{0,3}(?::|=|is\\b)[ \\t\\n]{0,6}(?=\\S{0,63}\\d)\\S{6,64}").map { Regex(it, RegexOption.IGNORE_CASE) }
    /** The laptop's own mask next to such a name. Only looked for when the mask is there: it is the slowest one. */
    private val MASKED = Regex("\\b(?:$PASS|codes?|pin|otp|keys?|token|phrase)\\b[^\\n]{0,40}\\n{0,3}[^\\n]{0,10}\\[hidden]", RegexOption.IGNORE_CASE)
    /** Every kind of space as a plain one: Android and the tests' Java disagree on whether a hard space is a space. */
    private val SPACES = Regex("[\\u00a0\\u1680\\u2000-\\u200a\\u202f\\u205f\\u3000\\r]")

    private val CODE = Regex("\\b(?:pin|otp|(?:verification|security|sign[- ]?in|log[- ]?in|one[- ]time|access|reset|confirmation|authentication|2fa|your|the|this|enter|following) codes?)\\b",
        RegexOption.IGNORE_CASE)
    private val WORD = Regex("\\b(?:$PASS|token|(?:api|access|secret|private|licen[cs]e|product|activation|recovery|security|wi-?fi) keys?)\\b", RegexOption.IGNORE_CASE)
    private val PIECE = Regex("\\S{4,80}")
    private val PAIR = Regex("(?<![\\d$€£.,/:-])\\d{2,4}[ -]\\d{2,4}(?![\\d/:%-])")
    private val YEAR = Regex("(?:19|20)\\d\\d")
    private val PLAIN = Regex("\\d{1,4}(?:st|nd|rd|th|am|pm|hrs?|mins?|gb|mb|km|kg|x)", RegexOption.IGNORE_CASE)
    private const val EDGE = ".,;:!?()\"'<>[]*_"
    private const val AWAY = 60
    private const val MOST = 60_000

    /** One is said outright. For cards, drafts and what he writes, where a name and a number often share a line. */
    fun says(words: String): Boolean = words.length > MOST || said(words.replace(SPACES, " "))   // five times what the laptop sends: not read, so not pictured
    private fun said(w: String): Boolean = "[code hidden]" in w || SAID.any { it.containsMatchIn(w) } || "[hidden]" in w && MASKED.containsMatchIn(w)

    /** `says`, or something shaped like one stands near its name. For an email or an alert, which a stranger wrote. */
    fun holds(words: String): Boolean = says(words) || near(words.replace(SPACES, " "))

    private fun near(w: String): Boolean {
        val codes = CODE.findAll(w).map { it.range }.toList()
        val names = (codes + WORD.findAll(w).map { it.range }).sortedBy { it.first }
        if (names.isEmpty()) return false
        // Digits alone are a code only near a code's name: a password is near an order number in many ordinary emails.
        val pieces = PIECE.findAll(w).filter { value(it.value) }.map { it.range to it.value.none { c -> c.isLetter() } } +
            PAIR.findAll(w).map { it.range to true }
        return pieces.any { (at, digits) -> beside(if (digits) codes else names, at) }
    }

    private fun value(piece: String): Boolean {
        val p = piece.trim { it in EDGE }
        return p.length in 4..64 && p.any { it.isDigit() } && p.all { it.isLetterOrDigit() || it in "!#@%&*+=_-" } &&
            !p.endsWith('%') && !YEAR.matches(p) && !PLAIN.matches(p)
    }

    /** Whether any of `names`, in order, ends or starts within AWAY of `at`. */
    private fun beside(names: List<IntRange>, at: IntRange): Boolean {
        var lo = 0
        var hi = names.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (names[mid].last < at.first - AWAY) lo = mid + 1 else hi = mid }
        return lo < names.size && names[lo].first <= at.last + AWAY
    }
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
