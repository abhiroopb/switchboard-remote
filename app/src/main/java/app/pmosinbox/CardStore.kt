package app.pmosinbox

import java.io.File
import java.security.MessageDigest

/**
 * What the phone keeps so a card opens at once and with no laptop (rt-3f4f377b341a). Abhi, Wed Dec 30 2026: "Loading the full card
 * takes too much time. These should be cached on the phone so it opens quicker." Whole cards, emails, pictures and the Drafts and
 * Handled lists, each a file in the app's private storage. That storage is left out of phone backups (data_extraction_rules.xml),
 * and [clear] empties it on Forget, on a revoke from the laptop and on a new pairing (InboxCache.clearSaved).
 *
 * One rule for what may never be here: a card that shows or takes a code (TodayItem.keeps). Plain files and no Android types, so it
 * is unit-tested. Safe from any thread.
 */
class CardStore(private val dir: File) {
    /** `at` is when it was saved, `version` whatever tells one copy from the next. */
    class Kept(val at: Long, val version: String, val bytes: ByteArray) { val text: String get() = String(bytes, Charsets.UTF_8) }

    enum class Kind(val mark: String) { CARD("c"), MAIL("m"), PICTURE("p"), LIST("l") }

    /** Taken before a request and given back with its answer: one asked for before a Forget is never saved after it. */
    fun ticket(): Int = cleared      // no lock: it is asked for on the main thread, and put looks again inside it

    fun put(kind: Kind, key: String, version: String, bytes: ByteArray, now: Long, ticket: Int) {
        if (key.isEmpty() || version.contains('\n') || bytes.size > MOST_ONE) return
        synchronized(LOCK) {
            if (ticket != cleared || kind == Kind.MAIL && one(key) in codeMail) return
            val f = file(kind, key)
            val tmp = File(dir, f.name + ".tmp")
            try {
                dir.mkdirs()
                tmp.outputStream().use { it.write("$now\n$version\n".toByteArray(Charsets.UTF_8)); it.write(bytes) }
                if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) tmp.delete() }
            } catch (e: java.io.IOException) { tmp.delete() }
        }
    }

    fun put(kind: Kind, key: String, version: String, text: String, now: Long, ticket: Int) = put(kind, key, version, text.toByteArray(Charsets.UTF_8), now, ticket)

    /** The kept copy, or null when there is none, it is damaged, or it is older than [MAX_AGE_MS]. */
    fun get(kind: Kind, key: String, now: Long): Kept? = synchronized(LOCK) {
        val all = try { file(kind, key).takeIf { it.isFile }?.readBytes() } catch (e: java.io.IOException) { null } ?: return null
        val one = all.indexOf(NL)
        val two = if (one < 0) -1 else (one + 1 until all.size).firstOrNull { all[it] == NL } ?: -1
        val at = if (one in 1..19) String(all, 0, one, Charsets.UTF_8).toLongOrNull() else null
        if (two < 0 || at == null || at > now + 60_000 || now - at > MAX_AGE_MS) { file(kind, key).delete(); return null }
        Kept(at, String(all, one + 1, two - one - 1, Charsets.UTF_8), all.copyOfRange(two + 1, all.size))
    }

    /** Takes one off the phone now: a card that started to ask for a code, a draft he dropped. */
    fun drop(kind: Kind, key: String) { synchronized(LOCK) { file(kind, key).delete() } }

    /** The emails behind cards that show or take a code: off the phone now, and never saved by any screen while the app runs. */
    fun neverMail(keys: Collection<String>) = synchronized(LOCK) { codeMail.addAll(keys.map(::one)); keys.forEach { file(Kind.MAIL, it).delete() } }

    /** Old copies go, and the oldest first while all of it is over [MOST_ALL]. */
    fun prune(now: Long) = synchronized(LOCK) {
        val files = dir.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
        var total = 0L
        for (f in files) {
            total += f.length()
            if (f.name.endsWith(".tmp") || now - f.lastModified() > MAX_AGE_MS || total > MOST_ALL) f.delete()
        }
    }

    fun clear() = synchronized(LOCK) { cleared++; dir.listFiles()?.forEach { it.delete() }; Unit }

    /** A key can hold anything, so its name on disk is a digest and never the key. */
    private fun file(kind: Kind, key: String) = File(dir, kind.mark + "-" + MessageDigest.getInstance("SHA-256").digest((if (kind == Kind.MAIL) one(key) else key).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) })

    companion object {
        const val DIR = "cards"
        const val MAX_AGE_MS = 14L * 24 * 3600_000
        const val MOST_ONE = 6 * 1024 * 1024
        const val MOST_ALL = 120L * 1024 * 1024
        private const val NL = '\n'.code.toByte()
        /** One lock and one count for every store on the phone: the screens each make their own over the same folder. */
        private val LOCK = Any()
        @Volatile private var cleared = 0
        private val codeMail = HashSet<String>()

        /** One email is one file, whichever page names it: "msg:gmail:1a2b", "nudge:done-1a2b" and "mail:1a2b". */
        private val NAMES = Regex("^(?:msg:gmail:|nudge:(?:done-)?|mail:)(.+)$")
        fun one(key: String): String = NAMES.find(key)?.let { "email:" + it.groupValues[1] } ?: key

        fun at(filesDir: File) = CardStore(File(filesDir, DIR))
    }
}

/**
 * What a card says after his tap, until the laptop's own line takes over (contract, "After a tap"). Abhi, Wed Dec 30 2026: "it showed a
 * toast an then didn't seem to do anything for a while". In memory, for the whole app. Main thread.
 */
object TapNow {
    private class Mine(val now: CardRules.Now, val before: String, val at: Long)
    private val mine = HashMap<String, Mine>()
    private const val KEPT_MS = 10 * 60_000L

    /** `item` is the card as it was when he tapped: a line the laptop had by then is older than this one. */
    fun say(item: org.json.JSONObject, now: CardRules.Now, clock: Long) {
        val key = item.optString("key")
        if (key.isNotEmpty()) mine[key] = Mine(now, mine[key]?.before ?: stamp(item), clock)
    }
    fun drop(key: String) { mine.remove(key) }
    fun clear() = mine.clear()

    fun of(item: org.json.JSONObject, clock: Long): CardRules.Now? {
        val key = item.optString("key")
        val m = mine[key]
        val theirs = CardRules.now(item.optJSONObject("now"))
        if (m == null || clock - m.at > KEPT_MS || theirs != null && stamp(item) != m.before) { mine.remove(key); return theirs }
        return m.now
    }
    private fun stamp(item: org.json.JSONObject) = item.optJSONObject("now")?.toString().orEmpty()
}
