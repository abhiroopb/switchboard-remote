package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject

/**
 * The Today page's side of the laptop (Switchboard 2.0.0, rt-624f8eaf02a3): the routes today_api.py serves, and one item
 * as the page reads it. An item is an Inbox card with a few fields on top (one_list.py), so its answers go out by the
 * Inbox's own routes with the Inbox's own key, and an answer in either view closes both.
 */
object TodayApi {
    const val FEED = "/api/today?lite=1&details=1&brief=1&tags=1&briefing=page"
    const val ACTION = "/api/today/action"
    const val CLEAR = "/api/today/clear"
    const val BACK = "/api/today/back"
    /** Do later and Save for later, with the day he sees it again (see_again.py on the laptop). */
    const val LATER = "/api/today/later"
    /** Drop: it is off his list, with an Undo by `BACK`. */
    const val DROP = "/api/today/drop"
    /** Try again or Drop on something in Errors. */
    const val ERROR = "/api/today/error"
    /** Every whole card the phone doesn't have yet, in one go. */
    fun cards(known: String): String = "/api/today/cards?known=" + enc(known)
    /** `group`: the rows of one key of the page by day (HandledDays), "" for the page itself. */
    fun handled(offset: Int, n: Int, search: String, group: String = ""): String = "/api/today/handled?stacked=1&offset=$offset&n=$n&search=" + enc(search) +
        if (group.isEmpty()) "" else "&group=" + enc(group)
    /** The last list, on the phone, for the next open. */
    const val FILE = "today-cache.json"

    fun item(key: String): String = "/api/today/item?details=1&brief=1&key=" + enc(key)
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    /** What the laptop said, whichever name it used for the words. */
    fun said(json: JSONObject): String = json.optString("text").ifBlank { json.optString("message") }

    /** Which save an Undo is for: the laptop names each day or date it saves. One before it did names none, and is asked with none. */
    fun receipt(json: JSONObject): String = json.optString("receipt")
    fun undoing(body: JSONObject, receipt: String): JSONObject = if (receipt.isBlank()) body else body.put("receipt", receipt)

    fun list(a: JSONArray?): List<JSONObject> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
    fun words(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }.filter { it.isNotEmpty() }

    fun draftRefs(card: JSONObject): List<String> = words(card.optJSONObject("drafts")?.optJSONArray("refs"))

    fun time(iso: String): Long = WorkersLogic.instant(iso)?.toEpochMilli() ?: 0L
}

/** One item of the list. */
class TodayItem(val json: JSONObject) {
    val key: String = json.optString("key")
    val version: String = json.optString("version")
    val kind: String = json.optString("kind")
    val brief: BriefCard.Brief? = BriefCard.parse(json.optJSONObject("brief"))
    val options: List<JSONObject> = TodayApi.list(json.optJSONArray("options"))
    val actions: List<JSONObject> = TodayApi.list(json.optJSONArray("actions"))
    val links: List<JSONObject> = TodayApi.list(json.optJSONArray("links")).filter { it.optString("url").isNotBlank() }
    val earlier: List<String> = TodayApi.list(json.optJSONArray("earlier")).map { it.optString("title") }.filter { it.isNotBlank() }
    /** The message behind it, for the full text ("" when there is none), and what it is called ("Email"). */
    val message: String = json.optString("message")
    val source: String = json.optString("source").ifBlank { "Message" }
    val lite: Boolean = json.optBoolean("lite")
    val handled: Boolean = json.optString("tier") == TodayLogic.Tier.HANDLED.id
    val draftRefs: List<String> = TodayApi.draftRefs(json)
    val draftPrivacy = TodayLogic.DraftPrivacy(TodayApi.words(json.optJSONArray("holds")).toSet(),
        json.optString("type"), json.optBoolean("sensitive"))
    /** True when the Inbox's own routes take its answer. */
    val inbox: Boolean = json.optString("answer_with", "inbox") != "today"
    val media: List<CardMedia.Media> = CardMedia.parse(json)

    /** The morning or evening briefing: opening it is what finishes it. */
    val briefing: Boolean = key.startsWith("quiet:briefing:")

    /** What the laptop sends whole: one that cut it says so. */
    private val long: String = (brief?.title.orEmpty().ifBlank { json.optString("title") }.ifBlank { json.optString("situation") }
        .ifBlank { json.optString("ask") }).replace("**", "").trim()

    /** Its name, the same on its row and at the top of the opened card (Abhi, Wed Dec 30 2026: "The title within the card should
     *  be a summary of what the to do is about (basically what the card shows before it is opened)"). */
    val title: String = json.optString("short").replace("**", "").trim().ifBlank { long }
    val short: String get() = title

    /** A card that asks for a code or key. Its box shows only while the laptop takes one, and what he types there is
     *  never kept, queued or passed on as ordinary words (security review). A "device" card only shows him a code. */
    val asksCode: Boolean = AnswerLogic.secret(json.optJSONObject("code")?.optString("format"))

    /** He can put it off until a day he picks. The briefing is never a row in the list, so its own button says so. */
    val canLater: Boolean = json.optBoolean("can_later") || briefing && TodayApi.list(json.optJSONArray("buttons")).any { it.optString("id") == TodayLogic.LATER }
    /** The day a right swipe saves, and whether a left swipe and Drop may take it off his list. `knows`: the laptop is new enough to
     *  say, so a card without them has neither. */
    val laterDay: CardRules.LaterDay? = CardRules.laterDay(json.optJSONObject("later_day"))
    val canDrop: Boolean = json.optBoolean("can_drop")
    val knows: Boolean = json.optBoolean(KNOWS) || says(json)
    /** What is happening with it after his last tap. */
    val now: CardRules.Now? = CardRules.now(json.optJSONObject("now"))
    /** Why a step waits for the laptop's own keyboard, "" when an agent can do it or it isn't one. */
    val atComputer: String = json.optJSONObject("at_computer")?.optString("why").orEmpty().trim()
    /** It may be kept on the phone. One that shows or takes a code never is (security review). */
    val keeps: Boolean = key.isNotEmpty() && version.isNotEmpty() && !CardRules.coded(json)
    /** He put it off, so its line says when he sees it again and not when it is due. */
    val putOff: Boolean = json.optBoolean("put_off")
    /** What the briefing may do comes from the laptop: without buttons of its own it has none. */
    val hasButtons: Boolean = (json.optJSONArray("buttons")?.length() ?: 0) > 0

    /** Typed words are an answer to this card. Everywhere else they are an ask about it (Something else). */
    val typed: Boolean = inbox && json.optString("tier") != "handled" && (json.optJSONObject("composer")?.optBoolean("enabled") ?: false)

    /** A handled item's line on its row and in the sheet (ActionSheet, HandledScreen). */
    val handledLine: String = TodayLogic.handledLine(json.optJSONObject("did")?.optString("what").orEmpty(),
        json.optJSONObject("closed")?.optString("why").orEmpty(), json.optString("why"))

    /** How far what he asked for on it has come, null when he asked for nothing. A shape the app doesn't know is "". */
    val work: String? = json.opt("work").let { w -> if (w == null || w == JSONObject.NULL || (w is JSONObject && w.length() == 0)) null else (w as? JSONObject)?.optString("state").orEmpty() }
    /** What is left of it, one line per part. */
    val left: List<String> = if (work == null || work == "done") emptyList() else TodayApi.words(json.optJSONObject("work")?.optJSONArray("left"))

    /** When he last asked for something on it, and the laptop's line on what is happening now, when it has one. */
    val askedAt: Long = TodayApi.time(json.optJSONObject("work")?.optString("at").orEmpty())
    val doing: String = json.optJSONObject("work")?.optString("now").orEmpty()

    val row: TodayLogic.Row = TodayLogic.place(TodayLogic.Tier.of(json.optString("tier")), work).let { tier ->
        TodayLogic.Row(key, tier, title, json.optString("why"),
            needsYou = json.optBoolean("needs_you", tier != TodayLogic.Tier.READ && tier != TodayLogic.Tier.HANDLED) ||
                (work != null && work != "done" && tier == TodayLogic.Tier.TODO),
            dueAt = TodayApi.time(json.optString("due_at")),
            covers = TodayApi.words(json.optJSONArray("covers")).toSet() + key,
            options = options.size,
            pictures = options.count { o -> CardMedia.forOption(media, o.optString("letter")).any { it.thumb.isNotEmpty() } },
            // The laptop says which cards are approvals. An older laptop doesn't, so the app reads the card.
            approval = json.optBoolean("approval", kind == "purchase" ||
                options.firstOrNull()?.optString("label").orEmpty().startsWith("Approve")),
            typed = typed, person = json.optString("person"))
    }

    /** What Clear and Done send: the item, and a stamp of exactly what he saw in it. */
    fun clearBody(): JSONObject = JSONObject().put("id", key).apply {
        json.optString("stamp").let { if (it.isNotEmpty()) put("stamp", it) }
    }

    /** The group the laptop puts it in on Later and Handled ("" for the page's own), and whether that group starts closed. */
    val heading: String = json.optString("list_heading")
    val headingClosed: Boolean = json.optBoolean("list_collapsed")
    /** How many the laptop says that group holds: 0 for no count, below 0 when it didn't say. */
    val headingCount: Int = json.optInt("list_count", -1)

    /** Still on his list: on the page, or in Later. */
    val open: Boolean = row.tier in TodayLogic.ON || row.tier == TodayLogic.Tier.LATER

    val buttons: List<TodayLogic.Button> = TodayLogic.buttons(sent("buttons"))

    /** The choices under its open email, and what waits behind More: both the laptop's own pick (today_actions.with_bar). Empty
     *  from an older laptop. */
    val bar: List<TodayLogic.Button> = TodayLogic.bar(sent("bar"))
    val more: List<TodayLogic.Button> = TodayLogic.bar(sent("more"))
    /** The days "Set a date" offers, on a row under No date. The laptop's, like the headings. */
    val dates: List<DateLogic.Day> = TodayApi.list(json.optJSONArray("dates")).map { DateLogic.Day(it.optString("label"), it.optString("date"), it.optString("tier"), it.optString("heading")) }
        .filter { it.label.isNotBlank() && it.date.isNotBlank() }
    /** The message on its own site. */
    val link: String = json.optString("link")
    private fun sent(name: String) = TodayApi.list(json.optJSONArray(name)).map { TodayLogic.Button(it.optString("id"), it.optString("label"), it.optString("asks")) }

    /** An account alert still waiting to hear whether it was him. */
    val asksWho: Boolean = open && (TodayLogic.asksWho(buttons) || TodayLogic.asksWho(bar))

    /** The one filled button, checked against what the card really carries. None on an alert that asks whether it was him: no
     *  answer there is ever drawn as the likely one, whatever the laptop names. */
    val main: CardRules.Main? = CardRules.main(json.optJSONObject("main"))?.takeIf { m ->
        !TodayLogic.asksWho(buttons) && !TodayLogic.asksWho(bar) && when (m.by) {
            "option" -> options.any { it.optString("letter") == m.id }
            "action" -> actions.any { it.optString("id") == m.id }
            "button" -> (buttons + bar).any { it.id == m.id && it.id != TodayLogic.ELSE }
            "link" -> m.id == link || links.any { it.optString("url") == m.id } || CardRules.saysWhere(m)
            else -> row.tier == TodayLogic.Tier.READ
        }
    }

    /** Its picture: the card's own emoji, else one for its kind. */
    val emoji: String = json.optString("emoji").ifBlank { EMOJI[json.optString("type")] ?: EMOJI[kind] ?: row.tier.emoji }

    companion object {
        /** Set by the page on every card of a list in which one says what it allows. */
        const val KNOWS = "_knows"
        fun says(json: JSONObject): Boolean = json.has("can_drop") || json.has("main") || json.has("later_day")
        private val EMOJI = mapOf("shipping" to "📦", "order" to "🛍️", "receipt" to "🧾", "bill" to "🧾", "newsletter" to "🗞️",
            "calendar" to "📅", "travel" to "🧳", "trip" to "🧳", "message" to "✉️", "todo" to "☑️", "report" to "📄",
            "nudges-did" to "📬", "purchase" to "🛒", "question" to "💬", "alert" to "🔔")
    }
}
