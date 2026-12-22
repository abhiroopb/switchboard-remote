package app.pmosinbox

import android.animation.ValueAnimator
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject
import java.time.ZoneId

/**
 * The Today page (Switchboard 2.0.0, rt-624f8eaf02a3), design B of the redesign plan: Urgent, To do and To read as
 * colored sections with counts, the briefing under Urgent until he opens it, One by one through his steps, and a clear
 * page at the end. Abhi, Tue Dec 22 2026: "Just do it in one big build/change". It takes the Inbox's place while New
 * Today page is on in Settings, and the 1.9.4 Inbox comes back when it is off.
 *
 * The laptop decides what is here and where (GET /api/today). Answers go through CardAnswers, as in the old Inbox:
 * 4 seconds of Undo, the same retries, held on the phone while the laptop is away. The rules are in TodayLogic, the
 * look in TodayLook, an opened item in TodaySheet.
 */
class TodayTab(private val host: MainActivity) : Tab {

    /** Today, Later and Handled are three faces of one page: one live list, one sheet, one set of answers. */
    enum class Face(val title: String) { TODAY("Today"), LATER("Later"), HANDLED("Handled") }
    private var face = Face.TODAY
    private val laterLazy = lazy { LaterScreen(host, this) }
    private val handledLazy = lazy { HandledScreen(host, this) }
    /** The list version the Handled page was last asked for. */
    private var handledFor = ""
    private val stage = FrameLayout(host)
    /** The Later or Handled page, while it is the one showing. */
    private var other: View? = null

    private val pal = Palette(host)
    private val dark = TodayLook.dark(host)
    private val ink = if (dark) TodayLook.INK_DARK else TodayLook.INK_LIGHT
    private val quiet = if (dark) TodayLook.QUIET_DARK else TodayLook.QUIET_LIGHT
    private val scale get() = host.prefs.textPercent / 100f
    /** Large text: a row's button goes under its words, so neither is squeezed. */
    private val large get() = scale * host.resources.configuration.fontScale > 1.3f

    private val frame = FrameLayout(host)
    override val view: View get() = frame
    override val fullBleed get() = true   // it has its own title row, with the next event and the laptop's state

    private val list = Ui.vbox(host)
    private val scroller = ScrollView(host).apply { isFillViewport = true; addView(list) }
    private val swipe = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(pal.accent) }
    /** The header of the section in view, kept on top of the list. */
    private val pin = FrameLayout(host).apply { visibility = View.GONE }
    private val sub = Ui.text(host, "", 16f, quiet, maxLines = 2)
    private val title = Ui.text(host, "Today", 26f, ink, bold = true).apply { isAccessibilityHeading = true }
    private val jump = Ui.hbox(host)
    private val page = Ui.vbox(host)

    private var last: JSONObject? = null
    private var items: List<TodayItem> = emptyList()
    private var briefing: TodayItem? = null
    private var problem = ""
    private var savedOnly = false
    private var listAt = 0L
    /** How many were on the page at the last draw from the laptop, and whether the finish already played. */
    private var had = 0
    private var finished = false
    /** Briefings opened here: the strip leaves at once, and the laptop is told until it agrees. */
    private val opened = HashSet<String>()
    private val telling = HashSet<String>()
    /** Cards put off for 3 hours here, until the list moves them. */
    private val putOff = HashSet<String>()
    private var wanted: InboxTab.FromNotification? = null

    /** Each section on screen: its header, and its tier. */
    private val heads = ArrayList<Pair<View, TodayLogic.Tier>>()
    private var pinned: TodayLogic.Tier? = null

    private val poller = Poller(host, "today-poll", TodayApi.FEED, { fresh(it) }, { problem = it; drawState() })

    val answers = CardAnswers(host, object : CardAnswers.Screen {
        override val anchor: View get() = frame
        override val savedOnly get() = this@TodayTab.savedOnly
        override val offline get() = away
        override fun redraw() { last?.let { draw() } }
        override fun leave(key: String) = sheet.answered(key)
        override fun ask() = poller.now()
        override fun elsewhere(item: JSONObject) {
            if (sheet.walking) { host.snack(frame, InboxTab.ANSWERED); return }   // One by one goes on
            sheet.note(item.optString("key"), InboxTab.ANSWERED)
            sheet.open(items.firstOrNull { it.key == item.optString("key") } ?: TodayItem(item))
        }
        override fun refused(key: String) = sheet.forget(key)
        override fun undone(key: String) = sheet.undone(key)
        override fun taken() { if (!savedOnly && last != null) { settle(); draw() } }
    })

    private val sheet = TodaySheet(host, this)

    init {
        val bar = Ui.hbox(host).apply { setPadding(Ui.dp(host, 18), Ui.dp(host, 6), Ui.dp(host, 6), Ui.dp(host, 6)) }
        val words = if (large) Ui.vbox(host) else Ui.hbox(host)
        words.addView(title)
        words.addView(sub.apply { setPadding(if (large) 0 else Ui.dp(host, 10), 0, 0, 0) })
        bar.addView(words, TodayLook.fill())
        bar.addView(Ui.iconButton(host, R.drawable.ic_settings, "Files, refresh and settings") { v -> host.menu(v) }.apply {
            iconTint = Ui.tint(quiet) })
        page.addView(bar)
        stage.addView(swipe, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stage.addView(pin, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        jump.visibility = View.GONE
        page.addView(jump, TodayLook.wide())
        frame.addView(Ui.column(page, 720), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(sheet.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        swipe.setOnRefreshListener { poller.now() }
        // Another tab took the screen: its own rule for screenshots holds there. Leaving the app keeps the block on.
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = sheet.screen(true)
            override fun onViewDetachedFromWindow(v: View) = sheet.screen(false)
        })
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> follow() }
        scroller.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scroller.post { follow() } }
        list.addView(Ui.text(host, "Loading…", 16f, quiet).apply { setPadding(Ui.dp(host, 18), Ui.dp(host, 24), 0, 0) })
        host.onOutbox { answers.outboxMoved(); if (last != null) draw() else drawState() }
        host.window.decorView.post {
            if (last == null) saved()?.let { (at, json) -> savedOnly = true; listAt = at; take(json); draw() }
        }
    }

    // --- the tab ------------------------------------------------------------------------------------------------------

    private var showing = false

    override fun shown() = show(Face.TODAY)

    /** One of the three faces comes on screen. An item left open on another one closes, and its draft is kept. */
    fun show(f: Face) {
        if (f != face) {
            sheet.close()
            face = f
            title.text = f.title
            swipe.visibility = if (f == Face.TODAY) View.VISIBLE else View.GONE
            other?.let { stage.removeView(it) }
            other = when (f) { Face.TODAY -> null; Face.LATER -> laterLazy.value.view; Face.HANDLED -> handledLazy.value.view }
            other?.let { stage.addView(it, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
            if (last != null || f == Face.LATER) draw()
            follow()
        }
        if (f == Face.HANDLED) { handledFor = ""; handledLazy.value.reload() }
        showing = true
        poller.stop()
        poller.start()
        drawState()
        answers.shown()
        sheet.screen(true)
    }

    override fun hidden() {
        showing = false
        answers.hidden()
        poller.stop()
        if (handledLazy.isInitialized()) handledLazy.value.hidden()
    }
    override fun textSizeChanged() { if (last != null) draw(); sheet.redraw() }

    override fun refresh() {
        spin(true)
        frame.removeCallbacks(spinCap)
        frame.postDelayed(spinCap, Tab.SPIN_CAP_MS)
        poller.now()
        if (face == Face.HANDLED) handledLazy.value.reload()
    }
    private val spinCap = Runnable { spin(false) }
    /** The Handled page ends its own spinner, when its own answer comes. */
    private fun spin(on: Boolean) {
        swipe.isRefreshing = on && face == Face.TODAY
        if (laterLazy.isInitialized()) laterLazy.value.view.isRefreshing = on && face == Face.LATER
    }
    fun reload() = poller.now()
    fun destroy() { answers.destroy(); poller.stop(); sheet.close() }
    fun back(): Boolean = sheet.back()

    /** A tap on a notification, once the app is unlocked. It acts on the live list, never a saved one. */
    fun fromNotification(n: InboxTab.FromNotification) { wanted = n; poller.now() }

    private fun act(n: InboxTab.FromNotification) {
        if (n.key.isBlank()) return
        val pushed = TapTarget.clean(n.key)
        val key = if (pushed.isEmpty()) n.key
            else TapTarget.pick(items.map { TapTarget.Card(it.key, it.json.optString("task_id")) }, pushed) ?: pushed
        briefing?.takeIf { it.key == key && n.action == "open" }?.let { openBriefing(it); return }
        val item = items.firstOrNull { it.key == key } ?: items.firstOrNull { key in it.row.covers }
        if (item == null || item.row.key in answers.pending) { host.snack(frame, TapTarget.goneLine(pushed)); return }
        if (n.action != "later" && n.action != "choose") { sheet.open(item); return }
        val age = n.tap?.let { AnswerLogic.ageMs(it, SystemClock.elapsedRealtime(), CardAnswers.boot(host)) }
        val pick = AnswerLogic.pick(age, n.version, item.version, answers.waiting(item.key))
        val option = item.options.firstOrNull { it.optString("letter") == n.letter }
        when {
            pick == AnswerLogic.Pick.WAITING -> host.snack(frame, AnswerLogic.pickLine(pick))
            pick != AnswerLogic.Pick.SEND -> { sheet.open(item); host.snack(frame, AnswerLogic.pickLine(pick)) }
            n.action == "later" -> later(item)
            option == null -> { sheet.open(item); host.snack(frame, "That option changed. Look again.") }
            else -> n.tap?.let { answer(item, option, it) }
        }
    }

    // --- data -----------------------------------------------------------------------------------------------------------

    private fun fresh(json: JSONObject) {
        problem = ""
        spin(false)
        listAt = System.currentTimeMillis()
        // "Nothing new": the list on screen stands, and it is live again.
        if (json.optBoolean("unchanged")) {
            if (last != null && savedOnly) { savedOnly = false; draw() } else drawState()
        } else {
            savedOnly = false
            take(json)
            draw()
            save(json)
            val v = json.optString("version")
            if (face == Face.HANDLED && v != handledFor) {
                if (handledFor.isNotEmpty()) handledLazy.value.reload()   // something closed, or came back, under it
                handledFor = v
            }
        }
        sheet.reached()
        wanted?.let { w -> wanted = null; act(w) }
    }

    private fun take(json: JSONObject) {
        last = json
        items = TodayApi.list(json.optJSONArray("items")).map { TodayItem(it) }.filter { it.key.isNotEmpty() }
        briefing = json.optJSONObject("briefing")?.let { TodayItem(it) }?.takeIf { it.key.isNotEmpty() }
        json.optJSONArray("answers")?.let { jobs ->
            answers.jobClients = TodayApi.list(jobs).map { it.optString("client_id") }.filter { it.isNotEmpty() }.toSet() }
        putOff.retainAll(items.filter { it.row.tier in TodayLogic.PAGE }.map { it.key }.toSet())
        if (!savedOnly) { settle(); sweepDrafts() }
        briefing?.takeIf { it.key in opened }?.let { tellOpened(it) }   // opened with no laptop, or it missed the word
    }

    /** Only what is still open keeps an answer's local line: a card cleared here moves to Handled, and its line must end, or
     *  a new message in the same thread stays hidden under it (code review). */
    private fun settle() { answers.settle(items.filter { it.open }.flatMap { it.row.covers }.toSet(), own = true) }

    /** Drafts typed on items that have left the list. Both views' drafts, since only one view is ever made. */
    private fun sweepDrafts() {
        val keys = items.flatMap { it.row.covers }.toSet() + listOfNotNull(briefing?.key)
        for (k in host.prefs.draftKeys("inbox:") + host.prefs.draftKeys("today:")) {
            val key = k.substringAfter(':')
            if (key !in keys && !answers.waiting(key) && key != sheet.openKey) host.prefs.setDraft(k, "")
        }
    }

    /** Everything answered, held or put off from here, by any key it goes by. */
    private fun gone(): Set<String> = answers.pending.keys + host.outbox.heldCards().keys + putOff

    /** What a section shows right now. */
    fun live(tier: TodayLogic.Tier): List<TodayItem> {
        val by = items.associateBy { it.key }
        return TodayLogic.section(items.map { it.row }, tier, gone()).mapNotNull { by[it.key] }
    }

    /** His steps, in the order One by one goes through them. */
    fun steps(): List<TodayItem> = (live(TodayLogic.Tier.URGENT) + live(TodayLogic.Tier.TODO)).filter { it.row.step }

    fun find(key: String): TodayItem? = items.firstOrNull { it.key == key } ?: briefing?.takeIf { it.key == key }

    /** The open item that took this one's place: a new message in a thread gives its item a new key. */
    fun successor(key: String): TodayItem? = items.firstOrNull { it.open && it.key != key && key in it.row.covers }

    // --- drawing the page -------------------------------------------------------------------------------------------------

    val zone: ZoneId get() = ZoneId.systemDefault()
    /** The list has come at least once, saved or live. */
    val loaded: Boolean get() = last != null
    private val h24 get() = DateFormat.is24HourFormat(host)
    fun line(item: TodayItem): String = TodayLogic.line(item.row, System.currentTimeMillis(), zone, h24)

    private fun draw() {
        if (face == Face.LATER) laterLazy.value.draw()
        if (face == Face.HANDLED) handledLazy.value.draw()
        val json = last ?: return
        if (face != Face.TODAY) {   // the page itself is drawn, and its finish played, when he is back on it
            drawState()
            if (!savedOnly && showing) host.setBadge(MainActivity.TAB_INBOX, live(TodayLogic.Tier.URGENT).size + live(TodayLogic.Tier.TODO).size)
            sheet.follow()
            return
        }
        val y = scroller.scrollY
        val sections = TodayLogic.PAGE.map { it to live(it) }
        val left = sections.sumOf { it.second.size }
        val strip = briefing?.takeIf { it.key !in opened && it.key !in answers.pending }
        list.removeAllViews()
        heads.clear()
        list.alpha = if (savedOnly) 0.6f else 1f
        for (v in notes(json)) list.addView(v, TodayLook.wide())
        val urgent = sections.first().second.size
        if (strip != null && TodayLogic.stripAfter(urgent) == 0) list.addView(briefingStrip(strip), gap())
        for ((tier, rows) in sections) {
            if (rows.isNotEmpty()) list.addView(sectionView(tier, rows), gap())
            if (tier == TodayLogic.Tier.URGENT && strip != null && TodayLogic.stripAfter(urgent) == 1) list.addView(briefingStrip(strip), gap())
        }
        val finish = TodayLogic.finish(if (finished) 0 else had, left, !savedOnly && problem.isEmpty(), ValueAnimator.areAnimatorsEnabled())
        if (finish != TodayLogic.Finish.NONE) list.addView(clear(json, finish), TodayLook.wide())
        else if (left == 0) list.addView(Ui.text(host, "Nothing was here on your last visit.", 16f * scale, quiet).apply {
            setPadding(Ui.dp(host, 18), Ui.dp(host, 24), Ui.dp(host, 18), 0) })
        if (!savedOnly) { had = left; finished = left == 0 }
        list.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 24)))
        drawState()
        drawJump(sections.last().second.size)
        // Off screen the watch service keeps the number, and after a switch to the old Inbox this page must leave it be.
        if (!savedOnly && showing) host.setBadge(MainActivity.TAB_INBOX, urgent + sections[1].second.size)
        pinned = null
        scroller.post { scroller.scrollTo(0, y); follow() }
        sheet.follow()
    }

    fun gap() = TodayLook.wide().apply { bottomMargin = Ui.dp(host, 12) }

    /** The line beside the title: a problem first, then what waits on the phone, then the next thing in his day. */
    private fun drawState() {
        val held = host.outbox.headerCount()
        val next = last?.optJSONObject("next")
        val at = next?.let { TodayApi.time(it.optString("at")) } ?: 0L
        val text = when {
            held.isNotEmpty() -> "$held on the phone"
            problem.isNotEmpty() -> if (listAt > 0) "$problem List from ${TodayLogic.clock(listAt, zone, h24)}." else problem
            savedOnly -> "Refreshing the list from ${TodayLogic.clock(listAt, zone, h24)}"
            face == Face.TODAY && next != null && at > System.currentTimeMillis() ->
                "${next.optString("emoji")} ${next.optString("title")}, ${TodayLogic.clock(at, zone, h24)}".trim()
            else -> ""
        }
        title.textSize = 26f * scale
        sub.textSize = 16f * scale
        if (sub.text.toString() != text) sub.text = text
        sub.maxLines = if (problem.isNotEmpty()) 4 else 2
        if (held.isNotEmpty()) sub.setOnClickListener { OutboxSheet(host).show() } else { sub.setOnClickListener(null); sub.isClickable = false }
        sub.minHeight = if (held.isNotEmpty()) Ui.touch(host) else 0
        sub.gravity = Gravity.CENTER_VERTICAL
        if (problem.isNotEmpty()) spin(false)
    }

    fun notes(): List<View> = last?.let { notes(it) }.orEmpty()

    /** A plain line on an empty page. */
    fun plain(text: String): View = Ui.text(host, text, 16f * scale, quiet).apply {
        setPadding(Ui.dp(host, 18), Ui.dp(host, 24), Ui.dp(host, 18), Ui.dp(host, 8)) }

    /** Rows under a small heading, for Later (a month) and Handled (a day). A count of 0 shows none. */
    fun group(name: String, count: Int, tone: TodayLook.Tone, rows: List<View>): View = Ui.vbox(host).apply {
        addView(Ui.text(host, if (count > 0) "$name  $count" else name, 17f * scale, ink, bold = true).apply {
            isAccessibilityHeading = true
            if (count > 0) contentDescription = "$name, $count"
            setPadding(Ui.dp(host, 18), Ui.dp(host, 10), Ui.dp(host, 18), Ui.dp(host, 6))
        })
        addView(Ui.vbox(host).apply {
            setBackgroundColor(tone.body)
            setPadding(Ui.dp(host, 18), 0, Ui.dp(host, 12), 0)
            rows.forEachIndexed { i, r ->
                if (i > 0) addView(View(host).apply { setBackgroundColor(tone.line) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 1)))
                addView(r, TodayLook.wide())
            }
        }, TodayLook.wide())
    }

    /** Answers that wait on the phone, were refused, or are still being checked. */
    private fun notes(json: JSONObject): List<View> {
        val out = ArrayList<View>()
        fun note(text: String, bad: Boolean, tap: (() -> Unit)? = null) {
            out.add(Ui.text(host, text, 16f * scale, if (bad) pal.error else quiet).apply {
                setPadding(Ui.dp(host, 18), Ui.dp(host, 8), Ui.dp(host, 18), Ui.dp(host, 8))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                if (tap != null) { minHeight = Ui.touch(host); gravity = Gravity.CENTER_VERTICAL; TodayLook.ripple(this); setOnClickListener { tap() } }
            })
        }
        if (!savedOnly) for (j in TodayApi.list(json.optJSONArray("answers"))) if (j.optString("state") == "failed") note(TodayApi.said(j), true)
        for (p in answers.pending.values) if (p.checking) note(p.text(), false)
        for (h in host.outbox.heldCards().values) if (h.state != OutboxLogic.SENT)
            note("Held on the phone: ${h.title}. It sends when the laptop is back.", false) { OutboxSheet(host).show() }
        return out
    }

    private fun headView(tier: TodayLogic.Tier, n: Int, forPin: Boolean = false): View {
        val tone = TodayLook.tone(tier, dark)
        return Ui.hbox(host).apply {
            setBackgroundColor(tone.head)
            minimumHeight = Ui.dp(host, 48)
            setPadding(Ui.dp(host, 18), Ui.dp(host, 6), Ui.dp(host, 10), Ui.dp(host, 6))
            addView(Ui.text(host, tier.emoji, 19f * scale, tone.onHead).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            addView(Ui.text(host, "${tier.title}  $n", 19f * scale, tone.onHead, bold = true).apply {
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(Ui.dp(host, 10), 0, Ui.dp(host, 8), 0)
                contentDescription = "${tier.title}, $n"
                isAccessibilityHeading = true
            }, TodayLook.fill())
            if (tier == TodayLogic.Tier.TODO && steps().size > 1) addView(TodayLook.button(host, "One by one ›",
                TodayLook.Tone(tone.onHead, tone.head, tone.head, tone.onHead, tone.line), filled = true, sp = 16f * scale) { oneByOne() }.apply {
                contentDescription = "One by one, through your ${steps().size} steps"
            }, TodayLook.wrap())
            if (forPin) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    private fun sectionView(tier: TodayLogic.Tier, rows: List<TodayItem>): View {
        val tone = TodayLook.tone(tier, dark)
        val box = Ui.vbox(host)
        val head = headView(tier, rows.size)
        heads.add(head to tier)
        box.addView(head, TodayLook.wide())
        val body = Ui.vbox(host).apply { setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 12), 0) }
        if (tier == TodayLogic.Tier.READ) body.addView(Ui.text(host, "Nothing here needs an answer", 16f * scale, quiet).apply {
            setPadding(0, Ui.dp(host, 10), 0, Ui.dp(host, 2)) })
        rows.forEachIndexed { i, item ->
            if (i > 0) body.addView(View(host).apply { setBackgroundColor(tone.line) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 1)))
            body.addView(rowView(item, tone), TodayLook.wide())
        }
        // The colored edge runs down the whole section, so its end is as clear as its start.
        box.addView(LinearLayout(host).apply {
            setBackgroundColor(tone.body)
            addView(View(host).apply { setBackgroundColor(tone.head) }, LinearLayout.LayoutParams(Ui.dp(host, 8), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(body, TodayLook.fill())
        }, TodayLook.wide())
        return box
    }

    /** One item. `act` is a button of its own (Handled); without it the button opens the item, as the row does. */
    fun rowView(item: TodayItem, tone: TodayLook.Tone, under: String = line(item), act: View? = null): View {
        val r = item.row
        val row = Ui.hbox(host).apply {
            minimumHeight = Ui.dp(host, 74)
            setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 8))
            setBackgroundColor(tone.body)
            isClickable = true
            isFocusable = true
            TodayLook.ripple(this)
            contentDescription = TodayLogic.spoken(r, under)
            setOnClickListener { sheet.open(item) }
        }
        val words = Ui.vbox(host).apply {
            setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 10), 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(Ui.text(host, r.title, 17.5f * scale, ink, bold = true, maxLines = if (large) 5 else 3))
            if (under.isNotBlank()) addView(Ui.text(host, under, 16f * scale, quiet, maxLines = if (large) 4 else 2).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        }
        // The row and its button open the same item, so a screen reader meets it once.
        val button = act ?: TodayLook.button(host, TodayLogic.button(r), tone, filled = r.tier == TodayLogic.Tier.URGENT, sp = 16f * scale) { sheet.open(item) }
            .apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        row.addView(TodayLook.icon(host, item.emoji, TodayLook.shape(r.tier), tone.head))
        if (large) words.addView(button, TodayLook.wrap().apply { topMargin = Ui.dp(host, 8) })
        row.addView(words, TodayLook.fill())
        if (!large) row.addView(button, TodayLook.wrap())
        val pics = if (r.step) thumbs(item) else null
        val whole = if (pics == null) row else Ui.vbox(host).apply { addView(row, TodayLook.wide()); addView(pics, TodayLook.wide().apply { bottomMargin = Ui.dp(host, 10) }) }
        if (r.step || r.tier == TodayLogic.Tier.HANDLED) return whole
        // Only to read: a swipe is Got it too, and a screen reader gets it as an action.
        ViewCompat.addAccessibilityAction(row, "Got it") { _, _ -> gotIt(item); true }
        val go = { gotIt(item) }
        return SwipeRow(host, whole, "Got it", R.drawable.ic_check, tone.head to tone.onHead, "Got it", R.drawable.ic_check,
            tone.head to tone.onHead, go, go)
    }

    /** The pictures to choose from, right on the page. A tap on one opens it large. */
    private fun thumbs(item: TodayItem): View? =
        item.media.filter { it.thumb.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { CardMedia.strip(host, pal, it, scale) }

    private fun briefingStrip(item: TodayItem): View {
        val tone = TodayLook.brief(dark)
        val evening = TodayLogic.evening(item.title)
        val under = item.brief?.summary.orEmpty().ifBlank { item.json.optString("situation") }.ifBlank { item.json.optString("summary") }
            .replace("**", "").lineSequence().firstOrNull().orEmpty().takeIf { it != item.title }.orEmpty()
        val row = if (large) Ui.vbox(host) else Ui.hbox(host)
        val icon = TodayLook.icon(host, if (evening) "🌙" else "☀️", TodayLook.Shape.SUN, tone.head)
        val words = Ui.vbox(host).apply {
            setPadding(if (large) 0 else Ui.dp(host, 12), if (large) Ui.dp(host, 6) else 0, Ui.dp(host, 10), 0)
            addView(Ui.text(host, item.title, 17.5f * scale, ink, bold = true, maxLines = 3))
            if (under.isNotBlank()) addView(Ui.text(host, under, 16f * scale, quiet, maxLines = 2))
        }
        val button = TodayLook.button(host, "Open", tone, filled = true, sp = 16f * scale) { openBriefing(item) }
            .apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        row.addView(icon)
        row.addView(words, if (large) TodayLook.wide() else TodayLook.fill())
        row.addView(button, TodayLook.wrap().apply { if (large) topMargin = Ui.dp(host, 8) })
        return LinearLayout(host).apply {
            setBackgroundColor(tone.body)
            isClickable = true
            isFocusable = true
            TodayLook.ripple(this)
            contentDescription = "${item.title}. $under"
            setOnClickListener { openBriefing(item) }
            addView(View(host).apply { setBackgroundColor(tone.head) }, LinearLayout.LayoutParams(Ui.dp(host, 8), ViewGroup.LayoutParams.MATCH_PARENT))
            addView(row.apply {
                minimumHeight = Ui.dp(host, 72)
                setPadding(Ui.dp(host, 12), Ui.dp(host, 8), Ui.dp(host, 12), Ui.dp(host, 8))
            }, TodayLook.fill())
        }
    }

    /** The page with nothing left on it. */
    private fun clear(json: JSONObject, how: TodayLogic.Finish): View {
        val box = Ui.vbox(host)
        for (tier in TodayLogic.PAGE) {
            val tone = TodayLook.tone(tier, dark)
            box.addView(Ui.hbox(host).apply {
                minimumHeight = Ui.dp(host, 56)
                contentDescription = "${tier.title}, clear"
                addView(View(host).apply { setBackgroundColor(tone.head) }, LinearLayout.LayoutParams(Ui.dp(host, 8), ViewGroup.LayoutParams.MATCH_PARENT))
                addView(Ui.text(host, "${tier.emoji}  ${tier.title}", 17f * scale, ink, bold = true).apply { setPadding(Ui.dp(host, 18), 0, 0, 0) }, TodayLook.fill())
                addView(Ui.text(host, "✓ Clear", 16f * scale, if (dark) tone.head else tone.word, bold = true).apply { setPadding(0, 0, Ui.dp(host, 18), 0) })
            }, gap())
        }
        val next = json.optJSONObject("next")
        val hill = Ui.text(host, "⛰️", 72f, ink).apply { gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val done = Ui.vbox(host, 24, 0).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(paddingLeft, Ui.dp(host, 48), paddingRight, Ui.dp(host, 24))
            addView(hill)
            addView(Ui.text(host, "Page clear", 32f * scale, ink, bold = true).apply {
                gravity = Gravity.CENTER; setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 6))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
            addView(Ui.text(host, TodayLogic.nextLine(next?.optString("title").orEmpty(), TodayApi.time(next?.optString("at").orEmpty()),
                System.currentTimeMillis(), zone, h24), 17f * scale, quiet).apply { gravity = Gravity.CENTER })
        }
        box.addView(done, TodayLook.wide())
        // One small rise and a soft tick, once, and neither when the phone's animations are off.
        if (how == TodayLogic.Finish.CELEBRATE) {
            hill.scaleX = 0.6f; hill.scaleY = 0.6f; hill.translationY = Ui.dpf(host, 24f); hill.alpha = 0f
            hill.animate().scaleX(1f).scaleY(1f).translationY(0f).alpha(1f).setDuration(420)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
            frame.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        return box
    }

    // --- the header in view, and the jump to To read ----------------------------------------------------------------------

    private fun top(v: View): Int { var y = 0; var p: View? = v; while (p != null && p !== list) { y += p.top; p = p.parent as? View }; return y }

    private fun follow() {
        if (face != Face.TODAY) { pin.visibility = View.GONE; pinned = null; jump.visibility = View.GONE; return }
        val y = scroller.scrollY
        val at = heads.lastOrNull { top(it.first) < y }
        val end = at?.let { top(it.first) + ((it.first.parent as? View)?.height ?: 0) } ?: 0
        if (at == null || y >= end) { pin.visibility = View.GONE; pinned = null }
        else {
            if (pinned != at.second) {
                pin.removeAllViews()
                pin.addView(headView(at.second, live(at.second).size, forPin = true))
                pinned = at.second
            }
            pin.visibility = View.VISIBLE
            // The next section pushes it off the top.
            pin.translationY = minOf(0, end - y - at.first.height).toFloat()
        }
        val read = heads.firstOrNull { it.second == TodayLogic.Tier.READ }
        val seen = read == null || top(read.first) < y + scroller.height - Ui.dp(host, 24)
        val want = if (seen) View.GONE else View.VISIBLE
        if (jump.visibility != want) jump.visibility = want
    }

    private fun drawJump(n: Int) {
        val tone = TodayLook.tone(TodayLogic.Tier.READ, dark)
        jump.removeAllViews()
        jump.setBackgroundColor(tone.body)
        jump.minimumHeight = Ui.dp(host, 52)
        jump.setPadding(Ui.dp(host, 18), Ui.dp(host, 4), Ui.dp(host, 18), Ui.dp(host, 4))
        jump.addView(Ui.text(host, "📖  $n to read", 16f * scale, ink, bold = true), TodayLook.fill())
        jump.addView(Ui.text(host, "Jump ↓", 16f * scale, tone.word, bold = true))
        jump.contentDescription = "$n to read. Jump to them"
        TodayLook.ripple(jump)
        jump.setOnClickListener {
            val to = heads.firstOrNull { it.second == TodayLogic.Tier.READ }?.first ?: return@setOnClickListener
            if (ValueAnimator.areAnimatorsEnabled()) scroller.smoothScrollTo(0, top(to)) else scroller.scrollTo(0, top(to))
            to.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }
        if (jump.visibility == View.VISIBLE && n == 0) jump.visibility = View.GONE
    }

    // --- acting --------------------------------------------------------------------------------------------------------------

    private fun oneByOne() {
        val keys = steps().map { it.key }
        if (keys.isNotEmpty()) sheet.walk(TodayLogic.Walk(keys))
    }

    /** One of the card's options. */
    fun answer(item: TodayItem, o: JSONObject, tap: AnswerLogic.Tap) {
        val label = o.optString("label").ifBlank { o.optString("letter") }
        val line = if (item.kind == "reminder") "$label…" else "Sending to ${item.json.optString("workstream_name")}: $label"
        answers.send(item.json, JSONObject().put("letter", o.optString("letter")), line, "/api/inbox/answer", tap = tap)
    }

    /** One of the card's own actions (Done, Do it for me, Not needed). */
    fun action(item: TodayItem, a: JSONObject, tap: AnswerLogic.Tap) {
        val id = a.optString("id")
        if (id == "snooze" || id == "later_v7") { later(item); return }
        answers.send(item.json, JSONObject().put("action", id),
            InboxTabs.sendLine(id, a.optString("label"), item.title.take(90), item.kind, item.json.optString("workstream_name")),
            "/api/inbox/act", tap = tap)
    }

    /** Got it on something that was only to read. It covers every report the card stands for, so it goes by the Today
     *  route. */
    fun gotIt(item: TodayItem) {
        if (item.asksWho) {   // a swipe can't say whether it was him
            draw()
            sheet.open(item)
            host.snack(frame, "This one needs an answer: was it you, or not?")
            return
        }
        answers.send(item.json, item.clearBody(), "Got it: ${item.title.take(80)}", TodayApi.CLEAR)
    }

    private fun openBriefing(item: TodayItem) {
        opened.add(item.key)
        sheet.open(item)
        draw()
        tellOpened(item)
    }

    /** Opening the briefing is what finishes it. Said quietly, and again at the next list if it didn't get through. */
    private fun tellOpened(item: TodayItem) {
        if (savedOnly || !telling.add(item.key)) return
        Thread {
            val ok = try {
                host.api.postJson(TodayApi.CLEAR, item.clearBody().put("client_id", newId()), timeoutS = 20).first in 200..299
            } catch (e: Exception) { false }
            host.runOnUiThread { if (!ok) telling.remove(item.key) }
        }.start()
    }

    /** Off the page for 3 hours, as the old Inbox's Later. */
    fun later(item: TodayItem) {
        if (savedOnly && !away) { host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }
        if (answers.waiting(item.key)) { host.snack(frame, AnswerLogic.pickLine(AnswerLogic.Pick.WAITING)); return }
        putOff.add(item.key)
        sheet.answered(item.key)
        draw()
        swipePost(item, "later") { code, json ->
            if (code !in 200..299) {
                putOff.remove(item.key)
                draw()
                host.snack(frame, TodayApi.said(json).ifBlank { if (code == 0) "Could not reach the laptop. It is still here." else "That one changed. Look again." })
            } else host.snackAction(frame, TodayApi.said(json).ifBlank { "Back in 3 hours, with a new notification." }, "Undo", 6000) {
                swipePost(item, "undo") { c, _ ->
                    if (c in 200..299) { putOff.remove(item.key); sheet.undone(item.key); draw() }
                    else host.snack(frame, if (c == 0) "Could not reach the laptop to undo." else "Could not undo: that one changed.")
                }
            }
        }
    }

    private fun swipePost(item: TodayItem, action: String, then: (Int, JSONObject) -> Unit) {
        val body = JSONObject().put("key", item.key).put("version", item.version).put("action", action)
        Thread {
            val (code, json) = try { host.api.postJson("/api/inbox/swipe", body, timeoutS = 20) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread { then(code, json); poller.now() }
        }.start()
    }

    /** Done on a step the Inbox's routes don't know (a message, an alert, a trip step). */
    fun done(item: TodayItem) {
        answers.send(item.json, item.clearBody(), "Done: ${item.title.take(80)}", TodayApi.CLEAR)
    }

    /** Opens any item in the sheet, one from the Handled screen included. */
    fun openItem(item: TodayItem) = sheet.open(item)

    fun ask() = poller.now()
    /** The last request got no answer: what he does now is held or tried, never told to wait for the list. */
    val away: Boolean get() = problem.isNotEmpty() && problem != Poller.RECONNECTING
    val anchor: View get() = frame
    /** The page under an open item, hidden from a screen reader while one is open. */
    val pageBehind: View get() = page
    val onlySaved: Boolean get() = savedOnly

    // --- the last list, on the phone ------------------------------------------------------------------------------------------

    private var savedVersion = ""
    private var savedAt = 0L

    private fun saved(): Pair<Long, JSONObject>? {
        val f = java.io.File(host.filesDir, TodayApi.FILE)
        if (!f.isFile || !host.prefs.paired) return null
        val got = try { InboxCache.decode(f.readText(), System.currentTimeMillis())?.let { it.first to JSONObject(it.second) } } catch (e: Exception) { null }
        if (got == null) f.delete()
        return got
    }

    private fun save(json: JSONObject) {
        val v = json.optString("version")
        val now = System.currentTimeMillis()
        if (v.isEmpty() || (v == savedVersion && now - savedAt < 60_000)) return
        savedVersion = v
        savedAt = now
        val text = InboxCache.encode(now, json.toString())
        val dir = host.filesDir
        SAVER.execute {
            try {
                val tmp = java.io.File(dir, TodayApi.FILE + ".tmp")
                tmp.writeText(text)
                val file = java.io.File(dir, TodayApi.FILE)
                if (!host.prefs.paired || !tmp.renameTo(file)) tmp.delete()
                if (!host.prefs.paired) file.delete()   // a Forget between the check and the rename
            } catch (e: Exception) { }
        }
    }

    /** Later and Handled in the bottom bar. They stand on the one Today page, which is made only when one is opened. */
    class FaceTab(private val today: () -> TodayTab, private val face: Face) : Tab {
        override val view: View get() = today().view
        override val fullBleed get() = true
        override fun shown() = today().show(face)
        override fun hidden() = today().hidden()
        override fun refresh() = today().refresh()
        override fun reconnect() = today().reload()
        fun back(): Boolean = today().back()
    }

    companion object {
        private val SAVER = java.util.concurrent.Executors.newSingleThreadExecutor()
        fun newId(): String = java.util.UUID.randomUUID().toString().replace("-", "")
    }
}
