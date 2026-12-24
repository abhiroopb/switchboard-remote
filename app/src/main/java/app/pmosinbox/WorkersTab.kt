package app.pmosinbox

import android.text.InputType
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every live wmux tab: emoji and name, Running / Idle / Waiting on you, what it is doing, and its age. Live over a
 * held request (/api/workers); pull to refresh. Tap a worker for its latest report and recent messages, read only:
 * a page of its own on the phone, the right-hand pane on the tablet.
 *
 * New worker (the owner, Dec 9 2026: "a + button to the workers tab that lets you open up a new worker"): the button
 * opens a sheet with the brief and an optional workstream ("Auto" lets the router pick). A confirm step, then one
 * request; the laptop runs router-dispatch.sh exactly as CoS does, so the queue, worker cap, guards and report all
 * apply. Grant lines (Browser: owner-named and the like) are refused on the laptop; they need the owner's words in CoS.
 * The new worker shows at the top of the list as Starting, then the router's message line, until its tab appears.
 *
 * 1.5.6 (rt-7e620f9acdb4; the owner, Dec 11 2026: "Show each worker that's running and supplement with a brief
 * description of what it is, roughly how long it's been running for and how long it will take. Also add a tab in
 * workers to show what finished and the outcome as well as what's in the queue and coming up. ... Clear out workers
 * older than a week and give me a swipe to dismiss option"): three segments, as in the Inbox.
 *  - Running: a card per live worker (what it is doing, how long it has run, roughly how long is left), then the other
 *    wmux tabs (CoS, To Do, owner tabs) as before.
 *  - Finished: the last 7 days, newest first, with the outcome; a tap opens the full report and its review note.
 *  - Queue: what waits, in order, why, and roughly when it may start.
 * A swipe either way hides a card on every paired device, with Undo; it never stops or touches the worker. "Show
 * hidden" at the end of a list brings hidden cards back. A laptop before protocol 11 gets the 1.5.5 list.
 *
 * 1.8.2 (rt-8bb0f835075c): the last lists drawn here are kept in app storage (InboxCache.WORKERS_FILE, a day at most)
 * and show at once on open, dimmed under a Refreshing line, instead of "Loading workers…"; hides wait for the live
 * lists. Finished holds the newest 60 (the laptop's cap since rt-a429e471581c), and its note says so once it is full.
 */
class WorkersTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val tablet = Ui.twoPane(host)
    private val frame = FrameLayout(host)
    private val swipe = SwipeRefreshLayout(host)
    private val list = Ui.vbox(host, 16, 4)
    private val note = Ui.text(host, "", 13f, pal.muted)
    private val detailPane = FrameLayout(host)
    override val view: View get() = frame

    private var last: JSONObject? = null
    private var detailRef: String? = null
    // The task in the open worker tab, from the laptop (1.8.4): a held message names it, so a tab number handed to
    // another task while it waited never gets it.
    private var detailTask = ""
    private var phoneDetail: View? = null
    private val cards = HashMap<String, MaterialCardView>()
    /** A brief the laptop did not start, kept for the next sheet so nothing typed is lost. */
    private var draft = ""
    /** Images for the new worker's brief, kept with the draft while the sheet closes (rt-b7265fdc4a3d). */
    private var draftStrip: (() -> Unit)? = null
    private val draftImages by lazy { Attachments(host) { draftStrip?.invoke() } }

    /** Only the lists saved on this device are up (1.8.2, rt-8bb0f835075c): dimmed under a Refreshing line, and no
     *  hide or unhide until the laptop's live lists replace them. */
    private var fromCache = false
    /** When the saved lists on screen were drawn by the laptop's answer (epoch ms), for the Refreshing line. */
    private var savedAt = 0L
    /** The problem line while only the saved lists are up, so a redraw keeps it under the Refreshing wording. */
    private var savedProblem = ""
    /** The newest live lists not yet written, and when the last write went out (code review: the Workers version
     *  moves with each tab's activity line, every few seconds, so writes go at most once a minute and on leaving). */
    private var unsaved: JSONObject? = null
    private var lastWrite = 0L

    private val poller = Poller(host, "workers-poll", "/api/workers", { live(it) }, { problem ->
        swipe.isRefreshing = false
        if (fromCache) { savedProblem = problem; dimIfSaved() } else note.text = problem
    })

    /** The pairing the lists on screen came from (Prefs.base), so a new pairing never shows the old laptop's lists. */
    private var listsFor: String? = null

    /** What he asked for on the saved lists, done when the live ones are here. */
    private var whenLive: (() -> Unit)? = null

    /** The live lists show the same worker in the same tab. By its id, and by its whole name where a row has none. */
    private fun stillThere(ref: String, row: JSONObject): Boolean {
        val json = last ?: return false
        return json.keys().asSequence().mapNotNull { json.optJSONArray(it) }.flatMap { a -> (0 until a.length()).asSequence().mapNotNull { a.optJSONObject(it) } }
            .any { it.optString("ref") == ref && it.optString("id") == row.optString("id") && who(it) == who(row) }
    }

    private fun dropLists() {
        whenLive = null
        back()
        last = null
        listsFor = null
        fromCache = false
        savedAt = 0L
        savedProblem = ""
        unsaved = null
        hidePending.clear()
        showPending.clear()
        list.removeAllViews()
        cards.clear()
        clocks.clear()
        header.visibility = View.GONE
        note.text = LOADING
    }

    /** Lists straight from the laptop: the only thing that ends the saved view. */
    private fun live(json: JSONObject) {
        val wasSaved = fromCache
        fromCache = false
        savedProblem = ""
        listsFor = host.prefs.base
        render(json)
        unsaved = json
        whenLive?.let { whenLive = null; it() }
        if (System.currentTimeMillis() - lastWrite >= 60_000) writeSaved()
        if (BuildConfig.DEBUG) markPaint("saved=false after_saved=$wasSaved")
    }

    /** The saved lists, or null. A file that is damaged or too old is deleted, never kept for ever. */
    private fun readSaved(): Pair<Long, JSONObject>? {
        val f = java.io.File(host.filesDir, InboxCache.WORKERS_FILE)
        if (!f.isFile || !host.prefs.paired) return null
        val got = try {
            InboxCache.decode(f.readText(), System.currentTimeMillis(), InboxCache.WORKERS_MAX_AGE_MS)
                ?.let { it.first to JSONObject(it.second) }
        } catch (e: Exception) { null }
        if (got == null) f.delete()
        return got
    }

    /** The newest live lists on disk for the next open: the first answer at once, then at most once a minute and when
     *  the tab is left. On one background thread, so two writes never interleave and the text is built off the main
     *  thread (a live answer is never changed after it is drawn), and never once the pairing is gone. */
    private fun writeSaved() {
        val json = unsaved ?: return
        unsaved = null
        if (json.optString("version").isEmpty()) return
        val now = System.currentTimeMillis()
        lastWrite = now
        val dir = host.filesDir
        SAVER.execute {
            try {
                val text = InboxCache.encode(now, json.toString())
                val tmp = java.io.File(dir, InboxCache.WORKERS_FILE + ".tmp")
                tmp.writeText(text)
                val file = java.io.File(dir, InboxCache.WORKERS_FILE)
                if (!host.prefs.paired || !tmp.renameTo(file)) tmp.delete()
                // A Forget or revoke that ran between the check and the rename has already cleared the folder: Forget
                // sets paired to false before it clears, so a second look catches it (security review).
                if (!host.prefs.paired) file.delete()
            } catch (e: Exception) {
            }
        }
    }

    /** "3:40 PM" today, else the date too, in the phone's zone. */
    private fun clockOf(at: Long): String {
        if (at <= 0) return ""
        val date = java.util.Date(at)
        val time = android.text.format.DateFormat.getTimeFormat(host).format(date)
        return if (android.text.format.DateUtils.isToday(at)) time
            else android.text.format.DateFormat.getMediumDateFormat(host).format(date) + ", " + time
    }

    /** Saved lists only: the Refreshing line replaces the summary, and every row is dimmed. */
    private fun dimIfSaved() {
        if (!fromCache) return
        note.text = if (savedProblem.isBlank()) InboxCache.refreshingLine(clockOf(savedAt))
            else WorkersLogic.problemLine(savedProblem, true, clockOf(savedAt))
        for (i in 0 until list.childCount) list.getChildAt(i).alpha = 0.55f
    }

    /** 1.5.6: which segment shows, hidden rows, and the time labels a one-minute tick refreshes in place. */
    private var segment = "running"
    private var showHidden = false
    // Hides and unhides sent from this device that the laptop's lists do not show yet. Each entry drops out once a
    // render sees the laptop agree, so a later hide or unhide on the other device shows here too.
    private val hidePending = HashSet<String>()
    private val showPending = HashSet<String>()
    private val clocks = mutableListOf<Pair<TextView, () -> String>>()
    private val tick = object : Runnable {
        override fun run() { clocks.forEach { (v, f) -> v.text = f() }; frame.postDelayed(this, 60_000) }
    }
    private val toggle = MaterialButtonToggleGroup(host).apply { isSingleSelection = true; isSelectionRequired = true }
    private val segRunning = seg("Running", "running")
    private val segFinished = seg("Finished", "finished")
    private val segQueue = seg("Queue", "queue")
    private val header = Ui.hbox(host).apply {
        val side = Ui.dp(host, 16)
        setPadding(side, Ui.dp(host, 8), side, Ui.dp(host, 4))
        visibility = View.GONE
    }

    init {
        val col = Ui.vbox(host)
        note.setPadding(Ui.dp(host, 20), Ui.dp(host, 8), Ui.dp(host, 20), Ui.dp(host, 4))
        note.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        // The first /api/workers answer took 15 to 25 s on the Tab (rt-001308af7ada): say so instead of a blank tab.
        note.text = LOADING
        col.addView(note)
        list.setPadding(Ui.dp(host, 16), Ui.dp(host, 4), Ui.dp(host, 16), Ui.dp(host, 96))   // room for the + button
        col.addView(list)
        swipe.addView(ScrollView(host).apply { addView(col) })
        swipe.setOnRefreshListener { poller.now() }
        swipe.setColorSchemeColors(pal.accent)
        for (b in listOf(segRunning, segFinished, segQueue)) {
            toggle.addView(b)
            b.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        toggle.check(segRunning.id)
        header.addView(toggle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val stack = Ui.vbox(host)
        stack.addView(header)
        stack.addView(swipe, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val listSide = FrameLayout(host)
        listSide.addView(stack)
        listSide.addView(ExtendedFloatingActionButton(host).apply {
            text = "New worker"
            setIconResource(R.drawable.ic_add)
            contentDescription = "Start a new worker"
            isAllCaps = false
            setOnClickListener { newWorker() }
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, Ui.dp(host, 16), Ui.dp(host, 16)) })
        if (tablet) {
            val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.column(listSide, 520), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f))   // list and detail share the width: 44 / 56
            row.addView(View(host).apply { setBackgroundColor(pal.line) }, LinearLayout.LayoutParams(Ui.dp(host, 1), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(Ui.column(detailPane, 820), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f))
            frame.addView(row)
            detailPane.addView(Ui.text(host, "Pick a worker to read its latest report.", 15f, pal.muted).apply {
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            frame.addView(Ui.column(listSide, 680))
        }
    }

    override fun shown() {
        if (BuildConfig.DEBUG) android.util.Log.i("SbWorkers", "shown")   // the timing runs' start mark (1.8.2)
        // Lists drawn for another pairing (Forget, then a new laptop) never show here, not even dimmed (security review).
        if (last != null && listsFor != host.prefs.base) dropLists()
        if (last == null && note.text.isNullOrBlank()) note.text = LOADING
        poller.start(); chat?.start()
        frame.removeCallbacks(tick); frame.postDelayed(tick, 60_000)
    }
    override fun hidden() { whenLive = null; poller.stop(); chat?.stop(); frame.removeCallbacks(tick); writeSaved() }
    /** 1.6.0: a network change or Refresh keeps an open worker's visit (and its dashed line). */
    override fun reconnect() { poller.stop(); poller.start(); chat?.restart() }
    /** 1.9.x: a tap on the open Workers tab, like a pull down: the lists, and an open worker's chat, ask again. */
    override fun refresh() {
        swipe.isRefreshing = true
        swipe.removeCallbacks(spinCap)
        swipe.postDelayed(spinCap, Tab.SPIN_CAP_MS)
        poller.stop(); poller.start(); chat?.refresh()
    }
    private val spinCap = Runnable { swipe.isRefreshing = false }
    override fun textSizeChanged() { last?.let { render(it) } }

    /** Back closes an open worker first (phone). */
    fun back(): Boolean {
        val d = phoneDetail ?: return false
        chat?.stop()
        chat = null
        frame.removeView(d)
        phoneDetail = null
        detailRef = null
        return true
    }

    private val scale get() = host.prefs.textPercent / 100f

    private fun seg(label: String, id: String): MaterialButton =
        MaterialButton(host, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.id = View.generateViewId()
            TodayLook.segment(this)
            text = label
            isAllCaps = false
            textSize = 14f
            minHeight = Ui.dp(host, 40)
            insetTop = 0
            insetBottom = 0
            maxLines = 1
            setPaddingRelative(Ui.dp(host, 6), 0, Ui.dp(host, 6), 0)
            androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 11, 14, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP)
            setOnClickListener { if (segment != id) { segment = id; showHidden = false; last?.let { render(it) } } }
        }

    private fun arr(json: JSONObject, key: String): List<JSONObject> {
        val a = json.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun laptopHidden(o: JSONObject) = o.optBoolean("dismissed") && o.optString("id") !in showPending
    private fun isHidden(o: JSONObject) = laptopHidden(o) || o.optString("id") in hidePending
    private fun shows(o: JSONObject) = WorkersLogic.shows(laptopHidden(o), o.optString("id") in hidePending, showHidden)

    private fun settlePending(json: JSONObject) {
        for (key in listOf("running", "finished", "queue")) for (o in arr(json, key)) {
            val id = o.optString("id")
            if (o.optBoolean("dismissed")) hidePending.remove(id) else showPending.remove(id)
        }
    }

    private fun render(json: JSONObject) {
        last = json
        swipe.isRefreshing = false
        list.removeAllViews()
        cards.clear()
        clocks.clear()
        if (!json.has("running")) { renderTabs(json); return }   // a laptop before protocol 11: the 1.5.5 list
        settlePending(json)
        header.visibility = View.VISIBLE
        val running = arr(json, "running")
        val finished = arr(json, "finished")
        val queue = arr(json, "queue")
        segRunning.text = "Running · ${running.count { !isHidden(it) }}"
        segFinished.text = "Finished"
        segQueue.text = "Queue · ${queue.count { !isHidden(it) }}"
        val now = java.time.Instant.now()
        when (segment) {
            "finished" -> {
                val shown = finished.filter { shows(it) }
                note.text = WorkersLogic.finishedNote(finished.size, finished.count { !isHidden(it) })
                for (f in shown) list.addView(swipeable(f, finishedCard(f, now)))
                hiddenFooter(finished)
            }
            "queue" -> {
                val shown = queue.filter { shows(it) }
                note.text = if (queue.isEmpty()) "Nothing waiting. New work starts right away." else
                    "${queue.size} waiting · ${json.optInt("cap", 0).takeIf { it > 0 }?.let { "$it workers at a time" } ?: "in order"}"
                for (q in shown) list.addView(swipeable(q, queueCard(q, now)))
                hiddenFooter(queue)
                // Batch 2 (rt-8d9e79bee53a, protocol 17): what PM OS will start later, under the queue, so the
                // segment row keeps its three buttons. An older laptop sends no `scheduled` and nothing shows.
                if (json.has("scheduled")) {
                    val scheduled = arr(json, "scheduled")
                    list.addView(section(ScheduleLogic.sectionNote(scheduled.size)).apply {
                        setPadding(Ui.dp(host, 6), Ui.dp(host, 18), 0, Ui.dp(host, 2))
                    })
                    for (s in scheduled) list.addView(wrap(scheduledCard(s, now)))
                }
            }
            else -> {
                val launches = json.optJSONArray("launches") ?: JSONArray()
                val waiting = running.count { it.optString("state") == "blocked" }
                note.text = when {
                    running.isEmpty() -> "Nothing running right now."
                    waiting > 0 -> "${running.size} running · $waiting waiting on you"
                    else -> "${running.size} running"
                }
                for (i in 0 until launches.length()) list.addView(launchRow(launches.getJSONObject(i)))
                for (r in running.filter { shows(it) }) list.addView(swipeable(r, runningCard(r, now)))
                hiddenFooter(running)
                val refs = running.map { it.optString("ref") }.filter { it.isNotBlank() }.toSet()
                val others = arr(json, "workers").filter { it.optString("ref") !in refs }
                if (others.isNotEmpty()) {
                    list.addView(section("Other tabs").apply { setPadding(Ui.dp(host, 6), Ui.dp(host, 18), 0, Ui.dp(host, 2)) })
                    for (w in others) list.addView(row(w))
                }
            }
        }
        dimIfSaved()
        highlight()
    }

    /** The 1.5.5 list: every wmux tab. */
    private fun renderTabs(json: JSONObject) {
        header.visibility = View.GONE
        val rows = json.optJSONArray("workers") ?: JSONArray()
        val launches = json.optJSONArray("launches") ?: JSONArray()
        val running = (0 until rows.length()).count { rows.getJSONObject(it).optString("state") == "working" }
        val waiting = (0 until rows.length()).count { rows.getJSONObject(it).optString("state") == "blocked" }
        note.text = "${rows.length()} tabs · $running running · $waiting waiting on you"
        for (i in 0 until launches.length()) list.addView(launchRow(launches.getJSONObject(i)))
        for (i in 0 until rows.length()) list.addView(row(rows.getJSONObject(i)))
        dimIfSaved()
        highlight()
    }

    // --- 1.5.6 cards (Inbox style: a muted who-line with the time on the right, the main line, then details) -------

    private fun clock(v: TextView, f: () -> String): TextView { v.text = f(); clocks.add(v to f); return v }

    private fun who(o: JSONObject) = "${o.optString("emoji")} ${o.optString("name")}".trim()

    private fun cardTop(o: JSONObject, right: TextView?): LinearLayout {
        val top = Ui.hbox(host)
        top.addView(Ui.text(host, who(o), 13f * scale, pal.muted, bold = true, maxLines = 1),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) top.addView(right)
        Ui.corner(top, Ui.iconButton(host, R.drawable.ic_more, "More for this card") { v -> overflow(v, o) })
        return top
    }

    private fun mainLine(text: String, lines: Int = 2) = Ui.text(host, text, 16f * scale, pal.ink, bold = true, maxLines = lines).apply {
        setPadding(0, Ui.dp(host, 4), 0, 0); setLineSpacing(0f, 1.15f)
    }

    private fun small(text: String, color: Int = pal.muted, size: Float = 13f, lines: Int = 2) =
        Ui.text(host, text, size * scale, color, maxLines = lines).apply { setPadding(0, Ui.dp(host, 4), 0, 0) }

    private fun idLine(o: JSONObject) = Ui.text(host, o.optString("id"), 11f * scale, pal.muted, maxLines = 1).apply {
        setPadding(0, Ui.dp(host, 6), 0, 0)
    }

    private fun runningCard(r: JSONObject, now: java.time.Instant): MaterialCardView {
        val c = Ui.card(host, pal)
        val body = Ui.vbox(host, 16, 12)
        val started = r.optString("started_at")
        body.addView(cardTop(r, clock(Ui.text(host, "", 12f * scale, pal.muted)) { WorkersLogic.elapsed(started, java.time.Instant.now()) }))
        val desc = r.optString("description").ifBlank { if (r.optBoolean("private")) "Details stay on the laptop." else "Working" }
        body.addView(mainLine(desc))
        val state = r.optString("state")
        val stateRow = Ui.hbox(host).apply { setPadding(0, Ui.dp(host, 6), 0, 0) }
        stateRow.addView(View(host).apply { background = pal.rounded(pal.stateColor(state), Ui.dpf(host, 5f)) },
            LinearLayout.LayoutParams(Ui.dp(host, 10), Ui.dp(host, 10)).apply { marginEnd = Ui.dp(host, 8) })
        val activity = r.optString("activity").takeIf { it.isNotBlank() && it != r.optString("state_label") }
        stateRow.addView(Ui.text(host, listOfNotNull(r.optString("state_label"), activity).joinToString(" · "), 14f * scale,
            pal.stateColor(state), maxLines = 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        body.addView(stateRow)
        val typical = r.optInt("typical_min")
        body.addView(clock(small("")) {
            val t = java.time.Instant.now()
            "Running ${WorkersLogic.elapsed(started, t)}. " + WorkersLogic.remaining(state, started, typical, t) + "."
        })
        body.addView(idLine(r))
        if (isHidden(r)) hiddenNote(body, r)
        c.addView(body)
        val ref = r.optString("ref")
        c.contentDescription = "${r.optString("name")}. $desc. ${r.optString("state_label")}"
        c.setOnClickListener { if (ref.isNotBlank()) openDetail(ref, who(r), r) else reportSheet(r) }
        androidx.core.view.ViewCompat.replaceAccessibilityAction(c,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
            if (ref.isNotBlank()) "Open this worker" else "Open details", null)
        if (ref.isNotBlank()) cards[ref] = c
        return c
    }

    private fun finishedCard(f: JSONObject, now: java.time.Instant): MaterialCardView {
        val c = Ui.card(host, pal)
        val body = Ui.vbox(host, 16, 12)
        val zone = java.time.ZoneId.systemDefault()
        body.addView(cardTop(f, Ui.text(host, WorkersLogic.finishedAt(f.optString("finished_at"), now, zone), 12f * scale, pal.muted)))
        val status = f.optString("status")
        val (bg, fg) = when (status) {
            "done" -> pal.running to pal.surface
            "failed" -> pal.error to pal.surface
            "blocked" -> pal.waiting to pal.surface
            else -> pal.cardHigh to pal.ink
        }
        val title = Ui.hbox(host).apply { setPadding(0, Ui.dp(host, 4), 0, 0) }
        title.addView(Ui.pill(host, f.optString("status_label").ifBlank { status }, bg, fg))
        title.addView(Ui.text(host, f.optString("description").ifBlank { if (f.optBoolean("private")) "Details stay on the laptop." else f.optString("name") },
            16f * scale, pal.ink, bold = true, maxLines = 2).apply { setPadding(Ui.dp(host, 8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        body.addView(title)
        f.optString("outcome").takeIf { it.isNotBlank() }?.let { body.addView(small(it, pal.ink, 14f, 4)) }
        val links = Ui.hbox(host).apply { setPadding(0, Ui.dp(host, 6), 0, 0) }
        links.addView(Ui.button(host, "Full report", "text", compact = true) { reportSheet(f) })
        f.optString("note").takeIf { it.isNotBlank() }?.let { note ->
            links.addView(Ui.button(host, "Review note", "text", R.drawable.ic_link, compact = true) { host.openLink(note) })
        }
        body.addView(links)
        if (isHidden(f)) hiddenNote(body, f)
        c.addView(body)
        c.contentDescription = "${f.optString("status_label")}: ${f.optString("name")}. ${f.optString("outcome")}"
        c.setOnClickListener { reportSheet(f) }
        androidx.core.view.ViewCompat.replaceAccessibilityAction(c,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, "Open the full report", null)
        return c
    }

    private fun queueCard(q: JSONObject, now: java.time.Instant): MaterialCardView {
        val c = Ui.card(host, pal)
        val body = Ui.vbox(host, 16, 12)
        val position = Ui.text(host, "#${q.optInt("position")}", 12f * scale, pal.muted, bold = true)
        body.addView(cardTop(q, position))
        if (q.optBoolean("urgent")) body.addView(Ui.pill(host, "Jumped the queue", pal.goldContainer, pal.onGoldContainer).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(host, 4) }
        })
        body.addView(mainLine(q.optString("description").ifBlank { if (q.optBoolean("private")) "Details stay on the laptop." else "Queued work" }))
        body.addView(small(q.optString("why"), pal.waiting, 14f, 3))
        val start = q.optString("start_at")
        body.addView(clock(small("")) { WorkersLogic.startLine(start, java.time.Instant.now(), java.time.ZoneId.systemDefault()) + "." })
        body.addView(idLine(q))
        if (isHidden(q)) hiddenNote(body, q)
        c.addView(body)
        c.contentDescription = "Number ${q.optInt("position")} in the queue: ${q.optString("name")}. ${q.optString("why")}"
        c.setOnClickListener { queueSheet(q) }
        return c
    }

    /** Batch 2 (rt-8d9e79bee53a): one entry PM OS will start later (worker_schedule.py on the laptop). */
    private fun scheduledCard(s: JSONObject, now: java.time.Instant): MaterialCardView {
        val c = Ui.card(host, pal)
        val body = Ui.vbox(host, 16, 12)
        body.addView(Ui.text(host, who(s), 13f * scale, pal.muted, bold = true, maxLines = 1))
        body.addView(mainLine(s.optString("title").ifBlank { "Scheduled work" }))
        val desc = s.optString("description")
        if (desc.isNotBlank() && desc != s.optString("title")) body.addView(small(desc, pal.muted, 14f, 2))
        val due = s.optString("due_at")
        val tick = s.optInt("tick_minutes", ScheduleLogic.TICK_MIN)
        val state = s.optString("state")
        body.addView(clock(small("", pal.ink, 14f, 1)) {
            ScheduleLogic.whenLine(state, due, tick, java.time.Instant.now(), java.time.ZoneId.systemDefault())
        })
        if (s.optBoolean("from_phone")) body.addView(Ui.pill(host, "Run later from Switchboard", pal.accentContainer, pal.onAccentContainer).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(host, 6) }
        })
        body.addView(idLine(s))
        c.addView(body)
        c.contentDescription = "Scheduled: ${s.optString("title")}. " +
            ScheduleLogic.whenLine(state, due, tick, now, java.time.ZoneId.systemDefault())
        c.setOnClickListener { scheduledSheet(s) }
        return c
    }

    private fun scheduledSheet(s: JSONObject) {
        if (!host.canShowDialog()) return
        val sheet = BottomSheetDialog(host)
        val body = Ui.vbox(host, 20, 16)
        body.addView(Ui.text(host, who(s), 18f, pal.ink, bold = true, maxLines = 2))
        body.addView(section("What it will do"))
        body.addView(Ui.text(host, s.optString("description").ifBlank { s.optString("title") }, 15f * scale, pal.ink))
        body.addView(section("When"))
        body.addView(Ui.text(host, ScheduleLogic.whenLine(s.optString("state"), s.optString("due_at"),
            s.optInt("tick_minutes", ScheduleLogic.TICK_MIN), java.time.Instant.now(), java.time.ZoneId.systemDefault()) + ".",
            15f * scale, pal.ink))
        s.optString("mode").takeIf { it.isNotBlank() }?.let {
            body.addView(section("Mode"))
            body.addView(Ui.text(host, it.replaceFirstChar { ch -> ch.uppercase() }, 15f * scale, pal.ink))
        }
        if (s.optBoolean("can_cancel")) {
            body.addView(Ui.button(host, "Cancel this start", "tonal", R.drawable.ic_close) {
                host.track(MaterialAlertDialogBuilder(host)
                    .setTitle("Cancel this scheduled start?")
                    .setMessage("It won't start. The brief is not kept on the phone.")
                    .setPositiveButton("Cancel it") { _, _ -> sheet.dismiss(); cancelScheduled(s.optString("id")) }
                    .setNegativeButton("Keep", null)
                    .show())
            }.apply { (layoutParams as? LinearLayout.LayoutParams)?.topMargin = Ui.dp(host, 16) })
        } else if (!s.optBoolean("from_phone")) {
            body.addView(Ui.text(host, "PM OS scheduled this one. Ask CoS to change it.", 13f, pal.muted).apply {
                setPadding(0, Ui.dp(host, 12), 0, 0)
            })
        }
        sheet.setContentView(ScrollView(host).apply { addView(body) })
        host.track(sheet).show()
    }

    private fun cancelScheduled(id: String) {
        Thread {
            val (code, json) = try {
                host.api.postJson("/api/workers/scheduled/cancel", JSONObject().put("id", id), 20)
            } catch (e: Exception) {
                0 to JSONObject().put("text", "Not cancelled: cannot reach the laptop.")
            }
            host.runOnUiThread {
                host.snack(frame, json.optString("text").ifBlank { if (code == 200) "Cancelled." else "Not cancelled (HTTP $code)." })
                poller.now()
            }
        }.start()
    }

    private fun hiddenNote(body: LinearLayout, o: JSONObject) {
        body.alpha = 0.6f
        body.addView(Ui.button(host, "Unhide", "text", compact = true) { unhide(o) })
    }

    /** A swipe either way hides the card (the owner, Dec 11 2026: "give me a swipe to dismiss option"). */
    private fun swipeable(o: JSONObject, c: MaterialCardView): View {
        if (isHidden(o)) return wrap(c)
        androidx.core.view.ViewCompat.addAccessibilityAction(c, "Hide this card") { _, _ -> hide(o); true }
        val row = SwipeRow(host, c,
            "Hide", R.drawable.ic_close, pal.cardHigh to pal.ink,
            "Hide", R.drawable.ic_close, pal.cardHigh to pal.ink,
            onLeft = { hide(o) }, onRight = { hide(o) })
        return FrameLayout(host).apply { setPadding(0, Ui.dp(host, 5), 0, Ui.dp(host, 5)); addView(row, SwipeRow.lp()) }
    }

    private fun overflow(anchor: View, o: JSONObject) {
        val p = android.widget.PopupMenu(host, anchor)
        if (isHidden(o)) p.menu.add(0, 2, 0, "Unhide") else p.menu.add(0, 1, 0, "Hide")
        if (segment == "finished" || o.optString("ref").isBlank()) p.menu.add(0, 3, 1, if (segment == "queue") "Details" else "Full report")
        p.setOnMenuItemClickListener { mi ->
            when (mi.itemId) { 1 -> hide(o); 2 -> unhide(o); else -> if (segment == "queue") queueSheet(o) else reportSheet(o) }
            true
        }
        host.track(p).show()
    }

    private fun hiddenFooter(items: List<JSONObject>) {
        val n = items.count { isHidden(it) }
        if (n == 0 && !showHidden) return
        val label = if (showHidden) "Hide the hidden cards again" else "$n hidden · Show them"
        list.addView(Ui.button(host, label, "text", compact = true) { showHidden = !showHidden; last?.let { render(it) } }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(host, 6) }
        })
    }

    private fun hide(o: JSONObject) {
        val id = o.optString("id")
        showPending.remove(id)
        hidePending.add(id)
        last?.let { render(it) }
        dismissCall(id, "dismiss") { ok, text ->
            if (!ok) { hidePending.remove(id); last?.let { render(it) }; host.snack(frame, text) }
            else host.snackAction(frame, if (segment == "running") "Hidden. The worker keeps running." else "Hidden.", "Undo", 6000) { unhide(o) }
        }
    }

    private fun unhide(o: JSONObject) {
        val id = o.optString("id")
        hidePending.remove(id)
        showPending.add(id)
        last?.let { render(it) }
        dismissCall(id, "undo") { ok, text -> if (!ok) { showPending.remove(id); last?.let { render(it) }; host.snack(frame, text) } }
    }

    private fun dismissCall(id: String, action: String, done: (Boolean, String) -> Unit) {
        Thread {
            val (code, json) = try {
                host.api.postJson("/api/workers/dismiss", JSONObject().put("id", id).put("action", action), 20)
            } catch (e: Exception) { 0 to JSONObject() }
            host.runOnUiThread {
                done(code in 200..299, json.optString("text").ifBlank {
                    if (code == 0) "Could not reach the laptop. Nothing changed." else "Could not change that card (HTTP $code)."
                })
                poller.now()
            }
        }.start()
    }

    /** A finished (or tab-less) worker: its full report, the review note and, while its tab lives, its chat. */
    fun jobSheet(o: JSONObject, over: View) = reportSheet(o, over)

    private fun reportSheet(o: JSONObject, over: View = view) {
        val id = o.optString("id")
        Thread {
            val got = try { host.api.getJson("/api/workers/report?id=" + java.net.URLEncoder.encode(id, "UTF-8")) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (!host.canShowDialog()) return@runOnUiThread
                if (got == null) { host.snack(over, "The report could not be read."); return@runOnUiThread }
                val body = Ui.vbox(host, 20, 16)
                body.addView(Ui.text(host, who(o), 18f, pal.ink, bold = true, maxLines = 2))
                val zone = java.time.ZoneId.systemDefault()
                val stamp = WorkersLogic.finishedAt(got.optString("finished_at"), java.time.Instant.now(), zone)
                val status = o.optString("status_label").ifBlank { o.optString("state_label") }
                body.addView(Ui.text(host, listOf(status, stamp).filter { it.isNotBlank() }.joinToString(" · "), 13f, pal.muted))
                got.optString("description").takeIf { it.isNotBlank() }?.let {
                    body.addView(section("What it was doing")); body.addView(Ui.text(host, it, 15f * scale, pal.ink))
                }
                body.addView(section("Report"))
                body.addView(block(got.optString("report").ifBlank { "No report yet." }, pal.report))
                val actions = Ui.hbox(host).apply { setPadding(0, Ui.dp(host, 12), 0, 0) }
                val sheet = BottomSheetDialog(host)
                got.optString("note").takeIf { it.isNotBlank() }?.let { note ->
                    actions.addView(Ui.button(host, "Open review note", "tonal", R.drawable.ic_link, compact = true) { sheet.dismiss(); host.openLink(note) })
                }
                val ref = o.optString("ref")
                if (ref.isNotBlank()) actions.addView(Ui.button(host, "Open chat", "text", R.drawable.ic_chat, compact = true) {
                    sheet.dismiss()
                    if (over !== view) host.select(MainActivity.TAB_WORKERS)
                    openDetail(ref, who(o), o)
                })
                body.addView(actions)
                sheet.setContentView(ScrollView(host).apply { addView(body) })
                host.track(sheet).show()
            }
        }.start()
    }

    private fun queueSheet(q: JSONObject) {
        if (!host.canShowDialog()) return
        val body = Ui.vbox(host, 20, 16)
        body.addView(Ui.text(host, who(q), 18f, pal.ink, bold = true, maxLines = 2))
        body.addView(Ui.text(host, "Number ${q.optInt("position")} in the queue", 13f, pal.muted))
        body.addView(section("What it will do"))
        body.addView(Ui.text(host, q.optString("description").ifBlank { "Details stay on the laptop." }, 15f * scale, pal.ink))
        body.addView(section("Why it waits"))
        body.addView(Ui.text(host, q.optString("why"), 15f * scale, pal.ink))
        body.addView(section("When"))
        val zone = java.time.ZoneId.systemDefault()
        val now = java.time.Instant.now()
        val queued = WorkersLogic.instant(q.optString("queued_at"))?.let { "Queued " + WorkersLogic.clock(it, now, zone) + ". " } ?: ""
        body.addView(Ui.text(host, queued + WorkersLogic.startLine(q.optString("start_at"), now, zone) + ".", 15f * scale, pal.ink))
        val sheet = BottomSheetDialog(host)
        sheet.setContentView(ScrollView(host).apply { addView(body) })
        host.track(sheet).show()
    }

    private fun launchRow(l: JSONObject): View {
        val state = l.optString("state")
        val c = Ui.card(host, pal).apply { setCardBackgroundColor(if (state == "failed") pal.cardHigh else pal.accentContainer); isClickable = false }
        val col = Ui.vbox(host, 16, 12)
        val name = "${l.optString("emoji")} ${l.optString("name")}".trim().ifBlank { "New worker" }
        val head = Ui.hbox(host)
        head.addView(Ui.text(host, name, 16f * scale, pal.onAccentContainer, bold = true, maxLines = 1),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(Ui.pill(host, when (state) { "starting" -> "Starting"; "started" -> "Queued"; else -> "Not started" },
            if (state == "failed") pal.error else pal.accent, if (state == "failed") pal.surface else pal.onAccent))
        col.addView(head)
        col.addView(Ui.text(host, l.optString("text"), 14f * scale, if (state == "failed") pal.error else pal.onAccentContainer, maxLines = 4).apply {
            setPadding(0, Ui.dp(host, 4), 0, 0)
        })
        c.addView(col)
        c.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        return wrap(c)
    }

    private fun row(w: JSONObject): View {
        val ref = w.optString("ref")
        val title = "${w.optString("emoji")} ${w.optString("name")}".trim()
        val c = Ui.card(host, pal)
        val col = Ui.vbox(host, 16, 12)
        val head = Ui.hbox(host)
        head.addView(Ui.text(host, title + if (w.optBoolean("is_cos") && !title.endsWith("CoS")) "  · CoS" else "", 16f * scale, pal.ink, bold = true, maxLines = 1),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val age = w.optString("age")
        if (age.isNotBlank()) head.addView(Ui.text(host, age, 13f * scale, pal.muted))
        col.addView(head)
        val state = w.optString("state")
        val stateRow = Ui.hbox(host).apply { setPadding(0, Ui.dp(host, 6), 0, 0) }
        stateRow.addView(View(host).apply { background = pal.rounded(pal.stateColor(state), Ui.dpf(host, 5f)) },
            LinearLayout.LayoutParams(Ui.dp(host, 10), Ui.dp(host, 10)).apply { marginEnd = Ui.dp(host, 8) })
        val activity = w.optString("activity").takeIf { it.isNotBlank() && it != w.optString("state_label") }
        stateRow.addView(Ui.text(host, listOfNotNull(w.optString("state_label"), activity).joinToString(" · "), 14f * scale,
            pal.stateColor(state), maxLines = 2), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(stateRow)
        val reason = w.optString("blocked_reason")
        if (reason.isNotBlank()) col.addView(Ui.text(host, reason, 14f * scale, pal.waiting, maxLines = 3).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
        val summary = w.optString("summary")
        if (summary.isNotBlank()) col.addView(Ui.text(host, summary, 14f * scale, pal.muted, maxLines = 2).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
        c.addView(col)
        c.contentDescription = "${w.optString("name")}. ${w.optString("state_label")}. ${activity ?: ""}"
        c.setOnClickListener { openDetail(ref, title, w) }
        androidx.core.view.ViewCompat.replaceAccessibilityAction(c,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, "Open latest report", null)
        cards[ref] = c
        return wrap(c)
    }

    private fun wrap(v: View) = FrameLayout(host).apply { setPadding(0, Ui.dp(host, 5), 0, Ui.dp(host, 5)); addView(v) }

    private fun highlight() {
        cards.forEach { (k, v) -> v.strokeWidth = if (k == detailRef) Ui.dp(host, 2) else 0; v.strokeColor = pal.accent }
    }

    // --- detail --------------------------------------------------------------------------------------------------

    /** The open worker's chat (1.4): its session transcript, live, with a composer that steers it. */
    private var chat: ChatView? = null

    private class Steer(val text: String, val at: String, val images: List<Attachments.Item>, var state: String)
    private val steers = mutableListOf<Steer>()

    /** A worker opens as the same chat view as CoS (the owner, Dec 10 2026: "Then on the workers tab, when you click
     *  into a worker, it should show the same thing"): its turns from the session transcript, live, older turns on
     *  scroll up, and a composer that steers its task when the laptop allows it. */
    private fun openDetail(ref: String, title: String, row: JSONObject) {
        // 1.8.2: a saved card's tab may be gone or reused by now, so its chat waits for the live lists (security review).
        // His tap is kept: the chat opens by itself when they are here, if that tab still belongs to that worker.
        if (fromCache) {
            host.snack(frame, "Opening it as soon as the laptop answers.")
            whenLive = { if (stillThere(ref, row)) openDetail(ref, title, row) else host.snack(frame, "That worker's tab closed or changed.") }
            return
        }
        detailRef = ref
        detailTask = ""
        chat?.stop()
        steers.clear()
        val enc = java.net.URLEncoder.encode(ref, "UTF-8")
        val top = Ui.hbox(host).apply { setPadding(Ui.dp(host, if (tablet) 16 else 4), Ui.dp(host, 4), Ui.dp(host, 12), 0) }
        if (!tablet) top.addView(Ui.iconButton(host, R.drawable.ic_back, "Back to workers") { back() })
        val titleView = Ui.text(host, title, 18f, pal.ink, bold = true, maxLines = 1)
        top.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(Ui.button(host, "Latest report", "text", compact = true) { latestReport(ref, title) })
        val c = ChatView(host, title.ifBlank { "Worker" }, "/api/session?ref=$enc&n=50&activity=1&folds=1",
            { "/api/session/older?ref=$enc&before=${java.net.URLEncoder.encode(it, "UTF-8")}&n=50&folds=1" }, null,
            "Message this worker", "worker:$ref", top, "This worker's tab has closed.", readKey = "w:$ref") { cv, text, images -> steer(cv, ref, text, images) }
        c.onFeed = { json ->
            json.optString("title").takeIf { it.isNotBlank() }?.let { titleView.text = it; c.name = it }
            if (detailRef == ref) detailTask = json.optString("task_id")
            c.composer.setVisible(json.optBoolean("can_send", false))
        }
        c.tailViews = { steers.map { c.bubble("user", it.text, it.at, it.state, local = it.images, sending = it.state == "Sending…") } }
        c.composer.setVisible(false)
        chat = c
        if (tablet) {
            highlight()
            detailPane.removeAllViews()
            detailPane.addView(c.view)
        } else {
            phoneDetail?.let { frame.removeView(it) }
            frame.addView(FrameLayout(host).apply { setBackgroundColor(pal.bg); isClickable = true; addView(c.view) })
            phoneDetail = frame.getChildAt(frame.childCount - 1)
        }
        c.start()
    }

    private fun steer(c: ChatView, ref: String, text: String, images: List<Attachments.Item>) {
        val clientId = java.util.UUID.randomUUID().toString()
        val task = if (detailRef == ref) detailTask else ""
        // 1.8.4 (rt-24fa529a1991): held on the phone while the laptop is out of reach, sent in order once it is back.
        val hold = {
            val body = JSONObject().put("ref", ref).put("text", text).put("client_id", clientId)
            if (task.isNotBlank()) body.put("task_id", task)
            val why = host.outbox.hold("session", "/api/session/send", body, "Message to ${c.name}", "text", images.map { it.jpeg })
            if (why == null) host.snack(view, HELD) else { c.composer.restore(text, images); host.snack(view, why) }
        }
        if (host.outbox.holdFirst()) { hold(); host.outbox.kick(); return }
        val m = Steer(text, c.time(java.time.Instant.now().toString()), images, "Sending…")
        steers.add(m)
        c.refreshTail()
        c.toEnd()
        Thread {
            var offline = false
            val (ok, why) = try {
                val ids = c.composer.attach.upload(images)
                val body = JSONObject().put("ref", ref).put("text", text).put("client_id", clientId)
                if (task.isNotBlank()) body.put("task_id", task)      // the laptop refuses it when the tab went to another worker
                if (ids.isNotEmpty()) body.put("images", org.json.JSONArray(ids))
                val (code, json) = host.api.postJson("/api/session/send", body, 20)
                if (code in 200..299) true to "" else false to json.optString("text").ifBlank { "Not sent (HTTP $code)." }
            } catch (e: Api.Unpaired) {
                false to "Not paired. Open Settings and pick Pair again."
            } catch (e: Api.Failed) {
                false to (e.message ?: "The image did not upload.")
            } catch (e: java.io.IOException) {
                offline = true
                false to ""
            } catch (e: Exception) {
                false to "Not sent: cannot reach the laptop. Is Tailscale on?"
            }
            host.runOnUiThread {
                if (ok) {
                    m.state = "Delivered"
                } else if (offline) {
                    steers.remove(m)
                    hold()
                } else {
                    steers.remove(m)
                    c.composer.restore(text, images)
                    host.snack(view, why)
                }
                c.refreshTail()
                c.now()
            }
        }.start()
    }

    /** The worker's latest report card (the 1.3 detail), on request. */
    private fun latestReport(ref: String, title: String) {
        Thread {
            val result = try { host.api.getJson("/api/worker?ref=" + java.net.URLEncoder.encode(ref, "UTF-8")) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (!host.canShowDialog()) return@runOnUiThread   // stopped, locked or gone: no sheet (rt-001308af7ada)
                val report = result?.optString("report").orEmpty()
                if (report.isBlank()) { host.snack(view, if (result == null) "The report could not be read." else "No report yet."); return@runOnUiThread }
                val body = Ui.vbox(host, 20, 16)
                body.addView(Ui.text(host, title, 18f, pal.ink, bold = true, maxLines = 2))
                body.addView(section("Latest report"))
                body.addView(block(report, pal.report))
                val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(host)
                sheet.setContentView(ScrollView(host).apply { addView(body) })
                host.track(sheet).show()
            }
        }.start()
    }

    private fun section(text: String) = Ui.text(host, text, 16f * scale, pal.ink, bold = true).apply {
        setPadding(0, Ui.dp(host, 18), 0, Ui.dp(host, 4))
        isAccessibilityHeading = true
    }

    private fun block(text: String, bg: Int) = MdView.of(host, pal, text, { host.openLink(it) }) { words ->
        TextView(host).apply {
            this.text = Render.markdown(words, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
            textSize = 15f * scale
            setTextColor(pal.ink)
            setLineSpacing(0f, 1.2f)
            setTextIsSelectable(true)
            movementMethod = LinkMovementMethod.getInstance()
        }
    }.apply {
        setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
        background = pal.rounded(bg, Ui.dpf(host, 14f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(host, 6) }
    }

    // --- new worker ----------------------------------------------------------------------------------------------

    /** 1.9.x (rt-2b6ac204e34d): the New worker sheet, opened from a share or the launcher shortcut. Shared text goes
     *  after any brief already drafted, shared images into its strip. Nothing starts until Start. */
    fun newWorkerWith(text: String, images: List<android.net.Uri>) {
        if (text.isNotBlank()) draft = if (draft.isBlank()) text else draft.trimEnd() + "\n\n" + text
        if (images.isNotEmpty()) draftImages.addAll(images)
        newWorker()
    }

    private fun newWorker() {
        val d = BottomSheetDialog(host)
        var started = false
        val box = Ui.vbox(host, 24, 20)
        box.addView(Ui.text(host, "New worker", 22f, pal.ink, bold = true))
        box.addView(Ui.text(host, "Starts through the router, the same way CoS starts one. Its report comes back to CoS.",
            14f, pal.muted).apply { setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 16)) })
        val briefLayout = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = "What should it do?"
            isCounterEnabled = true
            counterMaxLength = 4000
        }
        val brief = TextInputEditText(briefLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            minLines = 4
            maxLines = 10
            gravity = Gravity.TOP or Gravity.START
        }
        brief.setText(draft)
        briefLayout.addView(brief)
        box.addView(briefLayout)
        val pickLayout = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = "Workstream"
            setPadding(0, Ui.dp(host, 12), 0, 0)
        }
        val pick = MaterialAutoCompleteTextView(pickLayout.context).apply { inputType = InputType.TYPE_NULL; setText("Auto (the router picks)", false) }
        pickLayout.addView(pick)
        box.addView(pickLayout)
        // 1.9.x (rt-9f6ebaaf85f8, laptop protocol 16): the named mode this worker runs on. The first row is what it
        // runs on when nothing is picked (the workstream's default, else the PM OS default). Hidden on an older laptop.
        val modeLayout = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle).apply {
            hint = "Mode"
            setPadding(0, Ui.dp(host, 12), 0, 0)
            visibility = View.GONE
        }
        val modePick = MaterialAutoCompleteTextView(modeLayout.context).apply { inputType = InputType.TYPE_NULL }
        modeLayout.addView(modePick)
        box.addView(modeLayout)
        val saveDefault = com.google.android.material.checkbox.MaterialCheckBox(host).apply {
            text = "Save as this workstream's default"
            visibility = View.GONE
            setTextColor(pal.ink)
        }
        box.addView(saveDefault)
        // Batch 2 (rt-8d9e79bee53a, laptop protocol 17): Plan first and Run later. Shown only when the laptop's
        // Workers lists carry `scheduled`: an older laptop would ignore both and start the worker at once.
        val batch2 = last?.has("scheduled") == true
        var startButton: MaterialButton? = null
        val planFirst = MaterialSwitch(host).apply {
            text = "Plan first"
            textSize = 16f
            setTextColor(pal.ink)
            minHeight = Ui.touch(host)
            visibility = if (batch2) View.VISIBLE else View.GONE
        }
        box.addView(planFirst)
        val planNote = Ui.text(host, "It's asked to send its plan to your Inbox and wait for your Go before it changes anything.",
            13f, pal.muted).apply { visibility = View.GONE }
        box.addView(planNote)
        planFirst.setOnCheckedChangeListener { _, on -> planNote.visibility = if (on) View.VISIBLE else View.GONE }
        val runLater = MaterialSwitch(host).apply {
            text = "Run later"
            textSize = 16f
            setTextColor(pal.ink)
            minHeight = Ui.touch(host)
            visibility = if (batch2) View.VISIBLE else View.GONE
        }
        box.addView(runLater)
        var runAt = ScheduleLogic.suggested(java.time.ZonedDateTime.now())
        val whenError = Ui.text(host, "", 13f, pal.error).apply { visibility = View.GONE }
        lateinit var whenButton: MaterialButton
        fun showWhen() {
            whenButton.text = ScheduleLogic.label(runAt, java.time.Instant.now())
            val why = ScheduleLogic.refusal(runAt, java.time.ZonedDateTime.now())
            whenError.text = why ?: ""
            whenError.visibility = if (why != null && runLater.isChecked) View.VISIBLE else View.GONE
        }
        whenButton = Ui.button(host, "", "tonal", R.drawable.ic_schedule, compact = true) {
            val now = java.time.ZonedDateTime.now()
            val date = android.app.DatePickerDialog(host, { _, y, m, d ->
                host.track(android.app.TimePickerDialog(host, { _, h, min ->
                    runAt = java.time.ZonedDateTime.of(y, m + 1, d, h, min, 0, 0, java.time.ZoneId.systemDefault())
                    showWhen()
                }, runAt.hour, runAt.minute, android.text.format.DateFormat.is24HourFormat(host)).apply {
                    setTitle("Start at")
                }).show()
            }, runAt.year, runAt.monthValue - 1, runAt.dayOfMonth)
            date.datePicker.minDate = now.toInstant().toEpochMilli() - 60_000
            date.datePicker.maxDate = now.plusDays(ScheduleLogic.LATEST_DAYS).toInstant().toEpochMilli()
            host.track(date).show()
        }.apply { visibility = View.GONE }
        box.addView(whenButton)
        box.addView(whenError)
        box.addView(Ui.text(host, "It starts within ${ScheduleLogic.TICK_MIN} minutes of the time you pick, " +
            "through the router like any other start.", 13f, pal.muted).also { hint ->
            hint.visibility = View.GONE
            runLater.setOnCheckedChangeListener { _, on ->
                whenButton.visibility = if (on) View.VISIBLE else View.GONE
                hint.visibility = whenButton.visibility
                startButton?.text = if (on) "Schedule" else "Start"
                showWhen()
            }
        })
        showWhen()
        // Images go with the brief (rt-b7265fdc4a3d): the worker gets one line per image naming its path on the laptop.
        val holder = android.widget.FrameLayout(host)
        draftStrip = { holder.removeAllViews(); holder.addView(draftImages.strip()) }
        draftStrip?.invoke()
        box.addView(holder)
        val slugs = mutableListOf("")
        val labels = mutableListOf("Auto (the router picks)")
        val wsModes = mutableListOf("")
        pick.setAdapter(ArrayAdapter(host, android.R.layout.simple_list_item_1, labels))
        var chosen = 0
        var modes: List<ModesLogic.Mode> = emptyList()
        var defaultMode = "smart"
        var modeChosen = 0   // 0: inherit; n: ModesLogic.pickable(modes)[n - 1]
        fun pickedMode(): ModesLogic.Mode? = if (modeChosen == 0) null else ModesLogic.pickable(modes).getOrNull(modeChosen - 1)
        fun refreshMode() {
            if (modes.isEmpty()) return
            val rows = listOf(ModesLogic.inherit(modes, wsModes.getOrElse(chosen) { "" }, defaultMode, chosen == 0)) +
                ModesLogic.pickable(modes).map { "${it.label}: ${ModesLogic.runs(it)}" }
            modePick.setAdapter(ArrayAdapter(host, android.R.layout.simple_list_item_1, rows))
            modePick.setText(rows.getOrElse(modeChosen) { rows[0] }, false)
            modeLayout.visibility = View.VISIBLE
            val canSave = ModesLogic.canSaveDefault(slugs.getOrElse(chosen) { "" }, pickedMode()?.name ?: "", wsModes.getOrElse(chosen) { "" })
            saveDefault.visibility = if (canSave) View.VISIBLE else View.GONE
            if (!canSave) saveDefault.isChecked = false
        }
        pick.setOnItemClickListener { _, _, pos, _ -> chosen = pos; refreshMode() }
        modePick.setOnItemClickListener { _, _, pos, _ -> modeChosen = pos; refreshMode() }
        Thread {
            val got = try { host.api.getJson("/api/workstreams", 20) } catch (e: Exception) { null }
            val gotModes = try { host.api.getJson("/api/modes", 20) } catch (e: Exception) { null }
            host.runOnUiThread {
                val arr = got?.optJSONArray("workstreams")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val w = arr.getJSONObject(i)
                        slugs.add(w.optString("slug"))
                        labels.add("${w.optString("emoji")} ${w.optString("name")}".trim())
                        wsModes.add(w.optString("mode"))
                    }
                    pick.setAdapter(ArrayAdapter(host, android.R.layout.simple_list_item_1, labels))
                }
                modes = ModesUi.parse(gotModes)
                defaultMode = gotModes?.optString("default")?.ifBlank { null } ?: defaultMode
                refreshMode()
            }
        }.start()
        val actions = Ui.hbox(host).apply { gravity = Gravity.END; setPadding(0, Ui.dp(host, 16), 0, 0) }
        actions.addView(draftImages.button().apply { iconTint = Ui.tint(pal.muted) })
        actions.addView(host.dictation.micButton(brief))   // 1.5.5: dictate the brief (rt-001308af7ada)
        actions.addView(android.widget.Space(host), LinearLayout.LayoutParams(0, 1, 1f))
        actions.addView(Ui.button(host, "Cancel", "text", compact = true) { d.dismiss() })
        actions.addView(Ui.button(host, "Start", "filled", R.drawable.ic_add, compact = true) {
            if (host.dictation.holdSend(brief)) return@button
            val text = brief.text?.toString()?.trim() ?: ""
            if (text.isEmpty()) { briefLayout.error = "Write what the worker should do."; return@button }
            if (text.length > 4000) { briefLayout.error = "Keep it under 4,000 characters."; return@button }
            val later = if (batch2 && runLater.isChecked) runAt else null
            if (later != null) {
                val why = ScheduleLogic.refusal(later, java.time.ZonedDateTime.now())
                if (why != null) { showWhen(); return@button }
            }
            val plan = batch2 && planFirst.isChecked
            val slug = slugs.getOrElse(chosen) { "" }
            val where = if (slug.isEmpty()) "the workstream the router picks" else labels[chosen]
            val n = draftImages.items.size
            val pics = if (n == 0) "" else "\n\n+ $n image${if (n > 1) "s" else ""}"
            val mode = pickedMode()
            // A scheduled start never saves the workstream default: nothing has started yet (the laptop agrees).
            val save = later == null && mode != null && saveDefault.isChecked && saveDefault.visibility == View.VISIBLE
            val onMode = ModesLogic.confirmLine(mode, save).let { if (it.isEmpty()) "" else "\n$it" }
            val extra = ScheduleLogic.confirmLines(later, plan, java.time.Instant.now()).let { if (it.isEmpty()) "" else "\n$it" }
            val verb = if (later != null) "Schedule" else "Start"
            host.track(MaterialAlertDialogBuilder(host)
                .setTitle("$verb this worker?")
                .setMessage("In $where:$onMode$extra\n\n${text.take(600)}${if (text.length > 600) "…" else ""}$pics")
                .setPositiveButton(verb) { _, _ ->
                    started = true; d.dismiss()
                    launch(text, slug, where, mode?.name ?: "", save, plan, later?.let { ScheduleLogic.iso(it) } ?: "")
                }
                .setNegativeButton("Edit", null)
                .show())
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = Ui.dp(host, 8); startButton = this })
        box.addView(actions)
        d.setContentView(ScrollView(host).apply { addView(box); setPadding(0, 0, 0, Ui.dp(host, 40)); clipToPadding = false })
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        host.track(d) { if (!started) draft = brief.text?.toString() ?: "" }   // a dismissed sheet keeps what was typed
        d.show()
        brief.requestFocus()
    }

    private fun launch(brief: String, slug: String, where: String, mode: String = "", saveDefault: Boolean = false,
                       planFirst: Boolean = false, runAt: String = "") {
        frame.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        val images = draftImages.items.toList()
        // 1.8.4 (rt-24fa529a1991): a client id, so a start the laptop took just as the link dropped never starts twice,
        // and a start held on the phone while the laptop is out of reach.
        val clientId = java.util.UUID.randomUUID().toString().replace("-", "")
        val hold = {
            val body = withBatch2(withMode(JSONObject().put("brief", brief).put("workstream", slug).put("client_id", clientId), mode, saveDefault), planFirst, runAt)
            val why = host.outbox.hold("launch", "/api/workers/new", body, "New worker in $where", "brief", images.map { it.jpeg })
            if (why == null) { draftImages.clear(); draft = ""; host.snack(frame, HELD) }
            else { draft = brief; host.snack(frame, why) }
        }
        if (host.outbox.holdFirst()) { hold(); host.outbox.kick(); return }
        Thread {
            var offline = false
            val (code, json) = try {
                val ids = draftImages.upload(images)   // each image once, even when the start is retried
                val body = withBatch2(withMode(JSONObject().put("brief", brief).put("workstream", slug).put("client_id", clientId), mode, saveDefault), planFirst, runAt)
                if (ids.isNotEmpty()) body.put("images", org.json.JSONArray(ids))
                host.api.postJson("/api/workers/new", body, 20)
            } catch (e: Api.Failed) {
                0 to JSONObject().put("text", e.message ?: "The image did not upload.")
            } catch (e: java.io.IOException) {
                offline = true
                0 to JSONObject()
            } catch (e: Exception) {
                0 to JSONObject().put("text", "Not started: cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                if (offline) { hold(); poller.now(); return@runOnUiThread }
                if (code == 202) draftImages.clear()
                draft = if (code == 202) "" else brief
                if (code == 202 && json.optString("state") == "scheduled") host.snack(frame, json.optString("text").ifBlank { "Scheduled." })
                if (code != 202) {
                    val why = json.optString("text").ifBlank {
                        if (code == 404) "The laptop is still on the older server. Try again once it updates." else "Not started (HTTP $code)."
                    }
                    host.snack(frame, why)
                }
                poller.now()
            }
        }.start()
    }

    /** 1.9.x (rt-9f6ebaaf85f8): a picked mode rides with the start; nothing is sent when it is inherited, so an
     *  older laptop sees the request it always saw. */
    private fun withMode(body: JSONObject, mode: String, saveDefault: Boolean): JSONObject {
        if (mode.isNotBlank()) {
            body.put("mode", mode)
            if (saveDefault) body.put("save_default", true)
        }
        return body
    }

    /** Batch 2 (rt-8d9e79bee53a, protocol 17): Plan first and Run later ride with the start only when on, so a plain
     *  start is the request an older laptop always saw. */
    private fun withBatch2(body: JSONObject, planFirst: Boolean, runAt: String): JSONObject {
        if (planFirst) body.put("plan_first", true)
        if (runAt.isNotBlank()) body.put("run_at", runAt)
        return body
    }

    /** Logs on the first draw pass after a change, the paint the timing runs read over adb (1.8.2, rt-8bb0f835075c).
     *  Only states and counts, never card text. */
    private fun markPaint(what: String) {
        val vto = list.viewTreeObserver
        val once = object : android.view.ViewTreeObserver.OnDrawListener {
            var done = false
            override fun onDraw() {
                if (done) return
                done = true
                android.util.Log.i("SbWorkers", "drawn $what")
                list.post { if (list.viewTreeObserver.isAlive) list.viewTreeObserver.removeOnDrawListener(this) }
            }
        }
        if (vto.isAlive) vto.addOnDrawListener(once)
        list.invalidate()
    }

    // Last in the class on purpose: Kotlin runs initializers in order, and render() needs every field above (the same
    // lesson as InboxTab in 1.8.2).
    init {
        // 1.8.2 (rt-8bb0f835075c): the last lists drawn here show at once, dimmed, until /api/workers answers. They
        // draw on the next frame, after shown() has sent the live request, and a live answer that already landed wins.
        frame.post {
            if (last == null) readSaved()?.let { saved ->
                fromCache = true
                listsFor = host.prefs.base
                savedAt = saved.first
                render(saved.second)
                if (BuildConfig.DEBUG) markPaint("saved=true")
            }
        }
    }

    private companion object {
        const val LOADING = "Loading workers…"
        /** One thread for every save of the Workers lists (1.8.2). */
        val SAVER: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor()
    }
}
