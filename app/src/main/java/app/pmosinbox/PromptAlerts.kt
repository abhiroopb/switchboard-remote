package app.pmosinbox

/**
 * The alert for a permission prompt that has stopped work at the laptop (build 40, rt-5400e1978211). One alert a prompt: the laptop
 * sends it again while the prompt is up, and a repeat takes the last one's place and sounds again. Every answer from the laptop names
 * the prompts that are up, and the alert of any other is taken down. Plain values, so the unit tests need no Android.
 */
object PromptAlerts {
    const val KIND = "prompt"
    private const val TAG = "prompt:"
    private val ID = Regex("^[0-9a-f]{12}$")

    /** The notification's tag for a prompt, or null for an id this app doesn't know the shape of (it shows as any other alert). */
    fun tag(kind: String, id: String): String? = if (kind == KIND && ID.matches(id)) TAG + id else null

    /** Whether one that just came is still up. `open` is null when the laptop didn't say. */
    fun stillUp(tag: String, open: List<String>?): Boolean = open == null || tag.removePrefix(TAG) in open

    /** The alerts to take down. Nothing when the laptop didn't say which prompts are up. */
    fun closed(shown: List<String>, open: List<String>?): List<String> =
        if (open == null) emptyList() else shown.filter { it.startsWith(TAG) && !stillUp(it, open) }
}
