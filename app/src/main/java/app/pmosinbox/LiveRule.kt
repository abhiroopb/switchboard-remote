package app.pmosinbox

import org.json.JSONObject

/**
 * Which taps wait for a list straight from the laptop (rt-734e699943a0, Abhi, Thu Dec 24 2026: "I keep getting refreshing the
 * list when I hit an action button"). Every other tap goes at once, with the version he was looking at, and the laptop
 * refuses it in its own words when the item changed. What sends, spends, deletes or approves something, and a card that
 * takes a code, still waits, and its button says so before he taps. The laptop's own rule is list_age.py.
 */
object LiveRule {
    /** Over the buttons of an approval or a code card, where everything waits. */
    const val LINE = "Getting the latest from your laptop. What you do here waits for it."
    /** On the end of a button that waits. */
    const val MARK = "refreshing"
    const val SAY = "This one waits for the latest list, a moment more. Its button says when it is ready."

    private val ACTS = Regex("\\b(?:(?:approve|send|post|publish|share|buy|purchase|pay|order|book|delete|remove|trash|unsubscribe|cancel|" +
        "confirm|accept|submit|forward|invite|merge|sign)s?|repl(?:y|ies)|go ahead)\\b", RegexOption.IGNORE_CASE)
    /** The laptop's own buttons: "Have a reply drafted" only starts work, so fewer words count. */
    private val DOES = Regex("\\b(?:approve|send|post|publish|buy|purchase|pay|delete|trash|unsubscribe)\\b", RegexOption.IGNORE_CASE)

    fun option(vararg words: String) = words.any { ACTS.containsMatchIn(it) }
    fun button(label: String) = DOES.containsMatchIn(label)

    /** This whole card waits: every choice on it is one of those. */
    fun card(item: JSONObject) = item.optBoolean("approval") || item.optJSONObject("code") != null

    /** A tap on this option, by its name and by what the laptop says it does ("Yes": "Sends the email to Sam"). The laptop
     *  may keep an option's first name under `price` (card_brief.button_names). */
    fun option(item: JSONObject, o: JSONObject) = card(item) || option(o.optString("label"), o.optString("price"), o.optString("outcome"), o.optString("sentence"))

    /** One of the laptop's own buttons on this item, with any words he typed for it. */
    fun button(item: JSONObject, label: String, text: String = "") = card(item) || button(label) || option(text)

    /** Any button of this item says it waits. `labels` are the laptop's own buttons on it. */
    fun marks(item: JSONObject, labels: List<String>) =
        card(item) || TodayApi.list(item.optJSONArray("options")).any { option(item, it) } || labels.any { button(it) }

    /** What [CardAnswers.send] is about to post. His own words wait only where one of the choices would. */
    fun waits(item: JSONObject, body: JSONObject): Boolean {
        if (card(item)) return true
        val options = TodayApi.list(item.optJSONArray("options"))
        val letter = body.optString("letter")
        if (letter.isNotEmpty()) return options.firstOrNull { it.optString("letter") == letter }?.let { option(item, it) } ?: true
        val action = body.optString("action")
        // One the card doesn't list is one this can't judge, so it waits.
        if (action.isNotEmpty()) return TodayApi.list(item.optJSONArray("actions")).firstOrNull { it.optString("id") == action }
            ?.let { button(it.optString("label")) } ?: true
        return body.optString("text").isNotBlank() && options.any { option(item, it) }
    }
}
