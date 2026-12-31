package app.pmosinbox

import org.json.JSONObject

/**
 * Fetches whole cards, their emails and their pictures as soon as a list comes, so a card opens at once and with no laptop
 * (rt-3f4f377b341a). Abhi, Wed Dec 30 2026: "Loading the full card takes too much time. These should be cached on the phone so it
 * opens quicker." They stand in CardStore on the phone, and in memory for the cards of this list.
 *
 * One list at a time on one quiet background thread. It only reads: nothing here answers, marks or changes anything. A card with a
 * code is never kept (TodayItem.keeps). `came` runs on the main thread when a whole card arrived.
 */
class CardKeeper(private val host: MainActivity, private val came: (String) -> Unit) {
    private class Copy(val version: String, val face: String, val card: JSONObject, val at: Long)

    private val here = HashMap<String, Copy>()      // main thread
    private val store = CardStore.at(host.filesDir)
    private var busy = false
    private var next: Pair<List<TodayItem>, Boolean>? = null
    /** The laptop has no page for many cards at once, so they are asked for one by one. */
    @Volatile private var oldLaptop = false
    /** What didn't come, by key, with when: not asked for again at every list. */
    private val tried = HashMap<String, Pair<String, Long>>()

    /** The kept whole card, only while the list still shows the same one. */
    fun card(i: TodayItem): JSONObject? = copy(i)?.card
    fun at(i: TodayItem): Long = copy(i)?.at ?: 0L
    private fun copy(i: TodayItem): Copy? = here[i.key]?.takeIf { i.keeps && it.version == i.version && it.face == face(i) }

    /** What must still be the same for a kept copy to be this card: what it shows, and which drafts it carries. */
    private fun face(i: TodayItem) = CardAnswers.face(i.json) + "\n" + i.draftRefs.joinToString(",")

    /** Taken before the open card asks for itself, and given back with the answer. */
    fun ticket(): Int = store.ticket()

    /** One the open card fetched for itself. An answer from before a Forget is dropped. */
    fun put(i: TodayItem, card: JSONObject, ticket: Int) {
        if (!i.keeps || CardRules.coded(card)) return
        if (store.ticket() != ticket) return
        val c = Copy(i.version, face(i), card, System.currentTimeMillis())
        here[i.key] = c
        WORK.execute { save(i.key, c, ticket) }
    }

    /** A new list. `fresh`: straight from the laptop, so what is missing can be asked for. */
    fun follow(items: List<TodayItem>, fresh: Boolean) {
        val codes = items.filter { !it.keeps }
        if (codes.isNotEmpty()) {
            codes.forEach { here.remove(it.key) }
            WORK.execute { codes.forEach { store.drop(CardStore.Kind.CARD, it.key) }; store.neverMail(codes.map { it.message }.filter { it.isNotEmpty() }) }
        }
        if (here.size > MOST) here.keys.retainAll(items.map { it.key }.toSet())
        // Handled's page and Today's list can both wait: neither takes the other's turn.
        if (busy) { next = (items + next?.first.orEmpty()).distinctBy { it.key } to (fresh || next?.second == true); return }
        run(items, fresh)
    }

    private fun run(items: List<TodayItem>, fresh: Boolean) {
        val now = System.currentTimeMillis()
        val want = items.filter { it.lite && it.keeps && card(it) == null && tried[it.key]?.let { (v, at) -> v == it.version && now - at < AGAIN_MS } != true }
        val mails = items.filter { it.keeps && it.message.isNotEmpty() && it.row.tier != TodayLogic.Tier.HANDLED }.map { it.message }.distinct().take(MAILS)
        val pictures = items.flatMap { it.media }.map { it.thumb }.filter { it.isNotEmpty() }.distinct().take(PICTURES)
        if (want.isEmpty() && (!fresh || mails.all { it in seen } && pictures.all { it in seen })) return
        val faces = want.associate { it.key to face(it) }
        val have = items.filter { !it.lite || card(it) != null }.associate { it.key to it.version }
        val ticket = store.ticket()
        busy = true
        WORK.execute {
            val got = HashSet<String>()
            val read = HashSet<String>()      // emails and pictures that are here, or that the laptop has not got
            fun take(i: TodayItem, card: JSONObject, at: Long, save: Boolean) {
                // Choices of another version are never shown under this one, where a tap would pass as current.
                if (CardRules.coded(card) || card.optBoolean("lite") || i.options.isNotEmpty() && card.optString("version") != i.version) return
                val c = Copy(i.version, faces.getValue(i.key), card, at)
                if (save) save(i.key, c, ticket)
                got.add(i.key)
                host.runOnUiThread { if (!host.isDestroyed && store.ticket() == ticket) { here[i.key] = c; came(i.key) } }
            }
            try {
                for (i in want) store.get(CardStore.Kind.CARD, i.key, now)?.takeIf { it.version == i.version }?.let { k ->
                    val j = try { JSONObject(k.text) } catch (e: org.json.JSONException) { null }
                    val card = j?.optJSONObject("card")
                    if (card != null && j.optString("face") == faces[i.key]) take(i, card, k.at, save = false)
                }
                if (fresh) {
                    val missing = want.filter { it.key !in got }
                    if (missing.isNotEmpty()) fetch(items, missing, have + got.associateWith { k -> want.first { it.key == k }.version }) { i, c -> take(i, c, System.currentTimeMillis(), save = true) }
                    if (!saver()) { emails(mails, ticket, read); CardMedia.keepAll(host.api, store, pictures, ticket, read) }
                    if (System.currentTimeMillis() - pruned > 3600_000L) { pruned = System.currentTimeMillis(); store.prune(pruned) }
                }
            } catch (e: Exception) {      // a bad answer only means the card is asked for when he opens it
            } finally {
                host.runOnUiThread {
                    busy = false
                    if (fresh) { want.filter { it.key !in got }.forEach { tried[it.key] = it.version to now }; seen.addAll(read) }
                    next?.let { (l, f) -> next = null; if (!host.isDestroyed) run(l, f) }
                }
            }
        }
    }

    private fun fetch(items: List<TodayItem>, missing: List<TodayItem>, have: Map<String, String>, take: (TodayItem, JSONObject) -> Unit) {
        val open = missing.filter { it.row.tier != TodayLogic.Tier.HANDLED }
        var left = missing - open.toSet()       // the laptop's one page is for the open list
        if (open.isNotEmpty()) {
            if (!oldLaptop) try {
                val cards = host.api.getJson(TodayApi.cards(CardRules.known(items.filter { it.row.tier != TodayLogic.Tier.HANDLED }) { have[it] }), 60).optJSONObject("cards") ?: JSONObject()
                for (i in open) cards.optJSONObject(i.key)?.let { take(i, it) }
            } catch (e: Api.Failed) { if (e.code == 404) oldLaptop = true }
            catch (e: java.io.IOException) { return }
            if (oldLaptop) left = open + left
        }
        for (i in left.take(ONE_BY_ONE)) {
            fun ask(path: String) = try { host.api.getJson(path, 20).optJSONObject("card")?.takeIf { it.optString("key") == i.key } } catch (e: Api.Failed) { null }
            try { ((if (i.inbox) ask(InboxCache.cardPath(i.key)) else null) ?: ask(TodayApi.item(i.key)))?.let { take(i, it) } }
            catch (e: java.io.IOException) { return }     // out of reach: the next list tries again
        }
    }

    /** Emails behind the cards. One read already stays until it is opened, which reads it again. */
    private fun emails(keys: List<String>, ticket: Int, read: MutableSet<String>) {
        val now = System.currentTimeMillis()
        for (k in keys) if (store.get(CardStore.Kind.MAIL, k, now) != null) read.add(k) else try {
            store.put(CardStore.Kind.MAIL, k, "", host.api.getJson(MailLogic.path(k), 40).toString(), System.currentTimeMillis(), ticket)
            read.add(k)
        } catch (e: Api.Failed) { read.add(k) } catch (e: org.json.JSONException) { read.add(k) } catch (e: java.io.IOException) { return }
    }

    private fun save(key: String, c: Copy, ticket: Int) =
        store.put(CardStore.Kind.CARD, key, c.version, JSONObject().put("face", c.face).put("card", c.card).toString(), c.at, ticket)

    /** Android's Data Saver is on and this network counts: only the cards' own words are fetched ahead. */
    private fun saver(): Boolean = host.getSystemService(android.net.ConnectivityManager::class.java)?.let {
        it.isActiveNetworkMetered && it.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED } ?: false

    /** Emails and pictures looked at since the app started. */
    private val seen = HashSet<String>()

    private companion object {
        const val MOST = 300
        const val MAILS = 25
        const val PICTURES = 60
        const val ONE_BY_ONE = 30
        const val AGAIN_MS = 10 * 60_000L
        @Volatile var pruned = 0L
        val WORK: java.util.concurrent.ExecutorService by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "card-keeper").apply { isDaemon = true } } }
    }
}
