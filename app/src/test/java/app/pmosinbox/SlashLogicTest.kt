package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.5 (rt-e87e75e00c7f): slash commands typed on the phone. */
class SlashLogicTest {
    @Test fun oneLineCommandsOnly() {
        for (t in listOf("/model", "/model opus", "/pm-os:todo add milk", " /context ")) assertTrue(t, SlashLogic.isCommand(t))
        for (t in listOf("model", "/", "/ model", "/usr/bin", "/model\nhello", "see /model", "(phone) /model")) assertFalse(t, SlashLogic.isCommand(t))
    }

    @Test fun theListShowsWhileANameIsTyped() {
        assertEquals("", SlashLogic.query("/"))
        assertEquals("mod", SlashLogic.query("/Mod"))
        assertNull(SlashLogic.query("/model opus"))
        assertNull(SlashLogic.query("hello /"))
        assertNull(SlashLogic.query(""))
    }

    @Test fun namesThatStartWithItComeFirst() {
        val all = listOf("compact" to "Shorten", "model" to "Switch", "pm-os:memory-search" to "Find", "remodel" to "x",
            "usage" to "Plan and model limits").map { SlashLogic.Command(it.first, it.second) }
        assertEquals(listOf("model", "remodel", "usage"), SlashLogic.matches(all, "model").map { it.name })
        assertEquals("pm-os:memory-search", SlashLogic.matches(all, "mem").first().name)
        assertEquals(all, SlashLogic.matches(all, ""))
    }

    @Test fun theLaptopsListIsChecked() {
        val rows = listOf("model" to "Switch", "bad name" to "", "" to "x", "a/b" to "").map { SlashLogic.Command(it.first, it.second) }
        assertEquals(listOf(SlashLogic.Command("model", "Switch")), SlashLogic.valid(rows))
    }
}
