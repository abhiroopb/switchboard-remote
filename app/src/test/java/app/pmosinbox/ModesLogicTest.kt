package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Named modes on the phone (rt-9f6ebaaf85f8). Wrong impls: a greyed mode is pickable, the chip hides a pending
 *  switch, the inherited row names the wrong mode, the save box shows with no workstream, or CoS is offered its own
 *  mode again. */
class ModesLogicTest {
    private fun mode(name: String, model: String, effort: String, offered: Boolean = true, harness: String = "claude",
                     reason: String = "") =
        ModesLogic.Mode(name, name.replaceFirstChar { it.uppercase() }, "For $name work.", harness, model, effort, offered, reason)

    private val modes = listOf(
        mode("smart", "opus", "high"), mode("deep", "fable", "xhigh"), mode("fast", "sonnet", "medium"),
        mode("rush", "haiku", "low"), mode("gpt", "gpt-6.3-astra", "high", false, "codex", "Guards not proven under Codex yet."))

    @Test fun runsAndDetail() {
        assertEquals("Opus, high effort", ModesLogic.runs(modes[0]))
        assertEquals("Fable, extra-high effort", ModesLogic.runs(modes[1]))
        assertEquals("Through Codex", ModesLogic.runs(modes[4]))
        assertEquals("For fast work.", ModesLogic.detail(modes[2]))
        assertEquals("Sonnet, medium effort.", ModesLogic.detail(modes[2].copy(blurb = "")))
        assertEquals("Not yet: Guards not proven under Codex yet.", ModesLogic.detail(modes[4]))
        assertEquals("Not yet: not offered yet.", ModesLogic.detail(modes[4].copy(reason = "")))
    }

    @Test fun chipWords() {
        assertEquals("Mode: Smart", ModesLogic.chip("Smart", false))
        assertEquals("Mode: Fast, switching", ModesLogic.chip("Fast", true))
        assertEquals("Mode", ModesLogic.chip("", false))
        assertEquals("Mode: Smart, Deep next", ModesLogic.chip("Smart", false, "Deep"))
        assertEquals("a switch in progress wins over a next-start note", "Mode: Fast, switching", ModesLogic.chip("Fast", true, "Deep"))
        assertEquals("Mode: Smart", ModesLogic.chip("Smart", false, "Smart"))
    }

    @Test fun theSheetSaysWhoMoves() {
        assertTrue(ModesLogic.sheetNote(true).endsWith("Workers already open keep their model."))
        assertTrue("an older laptop moves CoS only", ModesLogic.sheetNote(false).endsWith("New workers keep their own mode."))
    }

    @Test fun aRowIsOffOnlyWhenATapWouldChangeNothing() {
        val smart = mode("smart", "Opus 5.6", "high")
        assertTrue(ModesLogic.settled(smart, "smart", "Opus 5.6", "smart"))
        assertTrue("an older laptop names no model", ModesLogic.settled(smart, "smart", "", ""))
        assertFalse("CoS still runs the older Opus", ModesLogic.settled(smart, "smart", "Opus 5.5", "smart"))
        assertFalse("new workers are on another mode", ModesLogic.settled(smart, "smart", "Opus 5.6", "fast"))
        assertFalse(ModesLogic.settled(smart, "fast", "Sonnet 5.6", "fast"))
        assertEquals("  (now)", ModesLogic.nowTag(smart, "smart", "Opus 5.6"))
        assertEquals("  (now on Opus 5.5)", ModesLogic.nowTag(smart, "smart", "Opus 5.5"))
        assertEquals("", ModesLogic.nowTag(smart, "fast", "Sonnet 5.6"))
    }

    @Test fun theLaptopsExactModelPrintsAsItIs() {
        val smart = mode("smart", "Opus 5.6", "high")
        assertEquals("Opus 5.6, high effort", ModesLogic.runs(smart))
        assertEquals("On Smart (Opus 5.6, high effort)", ModesLogic.confirmLine(smart, false))
        assertEquals("Mode: Smart · Opus 5.6", ModesLogic.chip("Smart · Opus 5.6", false))
    }

    @Test fun greyedModesAreNeverPickable() {
        assertEquals(listOf("smart", "deep", "fast", "rush"), ModesLogic.pickable(modes).map { it.name })
    }

    @Test fun inheritedRowNamesWhatRuns() {
        assertEquals("Workstream default (Fast)", ModesLogic.inherit(modes, "fast", "smart", false))
        assertEquals("Default (Smart)", ModesLogic.inherit(modes, "", "smart", false))
        assertEquals("a greyed workstream default is not what runs", "Default (Smart)", ModesLogic.inherit(modes, "gpt", "smart", false))
        assertEquals("Default (usually Deep)", ModesLogic.inherit(modes, "", "deep", true))
    }

    @Test fun saveDefaultNeedsAWorkstreamAndAChange() {
        assertTrue(ModesLogic.canSaveDefault("alpha", "deep", "fast"))
        assertFalse(ModesLogic.canSaveDefault("", "deep", ""))
        assertFalse(ModesLogic.canSaveDefault("alpha", "", ""))
        assertFalse(ModesLogic.canSaveDefault("alpha", "fast", "fast"))
    }

    @Test fun confirmAndCosActions() {
        assertEquals("", ModesLogic.confirmLine(null, false))
        assertEquals("On Rush (Haiku, low effort)", ModesLogic.confirmLine(modes[3], false))
        assertEquals("On Deep (Fable, extra-high effort), saved as this workstream's default", ModesLogic.confirmLine(modes[1], true))
        assertEquals(listOf("Use now" to true, "Next start" to false), ModesLogic.cosActions(modes[2], "smart"))
        assertTrue(ModesLogic.cosActions(modes[0], "smart").isEmpty())
    }

    // 1.9.3 (rt-ef5d52d82608): the mode at the end of CoS's status line, no row of its own.
    @Test fun inlineModeWords() {
        assertEquals("Smart ▾", ModesLogic.inline("Smart", false))
        assertEquals("Smart, switching", ModesLogic.inline("Smart", true))
        assertEquals("Smart ▾ (Deep next)", ModesLogic.inline("Smart", false, "Deep"))
        assertEquals("Smart ▾", ModesLogic.inline("Smart", false, "Smart"))
        assertEquals("", ModesLogic.inline("", false))
    }
}
