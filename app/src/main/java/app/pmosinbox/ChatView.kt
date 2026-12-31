package app.pmosinbox

import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A live conversation built from a Claude Code session transcript on the laptop (Switchboard 1.4, rt-9b8284b7ed62;
 * the owner, Dec 10 2026: "I need the CoS and workers tab to replicate the outputs from Wmux ... I just need to see
 * the agent outputs. Right now it's very slow and far behind"). Used by the CoS tab and by a worker opened from the
 * Workers tab.
 *
 * - The agent's text replies and the prompts, newest at the bottom; reports and callbacks as compact cards; one
 *   muted line for the tools a turn ran ("Ran 3 commands · Edited 2 files"). The laptop never sends tool output.
 * - On open, the last list from this device's cache shows at once (CoS), marked "Updating…", then the live list.
 * - A refresh appends new turns and replaces only the turn still being written (ChatLogic.plan), and keeps the
 *   scroll position; scrolling to the top loads older turns.
 * - The composer is built once and never rebuilt, so it keeps focus and the keyboard while the feed refreshes.
 *
 * 1.6.0 (rt-c92591a346dd; Abhi, Dec 12 2026: "When I reopen CoS in switchboard after some time start me at the last
 * message I sent or read and clearly show a "unread" section with a dashed line kind of how Slack does it. Provide a
 * jump to bottom button"):
 * - The chat remembers the newest turn he saw on screen (`readKey`, per device, shared through the laptop's
 *   /api/read so the Pixel and the Tab agree). His own messages count as read.
 * - On opening, when something new arrived, the last read turn sits at the top of the screen and a dashed line
 *   ("3 new messages") sits above the first new one. The line stays put while he reads and clears when he leaves.
 * - A round jump-to-bottom button shows whenever he is scrolled up, with a count of new messages below.
 * - At the bottom, new turns still scroll into view; scrolled up, they only bump the count.
 */
class ChatView(
    private val host: MainActivity,
    /** Who the agent is in the header, its bubbles and the typing line ("CoS"; a worker's emoji and name). */
    var name: String,
    private val feedPath: String,
    private val olderPath: (String) -> String,
    private val cacheFile: String?,
    composerHint: String,
    draftKey: String?,
    header: View?,
    /** Shown when the feed answers 404 for good (a worker whose tab closed); null keeps retrying (CoS). */
    private val goneText: String? = null,
    /** 1.6.0: the chat's name for its read point ("cos", "w:<ref>"); null keeps the old open-at-the-bottom. */
    private val readKey: String? = null,
    onSend: (ChatView, String, List<Attachments.Item>) -> Unit,
) {
    private val pal = Palette(host)
    private val status = TextView(host)
    private val statusRow = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    /** A view at the end of the status line (1.9.3: CoS's mode, "Smart ▾"). */
    fun setStatusEnd(v: View) {
        (v.parent as? ViewGroup)?.removeView(v)
        statusRow.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val olderRow = Ui.text(host, "", 13f, pal.muted).apply {
        gravity = Gravity.CENTER
        setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 8))
        visibility = View.GONE
        minHeight = Ui.dp(host, 44)
        isFocusable = true
        setOnClickListener { loadOlder() }
    }
    private val list = Ui.vbox(host)
    /** Messages on their way (CoS: the phone outbox; a worker: steers sent from here), below the turns. */
    private val tail = Ui.vbox(host)
    /** The typing bubble (1.4): "CoS is thinking…" with three dots, while the laptop says a turn is open. */
    private val typing = Ui.vbox(host).apply { visibility = View.GONE }
    private val typingText = Ui.text(host, "", 14f, Palette(host).muted)
    private val dots = List(3) { View(host) }
    private val dotAnims = mutableListOf<android.animation.ObjectAnimator>()
    private val content = Ui.vbox(host, 16, 4)
    private val scroll = ScrollView(host)
    /** 1.9.x (rt-97a3351c23b0): pull down at the top of the chat to refresh, now that the header has no Refresh. */
    private val pull = SwipeRefreshLayout(host)
    /** A refresh that never answers (no feed version) still ends its spinner. */
    private val pullDone = Runnable { pull.isRefreshing = false }
    val composer = Composer(host, composerHint, draftKey) { text, images -> onSend(this, text, images) }
    val view: View

    var last: JSONObject? = null
        private set
    private val shown = mutableListOf<ChatLogic.Entry>()
    private var hasOlder = false
    private var loadingOlder = false
    /** The owner paged back in this session: keep every turn (the cap would drop what he just loaded). */
    private var loadedOlder = false
    private var scrollToEnd = false

    // --- 1.6.0: read point, the dashed line, the jump button ---------------------------------------------------------
    /** Between start() and stop(): the chat is on screen. */
    private var active = false
    /** The opening position is final: from now on what shows on screen moves the read point. */
    private var positioned = true
    /** The live feed answered since this opening (the cached list only showed until then). */
    private var liveSinceEnter = false
    private var liveAt = 0L   // when the laptop last answered
    private var held: Pair<JSONObject, Long>? = null   // fetched behind the lock, waiting to be drawn, and when it was asked for
    private val loader = Runnable { drawSaved() }
    /** The other device's read point answered (or was given up on) since this opening. */
    private var sharedDone = false
    /** He dragged the chat during this opening: it never moves under his finger after that. */
    private var userMoved = false
    /** Counts openings and leavings, so a layout callback from an earlier visit does nothing (code review). */
    private var visit = 0
    /** The jump button's own smooth scroll is running: the button stays hidden until it ends. */
    private var jumping = false
    /** He was at the bottom when he left (a cold start counts): with nothing new, open at the bottom again. */
    private var wasAtBottom = true
    /** The read point when he left: one that moved on since (his other device read on) also opens at the bottom. */
    private var readAtLeave: ReadLogic.Point? = null
    private var read: ReadLogic.Point? = readKey?.let { host.prefs.readPoint(it) }
    private var posted: ReadLogic.Point? = null
    /** The turn the dashed line sits above, fixed for this visit. */
    private var dividerId: String? = null
    private var dividerUnread: ReadLogic.Unread? = null
    private val dividerLabel = Ui.text(host, "", 12f, pal.error, bold = true)
    private val divider: View = buildDivider()
    private val stage = android.widget.FrameLayout(host)
    private val jumpBadge = TextView(host)
    private val jump: View = buildJump()
    private var jumpShown = false
    private val postSoon = Runnable { postRead() }
    /** 4 s into an opening: stop waiting for the other device's point. The opening ends only once the live list
     *  drew, never on a stale cached list (code review: that marked unseen turns read). */
    private val settle = Runnable {
        if (active && !positioned && !sharedDone) {
            sharedDone = true
            if (liveSinceEnter) position(final = true)
        }
    }
    /** Builds the tail views (set by the owner of this view). */
    var tailViews: () -> List<View> = { emptyList() }

    /** Build 40: a message of his that sits among the turns at its own time and is on no feed. `sig` changes when it looks different. */
    class Stray(val at: Long, val sig: String, val build: () -> View)
    var strays: () -> List<Stray> = { emptyList() }
    /** What goes under one of his own turns (Send again and Delete), or null. */
    var ownRow: (JSONObject) -> View? = { null }
    private val strayViews = mutableListOf<View>()
    private var straySig = ""
    private var wantStray = false
    /** Called with each fresh feed before it is drawn (CoS uses it to move its local messages along). */
    var onFeed: (JSONObject) -> Unit = {}
    /** 1.5.4 (rt-97a6f5354f6b): a long-press on one of your own turns (CoS: Delete, Send again, Copy). Null keeps the
     *  plain text selection. */
    var onOwnLongPress: ((JSONObject, View) -> Unit)? = null

    private var gone = false

    private val poller = Poller(host, "chat-poll", feedPath, { render(it, cached = false) }, { problem(it) },
        if (goneText == null) null else ({ markGone() }))

    /** Chat folds (<details> blocks) open on this screen, kept across a redraw. It stays above init, which already draws
     *  the saved chat: below it, a saved chat with a fold stopped the app at every start. */
    private val openFolds = HashSet<String>()

    init {
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        if (header != null) root.addView(header)
        status.apply {
            textSize = 13f
            setTextColor(pal.muted)
            setPadding(Ui.dp(host, 20), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 6))
            text = "$name · Connecting…"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // 1.9.3: the status line is a row, so a tab can put something at its end (CoS's mode).
        statusRow.addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(statusRow)
        content.addView(olderRow)
        content.addView(list)
        content.addView(tail)
        content.addView(typing)
        buildTyping()
        scroll.addView(content)
        scroll.isFillViewport = true
        // Focus never moves into the bubbles on a refresh: the field keeps it and the keyboard stays up.
        scroll.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            if (y < Ui.dp(host, 48)) loadOlder()
            trackSeen()
            updateJump()
        }
        // His own scroll ends the opening: the chat never moves under his finger after that.
        scroll.setOnTouchListener { _, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) jumping = false
            if (e.actionMasked == android.view.MotionEvent.ACTION_MOVE && active && !positioned) {
                userMoved = true
                positioned = true
                host.window.decorView.removeCallbacks(settle)
                trackSeen()
            }
            false
        }
        // 1.6.0: the jump button floats over the chat, just above the composer, clear of its image and mic icons.
        // Nested scrolling on, so a drag that extends a text selection in a bubble stays a selection and never
        // becomes a pull (code review: SwipeRefreshLayout ignores the bubble's disallow-intercept otherwise).
        scroll.isNestedScrollingEnabled = true
        pull.addView(scroll)
        pull.setColorSchemeColors(pal.accent)
        pull.setOnRefreshListener { refresh() }
        stage.addView(pull, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stage.addView(jump, android.widget.FrameLayout.LayoutParams(Ui.dp(host, 56), Ui.dp(host, 56),
            Gravity.BOTTOM or Gravity.END).apply { marginEnd = Ui.dp(host, 10); bottomMargin = Ui.dp(host, 6) })
        stage.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            // The keyboard opening shrinks the chat: at the bottom before, at the bottom after (code review).
            val oldH = oldBottom - oldTop
            if (bottom - top != oldH) {
                val wasBottom = oldH > 0 && content.height - (scroll.scrollY + oldH) <= Ui.dp(host, 48)
                if (wasBottom && (positioned || !active)) scroll.post { scroll.scrollTo(0, content.height); updateJump() }
                else updateJump()
            }
        }
        root.addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(composer.view)
        view = Ui.column(root, 820)
        if (cacheFile != null) host.window.decorView.postDelayed(loader, SETTLE_MS)
    }

    /** The chat to start from, the one fetched behind the lock or else last time's. Drawn as CoS opens, or once the page he
     *  did open has settled: drawing 50 turns held that page up (rt-b3aebf1cc019). */
    private fun drawSaved() {
        if (gone || host.isLocked || host.isDestroyed || !host.prefs.paired) return
        held?.let { (json, asked) -> held = null; draw(json, asked) }
        if (last != null) return
        cacheFile?.let { readCache(it) }?.let { it.remove("dialog"); render(it, cached = true) }
    }

    /** The chat comes on screen (opening the tab, or back from another tab or app). */
    fun start() {
        drawSaved()
        if (!active) enter()
        if (!gone) poller.start()
    }

    /** The chat leaves the screen: the dashed line clears and the read point goes to the laptop. */
    fun stop() {
        poller.stop()
        stopPull()
        if (active) leave()
    }

    /** A fresh request with the chat still on screen (a network change, Refresh): no new visit. */
    fun restart() {
        poller.stop()
        if (!gone) poller.start()
    }

    /** A pull down, or a tap on the open tab (1.9.x): restart with the spinner up until the feed answers. A worker
     *  whose tab closed has nothing to ask again. */
    fun refresh() {
        if (gone) { stopPull(); return }
        pull.isRefreshing = true
        pull.removeCallbacks(pullDone)
        pull.postDelayed(pullDone, Tab.SPIN_CAP_MS)
        restart()
    }

    private fun stopPull() {
        pull.removeCallbacks(pullDone)
        pull.isRefreshing = false
    }

    fun now() = poller.now()

    private val scale get() = host.prefs.textPercent / 100f

    fun textSizeChanged() {
        shown.clear()
        detachStrays()
        list.removeAllViews()
        last?.let { val at = liveAt; render(it, cached = at == 0L); liveAt = at }   // a redraw is no word from the laptop
    }

    /** The tab closed: say so once, stop polling, hide the composer. */
    private fun markGone() {
        gone = true
        showTyping(null)
        poller.stop()
        stopPull()
        pull.isEnabled = false   // nothing to ask again
        status.text = goneText
        status.setTextColor(pal.muted)
        composer.setVisible(false)
        tail.removeAllViews()
        tail.addView(Ui.text(host, goneText ?: "", 15f, pal.muted).apply { setPadding(Ui.dp(host, 8), Ui.dp(host, 16), 0, 0) })
    }

    private fun problem(text: String) {
        stopPull()
        status.text = "$name · $text"
        status.setTextColor(pal.muted)
    }

    // --- drawing -------------------------------------------------------------------------------------------------

    private fun entries(turns: JSONArray): List<ChatLogic.Entry> = (0 until turns.length()).map {
        val t = turns.getJSONObject(it)
        ChatLogic.Entry(t.optString("id"), (t.optString("text") + "|" + t.optString("role") + "|" + t.optJSONArray("images") +
            "|" + t.optString("pending")).hashCode(), t.optString("at"), t.optString("role"))
    }

    /** The chat fetched while the app lock was up (FirstScreen): drawn as the saved one is, until the live feed answers. */
    fun offer(json: JSONObject, asked: Long) {
        if (active) { draw(json, asked); return }
        held = json to asked
        host.window.decorView.removeCallbacks(loader)
        host.window.decorView.postDelayed(loader, SETTLE_MS)
    }

    private fun draw(json: JSONObject, asked: Long) {
        if (gone || !FirstLogic.newer(asked, liveAt) || json.optString("version").isEmpty()) return
        json.remove("dialog")   // its buttons wait for the live feed
        render(json, cached = true)
        cacheFile?.let { writeCache(it, json) }
    }

    private fun render(json: JSONObject, cached: Boolean) {
        if (!cached) { liveAt = System.currentTimeMillis(); stopPull(); onFeed(json) }
        last = json
        val st = json.optJSONObject("status")
        val word = if (cached) null else ChatLogic.typingWord(st?.optString("typing").orEmpty(), st?.optString("activity").orEmpty())
        status.text = if (word != null) "$name is $word…"
            else ChatLogic.statusLine(name, st?.optString("state") ?: "", st?.optString("label") ?: "") + if (cached) " · Updating…" else ""
        status.setTextColor(if (cached) pal.muted else pal.stateColor(st?.optString("state") ?: ""))
        val turns = json.optJSONArray("turns") ?: JSONArray()
        val fresh = entries(turns)
        val atBottom = atBottom()
        detachDivider()
        val plan = ChatLogic.plan(shown, fresh)
        if (plan != ChatLogic.Plan.Same) detachStrays()
        when (plan) {
            ChatLogic.Plan.Same -> {}
            ChatLogic.Plan.Rebuild -> {
                list.removeAllViews()
                shown.clear()
                loadedOlder = false
                for (i in 0 until turns.length()) { list.addView(turnView(turns.getJSONObject(i))); shown.add(fresh[i]) }
                hasOlder = json.optBoolean("has_older")
            }
            is ChatLogic.Plan.Append -> {
                while (shown.size > plan.dropFrom) { shown.removeAt(shown.size - 1); list.removeViewAt(list.childCount - 1) }
                for (i in plan.addFrom until turns.length()) { list.addView(turnView(turns.getJSONObject(i))); shown.add(fresh[i]) }
                if (plan.dropFrom == 0) hasOlder = json.optBoolean("has_older")
                // Keep at most ChatLogic.MAX_ROWS turns in memory (rt-001308af7ada); the dropped ones load again on scroll up.
                val drop = ChatLogic.trimFront(shown.size, loadedOlder)
                if (drop > 0) {
                    repeat(drop) { shown.removeAt(0); list.removeViewAt(0) }
                    hasOlder = true
                }
            }
        }
        attachDivider()
        refreshTail()
        showTyping(word)
        showOlderRow()
        if (cacheFile != null && !cached) writeCache(cacheFile, json)
        if (!cached) liveSinceEnter = true
        when {
            // The opening place, again with each list until the live one has drawn (1.6.0).
            active && !positioned -> position(final = !cached && sharedDone)
            atBottom || scrollToEnd -> toEnd()
            // Scrolled up: never pulled down; the jump button's count goes up instead.
        }
        scrollToEnd = false
        scroll.post { trackSeen(); updateJump() }
        FirstScreen.mark(list, "chat saved=$cached on=$active")
    }

    // --- 1.6.0: read point, dashed line, jump button --------------------------------------------------------------

    /** Within a couple of lines of the newest message (the jump button hides; new turns scroll into view). */
    private fun atBottom(): Boolean = remaining() <= Ui.dp(host, 48)

    private fun remaining(): Int = content.height - (scroll.scrollY + scroll.height)

    private fun readTurns(): List<ReadLogic.Turn> = shown.map { ReadLogic.Turn(it.id, it.at, it.role) }

    private fun enter() {
        active = true
        visit++
        liveSinceEnter = false
        userMoved = false
        jumping = false
        dividerId = null
        dividerUnread = null
        readKey?.let { read = ReadLogic.later(read, host.prefs.readPoint(it)) }
        if (readKey == null) {
            positioned = true
            sharedDone = true
            if (wasAtBottom) toEnd()
        } else {
            positioned = false
            sharedDone = Api.preview != null
            position(final = false)   // at once from the cached list, so the chat never flashes at the bottom first
            fetchShared()
            host.window.decorView.removeCallbacks(settle)
            host.window.decorView.postDelayed(settle, 4_000)   // the laptop is slow: stop waiting for the other device
        }
    }

    private fun leave() {
        wasAtBottom = atBottom()
        trackSeen(force = true)
        active = false
        visit++
        host.window.decorView.removeCallbacks(settle)
        readAtLeave = read
        postRead()
        dividerId = null
        dividerUnread = null
        detachDivider()
        setJump(false)
    }

    /**
     * Places the chat for this visit: with something new, the last read turn at the top and the dashed line above the
     * first new turn; with nothing new, the bottom (or where he left it, when he left it scrolled up). `final` ends
     * the opening, once both the live list and the other device's point are in: from then on what shows on screen
     * moves the read point. A drag of his own ends it at once and is never undone.
     */
    private fun position(final: Boolean) {
        if (!active || userMoved) return
        val turns = readTurns()
        val u = ReadLogic.unread(turns, read, hasOlder, ownIsRead)
        detachDivider()
        if (u == null || shown.isEmpty()) {
            dividerId = null
            dividerUnread = null
            if (wasAtBottom || read != readAtLeave) toEnd()
        } else {
            dividerId = shown[u.first].id
            dividerUnread = u
            attachDivider()
            val readId = if (u.first > 0) shown[u.first - 1].id else null
            afterLayout {
                if (userMoved || dividerId == null || divider.parent !== list) return@afterLayout
                val dividerTop = list.top + divider.top
                val i = readId?.let { id -> shown.indexOfFirst { it.id == id } } ?: -1
                val readTop = if (i >= 0) viewsOfTurns()[i]?.let { list.top + it.top } else null
                scroll.scrollTo(0, ReadLogic.entryScroll(readTop, dividerTop, scroll.height, Ui.dp(host, 8)))
            }
        }
        if (final) {
            afterLayout {
                if (positioned) return@afterLayout
                positioned = true
                host.window.decorView.removeCallbacks(settle)
                trackSeen()
                updateJump()
            }
        }
    }

    /** Whether his own turns count as read: in CoS they are his messages; in a worker's chat they are the brief and
     *  CoS's steers, not him (code review). */
    private val ownIsRead get() = readKey == "cos"

    /** Runs `f` once the next layout pass is done (a requested one, so it always comes), and only while this visit
     *  lasts. The listener is removed from the observer it was added to, so a dropped chat is never kept alive. */
    private fun afterLayout(f: () -> Unit) {
        val v = visit
        val vto = content.viewTreeObserver
        vto.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (vto.isAlive) vto.removeOnGlobalLayoutListener(this)
                else content.viewTreeObserver.removeOnGlobalLayoutListener(this)
                scroll.post { if (active && visit == v) f() }
            }
        })
        content.requestLayout()
    }

    /** The view of each shown turn, in order, the dashed line skipped (one pass: the code review found a per-turn
     *  search here made scrolling a long chat stutter). */
    private fun viewsOfTurns(): Array<View?> {
        val turns = (0 until list.childCount).map { list.getChildAt(it) }.filter { it !== divider && it !in strayViews }
        return Array(shown.size) { i -> turns.getOrNull(i) }
    }

    private fun detachStrays() {
        strayViews.forEach { if (it.parent === list) list.removeView(it) }
        strayViews.clear()
        straySig = ""
    }

    /** Each one before the first turn that is later than it. Drawn again only when one changed, so a tap on its button never lands on
     *  a view that just went. */
    private fun attachStrays() {
        val all = strays().sortedBy { it.at }
        val sig = all.joinToString("\n") { it.sig }
        if (sig == straySig) return
        detachStrays()
        straySig = sig
        if (all.isEmpty()) return
        val times = shown.map { OutboxLogic.millis(it.at) }
        val views = viewsOfTurns()
        for (s in all) {
            val v = s.build()
            val before = views.getOrNull(OutboxLogic.place(s.at, times))
            list.addView(v, if (before == null) list.childCount else list.indexOfChild(before).let { i -> if (i > 0 && list.getChildAt(i - 1) === divider) i - 1 else i })
            strayViews.add(v)
        }
    }

    /** The first message that didn't send, near the top of the page. */
    fun goToStray() { wantStray = true; showStray() }

    private fun showStray() {
        val v = strayViews.firstOrNull() ?: return
        if (!wantStray || !active) return
        wantStray = false
        userMoved = true
        positioned = true
        scroll.post { if (v.parent === list) scroll.smoothScrollTo(0, (list.top + v.top - Ui.dp(host, 24)).coerceAtLeast(0)) }
    }

    private fun detachDivider() { if (divider.parent === list) list.removeView(divider) }

    /** The line above its turn, with the count; gone when that turn left the list. */
    private fun attachDivider() {
        val id = dividerId ?: return
        if (!active) return
        val i = shown.indexOfFirst { it.id == id }
        if (i < 0) return
        dividerUnread?.let {
            // The count follows what came in since, while the line itself stays put for this visit.
            val now = ReadLogic.Unread(i, (i until shown.size).count { k -> ReadLogic.counts(shown[k].role) }, it.more && hasOlder)
            dividerLabel.text = ReadLogic.label(now)
            divider.contentDescription = ReadLogic.label(now) + " below"
        }
        if (divider.parent !== list) list.addView(divider, viewsOfTurns().getOrNull(i)?.let { list.indexOfChild(it) } ?: list.childCount)
    }

    /** Moves the read point to the newest turn on screen (a turn whose top and first lines show), once the opening
     *  place is final. `force` (leaving) reads it too, on the same terms. */
    private fun trackSeen(force: Boolean = false) {
        if (readKey == null || shown.isEmpty() || !positioned) return
        if (!active && !force) return
        if (!userMoved && !liveSinceEnter) return   // only the cached list has drawn: nothing on it is proven seen
        val views = viewsOfTurns()
        val n = shown.size
        val tops = IntArray(n)
        val heights = IntArray(n)
        for (i in 0 until n) {
            val v = views[i] ?: return
            tops[i] = list.top + v.top
            heights[i] = v.height
        }
        val seen = ReadLogic.lastSeen(tops, heights, scroll.scrollY + scroll.height, Ui.dp(host, 40))
        val next = ReadLogic.advance(readTurns(), read, seen) ?: return
        read = next
        host.prefs.setReadPoint(readKey, next)
        host.window.decorView.removeCallbacks(postSoon)
        host.window.decorView.postDelayed(postSoon, 5_000)
    }

    /** Sends the read point to the laptop, so his other device opens at the same place. */
    private fun postRead() {
        host.window.decorView.removeCallbacks(postSoon)
        val key = readKey ?: return
        val p = read ?: return
        if (p == posted || Api.preview != null) return
        posted = p
        Thread {
            // An older laptop answers 404 (nothing to retry); any other refusal or no answer tries again next time.
            val ok = try {
                host.api.postJson("/api/read", org.json.JSONObject().put("chat", key).put("id", p.id).put("at", p.at), 10)
                    .first.let { it in 200..299 || it == 404 }
            } catch (e: Exception) { false }
            if (!ok) host.runOnUiThread { if (posted == p) posted = null }
        }.start()
    }

    /** The point the other device left on the laptop; the later of the two wins. The opening waits for it (up to the
     *  4 s settle), so the dashed line never covers what he already read on the other device. */
    private fun fetchShared() {
        val key = readKey ?: return
        if (Api.preview != null) return
        val v = visit
        Thread {
            val got = try {
                host.api.getJson("/api/read?chat=" + java.net.URLEncoder.encode(key, "UTF-8"), 8)
            } catch (e: Exception) { null }
            val p = got?.let { j -> ReadLogic.Point(j.optString("id"), j.optString("at")).takeIf { it.id.isNotBlank() && it.at.isNotBlank() } }
            host.runOnUiThread {
                val merged = ReadLogic.later(read, p)
                val changed = merged != read
                if (changed) {
                    read = merged
                    merged?.let { host.prefs.setReadPoint(key, it) }
                    posted = merged
                } else if (p != null && p != read) {
                    postRead()   // this device is ahead: tell the laptop
                }
                if (!active || visit != v) return@runOnUiThread
                val wasWaiting = !sharedDone
                sharedDone = true
                when {
                    positioned -> updateJump()
                    wasWaiting || changed -> position(final = liveSinceEnter)
                }
            }
        }.start()
    }

    private fun buildDivider(): View {
        val row = Ui.hbox(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(host, 4), Ui.dp(host, 10), Ui.dp(host, 4), Ui.dp(host, 6))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val dash = View(host).apply {
            // A dashed stroke draws only in software on some GPUs; the line is tiny, so it costs nothing.
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.LINE
                setStroke(Ui.dp(host, 2), pal.error, Ui.dpf(host, 7f), Ui.dpf(host, 5f))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(dash, LinearLayout.LayoutParams(0, Ui.dp(host, 8), 1f))
        dividerLabel.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        dividerLabel.setPadding(Ui.dp(host, 10), 0, Ui.dp(host, 4), 0)
        row.addView(dividerLabel)
        return row
    }

    private fun buildJump(): View {
        val frame = android.widget.FrameLayout(host).apply {
            contentDescription = "Jump to the newest message"
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            setOnClickListener { jumpToEnd() }
        }
        val circle = android.widget.ImageView(host).apply {
            setImageResource(R.drawable.ic_arrow_down)
            imageTintList = Ui.tint(pal.ink)
            scaleType = android.widget.ImageView.ScaleType.CENTER
            background = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(pal.line),
                pal.rounded(pal.cardHigh, Ui.dpf(host, 24f), Ui.dp(host, 1), pal.line), null)
            elevation = Ui.dpf(host, 4f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            isDuplicateParentStateEnabled = true
        }
        frame.addView(circle, android.widget.FrameLayout.LayoutParams(Ui.dp(host, 48), Ui.dp(host, 48), Gravity.CENTER))
        jumpBadge.apply {
            textSize = 11f
            setTextColor(pal.onAccent)
            typeface = TodayLook.face(host, 600)
            gravity = Gravity.CENTER
            minWidth = Ui.dp(host, 20)
            minHeight = Ui.dp(host, 20)
            setPadding(Ui.dp(host, 5), 0, Ui.dp(host, 5), 0)
            background = pal.rounded(pal.accent, Ui.dpf(host, 10f))
            elevation = Ui.dpf(host, 5f)
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(jumpBadge, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
            Ui.dp(host, 20), Gravity.TOP or Gravity.END))
        return frame
    }

    /** Shown whenever he is scrolled up from the bottom, with the count of new messages below. */
    private fun updateJump() {
        if (!active || shown.isEmpty()) { setJump(false); return }
        if (jumping && atBottom()) jumping = false
        val n = ReadLogic.badge(readTurns(), read, ownIsRead)
        jumpBadge.text = ReadLogic.badgeText(n)
        jumpBadge.visibility = if (n > 0) View.VISIBLE else View.GONE
        jump.contentDescription = if (n > 0) "Jump to the newest message, $n new" else "Jump to the newest message"
        setJump(!jumping && remaining() > Ui.dp(host, 96))
    }

    private fun setJump(show: Boolean) {
        if (show == jumpShown) return
        jumpShown = show
        jump.animate().cancel()
        if (show) {
            jump.visibility = View.VISIBLE
            jump.alpha = 0f
            jump.scaleX = 0.8f
            jump.scaleY = 0.8f
            jump.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).start()
        } else {
            jump.animate().alpha(0f).scaleX(0.8f).scaleY(0.8f).setDuration(120)
                .withEndAction { if (!jumpShown) jump.visibility = View.GONE }.start()
        }
    }

    /** The jump button: a smooth scroll to the newest message; the button hides on the way. */
    private fun jumpToEnd() {
        userMoved = true
        positioned = true
        jumping = true
        host.window.decorView.removeCallbacks(settle)
        setJump(false)
        scroll.post { scroll.smoothScrollTo(0, content.height) }
    }

    /** Rebuilds only the tail (messages on their way) and the unsent ones that changed; never the turns. */
    fun refreshTail() {
        attachStrays()
        showStray()
        tail.removeAllViews()
        tailViews().forEach { tail.addView(it) }
        if (list.childCount == 0 && tail.childCount == 0) {
            tail.addView(Ui.text(host, if (last == null) "Loading…" else "No messages yet.", 15f, pal.muted).apply {
                setPadding(Ui.dp(host, 8), Ui.dp(host, 16), 0, 0)
            })
        }
    }

    /** To the newest message without moving focus (fullScroll moved it to the last bubble and closed the keyboard). */
    fun toEnd() {
        scrollToEnd = true
        scroll.post { scroll.scrollTo(0, content.height); scrollToEnd = false }
    }

    private var atStart = false

    /** "Load earlier" at the top whenever older turns exist, so a chat that fits on the screen (and so never
     *  scrolls) can still page back; scrolling to the top loads them too. */
    private fun showOlderRow() {
        if (loadingOlder) return
        when {
            hasOlder && shown.isNotEmpty() -> {
                olderRow.text = "Load earlier"
                olderRow.setTextColor(pal.accent)
                olderRow.isClickable = true
                olderRow.visibility = View.VISIBLE
            }
            atStart -> {
                olderRow.text = "Start of what the laptop keeps for this session."
                olderRow.setTextColor(pal.muted)
                olderRow.isClickable = false
                olderRow.visibility = View.VISIBLE
            }
            else -> olderRow.visibility = View.GONE
        }
    }

    private fun buildTyping() {
        val bubble = Ui.hbox(host).apply {
            background = pal.rounded(pal.card, Ui.dpf(host, 18f))
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        bubble.addView(typingText)
        for ((i, d) in dots.withIndex()) {
            d.background = pal.rounded(pal.muted, Ui.dpf(host, 3f))
            d.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            bubble.addView(d, LinearLayout.LayoutParams(Ui.dp(host, 6), Ui.dp(host, 6)).apply { marginStart = Ui.dp(host, if (i == 0) 8 else 4) })
            dotAnims.add(android.animation.ObjectAnimator.ofFloat(d, "alpha", 0.25f, 1f).apply {
                duration = 450
                startDelay = i * 150L
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
            })
        }
        typing.setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 2))
        typing.addView(bubble, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = Ui.dp(host, 24)
        })
    }

    /** Shows or hides the typing bubble in place: the turns are never rebuilt for it. */
    private fun showTyping(word: String?) {
        if (word == null || gone) {
            if (typing.visibility != View.GONE) { typing.visibility = View.GONE; dotAnims.forEach { it.cancel() }; dots.forEach { it.alpha = 1f } }
            return
        }
        typingText.text = "$name is $word"
        typing.contentDescription = "$name is $word"
        if (typing.visibility != View.VISIBLE) { typing.visibility = View.VISIBLE; dotAnims.forEach { it.start() } }
    }

    private fun loadOlder() {
        if (!hasOlder || loadingOlder || shown.isEmpty()) return
        loadingOlder = true
        olderRow.text = "Loading earlier messages…"
        olderRow.isClickable = false
        olderRow.visibility = View.VISIBLE
        val first = shown.first().id
        Thread {
            val got = try { host.api.getJson(olderPath(first), 30) } catch (e: Exception) { null }
            host.runOnUiThread {
                loadingOlder = false
                if (got == null) { olderRow.text = "Earlier messages did not load. Tap to try again."; olderRow.isClickable = true; return@runOnUiThread }
                val turns = got.optJSONArray("turns") ?: JSONArray()
                val older = entries(turns)
                val add = ChatLogic.olderToAdd(shown.map { it.id }, older.map { it.id })
                val before = content.height
                val y = scroll.scrollY
                detachStrays()
                add.reversed().forEach { i ->
                    list.addView(turnView(turns.getJSONObject(i)), 0)
                    shown.add(0, older[i])
                }
                hasOlder = got.optBoolean("has_older") && add.isNotEmpty()
                if (add.isNotEmpty()) loadedOlder = true
                atStart = !hasOlder
                if (divider.parent === list) { detachDivider(); attachDivider() }   // "More than N" no longer, once all loaded
                attachStrays()
                showOlderRow()
                // Keep the message under the finger where it was.
                scroll.post { scroll.scrollTo(0, y + (content.height - before)) }
            }
        }.start()
    }

    private fun turnView(t: JSONObject): View = when (t.optString("role")) {
        "activity" -> activityLine(t.optString("text"))
        // An answer sent from the Inbox, echoed into CoS (1.4): the owner's own bubble with a "From Inbox" caption.
        "inbox" -> bubble("user", ChatLogic.inboxEchoText(t.optString("text")), time(t.optString("at")), "", ids(t), caption = "From Inbox")
        "report" -> reportCard(t.optString("text"), time(t.optString("at")))
        // 1.5.3: a phone message CoS has not shown yet, at the time it was sent, with its state.
        else -> bubble(t.optString("role"), t.optString("text"), time(t.optString("at")),
            ChatLogic.pendingNote(t.optString("pending")), ids(t), sending = t.optString("pending") in setOf("queued", "sending"),
            onLong = onOwnLongPress?.takeIf { t.optString("role") == "user" }?.let { f -> { v: View -> f(t, v) } },
            below = if (t.optString("role") == "user") ownRow(t) else null)
    }

    fun ids(o: JSONObject): List<String> {
        val a = o.optJSONArray("images") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    }

    private fun activityLine(text: String): View = Ui.hbox(host).apply {
        setPadding(Ui.dp(host, 10), Ui.dp(host, 4), Ui.dp(host, 10), Ui.dp(host, 4))
        addView(ImageView(host).apply { setImageResource(R.drawable.ic_terminal); imageTintList = Ui.tint(pal.muted) },
            LinearLayout.LayoutParams(Ui.dp(host, 14), Ui.dp(host, 14)))
        // Wraps in full (1.7.0; Abhi, Dec 12 2026: "This little info message is cut off" at two lines).
        addView(Ui.text(host, text, 12f * scale, pal.muted).apply { setPadding(Ui.dp(host, 6), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = text
    }

    /** A report or callback: a compact card, folded to a few lines with a tap to expand. */
    private fun reportCard(text: String, at: String): View {
        val wrap = Ui.vbox(host).apply { setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 2)) }
        wrap.addView(Ui.text(host, listOf("Report", at).filter { it.isNotEmpty() }.joinToString(" · "), 12f * scale, pal.muted).apply {
            setPadding(Ui.dp(host, 8), 0, Ui.dp(host, 8), Ui.dp(host, 3))
        })
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = Ui.dp(host, 12)
        }
        if (TableLogic.has(text)) { wrap.addView(tableReport(text), lp); return wrap }
        val body = md(text, 14f, pal.ink).apply {
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            background = pal.rounded(pal.report, Ui.dpf(host, 14f))
            maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        body.setOnClickListener { body.maxLines = if (body.maxLines == 6) Int.MAX_VALUE else 6 }
        body.contentDescription = null
        wrap.addView(body, lp)
        return wrap
    }

    /** A report with a table (2.0.0): whole when it's short, else six lines of plain text and "Show the table". */
    private fun tableReport(text: String): View {
        val card = Ui.vbox(host).apply { background = pal.rounded(pal.report, Ui.dpf(host, 14f)) }
        val side = Ui.dp(host, 14)
        val top = Ui.dp(host, 10)
        fun drawn() = MdView.of(host, pal, text, { host.openLink(it) }) { md(it, 14f, pal.ink) }
        if (TableLogic.short(text)) {
            card.setPadding(side, top, side, top)
            card.addView(drawn())
            return card
        }
        card.setPadding(side, top, side, 0)
        val lines = md(text, 14f, pal.ink).apply { maxLines = 6; ellipsize = android.text.TextUtils.TruncateAt.END }
        val toggle = Ui.text(host, "Show the table", 14f * scale, pal.accent)
        var full: View? = null   // built when it first opens
        var open = false
        fun flip() {
            open = !open
            val whole = full ?: drawn().also { full = it; card.addView(it, 0) }
            whole.visibility = if (open) View.VISIBLE else View.GONE
            lines.visibility = if (open) View.GONE else View.VISIBLE
            toggle.text = if (open) "Show less" else "Show the table"
        }
        toggle.apply {
            minHeight = Ui.touch(host)
            gravity = Gravity.CENTER_VERTICAL
            androidx.core.view.ViewCompat.setAccessibilityDelegate(this, TodayLook.ButtonRole)
            setOnClickListener { flip() }
        }
        lines.setOnClickListener { flip() }
        card.addView(lines)
        card.addView(toggle)
        return card
    }

    fun bubble(role: String, text: String, at: String, note: String, images: List<String> = emptyList(),
               local: List<Attachments.Item> = emptyList(), sending: Boolean = false, caption: String = "",
               onLong: ((View) -> Unit)? = null, below: View? = null): View {
        val mine = role == "user"
        val wrap = Ui.vbox(host).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 2))
        }
        val who = if (mine) "You" else name
        val warn = ChatLogic.isWarning(note)
        wrap.addView(Ui.text(host, listOf(who, caption, at, note).filter { it.isNotEmpty() }.joinToString(" · "), 12f * scale,
            if (warn) pal.error else if (note.isNotEmpty()) pal.accent else pal.muted).apply {
            setPadding(Ui.dp(host, 8), 0, Ui.dp(host, 8), Ui.dp(host, 3))
            if (note.isNotEmpty()) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // 1.9.1 (rt-420b8c5554fa): a <details> block in a CoS or worker turn is a collapsed fold, other HTML tags out.
        val parts = if (mine) listOf(ChatFolds.Part.Text(text)) else ChatFolds.split(text)
        val body: View = if (parts.size == 1 && parts[0] is ChatFolds.Part.Text) {
            val words = (parts[0] as ChatFolds.Part.Text).markdown
            if (mine) md(words, 16f, pal.mineInk) else MdView.of(host, pal, words, { host.openLink(it) }) { md(it, 16f, pal.ink) }
        } else Ui.vbox(host).apply {
            parts.forEachIndexed { n, p ->
                when (p) {
                    is ChatFolds.Part.Text -> addView(MdView.of(host, pal, p.markdown, { host.openLink(it) }) { md(it, 16f, pal.ink) }.apply {
                        if (n > 0) setPadding(0, Ui.dp(host, 8), 0, 0)
                    })
                    is ChatFolds.Part.Fold -> addView(BriefCard.detailsFold(host, pal, p.title, p.markdown, scale,
                        { host.openLink(it) }, "$role|$at|$n|${p.title}", openFolds))
                }
            }
        }
        body.apply {
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            background = pal.rounded(if (mine) pal.mine else pal.card, Ui.dpf(host, 18f))
            if (sending) alpha = 0.75f
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (mine) lp.marginStart = Ui.dp(host, 48) else lp.marginEnd = Ui.dp(host, 24)
        if (onLong != null) {
            // A long-press opens the message's menu (Copy is in it), in place of the text selection.
            body.setOnLongClickListener { onLong(it); true }
            wrap.setOnLongClickListener { onLong(it); true }
            wrap.isLongClickable = true
        }
        if (text.isNotBlank() || (images.isEmpty() && local.isEmpty())) wrap.addView(body, lp)
        if (local.isNotEmpty()) wrap.addView(Thumbs.localRow(host, local.map { it.thumb }).apply { if (sending) alpha = 0.75f })
        else if (images.isNotEmpty()) wrap.addView(Thumbs.row(host, images, mine))
        if (below != null) wrap.addView(below, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrap
    }

    private fun md(text: String, sp: Float, color: Int) = TextView(host).apply {
        this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
        textSize = sp * scale
        setTextColor(color)
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
        // 1.9.x (rt-2b6ac204e34d): Read aloud and Quote beside Copy in the long-press bar.
        host.readAloud.attach(this) { q -> quoteIntoBox(q) }
    }

    /** Quote (1.9.x): the selected words go into this chat's reply box as a quote, the box focused. Nothing is sent. */
    private fun quoteIntoBox(q: String) {
        if (!composer.view.isShown) { host.snack(view, "This chat has no reply box. Copy the words instead."); return }
        val box = composer.box
        box.setText(ReadAloudLogic.withQuote(box.text?.toString().orEmpty(), q))
        box.setSelection(box.text?.length ?: 0)
        box.requestFocus()
        val imm = host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.showSoftInput(box, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    fun time(at: String): String = try {
        DateTimeFormatter.ofPattern("h:mm a").withZone(ZoneId.systemDefault()).format(Instant.parse(at))
    } catch (e: Exception) { "" }

    // --- cache (app private storage; backups and device transfer are off for the whole app) ------------------------

    private fun readCache(name: String): JSONObject? = try {
        File(host.filesDir, name).takeIf { it.isFile }?.readText()?.let { JSONObject(it) }
    } catch (e: Exception) { null }

    private companion object {
        const val SETTLE_MS = 1_500L
        val SAVER: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
    }
    private var cachedVersion = ""

    private fun writeCache(name: String, json: JSONObject) {
        val v = json.optString("version")
        if (v == cachedVersion) return
        cachedVersion = v
        val text = json.toString()
        val dir = host.filesDir
        SAVER.execute {
            try {
                val tmp = File(dir, "$name.tmp")
                tmp.writeText(text)
                val file = File(dir, name)
                if (!host.prefs.paired || !tmp.renameTo(file)) tmp.delete()
                if (!host.prefs.paired) file.delete()   // a Forget between the check and the rename
            } catch (e: Exception) {
            }
        }
    }
}
