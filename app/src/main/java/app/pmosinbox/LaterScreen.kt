package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/**
 * The Later page (Switchboard 2.0.0, rt-7a982e06ed4a). It took Working on's place (Abhi, Wed Dec 30 2026: "Working on should be
 * replaced by "Later""), so what PM OS has in hand for him is its last group. What isn't due today, waits on someone else or can only be done
 * at home, grouped by the laptop's headings or else by month. It is a second face of TodayTab: the same live list, the same row, and the same sheet, so an
 * item opened here acts exactly as it does on Today.
 */
class LaterScreen(private val host: MainActivity, private val tab: TodayTab) {

    private val list = Ui.vbox(host)
    private val scroller = SteadyScroll(host) { draw() }.apply { isFillViewport = true; addView(list) }
    val view = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(Palette(host).accent); setOnRefreshListener { tab.refresh() } }

    /** Every row on the page from the top down, for an open card's neighbours. */
    private var rows: List<TodayItem> = emptyList()
    fun order(): List<TodayItem> = rows.filter { it.key in live().map { i -> i.key }.toSet() }
    private fun live() = tab.live(TodayLogic.Tier.LATER) + tab.live(TodayLogic.Tier.WORKING)

    fun draw() {
        if (scroller.hold()) return
        val y = scroller.scrollY
        val items = tab.live(TodayLogic.Tier.LATER)
        val going = tab.live(TodayLogic.Tier.WORKING)
        rows = emptyList()
        val tone = TodayLook.tone(TodayLogic.Tier.LATER, TodayLook.dark(host))
        list.removeAllViews()
        for (v in tab.notes()) list.addView(v, TodayLook.wide())
        if (items.isEmpty() && going.isEmpty()) list.addView(when {
            tab.loaded -> tab.middle("🗓️", "Nothing set aside", "What isn't due today waits here until it's time.")
            tab.noListYet.isNotEmpty() -> tab.trouble(tab.noListYet) { tab.refresh() }
            else -> tab.plain("Loading…")
        }, TodayLook.wide())
        for (p in ListGroups.parts(items, { it.heading }, { it.headingClosed }) { ListGroups.months(it, System.currentTimeMillis(), tab.zone) { i -> i.row.dueAt } }) {
            rows = rows + p.rows
            list.addView(tab.part("later", p, p.rows.size, tone) { it, on -> tab.rowView(it, tone, on, tab.laterLine(it), own = tab.setDate.button(it, host.prefs.textPercent / 100f)) }, tab.gap())
        }
        if (going.isNotEmpty()) {
            rows = rows + going
            val now = System.currentTimeMillis()
            list.addView(tab.group(TodayLogic.Tier.WORKING.title, going.size, TodayLook.tone(TodayLogic.Tier.WORKING, TodayLook.dark(host)), going) { i, on ->
                tab.rowView(i, TodayLook.tone(TodayLogic.Tier.WORKING, TodayLook.dark(host)), on,
                    TapNow.of(i.json, android.os.SystemClock.elapsedRealtime())?.line ?: TodayLogic.working(i.left, i.doing, TodayLogic.since(i.askedAt, now, tab.zone, tab.h24)), lines = 3) }, tab.gap())
        }
        list.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 24)))
        scroller.post { scroller.scrollTo(0, y) }
    }
}
