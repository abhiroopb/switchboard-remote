package app.pmosinbox

import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject

/**
 * The Handled page (Switchboard 2.0.0, rt-7a982e06ed4a): everything closed in the last 30 days, newest first by day, each
 * with what was done or why it closed, and a search over all of it. A row opens in the Today sheet. The one button on a
 * row is the laptop's best fit when a tap alone does it (ActionSheet), else the row only opens.
 *
 * It asks GET /api/today/handled when it comes on screen, after an action, and when the Today list changes under it.
 */
class HandledScreen(private val host: MainActivity, private val tab: TodayTab) {

    private val list = Ui.vbox(host)
    private val scroller = SteadyScroll(host) { draw() }.apply { isFillViewport = true; addView(list) }
    private val swipe = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(Palette(host).accent); setOnRefreshListener { tab.refresh() } }
    private val box = EditText(host).apply {
        hint = "Search handled"
        contentDescription = "Search handled"
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        isSingleLine = true
        minHeight = Ui.touch(host)
        val pal = Palette(host)
        setTextColor(pal.ink)
        setHintTextColor(pal.muted)
        background = TodayLook.field(host)
        setPadding(Ui.dp(host, 14), 0, Ui.dp(host, 14), 0)
        setCompoundDrawablesRelative(androidx.core.content.ContextCompat.getDrawable(host, R.drawable.ic_search)?.mutate()?.apply {
            setTint(pal.muted); val d = Ui.dp(host, 22); setBounds(0, 0, d, d) }, null, null, null)
        compoundDrawablePadding = Ui.dp(host, 10)
        filters = arrayOf(android.text.InputFilter.LengthFilter(100))   // what the laptop reads
    }
    val view = Ui.vbox(host).apply {
        addView(box, TodayLook.wide().apply { marginStart = Ui.dp(host, 16); marginEnd = Ui.dp(host, 16); bottomMargin = Ui.dp(host, 8) })
        addView(swipe, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private var items: List<TodayItem> = emptyList()
    private var total = 0
    private var loaded = false
    private var loading = false
    private var problem = ""
    /** He left the page since this list was read, so its buttons wait for the new one (release review). */
    private var old = false
    private var search = ""
    /** The newest thing on this list, by the laptop's clock, kept as his last look once he leaves the page. */
    private var readAt = 0L
    /** Only what he had in front of him counts as looked at: a reload behind another page doesn't (code review). */
    private var onScreen = false
    /** Only the newest request may fill the list: an older answer (another search, a page asked twice) is dropped. */
    private var asked = 0
    private val searchSoon = Runnable { find(box.text.toString().trim()) }

    private val acts = ActionSheet(host, host.api, object : ActionSheet.Where {
        override val page get() = "handled"
        override val anchor: View get() = tab.anchor
        override val stale get() = old && problem.isEmpty() && !host.outbox.unreachable()   // out of reach: held, as on Today
        override fun changed() = draw()
        override fun ask() { if (onScreen) reload(); tab.ask() }
        override fun left(i: TodayItem) = draw()
        override fun back(i: TodayItem, line: String) = draw()
    })

    init {
        box.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { box.removeCallbacks(searchSoon); box.postDelayed(searchSoon, 400) }
        })
        box.setOnEditorActionListener { _, _, _ -> box.removeCallbacks(searchSoon); searchSoon.run(); false }
    }

    fun shown() { onScreen = true; reload() }

    fun hidden() {
        if (onScreen && loaded && !old && readAt > 0) host.prefs.handledLooked = readAt
        onScreen = false
        old = loaded; problem = ""; box.removeCallbacks(searchSoon); asked++; loading = false; swipe.isRefreshing = false
    }

    /** The first page again, or as much as he had open. */
    fun reload() = load(0, items.size.coerceIn(PAGE, MOST))

    private fun find(words: String) {
        if (words == search) return
        search = words
        loaded = false
        items = emptyList()
        draw()
        load(0, PAGE)
    }

    private fun load(offset: Int, n: Int) {
        val mine = ++asked
        loading = true
        val path = TodayApi.handled(offset, n, search)
        Thread {
            var why = ""
            val json: JSONObject? = try { host.api.getJson(path) }
                catch (e: Api.Unpaired) { why = "Not paired. Open Settings and pick Pair again."; null }
                catch (e: Api.Failed) { why = e.body?.optString("message").orEmpty().ifBlank { "The laptop couldn't list these (HTTP ${e.code})." }; null }
                catch (e: Exception) { why = "The laptop is out of reach."; null }
            host.runOnUiThread {
                if (mine != asked || host.isFinishing || host.isDestroyed) return@runOnUiThread
                loading = false
                swipe.isRefreshing = false
                problem = why
                if (json != null) {
                    val got = TodayApi.list(json.optJSONArray("items")).map { TodayItem(it) }.filter { it.key.isNotEmpty() }
                    // Something closed between two pages moves the rest down by one, so the same item can come twice.
                    items = if (offset == 0) got else (items + got).distinctBy { it.json.optString("id").ifEmpty { it.key } }
                    total = json.optInt("total", items.size)
                    loaded = true
                    if (offset == 0) {
                        old = false
                        if (search.isEmpty()) readAt = got.maxOfOrNull { closedAt(it) } ?: 0L
                    } else if (old) reload()   // a later page says nothing about the rows above it
                    tab.handledRowsLoaded(got, firstPage = offset == 0)
                }
                draw()
            }
        }.start()
        draw()
    }

    fun draw() {
        if (scroller.hold()) return
        val y = scroller.scrollY
        val dark = TodayLook.dark(host)
        val tone = TodayLook.tone(TodayLogic.Tier.HANDLED, dark)
        box.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f * host.prefs.textPercent / 100f)
        list.removeAllViews()
        // What he finished a moment ago is here at once, while the laptop saves it (Abhi, Thu Dec 24 2026).
        val here = items.flatMap { it.row.covers }.toSet()
        val now = if (search.isNotEmpty()) emptyList() else tab.justDone().filter { it.key !in here }
        if (now.isNotEmpty()) list.addView(tab.group("Just now", 0, tone, now) { it, on -> justNow(it, tone, on) }, tab.gap())
        if (problem.isNotEmpty() && items.isEmpty() && loading) list.addView(tab.plain("Loading…"), TodayLook.wide())
        else if (problem.isNotEmpty() && items.isEmpty()) list.addView(tab.trouble(problem) { reload() }, TodayLook.wide())
        else if (problem.isNotEmpty()) {
            list.addView(tab.plain("$problem This list may be old."))
            list.addView(more("Try again") { reload() }, morePlace())
        } else if (items.isEmpty() && (now.isEmpty() || !loaded)) list.addView(when {
            !loaded -> tab.plain("Loading…")
            search.isNotEmpty() -> tab.middle("🔎", "No match", "Nothing handled in the last 30 days matches \"$search\".")
            else -> tab.middle("🗂️", "Nothing handled yet", "What closes shows here for 30 days, with the reason.")
        }, TodayLook.wide())
        // What he asked for and is done since he last looked comes first (Abhi, Thu Dec 24 2026).
        val shown = items.filter { !ActionSheet.hides(it) }
        val looked = host.prefs.handledLooked
        val fresh = if (search.isNotEmpty() || !ListGroups.ownNew(shown.map { it.heading })) emptyList() else shown.filter { TodayLogic.isNew(it.json.optJSONObject("closed")?.optString("why").orEmpty(),
            closedAt(it), looked, System.currentTimeMillis()) }
        if (fresh.isNotEmpty()) list.addView(tab.group("New since you looked", fresh.size, tone, fresh) { it, on -> row(it, tone, on) }, tab.gap())
        for (p in ListGroups.parts(shown - fresh.toSet(), { it.heading }, { it.headingClosed }) {
                ListGroups.days(it, System.currentTimeMillis(), tab.zone) { i -> closedAt(i) } })
            list.addView(tab.part("handled", p, if (p.named) ListGroups.count(p.rows.first().headingCount, p.rows.size) else 0, tone) { it, on -> row(it, tone, on) }, tab.gap())
        if (items.isNotEmpty() && items.size < total)
            list.addView(more(if (loading) "Loading…" else "Show more") { if (!loading) load(items.size, PAGE) }, morePlace())
        list.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 24)))
        scroller.post { scroller.scrollTo(0, y) }
    }

    private fun closedAt(i: TodayItem): Long = TodayApi.time(i.json.optJSONObject("closed")?.optString("at").orEmpty())

    /** It opens nothing yet: the laptop hasn't filed it, and its card still has the buttons he just used. */
    private fun justNow(item: TodayItem, tone: TodayLook.Tone, on: android.graphics.drawable.GradientDrawable): View {
        val done = TodayItem(JSONObject(item.json.toString()).put("tier", "handled").put("buttons", org.json.JSONArray()).put("work", JSONObject()))
        return tab.rowView(done, tone, on, if (tab.saving(item)) "Saving…" else "Done just now").apply { setOnClickListener(null); isClickable = false }
    }

    private fun row(item: TodayItem, tone: TodayLook.Tone, on: android.graphics.drawable.GradientDrawable): View {
        val main = TodayLogic.handledMain(item.buttons)
        val button = main?.let { b -> acts.button(item, b, TodayLook.side(TodayLook.dark(host)), 15f * host.prefs.textPercent / 100f) { tab.openItem(item) } }
            ?.apply {
                contentDescription = "${main.label}: ${item.title}"
                // Teal words level with the title: a filled button on every row would shout on a page that is only a record.
                (this as? android.widget.TextView)?.apply {
                    setTextColor(TodayLook.skin(TodayLook.dark(host)).accent)
                    gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                    setPadding(0, 0, Ui.dp(host, 12), 0)
                    background = null
                    TodayLook.ripple(this)
                }
            }
        return tab.rowView(item, tone, on, ActionSheet.doing(item.key) ?: item.handledLine, button)
    }

    private fun more(label: String, go: () -> Unit) =
        TodayLook.button(host, label, TodayLook.dark(host).let { TodayLook.side(it).copy(body = TodayLook.skin(it).higher) }, filled = false, sp = 16f * host.prefs.textPercent / 100f) { go() }

    private fun morePlace() = TodayLook.wide().apply { marginStart = Ui.dp(host, 16); marginEnd = Ui.dp(host, 16); bottomMargin = Ui.dp(host, 12) }

    private companion object {
        const val PAGE = 50
        const val MOST = 100   // the most the laptop gives in one answer
    }
}
