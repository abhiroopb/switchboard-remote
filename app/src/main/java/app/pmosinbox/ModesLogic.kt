package app.pmosinbox

/**
 * Named model modes (1.9.x, rt-9f6ebaaf85f8; Abhi, Dec 19 2026: "I want to be able to switch between any models" and
 * "I want something similar to how Amp works"). He picks a mode by name (Smart, Deep, Fast, Rush, and later GPT and
 * Gemini); the laptop maps it to a harness, a model and an effort (model_modes.py, protocol 16). This file holds the
 * words and the choices, pure Kotlin and unit-tested on the JVM; [ModesUi] draws them.
 *
 * Where he picks: a chip above the CoS composer (CoS's own mode: Use now restarts CoS onto the same conversation once
 * it is idle, Next start waits) and a Mode field on the New worker sheet (this task, or this workstream's default
 * with the box under it). A greyed mode shows its reason and can never be picked.
 */
object ModesLogic {

    data class Mode(
        val name: String,
        val label: String,
        val blurb: String,
        val harness: String,
        val model: String,
        val effort: String,
        val offered: Boolean,
        val reason: String,
    )

    private val MODELS = mapOf("opus" to "Opus", "fable" to "Fable", "sonnet" to "Sonnet", "haiku" to "Haiku")
    private val EFFORTS = mapOf("low" to "low", "medium" to "medium", "high" to "high", "xhigh" to "extra-high", "max" to "max")
    private val HARNESSES = mapOf("codex" to "Codex", "agy" to "Antigravity")

    /** "Opus, high effort" for a Claude mode; "Through Codex" for another harness. */
    fun runs(m: Mode): String {
        if (m.harness != "claude") return "Through ${HARNESSES[m.harness] ?: m.harness}"
        val model = MODELS[m.model] ?: m.model.replaceFirstChar { it.uppercase() }
        val effort = EFFORTS[m.effort] ?: m.effort
        return "$model, $effort effort"
    }

    /** One line under a mode in a list: the laptop's blurb (it names the model and effort), what it runs when there
     *  is no blurb, or why it is greyed. */
    fun detail(m: Mode): String =
        if (m.offered) m.blurb.ifBlank { runs(m) + "." }
        else "Not yet: ${m.reason.ifBlank { "not offered yet." }}"

    /** The CoS chip's words: "Mode: Smart", "Mode: Fast, switching" while CoS waits to restart onto it, or
     *  "Mode: Smart, Deep next" when a pick waits for CoS's next start (the laptop's `next_label`). */
    fun chip(label: String, switching: Boolean, nextLabel: String = ""): String = when {
        label.isBlank() -> "Mode"
        switching -> "Mode: $label, switching"
        nextLabel.isNotBlank() && nextLabel != label -> "Mode: $label, $nextLabel next"
        else -> "Mode: $label"
    }

    /** The mode on CoS's status line (1.9.3, rt-ef5d52d82608; Abhi, Mon Dec 21 2026 9:52 AM MYT: "Can you put the
     *  selector somewhere else or maybe hide it. It's taking up space"): the mode's name and a caret that says it
     *  opens, "" when the laptop names none. */
    fun inline(label: String, switching: Boolean, nextLabel: String = ""): String = when {
        label.isBlank() -> ""
        switching -> "$label, switching"
        nextLabel.isNotBlank() && nextLabel != label -> "$label ▾ ($nextLabel next)"
        else -> "$label ▾"
    }

    /** The New worker Mode field's first row: what runs when he picks nothing. */
    fun inherit(modes: List<Mode>, workstreamMode: String, defaultMode: String, autoWorkstream: Boolean): String {
        val own = modes.firstOrNull { it.name == workstreamMode && it.offered }
        val base = modes.firstOrNull { it.name == defaultMode }?.label ?: "Smart"
        return when {
            own != null -> "Workstream default (${own.label})"
            autoWorkstream -> "Default (usually $base)"
            else -> "Default ($base)"
        }
    }

    /** The modes the New worker field lists after its first row: offered ones only, in the laptop's order. */
    fun pickable(modes: List<Mode>): List<Mode> = modes.filter { it.offered }

    /** Whether "Save as this workstream's default" can show: a workstream is chosen and a mode other than its own. */
    fun canSaveDefault(slug: String, picked: String, workstreamMode: String): Boolean =
        slug.isNotBlank() && picked.isNotBlank() && picked != workstreamMode

    /** The confirm line for a start: "On Fast (Sonnet, medium effort)", or "" when the mode is inherited. */
    fun confirmLine(m: Mode?, saveDefault: Boolean): String {
        if (m == null) return ""
        return "On ${m.label} (${runs(m)})" + if (saveDefault) ", saved as this workstream's default" else ""
    }

    /** What the CoS sheet says under its title. [workersToo] is the laptop's word that one tap can move new workers as
     *  well (rt-c9505ca3b5f0; Abhi, Dec 22 2026: "build a way to easily switch models"); an older laptop moves CoS only. */
    fun sheetNote(workersToo: Boolean): String =
        "Use now restarts CoS onto this same conversation once it is idle. Next start waits until CoS next starts. " +
            if (workersToo) "You can move new workers with it. Workers already open keep their model."
            else "New workers keep their own mode."

    /** Whether a tap on this mode would change nothing, so its row is off. CoS can sit on Smart with Opus 5.5 after
     *  the laptop moved Smart to Opus 5.6, and then the row stays on (code review). [cosModel] is blank from an older
     *  laptop, and [workersMode] is blank when the laptop can't move new workers from here. */
    fun settled(m: Mode, cosMode: String, cosModel: String, workersMode: String): Boolean =
        m.name == cosMode && (cosModel.isBlank() || cosModel == m.model) && (workersMode.isBlank() || workersMode == m.name)

    /** What follows the mode's name on the row CoS is on: "(now)", or the model it still runs when that is another. */
    fun nowTag(m: Mode, cosMode: String, cosModel: String): String = when {
        m.name != cosMode -> ""
        cosModel.isBlank() || cosModel == m.model -> "  (now)"
        else -> "  (now on $cosModel)"
    }

    /** The two ways CoS can take a mode, as the sheet words them. */
    fun cosActions(m: Mode, current: String): List<Pair<String, Boolean>> =
        if (m.name == current) emptyList() else listOf("Use now" to true, "Next start" to false)
}
