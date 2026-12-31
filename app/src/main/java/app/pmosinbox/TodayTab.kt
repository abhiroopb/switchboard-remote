package app.pmosinbox

import android.animation.ValueAnimator
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.text.format.DateUtils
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

    /** Today, Handled and Later are three faces of one page: one live list, one sheet, one set of answers. */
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
    private val skin = TodayLook.skin(dark)
    private val ink = skin.ink
    private val quiet = skin.quiet
    /** Where words on the page start: just inside a card's corner. */
    private val edge = Ui.dp(host, skin.margin + 4)
    private val scale get() = host.prefs.textPercent / 100f
    /** Large text: a row's button goes under its words, so neither is squeezed. */
    private val large get() = scale * host.resources.configuration.fontScale > 1.3f

    private val frame = FrameLayout(host)
    override val view: View get() = frame
    override val fullBleed get() = true   // it has its own title row, with the next event and the laptop's state

    private val list = Ui.vbox(host)
    /** While his finger is on the list, or it still moves, it is not drawn again: the row under it would go, and his tap with it. */
    private val scroller = SteadyScroll(host) { draw() }.apply { isFillViewport = true; addView(list) }
    private val swipe = SwipeRefreshLayout(host).apply { addView(scroller); setColorSchemeColors(pal.accent) }
    /** The header of the section in view, kept on top of the list. */
    private val pin = FrameLayout(host).apply { visibility = View.GONE }
    private val sub = Ui.text(host, "", 15f, quiet, maxLines = 2)
    private val title = Ui.text(host, "Today", TITLE, ink, bold = true).apply { isAccessibilityHeading = true }
    private val jump = Ui.hbox(host)
    private val page = Ui.vbox(host)

    private var last: JSONObject? = null
    private var items: List<TodayItem> = emptyList()
    /** The laptop's own rows, before any he just dated is moved (SetDate). */
    private var sent: List<TodayItem> = emptyList()
    private var briefing: TodayItem? = null
    /** What the laptop says didn't go through, and its one line about nudges. */
    private var errors: List<CardRules.Fault> = emptyList()
    private var nudges = ""
    /** Whole cards, emails and pictures, fetched as the list comes and kept on the phone. */
    val keeper = CardKeeper(host) { sheet.kept(it) }
    private var problem = ""
    private var savedOnly = false
    private var listAt = 0L
    private var liveAt = 0L     // when the laptop last answered
    private var heardAt = 0L    // the same, on the clock that never jumps
    private var hiddenAt = 0L   // when the page last left the screen
    /** How many were on the page at the last draw from the laptop, and whether the finish already played. */
    private var had = 0
    private var finished = false
    /** Briefings opened here: the strip leaves at once, and the laptop is told until it agrees. */
    private val opened = HashSet<String>()
    private val telling = HashSet<String>()
    private var wanted: InboxTab.FromNotification? = null

    /** Each section on screen: its header, and its tier. */
    private val heads = ArrayList<Pair<View, TodayLogic.Tier>>()
    private var pinned: TodayLogic.Tier? = null

    private val poller = Poller(host, "today-poll", TodayApi.FEED, { fresh(it) }, { problem = it; drawState(); sheet.remark(); host.alerts.trouble(it) },
        onGone = { host.todayGone() }, have = { host.fetchedToday() ?: last?.optString("tag").orEmpty() })

    val answers: CardAnswers = CardAnswers(host, object : CardAnswers.Screen {
        override val anchor: View get() = frame
        override val savedOnly get() = this@TodayTab.savedOnly
        override val offline get() = away
        override fun redraw() { last?.let { draw() } }
        override fun leave(key: String) {
            sheet.answered(key, stays = answers.pending[key]?.let { !it.closes && !it.hands } == true)
            if (pageOpen && answers.pending[key]?.closes != false) briefingPage.left(key)
        }
        override fun ask() = poller.now()
        override fun elsewhere(item: JSONObject) {
            if (sheet.walking) { host.snack(frame, InboxTab.ANSWERED); return }   // One by one goes on
            sheet.note(item.optString("key"), InboxTab.ANSWERED)
            sheet.open(items.firstOrNull { it.key == item.optString("key") } ?: TodayItem(item))
        }
        override fun refused(key: String) { sheet.forget(key); if (pageOpen) briefingPage.cameBack(key) }
        override fun undone(key: String) { sheet.undone(key); if (pageOpen) briefingPage.cameBack(key) }
        override fun taken() { if (!savedOnly && last != null) { settle(); draw() } }
    })

    private val sheet = TodaySheet(host, this)
    /** "Evening briefing · 9 highlights", under the title until he has opened it. */
    private val pageLine = Ui.text(host, "", 15f, quiet, bold = true)
    private var pageLineKey = ""

    init {
        val bar = Ui.hbox(host).apply { setPadding(edge, Ui.dp(host, 12), Ui.dp(host, 8), Ui.dp(host, 12)) }
        val words = Ui.vbox(host)
        words.addView(title.apply { includeFontPadding = false; typeface = TodayLook.face(host, 700) })
        words.addView(sub.apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
        words.addView(pageLine.apply { visibility = View.GONE })
        bar.gravity = Gravity.TOP
        bar.addView(words, TodayLook.fill())
        bar.addView(Ui.iconButton(host, R.drawable.ic_settings, "Files, refresh and settings") { v -> host.menu(v) }.apply {
            iconTint = Ui.tint(quiet); translationY = -Ui.dpf(host, 6f) })   // level with the title
        page.addView(bar)
        stage.addView(swipe, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stage.addView(pin, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        page.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        jump.visibility = View.GONE
        page.addView(jump, TodayLook.wide())
        frame.addView(Ui.column(page, 720), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(sheet.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        swipe.setOnRefreshListener { poller.now() }
        frame.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = sheet.screen(true)
            override fun onViewDetachedFromWindow(v: View) = sheet.screen(false)
        })
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> follow() }
        scroller.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scroller.post { follow() } }
        list.addView(Ui.text(host, "Loading…", 16f, quiet).apply { setPadding(edge, Ui.dp(host, 24), 0, 0) })
        host.onOutbox { answers.outboxMoved(); if (last != null) draw() else drawState() }
    }

    /** The list from last time, once the page is on screen and only when nothing newer came first. */
    private val loadSaved = Runnable {
        if (last == null && !host.isLocked) saved()?.let { (at, json) -> savedOnly = true; listAt = at; take(json); draw(); host.alerts.moved() }
    }

    // --- the tab ------------------------------------------------------------------------------------------------------

    private var showing = false
    private var askedEarly = false

    /** The first request of an open, sent before the rest of the app is built. `show` follows in the same step, so the
     *  answer always finds the page on screen. */
    fun askEarly() { askedEarly = true; poller.start() }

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
        if (f == Face.HANDLED) { handledFor = ""; handledLazy.value.shown() }
        showing = true
        if (!askedEarly) { poller.stop(); poller.start() }
        askedEarly = false
        if (last == null) host.window.decorView.post(loadSaved)
        // Back after a while: what is here may be settled by now, so its buttons wait for the laptop (rt-b3aebf1cc019).
        if (last != null && FirstLogic.away(hiddenAt, System.currentTimeMillis())) {
            if (!savedOnly) listAt = hiddenAt
            savedOnly = true
            host.alerts.drop()   // read before he left
            problem = ""   // from before he left: it would let a tap through as "held" (reviews). The poll says it again.
            draw()
        } else drawState()
        hiddenAt = 0L
        answers.shown()
        sheet.screen(true)
    }

    override fun hidden() {
        sheet.pauseDraftDetails()
        if (showing) hiddenAt = System.currentTimeMillis()
        showing = false
        scroller.rest()
        answers.hidden()
        poller.stop()
        if (handledLazy.isInitialized()) handledLazy.value.hidden()
    }
    override fun textSizeChanged() { if (last != null) draw() else { noList = ""; drawNoList() }; if (pageOpen) briefingPage.redraw(); sheet.redraw() }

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
    fun back(): Boolean = sheet.back() || pageOpen && briefingPage.back()

    /** A tap on a notification, once the app is unlocked. It acts on the live list, never a saved one. */
    fun fromNotification(n: InboxTab.FromNotification) { wanted = n; poller.now() }
    /** The tap this page never got to act on, for the Inbox that stands in for it. Handed over once. */
    fun handOver(): InboxTab.FromNotification? = wanted.also { wanted = null }

    /** Opens the card one alert is about (AlertScreen). A saved list will do: opening changes nothing on the laptop, and
     *  the sheet's buttons wait for the live one. Only the list sent after the tap may say that a card is not there. */
    fun seek(a: Alert): AlertTap.Found {
        if (last == null) return AlertTap.Found.UNKNOWN
        // Its own page first. With none, this runs again and finds its card, or says it is gone.
        if (a.key.startsWith(BriefingLogic.ALERT) && a.key !in noPage) { openPage(a.key) { host.alerts.open(a) }; return AlertTap.Found.OPENED }
        briefing?.takeIf { it.key == a.key }?.let { openBriefing(it); return AlertTap.Found.OPENED }
        val key = TapTarget.find(items.map { TapTarget.Card(it.key, it.json.optString("task_id"), it.json.optString("todo_id"),
            it.kind, it.row.covers, AlertScreen.closedAt(it.json)) }, a)
        val settles = AlertTap.settles(savedOnly, heardAt, host.alerts.since)
        val item = items.firstOrNull { it.key == key && (settles || !AlertTap.wide(a)) }
            ?: return if (settles) AlertTap.Found.ABSENT else AlertTap.Found.UNKNOWN
        if (item.row.key in answers.pending || ActionSheet.hides(item)) return AlertTap.Found.ANSWERED
        sheet.open(item)
        return AlertTap.Found.OPENED
    }

    private fun act(n: InboxTab.FromNotification) {
        if (n.key.isBlank()) return
        val pushed = TapTarget.clean(n.key)
        val key = if (pushed.isEmpty()) n.key
            else TapTarget.pick(items.map { TapTarget.Card(it.key, it.json.optString("task_id")) }, pushed) ?: pushed
        briefing?.takeIf { it.key == key && n.action == "open" }?.let { openBriefing(it); return }
        val item = items.firstOrNull { it.key == key } ?: items.firstOrNull { key in it.row.covers }
        if (item == null || item.row.key in answers.pending || ActionSheet.hides(item)) {
            if (n.alert != null) host.alerts.open(n.alert) else host.snack(frame, TapTarget.goneLine(pushed))
            return
        }
        if (n.action != "later" && n.action != "choose") { sheet.open(item); return }
        val age = n.tap?.let { AnswerLogic.ageMs(it, SystemClock.elapsedRealtime(), CardAnswers.boot(host)) }
        val pick = AnswerLogic.pick(age, n.version, item.version, answers.waiting(item.key))
        val option = item.options.firstOrNull { it.optString("letter") == n.letter }
        when {
            pick == AnswerLogic.Pick.WAITING -> host.snack(frame, AnswerLogic.pickLine(pick))
            pick != AnswerLogic.Pick.SEND -> { sheet.open(item); host.snack(frame, AnswerLogic.pickLine(pick)) }
            n.action == "later" -> threeHours(item)     // the button on the alert says "Later 3h"
            option == null -> { sheet.open(item); host.snack(frame, "That option changed. Look again.") }
            else -> n.tap?.let { answer(item, option, it) }
        }
    }

    // --- data -----------------------------------------------------------------------------------------------------------

    private fun fresh(json: JSONObject) {
        // Nothing new since a list that is no longer the one here: ask for the whole one.
        if (json.has("tag") && json.optBoolean("unchanged") && json.optString("tag") != last?.optString("tag")) { last?.remove("tag"); poller.now(); return }
        val was = problem
        problem = ""
        spin(false)
        listAt = System.currentTimeMillis()
        liveAt = listAt
        heardAt = SystemClock.elapsedRealtime()
        // "Nothing new": the list on screen stands, and it is live again.
        if (json.optBoolean("unchanged")) {
            val still = FirstLogic.saved(unchanged = true, here = last?.optBoolean("stale") == true, sent = false)
            if (still) listAt = TodayApi.time(last?.optString("stale_at").orEmpty()).takeIf { it > 0 } ?: listAt
            if (last != null && (savedOnly != still || was.isNotEmpty())) {
                savedOnly = still
                if (!still) { settle(); sweepDrafts(); keeper.follow(items, fresh = true) }
                if (still || was.isNotEmpty() || !undim()) draw()
            } else { drawState(); FirstScreen.mark(list, "list saved=$savedOnly") }
            if (face == Face.HANDLED && handledFor.isEmpty()) handledFor = json.optString("version")
            if (!savedOnly) briefing?.takeIf { it.key in opened }?.let { tellOpened(it) }   // opened on the saved copy (code review)
        } else {
            // The laptop's own list is out of date (its rebuild is running): it draws, and its buttons wait for the next.
            savedOnly = FirstLogic.saved(unchanged = false, here = false, sent = json.optBoolean("stale"))
            if (savedOnly) TodayApi.time(json.optString("stale_at")).takeIf { it > 0 }?.let { listAt = it }
            val changed = json.optString("version") != last?.optString("version") ||
                json.optString("tag") != last?.optString("tag")
            take(json)
            draw(changedList = !savedOnly && changed)
            save(json)
            val v = json.optString("version")
            if (face == Face.HANDLED && v != handledFor) {
                if (handledFor.isNotEmpty()) handledLazy.value.reload()   // something closed, or came back, under it
                handledFor = v
            }
        }
        sheet.reached()
        if (!savedOnly) wanted?.let { w -> wanted = null; act(w) }
        host.alerts.moved()
    }

    /** The list fetched while the app lock was up (FirstScreen): newer than the saved one, and still only a saved one. */
    fun offer(json: JSONObject, asked: Long, at: Long) {
        if (!FirstLogic.newer(asked, liveAt) || json.optString("version").isEmpty()) return
        savedOnly = true
        problem = ""   // the laptop just answered, so nothing is held for being out of reach (reviews)
        listAt = at
        take(json)
        draw()
        save(json)
        host.alerts.moved()
    }

    private fun take(json: JSONObject) {
        last = json
        DayPicker.again = TodayApi.list(json.optJSONArray("later_days")).map { DateLogic.Day(it.optString("label"), it.optString("date"), it.optString("tier"), it.optString("heading")) }
            .filter { it.label.isNotBlank() }
        val rows = TodayApi.list(json.optJSONArray("items"))
        // One card that names its choices means the laptop does so for all: a card without them then allows none.
        if (rows.any(TodayItem::says)) rows.forEach { it.put(TodayItem.KNOWS, true) }
        putOff.retainAll(rows.filter { it.optString("tier") != "later" }.map { it.optString("key") }.toSet())
        sent = rows.map { TodayItem(it) }.filter { it.key.isNotEmpty() }
        items = setDate.placed(sent)
        MailBars.keep(items)
        json.optJSONObject("briefing_line")?.let { noPage.remove(it.optString("key")) }      // it has its page by now
        errors = CardRules.faults(json)
        if (!savedOnly) errorsGone.retainAll(errors.map { it.key }.toSet())      // the same one again later is a new one
        nudges = CardRules.nudgesLine(json.optJSONObject("nudges_line"))
        keeper.follow(items, fresh = !savedOnly)
        briefing = json.optJSONObject("briefing")?.let { TodayItem(it) }?.takeIf { it.key.isNotEmpty() }
        json.optJSONArray("answers")?.let { jobs ->
            answers.jobClients = TodayApi.list(jobs).map { it.optString("client_id") }.filter { it.isNotEmpty() }.toSet() }
        if (!savedOnly) { settle(); sweepDrafts() }
        briefing?.takeIf { it.key in opened }?.let { tellOpened(it) }   // opened with no laptop, or it missed the word
    }

    /** Only what is still open keeps an answer's local line: a card cleared here moves to Handled, and its line must end, or
     *  a new message in the same thread stays hidden under it (code review). */
    private fun settle() { answers.settle(items.filter { it.open }.flatMap { it.row.covers }.toSet(), own = true) }

    /** Drafts typed on items that have left the list. Both views' drafts, since only one view is ever made. */
    private fun sweepDrafts() {
        val keys = items.flatMap { it.row.covers }.toSet() + listOfNotNull(briefing?.key)
        for (k in host.prefs.draftKeys("inbox:") + host.prefs.draftKeys("today:") + host.prefs.draftKeys(TodaySheet.ASKS)) {
            val key = k.substringAfter(':')
            if (key !in keys && !answers.waiting(key) && key != sheet.openKey && !sheet.typing(key)) host.prefs.setDraft(k, "")
        }
    }

    /** Everything answered, held or put off from here, by any key it goes by. */
    private fun gone(): Set<String> = answers.pending.keys + host.outbox.heldCards().keys + putOff +
        items.filter { ActionSheet.hides(it) }.map { it.key }

    /** What a tap just finished and the laptop's own Handled list doesn't have yet. */
    fun justDone(): List<TodayItem> = items.filter { i -> i.open &&
        (ActionSheet.hides(i) && !ActionSheet.handed(i) || i.row.covers.any { answers.pending[it]?.closes == true }) }

    /** One of those is still on its way to the laptop. */
    fun saving(i: TodayItem): Boolean = ActionSheet.saving(i.key) || i.row.covers.any { answers.pending[it]?.accepted == false }

    /** Something here changed by a tap: every part of the page again. */
    fun redraw() { if (last != null) draw() }

    val setDate = SetDate(host, this)
    /** A row he dated goes to its new heading now, before the laptop's next list. */
    fun moved() { items = setDate.placed(sent); redraw() }

    /** Briefings he saved for later here, off the page until the laptop's list says so. Saving one is not opening it. */
    private val savedBriefings = HashSet<String>()

    /** He put this one off, or took that back (null). */
    fun day(i: TodayItem, to: DateLogic.Move?) {
        if (i.briefing) { if (to == null) savedBriefings.remove(i.key) else savedBriefings.add(i.key); redraw() }
        else setDate.hold(i.key, to)
    }

    private fun laterButton(i: TodayItem): View? = if (!i.canLater) null else
        TodayLook.button(host, "Save for later", TodayLook.side(dark), filled = false, sp = 15f * scale) { sheet.later(i, it) }
            .apply { contentDescription = "Save for later: ${i.title}" }

    private var counting = false
    private var countedFor = -1
    private var countedAt = 0L

    /** Another tab is open, and the watch service says `waiting` things wait. The badge keeps this page's own count, so it
     *  never jumps when he comes back. Asked when that number moves, and once a minute at most otherwise. */
    fun recount(waiting: Int) {
        val now = SystemClock.elapsedRealtime()
        if (showing || counting || (waiting == countedFor && now - countedAt < 60_000L)) return
        counting = true
        countedFor = waiting
        countedAt = now
        Thread {
            var gone = false
            // A version it never has, so the whole list comes, and it doesn't count as him opening the tab.
            val json = try { host.api.getJson("${TodayApi.FEED}&v=count", timeoutS = 20) }
                catch (e: Exception) { gone = e is Api.Failed && e.code == 404; null }
            host.runOnUiThread {
                counting = false
                if (gone) { host.todayGone(); host.setBadge(MainActivity.TAB_INBOX, waiting); return@runOnUiThread }
                val rows = json?.optJSONArray("items") ?: return@runOnUiThread
                if (showing) return@runOnUiThread
                val open = TodayApi.list(rows).map { TodayItem(it) }.filter { it.key.isNotEmpty() }.map { it.row }
                host.setBadge(MainActivity.TAB_INBOX, listOf(TodayLogic.Tier.URGENT, TodayLogic.Tier.TODO).sumOf { TodayLogic.section(open, it, gone()).size })
                host.setBadge(MainActivity.TAB_LATER, TodayLogic.section(open, TodayLogic.Tier.LATER, gone()).size)
            }
        }.start()
    }

    // --- the briefing's own page (build 40, BriefingPage) ---------------------------------------------------------------------

    private val briefingPage: BriefingPage by lazy { BriefingPage(host, this) }
    private var pageMade = false
    private val pageOpen: Boolean get() = pageMade && briefingPage.open
    /** The cards beside one opened from the briefing. Empty for any other. */
    var besideHere: List<TodayItem> = emptyList()
    /** Briefings the laptop has no page for: they open as a card. */
    private val noPage = HashSet<String>()

    private fun openPage(key: String, none: () -> Unit) {
        if (!pageMade) {
            pageMade = true
            frame.addView(briefingPage.view, frame.indexOfChild(sheet.view), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        sheet.close()
        briefingPage.show(key) { noPage.add(key); none() }
    }
    /** He has it in front of him, so its line leaves Today. */
    fun pageShown(key: String) {
        opened.add(key)
        drawPageLine()
    }
    /** One of the card's own buttons took it off its page, or it came back. */
    fun pageLeft(key: String) { if (pageOpen) briefingPage.left(key) }
    fun pageBack(key: String) { if (pageOpen) briefingPage.cameBack(key) }
    fun openFrom(i: TodayItem, with: List<TodayItem>) { besideHere = with; sheet.open(i) }
    /** From More: the newest one. */
    fun openBriefings() = openPage("") { host.snack(frame, "There is no briefing page yet. The next one comes with its alert.") }
    /** Another tab, or a tap on this one. */
    fun leavePage() { if (pageOpen) { sheet.close(); briefingPage.close() } }
    /** It came or went: the page under it is out of a screen reader's way meanwhile. */
    fun pageMoved() {
        if (!pageOpen) besideHere = emptyList()
        page.importantForAccessibility = if (pageOpen) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun drawPageLine() {
        val said = last?.optJSONObject("briefing_line")
        pageLineKey = said?.optString("key").orEmpty()
        val text = said?.optString("text").orEmpty().trim()
        val up = face == Face.TODAY && text.isNotEmpty() && pageLineKey.startsWith(BriefingLogic.ALERT) && pageLineKey !in opened
        pageLine.visibility = if (up) View.VISIBLE else View.GONE
        if (!up) return
        pageLine.text = "$text ›"
        pageLine.contentDescription = "$text. Opens the briefing"
        pageLine.textSize = 15.5f * scale
        pageLine.setTextColor(TodayLook.brief(dark).word)
        pageLine.gravity = Gravity.CENTER_VERTICAL
        pageLine.minHeight = Ui.touch(host)
        ViewCompat.setAccessibilityDelegate(pageLine, TodayLook.ButtonRole)
        pageLine.setOnClickListener { openPage(pageLineKey) { host.snack(frame, "That briefing has no page yet. Try again in a minute.") } }
    }

    /** The cards beside an open one, in the order its page shows them. */
    fun beside(i: TodayItem): List<TodayItem> = when {
        besideHere.any { it.key == i.key } -> besideHere
        i.briefing -> emptyList()
        i.row.tier == TodayLogic.Tier.HANDLED -> if (handledLazy.isInitialized()) handledLazy.value.order() else emptyList()
        i.row.tier == TodayLogic.Tier.LATER || i.row.tier == TodayLogic.Tier.WORKING ->
            (if (laterLazy.isInitialized()) laterLazy.value.order() else emptyList()).takeIf { l -> l.any { it.key == i.key } } ?: live(i.row.tier, i.key)
        else -> live(i.row.tier, i.key)      // while his answer to it is on its way too
    }

    /** When the list here was made, "" while it is live. */
    fun age(): String = if (savedOnly || away) CardRules.age(listAt, System.currentTimeMillis()) else ""

    /** What a section shows right now. */
    fun live(tier: TodayLogic.Tier, with: String = ""): List<TodayItem> {
        val by = items.associateBy { it.key }
        return TodayLogic.section(items.map { it.row }, tier, gone() - with).mapNotNull { by[it.key] }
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
    val h24 get() = DateFormat.is24HourFormat(host)
    fun line(item: TodayItem): String = if (item.putOff && item.row.tier == TodayLogic.Tier.LATER) item.row.why.trim().trimEnd('.') else TodayLogic.line(item.row, System.currentTimeMillis(), zone, h24)

    /** One he put off says when he sees it again. Every other row on Later says its date, or that it has none. */
    fun laterLine(item: TodayItem): String = if (item.putOff) line(item) else TodayLogic.laterLine(item.row, System.currentTimeMillis(), zone, h24)

    /** What the page was last drawn with, beyond the list itself: an answer's line that ran out, or a held card that went,
     *  shows an item again with no new list (code review). */
    private var drawn = ""
    private fun shape(): String = listOf(TodayLogic.PAGE.map { t -> live(t).map { it.key } }, briefing?.key?.takeIf { it !in opened && it !in savedBriefings },
        faults().map { it.key }, nudges, answers.pending.keys, host.outbox.heldCards().map { (k, h) -> k to h.state }).toString()

    /** The same list, live now: only the dimming and the Refreshing line go. False when something in it has to be drawn:
     *  an answer's line, the clear page, or another face. */
    private fun undim(): Boolean {
        last ?: return false
        val left = TodayLogic.PAGE.sumOf { live(it).size }
        if (face != Face.TODAY || left == 0 || answers.pending.isNotEmpty() || shape() != drawn || errors.isNotEmpty()) return false
        had = left
        finished = false
        drawState()
        if (showing) host.setBadge(MainActivity.TAB_INBOX, live(TodayLogic.Tier.URGENT).size + live(TodayLogic.Tier.TODO).size)
        sheet.follow()
        FirstScreen.mark(list, "list saved=false")
        return true
    }

    private fun draw(changedList: Boolean = false) {
        if (face == Face.TODAY && scroller.hold()) {
            sheet.remark()
            if (changedList) sheet.follow(changedList = true, draftOnly = true)
            return
        }
        if (face == Face.LATER) laterLazy.value.draw()
        if (face == Face.HANDLED) handledLazy.value.draw()
        val json = last ?: return
        host.setBadge(MainActivity.TAB_LATER, live(TodayLogic.Tier.LATER).size)   // from a saved list too, as that is what Later shows
        if (face != Face.TODAY) {   // the page itself is drawn, and its finish played, when he is back on it
            drawState()
            if (!savedOnly && showing) host.setBadge(MainActivity.TAB_INBOX, live(TodayLogic.Tier.URGENT).size + live(TodayLogic.Tier.TODO).size)
            sheet.follow(changedList)
            return
        }
        val y = scroller.scrollY
        val sections = TodayLogic.PAGE.map { it to live(it) }
        val left = sections.sumOf { it.second.size }
        val strip = briefing?.takeIf { it.key !in opened && it.key !in savedBriefings && it.key !in answers.pending }
        list.removeAllViews()
        heads.clear()
        drawn = shape()
        for (v in notes()) list.addView(v, TodayLook.wide())
        faults().takeIf { it.isNotEmpty() }?.let { list.addView(errorsView(it), gap()) }
        val urgent = sections.first().second.size
        if (strip != null && TodayLogic.stripAfter(urgent) == 0) list.addView(briefingStrip(strip), gap())
        for ((tier, rows) in sections) {
            if (rows.isNotEmpty()) list.addView(sectionView(tier, rows), gap())
            if (tier == TodayLogic.Tier.READ && nudges.isNotEmpty()) list.addView(nudgesView(rows.isEmpty()), gap())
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
        if (errorsOpen) drawErrors()
        // Off screen the watch service keeps the number, and after a switch to the old Inbox this page must leave it be.
        if (!savedOnly && showing) host.setBadge(MainActivity.TAB_INBOX, urgent + sections[1].second.size)
        pinned = null
        scroller.post { scroller.scrollTo(0, y); follow() }
        sheet.follow(changedList)
        FirstScreen.mark(list, "list saved=$savedOnly")
    }

    fun gap() = TodayLook.wide().apply { bottomMargin = Ui.dp(host, 20) }

    /** The line beside the title: a problem first, then what waits on the phone, then the next thing in his day. */
    private fun drawState() {
        drawNoList()
        drawPageLine()
        // What is held shows under Errors once it has waited a minute (faults). Until then the line says it is on its way.
        val held = if (faults().any { it.held.isNotEmpty() }) "" else host.outbox.headerCount()
        val next = last?.optJSONObject("next")
        val at = next?.let { TodayApi.time(it.optString("at")) } ?: 0L
        val text = when {
            held.isNotEmpty() -> "$held on the phone"
            problem.isNotEmpty() -> if (last == null) "" else if (listAt > 0) "$problem List from ${TodayLogic.clock(listAt, zone, h24)}." else problem
            savedOnly -> "Refreshing the list from ${TodayLogic.clock(listAt, zone, h24)}"
            face == Face.TODAY && next != null && at > System.currentTimeMillis() ->
                "${next.optString("title")}, ${TodayLogic.clock(at, zone, h24)}"
            else -> ""
        }
        // His next event, marked by a clock (its emoji all but vanished on the dark page). The clear page says it itself.
        val event = held.isEmpty() && problem.isEmpty() && !savedOnly && text.isNotEmpty()
        sub.setCompoundDrawablesRelative(if (event) androidx.core.content.ContextCompat.getDrawable(host, R.drawable.ic_schedule)?.mutate()?.apply {
            setTint(quiet); val d = Ui.dp(host, (17 * scale).toInt()); setBounds(0, 0, d, d) } else null, null, null, null)
        sub.compoundDrawablePadding = Ui.dp(host, 6)
        title.textSize = TITLE * scale
        sub.textSize = 15f * scale
        sub.visibility = if (text.isEmpty() || (event && had == 0 && finished)) View.GONE else View.VISIBLE
        if (sub.text.toString() != text) sub.text = text
        sub.maxLines = if (problem.isNotEmpty()) 4 else 2
        if (held.isNotEmpty()) sub.setOnClickListener { host.openHeld() } else { sub.setOnClickListener(null); sub.isClickable = false }
        sub.minHeight = if (held.isNotEmpty()) Ui.touch(host) else 0
        sub.gravity = Gravity.CENTER_VERTICAL
        if (problem.isNotEmpty()) spin(false)
    }

    /** A plain line on a page: it is loading, or what went wrong above an older list. */
    fun plain(text: String): View = Ui.text(host, text, 16f * scale, quiet).apply {
        setPadding(edge, Ui.dp(host, 8), edge, Ui.dp(host, 8)) }

    /** Rows under a small heading, for Later (a month) and Handled (a day). A count of 0 shows none. */
    fun group(name: String, count: Int, tone: TodayLook.Tone, items: List<TodayItem>,
              row: (TodayItem, android.graphics.drawable.GradientDrawable) -> View): View = Ui.vbox(host).apply {
        addView(Ui.hbox(host).apply {
            contentDescription = if (count > 0) "$name, $count" else name
            isAccessibilityHeading = true
            isFocusable = true
            minimumHeight = Ui.dp(host, 44)
            setPadding(edge, 0, edge, 0)
            addView(Ui.text(host, name, 17f * scale, ink, bold = true).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            if (count > 0) addView(countView(count, tone), TodayLook.wrap().apply { marginStart = Ui.dp(host, 8) })
        }, TodayLook.wide())
        addView(cards(items, row), TodayLook.wide())
    }

    /** Groups he opened or closed himself, by page and name. In memory, until the app starts again. */
    private val groupsOpen = HashMap<String, Boolean>()

    /** Whether a group with a name is open now. */
    fun isOpen(page: String, p: ListGroups.Part<TodayItem>): Boolean = !p.named || (groupsOpen["$page ${p.name}"] ?: !p.collapsed)

    /** A group on Later or Handled. One the laptop named opens and closes with a tap on its heading. */
    fun part(page: String, p: ListGroups.Part<TodayItem>, count: Int, tone: TodayLook.Tone, again: () -> Unit = { redraw() },
             row: (TodayItem, android.graphics.drawable.GradientDrawable) -> View): View {
        val key = "$page ${p.name}"
        val open = isOpen(page, p)
        val v = group(p.name, count, tone, if (open) p.rows else emptyList(), row) as LinearLayout
        if (p.named) (v.getChildAt(0) as LinearLayout).apply {
            addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TodayLook.chevron(host, quiet).apply { rotation = if (open) -90f else 90f })
            contentDescription = p.name + (if (count > 0) ", $count. " else ". ") + if (open) "Open. Tap to close" else "Closed. Tap to open"
            isClickable = true
            TodayLook.ripple(this)
            setOnClickListener { groupsOpen[key] = !open; again() }
        }
        return v
    }

    private fun countView(n: Int, tone: TodayLook.Tone) = Ui.text(host, "$n", 14f * scale, tone.word, bold = true).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        gravity = Gravity.CENTER
        includeFontPadding = false
        minWidth = Ui.dp(host, 26); minHeight = Ui.dp(host, 24)
        setPadding(Ui.dp(host, 7), 0, Ui.dp(host, 7), 0)
        background = TodayLook.round(host, tone.body, 8f)
    }

    /** Answers still being checked. What didn't go through is a card under Errors. */
    fun notes(): List<View> = answers.pending.values.filter { it.checking }.map { p ->
        Ui.text(host, p.text(), 16f * scale, quiet).apply {
            setPadding(edge, Ui.dp(host, 8), edge, Ui.dp(host, 8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    // --- errors (Abhi, Wed Dec 30 2026: "Create an "errors" section at the top that I can click into and see the cards with errors") -----------

    /** The laptop's, the answers it refused where it sends no list of its own yet, and what the phone still holds. */
    private fun faults(): List<CardRules.Fault> {
        val old = if (savedOnly || last?.has("errors") == true) emptyList() else TodayApi.list(last?.optJSONArray("answers")).filter { it.optString("state") == "failed" }
            .map { CardRules.Fault("answer:" + it.optString("id"), "An answer didn't go through", TodayApi.said(it), 0L, retry = false, drop = false, opens = it.optString("key")) }
        return CardRules.held(host.outbox.all(), System.currentTimeMillis(), ::heldAt) + errors.filter { it.key !in errorsGone } + old
    }
    private fun heldAt(at: Long): String = if (DateUtils.isToday(at)) TodayLogic.clock(at, zone, h24) else DateFormat.format("EEE", at).toString() + " " + TodayLogic.clock(at, zone, h24)

    /** What he tried again or dropped here, until the laptop's list says so too. */
    private val errorsGone = HashSet<String>()
    private var errorsOpen = false
    private var errorsBox: LinearLayout? = null
    private val errorSays = HashMap<String, String>()

    private fun errorsView(all: List<CardRules.Fault>): View {
        val side = Ui.dp(host, skin.margin)
        return FrameLayout(host).apply {
            setPadding(side, Ui.dp(host, 4), side, 0)
            addView(Ui.hbox(host).apply {
                minimumHeight = Ui.dp(host, 64)
                setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
                background = TodayLook.pressable(ink, TodayLook.round(host, TodayLook.tone(TodayLogic.Tier.URGENT, dark).body, skin.radius))
                isClickable = true
                isFocusable = true
                ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
                contentDescription = "Errors, ${all.size}. ${CardRules.errorsLine(all.size)}"
                setOnClickListener { openErrors() }
                addView(TodayLook.icon(host, "⚠️", TodayLook.tone(TodayLogic.Tier.URGENT, dark).copy(body = skin.surface), 40))
                addView(Ui.vbox(host).apply {
                    setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 8), 0)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(Ui.text(host, "Errors", 16.5f * scale, ink, bold = true))
                    addView(Ui.text(host, CardRules.errorsLine(all.size), 14.5f * scale, ink))
                }, TodayLook.fill())
                addView(TodayLook.chevron(host, ink))
            })
        }
    }

    private fun openErrors() {
        if (!host.canShowDialog()) return
        val box = Ui.vbox(host, 20, 4)
        val d = com.google.android.material.bottomsheet.BottomSheetDialog(host)
        d.setContentView(androidx.core.widget.NestedScrollView(host).apply { addView(box); setPadding(0, 0, 0, Ui.dp(host, 28)); clipToPadding = false })
        d.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        errorsBox = box
        errorsOpen = true
        errorsClose = { d.dismiss() }
        host.track(d) { errorsOpen = false; errorsBox = null; errorsClose = null }
        drawErrors()
        d.show()
    }
    private var errorsClose: (() -> Unit)? = null

    private fun drawErrors() {
        val box = errorsBox ?: return
        val all = faults()
        box.removeAllViews()
        box.addView(Ui.text(host, "Errors", 22f * scale, ink, bold = true).apply { isAccessibilityHeading = true; setPadding(0, Ui.dp(host, 18), 0, 0) })
        box.addView(Ui.text(host, if (all.isEmpty()) "Everything went through." else CardRules.errorsLine(all.size) + ".", 15f * scale, quiet).apply { setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 6)) })
        for (f in all) box.addView(errorCard(f), TodayLook.wide(Ui.dp(host, 10)))
    }

    private fun errorCard(f: CardRules.Fault): View = Ui.vbox(host, 16, 14).apply {
        background = TodayLook.round(host, skin.high, skin.radius)
        addView(Ui.text(host, f.title, 17f * scale, ink, bold = true))
        if (f.what.isNotBlank()) addView(Ui.text(host, f.what, 15f * scale, ink).apply { setPadding(0, Ui.dp(host, 4), 0, 0); setLineSpacing(0f, 1.15f); setTextIsSelectable(true) })
        if (f.at > 0) addView(Ui.text(host, heldAt(f.at), 14f * scale, quiet).apply { setPadding(0, Ui.dp(host, 6), 0, 0) })
        errorSays[f.key]?.let { addView(Ui.text(host, it, 15f * scale, skin.accent).apply { setPadding(0, Ui.dp(host, 8), 0, 0); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }) }
        val side = TodayLook.side(dark).copy(body = skin.higher)
        val card = items.firstOrNull { f.opens.isNotEmpty() && (it.key == f.opens || f.opens in it.row.covers) }
        val views = listOfNotNull(
            if (f.retry) TodayLook.button(host, "Try again", TodayLook.main(side, dark), filled = true, sp = 15f * scale) { retry(f) }.apply { contentDescription = "Try again: ${f.title}" } else null,
            if (f.drop) TodayLook.button(host, "Drop", side, filled = false, sp = 15f * scale) { dropError(f) }.apply { contentDescription = "Drop: ${f.title}" } else null,
            if (card != null) TodayLook.button(host, "Open the card", side, filled = false, sp = 15f * scale) { errorsClose?.invoke(); sheet.open(card) } else null)
        if (views.isNotEmpty()) addView(TodayLook.Grid(host, Ui.dp(host, 8)).apply { views.forEach { addView(it) } }, TodayLook.wide(Ui.dp(host, 12)))
    }

    private fun say(f: CardRules.Fault, words: String) { errorSays[f.key] = words; if (errorsOpen) drawErrors() }

    /** Try again. One the phone holds for a card goes only when the laptop still has the card as he saw it: it was an answer to that. */
    private fun retry(f: CardRules.Fault) {
        if (f.held.isEmpty()) { postError(f, "retry"); return }
        say(f, "Trying the laptop…")
        host.outbox.retryLive(host.api, f.held) { why -> if (!host.isDestroyed) { if (why.isNotEmpty()) say(f, why) else { errorSays.remove(f.key); if (errorsOpen) drawErrors() } } }
    }

    private fun dropError(f: CardRules.Fault) {
        if (f.held.isEmpty()) { postError(f, "drop"); return }
        if (!host.outbox.cancel(f.held)) say(f, "It is sending right now. Look again in a moment.") else { errorSays.remove(f.key); redraw(); if (errorsOpen) drawErrors() }
    }

    private fun postError(f: CardRules.Fault, what: String) {
        say(f, if (what == "retry") "Trying again…" else "Dropping it…")
        val tap = CardAnswers.now(host)
        val body = JSONObject().put("id", f.key).put("do", what).put("version", f.version).put("client_id", newId())
        Thread {
            val (code, json) = try { host.api.postJson(TodayApi.ERROR, CardAnswers.timed(host, TodayApi.ERROR, body, tap), timeoutS = 30) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                if (host.isDestroyed) return@runOnUiThread
                val now = CardRules.now(json.optJSONObject("now"))?.line ?: TodayApi.said(json)
                if (code in 200..299) {
                    if (what == "drop") {
                        errorsGone.add(f.key); errorSays.remove(f.key); redraw(); if (errorsOpen) drawErrors()
                        if (json.optString("undo_label").isNotEmpty() && f.opens.isNotEmpty())
                            LockedActivity.tell(now.ifBlank { "Dropped." }, json.optString("undo_label").take(24), 8000) { undrop(f) }
                    }
                    else say(f, now.ifBlank { "Trying again. It leaves this list when it goes through." })
                } else say(f, if (code == 0) "The laptop didn't answer, so it may or may not be done. Look again in a moment." else now.ifBlank { "Not done (HTTP $code)." })
                poller.now()
            }
        }.start()
    }

    private fun undrop(f: CardRules.Fault) {
        Thread {
            val (code, json) = try { host.api.postJson(TodayApi.BACK, JSONObject().put("id", f.opens).put("client_id", newId()), timeoutS = 30) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                if (code in 200..299) errorsGone.remove(f.key)
                LockedActivity.tell(TodayApi.said(json).ifBlank { if (code in 200..299) "It's back." else "Not undone. Look for it in Handled." })
                if (!host.isDestroyed) { redraw(); poller.now() }
            }
        }.start()
    }

    /** One small line to Nudges, never a card (Abhi, Wed Dec 30 2026: "it should just be a small bit of text that links to the Nudges tab"). */
    private fun nudgesView(alone: Boolean): View = Ui.hbox(host).apply {
        minimumHeight = Ui.touch(host)
        setPadding(edge, if (alone) Ui.dp(host, 4) else 0, edge, 0)
        isClickable = true
        isFocusable = true
        TodayLook.ripple(this)
        ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
        contentDescription = "$nudges. Open Nudges"
        setOnClickListener { host.select(MainActivity.TAB_NUDGES) }
        addView(Ui.text(host, nudges, 14.5f * scale, quiet, maxLines = 2).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, TodayLook.fill())
        addView(TodayLook.chevron(host, quiet), LinearLayout.LayoutParams(Ui.dp(host, 20), Ui.dp(host, 20)))
    }

    /** A section's name and count, on the page itself. */
    private fun headView(tier: TodayLogic.Tier, n: Int, forPin: Boolean = false): View {
        val tone = TodayLook.tone(tier, dark)
        val solo = importantOff()
        val name = Ui.hbox(host).apply {
            contentDescription = "${tier.title}, $n"
            isAccessibilityHeading = true
            isFocusable = true
            addView(Ui.text(host, tier.emoji, 17f * scale, ink).apply(solo))
            addView(Ui.text(host, tier.title, 19f * scale, tone.word, bold = true).apply { solo(); setPadding(Ui.dp(host, 8), 0, Ui.dp(host, 8), 0) })
            addView(countView(n, tone))
        }
        return Ui.hbox(host).apply {
            setBackgroundColor(skin.bg)
            minimumHeight = Ui.dp(host, 52)
            setPadding(edge, 0, Ui.dp(host, skin.margin), 0)
            addView(name, TodayLook.wrap())
            addView(View(host), LinearLayout.LayoutParams(0, 1, 1f))
            if (tier == TodayLogic.Tier.TODO && steps().size > 1) addView(Ui.hbox(host).apply {
                minimumHeight = Ui.touch(host)
                setPadding(Ui.dp(host, 12), 0, 0, 0)
                isClickable = true
                isFocusable = true
                TodayLook.ripple(this)
                ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
                contentDescription = "One by one, through your ${steps().size} steps"
                setOnClickListener { oneByOne() }
                addView(Ui.text(host, "One by one", 15f * scale, tone.word, bold = true).apply(solo))
                addView(TodayLook.chevron(host, tone.word), LinearLayout.LayoutParams(Ui.dp(host, 20), Ui.dp(host, 20)))
            })
            if (forPin) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
    }

    private fun importantOff(): TextView.() -> Unit = { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun sectionView(tier: TodayLogic.Tier, rows: List<TodayItem>): View {
        val tone = TodayLook.tone(tier, dark)
        val box = Ui.vbox(host)
        val head = headView(tier, rows.size)
        heads.add(head to tier)
        box.addView(head, TodayLook.wide())
        box.addView(cards(rows) { item, on -> rowView(item, tone, on) }, TodayLook.wide())
        return box
    }

    /** What a row sits on: one of a group of cards with a hair between them, rounded where the group ends. */
    private fun ground(first: Boolean, last: Boolean): android.graphics.drawable.GradientDrawable {
        val r = skin.radius
        return TodayLook.part(host, skin.surface, if (first) r else 4f, if (last) r else 4f)
    }

    /** Rows as one group of cards. `row` makes one on the ground it is given. */
    private fun cards(items: List<TodayItem>, row: (TodayItem, android.graphics.drawable.GradientDrawable) -> View) = Ui.vbox(host).apply {
        val side = Ui.dp(host, skin.margin)
        setPadding(side, 0, side, 0)
        items.forEachIndexed { i, item ->
            addView(row(item, ground(i == 0, i == items.lastIndex)), TodayLook.wide(if (i == 0) 0 else Ui.dp(host, 2)))
        }
    }

    /** One item. `own` is a button of its own (Handled, or Save for later on one to read), which goes under the words; without it the button opens the item,
     *  as the row does. */
    fun rowView(item: TodayItem, tone: TodayLook.Tone, ground: android.graphics.drawable.GradientDrawable, under: String = line(item),
                own: View? = null, lines: Int = 1): View {
        val r = item.row
        val act = own ?: if (r.tier == TodayLogic.Tier.READ && !item.knows) laterButton(item) else null   // a swipe saves it, and its open card has the button
        val pics = if (r.step) thumbs(item) else null
        val padH = Ui.dp(host, 14)
        val row = Ui.hbox(host).apply {
            if (large || act != null) gravity = Gravity.TOP   // its picture stays beside the name
            minimumHeight = Ui.dp(host, 72)
            setPadding(padH, Ui.dp(host, 12), padH, Ui.dp(host, if (act != null) 2 else 12))
            isClickable = true
            isFocusable = true
            contentDescription = TodayLogic.spoken(r, under)
            setOnClickListener { sheet.open(item) }
            if (pics == null) background = TodayLook.pressable(ink, ground) else TodayLook.ripple(this)
        }
        val words = Ui.vbox(host).apply {
            setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 12), 0)
            if (act == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(Ui.text(host, item.short, 16.5f * scale, ink, bold = true, maxLines = if (large) 4 else if (item.short == item.title) 3 else 2).apply { if (item.short == item.title) TodayLook.balance(this) })
            if (under.isNotBlank()) addView(Ui.text(host, under, 14.5f * scale, quiet, maxLines = if (large) lines + 2 else lines).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        }
        row.addView(TodayLook.icon(host, item.emoji, tone))
        // The row and its button open the same item, so a screen reader meets it once. What is only to read has no verb.
        val end = if (!r.step) TodayLook.chevron(host, quiet) else TodayLook.verb(host, TodayLogic.button(r), tone, filled = r.tier == TodayLogic.Tier.URGENT, scale = scale) { sheet.open(item) }
            .apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        // Under the words at large sizes: one width for the usual words, and wider only for a long one, so it is never cut.
        if (large && r.step) words.addView((end as TextView).apply {
            minWidth = Ui.dp(host, 120)
            minHeight = Ui.dp(host, 48)
            setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
        }, TodayLook.wrap().apply { topMargin = Ui.dp(host, 10) })
        row.addView(words, TodayLook.fill())
        if (act != null) words.addView(act, TodayLook.wrap())
        if (!r.step) row.addView(end, LinearLayout.LayoutParams(end.layoutParams).apply { if (act != null || large) topMargin = Ui.dp(host, 11) })   // level with the picture
        else if (!large) row.addView(end, TodayLook.verbSize(host, scale))
        val whole = if (pics == null) row else Ui.vbox(host).apply {
            background = ground
            addView(row, TodayLook.wide())
            addView(pics, TodayLook.wide().apply { marginStart = padH; marginEnd = padH; bottomMargin = Ui.dp(host, 14) })
        }
        if (item.canLater && act == null) ViewCompat.addAccessibilityAction(row, DateLogic.word(r.tier)) { v, _ -> sheet.later(item, v); true }
        if (r.tier == TodayLogic.Tier.HANDLED) return whole
        // Left drops it and right saves it for later (Abhi, Wed Dec 30 2026). The word and the colour show as it slides, and the word for
        // later names the day. A screen reader gets both as actions.
        val read = r.tier == TodayLogic.Tier.READ
        val left = CardRules.left(item.knows, item.canDrop, read)
        val right = CardRules.right(item.knows, item.canLater, read)
        if (left == CardRules.Swipe.NONE && right == CardRules.Swipe.NONE) return whole
        if (left == CardRules.Swipe.DROP) ViewCompat.addAccessibilityAction(row, "Drop") { _, _ -> drop(item); true }
        if (read && item.main?.by.let { it == null || it == "clear" }) ViewCompat.addAccessibilityAction(row, "Got it") { _, _ -> gotIt(item); true }
        val got = Triple("Got it", R.drawable.ic_check, tone.head to tone.onHead)
        val red = TodayLook.tone(TodayLogic.Tier.URGENT, dark).let { it.head to it.onHead }
        val green = TodayLook.tone(TodayLogic.Tier.LATER, dark).let { it.head to it.onHead }
        val l = if (left == CardRules.Swipe.GOT_IT) got else Triple("Drop", R.drawable.ic_close, red)
        val g = if (right == CardRules.Swipe.GOT_IT) got else Triple(item.laterDay?.let { "Later, ${it.label}" } ?: "Later", R.drawable.ic_schedule, green)
        fun go(s: CardRules.Swipe): () -> Unit = { when (s) { CardRules.Swipe.DROP -> drop(item); CardRules.Swipe.LATER -> later(item); CardRules.Swipe.GOT_IT -> gotIt(item); CardRules.Swipe.NONE -> {} } }
        return SwipeRow(host, whole, l.first, l.second, l.third, g.first, g.second, g.third, go(left), go(right),
            allowLeft = left != CardRules.Swipe.NONE, allowRight = right != CardRules.Swipe.NONE)
    }

    /** The pictures to choose from, right on the page, in equal parts of its width. A tap on one opens it large. */
    private fun thumbs(item: TodayItem): View? =
        item.media.filter { it.thumb.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { CardMedia.shelf(host, pal, it.take(4), 84, skin.small) }

    private fun briefingStrip(item: TodayItem): View {
        val tone = TodayLook.brief(dark)
        val evening = TodayLogic.evening(item.title)
        val under = item.brief?.summary.orEmpty().ifBlank { item.json.optString("situation") }.ifBlank { item.json.optString("summary") }
            .replace("**", "").lineSequence().firstOrNull().orEmpty().takeIf { it != item.title }.orEmpty()
        val row = Ui.hbox(host).apply {
            minimumHeight = Ui.dp(host, 72)
            val padH = Ui.dp(host, 14)
            setPadding(padH, Ui.dp(host, 12), padH, Ui.dp(host, 12))
            background = TodayLook.pressable(ink, TodayLook.round(host, skin.surface, skin.radius))
            isClickable = true
            isFocusable = true
            ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            contentDescription = "${item.title}. $under"
            setOnClickListener { openBriefing(item) }
            addView(TodayLook.icon(host, if (evening) "🌙" else "☀️", tone))
            addView(Ui.vbox(host).apply {
                setPadding(Ui.dp(host, 12), 0, Ui.dp(host, 12), 0)
                addView(Ui.text(host, item.title, 17f * scale, ink, bold = true, maxLines = 2))
                if (under.isNotBlank()) addView(Ui.text(host, under, 14.5f * scale, quiet, maxLines = 2).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
                laterButton(item)?.let { addView(it, TodayLook.wrap()) }
            }, TodayLook.fill())
            addView(TodayLook.chevron(host, quiet))
        }
        val side = Ui.dp(host, skin.margin)
        return FrameLayout(host).apply { setPadding(side, 0, side, 0); addView(row) }
    }

    fun middle(picture: String, name: String, words: String) = TodayLook.blank(host, scale, picture, name, words)

    /** No list on the phone and none from the laptop: say so in the middle of the page, with the way to try again. */
    private fun drawNoList() {
        if (last != null || !away || noList == problem) return
        noList = problem
        list.removeAllViews()
        list.addView(trouble(problem) { refresh() }, TodayLook.wide())
        if (face == Face.LATER) laterLazy.value.draw()
    }

    /** What went wrong, for a page that has no list to show. */
    val noListYet: String get() = if (last == null && away) problem else ""

    fun trouble(words: String, again: () -> Unit) = TodayLook.trouble(host, scale, "No list yet", words, again = again)
    private var noList = ""

    /** The page with nothing left on it. */
    private fun clear(json: JSONObject, how: TodayLogic.Finish): View {
        val next = json.optJSONObject("next")
        val done = middle("⛰️", "Page clear", TodayLogic.nextLine(next?.optString("title").orEmpty(),
            TodayApi.time(next?.optString("at").orEmpty()), System.currentTimeMillis(), zone, h24))
        val hill = done.getChildAt(0)
        // The three sections, ticked, in one quiet line.
        val ticks = (if (large) Ui.vbox(host) else Ui.hbox(host)).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(host, 28), 0, 0) }
        for (tier in TodayLogic.PAGE) {
            val tone = TodayLook.tone(tier, dark)
            ticks.addView(Ui.text(host, "✓ ${tier.title}", 14.5f * scale, tone.word, bold = true).apply {
                contentDescription = "${tier.title}, clear"
                background = TodayLook.round(host, tone.body, 10f)
                setPadding(Ui.dp(host, 12), Ui.dp(host, 7), Ui.dp(host, 12), Ui.dp(host, 7))
            }, TodayLook.wrap().apply { marginStart = Ui.dp(host, 4); marginEnd = Ui.dp(host, 4); if (large) topMargin = Ui.dp(host, 8) })
        }
        done.addView(ticks)
        // One small rise and a soft tick, once, and neither when the phone's animations are off.
        if (how == TodayLogic.Finish.CELEBRATE) {
            hill.scaleX = 0.6f; hill.scaleY = 0.6f; hill.translationY = Ui.dpf(host, 24f); hill.alpha = 0f
            hill.animate().scaleX(1f).scaleY(1f).translationY(0f).alpha(1f).setDuration(420)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
            frame.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        return done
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
        jump.gravity = Gravity.CENTER_VERTICAL
        jump.minimumHeight = Ui.dp(host, 48)
        jump.setPadding(edge, 0, Ui.dp(host, skin.margin), 0)
        // One hair on top, so the row it covers is plainly under it.
        jump.background = android.graphics.drawable.LayerDrawable(arrayOf(android.graphics.drawable.ColorDrawable(skin.higher),
            android.graphics.drawable.ColorDrawable(skin.surface))).apply { setLayerInset(1, 0, Ui.dp(host, 1), 0, 0) }
        jump.addView(Ui.text(host, "📖", 16f * scale, ink))
        jump.addView(Ui.text(host, "$n to read", 15f * scale, tone.word, bold = true).apply { setPadding(Ui.dp(host, 8), 0, 0, 0) }, TodayLook.fill())
        jump.addView(ImageView(host).apply { setImageResource(R.drawable.ic_expand_more); imageTintList = Ui.tint(tone.word) }, LinearLayout.LayoutParams(Ui.dp(host, 24), Ui.dp(host, 24)))
        jump.contentDescription = "$n to read. Jump to them"
        TodayLook.ripple(jump)
        jump.setOnClickListener {
            val to = heads.firstOrNull { it.second == TodayLogic.Tier.READ }?.first ?: return@setOnClickListener
            if (ValueAnimator.areAnimatorsEnabled()) scroller.glideTo(top(to)) else scroller.scrollTo(0, top(to))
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
        if (id == "snooze" || id == "later_v7") { if (item.canLater) sheet.later(item, frame) else threeHours(item); return }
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
        // The swiped row has slid away. When nothing was sent it comes back (release review).
        if (!answers.send(item.json, item.clearBody(), "Got it: ${item.title.take(80)}", TodayApi.CLEAR)) draw()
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

    /** Left on a row, or Drop on an open card: off his list, with 4 seconds of Undo before anything goes to the laptop. It is never an
     *  answer: a worker that waits hears "dropped, don't do it" from the laptop (contract, "Drop"). */
    fun drop(item: TodayItem): Boolean {
        val sent = answers.send(item.json, item.clearBody(), "Dropped: ${item.title.take(80)}", TodayApi.DROP,
                // One that was settled already comes back with no Undo, and the laptop says so.
                said = { if (it.optString("undo_label").isEmpty() && TodayApi.said(it).isNotBlank()) host.snack(frame, TodayApi.said(it)) })
        if (!sent) draw()
        return sent
    }

    private val putOff = HashSet<String>()

    /** Off the page for 3 hours, as an alert's "Later 3h" says, and a card's own Snooze on a laptop with no days to pick. */
    private fun threeHours(item: TodayItem) {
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

    /** Right on a row: saved for the day the laptop named, and the line that says so has Change and Undo. */
    fun later(item: TodayItem, day: CardRules.LaterDay? = item.laterDay): Boolean {
        if (answers.waiting(item.key)) { host.snack(frame, AnswerLogic.pickLine(AnswerLogic.Pick.WAITING)); draw(); return false }
        if (day == null) { draw(); sheet.later(item, frame); return false }     // an older laptop names no day, so he picks one
        return sheet.saveFor(item, day).also { if (!it) draw() }
    }

    /** Done on a step the Inbox's routes don't know (a message, an alert, a trip step). */
    fun done(item: TodayItem, word: String = "Done") {
        answers.send(item.json, item.clearBody(), "$word: ${item.title.take(80)}", TodayApi.CLEAR)
    }

    /** Opens any item in the sheet, one from the Handled screen included. */
    fun openItem(item: TodayItem) = sheet.open(item)

    val onHandled: Boolean get() = face == Face.HANDLED

    fun handledRowsLoaded(rows: List<TodayItem>, firstPage: Boolean) {
        if (onHandled) sheet.followHandled(rows, firstPage)
    }

    fun ask() = poller.now()
    /** The last request got no answer: what he does now is held or tried, never told to wait for the list. */
    val away: Boolean get() = problem.isNotEmpty() && problem != Poller.RECONNECTING
    val anchor: View get() = frame
    /** The page under an open item, hidden from a screen reader while one is open. */
    val pageBehind: View get() = if (pageOpen) briefingPage.view else page
    /** The live list is on its way. Only a tap that can't be taken back waits for it (LiveRule). */
    val refreshing: Boolean get() = savedOnly && !away && !host.outbox.unreachable()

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
        val raw = json.toString()
        val dir = host.filesDir
        SAVER.execute {
            try {
                val tmp = java.io.File(dir, TodayApi.FILE + ".tmp")
                tmp.writeText(InboxCache.encode(now, CardRules.kept(raw)))     // a card with a code is never in a file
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
        private const val TITLE = 30f
        private val SAVER = java.util.concurrent.Executors.newSingleThreadExecutor()
        fun newId(): String = java.util.UUID.randomUUID().toString().replace("-", "")
    }
}
