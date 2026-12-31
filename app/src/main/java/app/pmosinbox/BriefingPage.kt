package app.pmosinbox

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.json.JSONObject

/**
 * The briefing's own page (build 40): six tiles, then the six categories in his order, Highlights and the calendar open, and a bar at the
 * bottom that goes to each. It sits over Today and under an open card, so an item of his list opens the same card as on Today. Left
 * drops and right saves for later, with an Undo. What it shows stays in memory only.
 */
class BriefingPage(private val host: MainActivity, private val tab: TodayTab) {
    private val dark get() = TodayLook.dark(host)
    private val skin get() = TodayLook.skin(dark)
    private val scale get() = host.prefs.textPercent / 100f
    private fun dp(v: Int) = Ui.dp(host, v)

    private val body = Ui.vbox(host)
    private val scroll = SteadyScroll(host) { draw() }.apply { isFillViewport = true; addView(Ui.column(body, 720)) }
    private val bar = Ui.hbox(host)
    val view = Ui.vbox(host).apply {
        visibility = View.GONE
        isClickable = true   // a tap never reaches the page behind it
        setBackgroundColor(skin.bg)
        addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bar, TodayLook.wide())
        ViewCompat.setAccessibilityPaneTitle(this, "Briefing")
    }

    var open = false
        private set
    private var key = ""
    private var page: BriefingLogic.Page? = null
    private var opened: Set<String>? = null
    private val groups = HashSet<String>()
    /** Swiped or answered away here, each with the time from which the laptop's own page has the last word on it. */
    private val away = HashMap<String, Long>()
    private val gone: Set<String> get() = away.keys
    /** "Run it now", by card and version: the same id until the laptop has said yes or no, so a second tap never starts it twice. */
    private val runs = HashMap<String, String>()
    private val running = HashSet<String>()
    private fun now() = android.os.SystemClock.uptimeMillis()
    private var asked = 0
    private val heads = ArrayList<Pair<String, View>>()
    private val barItems = ArrayList<View>()
    private var marked = -1

    init { scroll.setOnScrollChangeListener { _, _, _, _, _ -> mark() } }

    // --- opening and closing ----------------------------------------------------------------------------------------------

    /** `none` runs when the laptop has no such page: an older laptop, or one that couldn't be built. */
    fun show(k: String, none: () -> Unit) {
        if (!open) { open = true; view.visibility = View.VISIBLE; host.pageUp(true); tab.pageMoved() }
        if (k != key || page == null) { key = k; page = null; opened = null; groups.clear(); away.clear(); drawEmpty(null); scroll.scrollTo(0, 0) }
        ask(none)
    }

    fun close() {
        if (!open) return
        open = false
        asked++
        page = null; opened = null; key = ""
        body.removeAllViews(); bar.removeAllViews(); heads.clear(); barItems.clear()
        view.visibility = View.GONE
        host.pageUp(false)
        tab.pageMoved()
        tab.ask()   // its line leaves Today once he has opened it
    }
    fun back(): Boolean { if (!open) return false; close(); return true }

    private fun ask(none: () -> Unit = {}) {
        val n = ++asked
        val path = BriefingLogic.path(key)
        Thread {
            var code = 200
            val got = try { host.api.getJson(path, timeoutS = 30) } catch (e: Api.Unpaired) { code = 401; null } catch (e: Api.Failed) { code = e.code; null } catch (e: Exception) { code = 0; null }
            host.runOnUiThread {
                if (n != asked || !open || host.isDestroyed) return@runOnUiThread
                val p = got?.let(BriefingLogic::page)
                when {
                    code == 401 -> close()
                    p != null -> {
                        page = p; opened = BriefingLogic.open(p, opened)
                        val t = now()
                        away.values.removeAll { it <= t }
                        tab.pageShown(p.key)
                        draw()
                    }
                    code in setOf(404, 409) || got != null -> if (page == null) { close(); none() }
                    page == null -> drawEmpty("The laptop didn't answer.")
                    else -> host.snack(view, "The laptop didn't answer. This is the page from before.")
                }
            }
        }.start()
    }

    fun redraw() { view.setBackgroundColor(skin.bg); if (open && page != null) draw() }

    // --- drawing ------------------------------------------------------------------------------------------------------------

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false, lines: Int = 0): TextView =
        (if (lines > 0) Ui.text(host, s, sp * scale, color, bold = bold, maxLines = lines) else Ui.text(host, s, sp * scale, color, bold = bold))

    private fun tone(k: String): TodayLook.Tone = when (k) {
        "high" -> TodayLook.tone(TodayLogic.Tier.TODO, dark)
        "calendar" -> TodayLook.tone(TodayLogic.Tier.LATER, dark)
        "done" -> TodayLook.tone(TodayLogic.Tier.WORKING, dark)
        "handled" -> TodayLook.tone(TodayLogic.Tier.READ, dark)
        "queued" -> TodayLook.brief(dark)
        else -> TodayLook.tone(TodayLogic.Tier.HANDLED, dark)
    }
    private fun icon(k: String): Int = when (k) {
        "high" -> R.drawable.ic_star
        "calendar" -> R.drawable.ic_calendar
        "done" -> R.drawable.ic_check
        "handled" -> R.drawable.ic_inbox
        "queued" -> R.drawable.ic_schedule
        else -> R.drawable.ic_more
    }
    private fun pic(res: Int, color: Int, size: Int = 24): ImageView = ImageView(host).apply {
        setImageResource(res); imageTintList = Ui.tint(color); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun top(p: BriefingLogic.Page?): View = Ui.hbox(host).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), dp(12), 0)
        addView(Ui.iconButton(host, R.drawable.ic_back, "Back to Today") { close() })
        addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
        if (p != null) addView(Ui.button(host, "Earlier", "text", R.drawable.ic_schedule) { earlier() })
    }

    private fun drawEmpty(problem: String?) {
        body.removeAllViews(); bar.removeAllViews(); heads.clear(); barItems.clear()
        body.addView(top(null))
        body.addView(if (problem == null) text("Opening the briefing…", 16f, skin.quiet).apply { setPadding(dp(20), dp(24), dp(20), 0) }
            else TodayLook.trouble(host, scale, "No briefing yet", "$problem Today's list is still behind this page.") { drawEmpty(null); ask() })
    }

    private fun draw() {
        val p = page ?: return
        if (!open || scroll.hold()) return      // never under his finger: a second swipe would end halfway
        val y = scroll.scrollY
        body.removeAllViews(); heads.clear()
        body.addView(top(p))
        body.addView(text(if (p.late && p.made.isNotEmpty()) "${p.day} · made ${made(p.made)}" else p.day, 14f, skin.quiet).apply { setPadding(dp(16), dp(4), dp(16), 0) })
        body.addView(text(p.title, 30f, skin.ink, bold = true).apply { isAccessibilityHeading = true; setPadding(dp(16), dp(2), dp(16), dp(12)); TodayLook.balance(this) })
        if (p.stale) body.addView(note("Your list couldn't be read, so nothing here can be changed right now.", "Try again") { ask() }, side(12))
        body.addView(tiles(p), side(8))
        for (c in p.categories) category(p, c)
        body.addView(View(host), LinearLayout.LayoutParams(1, dp(32)))
        drawBar(p)
        scroll.post { scroll.scrollTo(0, y); mark() }
    }

    private fun made(at: String): String = OutboxLogic.millis(at).let { if (it == 0L) at else TodayLogic.clock(it, tab.zone, tab.h24) }
    private fun side(bottom: Int) = TodayLook.wide().apply { marginStart = dp(16); marginEnd = dp(16); bottomMargin = dp(bottom) }

    private fun note(words: String, button: String, go: () -> Unit): View = Ui.vbox(host).apply {
        setPadding(dp(16), dp(12), dp(16), dp(12))
        background = TodayLook.round(host, skin.surface, skin.radius)
        addView(text(words, 15f, skin.ink))
        addView(Ui.button(host, button, "tonal") { go() }, TodayLook.wrap().apply { topMargin = dp(8) })
    }

    /** Six tiles, three to a line, or two at a large text size. */
    private fun tiles(p: BriefingLogic.Page): View = Ui.vbox(host).apply {
        val across = if (scale > 1.25f) 2 else 3
        for (line in p.categories.chunked(across)) addView(Ui.hbox(host).apply {
            for ((n, c) in line.withIndex()) addView(tile(c), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (n > 0) marginStart = dp(8) })
            repeat(across - line.size) { addView(View(host), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(8) }) }
        }, TodayLook.wide().apply { bottomMargin = dp(8) })
    }

    private fun tile(c: BriefingLogic.Category): View {
        val t = tone(c.key)
        val lit = c.key == "high" && c.count > 0
        return Ui.vbox(host).apply {
            minimumHeight = dp(88)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = TodayLook.pressable(skin.ink, TodayLook.round(host, if (lit) t.body else skin.surface, skin.radius))
            button("${c.name}, ${c.count}") { goTo(c.key) }
            addView(Ui.hbox(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(pic(icon(c.key), t.word))
                addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
                addView(text("${c.count}", 21f, t.word, bold = true))
            })
            addView(text(c.name, 14f, if (lit) t.word else skin.ink, bold = true, lines = 3).apply { setPadding(0, dp(8), 0, 0) })
        }
    }

    private fun View.button(says: String, go: () -> Unit) {
        isClickable = true; isFocusable = true
        contentDescription = says
        ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
        setOnClickListener { go() }
    }

    private fun live(c: BriefingLogic.Category) = c.rows.filter { it.id !in gone }

    private fun category(p: BriefingLogic.Page, c: BriefingLogic.Category) {
        val rows = live(c)
        val on = c.key in opened.orEmpty()
        val folds = rows.isNotEmpty()
        val t = tone(c.key)
        val head = Ui.hbox(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = TodayLook.pressable(skin.ink, TodayLook.round(host, if (on || !folds) skin.bg else skin.surface, skin.radius))
            addView(pic(icon(c.key), t.word).apply { background = TodayLook.round(host, t.body, skin.small); scaleType = ImageView.ScaleType.CENTER; layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)) })
            addView(Ui.vbox(host).apply {
                setPadding(dp(12), 0, dp(8), 0)
                addView(text(c.name, 19f, skin.ink, bold = true))
                if (c.said.isNotEmpty()) addView(text(c.said, 14.5f, skin.quiet))
            }, TodayLook.fill())
            addView(text("${c.count}", 16f, t.word, bold = true).apply { gravity = Gravity.CENTER; minWidth = dp(36); setPadding(dp(8), dp(4), dp(8), dp(4)); background = TodayLook.round(host, t.body, skin.small) })
            if (folds) addView(pic(R.drawable.ic_expand_more, skin.quiet).apply { rotation = if (on) 180f else 0f; (layoutParams as LinearLayout.LayoutParams).marginStart = dp(8) })
            if (folds) {
                button("${c.name}, ${c.count}. ${c.said}") { fold(c.key, !on) }
                ViewCompat.setStateDescription(this, if (on) "Open" else "Closed")
            } else contentDescription = "${c.name}, ${c.count}. ${c.said}"
            isAccessibilityHeading = true
        }
        body.addView(head, side(8).apply { topMargin = dp(12) })
        heads.add(c.key to head)
        if (c.missing.isNotEmpty()) body.addView(text(c.missing, 15f, TodayLook.tone(TodayLogic.Tier.URGENT, dark).word).apply { setPadding(dp(12), 0, dp(12), 0) }, side(8))
        if (!on || !folds) return
        rows.forEachIndexed { n, r -> body.addView(if (r.group && groupKey(c, r) in groups) group(p, c, r) else swipes(p, r, if (r.group) group(p, c, r) else card(p, c, r, if (c.key == "high") n + 1 else 0)), side(10)) }
        if (c.more.isNotEmpty()) body.addView(TodayLook.button(host, c.more, TodayLook.side(dark), filled = false, sp = 15f * scale) { close() }, side(10))
        if (c.key != "high") body.addView(TodayLook.button(host, "Close ${c.name}", TodayLook.side(dark), filled = false, sp = 15f * scale) { fold(c.key, false) }, side(4))
    }

    private fun card(p: BriefingLogic.Page, c: BriefingLogic.Category, r: BriefingLogic.Row, n: Int, inside: Boolean = false): View {
        val t = if (r.urgent) TodayLook.tone(TodayLogic.Tier.URGENT, dark) else tone(c.key)
        return Ui.vbox(host).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = TodayLook.pressable(skin.ink, TodayLook.round(host, if (inside) skin.high else skin.surface, skin.radius).apply { if (n > 0) setStroke(dp(1), t.line) })
            if (r.since.isNotEmpty()) alpha = 0.62f
            button(listOf(r.label, r.title, r.said, r.time, r.since).filter { it.isNotEmpty() }.joinToString(". ")) { openCard(p, c, r) }
            if (n > 0 || r.label.isNotEmpty() || r.stream.isNotEmpty()) addView(Ui.hbox(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(6))
                if (n > 0) addView(text("$n", 14f, t.word, bold = true).apply { gravity = Gravity.CENTER; background = TodayLook.round(host, t.body, 9f) }, LinearLayout.LayoutParams(dp(28), dp(28)).apply { marginEnd = dp(8) })
                addView(text(r.label, 14f, t.word, bold = true), TodayLook.fill())
                addView(text(r.stream, 13.5f, skin.quiet, lines = 1).apply { maxWidth = dp(150); ellipsize = android.text.TextUtils.TruncateAt.END })
            })
            addView(text(r.title, 17.5f, skin.ink, bold = true))
            if (r.said.isNotEmpty()) addView(text(r.said, 15f, skin.quiet, lines = 4).apply { setPadding(0, dp(4), 0, 0); ellipsize = android.text.TextUtils.TruncateAt.END })
            if (r.time.isNotEmpty()) addView(text(r.time, 13.5f, skin.quiet).apply { setPadding(0, dp(6), 0, 0) })
            if (r.since.isNotEmpty()) addView(text(r.since, 14f, skin.ink, bold = true).apply { setPadding(0, dp(6), 0, 0) })
            mainButton(p, c, r, if (c.key == "high") t else TodayLook.side(dark), c.key == "high")?.let { addView(it, TodayLook.wide(dp(12))) }
        }
    }

    /** Its one button. A link opens its page and "Run it now" runs. Any other choice is made on the opened card, with everything about it
     *  on screen, so nothing is answered, sent or bought from here. */
    private fun mainButton(p: BriefingLogic.Page, c: BriefingLogic.Category, r: BriefingLogic.Row, t: TodayLook.Tone, filled: Boolean): View? {
        val m = r.main?.takeIf { r.since.isEmpty() } ?: return null
        return when {
            m.by == "link" -> BriefingLogic.linkLabel(m).takeIf { it.isNotEmpty() }?.let { says -> TodayLook.button(host, says, t, filled, 15.5f * scale) { host.openLink(m.id) } }
            m.by == "button" && m.id == BriefingLogic.RUN -> if (p.stale) null else TodayLook.button(host, m.label, t, filled, 15.5f * scale) { run(r) }.apply { if (runKey(r) in running) { isEnabled = false; alpha = 0.5f } }
            p.stale -> null
            r.card != null -> TodayLook.button(host, m.label, t, filled, 15.5f * scale) { openCard(p, c, r) }
            else -> null
        }
    }

    private fun groupKey(c: BriefingLogic.Category, r: BriefingLogic.Row) = "${c.key}|${r.json.optString("group")}"

    /** Open, it has no swipe of its own: the cards in it have theirs, and Android gives a drag to the outer one first. */
    private fun group(p: BriefingLogic.Page, c: BriefingLogic.Category, r: BriefingLogic.Row): View {
        val id = groupKey(c, r)
        val on = id in groups
        val t = if (r.bad) TodayLook.tone(TodayLogic.Tier.URGENT, dark) else tone(c.key)
        return Ui.vbox(host).apply {
            background = TodayLook.round(host, skin.surface, skin.radius)
            addView(Ui.hbox(host).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(64)
                setPadding(dp(16), dp(12), dp(12), dp(12))
                background = TodayLook.pressable(skin.ink, TodayLook.round(host, skin.surface, skin.radius))
                button("${r.title}. ${r.said}") { if (on) groups.remove(id) else groups.add(id); draw() }
                ViewCompat.setStateDescription(this, if (on) "Open" else "Closed")
                addView(Ui.vbox(host).apply {
                    addView(text(r.title, 16.5f, if (r.bad) t.word else skin.ink, bold = true))
                    if (r.said.isNotEmpty()) addView(text(r.said, 14f, skin.quiet))
                }, TodayLook.fill())
                addView(pic(R.drawable.ic_expand_more, skin.quiet).apply { rotation = if (on) 180f else 0f })
            })
            if (on) {
                val lp = { TodayLook.wide().apply { marginStart = dp(10); marginEnd = dp(10); bottomMargin = dp(10) } }
                for (x in r.rows.filter { it.id !in gone }) addView(swipes(p, x, card(p, c, x, 0, inside = true)), lp())
                addView(TodayLook.button(host, "Close", TodayLook.side(dark), filled = false, sp = 15f * scale) { groups.remove(id); draw() }, lp())
            }
        }
    }

    private fun fold(k: String, on: Boolean) { opened = opened.orEmpty().let { if (on) it + k else it - k }; draw() }

    /** Opens a category and scrolls to it: a tile, or the bar. */
    private fun goTo(k: String) {
        if (k !in opened.orEmpty()) fold(k, true)
        scroll.post { scroll.post { heads.firstOrNull { it.first == k }?.second?.let { scroll.smoothScrollTo(0, (top(it) - dp(8)).coerceAtLeast(0)) } } }
    }
    private fun top(v: View): Int { var y = 0; var x: View? = v; while (x != null && x !== scroll) { y += x.top; x = x.parent as? View }; return y }

    private fun drawBar(p: BriefingLogic.Page) {
        bar.removeAllViews(); barItems.clear(); marked = -1
        bar.setBackgroundColor(TodayLook.navGround(host))
        for (c in p.categories) {
            val v = Ui.vbox(host).apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(60)
                setPadding(0, dp(6), 0, dp(6))
                button("${c.name}, ${c.count}") { goTo(c.key) }
                addView(pic(icon(c.key), tone(c.key).word).apply { scaleType = ImageView.ScaleType.CENTER; layoutParams = LinearLayout.LayoutParams(dp(48), dp(28)) })
                addView(Ui.text(host, "${c.count}", 12.5f, skin.quiet, bold = true).apply { gravity = Gravity.CENTER })
            }
            bar.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            barItems.add(v)
        }
    }

    /** The bar shows which category is on screen. */
    private fun mark() {
        val p = page ?: return
        if (heads.isEmpty() || barItems.size != p.categories.size) return
        val end = scroll.scrollY > 0 && scroll.scrollY + scroll.height >= (scroll.getChildAt(0)?.height ?: 0) - dp(4)
        val n = if (end) heads.lastIndex else BriefingLogic.at(heads.map { top(it.second) }, scroll.scrollY + dp(80))
        if (n == marked) return
        marked = n
        barItems.forEachIndexed { i, v ->
            (v as ViewGroup).getChildAt(0).background = if (i == n) TodayLook.round(host, tone(p.categories[i].key).body, 14f) else null
            v.isSelected = i == n
        }
    }

    // --- swipes -------------------------------------------------------------------------------------------------------------

    private fun swipes(p: BriefingLogic.Page, r: BriefingLogic.Row, front: View): View {
        val left = BriefingLogic.drops(p, r)
        val right = BriefingLogic.laters(p, r)
        if (!left && !right) return front
        if (left) ViewCompat.addAccessibilityAction(front, "Drop") { _, _ -> drop(r); true }
        if (right) ViewCompat.addAccessibilityAction(front, "Save for later, ${r.laterDay?.label}") { _, _ -> later(r, r.laterDay!!.date); true }
        val red = TodayLook.tone(TodayLogic.Tier.URGENT, dark).let { it.head to it.onHead }
        val green = TodayLook.tone(TodayLogic.Tier.LATER, dark).let { it.head to it.onHead }
        return SwipeRow(host, front, "Drop", R.drawable.ic_close, red, "Later, ${r.laterDay?.label.orEmpty()}", R.drawable.ic_schedule, green,
            { drop(r) }, { later(r, r.laterDay!!.date) }, allowLeft = left, allowRight = right)
    }

    /** An item of his list goes the way it goes on Today. */
    private fun listed(r: BriefingLogic.Row): TodayItem? = if (BriefingLogic.own(r.id) || r.group) null else tab.find(r.id) ?: r.card?.let { TodayItem(it) }

    /** The card he sees here is the one it is about: one that changed since is left alone, and the page is asked for again. */
    private fun same(r: BriefingLogic.Row, i: TodayItem): Boolean {
        if (!BriefingLogic.moved(r, i.version)) return true
        host.snack(view, "That one changed. Look again.")
        draw()
        ask()
        return false
    }

    private fun drop(r: BriefingLogic.Row) {
        val i = listed(r) ?: return swipe(r, TodayApi.DROP, "")
        if (same(r, i)) { if (tab.drop(i)) left(r.id) else draw() }
    }
    private fun later(r: BriefingLogic.Row, date: String) {
        val i = listed(r) ?: return swipe(r, TodayApi.LATER, date)
        if (same(r, i)) { if (tab.later(i, r.laterDay)) left(r.id) else draw() }
    }

    /** A card of his list was answered, dropped or put off. The laptop hears of it once Undo has run out, so its page counts from then. */
    fun left(id: String) {
        val p = page ?: return
        if (p.categories.none { c -> c.rows.any { r -> r.cards.any { it.id == id } } }) return
        away[id] = now() + 6_000
        draw()
        view.removeCallbacks(soon)
        view.postDelayed(soon, 7_000)
    }
    fun cameBack(id: String) { if (away.remove(id) != null) draw() }
    private val soon = Runnable { if (open) { ask(); view.postDelayed(late, 6_000) } }
    /** Once more, for an Undo tapped at the last moment. */
    private val late = Runnable { if (open) ask() }

    /** What came of a swipe, on whatever page he is by then. */
    private fun tell(words: String) { if (open) host.snack(view, words) else LockedActivity.tell(words) }

    private fun newId() = java.util.UUID.randomUUID().toString().replace("-", "")

    private fun swipe(r: BriefingLogic.Row, path: String, date: String) {
        away[r.id] = Long.MAX_VALUE
        draw()
        post(path, BriefingLogic.body(r, newId(), date)) { code, json ->
            val said = TodayApi.said(json)
            if (code !in 200..299) {
                away.remove(r.id); draw()
                tell(said.ifBlank { if (!BriefingLogic.settled(code)) "The laptop didn't answer. Look again in a moment." else "That one changed. Look again." })
                if (code != 0 && open) ask()
                return@post
            }
            away[r.id] = now()
            val undo = json.optString("undo_label")
            val receipt = TodayApi.receipt(json)
            val words = said.ifBlank { if (path == TodayApi.DROP) "Dropped." else "Saved for later." }
            val back = {
                post(TodayApi.BACK, BriefingLogic.body(r, newId(), receipt = receipt)) { c, j ->
                    if (c in 200..299) away.remove(r.id)
                    tell(TodayApi.said(j).ifBlank { if (c in 200..299) "It's back." else "Could not undo. Look again." })
                    if (open) ask()
                }
            }
            when {
                undo.isEmpty() || receipt.isEmpty() -> tell(words)
                open -> host.snackAction(view, words, undo, 8000) { back() }
                else -> LockedActivity.tell(words, undo, 8000) { back() }
            }
            if (open) ask()
        }
    }

    /** "Run it now" on a scheduled job. Never held for later: it runs while he watches or not at all. */
    private fun runKey(r: BriefingLogic.Row) = "${r.id}|${r.version}"
    private fun run(r: BriefingLogic.Row) {
        val k = runKey(r)
        if (!running.add(k)) { tell("It is starting. One moment."); return }
        draw()
        post(TodayApi.ACTION, BriefingLogic.body(r, runs.getOrPut(k) { newId() }).put("action", BriefingLogic.RUN)) { code, json ->
        running.remove(k)
        if (BriefingLogic.settled(code)) runs.remove(k)
        tell(TodayApi.said(json).ifBlank { if (code in 200..299) "It is starting now." else if (!BriefingLogic.settled(code)) "The laptop didn't answer. Look again before you try once more." else "That one changed. Look again." })
        draw()
        if (open) ask()
        }
    }

    private fun post(path: String, body: JSONObject, then: (Int, JSONObject) -> Unit) {
        val tap = CardAnswers.now(host)
        body.put("tapped_at", tap.at)
        Thread {
            val (code, json) = try { host.api.postJson(path, CardAnswers.timed(host, path, body, tap), timeoutS = 20) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread { if (!host.isDestroyed) then(code, json) }
        }.start()
    }

    // --- an opened card -------------------------------------------------------------------------------------------------------

    private fun openCard(p: BriefingLogic.Page, c: BriefingLogic.Category, r: BriefingLogic.Row) {
        val i = r.card?.let { TodayItem(it) }?.takeIf { it.key.isNotEmpty() }
        if (i == null || p.stale) { plain(p, c, r); return }     // a page the laptop couldn't check is only read
        // The cards beside it are the ones beside it here.
        tab.openFrom(i, live(c).flatMap { it.cards }.mapNotNull { it.card }.map { TodayItem(it) }.filter { it.key.isNotEmpty() })
    }

    /** One with nothing behind it but its own words: an event, a job, a line of news. */
    private fun plain(p: BriefingLogic.Page, c: BriefingLogic.Category, r: BriefingLogic.Row) {
        if (!host.canShowDialog()) return
        val d = BottomSheetDialog(host)
        val box = Ui.vbox(host, 20, 20).apply { setBackgroundColor(skin.sheet) }
        val (n, all) = BriefingLogic.place(c, r)
        box.addView(text("${c.name} · $n of $all", 14f, skin.quiet))
        box.addView(text(r.title, 23f, skin.ink, bold = true).apply { isAccessibilityHeading = true; setPadding(0, dp(6), 0, 0) })
        if (r.said.isNotEmpty()) box.addView(text(r.said, 16.5f, skin.ink).apply { setPadding(0, dp(10), 0, 0); setLineSpacing(0f, 1.2f); setTextIsSelectable(true) })
        listOf(r.time, r.stream, r.since).filter { it.isNotEmpty() }.joinToString(" · ").takeIf { it.isNotEmpty() }?.let { box.addView(text(it, 14.5f, skin.quiet).apply { setPadding(0, dp(10), 0, 0) }) }
        mainButton(p, c, r, TodayLook.main(tone(c.key), dark), true)?.let { box.addView(it, TodayLook.wide(dp(18))) }
        val two = ArrayList<View>()
        if (BriefingLogic.laters(p, r)) two.add(TodayLook.button(host, "Later, ${r.laterDay?.label}", TodayLook.side(dark), false, 15f * scale) { d.dismiss(); later(r, r.laterDay!!.date) })
        if (BriefingLogic.drops(p, r)) two.add(TodayLook.button(host, "Drop", TodayLook.side(dark), false, 15f * scale) { d.dismiss(); drop(r) })
        val cards = c.rows.flatMap { it.cards }.filter { it.id !in gone }
        val at = cards.indexOfFirst { it.id == r.id }
        for ((word, step) in listOf("Previous" to -1, "Next" to 1)) cards.getOrNull(at + step)?.takeIf { at >= 0 }?.let { x ->
            two.add(TodayLook.button(host, word, TodayLook.side(dark), false, 15f * scale) { d.dismiss(); openCard(p, c, x) }) }
        if (two.isNotEmpty()) box.addView(TodayLook.Grid(host, dp(8)).apply { two.forEach { addView(it) } }, TodayLook.wide(dp(10)))
        d.setContentView(ScrollView(host).apply { addView(box); setBackgroundColor(skin.sheet) })
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        host.track(d) {}
        d.show()
    }

    /** The last seven days of them. */
    private fun earlier() {
        Thread {
            val got = try { TodayApi.list(host.api.getJson(BriefingLogic.EARLIER, timeoutS = 20).optJSONArray("briefings")) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (!open || !host.canShowDialog()) return@runOnUiThread
                val rows = got.orEmpty().filter { it.optString("key").startsWith(BriefingLogic.ALERT) }
                if (rows.isEmpty()) { host.snack(view, if (got == null) "The laptop didn't answer." else "No earlier briefings yet."); return@runOnUiThread }
                host.track(com.google.android.material.dialog.MaterialAlertDialogBuilder(host).setTitle("Earlier briefings")
                    .setItems(rows.map { "${it.optString("title")}, ${it.optString("day")}\n${it.optString("said")}" }.toTypedArray()) { _, n ->
                        show(rows[n].optString("key")) { host.snack(tab.anchor, "That briefing has no page.") } }
                    .setNegativeButton("Close", null).show())
            }
        }.start()
    }
}
