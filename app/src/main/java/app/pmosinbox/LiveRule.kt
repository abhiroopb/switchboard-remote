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
    const val SAY = "This one waits for the latest list. Tap it again in a moment."
    /** The same for words he typed, which go back in their box. */
    const val WORDS = "That waits for the latest list. Your words are still here, so send them again in a moment."

    private val ACTS = Regex("\\b(?:(?:approve|send|post|publish|share|buy|purchase|pay|order|book|delete|remove|trash|unsubscribe|cancel|" +
        "confirm|accept|submit|forward|invite|merge|sign|allow|grant|permit)(?:e?s)?|repl(?:y|ies)|presses yes|go ahead)\\b", RegexOption.IGNORE_CASE)
    /** The laptop's own buttons: "Have a reply drafted" only starts work, so fewer words count. */
    private val DOES = Regex("\\b(?:approve|send|post|publish|buy|purchase|pay|delete|trash|unsubscribe|allow)\\b", RegexOption.IGNORE_CASE)
    /** A card's one option, which the laptop turns into a button (inbox_card_rules.ONLY_OPTION). It is judged as the option it is. */
    private const val ONLY = "only_option"
    /** Buttons this app draws itself where the laptop lists none. They only put a card away, and Undo brings it back. */
    private val AWAY = setOf("done", "dismiss", "do_later", "undo_later", "later", "later_v7", "snooze", "mark_read", "unread", "undo")

    /** A choice or a button in plain words, so the rule is tested without Android. `says` is all it is judged by. */
    data class Choice(val id: String, val label: String, val says: List<String>)
    data class Card(val whole: Boolean, val options: List<Choice>, val actions: List<Choice>)

    fun option(vararg words: String) = words.any { ACTS.containsMatchIn(it) }
    fun button(label: String) = DOES.containsMatchIn(label)
    private fun option(c: Choice) = option(*c.says.toTypedArray())
    private fun action(c: Choice) = if (c.id == ONLY) option(c) else button(c.label)

    /** What a tap or typed words on this card would wait for. One the card doesn't list can't be judged, so it waits. */
    fun waits(card: Card, letter: String = "", action: String = "", text: String = ""): Boolean = when {
        card.whole -> true
        letter.isNotEmpty() -> card.options.firstOrNull { it.id == letter }?.let { option(it) } ?: true
        action.isNotEmpty() -> card.actions.firstOrNull { it.id == action }?.let { action(it) } ?: (action !in AWAY)
        // His own words wait where they ask for such a thing, and where one of the choices would.
        else -> text.isNotBlank() && (option(text) || card.options.any { option(it) })
    }

    /** Any button of this card says it waits. `labels` are the laptop's other buttons on it. */
    fun marks(card: Card, labels: List<String>) = card.whole || card.options.any { option(it) } || card.actions.any { action(it) } || labels.any { button(it) }

    /** The words a choice is judged by: all he is shown for it. Its `body` is shown where the laptop gave no outcome (TodayLogic.does). */
    fun words(label: String, price: String, outcome: String, sentence: String, body: String) =
        listOf(label, price, outcome, sentence) + if (outcome.isBlank()) listOf(body) else emptyList()

    // --- the same, for the laptop's cards ---------------------------------------------------------------------------------------

    /** This whole card waits: every choice on it is one of those. */
    fun card(item: JSONObject) = item.optBoolean("approval") || item.optJSONObject("code") != null

    /** By a choice's name and by what the laptop says it does ("Yes": "Sends the email to Sam"). The laptop may keep an
     *  option's first name under `price` (card_brief.button_names). */
    private fun says(o: JSONObject) = words(o.optString("label"), o.optString("price"), o.optString("outcome"), o.optString("sentence"), o.optString("body"))
    private fun choice(a: JSONObject) = Choice(a.optString("id"), a.optString("label"), says(a) + a.optString("body"))

    fun read(item: JSONObject) = Card(card(item),
        TodayApi.list(item.optJSONArray("options")).map { Choice(it.optString("letter"), it.optString("label"), says(it)) },
        TodayApi.list(item.optJSONArray("actions")).map { choice(it) })

    fun option(item: JSONObject, o: JSONObject) = card(item) || option(*says(o).toTypedArray())
    /** One of the card's own actions. */
    fun action(item: JSONObject, a: JSONObject) = card(item) || action(choice(a))
    /** One of the laptop's other buttons on this item, with any words he typed for it. */
    fun button(item: JSONObject, label: String, text: String = "") = card(item) || button(label) || option(text)
    fun marks(item: JSONObject, labels: List<String>) = marks(read(item), labels)
    /** What [CardAnswers.send] is about to post. */
    fun waits(item: JSONObject, body: JSONObject) = waits(read(item), body.optString("letter"), body.optString("action"), body.optString("text"))
}
