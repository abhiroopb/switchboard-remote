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
 * The Handled page: everything closed in the last 30 days, a card for each day with what matters on it and the routine folded
 * (HandledDays), and a search over all of it. A row opens in the Today sheet. A laptop that sends no days gets one list, where
 * the one button on a row is the laptop's best fit when a tap alone does it (ActionSheet).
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
    /** The page by day, null while the laptop sends none. */
    private var days: List<HandledDays.Group>? = null
    private var step = HandledDays.STEP
    /** What he opened, by key, with its rows. In memory, until the app starts again. */
    private val opened = HashMap<String, HandledDays.Open<TodayItem>>()
    /** Keys whose rows are on their way, each with its newest request: an answer to an older one, or to none, is dropped. */
    private val fetching = HashMap<String, Int>()
    private var requests = 0
    /** What was in view before a draw, until that draw has settled: a second draw before then has nothing to measure. */
    private var place: List<Pair<String, Int>>? = null
    private var loaded = false
    private var loading = false
    private var problem = ""
    /** He left the page since this list was read, so its buttons wait for the new one (release review). */
    private var old = false
    private var search = ""
    /** The newest thing on this list, by the laptop's clock, kept as his last look once he leaves the page. */
    private var readAt = 0L
    private val store = CardStore.at(host.filesDir)
    /** When the phone kept the list on screen, 0 for one straight from the laptop. */
    private var savedAt = 0L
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
        fetching.clear(); opened.values.removeAll { it.rows.isEmpty() }
    }

    /** The first page again, or as much as he had open. */
    fun reload() = load(0, items.size.coerceIn(PAGE, MOST))

    private fun find(words: String) {
        if (words == search) return
        search = words
        loaded = false
        items = emptyList()
        days = null
        draw()
        load(0, PAGE)
    }

    private fun load(offset: Int, n: Int) {
        val mine = ++asked
        loading = true
        val path = TodayApi.handled(offset, n, search)
        // What he has open is read again with the page, and the page is only swapped when all of it is here.
        val want = if (search.isEmpty() && offset == 0) opened.filterValues { it.rows.isNotEmpty() }.mapValues { it.value.rows.size } else emptyMap()
        val whole = search.isEmpty() && offset == 0
        val first = !loaded && whole
        val ticket = store.ticket()
        Thread {
            // The list from last time at once, while the laptop answers. Its buttons wait for the new one, as after a visit elsewhere.
            if (first) store.get(CardStore.Kind.LIST, "handled", System.currentTimeMillis())?.let { k ->
                val page = try { JSONObject(k.text) } catch (e: org.json.JSONException) { null }
                if (page != null) host.runOnUiThread {
                    if (mine != asked || loaded || host.isDestroyed) return@runOnUiThread
                    items = TodayApi.list(page.optJSONArray("items")).map { TodayItem(it) }.filter { it.key.isNotEmpty() }
                    total = page.optInt("total", items.size)
                    days = HandledDays.groups(page)
                    step = page.optInt("step", HandledDays.STEP).coerceIn(1, HandledDays.MOST)
                    loaded = true
                    old = true
                    savedAt = k.at
                    draw()
                }
            }
            var why = ""
            val again = HashMap<String, HandledDays.Open<TodayItem>>()
            val json: JSONObject? = try { host.api.getJson(path).also { page ->
                if (whole) store.put(CardStore.Kind.LIST, "handled", "", CardRules.kept(page.toString()), System.currentTimeMillis(), ticket)
                val here = HandledDays.groups(page)?.let(HandledDays::keys).orEmpty()
                val by = page.optInt("step", HandledDays.STEP).coerceIn(1, HandledDays.MOST)
                for ((key, had) in want) if (key in here) again[key] = rowsOf(key, 0, HandledDays.again(had, by))
            } }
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
                    if (search.isEmpty() && offset == 0) take(json, want, again)
                    if (offset == 0) {
                        old = false
                        savedAt = 0L
                        if (search.isEmpty()) readAt = got.maxOfOrNull { closedAt(it) } ?: 0L
                    } else if (old) reload()   // a later page says nothing about the rows above it
                    if (whole) tab.keeper.follow(got.take(30), fresh = true)      // so one he opens is whole at once
                    tab.handledRowsLoaded(got + days.orEmpty().flatMap { g -> g.items.map { TodayItem(it) } } + again.values.flatMap { it.rows }, firstPage = offset == 0)
                }
                draw()
            }
        }.start()
        draw()
    }

    /** The rows of one key. Off the main thread. */
    private fun rowsOf(key: String, offset: Int, n: Int): HandledDays.Open<TodayItem> {
        val json = host.api.getJson(TodayApi.handled(offset, n, "", key))
        val rows = TodayApi.list(json.optJSONArray("items")).map { TodayItem(it) }.filter { it.key.isNotEmpty() }
        return HandledDays.Open(rows, json.optInt("total", rows.size))
    }

    /** Every row on the page from the top down, for an open card's neighbours. */
    private val rows = LinkedHashMap<String, TodayItem>()
    fun order(): List<TodayItem> = rows.values.toList()

    private fun id(i: TodayItem) = i.json.optString("id").ifEmpty { i.key }

    /** The page by day is here with all he had open. What he opened or added to meanwhile stays as it is until the next read. */
    private fun take(json: JSONObject, want: Map<String, Int>, again: Map<String, HandledDays.Open<TodayItem>>) {
        val groups = HandledDays.groups(json)
        days = groups
        step = json.optInt("step", HandledDays.STEP).coerceIn(1, HandledDays.MOST)
        val here = groups?.let(HandledDays::keys).orEmpty()
        opened.keys.retainAll(here)
        for ((key, now) in again) if (opened[key]?.rows?.size == want[key]) { if (now.rows.isEmpty()) opened.remove(key) else opened[key] = now }
        // Rows that came in meanwhile can be older than the page, and its Got it counts what they lack: read all of it once more.
        if (opened.any { (key, had) -> had.rows.isNotEmpty() && had !== again[key] }) list.post { if (onScreen && !loading) reload() }
    }

    /** Opens a key, or adds its next rows. `had` is what of it is on the page already. */
    private fun more(key: String, had: List<TodayItem>, all: Int) {
        if (key in fetching) return
        val fresh = key !in opened
        val mine = ++requests
        fetching[key] = mine
        if (fresh) opened[key] = HandledDays.Open(had, all)
        draw()
        if (fresh) toHeading(key, scroll = false)
        val n = step
        Thread {
            val got = try { rowsOf(key, had.size, n) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (fetching[key] != mine || host.isFinishing || host.isDestroyed) return@runOnUiThread
                fetching.remove(key)
                val now = opened[key]
                if (now != null) {   // null: gone from the page
                    if (got != null && got.rows.isEmpty() && now.rows.isEmpty()) { opened.remove(key); reload() }   // it emptied since the page was read
                    else if (got != null) opened[key] = HandledDays.Open(HandledDays.joined(now.rows, got.rows, ::id), got.total)
                    else {
                        if (fresh) opened.remove(key)
                        host.snack(tab.anchor, "Those rows didn't load. Try again.")
                    }
                }
                draw()
                if (fresh && key in opened) toHeading(key, scroll = false)
            }
        }.start()
    }

    /** Closed from the button at its end, he goes back to its heading. */
    private fun close(key: String, up: Boolean) {
        opened.remove(key)
        fetching.remove(key)
        draw()
        toHeading(key, scroll = up)
    }

    /** Every view is new after a draw, so a screen reader is put back on the heading he tapped or closed. */
    private fun toHeading(key: String, scroll: Boolean) = scroller.post {
        list.findViewWithTag<View>(HEAD + key)?.let {
            if (scroll) scroller.scrollTo(0, top(it))
            // A day's heading is its name, beside its button. A fold is one thing to focus.
            (if (it.isFocusable) it else (it as? ViewGroup)?.getChildAt(0) ?: it).sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }
    }

    private fun top(v: View): Int { var y = 0; var p: View? = v; while (p != null && p !== list) { y += p.top; p = p.parent as? View }; return y }

    /** Every row and heading on the page, from the top down. */
    private fun marks(): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) { if (v.tag is String) out.add(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(list)
        return out
    }

    fun draw() {
        if (scroller.hold()) return
        val y = scroller.scrollY
        val seen = place ?: if (y <= 0 || days == null) emptyList() else marks().map { Triple(it.tag as String, top(it), it.height) }.filter { it.second + it.third > y }.map { it.first to it.second - y }
        val dark = TodayLook.dark(host)
        val tone = TodayLook.tone(TodayLogic.Tier.HANDLED, dark)
        box.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f * host.prefs.textPercent / 100f)
        list.removeAllViews()
        rows.clear()
        // What he finished a moment ago is here at once, while the laptop saves it (Abhi, Thu Dec 24 2026).
        val here = (items + days.orEmpty().flatMap { g -> g.items.map { TodayItem(it) } } + opened.values.flatMap { it.rows }).flatMap { it.row.covers }.toSet()
        val now = if (search.isNotEmpty()) emptyList() else tab.justDone().filter { it.key !in here }
        if (now.isNotEmpty()) list.addView(tab.group("Just now", 0, tone, now) { it, on -> justNow(it, tone, on) }, tab.gap())
        val none = items.isEmpty() && days.isNullOrEmpty()
        if (problem.isNotEmpty() && none && loading) list.addView(tab.plain("Loading…"), TodayLook.wide())
        else if (problem.isNotEmpty() && none) list.addView(tab.trouble(problem) { reload() }, TodayLook.wide())
        else if (problem.isNotEmpty()) {
            list.addView(tab.plain("$problem ${CardRules.age(savedAt, System.currentTimeMillis()).let { if (it.isEmpty()) "This list may be old" else it }}."))
            list.addView(more("Try again") { reload() }, morePlace())
        } else if (none && (now.isEmpty() || !loaded)) list.addView(when {
            !loaded -> tab.plain("Loading…")
            search.isNotEmpty() -> tab.middle("🔎", "No match", "Nothing handled in the last 30 days matches \"$search\".")
            else -> tab.middle("🗂️", "Nothing handled yet", "What closes shows here for 30 days, with the reason.")
        }, TodayLook.wide())
        if (problem.isEmpty()) CardRules.age(savedAt, System.currentTimeMillis()).let { if (it.isNotEmpty()) list.addView(tab.plain("$it. Refreshing…")) }
        for (g in days.orEmpty()) list.addView(if (g.day) day(g) else end(g), if (g.day) tab.gap() else side(12))
        // What he asked for and is done since he last looked comes first (Abhi, Thu Dec 24 2026).
        val shown = items.filter { !ActionSheet.hides(it) }
        val looked = host.prefs.handledLooked
        val fresh = if (search.isNotEmpty() || !ListGroups.ownNew(shown.map { it.heading })) emptyList() else shown.filter { TodayLogic.isNew(it.json.optJSONObject("closed")?.optString("why").orEmpty(),
            closedAt(it), looked, System.currentTimeMillis()) }
        if (fresh.isNotEmpty()) list.addView(tab.group("New since you looked", fresh.size, tone, fresh) { it, on -> row(it, tone, on) }, tab.gap())
        val parts = ListGroups.parts(shown - fresh.toSet(), { it.heading }, { it.headingClosed }) {
            ListGroups.days(it, System.currentTimeMillis(), tab.zone) { i -> closedAt(i) } }
        // A search over the page by day: the same rows, all of them open.
        val stacked = shown.any { it.json.has("stack") }
        for (p in parts)
            if (stacked) {
                list.addView(tab.group(p.name, 0, tone, emptyList()) { it, on -> row(it, tone, on) }, TodayLook.wide())
                list.addView(StackedRows.box(host, p.rows.map { stack(it, "") }), side(20))
            }
            else list.addView(tab.part("handled", p, if (p.named) ListGroups.count(p.rows.first().headingCount, p.rows.size) else 0, tone) { it, on -> row(it, tone, on) }, tab.gap())
        if (items.isNotEmpty() && items.size < total)
            list.addView(more(if (loading) "Loading…" else "Show more") { if (!loading) load(items.size, PAGE) }, morePlace())
        list.addView(View(host), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 24)))
        place = seen
        // Off the screen nothing is measured, so what was in view waits for the draw that comes when he is back.
        scroller.post { if (!onScreen) return@post; place = null; scroller.scrollTo(0, if (seen.isEmpty()) y else HandledDays.keep(seen, marks().associate { it.tag as String to top(it) }, y)) }
    }

    // --- the page by day --------------------------------------------------------------------------------------------------------

    private val scale get() = host.prefs.textPercent / 100f
    private fun side(bottom: Int) = TodayLook.wide().apply { marginStart = Ui.dp(host, 16); marginEnd = Ui.dp(host, 16); bottomMargin = Ui.dp(host, bottom) }

    /** `under` is the part it stands in: after Got it the same row can be under Reviewed, and he isn't taken there. */
    private fun stack(item: TodayItem, under: String): View {
        rows[item.key] = item
        // A row the laptop sent no stack for still says what it was and why it closed.
        val r = StackedRows.row(item.json.optJSONObject("stack")) ?: StackedRows.Row("", "done", "", item.source, "", item.title, item.handledLine)
        return StackedRows.view(host, ActionSheet.doing(item.key)?.let { r.copy(did = it) } ?: r, scale) { tab.openItem(item) }.apply { tag = "$ROW$under:${id(item)}" }
    }

    private fun shownOf(rows: List<TodayItem>, under: String) = rows.filter { !ActionSheet.hides(it) }.map { stack(it, under) }

    /** One day: its name, its whole count and its own Got it, then what matters, the rest of that, and the routine folded. */
    private fun day(g: HandledDays.Group): View {
        val skin = TodayLook.skin(TodayLook.dark(host))
        val first = g.items.map { TodayItem(it) }.filter { it.key.isNotEmpty() }
        val mine = opened[g.key]
        val rows = ArrayList(shownOf(mine?.rows ?: first, g.key))
        if (mine != null) rows.add(foot(g.key, g.name, mine))
        else if (g.rows > first.size) rows.add(line(g.key, "", "Show ${g.rows - first.size} more from ${g.name.substringAfter("Today, ")}", null, "", false) { more(g.key, first, g.rows) }.apply { tag = null })
        for (f in g.folds) rows.add(folded(f.key, f.icon, f.name, null, f.said, f.count, inside = true))
        val large = scale * host.resources.configuration.fontScale > 1.3f
        val name = Ui.hbox(host).apply {
            contentDescription = "${g.name}, ${g.count}"
            androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
            isFocusable = true
            minimumHeight = Ui.dp(host, 48)
            addView(Ui.text(host, StackedRows.counted(g.name, g.count, skin.quiet), 17f * scale, skin.ink, bold = true).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; setPadding(0, 0, Ui.dp(host, 10), 0) }, TodayLook.fill())
        }
        val head = (if (large) Ui.vbox(host) else Ui.hbox(host)).apply {
            tag = HEAD + g.key
            setPadding(Ui.dp(host, 4), 0, Ui.dp(host, 4), 0)
            addView(name, if (large) TodayLook.wide() else TodayLook.fill())
            got(g)?.let { addView(it, TodayLook.wrap()) }
        }
        return Ui.vbox(host).apply {
            setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
            addView(head, TodayLook.wide())
            addView(StackedRows.box(host, rows), TodayLook.wide())
        }
    }

    /** Got it for all of one day, as the laptop words it. It goes the way of every other button here, with its Undo. */
    private fun got(g: HandledDays.Group): View? {
        val sent = g.got ?: return null
        val item = TodayItem(JSONObject().put("key", sent.optString("id")).put("version", sent.optString("version")).put("tier", "handled").put("title", g.name))
        val label = sent.optString("label").ifBlank { "Got it" }
        return acts.button(item, TodayLogic.Button(sent.optString("action"), label, ""), TodayLook.side(TodayLook.dark(host)), 15f * scale) {}.apply {
            contentDescription = "$label from ${g.name}"
            words(this)
        }
    }

    /** What is older, what he reviewed and his own: closed until he opens one. */
    private fun end(g: HandledDays.Group): View = folded(g.key, "", g.name, g.count, "", g.rows, inside = false)

    /** A folded row, or a group at the end. It opens in place, under its own heading. */
    private fun folded(key: String, icon: String, name: String, count: Int?, said: String, all: Int, inside: Boolean): View {
        val skin = TodayLook.skin(TodayLook.dark(host))
        val open = opened[key] ?: return line(key, icon, name, count, said, false) { more(key, emptyList(), all) }.apply {
            background = TodayLook.pressable(skin.ink, TodayLook.round(host, if (inside) skin.high else skin.surface, if (inside) 14f else skin.radius)) }
        val says = if (open.rows.isEmpty()) "Loading…" else HandledDays.showing(open.rows.size, open.total)
        return StackedRows.box(host, listOf(line(key, icon, name, count, says, true) { close(key, up = false) }) + shownOf(open.rows, key) +
            (if (open.rows.isEmpty()) emptyList() else listOf(foot(key, name, open))), inside)
    }

    private fun line(key: String, icon: String, name: String, count: Int?, said: String, open: Boolean, tap: () -> Unit) =
        StackedRows.fold(host, icon, name, count, said, scale, open, tap).apply {
            tag = HEAD + key
            if (!open) TodayLook.skin(TodayLook.dark(host)).let { s -> background = TodayLook.pressable(s.ink, TodayLook.round(host, s.high, 14f)) }
        }

    /** At the end of what he opened: its next rows, when there are any, and Close. */
    private fun foot(key: String, name: String, open: HandledDays.Open<TodayItem>): View {
        val tone = TodayLook.side(TodayLook.dark(host)).copy(word = TodayLook.skin(TodayLook.dark(host)).accent)
        val label = HandledDays.more(open.rows.size, open.total, step)
        val buttons = listOfNotNull(if (label.isEmpty()) null else TodayLook.button(host, if (key in fetching) "Loading…" else label, tone, filled = false, sp = 16f * scale) { more(key, open.rows, open.total) },
            TodayLook.button(host, "Close", tone, filled = false, sp = 16f * scale) { close(key, up = true) })
        for (b in buttons) (b as? android.widget.TextView)?.let { it.contentDescription = "${it.text}, $name" }
        return acts.flow(buttons)
    }

    private fun closedAt(i: TodayItem): Long = TodayApi.time(i.json.optJSONObject("closed")?.optString("at").orEmpty())

    /** It opens nothing yet: the laptop hasn't filed it, and its card still has the buttons he just used. */
    private fun justNow(item: TodayItem, tone: TodayLook.Tone, on: android.graphics.drawable.GradientDrawable): View {
        val done = TodayItem(JSONObject(item.json.toString()).put("tier", "handled").put("buttons", org.json.JSONArray()).put("work", JSONObject()))
        return tab.rowView(done, tone, on, if (tab.saving(item)) "Saving…" else "Done just now").apply { setOnClickListener(null); isClickable = false }
    }

    private fun row(item: TodayItem, tone: TodayLook.Tone, on: android.graphics.drawable.GradientDrawable): View {
        rows[item.key] = item
        val main = TodayLogic.handledMain(item.buttons)
        val button = main?.let { b -> acts.button(item, b, TodayLook.side(TodayLook.dark(host)), 15f * host.prefs.textPercent / 100f) { tab.openItem(item) } }
            ?.apply {
                contentDescription = "${main.label}: ${item.title}"
                // Teal words level with the title: a filled button on every row would shout on a page that is only a record.
                words(this)
            }
        return tab.rowView(item, tone, on, ActionSheet.doing(item.key) ?: item.handledLine, button)
    }

    /** A button drawn as colored words alone. */
    private fun words(v: View) = (v as? android.widget.TextView)?.apply {
        setTextColor(TodayLook.skin(TodayLook.dark(host)).accent)
        gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
        setPadding(0, 0, Ui.dp(host, 12), 0)
        background = null
        TodayLook.ripple(this)
    }

    private fun more(label: String, go: () -> Unit) =
        TodayLook.button(host, label, TodayLook.dark(host).let { TodayLook.side(it).copy(body = TodayLook.skin(it).higher) }, filled = false, sp = 16f * host.prefs.textPercent / 100f) { go() }

    private fun morePlace() = TodayLook.wide().apply { marginStart = Ui.dp(host, 16); marginEnd = Ui.dp(host, 16); bottomMargin = Ui.dp(host, 12) }

    private companion object {
        const val PAGE = 50
        const val MOST = 100   // the most the laptop gives in one answer
        const val HEAD = "head:"
        const val ROW = "row:"
    }
}
