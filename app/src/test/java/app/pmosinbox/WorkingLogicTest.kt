package app.pmosinbox

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every job on the laptop's list is somewhere on Working on. Every name is invented. */
class WorkingLogicTest {
    private fun job(id: String, name: String = "Garden Watering", vararg more: Pair<String, Any>) =
        JSONObject().put("id", id).put("name", name).apply { for ((k, v) in more) put(k, v) }
    private fun sent(vararg lists: Pair<String, List<JSONObject>>) = JSONObject().apply { for ((k, v) in lists) put(k, JSONArray(v)) }
    private fun ids(g: WorkingLogic.Group) = g.jobs.map { it.optString("id") }

    @Test fun everyJobIsOnThePageOnce() {
        val groups = WorkingLogic.groups(sent(
            "running" to listOf(job("r1"), job("r2", "PM OS Maintenance"), job("r3", "PM OS Maintenance")),
            "queue" to listOf(job("q1", "PM OS Maintenance"), job("q2"), job("q3", "Bike Repair")),
            "finished" to listOf(job("f1", more = arrayOf("status" to "done")), job("f2", more = arrayOf("status" to "blocked")), job("f3", more = arrayOf("status" to "failed")))))
        assertEquals(listOf("Jobs running", "PM OS upkeep running", "Waiting to start", "Stopped before the end"), groups.map { it.name })
        assertEquals(listOf(listOf("r1"), listOf("r2", "r3"), listOf("q2", "q3", "q1"), listOf("f2", "f3")), groups.map(::ids))
        assertFalse("his own running jobs show at once", groups[0].closed)
        assertTrue("the long ones open with a tap", groups.drop(1).all { it.closed })
    }

    @Test fun whatHeHidIsGoneAndAnEmptyGroupIsNotDrawn() {
        assertEquals(emptyList<WorkingLogic.Group>(), WorkingLogic.groups(JSONObject()))
        val groups = WorkingLogic.groups(sent("running" to listOf(job("r1", more = arrayOf("dismissed" to true))), "queue" to listOf(job("q1"))))
        assertEquals(listOf("Waiting to start"), groups.map { it.name })
    }

    @Test fun aLineSaysHowTheJobReallyStands() {
        fun run(state: String, label: String) = WorkingLogic.under(WorkingLogic.Kind.RUNNING, job("r", more = arrayOf("description" to "Plan the beds", "state" to state, "state_label" to label)), "since 11:20 AM")
        assertEquals("Plan the beds\nRunning, since 11:20 AM", run("working", "Running"))
        assertEquals("one that is held never says it runs", "Plan the beds\nHeld, since 11:20 AM", run("held", "Held"))
        assertEquals("Plan the beds\nWaiting on an answer from you, since 11:20 AM", run("blocked", "Waiting on you"))
        assertEquals("Waiting for a free slot, in line since yesterday, 4 PM", WorkingLogic.under(WorkingLogic.Kind.QUEUED, job("q", more = arrayOf("why" to "Waiting for a free slot.")), "since yesterday, 4 PM"))
        assertEquals("Stopped", WorkingLogic.under(WorkingLogic.Kind.STOPPED, job("f"), ""))
    }
}
