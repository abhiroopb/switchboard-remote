package app.pmosinbox

/**
 * What the ongoing "Watching the inbox" notification says (Switchboard 1.4; the owner, Dec 10 2026: "Can you make
 * these switchboard prompts more descriptive"). The laptop's /api/events sends a `waiting` summary; the laptop
 * already gives sensitive items a generic title, so the title and lines are shown as they come. Pure, so it is
 * unit-tested; InboxWatchService builds the Android notification from it.
 */
object Ongoing {

    data class Waiting(
        val count: Int,
        val title: String,
        val text: String,
        val lines: List<String>,
        val key: String,
        val version: String,
        val letter: String,
        val label: String,
    )

    data class Shown(
        val title: String,
        /** One question: the whole text, shown with BigTextStyle. */
        val text: String?,
        /** Several: one line each, shown with InboxStyle. */
        val lines: List<String>,
        val summary: String?,
        /** The lock-screen version. */
        val publicTitle: String,
        /** The key an Open tap opens on; blank opens the Inbox list. */
        val openKey: String,
        val actions: Boolean,
        val later: Boolean,
        /** "Choose a · Label" when the laptop recommends one, for a single question only. */
        val choose: String?,
    )

    fun shown(w: Waiting): Shown = when {
        w.count <= 0 -> Shown(w.title.ifBlank { "All clear · connected" }, null, emptyList(), null,
            "Switchboard: all clear", "", actions = false, later = false, choose = null)
        w.count == 1 -> Shown(w.title.ifBlank { "Needs you" }, w.text.ifBlank { null }, emptyList(), null,
            "Switchboard: 1 waiting", w.key, actions = true, later = w.key.isNotBlank(),
            choose = if (w.key.isNotBlank() && w.letter.isNotBlank()) "Choose ${w.letter} · ${w.label.take(40)}".trimEnd(' ', '·') else null)
        else -> Shown("Needs you: ${w.count}", null, w.lines.filter { it.isNotBlank() }.take(6), "Connected over Tailscale",
            "Switchboard: ${w.count} waiting", "", actions = true, later = false, choose = null)
    }

    /** The notification is posted again only when this changes. */
    fun signature(w: Waiting): String =
        listOf("w", w.count, w.title, w.text, w.lines.joinToString("\u0001"), w.key, w.version, w.letter, w.label).joinToString("\u0002")
}
