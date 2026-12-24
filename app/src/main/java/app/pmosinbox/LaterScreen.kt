package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/**
 * The Later page (Switchboard 2.0.0, rt-7a982e06ed4a): what isn't due today, waits on someone else or can only be done
 * at home, grouped by the laptop's headings or else by month. It is a second face of TodayTab: the same live list, the same row, and the same sheet, so an
 * item opened here acts exactly as it does on Today.
 */
class LaterScreen(private val host: MainActivity, private val tab: TodayTab) {

    private val list = Ui.vbox(host)
    private val scroller = ScrollView(host).apply { isFillViewport = true; addView(list) }
    val view = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(Palette(host).accent); setOnRefreshListener { tab.refresh() } }

    fun draw() {
        val y = scroller.scrollY
        val items = tab.live(TodayLogic.Tier.LATER)
        val tone = TodayLook.tone(TodayLogic.Tier.LATER, TodayLook.dark(host))
        list.removeAllViews()
        list.alpha = if (tab.onlySaved) 0.6f else 1f
        for (v in tab.notes()) list.addView(v, TodayLook.wide())
        if (items.isEmpty()) list.addView(when {
            tab.loaded -> tab.middle("🗓️", "Nothing set aside", "What isn't due today waits here until it's time.")
            tab.noListYet.isNotEmpty() -> tab.trouble(tab.noListYet) { tab.refresh() }
            else -> tab.plain("Loading…")
        }, TodayLook.wide())
        for (p in ListGroups.parts(items, { it.heading }, { it.headingClosed }) { ListGroups.months(it, System.currentTimeMillis(), tab.zone) { i -> i.row.dueAt } })
            list.addView(tab.part("later", p, p.rows.size, tone) { it, on -> tab.rowView(it, tone, on, act = tab.setDate.button(it, host.prefs.textPercent / 100f)) }, tab.gap())
        list.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 24)))
        scroller.post { scroller.scrollTo(0, y) }
    }
}
