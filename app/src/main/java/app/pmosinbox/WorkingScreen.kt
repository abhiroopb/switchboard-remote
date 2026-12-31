package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Working on, first in More (Abhi, Wed Dec 30 2026: "replace it with the later tab"). First what he answered or asked for on an
 * item, from the same live list as Today, then every job on the laptop's worker list by where it stands (WorkingLogic). Nothing
 * here buzzes or counts in the badge. An item that finishes goes to Handled, and one that stops goes back to To do and says
 * why: the laptop moves both (item_work.py). Workers stays the technical view.
 */
class WorkingScreen(private val host: MainActivity, private val tab: TodayTab) {

    private val list = Ui.vbox(host)
    private val scroller = SteadyScroll(host) { draw() }.apply { isFillViewport = true; addView(list) }
    val view = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(Palette(host).accent); setOnRefreshListener { tab.refresh() } }

    /** The jobs running now, in memory only and only for the laptop they came from. Null until the first answer. */
    private var jobs: List<WorkingLogic.Group>? = null
    /** How many rows of a long group he has asked for, by its name. */
    private val shown = HashMap<String, Int>()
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
    private fun guard() = host.secureMail(this, view.isAttachedToWindow && holds && Api.guards)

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
                if (running != null) jobs = WorkingLogic.groups(got)
                draw()
                view.postDelayed(again, EVERY)
            }
        }.start()
    }

    fun draw() {
        if (scroller.hold()) return
        val y = scroller.scrollY
        val tone = TodayLook.tone(TodayLogic.Tier.WORKING, TodayLook.dark(host))
        val now = System.currentTimeMillis()
        val items = tab.live(TodayLogic.Tier.WORKING)
        val groups = jobs.orEmpty()
        holds = SecretLook.says((items.flatMap { it.left + it.doing + it.title } + groups.flatMap { g -> g.jobs.flatMap { j -> WORDS.map { j.optString(it) } } }).joinToString("\n"))
        guard()
        list.removeAllViews()
        for (v in tab.notes()) list.addView(v, TodayLook.wide())
        if (items.isNotEmpty()) list.addView(tab.group("What you answered", items.size, tone, items) { i, on ->
            tab.rowView(i, tone, on, TodayLogic.working(i.left, i.doing, TodayLogic.since(i.askedAt, now, tab.zone, tab.h24)), lines = 3) }, tab.gap())
        else if (!tab.loaded) list.addView(if (tab.noListYet.isNotEmpty()) tab.trouble(tab.noListYet) { tab.refresh() } else tab.plain("Loading…"), TodayLook.wide())
        else if (jobs != null && groups.isEmpty())
            list.addView(tab.middle("⏳", "Nothing in hand", "What you answer or ask for shows here until it's done."), TodayLook.wide())
        for (g in groups) {
            val rows = g.jobs.take(maxOf(WorkingLogic.STEP, shown[g.name] ?: 0)).map { it to asItem(it) }
            val part = ListGroups.Part(g.name, rows.map { it.second }, named = true, collapsed = g.closed)
            val more = if (tab.isOpen("working", part)) HandledDays.more(rows.size, g.jobs.size, WorkingLogic.STEP) else ""
            list.addView(tab.part("working", part, g.jobs.size, tone, ::draw) { i, on ->
                val job = rows.first { it.second === i }.first
                val under = WorkingLogic.under(g.kind, job, TodayLogic.since(TodayApi.time(WorkingLogic.at(g.kind, job)), now, tab.zone, tab.h24))
                tab.rowView(i, tone, on, under, lines = 3).apply {
                    contentDescription = "${i.title}. $under"
                    setOnClickListener { if (g.kind == WorkingLogic.Kind.QUEUED) host.openQueued(job) else host.openJob(job, view) }
                }
            }, if (more.isEmpty()) tab.gap() else TodayLook.wide().apply { bottomMargin = Ui.dp(host, 8) })
            if (more.isNotEmpty()) list.addView(TodayLook.button(host, more, TodayLook.side(TodayLook.dark(host)), filled = false, sp = 16f * host.prefs.textPercent / 100f) {
                shown[g.name] = rows.size + WorkingLogic.STEP; draw() }.apply { contentDescription = "$more, ${g.name}" },
                tab.gap().apply { marginStart = Ui.dp(host, 16); marginEnd = Ui.dp(host, 16) })
        }
        if (jobs == null) list.addView(tab.plain(if (problem) "The laptop couldn't list the jobs. Pull down to try again." else "Loading the jobs…"), TodayLook.wide())
        else if (problem) list.addView(tab.plain("The laptop is out of reach, so these jobs may have moved on."), TodayLook.wide())
        list.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 24)))
        scroller.post { scroller.scrollTo(0, y) }
    }

    /** A job drawn with the same row as an item. It opens its own sheet, never the item's. */
    private fun asItem(job: JSONObject) = TodayItem(JSONObject().put("key", "job:" + job.optString("id")).put("tier", "working")
        .put("title", job.optString("name")).put("emoji", job.optString("emoji").ifBlank { "🛠️" }).put("needs_you", false)
        .put("work", JSONObject().put("state", "working").put("left", JSONArray())))

    private companion object {
        const val EVERY = 60_000L
        /** What a job's row can show. */
        val WORDS = listOf("name", "description", "why", "outcome", "state_label")
    }
}
