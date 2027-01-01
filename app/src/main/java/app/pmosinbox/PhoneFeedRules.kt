package app.pmosinbox

import java.time.LocalDate

/**
 * The phone feed's rules (Switchboard 1.7), kept free of Android so the JVM tests run them: which apps may be read,
 * what is dropped on the phone before anything is stored or sent, and how the small queue is batched.
 *
 * The approved design (proactive assistant deep dive, section 3, option a): only apps the owner switches on, Google
 * Home first; Messages not before Dec 20 2026; bank apps never offered; codes, short-code senders and bank texts
 * dropped on the phone. WhatsApp opens now (1.7.1): Abhi, Sun Dec 13 2026 SGT, "2. Build it now", for "a new
 * Switchboard release that allows WhatsApp straight away" (rt-2a2ab07af40f). It still starts off until he switches it on.
 */
object FeedRules {
    const val GOOGLE_HOME = "com.google.android.apps.chromecast.app"
    const val NEST = "com.nest.android"
    const val WHATSAPP = "com.whatsapp"
    const val MESSAGES = "com.google.android.apps.messaging"
    const val DISCORD = "com.discord"
    const val TELEGRAM = "org.telegram.messenger"
    const val SIGNAL = "org.thoughtcrime.securesms"
    const val INSTAGRAM = "com.instagram.android"
    const val MESSENGER = "com.facebook.orca"
    const val LINKEDIN = "com.linkedin.android"
    /** The emulator test pass posts with `cmd notification post` as the shell: a sandbox debug build only. */
    const val SHELL = "com.android.shell"

    /** Messages was off while the owner travels (the phase plan, Dec 27). Offered from Sun Dec 20 2026 (1.9.0.1
     *  hotfix, rt-c287ac448c12, and 1.9.1, rt-56f1e0e8b09b; Abhi: "I don't see Whatsapp or messages", then "I want
     *  it now"). It is still read only once he switches it on here, so that tap stays the consent. WhatsApp no longer
     *  waits (1.7.1). */
    val LATER: LocalDate = LocalDate.of(2026, 12, 20)

    data class Offer(val pkg: String, val label: String, val opens: LocalDate? = null)

    /** The apps the Phone feed screen offers, in order. Nest shows only when installed. No bank app is ever here. */
    val OFFERED = listOf(
        Offer(GOOGLE_HOME, "Google Home"),
        Offer(NEST, "Nest"),
        Offer(WHATSAPP, "WhatsApp"),
        Offer(MESSAGES, "Messages", LATER),
        // 2.0.1 (rt-13b5e627af48). Each starts off, and the screen shows it only when it is installed.
        Offer(DISCORD, "Discord"),
        Offer(TELEGRAM, "Telegram"),
        Offer(SIGNAL, "Signal"),
        Offer(INSTAGRAM, "Instagram"),
        Offer(MESSENGER, "Messenger"),
        Offer(LINKEDIN, "LinkedIn"),
    )

    /** Offered whether or not Android lets Switchboard see that it is installed. */
    val ALWAYS = setOf(GOOGLE_HOME, WHATSAPP, MESSAGES)
    /** Apps where the title is a sender, so a bank's name there is the bank. */
    private val CHATS = setOf(WHATSAPP, MESSAGES, DISCORD, TELEGRAM, SIGNAL, INSTAGRAM, MESSENGER, LINKEDIN, SHELL)

    const val TITLE_MAX = 200
    const val TEXT_MAX = 500
    const val CHANNEL_MAX = 100
    const val QUEUE_MAX = 200
    /** The listener sends at once when this many items wait; otherwise items ride on the app's own network moments. */
    const val FLUSH_AT = 20
    const val BATCH_ITEMS = 20
    /** The laptop's app_body() stops at 16 KB: a batch stays well under it. */
    const val BATCH_BYTES = 12_000
    /** At most this many batches per send, so a full queue never turns into a long run of posts. */
    const val BATCHES_PER_SEND = 5
    /** The inbox watch's own cycle sends what waits at most this often (no timer of its own). */
    const val WATCH_GAP_MS = 5 * 60_000L
    /** A health-only post while the feed is paused or off: at most one per app open, and this far apart. */
    const val HEALTH_GAP_MS = 30 * 60_000L

    /** A run of answered cards sends once a minute at most, so the laptop's limit never silences the feed. */
    const val ANSWER_GAP_MS = 60_000L

    fun canEnable(pkg: String, today: LocalDate): Boolean {
        if (CountRules.privatePackage(pkg)) return false
        val offer = OFFERED.firstOrNull { it.pkg == pkg } ?: return false
        return offer.opens == null || !today.isBefore(offer.opens)
    }

    /** The first check on every notification: the package name only, before any other field is read. */
    fun allowed(pkg: String?, enabled: Set<String>, today: LocalDate, testBuild: Boolean): Boolean {
        if (pkg == null || pkg !in enabled) return false
        if (pkg == SHELL) return testBuild
        return canEnable(pkg, today)
    }

    // --- drops on the phone ----------------------------------------------------------------------------------------

    private val BANK_PACKAGE_PARTS = listOf(
        "bank", "chase", "wellsfargo", "wf.wellsfargo", "bofa", "citi", "americanexpress", "amex", "capitalone",
        "schwab", "fidelity", "vanguard", "paypal", "venmo", "squareup.cash", "discover", "barclays", "hsbc", "usaa",
        "synchrony", "robinhood", "etrade", "merrill", "sofi", "chime", "zelle", "creditunion", "dbs", "ocbc", "uob",
        "wise", "revolut", "coinbase", "intuit", "turbotax", "mint",
    )

    fun bankPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        val parts = p.split('.')
        return BANK_PACKAGE_PARTS.any { part -> if (part.contains('.')) p.contains(part) else parts.any { it.startsWith(part) } }
    }

    private val BANK_SENDER = Regex(
        "(?i)\\b(bank|banking|chase|wells fargo|citi|citibank|amex|american express|capital one|schwab|fidelity|" +
            "vanguard|paypal|venmo|cash app|credit union|discover card|barclays|hsbc|usaa|synchrony|robinhood|" +
            "e\\*?trade|merrill|sofi|chime|zelle|dbs|ocbc|uob)\\b"
    )
    /** Money text in the body: a card or account named by its last digits or its number, a balance, or an amount
     *  with a banking word (security review, 1.7.0: "$1,240.55 withdrawn from checking" was kept). */
    private val MONEY_TEXT = Regex(
        "(?i)\\b(account|card|acct)\\b[^\\n]{0,40}(ending|ending in|x+\\d{2,4}|\\*+\\d{2,4})|\\bavailable balance\\b|" +
            "\\b(acct|account|a/c)\\b[^\\n]{0,24}?\\d{6,}|" +
            "(\\$|\\bUSD|\\bSGD|\\bMYR|€|£)\\s?[\\d,]+(\\.\\d{1,2})?[^\\n]{0,60}\\b(withdrawn|withdrawal|deposited|deposit|" +
            "debited|debit|credited|credit|payment|paid|transaction|charged|charge|purchase|spent|transfer|transferred|" +
            "checking|savings)\\b|" +
            "\\b(withdrawn|withdrawal|deposited|debited|credited|payment|transaction|charged|purchase|transfer)\\b" +
            "[^\\n]{0,60}(\\$|\\bUSD|\\bSGD|\\bMYR|€|£)\\s?[\\d,]+"
    )
    private val CODE_WORDS = Regex(
        "(?i)\\b(code|codes|otp|one[- ]time|verification|verify|passcode|passcodes|pin|2fa|security code|password|" +
            "passwords|login|log in|log-in|sign in|sign-in|signin|auth|authenticate|authentication|token|magic link)\\b"
    )
    /** A link that carries a long token (a sign-in or reset link), kept or not by any word: a run of 16 or more letters
     *  and digits with both in it. A hyphenated slug ("how-to-make-sourdough-bread") is an ordinary link. */
    private val LINK = Regex("(?i)https?://\\S+")
    private val TOKEN_RUN = Regex("(?<![A-Za-z0-9_])(?=[A-Za-z_]*\\d)(?=[0-9_]*[A-Za-z])[A-Za-z0-9_]{16,}")
    /** A mixed letter and digit code such as QX7-TPL or A1B2C3. */
    private val MIXED_CODE = Regex("(?<![A-Za-z0-9])(?=[A-Za-z0-9-]*\\d)(?=[A-Za-z0-9-]*[A-Za-z])[A-Za-z0-9]{3,4}-?[A-Za-z0-9]{3,4}(?![A-Za-z0-9])")
    /** Bank names that show up inside a one-word SMS sender ID ("MYBANKSG", "CHASEALRT"). */
    private val BANK_IN_SENDER = listOf("bank", "chase", "citi", "amex", "schwab", "fidelity", "paypal", "venmo", "barclays",
        "hsbc", "usaa", "synchrony", "robinhood", "etrade", "merrill", "sofi", "chime", "zelle", "dbs", "ocbc", "uob",
        "maybank", "cimb", "wellsfargo", "capitalone", "creditunion", "bofa")
    private val DIGIT_RUN = Regex("(?<!\\d)\\d{4,8}(?!\\d)")
    private val SPLIT_CODE = Regex("(?<!\\d)\\d{3}[ -]\\d{3}(?!\\d)")

    fun looksLikeCode(title: String, text: String): Boolean {
        val all = "$title\n$text"
        if (LINK.findAll(all).any { TOKEN_RUN.containsMatchIn(it.value) }) return true
        return CODE_WORDS.containsMatchIn(all) &&
            (DIGIT_RUN.containsMatchIn(all) || SPLIT_CODE.containsMatchIn(all) || MIXED_CODE.containsMatchIn(all))
    }

    /** A sender name that is only 3 to 8 digits (SMS short codes: banks, sign-in codes, carriers). */
    fun shortCodeSender(title: String): Boolean {
        val t = title.trim()
        if (t.isEmpty() || t.any { it.isLetter() }) return false
        val digits = t.filter { it.isDigit() }
        val rest = t.filterNot { it.isDigit() || it == ' ' || it == '-' || it == '+' || it == '(' || it == ')' }
        return rest.isEmpty() && digits.length in 3..8
    }

    /** A bank by its sender name (in a chat or SMS app only: a camera app's "Chime" is a doorbell), or money text in
     *  any app. A one-word SMS sender ID counts when a bank name is inside it. */
    fun bankSender(title: String, text: String, chat: Boolean = true): Boolean {
        val t = title.trim()
        val oneWord = chat && t.isNotEmpty() && t.none { it.isWhitespace() } &&
            BANK_IN_SENDER.any { t.lowercase().contains(it) } && t.any { it.isUpperCase() } && t == t.uppercase()
        return oneWord || (chat && BANK_SENDER.containsMatchIn(title)) || MONEY_TEXT.containsMatchIn(text) ||
            MONEY_TEXT.containsMatchIn(title)
    }

    /** Android 15 and later replace a code notification's text with this before a reader sees it. */
    const val REDACTED = "Sensitive notification content hidden"

    /** Health text a clinic, a pharmacy or a lab sends (2.0.1). Everyday words such as "doctor" alone don't count. */
    private val HEALTH_TEXT = Regex(
        "(?i)\\b(?:lab|test|blood|scan|x-ray|mri|biopsy|screening) results?\\b|\\bprescriptions?\\b|\\brx\\b|\\brefills?\\b|" +
            "\\bdiagnos(?:is|ed|es)\\b|\\bbiopsy\\b|\\bpharmacy\\b|\\bpatient portal\\b|\\bmychart\\b|\\bmedical records?\\b|" +
            "\\bappointment with (?:dr|doctor)\\b|\\b(?:medication|dosage|chemo\\w*|hiv|sti|std)\\b|"
            + "\\btest(?:s|ed)? (?:came back|positive|negative)\\b"
    )

    /** Why this notification is dropped on the phone, or null to keep it. */
    fun dropReason(pkg: String, title: String, text: String): String? = when {
        bankPackage(pkg) -> "bank"
        CountRules.privatePackage(pkg) -> "private"
        HEALTH_TEXT.containsMatchIn(title) || HEALTH_TEXT.containsMatchIn(text) -> "health"
        text.trim().equals(REDACTED, ignoreCase = true) -> "code"
        bankSender(title, text, chat = pkg in CHATS) -> "bank"
        shortCodeSender(title) -> "short code"
        looksLikeCode(title, text) -> "code"
        else -> null
    }

    // --- fields ----------------------------------------------------------------------------------------------------

    private val CONTROL = Regex("[\\u0000-\\u0008\\u000B-\\u001F\\u007F]")

    /** A title that is only a phone number (WhatsApp names an unsaved sender by their number), with or without
     *  WhatsApp's "(2 messages)" tail. Security review, 1.7.1: other people's full numbers never leave the phone. */
    private val PHONE_TITLE = Regex("^[+()\\d\\s.-]{7,}(\\(\\d+ (new )?messages?\\))?$")
    const val UNKNOWN_NUMBER = "Unknown number"

    /** The Contacts part of the Phone feed page (rt-5822c93ad981). The first line is the reason he sees before Android asks. */
    const val CONTACTS_WHY = "Lets the laptop draft WhatsApp and text replies only to people you've saved."
    const val CONTACTS_HOW = "The check runs on this phone, with the contact link or number that came with the message, and adds " +
        "only yes or no. The name on the notification goes to the laptop as before. A business you saved counts as saved."
    const val CONTACTS_OFF = "Not allowed yet. Everything else works without it."
    /** Counts since the app started. All "nothing to look up" means the chat app attaches no link, so drafts never come. */
    fun contactsLine(app: String, byLink: Int, byNumber: Int, no: Int, unlinked: Int, failed: Int): String =
        if (byLink + byNumber + no + unlinked + failed == 0) "$app: no message checked yet." else
            "$app: ${byLink + byNumber} saved ($byLink by contact link, $byNumber by number), $no not saved, $unlinked with nothing to look up" +
                (if (failed > 0) ", $failed failed." else ".")
    const val CONTACTS_SETTINGS = "If Android didn't show its question, allow it in App info: tap Permissions, Contacts, then Allow."

    /** The title as it leaves the phone: a bare phone number becomes "Unknown number". */
    fun safeTitle(title: String): String =
        if (PHONE_TITLE.matches(title.trim()) && title.count { it.isDigit() } >= 7) UNKNOWN_NUMBER else title

    /** A customised chat gets its own channel, whose id can hold the chat id (a phone number): cut at " : ", drop any
     *  word with an @ and any run of five or more digits (security review, 1.7.1). */
    private val CHANNEL_AT = Regex("\\S*@\\S*")
    private val CHANNEL_DIGITS = Regex("\\d{5,}")
    fun safeChannel(channel: String): String =
        CHANNEL_DIGITS.replace(CHANNEL_AT.replace(channel.substringBefore(" : "), ""), "").trim()

    /** Plain text, control characters out, at most `max` characters. */
    fun clean(value: CharSequence?, max: Int): String {
        if (value == null) return ""
        val s = CONTROL.replace(value.toString(), " ").trim()
        return if (s.length <= max) s else s.substring(0, max)
    }

    /** The notification key, hashed with this install's own salt: a key can carry a chat id (a phone number), and an
     *  unsalted short hash of one could be reversed by trying numbers (security review, 1.7.0). */
    fun keyHash(key: String, salt: ByteArray): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(salt, "HmacSHA256"))
        return mac.doFinal(key.toByteArray(Charsets.UTF_8)).take(8).joinToString("") { "%02x".format(it) }
    }

    /** Queued items the phone keeps: only apps still switched on, and nothing older than the laptop keeps. */
    fun stillWanted(pkg: String, atMs: Long, apps: Set<String>, nowMs: Long, testBuild: Boolean): Boolean =
        (pkg in apps || (testBuild && pkg == SHELL)) && nowMs - atMs <= KEEP_MS

    const val KEEP_MS = 14L * 24 * 60 * 60 * 1000
    /** After the laptop says the feed is off (403) or too busy (429): wait this long before posting again. */
    const val HOLD_MS = 60L * 60 * 1000

    /**
     * The noise signal: opened (a tap), swiped (the owner dismissed this one), cleared (dismissed in bulk: a swiped
     * group, which Google Home makes of camera alerts, or Clear all), or other (the app or the system).
     */
    fun removal(reason: Int, click: Int, cancel: Int, all: Int, groupCancel: Int): String = when (reason) {
        click -> "opened"
        cancel -> "swiped"
        all, groupCancel -> "cleared"
        else -> "other"
    }

    // --- queue -----------------------------------------------------------------------------------------------------

    /** The newest `max` items: the oldest are dropped first. */
    fun <T> trimmed(items: List<T>, max: Int = QUEUE_MAX): List<T> = if (items.size > max) items.takeLast(max) else items

    /** How many queued items (their sizes in bytes, oldest first) go in the next batch. At least one. */
    fun batchCount(sizes: List<Int>, maxItems: Int = BATCH_ITEMS, maxBytes: Int = BATCH_BYTES): Int {
        var n = 0
        var bytes = 0
        for (s in sizes) {
            if (n >= maxItems || (n > 0 && bytes + s + 1 > maxBytes)) break
            bytes += s + 1
            n++
        }
        return n
    }

    /** ANSWER (2.0.1): he just answered a card here, so what it settles on the phone need not wait for the next cycle. */
    enum class Moment { OPEN, WATCH, FULL, ANSWER }

    /**
     * Whether this moment sends what waits. No moment of its own: app open, the watch's cycle, or a full queue. After
     * a failed send, a full queue waits out WATCH_GAP_MS too, so a laptop that is away never costs a post per alert.
     */
    fun shouldSend(queued: Int, moment: Moment, now: Long, lastTry: Long, failed: Boolean): Boolean =
        queued > 0 && when (moment) {
            Moment.OPEN -> true
            Moment.FULL -> queued >= FLUSH_AT && (!failed || now - lastTry >= WATCH_GAP_MS)
            Moment.WATCH -> (queued >= FLUSH_AT && !failed) || now - lastTry >= WATCH_GAP_MS
            Moment.ANSWER -> !failed && now - lastTry >= ANSWER_GAP_MS
        }

    /** With nothing to send, whether to ask the laptop what it has settled: only while clearing is on, with something of
     *  a switched-on app still up. Never on a timer: these are the same moments as above. */
    fun shouldAsk(moment: Moment, clearing: Boolean, up: Int, now: Long, lastTry: Long): Boolean =
        clearing && up > 0 && when (moment) {
            Moment.OPEN -> true
            Moment.ANSWER -> now - lastTry >= ANSWER_GAP_MS
            Moment.WATCH -> now - lastTry >= WATCH_GAP_MS
            Moment.FULL -> false
        }

    /** A health-only post (the feed paused or off): once per app open, at most every HEALTH_GAP_MS. */
    fun shouldSendHealth(moment: Moment, now: Long, lastHealth: Long): Boolean =
        moment == Moment.OPEN && (lastHealth == 0L || now - lastHealth >= HEALTH_GAP_MS)

    /** Repeat posts of one notification: the same text is skipped, changed text is an update. */
    class Seen(private val cap: Int = 300) {
        enum class Verdict { NEW, UPDATE, SAME }
        private val map = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > cap
        }

        @Synchronized fun posted(key: String, content: Int): Verdict {
            val before = map[key]
            map[key] = content
            return when (before) {
                null, DROPPED -> Verdict.NEW
                content -> Verdict.SAME
                else -> Verdict.UPDATE
            }
        }

        @Synchronized fun dropped(key: String) { map[key] = DROPPED }

        /** A removal is sent unless its notification was dropped on the phone. */
        @Synchronized fun wasDropped(key: String): Boolean = map[key] == DROPPED

        private companion object { const val DROPPED = Int.MIN_VALUE }
    }
}
