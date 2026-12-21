package app.pmosinbox

import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Nudges tab, Backlog only (Switchboard 1.9.0, nudges task 9, rt-24f8c2241fca). Abhi picked design B, a native
 * Nudges tab (Wed Dec 16 2026 ~2:15 PM SGT: "Lean b"), and on Sat Dec 19 ~6:55 PM MYT asked "Why will the review tab
 * take so long?", so 1.9.0 ships what he needs to review the backlog shadow run and say yes to labels and archive:
 *
 *  - **Needs your OK** on top: "Turn on labels and archive", with a confirm sheet that shows the laptop's body and line
 *    word for word. His yes goes only while the laptop answers, for the exact run on screen, and is never held on the
 *    phone. It turns nothing on: CoS sets the labels stage.
 *  - **The backlog run** in six buckets (Shown to you, Label and archive, Label only, File the receipt, Later stage,
 *    Left alone), each with its help line and kinds. A bucket or kind opens its emails, newest first, 40 at a time:
 *    sender and subject, Gmail's snippet, when it came and why the run put it there. Emails the laptop has not read
 *    from Gmail yet show as pending and fill in on their own.
 *  - **Wrong** on every email opens one correction sheet: what should happen instead, for this email or every email
 *    from the sender, and a note. A mark changes nothing in Gmail. Marks wait in the 1.8.4 offline queue while the
 *    laptop can't be reached.
 *  - Loading, offline, error and empty states, and spoken labels for TalkBack.
 *
 * 1.9.1 (rt-56f1e0e8b09b; Abhi, Sun Dec 20 2026 ~8:55 AM MYT: "I don't see Whatsapp or messages. Open in Gmail links are
 * opening this. There is no option to provide different guidance on what to do with the nudges if I didn't like the
 * option you provided. I can't read enough of the emails in the little summary you have."):
 *
 *  - **Sources** under the heading: Gmail, WhatsApp and Messages, each read or not, and why not, with a button to the
 *    Phone feed screen that turns one on. **WhatsApp and Messages** nudges list above the buckets.
 *  - **A card per nudge** (tap an email or chat): the shared BriefCard shape (summary, What happened, Next step,
 *    Options with what each does, Details folded), the whole email under Details, read on the laptop when he opens
 *    it, and **Answer in your own words** (typed or dictated) at the bottom, sent to a Nudges worker.
 *  - **Open in Gmail** tries the Gmail app first (rt-c287ac448c12) and the phone's browser when the app can't take
 *    it. A card also has Open in browser, which opens the conversation on the phone's Gmail site.
 *
 * Rules and wording are in NudgesLogic; the laptop's feed is nudge_tab.py.
 */
class NudgesTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val tablet = Ui.twoPane(host)
    private val frame = FrameLayout(host)
    private val swipe = SwipeRefreshLayout(host)
    private val list = Ui.vbox(host, 12, 4)
    private val note = Ui.text(host, "", 13f, pal.muted)
    private val detailPane = FrameLayout(host)
    override val view: View get() = frame

    /** The last overview from the laptop (never saved to disk), when it came, and the pairing it came from. */
    private var last: JSONObject? = null
    private var lastAt = 0L
    private var lastFor: String? = null
    /** The poller's problem line, blank while the laptop answers. */
    private var problem = ""
    private var wants: List<NudgesLogic.Choice> = DEFAULT_WANTS
    private var scopes: List<NudgesLogic.Choice> = DEFAULT_SCOPES
    /** A yes on its way to the laptop: the button waits. */
    private var approving = false
    /** The open bucket page, on top of the list on a phone and in the right pane on a tablet. */
    private var page: Page? = null
    /** Nudge marks the queue has sent, so a send reloads the page once. */
    private var sentMarks = 0
    /** 1.9.1: the sources line, the chat nudges, the open card, its Details folds and its own-words boxes. */
    private var sources: List<NudgesLogic.Source> = emptyList()
    private var chats: List<NudgesLogic.Item> = emptyList()
    /** 1.9.x: the 30-day text test set's texts that would need his eyes (rt-28475dbb799d). */
    private var texts: List<NudgesLogic.Item> = emptyList()
    private var detail: Detail? = null
    private val folds = HashSet<String>()
    private val composers = HashMap<String, Composer>()

    private val poller = Poller(host, "nudges-poll", NudgesLogic.OVERVIEW, { live(it) }, { p ->
        swipe.isRefreshing = false
        problem = p
        drawNote()
        last?.let { drawAsk(it) }   // the button turns off while the laptop can't be reached
    })

    private val scale get() = host.prefs.textPercent / 100f

    init {
        val col = Ui.vbox(host)
        note.setPadding(Ui.dp(host, 18), Ui.dp(host, 8), Ui.dp(host, 18), Ui.dp(host, 2))
        note.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        note.text = LOADING
        col.addView(note)
        list.setPadding(Ui.dp(host, 12), Ui.dp(host, 4), Ui.dp(host, 12), Ui.dp(host, 32))
        col.addView(list)
        swipe.addView(ScrollView(host).apply { addView(col) })
        swipe.setOnRefreshListener { poller.now(); page?.load(reset = true) }
        swipe.setColorSchemeColors(pal.accent)
        if (tablet) {
            val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.column(swipe, 520), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f))
            row.addView(View(host).apply { setBackgroundColor(pal.line) }, LinearLayout.LayoutParams(Ui.dp(host, 1), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(Ui.column(detailPane, 820), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f))
            frame.addView(row)
            paneHint()
        } else {
            frame.addView(Ui.column(swipe, 680))
        }
        host.onOutbox { outboxChanged() }
    }

    override fun shown() {
        // An overview drawn for another pairing (Forget, then a new laptop) never shows here.
        if (last != null && lastFor != host.prefs.base) dropAll()
        if (last == null) note.text = LOADING
        poller.start()
        page?.load(reset = true)
        detail?.draw()   // a whole-email read cut off by hidden() starts again if Details is open
    }

    override fun hidden() { poller.stop(); page?.stop(); detail?.stop() }
    override fun reconnect() { poller.stop(); poller.start(); page?.load(reset = true) }
    override fun textSizeChanged() { last?.let { draw(it) }; page?.draw(); detail?.draw() }

    /** Back closes the open bucket page on a phone. */
    fun back(): Boolean {
        detail?.let { closeDetail(it); return true }
        if (tablet) return false
        val p = page ?: return false
        closePage(p)
        return true
    }

    private fun dropAll() {
        detail?.let { closeDetail(it) }
        page?.let { closePage(it) }
        last = null
        lastFor = null
        lastAt = 0L
        problem = ""
        list.removeAllViews()
    }

    // --- the overview ------------------------------------------------------------------------------------------------

    private fun live(json: JSONObject) {
        swipe.isRefreshing = false
        problem = ""
        last = json
        lastAt = System.currentTimeMillis()
        lastFor = host.prefs.base
        wants = choices(json.optJSONArray("wants"), "want").ifEmpty { DEFAULT_WANTS }
        scopes = choices(json.optJSONArray("scopes"), "scope").ifEmpty { DEFAULT_SCOPES }
        sources = parseSources(json.optJSONArray("sources"))
        chats = parseItems(json.optJSONObject("chats")?.optJSONArray("items"), chat = true)
        texts = parseItems(json.optJSONObject("texts")?.optJSONArray("items"))
        draw(json)
        detail?.let { d -> if (d.item.chat) chats.firstOrNull { it.id == d.item.id }?.let { d.update(it) } }
        detail?.let { d -> if (NudgesLogic.isText(d.item.id)) texts.firstOrNull { it.id == d.item.id }?.let { d.update(it) } }
        // A page whose run was redone shows the new run's emails. A Done page's run_at is the Done run's, never the
        // test set's, so comparing the two would reset it to its first page on every update (code review, 1.9.3).
        val run = json.optJSONObject("backlog")?.optString("run_at").orEmpty()
        page?.let { if (it.bucket != "done" && it.runAt.isNotEmpty() && it.runAt != run) it.load(reset = true) }
    }

    private fun clockOf(at: Long): String {
        if (at <= 0) return ""
        val date = java.util.Date(at)
        val time = android.text.format.DateFormat.getTimeFormat(host).format(date)
        return if (android.text.format.DateUtils.isToday(at)) time
            else android.text.format.DateFormat.getMediumDateFormat(host).format(date) + ", " + time
    }

    /** True while the laptop answers: no problem line on this tab's feed, and no failed check since its last answer
     *  (the watch service's, which notices an outage first while the feed's held request still waits). */
    private fun reachable(): Boolean = problem.isEmpty() && host.prefs.reachFailSince <= lastAt

    private fun drawNote() {
        val j = last
        note.setTextColor(if (problem.isNotEmpty() && j == null) pal.error else pal.muted)
        note.text = when {
            j == null && problem.isNotEmpty() -> problem
            j == null -> LOADING
            problem == Poller.RECONNECTING -> problem
            problem.isNotEmpty() -> "As of ${clockOf(lastAt)}. ${NudgesLogic.sentence(problem)} Wrong marks wait on the phone until the laptop is back."
            else -> ""
        }
        note.visibility = if (note.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        if (j == null && problem.isNotEmpty() && list.childCount == 0) {
            list.addView(Ui.button(host, "Try again", "outlined", R.drawable.ic_refresh, compact = true) {
                list.removeAllViews(); note.text = LOADING; poller.now()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = Ui.dp(host, 6); topMargin = Ui.dp(host, 8)
            })
        }
    }

    private var askBox: LinearLayout? = null

    private fun draw(json: JSONObject) {
        list.removeAllViews()
        drawNote()
        val backlog = json.optJSONObject("backlog") ?: JSONObject()
        val total = backlog.optInt("total")
        // 1.9.3: Done today first, the first thing on the tab (rt-653a6d27828a).
        val (done, rest) = NudgesLogic.splitDone(buckets(backlog.optJSONArray("buckets")))
        for (b in done) list.addView(bucketCard(b), margins(top = 4, bottom = 10))
        list.addView(Ui.text(host, "Backlog", 22f * scale, pal.ink, bold = true).apply {
            isAccessibilityHeading = true
            setPadding(Ui.dp(host, 6), Ui.dp(host, 6), Ui.dp(host, 6), 0)
        })
        val runLine = backlog.optString("run_line")
        // 1.9.1: with the sources card drawn, the note leaves out the sources line the laptop adds for 1.9.0.
        val note = if (sources.isNotEmpty() && backlog.has("plain_note")) backlog.optString("plain_note") else backlog.optString("note")
        val sub = listOf(runLine, note).filter { it.isNotBlank() }.joinToString("\n")
        if (sub.isNotBlank()) list.addView(Ui.text(host, sub, 14f * scale, pal.muted).apply {
            setPadding(Ui.dp(host, 6), Ui.dp(host, 2), Ui.dp(host, 6), Ui.dp(host, 4))
            setLineSpacing(0f, 1.15f)
        })
        if (sources.isNotEmpty()) list.addView(sourcesCard(), margins(top = 4, bottom = 4))
        askBox = Ui.vbox(host).also { list.addView(it) }
        drawAsk(json)
        if (chats.isNotEmpty()) {
            list.addView(section(NudgesLogic.chatsTitle(chats.size)))
            list.addView(chatsCard(), margins(bottom = 10))
        }
        drawTexts(json)
        val askState = askOf(json)?.state ?: "none"
        if (NudgesLogic.empty(total)) {
            list.addView(Ui.card(host, pal).apply {
                isClickable = false
                addView(Ui.text(host, NudgesLogic.emptyLine(askState), 15f * scale, pal.ink).apply {
                    setPadding(Ui.dp(host, 18), Ui.dp(host, 16), Ui.dp(host, 18), Ui.dp(host, 16))
                })
            }, margins(top = 10))
            return
        }
        list.addView(section("What your rules would do · ${NudgesLogic.emails(total)}"))
        for (b in rest) list.addView(bucketCard(b), margins(bottom = 10))
    }

    private fun askOf(json: JSONObject): NudgesLogic.Ask? {
        val arr = json.optJSONArray("asks") ?: return null
        for (i in 0 until arr.length()) {
            val a = arr.optJSONObject(i) ?: continue
            if (a.optString("key") == "labels") return NudgesLogic.Ask(a.optString("key"), a.optString("title"),
                a.optString("button"), a.optString("body"), a.optString("state"), a.optString("line"), a.optString("run_at"),
                a.optInt("archive", -1), a.optInt("label", -1), a.optInt("skipped", -1))
        }
        return null
    }

    /** The ask, redrawn on its own when the laptop's reach changes. */
    private fun drawAsk(json: JSONObject) {
        val box = askBox ?: return
        box.removeAllViews()
        val ask = askOf(json) ?: return
        val show = NudgesLogic.askShow(ask.state)
        if (show == NudgesLogic.AskShow.NONE) return
        box.addView(section("Needs your OK"))
        val card = Ui.card(host, pal).apply { isClickable = false }
        val body = Ui.vbox(host, 18, 14)
        val top = Ui.hbox(host)
        val (pillText, pillBg, pillFg) = when (show) {
            NudgesLogic.AskShow.OPEN -> Triple("Ask", pal.goldContainer, pal.onGoldContainer)
            NudgesLogic.AskShow.SENT -> Triple("Sent to CoS", pal.accentContainer, pal.onAccentContainer)
            else -> Triple("On", pal.accentContainer, pal.onAccentContainer)
        }
        top.addView(Ui.pill(host, pillText, pillBg, pillFg))
        body.addView(top)
        body.addView(Ui.text(host, ask.title, 18f * scale, pal.ink, bold = true).apply { setPadding(0, Ui.dp(host, 8), 0, 0) })
        if (ask.line.isNotBlank()) body.addView(Ui.text(host, ask.line, 15f * scale, pal.ink).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
        if (show == NudgesLogic.AskShow.OPEN) {
            val blocked = NudgesLogic.askBlocked(reachable(), heldMarks())
            val b = Ui.button(host, if (approving) "Sending…" else ask.button, "filled") { confirmAsk(ask) }
            b.isEnabled = blocked == null && !approving
            body.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 12)
            })
            if (blocked != null) body.addView(Ui.text(host, blocked, 13f * scale, pal.muted).apply { setPadding(0, Ui.dp(host, 6), 0, 0) })
        }
        card.contentDescription = listOf(pillText, ask.title, ask.line).filter { it.isNotBlank() }.joinToString(". ")
        card.addView(body)
        box.addView(card, margins(bottom = 4))
    }

    /** The confirm sheet: the laptop's body and line word for word, and its button. */
    private fun confirmAsk(ask: NudgesLogic.Ask) {
        if (!host.canShowDialog() || approving) return
        // The run id and the words on the sheet come from the same ask; a backlog that moved on sends no yes.
        val runAt = ask.runAt.takeIf { it == last?.optJSONObject("backlog")?.optString("run_at") }.orEmpty()
        val runLine = last?.optJSONObject("backlog")?.optString("run_line").orEmpty()
        val sheet = BottomSheetDialog(host)
        val box = Ui.vbox(host, 24, 20)
        box.addView(Ui.text(host, ask.title, 22f * scale, pal.ink, bold = true).apply { isAccessibilityHeading = true })
        box.addView(Ui.text(host, ask.body, 16f * scale, pal.ink).apply {
            setPadding(0, Ui.dp(host, 12), 0, 0); setLineSpacing(0f, 1.2f)
        })
        box.addView(Ui.text(host, ask.line, 16f * scale, pal.ink, bold = true).apply { setPadding(0, Ui.dp(host, 12), 0, 0) })
        if (runLine.isNotBlank()) box.addView(Ui.text(host, "For the run on screen: $runLine.", 13f * scale, pal.muted).apply {
            setPadding(0, Ui.dp(host, 8), 0, 0)
        })
        val actions = Ui.hbox(host).apply { gravity = Gravity.END; setPadding(0, Ui.dp(host, 20), 0, 0) }
        actions.addView(Ui.button(host, "Not now", "text", compact = true) { sheet.dismiss() })
        actions.addView(Ui.button(host, ask.button, "filled", compact = true) {
            sheet.dismiss()
            approve(ask, runAt)
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = Ui.dp(host, 8) })
        box.addView(actions)
        sheet.setContentView(ScrollView(host).apply { addView(box) })
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        host.track(sheet).show()
    }

    /** His yes, for the run on screen, only while the laptop answers (never held on the phone). */
    private fun approve(ask: NudgesLogic.Ask, runAt: String) {
        NudgesLogic.askBlocked(reachable(), heldMarks())?.let { host.snack(frame, it); return }
        if (runAt.isBlank()) { host.snack(frame, NudgesLogic.approveSaid(409, "").text); poller.now(); return }
        approving = true
        last?.let { drawAsk(it) }
        frame.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        Thread {
            val (code, json) = try {
                // The counts he saw go too, so a held mark that lands meanwhile can't widen what his yes covers.
                val body = JSONObject().put("stage", ask.key).put("run_at", runAt)
                if (ask.archive >= 0 && ask.label >= 0 && ask.skipped >= 0)
                    body.put("archive", ask.archive).put("label", ask.label).put("skipped", ask.skipped)
                host.api.postJson(NudgesLogic.APPROVE, body, 20)
            } catch (e: Api.Unpaired) {
                -1 to JSONObject()
            } catch (e: Exception) {
                0 to JSONObject()
            }
            host.runOnUiThread {
                approving = false
                val said = NudgesLogic.approveSaid(code, json.optString("error"))
                host.snack(frame, said.text)
                last?.let { drawAsk(it) }
                if (said.reload || said.ok || code == 0) poller.now()   // a timeout may still have landed
            }
        }.start()
    }

    private fun bucketCard(b: NudgesLogic.Bucket): View {
        val card = Ui.card(host, pal).apply { isClickable = false }
        val col = Ui.vbox(host)
        val head = Ui.hbox(host).apply {
            setPadding(Ui.dp(host, 18), Ui.dp(host, 14), Ui.dp(host, 8), Ui.dp(host, 6))
            minimumHeight = Ui.touch(host)
            isClickable = true
            isFocusable = true
            background = ripple()
            setOnClickListener { openPage(b, null) }
            contentDescription = "${b.name}, ${NudgesLogic.emails(b.count)}" +
                (if (b.wrong > 0) ", ${b.wrong} marked Wrong" else "") + ". ${b.help} Opens the list."
        }
        val words = Ui.vbox(host)
        words.addView(Ui.text(host, NudgesLogic.bucketTitle(b), 17f * scale, pal.ink, bold = true).apply { isAccessibilityHeading = true })
        if (b.help.isNotBlank()) words.addView(Ui.text(host, b.help, 14f * scale, pal.muted).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        NudgesLogic.bucketLine(b).takeIf { it.isNotBlank() }?.let {
            words.addView(Ui.text(host, it, 13f * scale, if (b.wrong > 0) pal.accent else pal.muted).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        }
        head.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(chevron())
        col.addView(head)
        // One kind is the bucket itself: no second row saying the same.
        if (b.kinds.size > 1) for (k in b.kinds) {
            col.addView(divider())
            val row = Ui.hbox(host).apply {
                setPadding(Ui.dp(host, 18), Ui.dp(host, 6), Ui.dp(host, 8), Ui.dp(host, 6))
                minimumHeight = Ui.touch(host)
                isClickable = true
                isFocusable = true
                background = ripple()
                setOnClickListener { openPage(b, k) }
                contentDescription = NudgesLogic.kindSpoken(b, k)
            }
            row.addView(Ui.text(host, NudgesLogic.kindTitle(k), 15f * scale, pal.ink, maxLines = 2),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(chevron())
            col.addView(row)
        }
        col.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 6)))
        card.addView(col)
        return card
    }

    // --- a bucket page -----------------------------------------------------------------------------------------------

    private fun openPage(b: NudgesLogic.Bucket, k: NudgesLogic.Kind?) {
        detail?.let { closeDetail(it) }
        page?.let { closePage(it) }
        val p = Page(b.bucket, b.name, b.help, k?.kind.orEmpty(), k?.name.orEmpty())
        page = p
        if (tablet) {
            detailPane.removeAllViews()
            detailPane.addView(p.root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            p.root.setBackgroundColor(pal.bg)
            p.root.isClickable = true   // touches never reach the list under it
            swipe.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS   // nor TalkBack
            frame.addView(p.root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        p.load(reset = true)
        p.title.post { p.title.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) }
    }

    private fun closePage(p: Page) {
        detail?.let { closeDetail(it) }
        p.stop()
        (p.root.parent as? ViewGroup)?.removeView(p.root)
        if (page === p) page = null
        swipe.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (tablet) paneHint()
    }

    private fun paneHint() {
        detailPane.removeAllViews()
        detailPane.addView(Ui.text(host, "Pick a group to see its emails.", 15f, pal.muted).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun outboxChanged() {
        val sent = host.outbox.all().count { it.path == NudgesLogic.WRONG && it.state == OutboxLogic.SENT }
        val moved = sent != sentMarks
        sentMarks = sent
        last?.let { drawAsk(it) }   // the yes waits for held Wrong marks
        val p = page ?: return
        if (moved && p.root.isAttachedToWindow) { p.load(reset = true); poller.now() } else p.draw()
    }

    /** 1.9.x (rt-97a3351c23b0): a tap on the open Nudges tab, like a pull down, with the spinner. Kept away from
     *  shown() and reconnect() so it merges beside the Nudges fixes branch. */
    override fun refresh() {
        swipe.isRefreshing = true
        swipe.removeCallbacks(spinCap)
        swipe.postDelayed(spinCap, Tab.SPIN_CAP_MS)
        reconnect()
    }
    private val spinCap = Runnable { swipe.isRefreshing = false }

    /** Wrong marks and clears still waiting on the phone. */
    private fun heldMarks(): Int = host.outbox.all().count { it.path == NudgesLogic.WRONG && it.waiting }

    /** The newest mark held on the phone for this email, if one waits. */
    private fun heldFor(id: String): OutboxLogic.Item? = host.outbox.all()
        .lastOrNull { it.path == NudgesLogic.WRONG && it.waiting && it.body.optString("id") == id }

    private fun wantName(key: String): String = wants.firstOrNull { it.key == key }?.name ?: key

    /** One bucket, or one kind in it: its emails, 40 at a time, newest first. */
    private inner class Page(val bucket: String, val bucketName: String, val help: String, val kind: String, val kindName: String) {
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val title: TextView
        private val status = Ui.text(host, "", 13f, pal.muted)
        private val rows = Ui.vbox(host, 12, 4)
        private val pageSwipe = SwipeRefreshLayout(host)
        var items: List<NudgesLogic.Item> = emptyList()
        var runAt = ""
        private var next: Int? = null
        private var total = 0
        private var loaded = false
        private var failed = ""
        private var loading = false
        private var tries = 0
        private var gen = 0
        private val again = Runnable { load(reset = false, refresh = true) }

        init {
            val bar = Ui.hbox(host).apply { setPadding(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 12), 0); minimumHeight = Ui.dp(host, 52) }
            if (!tablet) bar.addView(Ui.iconButton(host, R.drawable.ic_back, "Back to the backlog") { back() })
            else bar.addView(View(host), LinearLayout.LayoutParams(Ui.dp(host, 12), 1))
            title = Ui.text(host, NudgesLogic.pageTitle(bucketName, kindName), 20f * scale, pal.ink, bold = true, maxLines = 2).apply {
                isAccessibilityHeading = true
            }
            bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(bar)
            val col = Ui.vbox(host)
            if (help.isNotBlank()) col.addView(Ui.text(host, help, 14f * scale, pal.muted).apply {
                setPadding(Ui.dp(host, 18), 0, Ui.dp(host, 18), Ui.dp(host, 4))
            })
            status.setPadding(Ui.dp(host, 18), Ui.dp(host, 4), Ui.dp(host, 18), Ui.dp(host, 4))
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            col.addView(status)
            rows.setPadding(Ui.dp(host, 12), Ui.dp(host, 4), Ui.dp(host, 12), Ui.dp(host, 32))
            col.addView(rows)
            pageSwipe.addView(ScrollView(host).apply { addView(col) })
            pageSwipe.setColorSchemeColors(pal.accent)
            pageSwipe.setOnRefreshListener { load(reset = true); poller.now() }
            root.addView(if (tablet) pageSwipe else Ui.column(pageSwipe, 680),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }

        fun stop() {
            gen++
            loading = false
            root.removeCallbacks(again)
            pageSwipe.isRefreshing = false
        }

        private fun path(offset: Int, n: Int): String {
            val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
            return "${NudgesLogic.ITEMS}?bucket=${enc(bucket)}" + (if (kind.isNotEmpty()) "&kind=${enc(kind)}" else "") +
                "&offset=$offset&n=$n"
        }

        /**
         * `reset`: the first page again (open, pull to refresh, a new run). `refresh`: the emails already shown again,
         * for the ones still being read from Gmail. Else the next page, added under what is shown.
         */
        fun load(reset: Boolean, refresh: Boolean = false) {
            root.removeCallbacks(again)
            if (reset) tries = 0
            val offset = if (reset || refresh) 0 else (next ?: return)
            val n = if (refresh) items.size.coerceIn(NudgesLogic.PAGE, 100) else NudgesLogic.PAGE
            val g = ++gen
            loading = true
            if (!loaded) { status.text = "Loading the emails…"; status.setTextColor(pal.muted) }
            draw()
            Thread {
                var code = 200
                var err = ""
                val json = try {
                    host.api.getJson(path(offset, n), 30)
                } catch (e: Api.Failed) {
                    code = e.code; err = e.body?.optString("error").orEmpty().ifBlank { e.plain() }; null
                } catch (e: Api.Unpaired) {
                    code = -1; err = "Not paired. Open Settings and pick Pair again."; null
                } catch (e: Exception) {
                    code = 0; err = "Cannot reach the laptop. Is Tailscale on?"; null
                }
                host.runOnUiThread {
                    if (g != gen) return@runOnUiThread
                    loading = false
                    pageSwipe.isRefreshing = false
                    if (json == null) {
                        failed = when {
                            code == 400 -> "This group is not in the latest backlog run. Go back to see the run as it is now."
                            code == 404 -> "The laptop is still on the older server. It updates on its own shortly."
                            else -> NudgesLogic.sentence(err)
                        }
                        draw()
                        return@runOnUiThread
                    }
                    // A rerun on the laptop between pages: start over rather than mix two runs.
                    if (!reset && runAt.isNotEmpty() && json.optString("run_at") != runAt) {
                        load(reset = true)
                        return@runOnUiThread
                    }
                    failed = ""
                    val got = parseItems(json.optJSONArray("items"))
                    items = if (reset) got else NudgesLogic.merge(items, got)
                    if (!refresh) next = if (json.isNull("next")) null else json.optInt("next")
                    total = json.optInt("total", items.size)
                    runAt = json.optString("run_at")
                    loaded = true
                    draw()
                    detail?.let { d -> items.firstOrNull { it.id == d.item.id }?.let { d.update(it) } }
                    val pending = items.take(100).count { it.pending }   // a refresh reads at most the first 100
                    if (NudgesLogic.repoll(pending, tries)) {
                        tries++
                        root.postDelayed(again, NudgesLogic.PENDING_REPOLL_MS)
                    }
                }
            }.start()
        }

        fun draw() {
            rows.removeAllViews()
            when {
                failed.isNotEmpty() -> { status.text = failed; status.setTextColor(pal.error) }
                !loaded -> { status.text = "Loading the emails…"; status.setTextColor(pal.muted) }
                else -> {
                    val pending = items.count { it.pending }
                    status.setTextColor(pal.muted)
                    status.text = listOfNotNull(NudgesLogic.countLine(items.size, total),
                        if (pending > 0) "Reading $pending from Gmail…" else null).joinToString(" · ")
                }
            }
            if (failed.isNotEmpty()) rows.addView(Ui.button(host, "Try again", "outlined", R.drawable.ic_refresh, compact = true) {
                failed = ""; load(reset = !loaded)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = Ui.dp(host, 6)
            })
            if (loaded && items.isEmpty() && failed.isEmpty()) {
                rows.addView(Ui.text(host, "Nothing in this group now.", 15f * scale, pal.ink).apply {
                    setPadding(Ui.dp(host, 6), Ui.dp(host, 12), Ui.dp(host, 6), 0)
                })
                return
            }
            if (items.isEmpty()) return
            val card = Ui.card(host, pal).apply { isClickable = false }
            val col = Ui.vbox(host)
            items.forEachIndexed { i, item ->
                if (i > 0) col.addView(divider())
                col.addView(itemRow(item))
            }
            card.addView(col)
            rows.addView(card)
            next?.let { from ->
                rows.addView(Ui.button(host, if (loading) "Loading…" else "Show more", "outlined", compact = true) {
                    if (!loading) load(reset = false)
                }.apply {
                    isEnabled = !loading
                    contentDescription = "Show more emails, ${total - from} left"
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(host, 10); gravity = Gravity.CENTER_HORIZONTAL
                })
            }
        }

        private fun itemRow(item: NudgesLogic.Item): View {
            val held = heldFor(item.id)
            val heldLine = held?.let { NudgesLogic.heldLine(it.body.optBoolean("clear"), wantName(it.body.optString("want"))) }
            val row = Ui.vbox(host, 16, 12)
            val words = Ui.vbox(host).apply {
                isFocusable = true
                isClickable = true
                background = ripple()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = NudgesLogic.itemSpoken(item, heldLine) + " Opens the card."
                setOnClickListener { openDetail(item, bucketName) }
            }
            words.addView(Ui.text(host, item.title.ifBlank { "An email" }, 16f * scale, if (item.pending) pal.muted else pal.ink,
                bold = !item.pending, maxLines = 2).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
            if (item.pending) words.addView(small("Reading from Gmail…"))
            else if (item.summary.isNotBlank()) words.addView(Ui.text(host, item.summary, 14f * scale, pal.muted, maxLines = 3).apply {
                setPadding(0, Ui.dp(host, 2), 0, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            NudgesLogic.itemLine(item).takeIf { it.isNotBlank() }?.let { words.addView(small(it)) }
            if (item.label.isNotBlank()) words.addView(Ui.pill(host, item.label, pal.cardHigh, pal.muted).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 6)
            })
            val markLine = heldLine ?: NudgesLogic.wrongLine(item.wrong)
            if (markLine != null) words.addView(Ui.text(host, markLine, 14f * scale, pal.accent).apply {
                setPadding(0, Ui.dp(host, 6), 0, 0); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            NudgesLogic.answeredLine(item.answered)?.let { said ->
                words.addView(Ui.text(host, said, 14f * scale, pal.accent, maxLines = 2).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
            }
            row.addView(words)
            val actions = Ui.FlowRow(host, Ui.dp(host, 8), end = false).apply { setPadding(0, Ui.dp(host, 6), 0, 0) }
            val subject = item.title.ifBlank { "this email" }
            if (item.wrong == null && held == null) {
                actions.addView(Ui.button(host, "Wrong", "outlined", compact = true) { correct(item) }.apply {
                    contentDescription = "Wrong. Say what should happen to $subject instead."
                })
            } else {
                actions.addView(Ui.button(host, "Change", "outlined", compact = true) { correct(item) }.apply {
                    contentDescription = "Change the Wrong mark on $subject"
                })
                if (item.wrong != null || held?.body?.optBoolean("clear") == false) {
                    actions.addView(Ui.button(host, "Remove mark", "text", compact = true) { clearMark(item) }.apply {
                        contentDescription = "Remove the Wrong mark on $subject"
                    })
                }
            }
            actions.addView(Ui.button(host, "Read", "outlined", compact = true) { openDetail(item, bucketName) }.apply {
                contentDescription = "Read $subject and answer in your own words"
            })
            if (android.net.Uri.parse(item.link).let { NudgesLogic.gmailLink(it.scheme, it.host) }) {
                actions.addView(Ui.button(host, "Open in Gmail", "text", R.drawable.ic_link, compact = true) { openGmail(item) }.apply {
                    contentDescription = "Open $subject in Gmail"
                })
            }
            row.addView(actions)
            return row
        }
    }

    // --- Wrong -------------------------------------------------------------------------------------------------------

    /** The correction sheet: what should happen instead, for this email or every email from its sender, and a note. */
    private fun correct(item: NudgesLogic.Item) {
        if (!host.canShowDialog()) return
        val p = page ?: return
        val sheet = BottomSheetDialog(host)
        val box = Ui.vbox(host, 24, 20)
        box.addView(Ui.text(host, "What should happen instead?", 22f * scale, pal.ink, bold = true).apply { isAccessibilityHeading = true })
        box.addView(Ui.text(host, item.title.ifBlank { "An email" }, 15f * scale, pal.ink, maxLines = 2).apply {
            setPadding(0, Ui.dp(host, 8), 0, 0)
        })
        box.addView(Ui.text(host, "The run put it in ${p.bucketName}.", 13f * scale, pal.muted).apply { setPadding(0, Ui.dp(host, 2), 0, 0) })
        val held = heldFor(item.id)?.body?.takeIf { !it.optBoolean("clear") }
        val had = item.wrong?.takeIf { it.own }
        val startWant = held?.optString("want") ?: had?.want
        val startScope = held?.optString("scope") ?: had?.scope ?: "email"
        val startNote = held?.optString("note") ?: had?.note ?: ""

        val choices = NudgesLogic.wantsFor(item.bucket.ifBlank { p.bucket }, wants)
        val wantGroup = RadioGroup(host).apply { orientation = RadioGroup.VERTICAL }
        val wantIds = HashMap<Int, String>()
        for (c in choices) {
            val rb = radio(c.name)
            wantIds[rb.id] = c.key
            wantGroup.addView(rb)
            if (c.key == startWant) rb.isChecked = true
        }
        box.addView(sheetSection("Instead"))
        box.addView(wantGroup)

        val scopeGroup = RadioGroup(host).apply { orientation = RadioGroup.VERTICAL }
        val scopeIds = HashMap<Int, String>()
        val senderOk = NudgesLogic.senderScopeOk(item.from)
        for (c in scopes) {
            val label = if (c.key == "sender" && item.from.isNotBlank()) "${c.name} (${item.from})" else c.name
            val rb = radio(label)
            scopeIds[rb.id] = c.key
            if (c.key == "sender" && !senderOk) rb.isEnabled = false
            scopeGroup.addView(rb)
            if (c.key == (if (startScope == "sender" && senderOk) "sender" else "email")) rb.isChecked = true
        }
        box.addView(sheetSection("For"))
        box.addView(scopeGroup)
        if (!senderOk) box.addView(Ui.text(host, "This email's sender is kept private, so it can be marked only on its own.", 13f * scale, pal.muted))

        val noteLayout = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
            hint = "Note (optional)"
            helperText = "In your words, what should happen."
            isCounterEnabled = true
            counterMaxLength = NudgesLogic.NOTE_MAX
            setPadding(0, Ui.dp(host, 12), 0, 0)
        }
        val noteBox = TextInputEditText(noteLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            minLines = 2
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            setText(startNote)
        }
        noteLayout.addView(noteBox)
        box.addView(noteLayout)
        val error = Ui.text(host, "", 14f, pal.error).apply {
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_ASSERTIVE
            setPadding(0, Ui.dp(host, 8), 0, 0)
        }
        box.addView(error)
        // A new pick clears the reason Save gave last time.
        val clearError = RadioGroup.OnCheckedChangeListener { _, _ -> error.visibility = View.GONE }
        wantGroup.setOnCheckedChangeListener(clearError)
        scopeGroup.setOnCheckedChangeListener(clearError)
        box.addView(Ui.text(host, "Nothing changes in Gmail. Your mark is kept for the rules, and the labels run skips this email.",
            13f * scale, pal.muted).apply { setPadding(0, Ui.dp(host, 10), 0, 0) })
        val actions = Ui.hbox(host).apply { gravity = Gravity.END; setPadding(0, Ui.dp(host, 16), 0, 0) }
        actions.addView(Ui.button(host, "Cancel", "text", compact = true) { sheet.dismiss() })
        lateinit var save: MaterialButton
        save = Ui.button(host, "Save", "filled", R.drawable.ic_check, compact = true) {
            val want = wantIds[wantGroup.checkedRadioButtonId]
            val scope = scopeIds[scopeGroup.checkedRadioButtonId] ?: "email"
            val raw = noteBox.text?.toString().orEmpty()
            val why = NudgesLogic.saveBlocked(want, scope, item.from, raw)
            if (why != null) { error.text = why; error.visibility = View.VISIBLE; return@button }
            val body = JSONObject().put("id", item.id).put("want", want).put("scope", scope).put("note", NudgesLogic.note(raw) ?: "")
            sendMark(item, body, clear = false, wantName = wantName(want!!), sheet = sheet, save = save, error = error)
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = Ui.dp(host, 8) }
        actions.addView(save)
        box.addView(actions)
        sheet.setContentView(ScrollView(host).apply { addView(box); setPadding(0, 0, 0, Ui.dp(host, 40)); clipToPadding = false })
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        host.track(sheet).show()
    }

    private fun clearMark(item: NudgesLogic.Item) {
        if (!host.canShowDialog()) return
        // A mark that only waits on the phone comes off the phone: nothing goes to the laptop.
        if (item.wrong == null) {
            val dropped = host.outbox.all().filter { it.path == NudgesLogic.WRONG && it.state == OutboxLogic.QUEUED && it.body.optString("id") == item.id }
                .count { host.outbox.cancel(it.id) }
            host.snack(frame, if (dropped > 0) "Held mark dropped. Nothing was sent." else "That mark is already on its way to the laptop.")
            page?.draw()
            return
        }
        val wide = !item.wrong.own || item.wrong.scope == "sender"
        val go = { sendMark(item, JSONObject().put("id", item.id).put("clear", true), clear = true, wantName = "", sheet = null, save = null, error = null) }
        if (!wide) { go(); return }
        host.track(MaterialAlertDialogBuilder(host)
            .setTitle("Remove the mark for this sender?")
            .setMessage("The mark covers every email from ${item.from.ifBlank { "this sender" }}. Removing it here removes it for all of them.")
            .setPositiveButton("Remove") { _, _ -> go() }
            .setNegativeButton("Cancel", null)
            .show())
    }

    /** A mark or a clear: straight to the laptop, or held on the phone while it can't be reached (1.8.4 queue). */
    private fun sendMark(item: NudgesLogic.Item, body: JSONObject, clear: Boolean, wantName: String,
                         sheet: BottomSheetDialog?, save: MaterialButton?, error: TextView?) {
        val clientId = java.util.UUID.randomUUID().toString().replace("-", "")
        body.put("client_id", clientId)
        val hold = {
            // A newer mark for the same email replaces one still waiting, so only his last word goes.
            host.outbox.all().filter { it.path == NudgesLogic.WRONG && it.state == OutboxLogic.QUEUED && it.body.optString("id") == item.id }
                .forEach { host.outbox.cancel(it.id) }
            val why = host.outbox.hold("nudge", NudgesLogic.WRONG, body, NudgesLogic.heldTitle(clear, wantName), "")
            if (why != null && error != null && sheet?.isShowing == true) {
                error.text = why            // the queue is full: keep the sheet and his note
                error.visibility = View.VISIBLE
            } else {
                sheet?.dismiss()
                host.snack(frame, why ?: NudgesLogic.wrongSaid(0, "", clear, held = true)
                    .let { if (NudgesLogic.isText(item.id)) NudgesLogic.forText(it, held = true) else it }.text)
            }
            page?.draw()
            last?.let { drawAsk(it) }
            host.outbox.kick()
        }
        if (host.outbox.holdFirst()) { hold(); return }
        save?.isEnabled = false
        Thread {
            var offline = false
            val (code, json) = try {
                host.api.postJson(NudgesLogic.WRONG, body, 20)
            } catch (e: Api.Unpaired) {
                -1 to JSONObject()
            } catch (e: java.io.IOException) {
                offline = true
                0 to JSONObject()
            } catch (e: Exception) {
                0 to JSONObject().put("error", "Cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                save?.isEnabled = true
                if (offline) { hold(); return@runOnUiThread }
                val said = NudgesLogic.wrongSaid(code, json.optString("error"), clear, held = false)
                    .let { if (NudgesLogic.isText(item.id)) NudgesLogic.forText(it, held = false) else it }
                if (said.ok || error == null || sheet?.isShowing != true) {
                    sheet?.dismiss()
                    host.snack(frame, said.text)
                } else {
                    error.text = said.text
                    error.visibility = View.VISIBLE
                }
                if (said.reload) { page?.load(reset = true); poller.now() }
            }
        }.start()
    }

    // --- 1.9.1: sources, chats, a nudge's card (rt-56f1e0e8b09b) ----------------------------------------------------

    /** Which sources Nudges reads, and for one that is off, why and the button that turns it on. */
    private fun sourcesCard(): View {
        val card = Ui.card(host, pal).apply { isClickable = false }
        val col = Ui.vbox(host, 18, 12)
        col.addView(Ui.text(host, NudgesLogic.sourcesLine(sources), 15f * scale, pal.ink, bold = true))
        for (src in sources.filter { !it.on }) {
            col.addView(Ui.text(host, "${src.name}: ${src.line}", 14f * scale, pal.muted).apply {
                setPadding(0, Ui.dp(host, 6), 0, 0); setLineSpacing(0f, 1.15f)
            })
        }
        if (sources.any { !it.on && it.fix == "phone_feed" }) {
            col.addView(Ui.button(host, "Open Phone feed", "outlined", compact = true) {
                host.startActivity(android.content.Intent(host, PhoneFeedActivity::class.java))
            }.apply { contentDescription = "Open Phone feed settings to turn on WhatsApp or Messages" },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = Ui.dp(host, 8)
                })
        }
        card.addView(col)
        return card
    }

    private fun chatsCard(): View {
        val card = Ui.card(host, pal).apply { isClickable = false }
        val col = Ui.vbox(host)
        chats.forEachIndexed { i, c ->
            if (i > 0) col.addView(divider())
            val row = Ui.vbox(host, 16, 12).apply {
                isClickable = true
                isFocusable = true
                background = ripple()
                minimumHeight = Ui.touch(host)
                contentDescription = listOf(c.title, c.summary, c.received).filter { it.isNotBlank() }.joinToString(". ") + ". Opens the card."
                setOnClickListener { openDetail(c, "WhatsApp and Messages") }
            }
            row.addView(Ui.text(host, c.title, 16f * scale, pal.ink, bold = true, maxLines = 2))
            if (c.summary.isNotBlank()) row.addView(Ui.text(host, c.summary, 14f * scale, pal.muted, maxLines = 3).apply {
                setPadding(0, Ui.dp(host, 2), 0, 0)
            })
            if (c.received.isNotBlank()) row.addView(small(c.received))
            NudgesLogic.answeredLine(c.answered)?.let { row.addView(Ui.text(host, it, 14f * scale, pal.accent, maxLines = 2)) }
            col.addView(row)
        }
        card.addView(col)
        return card
    }

    private fun openDetail(item: NudgesLogic.Item, where: String) {
        detail?.let { closeDetail(it) }
        val d = Detail(item, where)
        detail = d
        val holder = if (tablet) detailPane else frame
        d.root.setBackgroundColor(pal.bg)
        d.root.isClickable = true
        if (!tablet) swipe.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        page?.root?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        holder.addView(d.root, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        d.draw()
        d.title.post { d.title.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED) }
    }

    private fun closeDetail(d: Detail) {
        d.stop()
        (d.root.parent as? ViewGroup)?.removeView(d.root)
        if (detail === d) detail = null
        page?.root?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (page == null || tablet) swipe.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    /** "Open in Gmail": the Gmail app first, with the email's desktop address (Abhi asked for the app,
     *  rt-c287ac448c12), then the phone's browser with the conversation's phone address (nudge_tab.gmail_links).
     *  `browserOnly` is the card's Open in browser, for when the app shows its inbox instead of the email. */
    private fun openGmail(item: NudgesLogic.Item, browserOnly: Boolean = false) {
        if (!browserOnly) {
            val app = NudgesLogic.gmailAppLink(item.link, item.webLink)
            if (app.isNotEmpty()) {
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(app))
                    .setPackage(NudgesLogic.GMAIL_APP)
                // Only the preinstalled Gmail, and only an activity startActivity will really reach (code review).
                val takes = try {
                    val info = host.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                    info != null && (info.activityInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                } catch (e: Exception) { false }
                if (takes && runCatching { host.startActivity(intent) }.isSuccess) return
            }
        }
        val uri = android.net.Uri.parse(item.link)
        if (!NudgesLogic.gmailLink(uri.scheme, uri.host)) return
        val view = android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
        val probe = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com/"))
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
        val pm = host.packageManager
        val pkg = try {
            // Only apps that call themselves a browser, the default one first (security review).
            val browsers = pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_APP_BROWSER), 0).map { it.activityInfo.packageName }
                .filter { NudgesLogic.gmailInBrowser(it) }
            val default = pm.resolveActivity(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            default?.takeIf { it in browsers } ?: browsers.firstOrNull()
        } catch (e: Exception) { null }
        if (pkg == null) { host.snack(frame, "No browser on this phone to open it."); return }
        try {
            host.startActivity(view.setPackage(pkg))
        } catch (e: Exception) {
            host.snack(frame, "No browser on this phone to open it.")
        }
    }

    /** His own words on one nudge: straight to the laptop, or held on the phone while it can't be reached. */
    private fun sendAnswer(d: Detail, text: String) {
        val item = d.item
        NudgesLogic.answerBlocked(text)?.let { host.snack(frame, it); composers[item.id]?.restore(text, emptyList()); return }
        val body = JSONObject().put("id", item.id).put("text", text.trim())
            .put("client_id", java.util.UUID.randomUUID().toString().replace("-", ""))
        val hold = {
            val why = host.outbox.hold("nudge", NudgesLogic.ANSWER, body, NudgesLogic.ANSWER_HELD_TITLE, "")
            if (why != null) composers[item.id]?.restore(text, emptyList())
            host.snack(frame, why ?: NudgesLogic.answerSaid(0, "", held = true).text)
            host.outbox.kick()
        }
        if (host.outbox.holdFirst()) { hold(); return }
        Thread {
            var offline = false
            val (code, json) = try {
                host.api.postJson(NudgesLogic.ANSWER, body, 20)
            } catch (e: Api.Unpaired) {
                -1 to JSONObject()
            } catch (e: java.io.IOException) {
                offline = true
                0 to JSONObject()
            } catch (e: Exception) {
                0 to JSONObject().put("error", "Cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                if (offline) { hold(); return@runOnUiThread }
                val said = NudgesLogic.answerSaid(code, json.optString("error"), held = false)
                host.snack(frame, said.text)
                if (said.ok) {
                    if (detail === d) d.update(d.item.copy(answered = text.trim()))
                } else composers[item.id]?.restore(text, emptyList())
                if (said.reload) { page?.load(reset = true); poller.now() }
            }
        }.start()
    }

    /** One nudge as a card: the shared shape, its options, the whole email under Details, and his own words. */
    private inner class Detail(var item: NudgesLogic.Item, val where: String) {
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val title: TextView
        private val box = Ui.vbox(host, 20, 8)
        private var body = ""
        private var bodyState = "idle"     // idle | loading | loaded | failed
        private var bodyNote = ""
        private var gen = 0
        private val comp: Composer

        init {
            val bar = Ui.hbox(host).apply { setPadding(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 12), 0); minimumHeight = Ui.dp(host, 52) }
            bar.addView(Ui.iconButton(host, R.drawable.ic_back, "Back") { back() })
            title = Ui.text(host, where, 18f * scale, pal.ink, bold = true, maxLines = 1).apply { isAccessibilityHeading = true }
            bar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(bar)
            val scroll = ScrollView(host).apply { addView(box) }
            root.addView(if (tablet) scroll else Ui.column(scroll, 680), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            comp = composers.getOrPut(item.id) {
                Composer(host, "Answer in your own words", "nudge:${item.id}", withImages = false) { text, _ -> detail?.let { sendAnswer(it, text) } }
            }
            (comp.view.parent as? ViewGroup)?.removeView(comp.view)
            root.addView(comp.view)
        }

        fun stop() {
            gen++
            if (bodyState == "loading") bodyState = "idle"   // the next draw reads it again (code review)
        }

        fun update(fresh: NudgesLogic.Item) { item = fresh; draw() }

        fun draw() {
            box.removeAllViews()
            val i = item
            val brief = i.brief ?: BriefCard.of(i.title.ifBlank { "An email" }, i.summary.ifBlank { if (i.pending) "Reading it from Gmail…" else "" },
                listOf(NudgesLogic.itemLine(i)), "", "", i.meta) ?: BriefCard.Brief(title = i.title)
            val held = if (i.chat) null else heldFor(i.id)
            val text = NudgesLogic.isText(i.id)
            // A text with no answer yet has no "Looks right" option, so nothing shows as chosen.
            val chosen = if (held != null) "" else NudgesLogic.chosen(i).let { if (text && it == "ok") "" else it }
            val extra = Ui.vbox(host)
            drawBody(extra)
            val card = BriefCard.build(host, pal, brief, scale, { },   // links off: email text never opens anything
                options = NudgesLogic.optionsFor(i, wants), optionRow = { o -> optionRow(o, chosen) },
                foldKey = "nudge:${i.id}", openFolds = folds, detailsExtra = extra,
                onDetails = { open -> if (open && bodyState == "idle") loadBody() },
                detailsHint = if (i.chat) "" else if (text) "the whole text" else "the whole email")
            box.addView(card)
            val marks = listOfNotNull(held?.let {
                if (text) "Held on the phone: ${optionLabel(it.body.optString("want"))}. It goes when the laptop is back."
                else NudgesLogic.heldLine(it.body.optBoolean("clear"), wantName(it.body.optString("want")))
            } ?: if (text) NudgesLogic.textMarkLine(i.wrong) else NudgesLogic.wrongLine(i.wrong), NudgesLogic.answeredLine(i.answered))
            for (m in marks) box.addView(Ui.text(host, m, 15f * scale, pal.accent).apply { setPadding(0, Ui.dp(host, 10), 0, 0) })
            val actions = Ui.FlowRow(host, Ui.dp(host, 8), end = false).apply { setPadding(0, Ui.dp(host, 12), 0, 0) }
            if (!i.chat && android.net.Uri.parse(i.link).let { NudgesLogic.gmailLink(it.scheme, it.host) }) {
                actions.addView(Ui.button(host, "Open in Gmail", "outlined", R.drawable.ic_link, compact = true) { openGmail(i) })
                actions.addView(Ui.button(host, "Open in browser", "text", compact = true) { openGmail(i, browserOnly = true) }.apply {
                    contentDescription = "Open in browser: this email on the Gmail website"
                })
            }
            if (!i.chat && !text && page != null) actions.addView(Ui.button(host, "More choices", "text", compact = true) { correct(i) }.apply {
                contentDescription = "More choices: every email from this sender, and a note"
            })
            if (actions.childCount > 0) box.addView(actions)
            box.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 16)))
            if ("nudge:${i.id}" in folds && bodyState == "idle") loadBody()
        }

        private fun optionRow(o: NudgesLogic.Option, chosen: String): View {
            val row = Ui.hbox(host).apply {
                minimumHeight = Ui.touch(host)
                setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 8))
                isClickable = true
                isFocusable = true
                background = ripple()
                gravity = Gravity.TOP
                contentDescription = "${o.label}. ${o.outcome}" + if (o.key == chosen) ". Current choice." else ""
                setOnClickListener { tapOption(o) }
            }
            val words = Ui.vbox(host)
            words.addView(Ui.text(host, o.label, 16f * scale, pal.ink, bold = true))
            if (o.outcome.isNotBlank()) words.addView(Ui.text(host, o.outcome, 14f * scale, pal.muted).apply {
                setPadding(0, Ui.dp(host, 2), 0, 0); setLineSpacing(0f, 1.15f)
            })
            row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (o.key == chosen) row.addView(ImageView(host).apply {
                setImageResource(R.drawable.ic_check)
                imageTintList = Ui.tint(pal.accent)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(Ui.dp(host, 22), Ui.dp(host, 22)))
            return row
        }

        private fun tapOption(o: NudgesLogic.Option) {
            val i = item
            when (val t = NudgesLogic.tap(o.key, if (i.chat) emptyList() else wants, i.wrong != null || heldFor(i.id) != null)) {
                NudgesLogic.Tap.Own -> {
                    comp.box.requestFocus()
                    (host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                        ?.showSoftInput(comp.box, 0)
                }
                NudgesLogic.Tap.Nothing -> host.snack(frame, if (i.chat) "Kept as it is." else "Nothing to change. It stays as your rules have it.")
                NudgesLogic.Tap.Clear -> clearMark(i)
                is NudgesLogic.Tap.Mark -> sendMark(i, JSONObject().put("id", i.id).put("want", t.want)
                    .put("scope", i.wrong?.takeIf { it.own }?.scope?.ifBlank { null } ?: "email")
                    .put("note", i.wrong?.takeIf { it.own }?.note.orEmpty()),
                    clear = false, wantName = if (NudgesLogic.isText(i.id)) o.label else wantName(t.want),
                    sheet = null, save = null, error = null)
            }
        }

        /** A text's option label by its key ("leave" is "Doesn't need me" there, never the email list's name). */
        private fun optionLabel(key: String): String = item.options.firstOrNull { it.key == key }?.label ?: wantName(key)

        /** The whole email, under Details: read from the laptop the first time Details opens. */
        private fun drawBody(col: LinearLayout) {
            val i = item
            if (i.chat) return
            val text = NudgesLogic.isText(i.id)
            col.addView(Ui.text(host, if (text) "The whole text" else "The whole email", 16f * scale, pal.ink, bold = true).apply {
                setPadding(0, Ui.dp(host, 16), 0, Ui.dp(host, 4)); isAccessibilityHeading = true
            })
            when {
                !i.readable && i.brief != null -> col.addView(Ui.text(host,
                    if (text) "This one isn't shown here. Open Messages to read it." else "This one isn't shown here. Open it in Gmail to read it.",
                    15f * scale, pal.muted))
                bodyState == "loading" || bodyState == "idle" -> col.addView(Ui.text(host,
                    if (text) "Reading it from the laptop…" else "Reading it from Gmail…", 15f * scale, pal.muted))
                bodyState == "failed" -> {
                    col.addView(Ui.text(host, bodyNote, 15f * scale, pal.error))
                    col.addView(Ui.button(host, "Try again", "outlined", R.drawable.ic_refresh, compact = true) { loadBody() })
                }
                body.isBlank() -> col.addView(Ui.text(host, bodyNote.ifBlank { "This email has no text to show." }, 15f * scale, pal.muted))
                else -> col.addView(Ui.text(host, body, 15f * scale, pal.ink).apply {
                    setLineSpacing(0f, 1.25f)
                    setTextIsSelectable(true)
                })
            }
        }

        fun loadBody() {
            val i = item
            if (i.chat || (!i.readable && i.brief != null)) return
            bodyState = "loading"
            val g = ++gen
            Thread {
                var err = ""
                val json = try {
                    host.api.getJson(NudgesLogic.EMAIL + "?id=" + java.net.URLEncoder.encode(i.id, "UTF-8"), 30)
                } catch (e: Api.Failed) {
                    err = e.body?.optString("error").orEmpty().ifBlank {
                        if (e.code == 404) "The laptop is on an older server, or this email left the run. Open it in Gmail." else e.plain()
                    }; null
                } catch (e: Api.Unpaired) {
                    err = "Not paired. Open Settings and pick Pair again."; null
                } catch (e: Exception) {
                    err = "Cannot reach the laptop. Is Tailscale on?"; null
                }
                host.runOnUiThread {
                    if (g != gen || detail !== this) return@runOnUiThread
                    if (json == null) { bodyState = "failed"; bodyNote = NudgesLogic.sentence(err) }
                    else { bodyState = "loaded"; body = json.optString("body"); bodyNote = json.optString("hidden") }
                    draw()
                }
            }.start()
        }
    }

    // --- JSON and small views ----------------------------------------------------------------------------------------

    private fun choices(arr: JSONArray?, key: String): List<NudgesLogic.Choice> =
        (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
            val k = o.optString(key)
            if (k.isBlank()) null else NudgesLogic.Choice(k, o.optString("name").ifBlank { k })
        }

    private fun buckets(arr: JSONArray?): List<NudgesLogic.Bucket> =
        (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
            val ks = o.optJSONArray("kinds")
            val kinds = (0 until (ks?.length() ?: 0)).mapNotNull { j ->
                val k = ks!!.optJSONObject(j) ?: return@mapNotNull null
                NudgesLogic.Kind(k.optString("kind"), k.optString("name").ifBlank { k.optString("kind") }, k.optInt("count"))
            }
            NudgesLogic.Bucket(o.optString("bucket"), o.optString("name"), o.optString("help"), o.optInt("count"), o.optInt("wrong"), kinds,
                done = o.optBoolean("done"))
        }

    private fun parseItems(arr: JSONArray?, chat: Boolean = false): List<NudgesLogic.Item> =
        (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            if (id.isBlank()) return@mapNotNull null
            val w = o.optJSONObject("wrong")?.let {
                NudgesLogic.Wrong(it.optString("want"), it.optString("want_name"), it.optString("scope"), it.optString("note"), it.optBoolean("own", true))
            }
            val b = o.optJSONObject("brief")
            val opts = b?.optJSONArray("options")
            val options = (0 until (opts?.length() ?: 0)).mapNotNull { j ->
                val x = opts!!.optJSONObject(j) ?: return@mapNotNull null
                val key = x.optString("key")
                if (key.isBlank()) null else NudgesLogic.Option(key, x.optString("label").ifBlank { key }, x.optString("outcome"))
            }
            NudgesLogic.Item(id, o.optString("kind"), o.optString("kind_name"), o.optString("bucket"), o.optString("label"),
                o.optString("why"), o.optString("received"), o.optString("title"), o.optString("summary"), o.optString("meta"),
                o.optString("link"), o.optBoolean("pending"), o.optString("from"), o.optBoolean("sensitive"), w,
                BriefCard.parse(b), options, o.optBoolean("readable"), o.optJSONObject("answered")?.optString("text").orEmpty(), chat,
                o.optString("web_link"))
        }

    // --- 1.9.x: texts (rt-28475dbb799d) ---------------------------------------------------------------------------------

    /** The Texts section: the one ask for access until he allows it, then the 30-day test set's texts that would
     *  need his eyes, each with Needs me or Doesn't need me. */
    private fun drawTexts(json: JSONObject) {
        val block = json.optJSONObject("texts")
        if (!SmsReader.allowed(host)) {
            list.addView(section("Texts"))
            list.addView(if (host.prefs.smsCardHidden) smsOffRow() else smsAskCard(), margins(bottom = 10))
            return
        }
        if (block == null || !block.optBoolean("seen")) {
            list.addView(section("Texts"))
            list.addView(plainCard(NudgesLogic.textsWaiting(block != null)), margins(bottom = 10))
            return
        }
        list.addView(section(NudgesLogic.textsTitle(block.optInt("eyes"))))
        val line = block.optString("line")
        if (line.isNotBlank()) list.addView(Ui.text(host, line, 14f * scale, pal.muted).apply {
            setPadding(Ui.dp(host, 6), Ui.dp(host, 2), Ui.dp(host, 6), Ui.dp(host, 6)); setLineSpacing(0f, 1.15f)
        })
        if (texts.isNotEmpty()) list.addView(textsCard(), margins(bottom = 10))
    }

    private fun plainCard(text: String): View = Ui.card(host, pal).apply {
        isClickable = false
        addView(Ui.text(host, text, 15f * scale, pal.ink).apply {
            setPadding(Ui.dp(host, 18), Ui.dp(host, 14), Ui.dp(host, 18), Ui.dp(host, 14)); setLineSpacing(0f, 1.15f)
        })
    }

    /** The ask, in plain words before Android's own prompt. Android asks only on his tap. */
    private fun smsAskCard(): View {
        val card = Ui.card(host, pal).apply { isClickable = false }
        val col = Ui.vbox(host, 18, 14)
        col.addView(Ui.text(host, SmsRules.ASK_TITLE, 16f * scale, pal.ink, bold = true))
        col.addView(Ui.text(host, SmsRules.ASK_BODY, 14f * scale, pal.muted).apply {
            setPadding(0, Ui.dp(host, 6), 0, 0); setLineSpacing(0f, 1.15f)
        })
        val row = Ui.FlowRow(host, Ui.dp(host, 8), end = false).apply { setPadding(0, Ui.dp(host, 12), 0, 0) }
        row.addView(Ui.button(host, "Allow reading texts", "filled", compact = true) { askSms() })
        row.addView(Ui.button(host, "Not now", "text", compact = true) {
            host.prefs.smsCardHidden = true
            last?.let { draw(it) }
        })
        col.addView(row)
        card.addView(col)
        return card
    }

    /** After Not now: one line and the same button, never a prompt on its own. */
    private fun smsOffRow(): View {
        val card = Ui.card(host, pal).apply { isClickable = false }
        val col = Ui.vbox(host, 18, 10)
        col.addView(Ui.text(host, "Texts are not read.", 15f * scale, pal.ink))
        col.addView(Ui.button(host, "Allow reading texts", "outlined", compact = true) { askSms() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 6)
            })
        card.addView(col)
        return card
    }

    private fun askSms() {
        host.askSms { granted ->
            if (granted) {
                host.prefs.smsCardHidden = false
                host.snack(frame, NudgesLogic.textsWaiting(true))
            }
            last?.let { draw(it) }
        }
    }

    private fun textsCard(): View {
        val card = Ui.card(host, pal).apply { isClickable = false }
        val col = Ui.vbox(host)
        texts.forEachIndexed { i, c ->
            if (i > 0) col.addView(divider())
            val row = Ui.vbox(host, 16, 12).apply {
                isClickable = true
                isFocusable = true
                background = ripple()
                minimumHeight = Ui.touch(host)
                contentDescription = listOf(c.title, c.summary, c.received).filter { it.isNotBlank() }.joinToString(". ") + ". Opens the card."
                setOnClickListener { openDetail(c, "Texts") }
            }
            row.addView(Ui.text(host, c.title, 16f * scale, pal.ink, bold = true, maxLines = 2))
            if (c.summary.isNotBlank()) row.addView(Ui.text(host, c.summary, 14f * scale, pal.muted, maxLines = 3).apply {
                setPadding(0, Ui.dp(host, 2), 0, 0)
            })
            if (c.received.isNotBlank()) row.addView(small(c.received))
            (NudgesLogic.textMarkLine(c.wrong) ?: NudgesLogic.answeredLine(c.answered))
                ?.let { row.addView(Ui.text(host, it, 14f * scale, pal.accent, maxLines = 2)) }
            col.addView(row)
        }
        card.addView(col)
        return card
    }

    private fun parseSources(arr: JSONArray?): List<NudgesLogic.Source> =
        (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val o = arr!!.optJSONObject(i) ?: return@mapNotNull null
            NudgesLogic.Source(o.optString("source"), o.optString("name"), o.optBoolean("on"), o.optString("line"), o.optString("fix"))
        }

    private fun section(text: String) = Ui.text(host, text, 14f * scale, pal.accent, bold = true).apply {
        isAccessibilityHeading = true
        setPadding(Ui.dp(host, 6), Ui.dp(host, 14), Ui.dp(host, 6), Ui.dp(host, 6))
    }

    private fun sheetSection(text: String) = section(text).apply { setPadding(0, Ui.dp(host, 14), 0, Ui.dp(host, 2)) }

    private fun small(text: String) = Ui.text(host, text, 13f * scale, pal.muted, maxLines = 3).apply {
        setPadding(0, Ui.dp(host, 4), 0, 0)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun radio(label: String) = RadioButton(host).apply {
        id = View.generateViewId()
        text = label
        textSize = 15f * scale
        setTextColor(pal.ink)
        minHeight = Ui.touch(host)
    }

    private fun chevron() = ImageView(host).apply {
        setImageResource(R.drawable.ic_chevron_right)
        imageTintList = Ui.tint(pal.muted)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun divider() = View(host).apply { setBackgroundColor(pal.line) }.also {
        it.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 1)).apply {
            marginStart = Ui.dp(host, 16); marginEnd = Ui.dp(host, 16)
        }
    }

    private fun ripple(): android.graphics.drawable.Drawable? {
        val tv = android.util.TypedValue()
        host.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return androidx.core.content.ContextCompat.getDrawable(host, tv.resourceId)
    }

    private fun margins(top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dp(host, top); bottomMargin = Ui.dp(host, bottom)
        }

    companion object {
        const val LOADING = "Loading the backlog…"
        /** What the correction sheet offers when the laptop's list is missing (the contract's own words). */
        val DEFAULT_WANTS = listOf(NudgesLogic.Choice("flag", "Show it to me"), NudgesLogic.Choice("archive", "Label and archive"),
            NudgesLogic.Choice("label", "Label only, keep it where it is"), NudgesLogic.Choice("leave", "Leave it alone"))
        val DEFAULT_SCOPES = listOf(NudgesLogic.Choice("email", "Just this email"), NudgesLogic.Choice("sender", "Every email from this sender"))
    }
}
