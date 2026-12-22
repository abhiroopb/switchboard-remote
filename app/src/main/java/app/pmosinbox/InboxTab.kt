package app.pmosinbox

import android.os.Handler
import android.os.Looper
import android.text.method.LinkMovementMethod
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
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import org.json.JSONArray
import org.json.JSONObject

/**
 * The native inbox. Only the laptop's live list, as cards.
 *
 * Switchboard 1.4 (rt-9b8284b7ed62; the owner, Dec 10 2026):
 * - Two sections with counts, Needs you and Done for you, plus a Dismissed filter. A Needs you card shows the
 *   situation in a sentence or two and every option as a full-width row: a bold label, one or two sentences, and
 *   "Recommended" with its reason on the lean ("Default" when there is no lean, "Your step" on a step only the
 *   owner can do). Buttons that are not choices (Done, Snooze, Do it for me, Not needed) sit under the rows.
 *   A Done for you card is the report's title, its situation and its links.
 * - A tap opens the question as a full-screen page (it replaces the bottom sheet, whose scroll dragged the sheet
 *   down), with the whole body, the option rows and the same composer as the CoS tab. On the tablet it is the
 *   right-hand pane.
 * - Sending an option is one tap, with no confirm dialog: the line shows at once with Undo for 4 seconds, then the
 *   answer goes.
 * - Swipe left dismisses (the worker keeps its default and the question stays answerable under Dismissed); swipe
 *   right is later, 3 hours, then it comes back with a new notification. Both have Undo, the overflow menu and
 *   accessibility actions.
 * - A laptop still on protocol 7 gets the 1.3 list with the new layout: no sections, no swipes.
 *
 * Switchboard 1.5.6 (rt-6fba775f0425; Abhi, Dec 11 2026: "I need a to do list in my inbox. So it's split between what
 * needs me, what's been done, and a to do list that would include things that I need to do in the physical world"):
 * - Three sections, Needs you, Done and To-do (Dismissed shows only when something is dismissed). To-do is his own
 *   open to-dos from the laptop's list ("todos", protocol 10), grouped Overdue or P0, Today, This week, Later and No
 *   date, each with its priority and due day. Done on one closes it on the laptop (/api/inbox/act). The box under the
 *   list adds one, typed or dictated (/api/inbox/todo). A laptop without "todos" shows no To-do section, and the
 *   quiet Later row it sends to older apps is not drawn here when "todos" is present.
 *
 * Switchboard 1.8.2 (rt-ce20684405ea; Abhi on plane Wi-Fi, Dec 12 2026: "inbox is very slow"): the last list drawn
 * here shows at once on open, dimmed under a Refreshing line, instead of "Loading…"; sends and swipes wait for the live
 * list. The list comes with lite=1 (cards cut to what the list draws), and a cut card is fetched whole when it is
 * opened (InboxCache).
 *
 * Kept from 1.2.2: every answer carries a client id and a lost reply is retried with it (never sent twice); a list
 * the laptop cannot refresh says so at the top and dims.
 */
class InboxTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val tablet = Ui.twoPane(host)
    private val frame = FrameLayout(host)
    private val swipe = SwipeRefreshLayout(host)
    // 1.5 alignment (rt-13c48172fe6d, the owner: "the alignment is a little off for needs you and done for you compared
    // to the column on the right"): the header and the cards share one left and right edge, and on the tablet the
    // list's header band and first card line up with the detail pane's title row and first line.
    private val list = Ui.vbox(host, if (tablet) 16 else 12, 0).apply { setPadding(paddingLeft, Ui.dp(host, 2), paddingRight, Ui.dp(host, 8)) }
    private val detailPane = FrameLayout(host)
    private val handler = Handler(Looper.getMainLooper())
    override val view: View get() = frame

    private var last: JSONObject? = null
    private var selected: String? = null
    private var problem = ""
    private var section = "needs"

    /** An answer sent from this device, shown until the laptop's own answer row takes over. */
    private class Pending(val line: String, val clientId: String) {
        var held = false
        var checking = false
        var accepted = false
        fun text() = when {
            held -> line
            checking -> "Sent. Checking it reached the laptop…"
            accepted -> line.replaceFirst("Sending", "Sent").replaceFirst("Closing", "Sent: closing")
            else -> line
        }
    }
    private val pending = LinkedHashMap<String, Pending>()
    /** Client ids (and job ids) of answers this device sent, so their Delivered line shows for a minute. */
    private val mine = HashMap<String, Long>()
    /** Cards swiped or put off here, hidden until the laptop's list moves them. */
    private val hiddenHere = HashSet<String>()
    private var lastOkAt = 0L
    private var jobClients: Set<String> = emptySet()
    private var stale = false
    private var sheet: BottomSheetDialog? = null
    /** The open question page on the phone, and the composer kept per question (draft text and images). */
    private var page: View? = null
    private var pageKey: String? = null
    private val composers = HashMap<String, Composer>()
    /** A line at the top of an open page (1.4): the question settled while it was open, or a send got a 409. */
    private val pageNotes = HashMap<String, String>()
    private var pageBanner: TextView? = null
    private var pageBannerKey: String? = null
    /** Went with default: collapsed to one row until tapped. */
    private var defaultedOpen = false
    /** Done, nothing to read (1.9.1, rt-f60e87695a0f): folded under its header until tapped. */
    private var fyiOpen = false
    private val scroller = ScrollView(host)
    /** Read cards moved back from here, hidden from Read until the laptop's list moves them. */
    private val movedBack = HashSet<String>()

    /** Only the list saved on this device is up (1.8.2, InboxCache): dimmed, with a Refreshing line, and no sends. */
    private var fromCache = false
    /** The Refreshing line over the saved list. */
    private var refreshView: View? = null
    /** The open phone page shows a cut card (its whole copy has not landed). */
    private var pageCut = false
    /** The open page's scroll view (phone page, or the tablet's detail pane), kept across a redraw. */
    private var pageScroll: ScrollView? = null
    private var savedVersion = ""
    /** Cards fetched whole (1.8.2) when opened from the lite list, by key; each keeps its own version. */
    private val whole = HashMap<String, JSONObject>()
    private val wholeFailed = HashSet<String>()
    private val fetching = HashSet<String>()

    private val poller = Poller(host, "inbox-poll", InboxCache.FEED, { fresh(it) }, { problem = it; renderProblem() })

    private val toggle = MaterialButtonToggleGroup(host).apply { isSingleSelection = true; isSelectionRequired = true }
    private val segNeeds = seg("Needs you", "needs")
    private val segDone = seg("Done", "done")
    private val segTodo = seg("To-do", "todo")
    private val segDismissed = seg("Dismissed", "dismissed")
    /** Adds one of the owner's own to-dos (1.5.6): words only, typed or dictated. Shown under the To-do list. */
    private val todoComposer = Composer(host, "Add a to-do: type or tap the mic", "todo:add",
        withImages = false) { text, _ -> addTodo(text) }
    private val header = Ui.hbox(host).apply {
        val side = Ui.dp(host, if (tablet) 16 else 12)
        setPadding(side, Ui.dp(host, 8), side, Ui.dp(host, 8))
        minimumHeight = Ui.dp(host, HEADER_DP)
        visibility = View.GONE
    }

    /** 1.9.2 (rt-ae8edcee21a6): the five top tabs, in a row that scrolls sideways (five chips need about 500dp). */
    private val tabToggle = MaterialButtonToggleGroup(host).apply { isSingleSelection = true; isSelectionRequired = true }
    private val tabChips = (InboxTabs.ORDER + InboxTabs.LATER_ALL).associateWith { id -> seg(InboxTabs.LABELS.getValue(id), id).apply {
        // A chip keeps its natural width so its name and count are never cut; the row scrolls instead.
        maxLines = if (largeText) 2 else 1
        setPaddingRelative(Ui.dp(host, 14), 0, Ui.dp(host, 14), 0)
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeWithDefaults(this, androidx.core.widget.TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
        textSize = 14f
    } }
    private val tabRow = android.widget.HorizontalScrollView(host).apply {
        isHorizontalScrollBarEnabled = false
        isHorizontalFadingEdgeEnabled = true   // a cut chip at the edge reads as "more this way" (design review)
        setFadingEdgeLength(Ui.dp(host, 24))
        visibility = View.GONE
    }
    /** Other's groups that are open (1.9.2). */
    private val openGroups = HashSet<String>()
    /** The laptop sends the Inbox as tabs (1.9.2): set on every render. */
    private var tabsMode = false
    /** The laptop sends three tabs (1.9.3, rt-ef5d52d82608): Action, To read and Later share the row's width. */
    private var tabs3 = false
    /** The layout the chip row was last laid out for, so a poll never lays it out again. */
    private var chipsFor: Boolean? = null
    /** The tab the chip row last scrolled to. */
    private var scrolledTo = ""

    init {
        toggle.addView(segNeeds)
        toggle.addView(segDone)
        toggle.addView(segTodo)
        toggle.addView(segDismissed)
        toggle.check(segNeeds.id)
        // The three segments share the header's width, so its right edge is the cards' right edge (1.4.1 scrolled it
        // sideways and cut "Dismissed" off on the Pixel).
        header.addView(toggle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (b in listOf(segNeeds, segDone, segTodo, segDismissed)) {
            b.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (largeText) b.maxLines = 2   // after addView: the toggle group sets every button to one line (segText)
        }
        for (id in InboxTabs.ORDER + InboxTabs.LATER_ALL) tabToggle.addView(tabChips.getValue(id))
        for (b in tabChips.values) {
            b.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            b.maxLines = if (largeText) 2 else 1
        }
        tabRow.addView(tabToggle)
        header.addView(tabRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        scroller.apply { isFillViewport = true; addView(list) }
        swipe.addView(scroller)
        swipe.setOnRefreshListener { poller.now() }
        swipe.setColorSchemeColors(pal.accent)
        val left = Ui.vbox(host)
        left.addView(header)
        left.addView(swipe, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        left.addView(todoComposer.view)
        todoComposer.setVisible(false)
        if (tablet) {
            val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f))   // list and detail share the width: 44 / 56
            row.addView(View(host).apply { setBackgroundColor(pal.line) }, LinearLayout.LayoutParams(Ui.dp(host, 1), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(detailPane, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f))
            frame.addView(row)
        } else {
            frame.addView(Ui.column(left, 640))
        }
        // 1.8.2: the saved list draws in the init block at the end of this class, once every field exists.
        // 1.8.4: a held answer that goes, is cancelled or is refused redraws the list (its card comes back or leaves).
        host.onOutbox { last?.let { render(it) }; if (host.outbox.heldCards().values.any { it.state == OutboxLogic.SENT }) poller.now() }
    }

    /** The saved list, or null. A file that is damaged or too old is deleted (security review: never kept for ever). */
    private fun readSaved(): Pair<Long, JSONObject>? {
        val f = java.io.File(host.filesDir, InboxCache.FILE)
        if (!f.isFile || !host.prefs.paired) return null
        val got = try {
            InboxCache.decode(f.readText(), System.currentTimeMillis())?.let { it.first to JSONObject(it.second) }
        } catch (e: Exception) { null }
        if (got == null) f.delete()
        return got
    }

    private var savedAt = 0L

    /** The live list on disk for the next open: once per version (again after a minute, so its time stays true), on
     *  one background thread so two saves never interleave, and never once the pairing is gone (code review). */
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
                val tmp = java.io.File(dir, InboxCache.FILE + ".tmp")
                tmp.writeText(text)
                val file = java.io.File(dir, InboxCache.FILE)
                if (!host.prefs.paired || !tmp.renameTo(file)) tmp.delete()
                // A Forget or revoke between the check and the rename: look again (security review, rt-8bb0f835075c).
                if (!host.prefs.paired) file.delete()
            } catch (e: Exception) {
            }
        }
    }

    /** Large text: the count on its own line under the name, so neither is ever cut. */
    private val largeText: Boolean get() = host.resources.configuration.fontScale > 1.05f
    private fun segText(name: String, count: Int): String = if (largeText) "$name\n$count" else "$name · $count"

    private fun seg(label: String, id: String): MaterialButton =
        MaterialButton(host, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.id = View.generateViewId()
            text = label
            isAllCaps = false
            textSize = 14f
            minHeight = Ui.dp(host, 40)
            insetTop = 0
            insetBottom = 0
            setPaddingRelative(Ui.dp(host, 6), 0, Ui.dp(host, 6), 0)
            // Large text wraps the count to a second line instead of cutting it ("Needs you ·…"); autosize keeps one
            // line at the default size (1.8.3, Abhi Sat Dec 19 2026 ~3:00 PM MYT: buttons wrap or stack, never clip).
            if (largeText) {
                // Shrinks to keep the name on its line at the largest sizes, so the count line is never pushed out.
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 13, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP)
            } else {
                maxLines = 1
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 11, 14, 1,
                    android.util.TypedValue.COMPLEX_UNIT_SP)
            }
            setOnClickListener { if (section != id) { section = id; selected = null; last?.let { render(it) } } }
        }

    override fun shown() {
        poller.stop()
        poller.start()   // always the live list on open, in one request: a list kept from before is never trusted
    }

    override fun hidden() {
        poller.stop()
        sheet?.dismiss()
    }

    override fun textSizeChanged() { detailFor = null; last?.let { render(it) } }

    fun reload() = poller.now()
    /** 1.9.x: a tap on the open Inbox tab, like a pull down on the list. */
    override fun refresh() {
        swipe.isRefreshing = true
        swipe.removeCallbacks(spinCap)
        swipe.postDelayed(spinCap, Tab.SPIN_CAP_MS)
        reload()
    }
    private val spinCap = Runnable { swipe.isRefreshing = false }
    fun destroy() = poller.stop()

    /** Back closes the open question page first, then leaves Read for Done (1.9.1), or a list opened from Other for
     *  Other (1.9.2). */
    fun back(): Boolean {
        if (page != null) { closePage(); return true }
        if (tabsMode && (section == InboxTabs.READ_LIST || section == InboxTabs.TODO_LIST)) {
            section = InboxTabs.parentOf(section, tabs3); selected = null; last?.let { render(it) }; return true
        }
        if (section == "read") { section = homeOrDone(); selected = null; last?.let { render(it) }; return true }
        return false
    }

    private val scale get() = host.prefs.textPercent / 100f
    private val v8 get() = last?.has("counts") == true

    // --- list ----------------------------------------------------------------------------------------------------

    private fun arr(json: JSONObject, vararg names: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        for (name in names) {
            val a = json.optJSONArray(name) ?: continue
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
        }
        return out
    }

    private fun needs(json: JSONObject) = arr(json, "asks", "steps")
    private fun allItems(json: JSONObject) = arr(json, "asks", "steps", "done", "read", "dismissed", "todos", "do_later")
    /** A laptop with the To-do section (protocol 10). Its `later` row is for older apps only. */
    private fun hasTodos(json: JSONObject) = json.has("todos")
    private fun current(key: String): JSONObject? = last?.let { j -> allItems(j).firstOrNull { it.optString("key") == key } }

    /** A list straight from the laptop: the only thing that clears the stale banner. */
    private fun fresh(json: JSONObject) {
        val sameAsSaved = sameAsSaved(json)
        stale = false
        fromCache = false
        lastOkAt = System.currentTimeMillis()
        sweepDrafts(json)
        val keys = allItems(json).map { it.optString("key") }.toSet()
        whole.keys.retainAll(keys)
        wholeFailed.retainAll(keys)
        if (sameAsSaved) undim(json) else render(json)
        save(json)
        keepOpenPageWhole()
        wanted?.let { w -> wanted = null; fromNotification(json, w) }
    }

    /** The live list is the saved one on screen (1.8.2): same version, no answer lines to add, nothing sent or swiped
     *  here. Then only the dimming and the Refreshing line go: rebuilding every card again cost about 1.5 s of main
     *  thread on the emulator, which held the live list back. */
    private fun sameAsSaved(json: JSONObject): Boolean {
        val shown = last ?: return false
        if (!fromCache || stale || pending.isNotEmpty() || hiddenHere.isNotEmpty()) return false
        if (json.optString("version").isEmpty() || json.optString("version") != shown.optString("version")) return false
        val counts = json.optJSONObject("counts") ?: return false
        if (counts.optInt("waiting", -1) < 0 && counts.optInt("needs_you", -1) < 0) return false
        val jobs = json.optJSONArray("answers") ?: JSONArray()
        return (0 until jobs.length()).none { jobs.getJSONObject(it).optString("state") in setOf("sending", "failed") }
    }

    private fun undim(json: JSONObject) {
        last = json
        problem = ""
        swipe.isRefreshing = false
        refreshView?.let { list.removeView(it) }
        refreshView = null
        for (i in 0 until list.childCount) list.getChildAt(i).alpha = 1f
        val counts = json.optJSONObject("counts")
        host.setBadge(MainActivity.TAB_INBOX, counts?.optInt("waiting", -1)?.takeIf { it >= 0 } ?: counts?.optInt("needs_you", 0) ?: 0)
        if (BuildConfig.DEBUG) markPaint("saved=false stale=false undimmed")
    }

    /** The open phone page follows the list (code review): a whole card that now matches its version is drawn, and
     *  a card whose version moved is fetched whole again, so the page never stays on "Loading the full card…". */
    private fun keepOpenPageWhole() {
        if (tablet) return
        val key = pageKey ?: return
        val cur = current(key) ?: return
        if (pageCut && wholeOf(cur) !== cur) redrawOpen(key) else fetchWhole(cur)
    }

    /** Debug and test builds only: logs on the first draw pass after a change, the paint the emulator timing reads
     *  (rt-ce20684405ea). Only states and counts, never card text. */
    private fun markPaint(what: String) {
        val vto = list.viewTreeObserver
        val once = object : android.view.ViewTreeObserver.OnDrawListener {
            var done = false
            override fun onDraw() {
                if (done) return
                done = true
                android.util.Log.i("SbInbox", "drawn $what")
                list.post { if (list.viewTreeObserver.isAlive) list.viewTreeObserver.removeOnDrawListener(this) }
            }
        }
        if (vto.isAlive) vto.addOnDrawListener(once)
        list.invalidate()
    }

    /** A saved draft whose question left the Inbox (answered elsewhere, or settled) is cleared (1.4). Only on a list
     *  straight from the laptop, and never for a question with an answer still on its way from here. */
    private fun sweepDrafts(json: JSONObject) {
        val keys = (allItems(json) + arr(json, "later")).map { it.optString("key") }.toSet()
        for (k in host.prefs.draftKeys("inbox:")) {
            val key = k.removePrefix("inbox:")
            if (key in keys || key in pending || key == pageKey || key == selected || key in pageNotes) continue
            host.prefs.setDraft(k, "")
            composers.remove(key)
        }
    }

    /** A tap on the ongoing notification's Open, Later 3h or Choose (1.4). It runs only after the app is unlocked
     *  (MainActivity routes it), against the live list, and a pick takes the same 4 s Undo as one made in the app. */
    class FromNotification(val action: String, val key: String, val letter: String)
    private var wanted: FromNotification? = null

    fun fromNotification(n: FromNotification) {
        wanted = n
        val home = if (tabsMode) InboxTabs.ACTION else "needs"
        if (section != home) { section = home; last?.let { render(it) } }
        poller.now()
    }

    private fun fromNotification(json: JSONObject, n: FromNotification) {
        if (n.key.isBlank()) return
        // A push's own key (1.8.1): an alert card, or the first card of the task it was about (TapTarget).
        val pushed = TapTarget.clean(n.key)
        val ordered = arr(json, "asks", "steps", "done", "dismissed", "do_later")
        val key = if (pushed.isEmpty()) n.key
            else TapTarget.pick(ordered.map { TapTarget.Card(it.optString("key"), it.optString("task_id")) }, pushed) ?: pushed
        val item = allItems(json).firstOrNull { it.optString("key") == key }
        if (item == null || key in pending) {
            host.snack(frame, TapTarget.goneLine(if (pushed.isEmpty()) "" else pushed))
            return
        }
        when (n.action) {
            "later" -> swipeAct(item, "later")
            "choose" -> {
                val o = options(item).firstOrNull { it.optString("letter") == n.letter }
                if (o == null) { host.snack(frame, "That option changed. Look again."); open(item) } else sendOption(item, o)
            }
            else -> open(item)
        }
    }

    private fun render(json: JSONObject) {
        last = json
        if (!stale) problem = ""
        swipe.isRefreshing = false
        val later = arr(json, "later")
        val laterKeys = later.map { it.optString("key") }.toSet()
        val inPlace = arr(json, "asks", "steps", "done", "todos", "do_later").map { it.optString("key") }.toSet()
        // A card hidden here stays hidden until the laptop's list moves it (or the swipe is undone).
        hiddenHere.retainAll { it in inPlace && it !in laterKeys }
        // Read is left out: a card marked read moves there, and its local line must end (code review, rt-f60e87695a0f).
        val allKeys = arr(json, "asks", "steps", "done", "dismissed", "todos", "do_later").map { it.optString("key") }.toSet()
        val jobs = json.optJSONArray("answers") ?: JSONArray()
        jobClients = (0 until jobs.length()).map { jobs.getJSONObject(it).optString("client_id") }.filter { it.isNotEmpty() }.toSet()
        // A local line stays until the laptop's own answer row takes over (same client id, or the ask's key) or the
        // ask has gone; a line still in its Undo window or checking a lost reply stays.
        pending.entries.retainAll { (k, p) -> p.held || (p.clientId !in jobClients && (p.checking || k in allKeys)) }

        // One section per card (1.5.6, rt-6fba775f0425): the laptop enforces it; a card id that still comes twice
        // shows once, in the first section that has it (Needs you, Done, Dismissed, To-do).
        val placed = HashSet<String>()
        // 1.8.4: a card whose answer is held on the phone stays out of the list, its line in its place, until the
        // answer goes (the laptop's own row takes over) or is cancelled (the card comes back).
        val heldHere = host.outbox.heldCards()
        val visible = { items: List<JSONObject> -> items.filter { val k = it.optString("key")
            k !in pending && k !in hiddenHere && k !in heldHere && placed.add(it.optString("card_id").ifBlank { k }) } }
        val needs = visible(needs(json))
        val done = visible(arr(json, "done"))
        // Done in two groups (1.9.1, rt-f60e87695a0f, Abhi: "split between workers that have completed and I don't
        // need to read or review vs workers where I asked a specific question"): a card the laptop marks "fyi" is
        // Done, nothing to read; every other card, and every card from an older laptop, is For you to read.
        val toRead = done.filter { it.optString("read_group") != "fyi" }
        val fyi = done.filter { it.optString("read_group") == "fyi" }
        val dismissed = visible(arr(json, "dismissed"))
        val todos = visible(arr(json, "todos"))
        // 1.9.2: what he moved to Do later (rt-e7b997f97d19 keeps it on the laptop, never on a timer).
        val doLater = visible(arr(json, "do_later"))
        // Read: what he marked read, still findable (the laptop keeps two days). Reached from the foot of Done.
        val readKeys = arr(json, "read").map { it.optString("key") }.toSet()
        movedBack.retainAll(readKeys)
        val read = visible(arr(json, "read").filter { it.optString("key") !in movedBack })
        val withTodos = hasTodos(json)
        // The badge is what waits on you: the laptop's counts.waiting (1.5.6; needs_you on older laptops), less what
        // this device has just sent or swiped. The section label counts the cards it shows, so the two always match
        // what is on screen ("Going with default" cards sit in Needs you but wait on nobody).
        val waitsHere = { it: JSONObject -> it.optString("group") != "defaulted" }
        val goneHere = needs(json).count { val k = it.optString("key"); waitsHere(it) && (k in pending || k in hiddenHere || k in heldHere) }
        val counts = json.optJSONObject("counts")
        val badgeN = (counts?.optInt("waiting", -1)?.takeIf { it >= 0 } ?: counts?.optInt("needs_you", -1)?.takeIf { it >= 0 })
            ?.let { (it - goneHere).coerceAtLeast(0) } ?: needs.count(waitsHere)
        if (!fromCache) host.setBadge(MainActivity.TAB_INBOX, badgeN)   // a saved list never moves the badge
        val needsN = needs.size

        header.visibility = if (v8) View.VISIBLE else View.GONE
        if (!v8) section = "needs"
        // The Inbox as top tabs (1.9.2, rt-ae8edcee21a6; Abhi, Sun Dec 20 2026 3:38 PM MYT: "Create relevant tabs across
        // the top and distribute across all of them"). A laptop that sends `overview.tabs` places every card; an older
        // laptop gets the segments it always had.
        val ov = json.optJSONObject("overview")
        tabs3 = v8 && ov != null && InboxTabs.isTabs3(ov.optBoolean("tabs3"), sectionIds(ov))
        tabsMode = tabs3 || (v8 && ov != null && InboxTabs.isTabs(ov.optBoolean("tabs"), sectionIds(ov)))
        if (tabsMode) layoutChips(tabs3)
        toggle.visibility = if (tabsMode) View.GONE else View.VISIBLE
        tabRow.visibility = if (tabsMode) View.VISIBLE else View.GONE
        val pool = needs + done + todos + doLater
        val tabCards: Map<String, List<JSONObject>> = if (tabs3) mapOf(
            InboxTabs.ACTION to sectionItems(ov!!, InboxTabs.ACTION, pool),
            InboxTabs.READ to sectionItems(ov, InboxTabs.READ, pool),
            InboxTabs.LATER_ALL to sectionItems(ov, InboxTabs.LATER_ALL, pool),
            InboxTabs.READ_LIST to read,
            InboxTabs.TODO_LIST to todos,
        ) else if (tabsMode) mapOf(
            InboxTabs.ACTION to sectionItems(ov!!, InboxTabs.ACTION, pool),
            InboxTabs.READ to sectionItems(ov, InboxTabs.READ, pool),
            InboxTabs.COMING to sectionItems(ov, InboxTabs.COMING, pool),
            InboxTabs.LATER to sectionItems(ov, InboxTabs.LATER, pool),
            InboxTabs.READ_LIST to read,
            InboxTabs.TODO_LIST to todos,
            // Other's cards (its folds, Dismissed and Read), so a card opened from a fold on the tablet is known to be
            // here and never gets a "moved" line (code review).
            InboxTabs.OTHER to (sectionItems(ov, InboxTabs.OTHER, pool) + dismissed + read),
        ) else emptyMap()
        if (tabs3) {
            section = InboxTabs.settle(section, three = true)
            if (section == InboxTabs.READ_LIST && read.isEmpty()) section = InboxTabs.READ
            val laterSec = ovSection(ov!!, InboxTabs.LATER_ALL)
            val byKey = pool.associateBy { it.optString("key") }
            // Later counts the cards still here: this week's, After this week, No date and Saved (waiting is not his).
            val folded = InboxTabs.LATER_FOLDS.filter { it != "waiting" }.flatMap { groupKeys(laterSec, it) }
            val laterN = tabCards.getValue(InboxTabs.LATER_ALL).size + folded.count { it in byKey }
            val counts = mapOf(
                InboxTabs.ACTION to tabCards.getValue(InboxTabs.ACTION).count(waitsHere),
                InboxTabs.READ to tabCards.getValue(InboxTabs.READ).size,
                InboxTabs.LATER_ALL to laterN)
            val due = groupKeys(laterSec, "saved").mapNotNull { byKey[it] }.count { it.optString("kind") == "todo" &&
                (it.optBoolean("overdue") || it.optString("priority") == "P0") }
            InboxTabs.ORDER3.forEachIndexed { i, id ->
                val name = ovSection(ov, InboxTabs.ovId(id))?.optString("tab")?.ifBlank { null } ?: InboxTabs.LABELS.getValue(id)
                val n = counts.getValue(id)
                val d = if (id == InboxTabs.LATER_ALL) due else 0
                tabChips.getValue(id).apply {
                    text = InboxTabs.chip(name, n, largeText, d)
                    contentDescription = InboxTabs.spoken(name, n, i, d, of = InboxTabs.ORDER3.size)
                }
            }
            tabToggle.check(tabChips.getValue(InboxTabs.parentOf(section, three = true)).id)
            todoComposer.setVisible(section == InboxTabs.LATER_ALL || section == InboxTabs.TODO_LIST)
        } else if (tabsMode) {
            section = InboxTabs.settle(section)
            if (section == InboxTabs.READ_LIST && read.isEmpty()) section = InboxTabs.OTHER
            val counts = mapOf(
                InboxTabs.ACTION to tabCards.getValue(InboxTabs.ACTION).count(waitsHere),
                InboxTabs.READ to tabCards.getValue(InboxTabs.READ).size,
                InboxTabs.COMING to tabCards.getValue(InboxTabs.COMING).size,
                InboxTabs.LATER to tabCards.getValue(InboxTabs.LATER).size,
                InboxTabs.OTHER to (ovSection(ov!!, InboxTabs.OTHER)?.optInt("count") ?: 0))
            // A parked to-do that is overdue or P0 shows on the chip: a deadline never goes quiet (skeptic review).
            val due = tabCards.getValue(InboxTabs.LATER).count { it.optString("kind") == "todo" &&
                (it.optBoolean("overdue") || it.optString("priority") == "P0") }
            InboxTabs.ORDER.forEachIndexed { i, id ->
                val name = ovSection(ov, InboxTabs.ovId(id))?.optString("tab")?.ifBlank { null } ?: InboxTabs.LABELS.getValue(id)
                val n = counts.getValue(id)
                val d = if (id == InboxTabs.LATER) due else 0
                tabChips.getValue(id).apply {
                    text = InboxTabs.chip(name, n, largeText, d)
                    contentDescription = InboxTabs.spoken(name, n, i, d)
                }
            }
            val on = tabChips.getValue(InboxTabs.parentOf(section))
            tabToggle.check(on.id)
            // Only when the tab changes (code review): a poll never scrolls back a row he moved by hand.
            if (scrolledTo != InboxTabs.parentOf(section)) {
                scrolledTo = InboxTabs.parentOf(section)
                tabRow.post { tabRow.smoothScrollTo((on.left - (tabRow.width - on.width) / 2).coerceAtLeast(0), 0) }
            }
            todoComposer.setVisible(section == InboxTabs.COMING || section == InboxTabs.TODO_LIST)
        } else {
            segNeeds.text = segText("Needs you", needsN)
            segDone.text = segText("Done", toRead.size)
            segDone.visibility = View.VISIBLE
            segTodo.text = segText("To-do", todos.size)
            segTodo.visibility = if (withTodos) View.VISIBLE else View.GONE
            if (section in InboxTabs.ORDER || section == InboxTabs.LATER_ALL || section == InboxTabs.READ_LIST ||
                section == InboxTabs.TODO_LIST) section = "needs"
            if (section == "todo" && !withTodos) section = "needs"
            segDismissed.text = segText("Dismissed", dismissed.size)
            segDismissed.visibility = if (dismissed.isNotEmpty() || section == "dismissed") View.VISIBLE else View.GONE
            if (section == "dismissed" && dismissed.isEmpty() && !segDismissed.isChecked) section = "needs"
            if (section == "read" && read.isEmpty()) section = "done"   // design review
            toggle.check(when (section) { "done" -> segDone.id; "read" -> segDone.id
                "todo" -> segTodo.id; "dismissed" -> segDismissed.id; else -> segNeeds.id })
            todoComposer.setVisible(section == "todo")
        }

        list.removeAllViews()
        refreshView = null
        cards.clear()
        if (stale) list.addView(staleBanner())
        else if (fromCache) list.addView(statusLine(InboxCache.refreshingLine(clock(lastOkAt)), "sending").also { refreshView = it })

        // Answers in flight or just sent from here: one quiet line each (never from a saved list: they are old news).
        val now = System.currentTimeMillis()
        mine.entries.removeAll { now - it.value > 60_000 }
        if (!fromCache) for (i in 0 until jobs.length()) {
            val j = jobs.getJSONObject(i)
            val state = j.optString("state")
            val ours = j.optString("id") in mine || j.optString("client_id") in mine
            if (state == "sending" || state == "failed" || (state == "sent" && ours)) list.addView(statusLine(j.optString("text"), state))
        }
        pending.values.forEach { list.addView(statusLine(it.text(), "sending")) }
        heldHere.values.forEach { list.addView(statusLine(when (it.state) {
            OutboxLogic.SENDING -> "Sending now: ${it.title}"
            OutboxLogic.SENT -> "Sent: ${it.title}"
            else -> "Held on the phone: ${it.title}. It sends when the laptop is back."
        }, if (it.state == OutboxLogic.SENT) "sent" else "sending").apply { setOnClickListener { OutboxSheet(host).show() } }) }

        val shown = if (tabsMode) tabCards[section].orEmpty()
            else when (section) { "done" -> done; "read" -> read; "todo" -> todos; "dismissed" -> dismissed; else -> needs }
        // A laptop that sends groups (groups=1) always sends "read", so the two headers stay even when one group is empty.
        if (tabsMode) drawTab(ov!!, shown, pool, dismissed, read)
        else if (section == "done" && json.has("read") && done.isNotEmpty()) doneGroups(toRead, fyi)
        else if (section == "read") readList(read)
        else if (shown.isEmpty()) list.addView(empty())
        else if ((section == "needs" && v8) || section == "todo") groups(shown, single = section == "needs")
        else shown.forEach { list.addView(card(it).apply { alpha = if (stale || fromCache) 0.55f else 1f }) }
        // Cards just marked read here count in Read at once, before the next poll brings them (design review).
        val justRead = arr(json, "done").count { it.optString("key") in hiddenHere }
        if (section == "done" && json.has("read") && read.size + justRead > 0) list.addView(readRow(read.size + justRead))
        if (section == "needs" && !tabsMode) {
            if (later.isNotEmpty() && !withTodos) list.addView(laterRow(json.optString("later_line"), later))
            val folded = json.optString("folded")
            if (folded.isNotBlank()) {
                list.addView(Ui.text(host, "Not in this list: $folded.", 13f * scale, pal.muted).apply {
                    setPadding(Ui.dp(host, 6), Ui.dp(host, 18), Ui.dp(host, 6), Ui.dp(host, 24))
                })
            }
        }
        // Never take away a page the owner has open or is typing on (1.4): when its question leaves the list, the page
        // and the draft stay, with a line saying it settled. A send from it still reaches the worker.
        if (tablet) {
            val sel = selected
            val keep = sel != null && detailKey == sel && sel !in pending && sel !in hiddenHere &&
                shown.none { it.optString("key") == sel }
            if (keep) {
                // 1.5.6 (code review): a card that moved section says where it went, never sits there unexplained.
                val moved = sectionOf(json, sel!!)
                if (moved == null) settled(sel) else noteOnPage(sel, "This card is now in $moved.")
            } else {
                val pick = shown.firstOrNull { it.optString("key") == selected } ?: shown.firstOrNull()
                selected = pick?.optString("key")
                showDetailPane(pick)
            }
            highlight()
        } else {
            val open = pageKey
            if (open != null && open !in pending && open !in hiddenHere && section != "read" && section != InboxTabs.READ_LIST &&
                arr(json, "asks", "steps", "done", "dismissed", "todos", "do_later").none { it.optString("key") == open }) settled(open)
        }
        if (BuildConfig.DEBUG) markPaint("saved=$fromCache stale=$stale cards=${shown.size}")
    }

    private fun renderProblem() {
        swipe.isRefreshing = false
        val shown = last
        if (shown == null) {
            list.removeAllViews()
            list.addView(Ui.text(host, problem, 15f, pal.muted).apply { setPadding(Ui.dp(host, 6), Ui.dp(host, 16), 0, 0) })
        } else {
            // Never an old list shown as live: say so at the top and dim the cards until a fresh list arrives.
            stale = true
            render(shown)
        }
    }

    /** A time on the device's clock, with the day when it is not today. */
    private fun clock(at: Long): String {
        if (at <= 0) return ""
        val date = java.util.Date(at)
        val time = android.text.format.DateFormat.getTimeFormat(host).format(date)
        return if (android.text.format.DateUtils.isToday(at)) time
            else android.text.format.DateFormat.getMediumDateFormat(host).format(date) + ", " + time
    }

    private fun staleBanner(): View {
        val at = if (lastOkAt > 0) android.text.format.DateFormat.getTimeFormat(host).format(java.util.Date(lastOkAt)) else ""
        val text = "Not up to date. $problem" + if (at.isNotEmpty()) " This list is from $at." else ""
        return Ui.card(host, pal).apply {
            setCardBackgroundColor(pal.cardHigh)
            addView(Ui.hbox(host).apply {
                setPadding(Ui.dp(host, 14), Ui.dp(host, 12), Ui.dp(host, 14), Ui.dp(host, 12))
                addView(android.widget.ImageView(host).apply { setImageResource(R.drawable.ic_error); imageTintList = Ui.tint(pal.error) },
                    LinearLayout.LayoutParams(Ui.dp(host, 20), Ui.dp(host, 20)))
                addView(Ui.text(host, text, 14f * scale, pal.ink).apply { setPadding(Ui.dp(host, 10), 0, 0, 0) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = text
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            })
        }
    }

    /** One quiet row for the steps put off: they are on the to-do list; the row opens them, each with Done. */
    private fun laterRow(line: String, later: List<JSONObject>): View {
        val text = "Later · " + line.ifBlank { "${later.size} step${if (later.size != 1) "s" else ""} on your to-do list" }
        return Ui.hbox(host).apply {
            setPadding(Ui.dp(host, 6), Ui.dp(host, 14), Ui.dp(host, 6), Ui.dp(host, 6))
            minimumHeight = Ui.dp(host, 48)
            addView(android.widget.ImageView(host).apply { setImageResource(R.drawable.ic_schedule); imageTintList = Ui.tint(pal.muted) },
                LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
            addView(Ui.text(host, text, 14f * scale, pal.muted).apply { setPadding(Ui.dp(host, 8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(android.widget.ImageView(host).apply { setImageResource(R.drawable.ic_chevron_right); imageTintList = Ui.tint(pal.muted) },
                LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
            isClickable = true
            isFocusable = true
            contentDescription = "$text. Open"
            setOnClickListener { openLater(later) }
        }
    }

    private fun openLater(later: List<JSONObject>) {
        sheet?.dismiss()
        val d = BottomSheetDialog(host)
        val box = Ui.vbox(host, 24, 20)
        box.addView(Ui.text(host, "For later", 20f * scale, pal.ink, bold = true))
        box.addView(Ui.text(host, "Your own steps, also on your to-do list. Mark one done when it is.", 14f * scale, pal.muted).apply {
            setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 8))
        })
        for (item in later) {
            val c = Ui.card(host, pal).apply { setCardBackgroundColor(pal.cardHigh) }
            val col = Ui.vbox(host, 16, 12)
            col.addView(Ui.text(host, who(item), 13f * scale, pal.muted, bold = true))
            col.addView(Ui.text(host, mdText(item.optString("situation").ifBlank { item.optString("ask") }), 15f * scale, pal.ink).apply {
                setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4)); linksOn()
            })
            col.addView(Ui.button(host, "Done", "outlined", R.drawable.ic_check, compact = true) { d.dismiss(); done(item) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END })
            c.addView(col)
            box.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 8)
            })
        }
        d.setContentView(ScrollView(host).apply { addView(box); setPadding(0, 0, 0, Ui.dp(host, 56)); clipToPadding = false })
        sheet = d
        host.track(d) { if (sheet === d) sheet = null }
        d.show()
    }

    private fun empty(): View = Ui.vbox(host, 8, 48).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        val (title, line) = if (tabsMode) InboxTabs.empty(section) else when (section) {
            "done" -> "Nothing to read" to "Finished work shows up here."
            "dismissed" -> "Nothing dismissed" to "Questions you swipe away wait here, still answerable."
            "todo" -> if (last?.optBoolean("todos_error") == true)
                "Could not read your to-do list" to "The laptop could not read it just now. Pull down to try again."
                else "Nothing on your to-do list" to "Your own steps show here: book, buy, sign, restart. Add one below."
            else -> "Nothing waiting on you" to "New asks show up here and as a notification."
        }
        addView(android.widget.ImageView(host).apply {
            setImageResource(R.drawable.ic_done_all)
            imageTintList = Ui.tint(pal.accent)
        }, LinearLayout.LayoutParams(Ui.dp(host, 48), Ui.dp(host, 48)))
        addView(Ui.text(host, title, 18f * scale, pal.ink, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 4))
        })
        addView(Ui.text(host, line, 14f * scale, pal.muted).apply { gravity = Gravity.CENTER })
    }

    private fun statusLine(text: String, state: String): View {
        val color = when (state) { "failed" -> pal.error; "sent" -> pal.running; else -> pal.muted }
        val icon = when (state) { "failed" -> R.drawable.ic_error; "sent" -> R.drawable.ic_check; else -> R.drawable.ic_schedule }
        return Ui.hbox(host).apply {
            setPadding(Ui.dp(host, 6), Ui.dp(host, 6), Ui.dp(host, 6), Ui.dp(host, 6))
            addView(android.widget.ImageView(host).apply { setImageResource(icon); imageTintList = Ui.tint(color) },
                LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
            addView(Ui.text(host, text, 14f * scale, color, maxLines = 2).apply { setPadding(Ui.dp(host, 8), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = text
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
    }

    private val cards = HashMap<String, View>()

    private fun who(item: JSONObject) = "${item.optString("emoji")} ${item.optString("workstream_name")}".trim()
    private fun isDone(item: JSONObject) = item.optString("section") == "done_for_you"
    private fun swipes(item: JSONObject): Pair<Boolean, Boolean> {
        val s = item.optJSONObject("swipe") ?: return false to false
        return s.optBoolean("dismiss", true) to s.optBoolean("later", true)
    }
    /** 1.9.2: no card swipes and none has the three-dot menu (Abhi, Sun Dec 20 2026 3:39 PM MYT: "The buttons and the
     *  drop down menu is too confusing"). Its buttons are its only actions. */
    private fun canSwipe(item: JSONObject) = v8 && !tabsMode && section != "dismissed" && section != "read" &&
        swipes(item).let { it.first || it.second }

    /** One card. `compact` (1.9.1, the nothing-to-read group): its source, age and title on one line each, nothing
     *  else; a tap opens it and a swipe still marks it read. */
    private fun card(item: JSONObject, compact: Boolean = false): View {
        val key = item.optString("key")
        val brief = brief(item)
        val c = Ui.card(host, pal)
        val body = if (compact) Ui.vbox(host, 16, 8) else Ui.vbox(host, 16, 14)
        val top = Ui.hbox(host)
        top.addView(Ui.text(host, who(item), 13f * scale, pal.muted, bold = true, maxLines = 1),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val age = item.optString("age")
        if (age.isNotBlank()) top.addView(Ui.text(host, age, 12f * scale, if (item.optBoolean("overdue")) pal.error else pal.muted,
            bold = item.optBoolean("overdue")))
        if (canSwipe(item)) top.addView(Ui.iconButton(host, R.drawable.ic_more, "More for this card") { v -> overflow(v, item) }.apply {
            iconTint = Ui.tint(pal.muted)
        })
        body.addView(top)
        if (compact) {
            body.addView(Ui.text(host, mdText(item.optString("title").ifBlank { situation(item) ?: item.optString("ask") }), 15f * scale,
                pal.ink, maxLines = 1).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        } else if (isDone(item)) {
            body.addView(Ui.text(host, item.optString("title").ifBlank { item.optString("ask") }, 16f * scale, pal.ink, bold = true, maxLines = 2).apply {
                setPadding(0, Ui.dp(host, 6), 0, 0)
            })
            situation(item)?.let { body.addView(Ui.text(host, mdText(it), 14f * scale, pal.muted, maxLines = 2).apply { setPadding(0, Ui.dp(host, 4), 0, 0) }) }
            if (section == "read") item.optString("read_at").takeIf { it.isNotBlank() }?.let { at ->
                stamp(at).takeIf { it.isNotBlank() }?.let { body.addView(Ui.text(host, "Marked read $it", 12f * scale, pal.muted).apply {
                    setPadding(0, Ui.dp(host, 4), 0, 0) }) }
            }
            body.addView(links(item))
        } else if (brief != null) {
            // 1.9.1 card brief (rt-420b8c5554fa): the plain question, then its two- or three-sentence summary.
            body.addView(Ui.text(host, mdText(brief.title.ifBlank { situation(item) ?: item.optString("ask") }), 16f * scale,
                pal.ink, bold = true, maxLines = 3).apply {
                setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 4)); setLineSpacing(0f, 1.15f)
            })
            if (brief.summary.isNotBlank()) body.addView(Ui.text(host, mdText(brief.summary), 14f * scale, pal.muted, maxLines = 2).apply {
                setPadding(0, 0, 0, Ui.dp(host, 6)); setLineSpacing(0f, 1.15f)
            })
        } else {
            body.addView(Ui.text(host, mdText(situation(item) ?: item.optString("ask")), 16f * scale, pal.ink, maxLines = 4).apply {
                setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6)); setLineSpacing(0f, 1.15f)
            })
        }
        if (tabsMode && !compact) {
            // 1.9.2: the card's links are one line of text under its summary ("See the 3 images · Open the note"), the
            // first line of its text on the laptop, never buttons. A card in Do later says when it went there.
            InboxTabs.linkLine(item.optString("body")).takeIf { it.isNotBlank() }?.let {
                // Links tap through; the rest of the line still opens the card (not selectable on the list).
                body.addView(Ui.text(host, mdText(it), 14f * scale, pal.ink).apply {
                    movementMethod = LinkMovementMethod.getInstance()
                    minimumHeight = Ui.dp(host, 40)
                    gravity = Gravity.CENTER_VERTICAL
                })
            }
            if (section == InboxTabs.LATER) InboxTabs.movedLine(stamp(item.optString("do_later_at"))).takeIf { it.isNotBlank() }?.let {
                body.addView(Ui.text(host, it, 12f * scale, pal.muted).apply { setPadding(0, 0, 0, Ui.dp(host, 2)) })
            }
        }
        if (!isDone(item) && !compact) {
            if (item.optString("group") in NOTE_GROUPS) item.optString("note").takeIf { it.isNotBlank() }?.let {
                body.addView(Ui.text(host, mdText(it), 13f * scale, pal.muted, maxLines = 3).apply { setPadding(0, 0, 0, Ui.dp(host, 4)) })
            }
            item.optString("dismissed_at").takeIf { it.isNotBlank() }?.let {
                body.addView(Ui.text(host, "Dismissed ${stamp(it)}. Still answerable.", 12f * scale, pal.muted))
            }
            val opts = options(item)
            for (o in opts) body.addView(optionRow(item, o, opts, compact = true), rowLp())
        }
        if (!compact) body.addView(actionRow(item))
        c.addView(body)
        val desc = if (isDone(item)) "Done for you, ${item.optString("workstream_name")}. ${item.optString("title")}"
            else if (brief != null) "${item.optString("workstream_name")}. ${mdText(BriefCard.spoken(brief.copy(happened = emptyList(), next = "")))}"
            else "${item.optString("workstream_name")}. ${mdText(situation(item) ?: item.optString("ask"))}"
        c.contentDescription = desc
        c.setOnClickListener { open(item) }
        ViewCompat.replaceAccessibilityAction(c, AccessibilityActionCompat.ACTION_CLICK, "Open", null)
        cards[key] = c
        if (!canSwipe(item)) return FrameLayout(host).apply { setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6)); addView(c) }
        val (canDismiss, canLater) = swipes(item)
        if (canDismiss) ViewCompat.addAccessibilityAction(c, if (isDone(item)) "Got it, mark read" else "Dismiss") { _, _ -> swipeAct(item, "dismiss"); true }
        if (canLater) ViewCompat.addAccessibilityAction(c, "Later, 3 hours") { _, _ -> swipeAct(item, "later"); true }
        val row = SwipeRow(host, c,
            if (isDone(item)) "Got it" else "Dismiss", if (isDone(item)) R.drawable.ic_check else R.drawable.ic_close,
            pal.cardHigh to pal.ink,
            "Later · 3 h", R.drawable.ic_schedule, pal.goldContainer to pal.onGoldContainer,
            onLeft = { swipeAct(item, "dismiss") }, onRight = { swipeAct(item, "later") }, allowLeft = canDismiss, allowRight = canLater)
        return FrameLayout(host).apply { setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6)); addView(row, SwipeRow.lp()) }
    }

    private fun rowLp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        topMargin = Ui.dp(host, 8)
    }

    private fun overflow(anchor: View, item: JSONObject) {
        val p = android.widget.PopupMenu(host, anchor)
        val (canDismiss, canLater) = swipes(item)
        if (canDismiss) p.menu.add(0, 1, 0, if (isDone(item)) "Got it (mark read)" else "Dismiss")
        if (canLater) p.menu.add(0, 2, 1, "Later, 3 hours")
        p.setOnMenuItemClickListener { mi -> swipeAct(item, if (mi.itemId == 1) "dismiss" else "later"); true }
        host.track(p).show()
    }

    private fun situation(item: JSONObject): String? = item.optString("situation").takeIf { it.isNotBlank() }

    /** The card brief (1.9.1, rt-420b8c5554fa), or null on a card without one (an older laptop, a reminder, a
     *  purchase or a sign-in code): those draw as before. */
    private fun brief(item: JSONObject): BriefCard.Brief? = BriefCard.parse(item.optJSONObject("brief"))

    private fun stamp(iso: String): String = try {
        java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a").withZone(java.time.ZoneId.systemDefault()).format(java.time.Instant.parse(iso))
    } catch (e: Exception) { "" }

    private fun highlight() {
        cards.forEach { (k, v) ->
            (v as com.google.android.material.card.MaterialCardView).apply {
                strokeWidth = if (k == selected) Ui.dp(host, 2) else 0
                strokeColor = pal.accent
            }
        }
    }

    private fun options(item: JSONObject): List<JSONObject> {
        val a = item.optJSONArray("options") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    /** One option as a full-width row: bold label and tags, the body, the lean's reason. A tap sends it. */
    private fun optionRow(item: JSONObject, o: JSONObject, all: List<JSONObject>, compact: Boolean): View {
        val anyLean = all.any { it.optBoolean("lean") }
        val tags = mutableListOf<String>()
        // On a defaulted card the worker already went on with the default: that option reads "Already done" (1.4).
        val wentWith = item.optString("group") == "defaulted" && o.optBoolean("default")
        val chosen = o.optBoolean("chosen")
        if (o.optBoolean("lean") && !wentWith && !chosen) tags.add("Recommended")
        if (chosen) tags.add("Your choice")
        else if (wentWith) tags.add(if (item.optString("section") == "needs_you" || item.optString("group_title").startsWith("Going")) "Going with this" else "Already done")
        else if (!anyLean && o.optBoolean("default")) tags.add("Default")
        if (o.optBoolean("owner_only")) tags.add("Your step")
        val lean = o.optBoolean("lean") && !wentWith
        val row = Ui.vbox(host, 14, 12).apply {
            background = pal.rounded(if (lean) pal.accentContainer else pal.cardHigh, Ui.dpf(host, 14f),
                if (lean) Ui.dp(host, 1) else 0, pal.accent)
            isClickable = true
            isFocusable = true
            val ta = host.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            foreground = ta.getDrawable(0)
            ta.recycle()
        }
        val ink = if (lean) pal.onAccentContainer else pal.ink
        val head = Ui.hbox(host)
        val label = o.optString("label").ifBlank { o.optString("letter") }
        head.addView(Ui.text(host, label, 15f * scale, ink, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        for (t in tags) head.addView(Ui.pill(host, t, if (t == "Your step") pal.goldContainer else pal.accent,
            if (t == "Your step") pal.onGoldContainer else pal.onAccent), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = Ui.dp(host, 6) })
        row.addView(head)
        // 1.9.1: on a card with a brief, each option says in one line what happens if he taps it (`outcome`); the
        // whole option text is under Details ("Options in full") when that line had to cut it.
        // In the list a brief card's options are their names only; the open card says what each does.
        val text = if (item.has("brief") && compact) ""
            else if (item.has("brief") && o.has("outcome")) o.optString("outcome")
            else o.optString("body").ifBlank { o.optString("sentence").takeIf { it != label } ?: "" }
        // "Why: it matches the ask", lower case after the colon unless the word is a name or acronym (design review).
        val reason = o.optString("reason").let { r ->
            if (r.length > 1 && r[0].isUpperCase() && r[1].isLowerCase()) r.replaceFirstChar { it.lowercaseChar() } else r
        }
        // What TalkBack reads for the row: the whole option once More has opened it (1.8.3 code review).
        fun describe(open: Boolean) {
            row.contentDescription = listOf("Option: $label", tags.joinToString(", "), if (open) text else text.take(200),
                if (lean) "Why: $reason" else "").filter { it.isNotBlank() }.joinToString(". ")
        }
        if (text.isNotBlank()) {
            val lines = MoreLink.lines(compact)
            val body = TextView(host).apply {
                this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
                textSize = 14f * scale
                setTextColor(ink)
                setLineSpacing(0f, 1.15f)
                maxLines = lines
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, Ui.dp(host, 4), 0, 0)
            }
            row.addView(body)
            moreLink(row, body, lines, ink, MoreLink.likelyCut(text, compact)) { open -> describe(open) }
        }
        if (lean && reason.isNotBlank()) row.addView(Ui.text(host, "Why: $reason", 13f * scale, ink).apply {
            setPadding(0, Ui.dp(host, 4), 0, 0); alpha = 0.85f
        })
        describe(false)
        ViewCompat.replaceAccessibilityAction(row, AccessibilityActionCompat.ACTION_CLICK, "Send this option", null)
        row.setOnClickListener { sendOption(item, o) }
        // 1.9.3 (rt-4b4b0b517dfa): the option's pictures as thumbnails right under it, outside the row, so a tap on a
        // picture opens it full size and never sends the option.
        val pics = if (compact) emptyList() else CardMedia.forOption(CardMedia.parse(item), o.optString("letter"))
        if (pics.isEmpty()) return row
        return Ui.vbox(host).apply {
            addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(CardMedia.strip(host, pal, pics, scale))
        }
    }

    /** The card's own pictures (no option letter), as thumbnails (1.9.3, rt-4b4b0b517dfa); null when it has none. */
    private fun cardPictures(item: JSONObject): View? =
        CardMedia.cardLevel(CardMedia.parse(item)).takeIf { it.isNotEmpty() }?.let { CardMedia.strip(host, pal, it, scale) }

    /**
     * The More link under a cut option text (1.8.3, see [MoreLink]): flush with the text's left edge, one line high,
     * shown only once layout shows the text is really cut, with a 48 dp touch area from a delegate on the row.
     */
    private fun moreLink(row: LinearLayout, body: TextView, lines: Int, ink: Int, guess: Boolean, onToggle: (Boolean) -> Unit) {
        val more = TextView(host).apply {
            text = MoreLink.label(false)
            textSize = 14f * scale
            setTextColor(ink)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            includeFontPadding = body.includeFontPadding
            setPadding(0, Ui.dp(host, MoreLink.GAP_DP), 0, 0)
            contentDescription = MoreLink.spoken(false)
            isClickable = true
            isFocusable = true
            // A ripple on tap and a focus mark for a keyboard, as the old button had (code review).
            val ta = host.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            foreground = ta.getDrawable(0)
            ta.recycle()
            visibility = if (guess) View.VISIBLE else View.GONE
        }
        ViewCompat.setAccessibilityDelegate(more, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        })
        more.setOnClickListener {
            val open = body.maxLines == lines
            body.maxLines = if (open) Int.MAX_VALUE else lines
            more.text = MoreLink.label(open)
            more.contentDescription = MoreLink.spoken(open)
            onToggle(open)
        }
        row.addView(more, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // The real check: lay the text out at the body's width with no line limit, before a draw at a new width.
        // It stays on while the card is shown, because the app rotates and resizes without rebuilding the Inbox
        // (code review), and comes off when the card leaves the window, so a gone card is never held.
        val check = object : android.view.ViewTreeObserver.OnPreDrawListener {
            var measuredAt = -1
            override fun onPreDraw(): Boolean {
                val w = body.width - body.paddingLeft - body.paddingRight
                if (w <= 0 || w == measuredAt || body.maxLines != lines) return true   // open text keeps its Less
                measuredAt = w
                val t = body.text
                val full = android.text.StaticLayout.Builder.obtain(t, 0, t.length, body.paint, w)
                    .setLineSpacing(body.lineSpacingExtra, body.lineSpacingMultiplier)
                    .setIncludePad(body.includeFontPadding)
                    .setBreakStrategy(body.breakStrategy)
                    .setHyphenationFrequency(body.hyphenationFrequency)
                    .build().lineCount
                val want = if (MoreLink.cut(full, lines)) View.VISIBLE else View.GONE
                if (more.visibility == want) return true
                more.visibility = want
                if (want == View.GONE) row.touchDelegate = null
                return false   // skip this frame; the next one is laid out with the link shown or gone
            }
        }
        body.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnPreDrawListener(check) }
            override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnPreDrawListener(check) }
        })
        if (body.isAttachedToWindow) body.viewTreeObserver.addOnPreDrawListener(check)

        // A 48 dp touch area (56 on a tablet) around the link, so a near miss never sends the option the row stands for.
        // A gone view is not laid out, so this runs only while the link shows.
        more.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
            val a = MoreLink.touchArea(l, t, r, b, Ui.touch(host), row.width, row.height)
            row.touchDelegate = android.view.TouchDelegate(android.graphics.Rect(a[0], a[1], a[2], a[3]), v)
        }
    }

    /** Buttons that are not choices. A laptop on protocol 7 sends none: Done and Later come from `dismissable`. */
    private fun actions(item: JSONObject): List<JSONObject> {
        if (section == "read") {   // 1.9.1: a card in Read moves back to Done (or Needs you), and does nothing else here
            val offered = item.optJSONArray("actions")?.let { a -> (0 until a.length()).any { a.optJSONObject(it)?.optString("id") == "unread" } }
            if (offered != true) return emptyList()
            return listOf(if (item.optString("dismissed_at").isBlank())
                JSONObject().put("id", "unread").put("label", "Mark unread").put("style", "text").put("body", "Puts it back in Done.")
                else JSONObject().put("id", "unread").put("label", "Back to Needs you").put("style", "text")
                    .put("body", "Puts the question back in Needs you."))
        }
        item.optJSONArray("actions")?.let { a -> return (0 until a.length()).map { a.getJSONObject(it) } }
        if (!item.optBoolean("dismissable")) return emptyList()
        val noOpts = options(item).isEmpty()
        return listOf(JSONObject().put("id", "done").put("label", "Done").put("style", if (noOpts) "filled" else "outlined"),
            JSONObject().put("id", "later_v7").put("label", "Later").put("style", "text"))
    }

    private fun actionRow(item: JSONObject): View {
        val flow = Ui.FlowRow(host, Ui.dp(host, 8))
        flow.setPadding(0, Ui.dp(host, 8), 0, 0)
        for (a in actions(item)) {
            val id = a.optString("id")
            val icon = when (id) { "done", "mark_read" -> R.drawable.ic_check; "snooze", "later_v7" -> R.drawable.ic_schedule; "do_it" -> R.drawable.ic_workers; else -> 0 }
            val style = when (a.optString("style")) { "filled" -> "filled"; "text" -> "text"; else -> "outlined" }
            flow.addView(Ui.button(host, a.optString("label"), style, icon, compact = true) { act(item, a) }.apply {
                textSize = 14f * scale
                val body = a.optString("body")
                // 1.9.2 (design review): TalkBack names the card each button acts on ("Dismiss: Renew the car
                // registration"), since every card now carries the same three.
                val what = item.optString("title").ifBlank { situation(item) ?: item.optString("ask") }.take(80)
                contentDescription = if (tabsMode && what.isNotBlank()) "${a.optString("label")}: $what. $body".trim()
                    else if (body.isNotBlank()) "${a.optString("label")}: $body" else a.optString("label")
            })
        }
        if (flow.childCount == 0) flow.visibility = View.GONE
        return flow
    }

    private fun links(item: JSONObject): View {
        val flow = Ui.FlowRow(host, Ui.dp(host, 8))
        flow.setPadding(0, Ui.dp(host, 8), 0, 0)
        val a = item.optJSONArray("links") ?: JSONArray()
        for (i in 0 until a.length()) {
            val l = a.optJSONObject(i) ?: continue
            val url = l.optString("url")
            if (url.isBlank()) continue
            flow.addView(Chip(host).apply {
                text = l.optString("label").ifBlank { "Open" }
                setChipIconResource(R.drawable.ic_link)
                isChipIconVisible = true
                chipIconTint = Ui.tint(pal.accent)
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = Ui.dp(host, 300)
                setOnClickListener { host.openLink(url) }
            })
        }
        if (flow.childCount == 0) flow.visibility = View.GONE
        return flow
    }

    // --- the question page -----------------------------------------------------------------------------------------

    private fun open(item: JSONObject) {
        selected = item.optString("key")
        wholeFailed.remove(item.optString("key"))   // opening it again tries the whole card again
        if (tablet) {
            showDetailPane(item)
            fetchWhole(item)   // a tap on a card whose fetch failed tries again (code review: the pane was unchanged)
            highlight()
            return
        }
        closePage()
        val shown = wholeOf(item)
        val p = FrameLayout(host).apply { setBackgroundColor(pal.bg); isClickable = true; addView(pageView(shown, withBack = true)) }
        frame.addView(p)
        page = p
        pageKey = item.optString("key")
        pageCut = shown.optBoolean("lite")
        fetchWhole(item)
    }

    // --- whole cards (1.8.2) ---------------------------------------------------------------------------------------

    /** The card to draw on its open page: the whole copy fetched for this version, else the list's (maybe cut) one. */
    private fun wholeOf(item: JSONObject): JSONObject =
        whole[item.optString("key")]?.takeIf { it.optString("version") == item.optString("version") } ?: item

    /** A cut card ("lite": true) opened: fetch it whole once; its page redraws when it lands, the draft kept. */
    private fun fetchWhole(item: JSONObject) {
        val key = item.optString("key")
        val version = item.optString("version")
        if (key.isEmpty() || key in fetching || key in wholeFailed ||
            !InboxCache.needsWhole(item.optBoolean("lite"), whole[key]?.optString("version"), version)) return
        fetching.add(key)
        Thread {
            val card = try {
                host.api.getJson(InboxCache.cardPath(key), timeoutS = 20).optJSONObject("card")
                    ?.takeIf { it.optString("key") == key }
            } catch (e: Exception) { null }
            host.runOnUiThread {
                fetching.remove(key)
                if (card != null) whole[key] = card else wholeFailed.add(key)
                redrawOpen(key)
            }
        }.start()
    }

    /** The open page for `key`, drawn again from the best copy (after a whole card landed or failed). */
    private fun redrawOpen(key: String) {
        val item = current(key) ?: whole[key] ?: return
        val open = if (tablet) selected == key else pageKey == key
        if (!open) return
        // Keep where he was (code review): the scroll position, and the answer box's focus and keyboard.
        val y = pageScroll?.scrollY ?: 0
        val box = composers[key]?.box
        val typing = box?.hasFocus() == true
        if (tablet) {
            detailFor = null
            showDetailPane(item)
        } else {
            val shown = wholeOf(item)
            pageCut = shown.optBoolean("lite")
            (page as? FrameLayout)?.apply { removeAllViews(); addView(pageView(shown, withBack = true)) }
        }
        pageScroll?.let { sv -> sv.post { sv.scrollTo(0, y) } }
        if (typing && box != null) box.post {
            box.requestFocus()
            (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                ?.showSoftInput(box, 0)
        }
    }

    /** The line under a cut card's text on its page: loading, or a tap to try again. */
    private fun wholeLine(key: String, item: JSONObject): View {
        val failed = key in wholeFailed
        return Ui.text(host, InboxCache.wholeLine(failed), 13f * scale, pal.muted).apply {
            setPadding(0, Ui.dp(host, 10), 0, Ui.dp(host, 4))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (failed) {
                minimumHeight = Ui.dp(host, 48)
                isClickable = true
                isFocusable = true
                setOnClickListener { wholeFailed.remove(key); fetchWhole(item); redrawOpen(key) }
            }
        }
    }

    private fun closePage() {
        pageKey?.let { pageNotes.remove(it) }
        page?.let { frame.removeView(it) }
        page = null
        pageKey = null
        if (!tablet) selected = null
    }

    private var detailFor: String? = null
    /** The key of the card in the tablet's detail pane. */
    private var detailKey: String? = null

    /** Rebuilt only when the selected ask, its version or its whole copy changes, so a feed change never wipes the page. */
    private fun showDetailPane(item: JSONObject?) {
        val shown = item?.let { wholeOf(it) }
        val id = shown?.let { it.optString("key") + "@" + it.optString("version") + if (it.optBoolean("lite")) "@cut" else "" }
        if (id != null && id == detailFor && detailPane.childCount > 0) return
        detailFor = id
        detailKey = shown?.optString("key")
        detailPane.removeAllViews()
        if (item == null || shown == null) return
        detailPane.addView(pageView(shown, withBack = false))
        fetchWhole(item)
    }

    private fun composerOn(item: JSONObject): Boolean {
        item.optJSONObject("composer")?.let { return it.optBoolean("enabled") }
        if (isDone(item)) return false
        // Protocol 7: a reminder takes Done or Snooze only; the laptop refuses a typed answer to one.
        return item.optString("kind") != "reminder" && (item.optString("kind") != "followup" || options(item).isNotEmpty())
    }

    private fun pageView(item: JSONObject, withBack: Boolean): View {
        val key = item.optString("key")
        val root = Ui.vbox(host).apply { setBackgroundColor(pal.bg) }
        val top = Ui.hbox(host).apply {
            setPadding(Ui.dp(host, if (withBack) 4 else 20), Ui.dp(host, 4), Ui.dp(host, 16), Ui.dp(host, 4))
            if (!withBack) minimumHeight = Ui.dp(host, HEADER_DP)   // the tablet pane: level with the list's header band
        }
        if (withBack) top.addView(Ui.iconButton(host, R.drawable.ic_back, "Back to the inbox") { closePage() })
        top.addView(Ui.text(host, who(item), 16f * scale, pal.ink, bold = true, maxLines = 1).apply {
            contentDescription = item.optString("workstream_name"); isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val age = item.optString("age")
        if (age.isNotBlank()) top.addView(Ui.text(host, age, 12f * scale, pal.muted))
        root.addView(top)
        val banner = Ui.text(host, pageNotes[key].orEmpty(), 14f * scale, pal.onGoldContainer).apply {
            background = pal.rounded(pal.goldContainer, Ui.dpf(host, 12f))
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            visibility = if (pageNotes[key].isNullOrBlank()) View.GONE else View.VISIBLE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(Ui.dp(host, 16), Ui.dp(host, 4), Ui.dp(host, 16), Ui.dp(host, 4))
        })
        pageBanner = banner
        pageBannerKey = key

        val box = Ui.vbox(host, 20, 8)
        if (item.optString("group") in NOTE_GROUPS) item.optString("note").takeIf { it.isNotBlank() }?.let {
            box.addView(Ui.text(host, mdText(it), 14f * scale, pal.muted).apply { setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 8)); linksOn() })
        }
        if (isDone(item) && brief(item) == null) box.addView(Ui.text(host, item.optString("title").ifBlank { item.optString("ask") }, 20f * scale, pal.ink, bold = true).apply {
            setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4))
        })
        val opts = options(item)
        val brief = brief(item)
        if (brief != null) {
            // 1.9.1 card brief (rt-420b8c5554fa; Abhi, Sun Dec 20 2026 ~8:45 AM MYT: "I need to be able to quickly
            // understand what you did and what the options will do"): the question, a two- or three-sentence summary,
            // What happened, Next step, any word-for-word text, the options each with its one-line outcome, then the
            // actions, then everything else folded under Details. Drawn by BriefCard, shared with Nudges.
            // The headline reads like the CoS message he named as the target: the page's own header line already says
            // "<emoji> <Workstream>" right above it, so the title is the plain question (design review: no repeat).
            val shown = brief.copy(title = brief.title.ifBlank { situation(item) ?: item.optString("ask") }, details = "")
            // A dismissed card says so first (code review: the brief branch had dropped the dismissed line).
            situation(item)?.takeIf { section == "dismissed" || it.startsWith("You dismissed this") }?.let {
                box.addView(md(it, 14f).apply { setTextColor(pal.muted); setPadding(0, 0, 0, Ui.dp(host, 8)) })
            }
            box.addView(BriefCard.build(host, pal, shown, scale, { host.openLink(it) }, opts,
                { o: JSONObject -> optionRow(item, o, opts, compact = false).apply { layoutParams = rowLp() } },
                optionsTitle = "Options", foldKey = key, openFolds = detailsOpen))
            cardPictures(item)?.let { box.addView(it) }
            if (item.optBoolean("lite")) box.addView(wholeLine(key, item))
            // The card's links sit above the fold as chips (code review: link first), so the fold drops the laptop's
            // leading "**Open:** ..." line, which is there for older apps.
            if ((item.optJSONArray("links")?.length() ?: 0) > 0) box.addView(links(item))
            box.addView(actionRow(item))
            val rest = if ((item.optJSONArray("links")?.length() ?: 0) > 0 && brief.details.startsWith("**Open:** "))
                brief.details.substringAfter("\n\n", "").trim() else brief.details
            if (rest.isNotBlank()) box.addView(BriefCard.detailsFold(host, pal, "Details", rest, scale,
                { host.openLink(it) }, key, detailsOpen, hint = "checks, notes and the full text"))
        } else {
            val sit = situation(item) ?: item.optString("summary").ifBlank { item.optString("ask") }
            box.addView(Ui.text(host, mdText(sit), (if (isDone(item)) 15f else 18f) * scale, pal.ink, bold = !isDone(item)).apply {
                setLineSpacing(0f, 1.15f); linksOn()
            })
            val body = item.optString("body").ifBlank { item.optString("context") }
            if (body.isNotBlank()) box.addView(md(body, 15f))
            if (item.optBoolean("lite")) box.addView(wholeLine(key, item))
            val note = item.optString("note")
            if (note.isNotBlank() && item.optString("body").isBlank()) box.addView(md(note, 14f).apply { setTextColor(pal.muted) })
            if (isDone(item)) box.addView(links(item))
            cardPictures(item)?.let { box.addView(it) }
            if (opts.isNotEmpty()) box.addView(section("Your options"))
            for (o in opts) box.addView(optionRow(item, o, opts, compact = false), rowLp())
            box.addView(actionRow(item))
            item.optString("details").takeIf { it.isNotBlank() }?.let { box.addView(detailsFold(key, it)) }
        }
        box.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 16)))
        root.addView(ScrollView(host).apply { addView(box) }.also { pageScroll = it },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        if (composerOn(item)) {
            val hint = item.optJSONObject("composer")?.optString("hint")?.takeIf { it.isNotBlank() } ?: "Answer in your own words"
            val comp = composers.getOrPut(key) {
                Composer(host, hint, "inbox:$key") { text, images -> sendText(current(key) ?: item, text, images) }
            }
            (comp.view.parent as? ViewGroup)?.removeView(comp.view)
            // The ticked chip is the owner's own choice on an answered card, else the lean, else the default
            // (Tab test pass, rt-6fba775f0425: after choosing Red the chip still ticked the default, Blue).
            val anyChosen = opts.any { it.optBoolean("chosen") }
            val anyLean = opts.any { it.optBoolean("lean") }
            // On a brief card the option rows above already say what each tap does, so the reply box keeps only the
            // typed answer (design review, 1.9.1: the ticked chip read as a choice already made).
            if (brief != null) comp.setChips(emptyList()) else comp.setChips(opts.map { o ->
                Triple(o.optString("label").ifBlank { o.optString("letter") },
                    if (anyChosen) o.optBoolean("chosen")
                    else o.optBoolean("lean") || (!anyLean && o.optBoolean("default"))) { sendOption(current(key) ?: item, o) }
            })
            root.addView(comp.view)
        }
        return root
    }

    /** Cards whose Details fold is open, kept across a redraw of the same page. */
    private val detailsOpen = HashSet<String>()

    /**
     * A worker question's background, folded under Details after the options (1.8.3, rt-7b29b5cd6c1b; Abhi, Sat Dec 19
     * 2026 ~3:00 PM MYT, "Formatting is broken here": the whole worker message showed as one wall of text before the
     * question). The laptop sends it apart as `details` when asked with details=1 (protocol 15).
     */
    private fun detailsFold(key: String, details: String): View {
        val col = Ui.vbox(host)
        val body = md(details, 14f).apply { setTextColor(pal.muted) }
        val head = Ui.hbox(host).apply {
            minimumHeight = Ui.touch(host)
            setPadding(0, Ui.dp(host, 12), 0, 0)
            isClickable = true
            isFocusable = true
            val ta = host.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            foreground = ta.getDrawable(0)
            ta.recycle()
        }
        val label = Ui.text(host, "", 15f * scale, pal.accent, bold = true)
        val chevron = android.widget.ImageView(host).apply { setImageResource(R.drawable.ic_arrow_down); imageTintList = Ui.tint(pal.accent) }
        head.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chevron, LinearLayout.LayoutParams(Ui.dp(host, 20), Ui.dp(host, 20)))
        fun draw() {
            val open = key in detailsOpen
            label.text = if (open) "Hide details" else "Details"
            chevron.rotation = if (open) 180f else 0f
            body.visibility = if (open) View.VISIBLE else View.GONE
            head.contentDescription = if (open) "Hide details" else "Details, the background to this question. Show"
            ViewCompat.setStateDescription(head, if (open) "Expanded" else "Collapsed")
        }
        head.setOnClickListener {
            if (!detailsOpen.add(key)) detailsOpen.remove(key)
            draw()
        }
        draw()
        col.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(body)
        return col
    }

    private fun section(text: String) = Ui.text(host, text, 13f * scale, pal.accent, bold = true).apply {
        setPadding(0, Ui.dp(host, 22), 0, Ui.dp(host, 0))
        isAccessibilityHeading = true
    }

    /**
     * Card text as the laptop sends it, Markdown (inbox_format.structure: paragraphs, numbered and bullet lists, bold,
     * code, links), through the same renderer as CoS chat (the owner, Dec 11 2026: "does not have any formatting").
     * Never HTML; links go only through host.openLink (Opener and LinkRouter). In the list the spans are drawn but not
     * clickable, so a tap anywhere on a card still opens it.
     */
    private fun mdText(src: String): CharSequence =
        Render.markdown(src, { host.openLink(it) }, pal.accent, pal.code, host.resources.displayMetrics.density)

    /** Selectable text whose links open through Opener, as in the detail body. */
    private fun TextView.linksOn() {
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
    }

    private fun md(text: String, sp: Float) = TextView(host).apply {
        this.text = mdText(text)
        textSize = sp * scale
        setTextColor(pal.ink)
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
        setPadding(0, Ui.dp(host, 12), 0, 0)
    }

    // --- sending -------------------------------------------------------------------------------------------------

    private fun sendOption(item: JSONObject, o: JSONObject) {
        val label = o.optString("label").ifBlank { o.optString("letter") }
        val line = if (item.optString("kind") == "reminder") "$label…" else "Sending to ${item.optString("workstream_name")}: $label"
        send(item, JSONObject().put("letter", o.optString("letter")), line, "/api/inbox/answer")
    }

    private fun sendText(item: JSONObject, text: String, images: List<Attachments.Item>) {
        val key = item.optString("key")
        val comp = composers[key]
        val who = item.optString("workstream_name")
        val n = images.size
        val line = "Sending your answer" + (if (n > 0) " and $n image${if (n > 1) "s" else ""}" else "") + " to $who"
        send(item, JSONObject().put("text", text), line, "/api/inbox/answer", images = images,
            restore = { comp?.restore(text, images) }, accepted = { composers.remove(key) })
    }

    /** Done on an owner step: protocol 8 through /act (it may carry a continuation), protocol 7 through /dismiss. */
    private fun plainTitle(item: JSONObject): String =
        item.optString("title").ifBlank { situation(item) ?: item.optString("ask") }.replace("**", "").take(90)

    private fun done(item: JSONObject) {
        val line = if (item.optString("kind") == "todo") "Marking done: ${item.optString("title")}"
            else if (tabsMode) InboxTabs.sendLine("done", "Done", plainTitle(item), item.optString("kind"), item.optString("workstream_name"))
            else "Closing the step for ${item.optString("workstream_name")}"
        if (v8) send(item, JSONObject().put("action", "done"), line, "/api/inbox/act")
        else send(item, JSONObject(), line, "/api/inbox/dismiss")
    }

    private fun act(item: JSONObject, a: JSONObject) {
        val who = item.optString("workstream_name")
        when (val id = a.optString("id")) {
            "done" -> done(item)
            "snooze" -> swipeAct(item, "later")
            "later_v7" -> putOff(item)
            "do_it" -> send(item, JSONObject().put("action", id), "Sending to $who: do it for me", "/api/inbox/act")
            "not_needed" -> send(item, JSONObject().put("action", id), "Closing for $who: not needed", "/api/inbox/act")
            "mark_read" -> send(item, JSONObject().put("action", id), "Marking read: $who", "/api/inbox/act")
            "unread" -> moveBack(item)
            // 1.9.2: Dismiss, Do later and Back to the Inbox go like any answer (4 s Undo, client id, proof).
            "dismiss", "do_later", "undo_later" -> send(item, JSONObject().put("action", id),
                InboxTabs.sendLine(id, a.optString("label"), plainTitle(item), item.optString("kind"), who), "/api/inbox/act")
            else -> send(item, JSONObject().put("action", id), "Sending to $who: ${a.optString("label")}", "/api/inbox/act")
        }
    }

    /** Adds one of the owner's own to-dos (1.5.6). A lost reply is asked again with the same client id, so a slow
     *  laptop never adds it twice; a refusal gives the words back to the box. */
    private fun addTodo(text: String) {
        val clientId = java.util.UUID.randomUUID().toString().replace("-", "")
        val body = JSONObject().put("text", text).put("client_id", clientId)
        mine[clientId] = System.currentTimeMillis()
        // 1.8.4: held on the phone while the laptop is out of reach (or when something already waits).
        val holdTodo = {
            val why = host.outbox.hold("todo", "/api/inbox/todo", body, "New to-do", "text")
            if (why == null) host.snack(frame, HELD) else { todoComposer.restore(text, emptyList()); host.snack(frame, why) }
        }
        if (host.outbox.holdFirst()) { holdTodo(); host.outbox.kick(); return }
        host.snack(frame, "Adding: $text")
        Thread {
            var code = 0
            var json = JSONObject()
            for (wait in longArrayOf(0, 2_000, 5_000, 10_000)) {
                if (wait > 0) try { Thread.sleep(wait) } catch (e: InterruptedException) { }
                code = try { host.api.postJson("/api/inbox/todo", body, timeoutS = 20).also { json = it.second }.first }
                    catch (e: Api.Unpaired) { -1 } catch (e: Exception) { 0 }
                if (code == 0) break   // 1.8.4: no answer: held (the queue retries, the client id stops a double)
                if (code < 500) break
            }
            host.runOnUiThread {
                when {
                    code == 0 -> holdTodo()
                    code in 200..299 -> json.optString("id").takeIf { it.isNotBlank() }?.let { mine[it] = System.currentTimeMillis() }
                    code == 0 || code >= 500 -> host.snack(frame, "Not confirmed: the laptop did not answer. Check the list before adding it again.")
                    else -> {
                        todoComposer.restore(text, emptyList())
                        host.snack(frame, json.optString("text").ifBlank { if (code == -1) "Not paired. Open Settings and pick Pair again." else "Not added (HTTP $code)." })
                    }
                }
                poller.now()
            }
        }.start()
    }

    /** Swipe left (dismiss) or right (later, 3 hours): the card leaves at once, with Undo. */
    private fun swipeAct(item: JSONObject, action: String) {
        if (fromCache) { host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }   // 1.8.2: never act on a saved list
        val key = item.optString("key")
        hiddenHere.add(key)
        if (pageKey == key) closePage()
        if (selected == key) selected = null
        last?.let { render(it) }
        val body = JSONObject().put("key", key).put("version", item.optString("version")).put("action", action)
        Thread {
            val (code, json) = try { host.api.postJson("/api/inbox/swipe", body, timeoutS = 20) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                if (code !in 200..299) {
                    hiddenHere.remove(key)
                    last?.let { render(it) }
                    host.snack(frame, json.optString("text").ifBlank {
                        if (code == 0) "Could not reach the laptop. The card is still here." else "That card changed. Look again."
                    })
                } else {
                    val text = json.optString("text").ifBlank {
                        if (action == "dismiss") (if (isDone(item)) (if (last?.has("read") == true) "Moved to Read." else "Marked read.")
                            else "Dismissed. The worker keeps its default. It waits under Dismissed.")
                        else "Back in 3 hours, with a new notification."
                    }
                    host.snackAction(frame, text, "Undo", 6000) { undoSwipe(item) }
                }
                poller.now()
            }
        }.start()
    }

    private fun undoSwipe(item: JSONObject) {
        val key = item.optString("key")
        val body = JSONObject().put("key", key).put("version", item.optString("version")).put("action", "undo")
        Thread {
            val code = try { host.api.postJson("/api/inbox/swipe", body, timeoutS = 20).first } catch (e: Exception) { 0 }
            host.runOnUiThread {
                if (code in 200..299) { hiddenHere.remove(key); last?.let { render(it) } }
                else host.snack(frame, if (code == 0) "Could not reach the laptop to undo." else "Could not undo: that card changed.")
                poller.now()
            }
        }.start()
    }

    /** Protocol 7 Later: the step leaves the cards for the quiet Later row at once; nothing closes and nothing is sent. */
    private fun putOff(item: JSONObject) {
        if (fromCache) { host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }   // 1.8.2: never act on a saved list
        val key = item.optString("key")
        val body = JSONObject().put("key", key).put("version", item.optString("version"))
        hiddenHere.add(key)
        if (pageKey == key) closePage()
        if (selected == key) selected = null
        last?.let { render(it) }
        Thread {
            val code = try { host.api.postJson("/api/inbox/later", body, timeoutS = 20).first } catch (e: Exception) { 0 }
            host.runOnUiThread {
                if (code !in 200..299) {
                    hiddenHere.remove(key)
                    last?.let { render(it) }
                    host.snack(frame, if (code == 0) "Could not reach the laptop. The step is still here." else "That step changed. Look again.")
                }
                poller.now()
            }
        }.start()
    }

    /**
     * Sends an answer or action. The card leaves at once and its line shows with Undo for 4 seconds (the safety net
     * that replaced the confirm dialogs); then images upload and the POST goes, retried with the same client id
     * while the reply is lost.
     */
    private fun send(item: JSONObject, body: JSONObject, line: String, path: String, images: List<Attachments.Item> = emptyList(),
                     restore: (() -> Unit)? = null, accepted: (() -> Unit)? = null) {
        // 1.8.2: never act on a saved list while the live one is coming. The composer already emptied its box, so the
        // words and images go back. 1.8.4: with the laptop out of reach the answer is held instead; the laptop checks
        // the card's version when it arrives and refuses it if the card changed meanwhile ("Not sent").
        if (fromCache && !host.outbox.holdFirst()) { restore?.invoke(); host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }
        val key = item.optString("key")
        val clientId = java.util.UUID.randomUUID().toString().replace("-", "")
        body.put("key", key).put("version", item.optString("version")).put("client_id", clientId)
        frame.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        val mark = Pending(line, clientId).apply { held = true }
        pending[key] = mark
        mine[clientId] = System.currentTimeMillis()
        if (selected == key) selected = null
        if (pageKey == key) closePage()
        last?.let { render(it) }
        val fire = Runnable {
            mark.held = false
            last?.let { render(it) }
            post(item, body, path, mark, images, restore, accepted)
        }
        handler.postDelayed(fire, UNDO_MS)
        host.snackAction(frame, line, "Undo", UNDO_MS.toInt()) {
            if (!mark.held) { host.snack(frame, "Already sent."); return@snackAction }
            handler.removeCallbacks(fire)
            if (pending[key] === mark) pending.remove(key)
            mine.remove(clientId)
            restore?.invoke()
            last?.let { render(it) }
        }
    }

    private fun post(item: JSONObject, body: JSONObject, path: String, mark: Pending, images: List<Attachments.Item>,
                     restore: (() -> Unit)?, accepted: (() -> Unit)?) {
        val key = item.optString("key")
        // 1.8.4 (rt-24fa529a1991): the laptop missed its last check, or something already waits: held now, in order.
        if (host.outbox.holdFirst()) { holdAnswer(item, body, mark, path, images, restore, accepted); return }
        Thread {
            if (images.isNotEmpty()) {
                // Images go up first; the answer then names them by id. A failed upload gives back the draft and images.
                val ids = try {
                    Attachments(host) {}.upload(images)
                } catch (e: java.io.IOException) {
                    host.runOnUiThread { holdAnswer(item, body, mark, path, images, restore, accepted) }   // 1.8.4
                    return@Thread
                } catch (e: Exception) {
                    host.runOnUiThread {
                        if (pending[key] === mark) pending.remove(key)
                        restore?.invoke()
                        last?.let { render(it) }
                        host.snack(frame, when (e) {
                            is Api.Unpaired -> "Not paired. Open Settings and pick Pair again."
                            is Api.Failed -> e.message ?: "The image did not upload."
                            else -> "Not sent: cannot reach the laptop. Is Tailscale on?"
                        })
                    }
                    return@Thread
                }
                body.put("images", JSONArray(ids))
            }
            // A reply that never came may still have been accepted: ask again with the same client id, which the
            // laptop answers with the first job (never a second send). Only a definite answer ends the loop.
            val waits = longArrayOf(2_000, 5_000, 10_000, 20_000)
            var code = 0
            var json = JSONObject()
            var why = ""
            var lost = false   // once a reply went missing, an error page (a restart, Tailscale serve) is unknown too
            for (attempt in 0..waits.size) {
                try {
                    val (c, j) = host.api.postJson(path, body, timeoutS = 20)
                    code = c; json = j
                } catch (e: Api.Unpaired) {
                    code = -1; why = "Not paired. Open Settings and pick Pair again."
                } catch (e: Exception) {
                    code = 0
                }
                if (code == 0) lost = true
                val unknown = code == 0 || (lost && code >= 500)
                // 1.8.4: no answer at all: held on the phone with this client id, which the laptop keeps for 7 days, so
                // an answer that did get through is never sent twice. The queue does the retrying from here.
                if (code == 0) break
                if (!unknown || attempt == waits.size) break
                host.runOnUiThread { mark.checking = true; last?.let { render(it) } }
                try { Thread.sleep(waits[attempt]) } catch (e: InterruptedException) { }
            }
            host.runOnUiThread {
                mark.checking = false
                when {
                    code in 200..299 -> {
                        accepted?.invoke()
                        mark.accepted = true
                        json.optString("id").takeIf { it.isNotBlank() }?.let { mine[it] = System.currentTimeMillis() }
                        last?.let { render(it) }
                    }
                    // The laptop's own answer row already showed up: that is the outcome, no extra line.
                    mark.clientId in jobClients -> accepted?.invoke()
                    // Answered elsewhere (1.4): nothing was sent. The page comes back with the draft and says so.
                    // A to-do that changed or was closed elsewhere: the laptop's own words, no answer page (1.5.6).
                    code == 409 && item.optString("kind") == "todo" -> {
                        if (pending[key] === mark) pending.remove(key)
                        last?.let { render(it) }
                        host.snack(frame, json.optString("text").ifBlank { "That to-do changed or is already done." })
                    }
                    code == 409 -> {
                        if (pending[key] === mark) pending.remove(key)
                        restore?.invoke()
                        last?.let { render(it) }
                        pageNotes[key] = ANSWERED
                        detailFor = null
                        open(item)
                        pageNotes[key] = ANSWERED   // open() on the phone clears the old page's note first
                        pageBanner?.takeIf { pageBannerKey == key }?.apply { text = ANSWERED; visibility = View.VISIBLE }
                    }
                    code == 0 || (lost && code >= 500) -> {
                        body.remove("images")   // the queue uploads its own copies when it sends
                        holdAnswer(item, body, mark, path, images, restore, accepted)
                    }
                    else -> {
                        if (pending[key] === mark) pending.remove(key)
                        restore?.invoke()
                        last?.let { render(it) }
                        host.snack(frame, json.optString("text").ifBlank { why.ifBlank { "Not sent (HTTP $code)." } })
                    }
                }
                poller.now()
            }
        }.start()
    }

    /**
     * 1.8.4 (rt-24fa529a1991): keep an answer or button on the phone until the laptop answers. The card leaves the
     * list with a "Held on the phone" line in its place; the laptop checks the card's version when it arrives, so an
     * answer to a card that changed or closed meanwhile is refused and shows as "Not sent", never applied to the
     * newer card. Main thread. When it cannot be held, the words go back to the box, as before.
     */
    private fun holdAnswer(item: JSONObject, body: JSONObject, mark: Pending, path: String, images: List<Attachments.Item>,
                           restore: (() -> Unit)?, accepted: (() -> Unit)?) {
        val key = item.optString("key")
        if (pending[key] === mark) pending.remove(key)
        val field = if (body.has("text")) "text" else ""
        val title = OutboxLogic.titleFor(mark.line, item.optString("title").ifBlank { item.optString("summary") })
        val why = host.outbox.hold("answer", path, body, title, field, images.map { it.jpeg }, card = key)
        if (why == null) {
            accepted?.invoke()
            host.snack(frame, HELD)
        } else {
            restore?.invoke()
            host.snack(frame, why)
        }
        last?.let { render(it) }
    }

    /** The open question left the list: the page stays, with a line saying so. */
    private fun sectionOf(json: JSONObject, key: String): String? {
        // 1.9.2: the tab it moved to, by the overview's keys ("This card is now in Do later").
        val ov = json.optJSONObject("overview")
        if (tabsMode && ov != null) {
            val id = cardId(key)
            val byKey = allItems(json).associateBy { it.optString("key") }
            val same = { k: String -> (byKey[k]?.optString("card_id")?.ifBlank { null } ?: cardId(k)) == id }
            for (tab in InboxTabs.order(tabs3)) {
                val sec = ovSection(ov, InboxTabs.ovId(tab)) ?: continue
                val inFolds = tab == InboxTabs.LATER_ALL && InboxTabs.LATER_FOLDS.any { g -> groupKeys(sec, g).any(same) }
                if (keysOf(sec).any(same) || inFolds) return sec.optString("tab").ifBlank { InboxTabs.tabName(tab) }
            }
            val home = if (tabs3) "To read" else "Other"
            if (tabs3 && ovSection(ov, InboxTabs.OTHER)?.let { keysOf(it).any(same) } == true) return "To read, under Upkeep"
            if (arr(json, "dismissed").any { it.optString("card_id").ifBlank { cardId(it.optString("key")) } == id }) return "$home, under Dismissed"
            if (arr(json, "read").any { it.optString("card_id").ifBlank { cardId(it.optString("key")) } == id }) return "$home, under Read"
            return null
        }
        val names = listOf("asks" to "Needs you", "steps" to "Needs you", "done" to "Done", "read" to "Read",
            "dismissed" to "Dismissed", "todos" to "To-do")
        val id = cardId(key)
        return names.firstOrNull { (name, _) -> arr(json, name).any { it.optString("card_id").ifBlank { cardId(it.optString("key")) } == id } }?.second
    }

    /** The laptop's stable card id (protocol 10): one per task and question, whatever its key's prefix. */
    private fun cardId(key: String): String =
        Regex("^[qgak]:(rt-[0-9a-f]{12}):(q\\d+)$").find(key)?.let { "c:${it.groupValues[1]}:${it.groupValues[2]}" } ?: key

    private fun noteOnPage(key: String, text: String) {
        pageNotes[key] = text
        pageBanner?.takeIf { pageBannerKey == key }?.apply { this.text = text; visibility = View.VISIBLE }
    }

    private fun settled(key: String) {
        if (pageNotes[key] == null) pageNotes[key] = SETTLED
        pageBanner?.takeIf { pageBannerKey == key }?.apply { text = pageNotes[key]; visibility = View.VISIBLE }
    }

    // --- The Inbox as top tabs (1.9.2, rt-ae8edcee21a6) ---------------------------------------------------------------
    // 1.9.1's stacked sections (summary row with jumps, section headers, one folded Everything else card) went with
    // it: each section is its own tab now.

    private fun homeOrDone() = if (tabs3) InboxTabs.READ else if (tabsMode) InboxTabs.OTHER else "done"

    private fun backLabel() = if (tabsMode) InboxTabs.backTo(tabs3) else "Back to Done"

    /** One of Later's folds: the keys the laptop names under it (`groups`). */
    private fun groupKeys(sec: JSONObject?, id: String): List<String> =
        sec?.optJSONObject("groups")?.optJSONArray(id)?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()

    /** The chip row for the layout the laptop sends: three chips share the width and never scroll (1.9.3, Abhi: "The
     *  tabs don't fit"), 48dp tall like Nudges' control; five keep 1.9.2's sideways row. */
    private fun layoutChips(three: Boolean) {
        if (chipsFor == three) return
        chipsFor = three
        tabRow.isFillViewport = three
        tabToggle.layoutParams = android.widget.FrameLayout.LayoutParams(
            if (three) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT)
        val shownIds = InboxTabs.order(three)
        for ((id, b) in tabChips) {
            b.visibility = if (id in shownIds) View.VISIBLE else View.GONE
            b.layoutParams = if (three) LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            b.minHeight = Ui.dp(host, if (three) 48 else 40)
            b.setPaddingRelative(Ui.dp(host, if (three) 4 else 14), 0, Ui.dp(host, if (three) 4 else 14), 0)
            b.maxLines = if (largeText) 2 else 1
            // Three chips at a third of the width each: the label shrinks a little before it would be cut.
            if (three) androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(b, 10, 14, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP)
            else {
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeWithDefaults(b,
                    androidx.core.widget.TextViewCompat.AUTO_SIZE_TEXT_TYPE_NONE)
                b.textSize = 14f   // back to 1.9.2 size after the three-chip autosize (code review)
            }
        }
    }

    private fun sectionIds(ov: JSONObject): List<String> =
        ov.optJSONArray("sections")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") } } ?: emptyList()

    private fun keysOf(sec: JSONObject): List<String> =
        sec.optJSONArray("keys")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: emptyList()

    private fun ovSection(ov: JSONObject, id: String): JSONObject? {
        val secs = ov.optJSONArray("sections") ?: return null
        return (0 until secs.length()).mapNotNull { secs.optJSONObject(it) }.firstOrNull { it.optString("id") == id }
    }

    /** A section's cards that are still on screen here (not just answered, swiped or held on the phone). */
    private fun sectionItems(ov: JSONObject, id: String, shown: List<JSONObject>): List<JSONObject> {
        val sec = ovSection(ov, InboxTabs.ovId(id)) ?: return emptyList()
        val byKey = shown.associateBy { it.optString("key") }
        return keysOf(sec).mapNotNull { byKey[it] }
    }

    private fun quietLine(text: String): View = Ui.text(host, text, 14f * scale, pal.muted).apply {
        setPadding(0, Ui.dp(host, 2), 0, Ui.dp(host, 6))
    }

    private fun subHeader(text: String, n: Int): View = Ui.text(host, "$text · $n", 13f * scale, pal.muted, bold = true).apply {
        setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 2))
        isAccessibilityHeading = true
    }

    /** One tab's cards. Action is one list, live asks first, with only the asks going with their default under their
     *  own header (they wait on nobody). Other is folded groups. Read and the full to-do list open from Other. */
    private fun drawTab(ov: JSONObject, shown: List<JSONObject>, pool: List<JSONObject>, dismissed: List<JSONObject>,
                        read: List<JSONObject>) {
        val dim = if (stale || fromCache) 0.55f else 1f
        when (section) {
            InboxTabs.OTHER -> { otherTab(ov, pool, dismissed, read); return }
            InboxTabs.READ_LIST, InboxTabs.TODO_LIST -> list.addView(backRow())
        }
        if (tabs3 && section == InboxTabs.READ) {
            // His reports first, then Upkeep, Closed for you and the history as folds (1.9.3).
            shown.forEach { list.addView(card(it).apply { alpha = dim }) }
            otherTab(ov, pool, dismissed, read, under = shown.isNotEmpty())
            return
        }
        if (tabs3 && section == InboxTabs.LATER_ALL) { laterTab(ov, shown, pool); return }
        if (shown.isEmpty()) { list.addView(empty()); return }
        when (section) {
            InboxTabs.ACTION -> {
                val live = shown.filter { it.optString("group") != "defaulted" }
                val went = shown.filter { it.optString("group") == "defaulted" }
                live.forEach { list.addView(card(it).apply { alpha = dim }) }
                if (went.isNotEmpty()) {
                    list.addView(groupHeader("${went.first().optString("group_title").ifBlank { "Going with default" }} · ${went.size}",
                        collapsible = false, open = true))
                    went.forEach { list.addView(card(it).apply { alpha = dim }) }
                }
            }
            InboxTabs.TODO_LIST -> groups(shown, single = false)
            else -> shown.forEach { list.addView(card(it).apply { alpha = dim }) }
        }
    }

    /** The row at the top of a list opened from Other: back to Other. */
    private fun backRow(): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 48)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 4))
        addView(chevron(pal.accent).apply { rotation = 180f })
        addView(Ui.text(host, backLabel(), 14f * scale, pal.accent, bold = true).apply { setPadding(Ui.dp(host, 6), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        isClickable = true
        isFocusable = true
        contentDescription = backLabel()
        setOnClickListener { section = InboxTabs.parentOf(section, tabs3); selected = null; last?.let { render(it) } }
    }

    /** Later (1.9.3): this week's to-dos as cards, soonest first, then folds that open to their cards in place: After
     *  this week, No date and Saved for later with their buttons, Waiting on others as plain rows (nothing there is
     *  his to do). Abhi, Mon Dec 21 2026: "Some of the other expanded tabs don't seem to be doing anything when I
     *  click on them". */
    private fun laterTab(ov: JSONObject, shown: List<JSONObject>, pool: List<JSONObject>) {
        val dim = if (stale || fromCache) 0.55f else 1f
        val sec = ovSection(ov, InboxTabs.LATER_ALL)
        val byKey = pool.associateBy { it.optString("key") }
        val folds = InboxTabs.LATER_FOLDS.mapNotNull { id ->
            val items = groupKeys(sec, id).mapNotNull { byKey[it] }
            val ln = sec?.optJSONArray("lines")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
                ?.firstOrNull { it.optString("id") == id }
            if (items.isEmpty() || ln == null) null else Triple(id, ln, items)
        }
        if (shown.isEmpty() && folds.isEmpty()) { list.addView(empty()); return }
        if (shown.isNotEmpty()) {
            list.addView(subHeader("This week", shown.size))
            shown.forEach { list.addView(card(it).apply { alpha = dim }) }
        }
        for ((id, ln, items) in folds) {
            val open = "later:$id" in openGroups
            list.addView(foldHead("later:$id", ln.optString("lead"), items.size, ln.optString("text"), open, dim))
            if (!open) continue
            if (id == "waiting") {
                val box = Ui.vbox(host, 16, 4)
                items.forEach { box.addView(miniLine(it)) }
                list.addView(Ui.card(host, pal).apply { addView(box); alpha = dim })
            } else items.forEach { list.addView(card(it).apply { alpha = dim }) }
        }
    }

    /** A fold's header card: its name and count, a line under it, the chevron on the right that turns when it is open,
     *  48dp tall, read out as expanded or collapsed. */
    private fun foldHead(key: String, title: String, n: Int, line: String, open: Boolean, dim: Float): View {
        val c = Ui.card(host, pal)
        val head = Ui.hbox(host).apply {
            minimumHeight = Ui.dp(host, 48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(host, 16), Ui.dp(host, 4), Ui.dp(host, 12), Ui.dp(host, 4))
            addView(Ui.vbox(host).apply {
                setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6))
                addView(Ui.text(host, "$title · $n", 16f * scale, pal.ink, bold = true))
                if (line.isNotBlank()) addView(Ui.text(host, mdText(line), 13f * scale, pal.muted, maxLines = 2))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(chevron(pal.muted).apply { rotation = if (open) 90f else 0f })
            isClickable = true
            isFocusable = true
            isAccessibilityHeading = true
            contentDescription = "$title, $n. $line"
            ViewCompat.setStateDescription(this, if (open) "Expanded" else "Collapsed")   // API 29 too (code review)
            setOnClickListener { if (!openGroups.remove(key)) openGroups.add(key); last?.let { render(it) } }
        }
        c.addView(head)
        return FrameLayout(host).apply { setPadding(0, Ui.dp(host, 5), 0, Ui.dp(host, 5)); addView(c); alpha = dim }
    }

    private fun chevron(tint: Int): View = android.widget.ImageView(host).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = Ui.tint(tint)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18))
    }

    /** One to-do on one line: its day as the bold lead, then its title. A tap opens it, with Done. */
    private fun todoLine(item: JSONObject, lead: String): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 48)
        gravity = Gravity.CENTER_VERTICAL
        val title = item.optString("title").ifBlank { item.optString("ask") }
        val head = lead.ifBlank { item.optString("due_label").ifBlank { "To-do" } }
        addView(Ui.text(host, mdText("**$head:** $title"), 15f * scale, pal.ink, maxLines = 2),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(chevron(pal.muted))
        isClickable = true
        isFocusable = true
        contentDescription = "$head: $title. Open"
        setOnClickListener { open(item) }
    }

    /** A row's bold lead and text, without a repeated source name or a second colon (design review). A title that
     *  names a numbered worker ("Moving House 2 books the van") keeps its words under the lead Worker. */
    private fun rowText(who: String, raw: String): Pair<String, String> {
        var text = raw.trim()
        if (who.isNotBlank() && text.startsWith(who, ignoreCase = true)) {
            val rest = text.substring(who.length)
            if (Regex("^ \\d+ ").containsMatchIn(rest)) return "Worker" to text
            text = rest.trimStart(' ', ':')
        }
        if (text.startsWith("You answered: ")) text = "answered, " + text.removePrefix("You answered: ")
        return who to text.ifBlank { raw }
    }

    /** A card inside Everything else, on one line: its source as the bold lead, then its title. A tap opens it. */
    private fun miniLine(item: JSONObject): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 48)
        gravity = Gravity.CENTER_VERTICAL
        val (who, title) = rowText(item.optString("workstream_name").ifBlank { "PM OS" },
            item.optString("title").ifBlank { item.optString("situation").ifBlank { item.optString("ask") } })
        addView(Ui.text(host, mdText("**$who:** $title"), 14f * scale, pal.ink, maxLines = 2),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(chevron(pal.muted))
        isClickable = true
        isFocusable = true
        contentDescription = "$who: $title. Open"
        setOnClickListener { open(item) }
    }

    private fun navLine(text: String, icon: Int, go: () -> Unit): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 48)
        gravity = Gravity.CENTER_VERTICAL
        addView(android.widget.ImageView(host).apply { setImageResource(icon); imageTintList = Ui.tint(pal.accent) },
            LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
        addView(Ui.text(host, text, 14f * scale, pal.accent, bold = true).apply { setPadding(Ui.dp(host, 8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(chevron(pal.accent))
        isClickable = true
        isFocusable = true
        contentDescription = "$text. Open"
        setOnClickListener { go() }
    }

    /** Other (1.9.2): one folded card per group, each with its count and one line, in the laptop's order: Upkeep (Done
     *  for all), Workers, Waiting on others, Later to-dos, Closed for you (Reopen), Answers sent, then history that is
     *  not part of the tab's count: Dismissed and Read. Open, a group lists its cards, each opening to its page. */
    private fun otherTab(ov: JSONObject, pool: List<JSONObject>, dismissed: List<JSONObject>, read: List<JSONObject>,
                         under: Boolean = false) {
        val sec = ovSection(ov, InboxTabs.OTHER)
        val dim = if (stale || fromCache) 0.55f else 1f
        val byKey = pool.associateBy { it.optString("key") }
        val items = sec?.let { keysOf(it).mapNotNull { k -> byKey[k] } } ?: emptyList()
        val fyi = items.filter { it.optString("section") == "done_for_you" }
        val todosHere = items.filter { it.optString("kind") == "todo" && it.optString("key") != "t:more" }
        val closed = sec?.optJSONArray("closed")
        val lines = mutableListOf<InboxTabs.Group>()
        sec?.optJSONArray("lines")?.let { a ->
            for (i in 0 until a.length()) {
                val ln = a.optJSONObject(i) ?: continue
                val id = ln.optString("id")
                val n = when (id) {
                    "fyi" -> fyi.sumOf { it.optInt("batch", 1) }
                    "closed" -> closed?.length() ?: 0
                    else -> ln.optInt("count", InboxTabs.countIn(ln.optString("short")))
                }
                lines.add(InboxTabs.Group(id, ln.optString("lead"), n, ln.optString("text")))
            }
        }
        val groups = InboxTabs.otherGroups(lines, dismissed.size, read.size)
        if (groups.isEmpty()) { if (!under) list.addView(empty()); return }
        // Under To read's reports (1.9.3) the folds follow the cards with no line of their own.
        if (!tabs3) list.addView(quietLine("Nothing here needs you. Open a group to see it."))
        else if (!under) list.addView(empty())
        for (g in groups) {
            val open = g.id in openGroups
            val c = Ui.card(host, pal)
            val box = Ui.vbox(host, 16, 6)
            val head = Ui.hbox(host).apply {
                minimumHeight = Ui.dp(host, 48)
                gravity = Gravity.CENTER_VERTICAL
                addView(chevron(pal.muted).apply { rotation = if (open) 90f else 0f })
                addView(Ui.vbox(host).apply {
                    setPadding(Ui.dp(host, 8), Ui.dp(host, 6), 0, Ui.dp(host, 6))
                    addView(Ui.text(host, "${g.title} · ${g.count}", 16f * scale, pal.ink, bold = true))
                    if (g.line.isNotBlank()) addView(Ui.text(host, mdText(g.line), 13f * scale, pal.muted, maxLines = 3))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                isClickable = true
                isFocusable = true
                isAccessibilityHeading = true
                contentDescription = "${g.title}, ${g.count}. ${g.line}"
                ViewCompat.setStateDescription(this, if (open) "Expanded" else "Collapsed")   // API 29 too (code review)
                setOnClickListener { if (!openGroups.remove(g.id)) openGroups.add(g.id); last?.let { render(it) } }
            }
            box.addView(head)
            if (open) {
                when (g.id) {
                    "fyi" -> {
                        // Done for all sits inside the open group, away from the fold's chevron (design review).
                        val clearable = fyi.filter { a -> actionIds(a).let { "done" in it || "dismiss" in it } || swipes(a).first }
                        if (clearable.isNotEmpty()) box.addView(Ui.button(host, "Done for all ${clearable.size}", "text", R.drawable.ic_done_all, compact = true) {
                            dismissAll(clearable)
                        }.apply { textSize = 14f * scale; contentDescription = "Done for all ${clearable.size} upkeep cards" },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                        fyi.forEach { box.addView(miniLine(it)) }
                    }
                    // The laptop names which to-dos wait on others and which are later (`groups`); without it they
                    // all list under Later to-dos.
                    "waiting", "later" -> {
                        val named = sec?.optJSONObject("groups")?.optJSONArray(g.id)?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
                        val waitKeys = sec?.optJSONObject("groups")?.optJSONArray("waiting")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet()
                        todosHere.filter { t -> val k = t.optString("key"); named?.contains(k) ?: (g.id == "later" && k !in waitKeys) }
                            .forEach { box.addView(miniLine(it)) }
                    }
                    "closed" -> closed?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { box.addView(closedLine(it)) } }
                    "dismissed" -> dismissed.forEach { box.addView(miniLine(it)) }
                    "read" -> box.addView(navLine("Open Read · ${read.size}", R.drawable.ic_done_all) {
                        section = InboxTabs.READ_LIST; selected = null; last?.let { render(it) } })
                }
                if (!tabs3 && (g.id == "later" || g.id == "waiting")) box.addView(navLine("All your to-dos", R.drawable.ic_schedule) {
                    section = InboxTabs.TODO_LIST; selected = null; last?.let { render(it) } })
            }
            c.addView(box)
            list.addView(FrameLayout(host).apply { setPadding(0, Ui.dp(host, 5), 0, Ui.dp(host, 5)); addView(c); alpha = dim })
        }
        val folded = last?.optString("folded").orEmpty()
        if (folded.isNotBlank()) list.addView(quietLine("Not shown: $folded."))
    }

    private fun actionIds(item: JSONObject): Set<String> =
        item.optJSONArray("actions")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") }.toSet() } ?: emptySet()

    /** A to-do the laptop closed because a live source showed it done: how (the lead), its title and the evidence,
     *  and Reopen. */
    private fun closedLine(row: JSONObject): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 56)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 8))
        val title = row.optString("title")
        val lead = row.optString("lead").ifBlank { "Closed" }
        addView(Ui.text(host, mdText("**$lead:** $title (${row.optString("evidence")})"), 14f * scale, pal.ink, maxLines = 4),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val id = row.optString("todo_id")
        if (id.isNotBlank()) addView(Ui.button(host, "Reopen", "text", R.drawable.ic_refresh, compact = true) {
            reopenTodo(id, title)
        }.apply { textSize = 14f * scale; contentDescription = "Reopen $title" })
    }

    private fun reopenTodo(id: String, title: String) {
        if (fromCache) { host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }
        val body = JSONObject().put("key", "t:$id").put("action", "reopen")
        Thread {
            val (code, json) = try { host.api.postJson("/api/inbox/act", body, timeoutS = 30) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                host.snack(frame, json.optString("text").ifBlank {
                    if (code in 200..299) "Reopened: $title." else if (code == 0) "Could not reach the laptop." else "That to-do changed. Look again."
                })
                poller.now()
            }
        }.start()
    }

    // --- Done in two groups, and Read (1.9.1, rt-f60e87695a0f) -----------------------------------------------------
    // Abhi, Sun Dec 20 2026: "I need done in switchboard to be split between workers that have completed and I don't
    // need to read or review vs workers where I asked a specific question and I want to actually see the answer or
    // outcome ... provide a dismiss or similar to these so I can remove them from my review list".

    /** Done when the laptop sends groups: For you to read first, then Done, nothing to read folded under one header
     *  with Dismiss all. A card's Got it (button or swipe) moves it to Read. */
    private fun doneGroups(toRead: List<JSONObject>, fyi: List<JSONObject>) {
        val dim = if (stale || fromCache) 0.55f else 1f
        val readTitle = toRead.firstOrNull()?.optString("read_group_title")?.ifBlank { null } ?: READ_TITLE
        if (toRead.isEmpty()) list.addView(Ui.text(host, "Nothing new to read.", 14f * scale, pal.muted).apply {
            setPadding(Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 4))
        }) else {
            list.addView(groupHeader("$readTitle · ${toRead.size}", collapsible = false, open = true))
            toRead.forEach { list.addView(card(it).apply { alpha = dim }) }
        }
        if (fyi.isEmpty()) return
        list.addView(fyiHeader(fyi))
        if (fyiOpen) fyi.forEach { list.addView(card(it, compact = true).apply { alpha = dim }) }
    }

    /** The folded group's header: its name and count open or fold it; Dismiss all marks every card in it read. */
    private fun fyiHeader(fyi: List<JSONObject>): View = Ui.hbox(host).apply {
        val title = fyi.first().optString("read_group_title").ifBlank { FYI_TITLE }
        val label = "$title · ${fyi.size}"
        setPadding(0, Ui.dp(host, 20), 0, Ui.dp(host, 4))
        val toggleRow = Ui.hbox(host).apply {
            minimumHeight = Ui.dp(host, 48)
            gravity = Gravity.CENTER_VERTICAL
            addView(android.widget.ImageView(host).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = Ui.tint(pal.muted)
                rotation = if (fyiOpen) 90f else 0f
            }, LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
            addView(Ui.text(host, label, 13f * scale, pal.muted, bold = true).apply {
                setPadding(Ui.dp(host, 6), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            isClickable = true
            isFocusable = true
            isAccessibilityHeading = true
            contentDescription = label
            stateDescription = if (fyiOpen) "Open" else "Folded"
            setOnClickListener { fyiOpen = !fyiOpen; last?.let { render(it) } }
        }
        addView(toggleRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val clearable = fyi.filter { swipes(it).first }
        if (clearable.isNotEmpty() && v8) addView(Ui.button(host, "Mark all read", "text", R.drawable.ic_done_all, compact = true) {
            dismissAll(clearable)
        }.apply {
            textSize = 14f * scale
            contentDescription = "Mark all ${clearable.size} read"
        })
    }

    /** Marks every card read at once (POST /api/inbox/swipe with `keys`), with one Undo for all of them. */
    private fun dismissAll(items: List<JSONObject>) {
        if (fromCache) { host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }   // never act on a saved list
        val keys = items.map { it.optString("key") }
        hiddenHere.addAll(keys)
        if (pageKey?.let { it in keys } == true) closePage()
        if (selected?.let { it in keys } == true) selected = null
        last?.let { render(it) }
        val body = JSONObject().put("keys", JSONArray(keys)).put("action", "dismiss")
        Thread {
            val (code, json) = try { host.api.postJson("/api/inbox/swipe", body, timeoutS = 30) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                if (code !in 200..299) {
                    hiddenHere.removeAll(keys.toSet())
                    last?.let { render(it) }
                    host.snack(frame, json.optString("text").ifBlank {
                        if (code == 0) "Could not reach the laptop. The cards are still here." else "Those cards changed. Look again."
                    })
                } else {
                    val done = json.optJSONArray("keys")?.let { a -> (0 until a.length()).map { a.optString(it) } } ?: keys
                    hiddenHere.removeAll((keys - done.toSet()).toSet())   // any the laptop skipped come back
                    last?.let { render(it) }
                    host.snackAction(frame, json.optString("text").ifBlank { "Marked ${done.size} read." }, "Undo", 6000) {
                        undoAll(done)
                    }
                }
                poller.now()
            }
        }.start()
    }

    private fun undoAll(keys: List<String>) {
        val body = JSONObject().put("keys", JSONArray(keys)).put("action", "undo")
        Thread {
            val code = try { host.api.postJson("/api/inbox/swipe", body, timeoutS = 30).first } catch (e: Exception) { 0 }
            host.runOnUiThread {
                if (code in 200..299) { hiddenHere.removeAll(keys.toSet()); last?.let { render(it) } }
                else host.snack(frame, if (code == 0) "Could not reach the laptop to undo." else "Could not undo: those cards changed.")
                poller.now()
            }
        }.start()
    }

    /** The row at the foot of Done that opens Read. */
    private fun readRow(n: Int): View = Ui.hbox(host).apply {
        minimumHeight = Ui.dp(host, 48)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, Ui.dp(host, 16), 0, Ui.dp(host, 24))   // on the cards' left edge
        val label = "Read · $n in the last two days"
        addView(android.widget.ImageView(host).apply { setImageResource(R.drawable.ic_done_all); imageTintList = Ui.tint(pal.muted) },
            LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
        addView(Ui.text(host, label, 14f * scale, pal.muted).apply { setPadding(Ui.dp(host, 8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(android.widget.ImageView(host).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = Ui.tint(pal.muted)
        }, LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
        isClickable = true
        isFocusable = true
        contentDescription = "$label. Open"
        setOnClickListener { section = "read"; selected = null; last?.let { render(it) } }
    }

    /** Read: what he marked read, newest first, each with Move back. A row at the top goes back to Done. */
    private fun readList(read: List<JSONObject>) {
        list.addView(Ui.hbox(host).apply {
            minimumHeight = Ui.dp(host, 48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 4))
            addView(android.widget.ImageView(host).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = Ui.tint(pal.accent)
                rotation = 180f
            }, LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
            addView(Ui.text(host, backLabel(), 14f * scale, pal.accent, bold = true).apply { setPadding(Ui.dp(host, 6), 0, 0, 0) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            isClickable = true
            isFocusable = true
            contentDescription = backLabel()
            setOnClickListener { section = "done"; selected = null; last?.let { render(it) } }
        })
        if (read.isEmpty()) { list.addView(empty()); return }
        list.addView(groupHeader("Read · ${read.size}", collapsible = false, open = true))
        val dim = if (stale || fromCache) 0.55f else 1f
        read.forEach { list.addView(card(it).apply { alpha = dim }) }
    }

    /** Mark unread: a card in Read goes back to Done (a dismissed question to Needs you), as an Undo of its Got it. */
    private fun moveBack(item: JSONObject) {
        if (fromCache) { host.snack(frame, InboxCache.WAIT_FOR_LIVE); return }
        val key = item.optString("key")
        movedBack.add(key)
        if (pageKey == key) closePage()
        if (selected == key) selected = null
        last?.let { render(it) }
        val body = JSONObject().put("key", key).put("version", item.optString("version")).put("action", "undo")
        Thread {
            val (code, json) = try { host.api.postJson("/api/inbox/swipe", body, timeoutS = 20) } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                if (code !in 200..299) {
                    movedBack.remove(key)
                    last?.let { render(it) }
                    host.snack(frame, json.optString("text").ifBlank { if (code == 0) "Could not reach the laptop." else "That card changed. Look again." })
                } else host.snack(frame, if (item.optString("dismissed_at").isBlank()) "Back in Done." else "Back in Needs you.")
                poller.now()
            }
        }.start()
    }


    /** Needs you in groups (1.4): worker questions and steps, then CoS asked in chat, Due today, and Went with
     *  default, each under a sub-header with its count. Went with default is one row until tapped. */
    private fun groups(shown: List<JSONObject>, single: Boolean = true) {
        // 1.5: a laptop from Dec 10 2026 sends only live asks here, all in one group. One group needs no sub-header:
        // the Needs you tab already names it and counts it, and the first card then lines up with the detail pane.
        // To-do (1.5.6) always shows its group headers: they carry the due order.
        if (single && shown.map { it.optString("group") }.distinct().size == 1 && shown.first().optString("group") != "defaulted") {
            shown.forEach { list.addView(card(it).apply { alpha = if (stale || fromCache) 0.55f else 1f }) }
            return
        }
        val known = listOf("", "cos", "todo", "defaulted")
        val order = known + shown.map { it.optString("group") }.filter { it !in known }.distinct()
        val fallback = mapOf("" to "From your workers", "cos" to "CoS asked in chat", "todo" to "Due today", "defaulted" to "Going with default")
        for (g in order) {
            val items = shown.filter { it.optString("group") == g }
            if (items.isEmpty()) continue
            val title = items.first().optString("group_title").ifBlank { fallback[g] ?: g }
            // 1.5.6: Going with default is always open (Abhi, Dec 11 2026: a folded row hid the Tab question).
            list.addView(groupHeader("$title · ${items.size}", collapsible = false, open = true))
            items.forEach { list.addView(card(it).apply { alpha = if (stale || fromCache) 0.55f else 1f }) }
        }
    }

    private fun groupHeader(text: String, collapsible: Boolean, open: Boolean): View = Ui.hbox(host).apply {
        setPadding(0, Ui.dp(host, 16), 0, Ui.dp(host, 4))   // on the cards' left edge
        addView(Ui.text(host, text, 13f * scale, if (collapsible) pal.muted else pal.accent, bold = true).apply {
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (collapsible) {
            minimumHeight = Ui.dp(host, 48)
            addView(android.widget.ImageView(host).apply {
                setImageResource(R.drawable.ic_chevron_right)
                imageTintList = Ui.tint(pal.muted)
                rotation = if (open) 90f else 0f
            }, LinearLayout.LayoutParams(Ui.dp(host, 18), Ui.dp(host, 18)))
            isClickable = true
            isFocusable = true
            contentDescription = text
            ViewCompat.setStateDescription(this, if (open) "Open" else "Folded")   // API 29 too (code review)
            setOnClickListener { defaultedOpen = !defaultedOpen; last?.let { render(it) } }
        }
    }

    // Last in the class on purpose: Kotlin runs initializers in order, and render() needs every field above
    // (1.8.2 emulator pass: drawing from the first init block hit `cards` before it existed).
    init {
        // The last Inbox drawn here shows at once, dimmed, until the live list replaces it. It draws on the next frame,
        // after shown() has sent the live request: drawing first held that request back by about 0.6 s on the
        // emulator. A live list that already landed wins.
        list.addView(Ui.text(host, "Loading…", 15f, pal.muted))
        handler.post {
            if (last == null) readSaved()?.let { saved ->
                fromCache = true
                lastOkAt = saved.first
                savedVersion = saved.second.optString("version")
                render(saved.second)
            }
        }
    }

    companion object {
        /** One thread for every save of the Inbox list (1.8.2). */
        private val SAVER = java.util.concurrent.Executors.newSingleThreadExecutor()
        /** Groups whose note says where the card stands: going with its default, what you chose, or why it was kept. */
        val NOTE_GROUPS = setOf("defaulted", "answered", "kept")
        /** Done's two groups when a card names none (1.9.1, rt-f60e87695a0f). */
        const val READ_TITLE = "For you to read"
        const val FYI_TITLE = "Done, nothing to read"
        const val SETTLED = "This settled while you were typing: the worker went on with its default. Your answer will still reach it."
        const val ANSWERED = "This was answered elsewhere. Nothing was sent."
        /** How long a send waits with Undo before it goes. */
        const val UNDO_MS = 4_000L
        /** The header band on both tablet panes: the list's section switch and the detail pane's title row. */
        const val HEADER_DP = 56
    }
}
