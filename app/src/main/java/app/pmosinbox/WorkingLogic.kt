package app.pmosinbox

import org.json.JSONObject

/**
 * What Working on shows of the laptop's worker list (/api/workers). Abhi, Wed Dec 30 2026: "[it] doesn't seem to be that
 * useful as [it's] missing most things". It drew only the running jobs that weren't PM OS's own, so most of the list was one
 * line of text or not there at all. Every job is in one of these groups now, and a long group starts closed with its count.
 * Pure logic, unit-tested.
 */
object WorkingLogic {
    /** How many rows of an opened group show, and how many more a tap adds. */
    const val STEP = 10

    /** `starts` closed: a group he opens when he wants it. */
    data class Group(val name: String, val jobs: List<JSONObject>, val closed: Boolean, val kind: Kind)
    enum class Kind { RUNNING, QUEUED, STOPPED }

    fun groups(sent: JSONObject): List<Group> {
        val (upkeep, his) = rows(sent, "running").partition(::own)
        // The laptop sends its newest finished jobs. One that is done is over. These two stopped before that.
        val stopped = rows(sent, "finished").filter { it.optString("status") in setOf("blocked", "failed") }
        return listOf(Group("Jobs running", his, closed = false, Kind.RUNNING),
            Group("PM OS upkeep running", upkeep, closed = true, Kind.RUNNING),
            Group("Waiting to start", hisFirst(rows(sent, "queue")), closed = true, Kind.QUEUED),
            Group("Stopped before the end", hisFirst(stopped), closed = true, Kind.STOPPED)).filter { it.jobs.isNotEmpty() }
    }

    private fun rows(sent: JSONObject, name: String) = TodayApi.list(sent.optJSONArray(name)).filter { !it.optBoolean("dismissed") }
    private fun own(job: JSONObject) = TodayLogic.upkeep(job.optString("workstream"), job.optString("name"))
    /** The laptop's order, with his own topics before PM OS looking after itself. */
    private fun hisFirst(jobs: List<JSONObject>) = jobs.sortedBy(::own)

    /** What it does, then how it stands. `since` is TodayLogic's "since 11:20 AM", or "". */
    fun under(kind: Kind, job: JSONObject, since: String): String {
        val stands = when (kind) {
            Kind.RUNNING -> if (job.optString("state") == "blocked") "Waiting on an answer from you" else job.optString("state_label").ifBlank { "Running" }
            Kind.QUEUED -> job.optString("why").trim().trimEnd('.').ifBlank { "Waiting" }
            Kind.STOPPED -> job.optString("outcome").trim().trimEnd('.').ifBlank { "Stopped" }
        }
        val at = if (since.isEmpty()) "" else if (kind == Kind.QUEUED) ", in line $since" else ", $since"
        return listOf(job.optString("description").trim(), stands + at).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** The time its line counts from. */
    fun at(kind: Kind, job: JSONObject): String = job.optString(when (kind) { Kind.RUNNING -> "started_at"; Kind.QUEUED -> "queued_at"; Kind.STOPPED -> "finished_at" })
}
