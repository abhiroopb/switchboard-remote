package app.pmosinbox

import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Intent
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import org.json.JSONObject

/**
 * One item of the Today page, opened (Switchboard 2.0.0, rt-624f8eaf02a3): what it is, what he can do, and what each tap
 * will do. The main action comes first, the source email is a tap away, and typed or spoken words always work. The same
 * sheet carries One by one, with "2 of 5", what comes next, and Skip.
 *
 * His step has its options and Done. Something that is only to read says so and has Got it. Done never shows there.
 */
class TodaySheet(private val host: MainActivity, private val tab: TodayTab) {

    private val pal = Palette(host)
    private val dark = TodayLook.dark(host)
    private val ink = if (dark) TodayLook.INK_DARK else TodayLook.INK_LIGHT
    private val quiet = if (dark) TodayLook.QUIET_DARK else TodayLook.QUIET_LIGHT
    private val scale get() = host.prefs.textPercent / 100f
    private val large get() = scale * host.resources.configuration.fontScale > 1.3f

    /** The dimmed page behind, and the sheet over it. */
    val view = FrameLayout(host).apply { visibility = View.GONE }
    private val panel = Ui.vbox(host)

    private var item: TodayItem? = null
    private var walk: TodayLogic.Walk? = null
    private var scroll: ScrollView? = null
    private val composers = HashMap<String, Composer>()
    /** A laptop button that asked for words first: the next thing he sends from this item's box is its answer. */
    private var asking: Pair<String, TodayLogic.Button>? = null
    private val notes = HashMap<String, String>()
    private val whole = HashMap<String, JSONObject>()
    private val wholeFace = HashMap<String, String>()
    private val fetching = HashSet<String>()
    private val wholeFailed = HashSet<String>()
    private val folds = HashSet<String>()
    /** Answers he took back since the last list, for One by one. */
    private val undone = HashSet<String>()
    private val secretBoxes = HashSet<String>()
    private val acts = ActionSheet(host, object : ActionSheet.Where {
        override val anchor: View get() = tab.anchor
        override val stale get() = tab.onlySaved && !tab.away && !host.outbox.unreachable()
        override fun changed() = redraw()
        override fun ask() = tab.ask()
    })
    private var secure = false

    val open: Boolean get() = item != null
    val openKey: String? get() = item?.key
    val walking: Boolean get() = walk != null
    fun undone(key: String) { undone.add(key) }

    init {
        view.addView(View(host).apply {
            setBackgroundColor(0xB8050908.toInt())
            setOnClickListener { close() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        panel.isClickable = true   // a tap on the sheet never reaches the page behind it
        ViewCompat.setAccessibilityPaneTitle(panel, "Item")
        view.addView(Ui.column(panel, 640), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            .apply { topMargin = Ui.dp(host, 28) })
    }

    // --- opening and closing ------------------------------------------------------------------------------------------------

    fun open(i: TodayItem) { walk = null; show(i, rise = item == null) }

    fun walk(w: TodayLogic.Walk) {
        walk = w
        val first = w.at?.let { tab.find(it) } ?: return
        show(first, rise = item == null)
    }

    private fun show(i: TodayItem, rise: Boolean = false) {
        if (item?.key != i.key) { park(); asking = parked.remove(i.key)?.let { i.key to it }; wholeFailed.remove(i.key) }
        item = i
        view.visibility = View.VISIBLE
        (tab.pageBehind).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        build()
        fetchWhole(i)
        if (rise && ValueAnimator.areAnimatorsEnabled()) {
            panel.translationY = Ui.dpf(host, 120f)
            panel.animate().translationY(0f).setDuration(180).start()
        }
    }

    fun close() {
        if (item == null) return
        item?.let { notes.remove(it.key) }
        item = null
        walk = null
        park()
        asking = null
        guard(false)
        view.visibility = View.GONE
        panel.removeAllViews()
        tab.pageBehind.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun back(): Boolean { if (item == null) return false; close(); return true }

    /** Codes, approvals and mail stay out of screenshots while they are open. The preview's are invented. Set again at
     *  every draw and every return to the tab, since the app lock's own rule can clear the flag on older phones. */
    private fun guard(on: Boolean) {
        if (Api.preview != null) return
        if (on) host.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else if (secure) { host.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE); host.applyRecents() }
        secure = on
    }

    /** The tab is back on screen, or has left it. */
    fun screen(on: Boolean) = guard(on && item?.private == true)

    /** Answered from here (or put off): the next one, or back to the page. */
    fun answered(key: String) {
        val w = walk
        if (w != null) {
            undone.remove(key)
            w.finish(key)
            // One settled while he typed is no longer there to go to (code review).
            w.sync(tab.steps().map { it.key }.filter { it != key })
            if (item?.key == key) advance()
        }
        else if (item?.key == key) close()
    }

    private fun advance() {
        val next = walk?.at?.let { tab.find(it) }
        if (next == null) close() else show(next)
    }

    fun note(key: String, text: String) { notes[key] = text }

    /** A refused answer may have changed what the card says, so its whole copy is fetched again. */
    fun forget(key: String) { whole.remove(key); wholeFailed.remove(key) }

    fun redraw() { if (item != null) build() }

    /** The laptop answered: a full text that failed to load gets another try. */
    fun reached() { val i = item ?: return; if (wholeFailed.remove(i.key)) { fetchWhole(i); build() } }

    /** The page has a new list: keep the open item true to it, and never take away one he is typing on. */
    fun follow() {
        val cur = item ?: return
        val now = tab.find(cur.key)?.takeIf { it.open || it.briefing || cur.row.tier == TodayLogic.Tier.HANDLED } ?: tab.successor(cur.key) ?: tab.find(cur.key)
        if (now != null && now.key != cur.key) { walk?.replace(cur.key, now.key); becomes(cur, now); return }
        val typing = composers[cur.key]?.box?.let { it.hasFocus() && it.text.isNotBlank() } == true
        val w = walk
        if (w != null && !typing) {
            val was = w.at
            w.sync(tab.steps().map { it.key }, undone)
            undone.removeAll(tab.steps().map { it.key }.toSet())   // one still in Later comes back at the next list
            if (w.at != was) {
                if (now == null && was == cur.key) host.snack(tab.anchor, "That one was settled elsewhere.")
                advance()
                return
            }
        }
        if (now == null) {
            if (cur.row.step && notes[cur.key] == null && cur.key !in tab.answers.pending) {
                notes[cur.key] = if (cur.typed) InboxTab.SETTLED else "This one is closed now. Nothing more is needed from you."
                build()
            }
            return
        }
        val same = now.version == cur.version && now.row.tier == cur.row.tier && now.typed == cur.typed && CardAnswers.face(now.json) == CardAnswers.face(cur.json)
        item = now
        if (!same) { build(); fetchWhole(now) }
    }

    /** A newer message took the open item's place. The sheet moves to it with what he typed, and says so. */
    private fun becomes(cur: TodayItem, now: TodayItem) {
        val old = composers.remove(cur.key)
        val words = old?.box?.text?.toString().orEmpty()
        val focused = old?.box?.hasFocus() == true
        val ask = asking?.takeIf { it.first == cur.key }?.second?.let { a -> now.buttons.firstOrNull { it.id == a.id } }
        old?.box?.setText("")
        item = now
        asking = ask?.let { now.key to it }
        notes[now.key] = "Something new came in on this. Read it before you answer."
        if (words.isNotBlank() && !cur.asksCode && !now.asksCode) composer(now).box.let { if (it.text.isBlank()) { it.setText(words); it.setSelection(it.text.length) } }
        build()
        fetchWhole(now)
        if (focused && takesWords(now)) keyboard(composer(now))
    }

    // --- the whole card --------------------------------------------------------------------------------------------------------

    private fun stands(i: TodayItem) = AnswerLogic.wholeStands(whole[i.key]?.optString("version"), i.version, wholeFace[i.key], CardAnswers.face(i.json))

    /** The item with its cut text made whole. What the Today list says about it (its section, why, buttons) stays. */
    private fun full(i: TodayItem): TodayItem {
        val w = whole[i.key]?.takeIf { stands(i) } ?: return i
        val out = JSONObject(i.json.toString())
        for (f in WHOLE_FIELDS) if (w.has(f)) out.put(f, w.get(f))
        out.remove("lite")
        return TodayItem(out)
    }

    private fun fetchWhole(i: TodayItem) {
        if (!i.lite || i.key in fetching || i.key in wholeFailed || stands(i)) return
        fetching.add(i.key)
        wholeFace[i.key] = CardAnswers.face(i.json)
        Thread {
            fun card(path: String) = try { host.api.getJson(path, timeoutS = 20).optJSONObject("card")?.takeIf { it.optString("key") == i.key } } catch (e: Exception) { null }
            // An Inbox card by the Inbox's own route first: that one carries a refused answer's reason at once.
            val got = ((if (i.inbox) card(InboxCache.cardPath(i.key)) else null) ?: card(TodayApi.item(i.key))?.takeIf { !it.optBoolean("lite") })
                // Options from another version are never shown under this one, where a tap would pass as current.
                ?.takeIf { i.options.isEmpty() || it.optString("version") == i.version }
            host.runOnUiThread {
                fetching.remove(i.key)
                // One card may stand for several reports and carry a version of its own, so the copy takes the list's.
                if (got != null) whole[i.key] = got.put("version", i.version) else wholeFailed.add(i.key)
                val cur = item?.takeIf { it.key == i.key } ?: return@runOnUiThread
                if (cur.version != i.version) wholeFailed.remove(i.key)
                fetchWhole(cur)   // the card changed while its text was on the way: once more, for the new one
                build()
            }
        }.start()
    }

    // --- drawing ----------------------------------------------------------------------------------------------------------------

    private fun build() {
        val i = full(item ?: return)
        guard(i.private || item?.private == true)
        val tone = if (i.briefing) TodayLook.brief(dark) else TodayLook.tone(i.row.tier, dark)
        val y = scroll?.scrollY?.takeIf { panel.tag == i.key } ?: 0
        val focused = composers[i.key]?.box?.hasFocus() == true
        panel.removeAllViews()
        panel.tag = i.key
        val r = Ui.dpf(host, 30f)
        // The section's color along the top edge, then the sheet.
        panel.background = android.graphics.drawable.LayerDrawable(arrayOf(
            android.graphics.drawable.GradientDrawable().apply { setColor(tone.head); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) },
            android.graphics.drawable.GradientDrawable().apply { setColor(if (dark) 0xFF16201E.toInt() else pal.bg); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) },
        )).apply { setLayerInset(1, 0, Ui.dp(host, 5), 0, 0) }
        panel.setPadding(0, Ui.dp(host, 5), 0, 0)
        panel.addView(top(i, tone))

        val box = Ui.vbox(host, 18, 0)
        val foot = Ui.vbox(host, 18, 0).apply { setPadding(paddingLeft, Ui.dp(host, 8), paddingRight, Ui.dp(host, 4)) }
        words(i, tone, box)
        when {
            i.asksWho && i.options.isEmpty() -> {
                foot.addView(Ui.text(host, "Was this you?", 18f * scale, ink, bold = true))
                sideButtons(i, tone, foot)
                nextUp(foot)
            }
            i.row.step -> stepButtons(i, tone, box, foot)
            i.row.tier == TodayLogic.Tier.HANDLED -> sideButtons(i, tone, foot)
            else -> readButtons(i, tone, box, foot)
        }
        // At large sizes the buttons scroll with the words, so they never fill the screen.
        if (large && foot.childCount > 0) box.addView(foot.apply { setPadding(0, Ui.dp(host, 8), 0, 0) }, TodayLook.wide())
        box.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 12)))
        scroll = ScrollView(host).apply { addView(box); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(Ui.dp(host, 20)) }
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (!large && foot.childCount > 0) panel.addView(foot, TodayLook.wide())
        val comp = composer(i)
        (comp.view.parent as? ViewGroup)?.removeView(comp.view)
        if (takesWords(i)) panel.addView(comp.view, TodayLook.wide())
        scroll?.let { s -> s.post { s.scrollTo(0, y) } }
        if (focused) keyboard(comp)
    }

    private fun top(i: TodayItem, tone: TodayLook.Tone): View {
        val col = Ui.vbox(host)
        col.addView(FrameLayout(host).apply {
            contentDescription = "Close"
            isClickable = true
            isFocusable = true
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            setOnClickListener { close() }
            dragToClose(this)
            addView(View(host).apply { background = pal.rounded(if (dark) 0xFF4A5A56.toInt() else pal.line, Ui.dpf(host, 3f)) },
                FrameLayout.LayoutParams(Ui.dp(host, 44), Ui.dp(host, 5), Gravity.CENTER))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 40)))
        val w = walk
        col.addView(Ui.hbox(host).apply {
            setPadding(Ui.dp(host, 18), 0, Ui.dp(host, 10), 0)
            minimumHeight = Ui.dp(host, 48)
            addView(if (i.briefing) TodayLook.icon(host, if (TodayLogic.evening(i.title)) "🌙" else "☀️", TodayLook.Shape.SUN, tone.head, 34)
                else TodayLook.icon(host, i.row.tier.emoji, TodayLook.shape(i.row.tier), tone.head, 34))
            addView(Ui.text(host, if (i.briefing) "Briefing" else i.row.tier.title, 17f * scale, tone.word, bold = true).apply {
                setPadding(Ui.dp(host, 10), 0, Ui.dp(host, 8), 0); isAccessibilityHeading = true
            }, TodayLook.fill())
            val place = w?.place ?: place(i)
            if (place.isNotEmpty()) addView(Ui.text(host, place, 16f * scale, quiet).apply { setPadding(0, 0, Ui.dp(host, 8), 0) })
            if (w?.following != null) addView(TodayLook.button(host, "Skip ›", tone, filled = false, sp = 16f * scale) { w.skip(); advance() }.apply {
                contentDescription = "Skip for now. It comes round again"
            }, TodayLook.wrap())
        })
        return col
    }

    private fun place(i: TodayItem): String {
        val all = tab.live(i.row.tier)
        val n = all.indexOfFirst { it.key == i.key }
        return if (n < 0 || all.size < 2 || i.row.tier == TodayLogic.Tier.HANDLED) "" else "${n + 1} of ${all.size}"
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun dragToClose(handle: View) {
        var from = 0f
        handle.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { from = e.rawY; false }
                android.view.MotionEvent.ACTION_MOVE -> { panel.translationY = maxOf(0f, e.rawY - from); false }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val far = panel.translationY > Ui.dp(host, 100)
                    val moved = panel.translationY > Ui.dp(host, 8)
                    panel.translationY = 0f
                    if (far && e.actionMasked == android.view.MotionEvent.ACTION_UP) close()
                    if (moved) { v.isPressed = false; true } else false
                }
                else -> false
            }
        }
    }

    /** Why it is here, its name, what happened, the pictures, the message behind it and its links. */
    private fun words(i: TodayItem, tone: TodayLook.Tone, box: LinearLayout) {
        notes[i.key]?.let { box.addView(Ui.text(host, it, 16f * scale, pal.onGoldContainer).apply {
            background = pal.rounded(pal.goldContainer, Ui.dpf(host, 12f))
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, TodayLook.wide(Ui.dp(host, 6))) }
        val why = i.row.why.trim().trimEnd('.')
        if (why.isNotEmpty()) box.addView(Ui.text(host, why, 16f * scale, tone.word, bold = true).apply {
            background = pal.rounded(tone.body, Ui.dpf(host, 14f))
            setPadding(Ui.dp(host, 12), Ui.dp(host, 5), Ui.dp(host, 12), Ui.dp(host, 5))
        }, TodayLook.wrap().apply { topMargin = Ui.dp(host, 6) })
        val size = if (i.title.length > 90) 22f else if (i.title.length > 44) 26f else 32f
        box.addView(Ui.text(host, i.title, size * scale, ink, bold = true).apply {
            setPadding(0, Ui.dp(host, 10), 0, 0)
            setLineSpacing(0f, 1.08f)
            isAccessibilityHeading = true
        })
        val due = tab.line(i).takeIf { i.row.step && i.row.dueAt > 0 }
        if (due != null) box.addView(Ui.text(host, due, 17f * scale, quiet).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
        if (i.message.isNotEmpty()) box.addView(linkRow("✉️", "Read the whole ${i.source.lowercase()}", tone) { openMessage(i) },
            TodayLook.wide(Ui.dp(host, 12)))
        // Words that may quote a message show where each link goes.
        fun say(t: String) = if (i.message.isEmpty()) t else TodayLogic.plain(t)
        val brief = i.brief?.let { b -> if (i.message.isEmpty()) b else b.copy(summary = say(b.summary), happened = b.happened.map { say(it) },
            next = say(b.next), verbatim = say(b.verbatim), details = say(b.details)) }
        if (brief != null) {
            if (brief.hasTop) box.addView(BriefCard.build<Unit>(host, pal, brief.copy(title = "", details = ""), scale, { host.openLink(it) },
                showTitle = false, foldKey = i.key, openFolds = folds), TodayLook.wide(Ui.dp(host, 8)))
        } else {
            val sit = i.json.optString("situation").ifBlank { i.json.optString("summary") }
            if (sit.isNotBlank() && sit.replace("**", "").trim() != i.title) box.addView(md(say(sit), 17f), TodayLook.wide(Ui.dp(host, 8)))
            i.json.optString("body").ifBlank { i.json.optString("context") }.takeIf { it.isNotBlank() }
                ?.let { box.addView(md(say(it), 16f), TodayLook.wide(Ui.dp(host, 8))) }
            i.json.optString("note").takeIf { it.isNotBlank() }?.let { box.addView(md(say(it), 16f).apply { setTextColor(quiet) }, TodayLook.wide(Ui.dp(host, 8))) }
        }
        // A code card with no box says why there is none.
        if (i.asksCode && !i.typed && i.row.step) box.addView(fact(i.json.optJSONObject("composer")?.optString("hint").orEmpty()
            .ifBlank { "The laptop is not waiting for a code now." }))
        val did = i.json.optJSONObject("did")?.optString("what").orEmpty()
        if (did.isNotBlank()) box.addView(fact("Nudges: $did"))
        else if (i.row.tier == TodayLogic.Tier.HANDLED && i.handledLine != why) box.addView(fact(i.handledLine))
        tab.answers.cardPictures(i.json, pal, scale)?.let { box.addView(it, TodayLook.wide(Ui.dp(host, 4))) }
        for (l in i.links) {
            val label = TodayLogic.linkLabel(l.optString("label"), l.optString("url"))
            val blocked = l.optString("blocked")
            if (blocked.isNotBlank()) box.addView(fact("$label: $blocked"))
            else box.addView(linkRow("📄", label, tone) { host.openLink(l.optString("url")) }, TodayLook.wide(Ui.dp(host, 8)))
        }
        if (i.earlier.isNotEmpty()) box.addView(BriefCard.detailsFold(host, pal, "Earlier in this project",
            i.earlier.joinToString("\n") { "- $it" }, scale, { host.openLink(it) }, i.key + "#earlier", folds))
        val details = brief?.details.orEmpty().ifBlank { say(i.json.optString("details")) }
            .let { if (i.links.isNotEmpty() && it.startsWith("**Open:** ")) it.substringAfter("\n\n", "").trim() else it }
        if (details.isNotBlank()) box.addView(BriefCard.detailsFold(host, pal, "Details", details, scale, { host.openLink(it) }, i.key, folds,
            hint = "checks, notes and the full text"))
        if (i.lite) box.addView(fact(InboxCache.wholeLine(i.key in wholeFailed)).apply {
            if (i.key in wholeFailed) { minHeight = Ui.touch(host); gravity = Gravity.CENTER_VERTICAL; setOnClickListener { wholeFailed.remove(i.key); fetchWhole(i); build() } }
        })
    }

    /** His options (each with its pictures and what it does), then the card's own actions. */
    private fun stepButtons(i: TodayItem, tone: TodayLook.Tone, box: LinearLayout, foot: LinearLayout) {
        val opts = i.options
        val fill = TodayLogic.filled(opts.map { it.optBoolean("lean") }, opts.map { it.optBoolean("default") })
        val offered = i.actions.filter { TodayLogic.fits(it.optString("id"), true) && it.optString("label").isNotBlank() }
        val beside = sideBySide(i)
        if (beside != null) {
            box.addView(CardMedia.strip(host, pal, beside, scale), TodayLook.wide(Ui.dp(host, 12)))
            box.addView(Ui.text(host, "Tap a picture to see it large", 16f * scale, quiet).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
        }
        opts.forEachIndexed { n, o -> box.addView(option(i, o, tone, n == fill, beside != null), TodayLook.wide(Ui.dp(host, if (n == 0) 16 else 10))) }
        val main = if (opts.isEmpty()) offered.getOrNull(TodayLogic.mainAction(offered.map { it.optString("id") }, i.row.person.isNotEmpty())) else null
        if (main != null) foot.addView(TodayLook.button(host, main.optString("label"), tone, filled = true, sp = 18f * scale, minDp = 56) {
            tab.action(i, main, CardAnswers.now(host)) }.apply { describe(main) }, TodayLook.wide())
        // The Inbox's routes don't know a message, an alert or a trip step, so its Done goes by the Today route. With a
        // person waiting, the laptop's offer to draft the reply leads (code review: such a step had no way to finish).
        val finish = !i.inbox && main == null
        val reply = if (finish && i.row.person.isNotEmpty()) i.buttons.firstOrNull { it.id == "reply" } else null
        if (reply != null) foot.addView(acts.button(i, reply, tone, 18f * scale, filled = true, minDp = 56) { askFirst(i, it) }, TodayLook.wide())
        val done = if (!finish) null else TodayLook.button(host, "Done", if (reply == null) tone else sideTone(tone), filled = reply == null,
            sp = (if (reply == null) 18f else 16f) * scale, minDp = if (reply == null) 56 else 48) { tab.done(i) }
        if (done != null && reply == null) foot.addView(done, TodayLook.wide())
        val rest = offered.filter { it !== main }
        val own = listOfNotNull(done.takeIf { reply != null }) + rest.map { a ->
            TodayLook.button(host, a.optString("label"), sideTone(tone), filled = false, sp = 16f * scale) { tab.action(i, a, CardAnswers.now(host)) }.apply { describe(a) }
        }
        // One group: the card's own actions, then the laptop's while they fit, then Something else. A question's box
        // already takes his words as the answer, so it needs no such button.
        val sent = if (i.typed || i.asksCode) emptyList()
            else i.buttons.dropLast(1).filter { it != reply }.take(TodayLogic.room(own.size)) + i.buttons.last()
        val sides = own + sent.map { sideButton(i, it, tone) }
        if (sides.isNotEmpty()) foot.addView(acts.flow(sides), TodayLook.wide(Ui.dp(host, 10)))
        nextUp(foot)
    }

    /** Every option's one picture, named by its letter, when each has exactly one: they read best next to each other. */
    private fun sideBySide(i: TodayItem): List<CardMedia.Media>? {
        if (i.options.size < 2) return null
        val each = i.options.map { o -> CardMedia.forOption(i.media, o.optString("letter")) to o }
        if (each.any { (m, _) -> m.size != 1 || m[0].thumb.isEmpty() }) return null
        return each.map { (m, o) -> m[0].copy(label = "${o.optString("letter").uppercase()}. ${o.optString("label")}") }
    }

    private fun View.describe(a: JSONObject) {
        val body = a.optString("body")
        contentDescription = if (body.isBlank()) a.optString("label") else "${a.optString("label")}. $body"
    }

    /** One option: its label, in one line what it does, a star on the recommended one, and its pictures. The whole
     *  row is the button. */
    private fun option(i: TodayItem, o: JSONObject, tone: TodayLook.Tone, filled: Boolean, beside: Boolean): View {
        val name = o.optString("label").ifBlank { o.optString("letter") }
        val label = if (beside) "Pick ${o.optString("letter").uppercase()}: $name" else name
        val lean = o.optBoolean("lean")
        val does = (if (o.has("outcome")) o.optString("outcome") else o.optString("body").ifBlank { o.optString("sentence") }).replace("**", "").replace("`", "").trim()
            .takeIf { it != name }.orEmpty()
        val fg = if (filled) tone.onHead else ink
        val row = Ui.vbox(host, 18, 12).apply {
            minimumHeight = Ui.dp(host, 56)
            gravity = Gravity.CENTER_VERTICAL
            background = pal.rounded(if (filled) tone.head else 0, Ui.dpf(host, 24f), if (filled) 0 else Ui.dp(host, 2), tone.word)
            clipToOutline = true
            isClickable = true
            isFocusable = true
            TodayLook.ripple(this)
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            contentDescription = listOf(label, if (lean) "Recommended" else "", does,
                if (lean) o.optString("reason") else "").filter { it.isNotBlank() }.joinToString(". ")
            setOnClickListener { tab.answer(i, o, CardAnswers.now(host)) }
            addView(Ui.text(host, label + if (lean) "  ⭐" else "", 18f * scale, fg, bold = true))
            if (does.isNotBlank()) addView(Ui.text(host, does, 16f * scale, if (filled) tone.onHead else quiet).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
            if (lean && o.optString("reason").isNotBlank()) addView(Ui.text(host, "Why: ${o.optString("reason")}", 16f * scale, if (filled) tone.onHead else quiet)
                .apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        }
        if (beside) return row
        val pics = tab.answers.optionPictures(i.json, o.optString("letter"), pal, scale) ?: return row
        return Ui.vbox(host).apply { addView(pics, TodayLook.wide()); addView(row, TodayLook.wide(Ui.dp(host, 6))) }
    }

    /** Only to read: it says nothing is needed, then Got it. */
    private fun readButtons(i: TodayItem, tone: TodayLook.Tone, box: LinearLayout, foot: LinearLayout) {
        box.addView(Ui.text(host, "✓ Nothing for you to do", 17f * scale, quiet).apply { setPadding(0, Ui.dp(host, 18), 0, 0) })
        foot.addView(TodayLook.button(host, "Got it", tone, filled = true, sp = 18f * scale, minDp = 56) {
            if (i.briefing) close() else tab.gotIt(i)
        }, TodayLook.wide())
        sideButtons(i, tone, foot)
    }

    /** The two or three things that fit this item, picked by the laptop, then Something else. */
    private fun sideButtons(i: TodayItem, tone: TodayLook.Tone, foot: LinearLayout) {
        if (i.asksCode || (i.briefing && !i.hasButtons)) return
        foot.addView(acts.flow(i.buttons.map { sideButton(i, it, tone) }), TodayLook.wide(Ui.dp(host, 10)))
    }

    /** Whether the box shows: a code card only while the laptop takes a code, and the briefing only when it has buttons. */
    private fun takesWords(i: TodayItem) = if (i.asksCode) i.typed else !i.briefing || i.hasButtons

    private fun sideButton(i: TodayItem, b: TodayLogic.Button, tone: TodayLook.Tone): View =
        acts.button(i, b, sideTone(tone), 16f * scale) { askFirst(i, it) }

    /** Side buttons are outlined in a quiet color, so one button leads. */
    private fun sideTone(t: TodayLook.Tone) = t.copy(word = if (dark) 0xFFDBE5E2.toInt() else TodayLook.QUIET_LIGHT)

    private fun nextUp(foot: LinearLayout) {
        val next = walk?.following?.let { tab.find(it) } ?: return
        foot.addView(Ui.text(host, "Next: ${next.title}", 16f * scale, quiet, maxLines = 1).apply { setPadding(0, Ui.dp(host, 10), 0, 0) })
    }

    private fun fact(text: String) = Ui.text(host, text, 16f * scale, quiet).apply { setPadding(0, Ui.dp(host, 8), 0, 0) }

    private fun linkRow(emoji: String, label: String, tone: TodayLook.Tone, go: () -> Unit): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 56)
        background = pal.rounded(tone.body, Ui.dpf(host, 16f))
        clipToOutline = true
        setPadding(Ui.dp(host, 14), Ui.dp(host, 8), Ui.dp(host, 14), Ui.dp(host, 8))
        isClickable = true
        isFocusable = true
        TodayLook.ripple(this)
        contentDescription = label
        ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
        setOnClickListener { go() }
        addView(Ui.text(host, emoji, 18f * scale, ink).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        addView(Ui.text(host, label, 17f * scale, ink, bold = true, maxLines = 3).apply { setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 8), 0) }, TodayLook.fill())
        addView(Ui.text(host, "›", 20f * scale, tone.word))
    }

    private fun md(text: String, sp: Float) = Ui.text(host, Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code,
        host.resources.displayMetrics.density), sp * scale, ink).apply {
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = android.text.method.LinkMovementMethod.getInstance()
    }

    /** The whole message behind the item, on its own screen. */
    private fun openMessage(i: TodayItem) {
        try {
            host.startActivity(Intent().setClassName(host, "app.pmosinbox.MailActivity").putExtra("key", i.message).putExtra("source", i.source))
        } catch (e: ActivityNotFoundException) {
            val url = i.json.optString("link")
            if (url.startsWith("https://")) host.openLink(url) else host.snack(tab.anchor, "The whole message isn't on the phone yet.")
        }
    }

    // --- typed and spoken words ---------------------------------------------------------------------------------------------------

    /** An answer where the card takes one. Everywhere else his words are an ask about this item, for a worker. */
    private fun composer(i: TodayItem): Composer {
        CardAnswers.guardBox(host, i.json, composers, secretBoxes)
        val c = composers.getOrPut(i.key) {
            Composer(host, "", if (i.asksCode) null else (if (i.inbox) "inbox:" else "today:") + i.key, withImages = i.typed && !i.asksCode) { text, images -> typed(i.key, text, images) }
        }
        c.hint = asking?.takeIf { it.first == i.key }?.second?.asks
            ?: if (i.typed) i.json.optJSONObject("composer")?.optString("hint")?.takeIf { it.isNotBlank() } ?: "Say or type what to do"
            else if (i.row.step) "Say or type what to do" else "Ask for more"
        return c
    }

    /** Buttons whose words are typed but not sent, so what he wrote for "Ask for a change" never goes as anything else. */
    private val parked = HashMap<String, TodayLogic.Button>()
    private fun park() { asking?.let { (k, b) -> if (composers[k]?.box?.text?.isNotBlank() == true) parked[k] = b } }

    private fun askFirst(i: TodayItem, b: TodayLogic.Button) {
        asking = i.key to b
        val c = composer(i)
        keyboard(c)   // the box itself asks the question
    }

    private fun keyboard(c: Composer) {
        c.box.post {
            c.box.requestFocus()
            (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? InputMethodManager)?.showSoftInput(c.box, 0)
        }
    }

    private fun typed(key: String, text: String, images: List<Attachments.Item>) {
        val i = item?.takeIf { it.key == key } ?: tab.find(key) ?: return
        val comp = composers[key]
        // A code typed as its window closed goes nowhere: not to CoS as words, and not back into the box.
        if (i.asksCode && !i.typed) {
            composers.remove(key)
            host.snack(tab.anchor, "The laptop stopped waiting for that, so nothing was sent.")
            build()
            return
        }
        val ask = asking?.takeIf { it.first == key && !i.asksCode }?.second
        val back = {
            comp?.restore(text, images)
            // The words come back with the button they were for (code review).
            if (ask != null) { if (item?.key == key) { asking = key to ask; composer(i) } else parked[key] = ask }
        }
        if (ask != null || !i.typed) {
            asking = null
            acts.run(i, ask ?: i.buttons.last(), text, back = back)
            return
        }
        val n = images.size
        val line = "Sending your answer" + (if (n > 0) " and $n image${if (n > 1) "s" else ""}" else "") + " to ${i.json.optString("workstream_name")}"
        tab.answers.send(i.json, JSONObject().put("text", text), line, "/api/inbox/answer", images = images,
            restore = back, accepted = { composers.remove(key) })
    }

    private companion object {
        // Not the composer: the list always carries it whole, and an older copy could show a box that has closed.
        val WHOLE_FIELDS = listOf("brief", "body", "details", "options", "situation", "note", "context")
    }
}
