package app.pmosinbox

import android.app.Notification
import org.json.JSONArray
import org.json.JSONObject

/**
 * What Nudges may clear on the phone (Switchboard 2.0.1, rt-13b5e627af48), kept free of a running Android for the JVM
 * tests. Abhi, Wed Dec 23 2026: "3. Clear out the notifications."
 *
 * The laptop names one notification at a time, by its key and a mark of its post time and words. It does that only after
 * his yes, for an app he approved, once the record is saved and the outcome is known. The phone then decides again here,
 * on the notification as it is now, and says no to anything on the list below, whatever the laptop asked. There is no
 * "clear all" and no list of apps the laptop can widen.
 *
 * Dismissing is all this does. It never taps a button, so a chat is never marked read and nobody gets a read receipt.
 */
object ClearRules {
    /** An app that may be cleared, and whether its messages come with Reply and Mark as read buttons. */
    private val CHAT = setOf(FeedRules.WHATSAPP, FeedRules.MESSAGES, FeedRules.DISCORD, FeedRules.TELEGRAM, FeedRules.SIGNAL,
        FeedRules.INSTAGRAM, FeedRules.MESSENGER, FeedRules.LINKEDIN)
    private val PLAIN = setOf(FeedRules.GOOGLE_HOME)
    /** The daily check Switchboard posts for itself. */
    const val CHECK_CHANNEL = "feed_check"
    /** At most this many in one answer. */
    const val ASKS_MAX = 20
    /** At most this many in an hour, whatever the laptop asks. */
    const val HOUR_MAX = 60

    fun clearable(pkg: String): Boolean = pkg in CHAT || pkg in PLAIN
    fun chat(pkg: String): Boolean = pkg in CHAT

    /** The facts a decision needs, read from the notification once. */
    data class Facts(
        val pkg: String, val clearable: Boolean, val flags: Int, val category: String?, val fullScreen: Boolean,
        val template: String, val media: Boolean, val clock: Boolean, val buttons: Int, val title: String, val text: String,
        val cut: Boolean,
    )

    private val CATEGORIES = mapOf(
        Notification.CATEGORY_ALARM to "alarm", Notification.CATEGORY_CALL to "call", "missed_call" to "call",
        Notification.CATEGORY_TRANSPORT to "media", Notification.CATEGORY_NAVIGATION to "directions", "stopwatch" to "timer",
        Notification.CATEGORY_REMINDER to "reminder", Notification.CATEGORY_SERVICE to "running",
        Notification.CATEGORY_PROGRESS to "running", Notification.CATEGORY_SYSTEM to "system",
        Notification.CATEGORY_ERROR to "system", "location_sharing" to "running", "workout" to "running",
    )
    private const val RUNNING = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR or Notification.FLAG_FOREGROUND_SERVICE
    private val CALL_TEXT = Regex("(?i)\\b(?:missed|incoming|ongoing|declined)\\s+(?:group\\s+)?(?:voice\\s+|video\\s+)?calls?\\b")
    private val ALARM_TEXT = Regex("(?i)\\b(?:smoke|carbon monoxide|fire|gas|alarms?|sirens?|leak\\w*|flood\\w*|glass|break\\w*|break-in|intruder|" +
        "intrusion|emergency|evacuate|security (?:alert|event|system)|unlocked|open|jammed|freez\\w*)\\b|\\bCO\\b")
    private val SIGN_IN_TEXT = Regex("(?i)\\b(?:sign(?:ing)?[- ]?in|log(?:ging)?[- ]?in|is it you|was this you|is this you|approve|deny|" +
        "new device|linked device|trying to)\\b")

    /** Why this one is never cleared, or null. One word from a fixed list: it goes to the laptop, and no text does. */
    fun hold(f: Facts): String? = when {
        !clearable(f.pkg) -> "app"
        f.flags and Notification.FLAG_GROUP_SUMMARY != 0 -> "group"          // clearing one takes every child with it
        !f.clearable || f.flags and RUNNING != 0 -> "running"
        f.flags and Notification.FLAG_INSISTENT != 0 || f.fullScreen -> "alarm"
        f.category in CATEGORIES -> CATEGORIES.getValue(f.category!!)
        f.media || f.template.contains("MediaStyle") || f.template.contains("MediaCustomView") -> "media"
        f.template.contains("CallStyle") -> "call"
        f.clock -> "timer"
        CALL_TEXT.containsMatchIn(f.title) || CALL_TEXT.containsMatchIn(f.text) -> "call"
        f.pkg in PLAIN && (ALARM_TEXT.containsMatchIn(f.title) || ALARM_TEXT.containsMatchIn(f.text)) -> "alarm"
        SIGN_IN_TEXT.containsMatchIn(f.title + "\n" + f.text) -> "sign-in"
        // A chat app's notice that it doesn't call a message is about the account or the app.
        f.pkg in CHAT && f.category != Notification.CATEGORY_MESSAGE -> "system"
        // A prompt is a notification with buttons. A chat message's are Reply and Mark as read.
        f.buttons > 0 && f.pkg !in CHAT -> "buttons"
        FeedRules.dropReason(f.pkg, f.title, f.text) != null -> "private"
        f.cut || f.text.isBlank() -> "unread"                                // Nudges did not read all of it
        else -> null
    }

    /** One ask from the laptop. */
    data class Ask(val pkg: String, val key: String, val mark: String)

    private val HEX = Regex("[0-9a-f]{16}")

    /** The asks in an answer to a feed post. A malformed one is left out, and no number of them clears more than the cap. */
    fun asks(answer: JSONObject): List<Ask> {
        val list = answer.optJSONArray("clear") ?: return emptyList()
        return (0 until minOf(list.length(), ASKS_MAX)).mapNotNull { i ->
            val o = list.optJSONObject(i) ?: return@mapNotNull null
            val ask = Ask(o.optString("pkg"), o.optString("key"), o.optString("mark"))
            ask.takeIf { HEX.matches(it.key) && HEX.matches(it.mark) && it.pkg.length <= 100 }
        }.distinctBy { it.key }
    }

    /** The words and the time of one notification as a mark under this install's own salt. It changes when either does. The
     *  time is the newest message's in a chat, since a chat app posts the same message again and again, and else the
     *  one the app gave it, or the post's. */
    fun mark(key: String, postTime: Long, title: String, text: String, salt: ByteArray): String =
        FeedRules.keyHash("mark\u0000$key\u0000$postTime\u0000$title\u0000$text", salt)

    /** A withheld one: its mark carries nothing from its words. */
    fun heldMark(key: String, postTime: Long, salt: ByteArray): String = FeedRules.keyHash("held\u0000$key\u0000$postTime", salt)
}

/**
 * Which notifications of the switched-on apps Nudges has followed from the start. A chat keeps one notification and adds to
 * it, so one that was up before the reader began, or that changed while it was away, may hold a message with no record. So
 * may one that ever said something withheld, cut, or never to be cleared. Each stays until it goes away, whatever comes on
 * it later. Keys here are the hashed ones.
 */
class Followed(private val cap: Int = 300) {
    private fun <T> recent() = object : LinkedHashMap<String, T>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>?): Boolean = size > cap
    }
    /** What is up, by key: its mark as it is now. */
    private val marks = recent<String>()
    /** The mark of the last row handed to the laptop for what is up. The next row names it, so a lost row shows. */
    private val handed = recent<String>()
    /** The message times already handed over. Kept when he dealt with a chat, since the app may put the same ones up again. */
    private val times = recent<List<Long>>()
    private val unsure = HashSet<String>()

    @Synchronized fun posted(key: String, mark: String) { marks[key] = mark }
    /** Still the very one: nothing came in between the check and the clear. */
    @Synchronized fun shows(key: String, mark: String): Boolean = marks[key] == mark

    /** One row goes to the laptop. Returns the mark of the row before it on this notification, "" for the first. */
    @Synchronized fun hand(key: String, mark: String): String = (handed[key] ?: "").also { handed[key] = mark }
    @Synchronized fun started(key: String): Boolean = key in handed
    /** The laptop already has this very row, also after the app was started again. */
    @Synchronized fun has(key: String, mark: String): Boolean = handed[key] == mark

    /** True when everything on this chat is either recorded or the one message being recorded now. */
    @Synchronized fun whole(key: String, now: List<Long>): Boolean {
        // Counted one by one: two messages can carry the same time.
        val known = times[key].orEmpty().toMutableList()
        val fresh = now.filterNot { known.remove(it) }
        return fresh.isEmpty() || (fresh.size == 1 && fresh.single() == now.max())
    }
    @Synchronized fun learn(key: String, now: List<Long>) { times[key] = now.takeLast(TIMES) }

    /** `settled`: he tapped or swiped it, or Nudges cleared it. Gone any other way, say in a restart, its messages may come
     *  back with a new one, and nobody has dealt with them: they count as new again. */
    @Synchronized fun removed(key: String, settled: Boolean) {
        marks.remove(key); handed.remove(key); unsure.remove(key)
        if (!settled) times.remove(key)
    }
    /** Not to be cleared from here on, until it has gone away. */
    @Synchronized fun doubt(key: String) { unsure.add(key) }
    @Synchronized fun isUnsure(key: String): Boolean = key in unsure
    /** How many notifications of switched-on apps are up, as far as the reader knows. */
    @Synchronized fun size(): Int = marks.size

    /** What is up right now, by key and mark, when the reader connects or an app is switched on. */
    @Synchronized fun look(up: Map<String, String>) {
        // Gone while the reader was away: what it knew goes too, so the same key later starts with nothing known.
        marks.keys.retainAll(up.keys)
        handed.keys.retainAll(up.keys)
        times.keys.retainAll(up.keys)
        unsure.retainAll(up.keys)
        // Known only when the last row handed over is what is up: the app may have died between the two.
        up.forEach { (key, mark) -> if (marks[key] != mark || handed[key] != mark) unsure.add(key) }
    }

    /** Everything but what is unsure, which comes back unsure. */
    @Synchronized fun save(): JSONObject = JSONObject().apply {
        put("marks", JSONObject().apply { marks.forEach { (k, v) -> if (k !in unsure) put(k, v) } })
        put("handed", JSONObject().apply { handed.forEach { (k, v) -> if (k !in unsure) put(k, v) } })
        put("times", JSONObject().apply { times.forEach { (k, v) -> put(k, JSONArray(v)) } })
    }
    @Synchronized fun load(saved: JSONObject?) {
        saved?.optJSONObject("marks")?.let { o -> o.keys().forEach { if (it !in marks) marks[it] = o.optString(it) } }
        saved?.optJSONObject("handed")?.let { o -> o.keys().forEach { if (it !in handed) handed[it] = o.optString(it) } }
        saved?.optJSONObject("times")?.let { o ->
            o.keys().forEach { k -> if (k !in times) o.optJSONArray(k)?.let { a -> times[k] = (0 until a.length()).map(a::optLong) } }
        }
    }
    @Synchronized fun clear() { marks.clear(); handed.clear(); times.clear(); unsure.clear() }

    private companion object { const val TIMES = 50 }
}
