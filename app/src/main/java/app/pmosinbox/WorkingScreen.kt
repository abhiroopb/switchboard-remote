package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Working on, the second place in the bar (Switchboard 2.0.0, rt-cf19fb9d5169). Abhi, Thu Dec 24 2026: "Why is working on it
 * in the middle here? Can you add a tab (in more) for what's being worked on", then "Put working on in place of later".
 * First what he answered or asked for on an item, from the same live list as Today, then the bigger jobs running for him
 * (/api/workers, by plain name). Nothing here buzzes or counts in the badge. An item that finishes goes to Handled, and one
 * that stops goes back to To do and says why: the laptop moves both (item_work.py). Workers stays the technical view.
 */
class WorkingScreen(private val host: MainActivity, private val tab: TodayTab) {

    private val list = Ui.vbox(host)
    private val scroller = ScrollView(host).apply { isFillViewport = true; addView(list) }
    val view = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(Palette(host).accent); setOnRefreshListener { tab.refresh() } }

    /** The jobs running now, in memory only and only for the laptop they came from. Null until the first answer. */
    private var jobs: List<JSONObject>? = null
    private var from: String? = null
    private var problem = false
    private var asked = 0
    private val again = Runnable { ask() }

    private var holds = false

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = guard()
            override fun onViewDetachedFromWindow(v: View) = host.secureMail(this@WorkingScreen, false)
        })
    }

    fun shown() = ask()
    fun hidden() { asked++; view.removeCallbacks(again) }
    /** Out of screenshots while a line here may hold a code, as on the cards themselves. Going to the background keeps it. */
    private fun guard() = host.secureMail(this, view.isAttachedToWindow && holds && Api.preview == null)

    fun ask() {
        val mine = ++asked
        view.removeCallbacks(again)
        val base = host.prefs.base
        if (from != base) { val other = from != null; jobs = null; from = base; if (other) draw() }
        Thread {
            val got = try { host.api.getJson("/api/workers", timeoutS = 30) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (mine != asked || host.isFinishing || host.isDestroyed) return@runOnUiThread
                val running = got?.optJSONArray("running")   // missing while the laptop hasn't made its list, so it isn't "none" (code review)
                problem = running == null
                if (running != null) jobs = TodayApi.list(running).filter { !it.optBoolean("dismissed") }
                draw()
                view.postDelayed(again, EVERY)
            }
        }.start()
    }

    fun draw() {
        val y = scroller.scrollY
        val tone = TodayLook.tone(TodayLogic.Tier.WORKING, TodayLook.dark(host))
        val now = System.currentTimeMillis()
        val items = tab.live(TodayLogic.Tier.WORKING)
        val (upkeep, mine) = jobs.orEmpty().partition { TodayLogic.upkeep(it.optString("workstream"), it.optString("name")) }
        holds = SecretLook.says((items.flatMap { it.left + it.doing + it.title } + mine.flatMap { listOf(it.optString("name"), it.optString("description")) }).joinToString("\n"))
        guard()
        list.removeAllViews()
        list.alpha = if (tab.onlySaved) 0.6f else 1f
        for (v in tab.notes()) list.addView(v, TodayLook.wide())
        if (items.isNotEmpty()) list.addView(tab.group("What you answered", items.size, tone, items) { i, on ->
            tab.rowView(i, tone, on, TodayLogic.working(i.left, i.doing, TodayLogic.since(i.askedAt, now, tab.zone, tab.h24)), lines = 3) }, tab.gap())
        else if (!tab.loaded) list.addView(if (tab.noListYet.isNotEmpty()) tab.trouble(tab.noListYet) { tab.refresh() } else tab.plain("Loading…"), TodayLook.wide())
        else if (jobs != null && mine.isEmpty())
            list.addView(tab.middle("⏳", "Nothing in hand", "What you answer or ask for shows here until it's done."), TodayLook.wide())
        if (mine.isNotEmpty()) {
            val rows = mine.map { it to asItem(it) }
            list.addView(tab.group("Bigger jobs", rows.size, tone, rows.map { it.second }) { i, on ->
                val job = rows.first { it.second === i }.first
                val waits = if (job.optString("state") == "blocked") "Waiting on an answer from you" else "Running"
                val since = TodayLogic.since(TodayApi.time(job.optString("started_at")), now, tab.zone, tab.h24)
                val under = listOf(job.optString("description").trim(), if (since.isEmpty()) waits else "$waits, $since").filter { it.isNotEmpty() }.joinToString("\n")
                tab.rowView(i, tone, on, under, lines = 3).apply { contentDescription = "${i.title}. $under"; setOnClickListener { host.openJob(job, view) } }
            }, tab.gap())
        }
        if (jobs == null) list.addView(tab.plain(if (problem) "The laptop couldn't list the bigger jobs. Pull down to try again." else "Loading the bigger jobs…"), TodayLook.wide())
        else if (problem) list.addView(tab.plain("The laptop is out of reach, so the bigger jobs may have moved on."), TodayLook.wide())
        if (upkeep.isNotEmpty()) list.addView(tab.plain("PM OS upkeep jobs running: ${upkeep.size}. They are in More, Workers."), TodayLook.wide())
        list.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 24)))
        scroller.post { scroller.scrollTo(0, y) }
    }

    /** A job drawn with the same row as an item. It opens its own sheet, never the item's. */
    private fun asItem(job: JSONObject) = TodayItem(JSONObject().put("key", "job:" + job.optString("id")).put("tier", "working")
        .put("title", job.optString("name")).put("emoji", job.optString("emoji").ifBlank { "🛠️" }).put("needs_you", false)
        .put("work", JSONObject().put("state", "working").put("left", JSONArray())))

    private companion object { const val EVERY = 60_000L }
}
