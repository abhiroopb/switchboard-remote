package app.pmosinbox

import org.json.JSONObject

/**
 * Slash commands typed on the phone (1.9.5, rt-e87e75e00c7f; Abhi, Tue Dec 22 2026 MYT: "I also need to be able to give
 * slash commands"). Pure, unit-tested. The list only helps him find a name: any command can be typed in full, and the
 * laptop decides which ones ask first (phone_wmux.ENDS).
 */
object SlashLogic {
    data class Command(val name: String, val about: String)

    /** Shown until the laptop's own list, with his skills, has loaded. */
    val BUILT_IN = listOf(
        Command("model", "Switch model"), Command("compact", "Shorten the conversation, keep a summary"),
        Command("context", "Show what fills the context window"), Command("usage", "Plan limits and usage"),
        Command("login", "Sign in to Claude"), Command("clear", "Empty the conversation"),
        Command("resume", "Go back to an earlier conversation"), Command("status", "Version, model and account"),
        Command("help", "Help"),
    )

    private val COMMAND = Regex("^/[A-Za-z][\\w-]*(?::[\\w-]+)*(?:[ \\t][^\\n]*)?$")

    /** True for one line that is a slash command: "/model", "/model opus", "/pm-os:todo add milk". "/usr/bin" is not. */
    fun isCommand(text: String): Boolean = COMMAND.matches(text.trim())

    /** The name being typed ("" right after the slash), or null when the list should not show. */
    fun query(text: String): String? =
        if (text.startsWith("/") && text.length <= 60 && text.drop(1).all { it.isLetterOrDigit() || it in "-_:" }) text.drop(1).lowercase() else null

    /** Names that start with what he typed, then names that hold it, then descriptions that do. */
    fun matches(all: List<Command>, query: String): List<Command> {
        if (query.isEmpty()) return all
        val starts = all.filter { it.name.lowercase().startsWith(query) || it.name.lowercase().substringAfter(':').startsWith(query) }
        val holds = all.filter { it !in starts && it.name.lowercase().contains(query) }
        val about = all.filter { it !in starts && it !in holds && query.length >= 3 && it.about.lowercase().contains(query) }
        return starts + holds + about
    }

    fun parse(json: JSONObject): List<Command> {
        val rows = json.optJSONArray("commands") ?: return emptyList()
        return valid((0 until rows.length()).mapNotNull { i ->
            rows.optJSONObject(i)?.let { Command(it.optString("name"), it.optString("about")) }
        })
    }

    /** Only rows whose name could be typed as a command. */
    fun valid(all: List<Command>): List<Command> = all.filter { it.name.none(Char::isWhitespace) && isCommand("/${it.name}") }
}
