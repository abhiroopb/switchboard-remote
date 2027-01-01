package app.pmosinbox

import org.json.JSONObject

/**
 * The count of every app's notifications (Switchboard 2.0.1, rt-13b5e627af48), kept free of Android for the JVM tests.
 * Abhi, Wed Dec 23 2026: "The end goal is I only want to look at switchboard and not at all the other notifications".
 *
 * For an app he has not switched on, a count is all there is: the listener hands this file an app's name and a key that
 * is never stored or sent, and no title, text or channel is read. Bank, health and sign-in apps are counted together
 * under one name, here too. The laptop gets the names of the apps he can switch on, and one number for all the rest.
 */
object CountRules {
    /** Bank, health and sign-in apps, together. */
    const val OTHER = "other"
    const val DAYS = 3
    const val APPS_MAX = 100
    /** Counts ride an existing network moment, at most this often. */
    const val GAP_MS = 30 * 60_000L

    private val HEALTH_ANY = listOf("health", "medic", "pharma", "clinic", "doctor", "patient", "therap", "hospital", "fitbit",
        "mychart", "walgreens", "zocdoc", "goodrx", "teladoc", "betterhelp", "headspace", "kaiser")
    /** Money apps whose names FeedRules.bankPackage doesn't catch. "bank" and "pay" count anywhere, so a game may go in too. */
    private val MONEY_ANY = listOf("bank", "pay", "capone", "capitalone", "wallet", "finance", "money", "invest", "broker",
        "credit", "crypto", "coinbase", "robinhood", "wealth", "insur", "tax", "etrade", "revolut", "tiller", "splitwise")
    private val HEALTH_PART = setOf("cvs", "flo", "clue", "kp", "calm", "epic", "glow", "noom", "ovia")
    private val SIGN_IN_ANY = listOf("authenticator", "authy", "duosecurity", "duomobile", "dashlane", "onepassword", "lastpass",
        "bitwarden", "okta", "password", "keepass", "yubico")

    fun healthPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return HEALTH_ANY.any { p.contains(it) } || p.split('.').any { it in HEALTH_PART }
    }

    fun signInPackage(pkg: String): Boolean = SIGN_IN_ANY.any { pkg.lowercase().contains(it) }

    private fun moneyPackage(pkg: String): Boolean = MONEY_ANY.any { pkg.lowercase().contains(it) }

    fun privatePackage(pkg: String): Boolean =
        FeedRules.bankPackage(pkg) || moneyPackage(pkg) || healthPackage(pkg) || signInPackage(pkg)

    private val NAME = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")

    /** The name an app is counted under. */
    fun bucket(pkg: String): String = if (privatePackage(pkg) || pkg.length > 100 || !NAME.matches(pkg)) OTHER else pkg

    private val GENERIC = setOf("com", "org", "net", "io", "app", "apps", "android", "google", "mobile", "client", "co")

    /** A name for the Phone feed page, which Android won't give for an app Switchboard can't see. */
    fun label(bucket: String): String {
        if (bucket == OTHER) return "Bank, health and sign-in apps"
        FeedRules.OFFERED.firstOrNull { it.pkg == bucket }?.let { return it.label }
        val parts = bucket.split('.').filter { it.lowercase() !in GENERIC }
        return parts.ifEmpty { listOf(bucket) }.joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
    }

    /** The day a notification belongs to: the UTC day of its post time, as the laptop files it. */
    fun day(postTime: Long): String = java.time.Instant.ofEpochMilli(postTime).atOffset(java.time.ZoneOffset.UTC).toLocalDate().toString()
}

/**
 * One count per app per day. The fields, as the laptop reads them:
 *  n     new notifications (one that only changes is not new)
 *  all   every post of an app he switched on, repeats included
 *  same  of those, the ones with nothing new in them
 *  sent  of those, the ones handed to the laptop. all = same + sent, or the reader missed one
 *  self  went away by themselves     him   he opened or dismissed them
 */
class DayCounts {
    private val days = java.util.TreeMap<String, java.util.TreeMap<String, IntArray>>()
    /** What is up now, so a change is not counted as new. Keys stay in memory only. */
    private val up = object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 500
    }
    private val changed = java.util.TreeSet<String>()

    private fun cell(day: String, app: String): IntArray {
        while (days.size > CountRules.DAYS) days.remove(days.firstKey())
        val apps = days.getOrPut(day) { java.util.TreeMap() }
        changed.add(day)
        val name = if (app in apps || apps.size < CountRules.APPS_MAX) app else CountRules.OTHER
        return apps.getOrPut(name) { IntArray(FIELDS.size) }
    }

    /** False when it is only a change of one already counted, so there is nothing to save. */
    @Synchronized fun posted(day: String, app: String, key: String): Boolean {
        val new = up.put(key, true) == null
        if (new) cell(day, app)[0]++
        return new
    }

    /** One post of an app he switched on, before anything in it is read: what read() never accounts for shows as lost. */
    @Synchronized fun arrived(day: String, app: String) { cell(day, app)[1]++ }

    /** What came of that post: handed to the laptop, or a repeat with nothing new. */
    @Synchronized fun read(day: String, app: String, sent: Boolean) { cell(day, app)[if (sent) 3 else 2]++ }

    /** `his` is null when Nudges cleared it, which is neither. False when nothing was counted. */
    @Synchronized fun removed(day: String, app: String, key: String, his: Boolean?): Boolean {
        if (up.remove(key) == null || his == null) return false
        cell(day, app)[if (his) 5 else 4]++
        return true
    }

    /** Counting every app was switched off: only these apps' counts stay, here and in the file. */
    @Synchronized fun keepOnly(apps: Set<String>) { days.values.forEach { it.keys.retainAll(apps) } }

    @Synchronized fun changedDays(): List<String> = changed.filter { it in days }
    /** The laptop took this body. A count that came while it was on its way keeps the day changed. */
    @Synchronized fun sent(day: String, body: JSONObject, names: Set<String>? = null) {
        if (body(day, names).toString() == body.toString()) changed.remove(day)
    }

    /** {"day", "apps": {name: {field: count}}}, zeros left out. Totals for the day so far, so one sent twice is the same.
     *  With `names`, every other app goes together under OTHER: what leaves the phone names only the apps he can switch on. */
    @Synchronized fun body(day: String, names: Set<String>? = null): JSONObject {
        val apps = JSONObject()
        val all = java.util.TreeMap<String, IntArray>()
        days[day]?.forEach { (app, c) ->
            val to = all.getOrPut(if (names == null || app in names) app else CountRules.OTHER) { IntArray(FIELDS.size) }
            c.forEachIndexed { i, n -> to[i] += n }
        }
        all.forEach { (app, c) ->
            apps.put(app, JSONObject().apply { FIELDS.forEachIndexed { i, f -> if (c[i] > 0) put(f, c[i]) } })
        }
        return JSONObject().put("day", day).put("apps", apps)
    }

    /** New notifications today by app, the most first. */
    @Synchronized fun today(day: String): List<Pair<String, Int>> =
        days[day]?.map { it.key to it.value[0] }?.filter { it.second > 0 }?.sortedByDescending { it.second } ?: emptyList()

    @Synchronized fun save(): JSONObject = JSONObject().apply { days.keys.forEach { put(it, body(it).getJSONObject("apps")) } }

    @Synchronized fun load(saved: JSONObject?) {
        for (day in saved?.keys()?.asSequence()?.toList().orEmpty()) {
            val apps = saved!!.optJSONObject(day) ?: continue
            for (app in apps.keys()) {
                val from = apps.optJSONObject(app) ?: continue
                val c = cell(day, app)
                FIELDS.forEachIndexed { i, f -> c[i] += from.optInt(f).coerceAtLeast(0) }
            }
        }
    }

    @Synchronized fun clear() { days.clear(); changed.clear() }

    companion object { val FIELDS = listOf("n", "all", "same", "sent", "self", "him") }
}
