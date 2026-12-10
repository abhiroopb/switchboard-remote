package app.pmosinbox

import android.text.InputType
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONArray
import org.json.JSONObject

/**
 * The native inbox (Switchboard 1.2). Only the laptop's live list, as cards: workstream emoji and name, a one-line
 * ask, and the option buttons. Detail (the whole ask, context, each option's exact reply) is behind a tap: a bottom
 * sheet on the phone, the right-hand pane on the tablet. Every send has a confirm step that repeats the exact reply.
 *
 * Answering is instant: the card leaves the list the moment Send is tapped ("Sending to …"), the laptop accepts at
 * once and delivers in the background, and the row turns to "Sent". A card answered anywhere else (CoS, the other
 * device, a steer) drops on the next feed change, which the held request delivers within a second or two. Asks
 * that are folded on the laptop (finished tasks, older than 3 days, stuck in the queue) are one quiet "Older" line,
 * never cards. The list refreshes when the tab opens, on pull, and on every feed change.
 *
 * 1.2.2 (Abhi, Dec 9 2026, ~9:25 PM PT: "I keep seeing older and acknowledged messages in the inbox"; ~9:50 PM: "I
 * sent responses to a couple of things. Looks like it didn't come through"):
 * - Follow-up steps he has seen for 30 minutes, or put off with Later, fold into one quiet Later row. They stay on
 *   his to-do list and in CoS; the row opens them, each with Done.
 * - Every answer carries a client id. A slow or lost reply is retried with the same id, which the laptop answers
 *   with the first job, so nothing is sent twice and a slow success never shows as a failure. The line reads Sent,
 *   then Delivered (or Queued, or Recorded) when the laptop confirms.
 * - When the laptop cannot be reached, the list says so at the top with the time of the last good list, and the
 *   cards dim, instead of quietly showing an old list as if it were live.
 */
class InboxTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val tablet = Ui.twoPane(host)
    private val frame = FrameLayout(host)
    private val swipe = SwipeRefreshLayout(host)
    private val list = Ui.vbox(host, 12, 8)
    private val detailPane = FrameLayout(host)
    override val view: View get() = frame

    private var last: JSONObject? = null
    private var selected: String? = null
    private var problem = ""
    /** An answer sent from this device, shown until the laptop's own answer row takes over. */
    private class Pending(val line: String, val clientId: String) {
        var checking = false
        var accepted = false
        fun text() = when {
            checking -> "Sent. Checking it reached the laptop…"
            accepted -> line.replaceFirst("Sending", "Sent").replaceFirst("Closing", "Sent: closing")
            else -> line
        }
    }
    private val pending = LinkedHashMap<String, Pending>()
    /** Client ids (and job ids) of answers this device sent, so their Delivered line shows for a minute. */
    private val mine = HashMap<String, Long>()
    /** Steps put off here, hidden until the laptop's list moves them to Later. */
    private val deferred = HashSet<String>()
    private var lastOkAt = 0L
    /** Client ids in the laptop's last answer rows. */
    private var jobClients: Set<String> = emptySet()
    private var stale = false
    private var sheet: BottomSheetDialog? = null

    private val poller = Poller(host, "inbox-poll", "/api/inbox", { fresh(it) }, { problem = it; renderProblem() })

    init {
        val scroll = ScrollView(host).apply { isFillViewport = true; addView(list) }
        swipe.addView(scroll)
        swipe.setOnRefreshListener { poller.now() }
        swipe.setColorSchemeColors(pal.accent)
        if (tablet) {
            val row = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Ui.column(swipe, 520), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.44f))   // list and detail share the width: 44 / 56
            row.addView(View(host).apply { setBackgroundColor(pal.line) }, LinearLayout.LayoutParams(Ui.dp(host, 1), ViewGroup.LayoutParams.MATCH_PARENT))
            row.addView(Ui.column(detailPane, 760), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.56f))
            frame.addView(row)
        } else {
            frame.addView(Ui.column(swipe, 640))
        }
        list.addView(Ui.text(host, "Loading…", 15f, pal.muted))
    }

    override fun shown() {
        poller.stop()
        poller.start()   // always the live list on open, in one request: a list kept from before is never trusted
    }

    override fun hidden() {
        poller.stop()
        sheet?.dismiss()
    }

    override fun textSizeChanged() { last?.let { render(it) } }

    fun reload() = poller.now()
    fun back(): Boolean = false
    fun destroy() = poller.stop()

    private val scale get() = host.prefs.textPercent / 100f

    // --- list ----------------------------------------------------------------------------------------------------

    private fun items(json: JSONObject): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        for (name in listOf("asks", "steps")) {
            val a = json.optJSONArray(name) ?: continue
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
        }
        return out
    }

    /** A list straight from the laptop: the only thing that clears the stale banner. */
    private fun fresh(json: JSONObject) {
        stale = false
        lastOkAt = System.currentTimeMillis()
        render(json)
    }

    private fun laterItems(json: JSONObject): List<JSONObject> {
        val a = json.optJSONArray("later") ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun render(json: JSONObject) {
        last = json
        if (!stale) problem = ""
        swipe.isRefreshing = false
        val later = laterItems(json)
        val live = items(json).filter { it.optString("key") !in deferred }
        val liveKeys = live.map { it.optString("key") }.toSet()
        deferred.retainAll { k -> later.none { it.optString("key") == k } && items(json).any { it.optString("key") == k } }
        // A local line stays until the laptop's own answer row takes over (same client id, or the ask's key) or the
        // ask has gone; a line still checking a lost reply stays until that check ends.
        val jobs = json.optJSONArray("answers") ?: JSONArray()
        val jobKeys = (0 until jobs.length()).map { jobs.getJSONObject(it).optString("key") }.toSet()
        jobClients = (0 until jobs.length()).map { jobs.getJSONObject(it).optString("client_id") }.filter { it.isNotEmpty() }.toSet()
        pending.entries.retainAll { (k, p) -> p.clientId !in jobClients && (p.checking || (k in liveKeys && k !in jobKeys)) }
        list.removeAllViews()
        cards.clear()
        host.setBadge(MainActivity.TAB_INBOX, live.size)

        if (stale) list.addView(staleBanner())

        // Answers in flight or just sent from here: one quiet line each.
        val now = System.currentTimeMillis()
        mine.entries.removeAll { now - it.value > 60_000 }
        for (i in 0 until jobs.length()) {
            val j = jobs.getJSONObject(i)
            val state = j.optString("state")
            val ours = j.optString("id") in mine || j.optString("client_id") in mine
            if (state == "sending" || state == "failed" || (state == "sent" && ours)) {
                list.addView(statusLine(j.optString("text"), state))
            }
        }
        pending.values.forEach {
            list.addView(statusLine(it.text(), "sending"))
        }

        val shown = live.filter { it.optString("key") !in pending }
        if (shown.isEmpty()) {
            list.addView(empty())
        } else {
            shown.forEach { list.addView(card(it).apply { alpha = if (stale) 0.55f else 1f }) }
        }
        if (later.isNotEmpty()) list.addView(laterRow(json.optString("later_line"), later))
        val folded = json.optString("folded")
        if (folded.isNotBlank()) {
            list.addView(Ui.text(host, "Older: $folded. These stay in CoS.", 13f * scale, pal.muted).apply {
                setPadding(Ui.dp(host, 6), Ui.dp(host, 18), Ui.dp(host, 6), Ui.dp(host, 24))
            })
        }
        if (tablet) {
            val pick = shown.firstOrNull { it.optString("key") == selected } ?: shown.firstOrNull()
            selected = pick?.optString("key")
            showDetailPane(pick)
            highlight()
        } else {
            // An open sheet for an ask that has gone (answered elsewhere) closes.
            val open = selected
            if (open != null && shown.none { it.optString("key") == open }) sheet?.dismiss()
        }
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
            col.addView(Ui.text(host, "${item.optString("emoji")} ${item.optString("workstream_name")}".trim(), 13f * scale, pal.muted, bold = true))
            col.addView(Ui.text(host, item.optString("ask"), 15f * scale, pal.ink).apply { setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4)) })
            col.addView(Ui.button(host, "Done", "outlined", R.drawable.ic_check, compact = true) { d.dismiss(); confirmDismiss(item) },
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
        addView(android.widget.ImageView(host).apply {
            setImageResource(R.drawable.ic_done_all)
            imageTintList = Ui.tint(pal.accent)
        }, LinearLayout.LayoutParams(Ui.dp(host, 48), Ui.dp(host, 48)))
        addView(Ui.text(host, "Nothing waiting on you", 18f * scale, pal.ink, bold = true).apply {
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 4))
        })
        addView(Ui.text(host, "New asks show up here and as a notification.", 14f * scale, pal.muted).apply { gravity = Gravity.CENTER })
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

    private fun card(item: JSONObject): View {
        val key = item.optString("key")
        val c = Ui.card(host, pal)
        val body = Ui.vbox(host, 16, 14)
        val top = Ui.hbox(host)
        val who = "${item.optString("emoji")} ${item.optString("workstream_name")}".trim()
        top.addView(Ui.text(host, who, 13f * scale, pal.muted, bold = true, maxLines = 1),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val age = item.optString("age")
        if (age.isNotBlank()) top.addView(Ui.text(host, age, 12f * scale, pal.muted))
        body.addView(top)
        body.addView(Ui.text(host, item.optString("ask"), 16f * scale, pal.ink, maxLines = 3).apply {
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 10)); setLineSpacing(0f, 1.15f)
        })
        body.addView(optionButtons(item, compact = true))
        c.addView(body)
        c.contentDescription = "${item.optString("workstream_name")}. ${item.optString("ask")}"
        c.setOnClickListener { open(item) }
        androidx.core.view.ViewCompat.replaceAccessibilityAction(c,
            androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK, "Open details", null)
        cards[key] = c
        return FrameLayout(host).apply {
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6))
            addView(c)
        }
    }

    private fun highlight() {
        cards.forEach { (k, v) ->
            (v as com.google.android.material.card.MaterialCardView).apply {
                strokeWidth = if (k == selected) Ui.dp(host, 2) else 0
                strokeColor = pal.accent
            }
        }
    }

    /** The option buttons: one per option (the lean filled), wrapping, plus Done on a follow-up step. */
    private fun optionButtons(item: JSONObject, compact: Boolean): View {
        val flow = Ui.FlowRow(host, Ui.dp(host, 8))
        val opts = item.optJSONArray("options") ?: JSONArray()
        for (i in 0 until opts.length()) {
            val o = opts.getJSONObject(i)
            val lean = o.optBoolean("lean") || (o.optBoolean("default") && (0 until opts.length()).none { opts.getJSONObject(it).optBoolean("lean") })
            val label = "${o.optString("letter")} · ${o.optString("label")}"
            val b = Ui.button(host, label, if (lean) "filled" else "outlined", compact = true) { confirmOption(item, o) }
            b.textSize = 14f * scale
            b.maxLines = 2
            if (compact) b.maxWidth = Ui.dp(host, 320)
            b.contentDescription = "Option ${o.optString("letter")}: ${o.optString("label")}" + if (lean) ", recommended" else ""
            flow.addView(b)
        }
        if (item.optBoolean("dismissable")) {
            flow.addView(Ui.button(host, "Done", if (opts.length() == 0) "filled" else "outlined", R.drawable.ic_check, compact = true) { confirmDismiss(item) })
            flow.addView(Ui.button(host, "Later", "text", R.drawable.ic_schedule, compact = true) { putOff(item) }.apply {
                contentDescription = "Later: keep it on the to-do list only"
            })
        }
        return flow
    }

    // --- detail --------------------------------------------------------------------------------------------------

    private fun open(item: JSONObject) {
        selected = item.optString("key")
        if (tablet) {
            showDetailPane(item)
            highlight()
            return
        }
        sheet?.dismiss()
        val d = BottomSheetDialog(host)
        // Room for the gesture bar: the sheet draws edge to edge.
        val scroll = ScrollView(host).apply { addView(detail(item)); setPadding(0, 0, 0, Ui.dp(host, 56)); clipToPadding = false }
        d.setContentView(scroll)
        d.behavior.peekHeight = (host.resources.displayMetrics.heightPixels * 0.7).toInt()
        sheet = d
        host.track(d) { if (sheet === d) { sheet = null; selected = null } }
        d.show()
    }

    private var detailFor: String? = null
    private val answerDrafts = mutableMapOf<String, String>()
    /** Images attached to a typed answer, per ask, kept while the sheet closes (rt-b7265fdc4a3d). */
    private val answerImages = HashMap<String, Attachments>()
    private val answerStrips = HashMap<String, () -> Unit>()

    /** Rebuilt only when the selected ask or its version changes, so a feed change from the other device never wipes
     *  a half-typed answer or the scroll (code review). */
    private fun showDetailPane(item: JSONObject?) {
        val id = item?.let { it.optString("key") + "@" + it.optString("version") }
        if (id != null && id == detailFor && detailPane.childCount > 0) return
        detailFor = id
        detailPane.removeAllViews()
        if (item == null) return
        detailPane.addView(ScrollView(host).apply { addView(detail(item)) })
    }

    private fun detail(item: JSONObject): View {
        val box = Ui.vbox(host, 24, 20)
        val who = "${item.optString("emoji")} ${item.optString("workstream_name")}".trim()
        box.addView(Ui.text(host, who, 13f * scale, pal.muted, bold = true).apply { contentDescription = item.optString("workstream_name") })
        val meta = item.optString("age")
        box.addView(Ui.text(host, item.optString("summary").ifBlank { item.optString("ask") }, 20f * scale, pal.ink, bold = true).apply {
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 4)); setLineSpacing(0f, 1.15f)
        })
        if (meta.isNotBlank()) box.addView(Ui.text(host, meta, 13f * scale, pal.muted))
        val context = item.optString("context")
        if (context.isNotBlank()) box.addView(md(context, 15f))
        val note = item.optString("note")
        if (note.isNotBlank()) box.addView(md(note, 14f).apply { setTextColor(pal.muted) })

        val opts = item.optJSONArray("options") ?: JSONArray()
        if (opts.length() > 0) box.addView(section("Options"))
        for (i in 0 until opts.length()) {
            val o = opts.getJSONObject(i)
            val c = Ui.card(host, pal).apply { setCardBackgroundColor(pal.cardHigh) }
            val col = Ui.vbox(host, 16, 12)
            val head = Ui.hbox(host)
            head.addView(Ui.text(host, "${o.optString("letter")} · ${o.optString("label")}", 16f * scale, pal.ink, bold = true),
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (o.optBoolean("lean")) head.addView(Ui.pill(host, "Lean", pal.accentContainer, pal.onAccentContainer).apply { contentDescription = "Recommended" })
            else if (o.optBoolean("default")) head.addView(Ui.pill(host, "Default", pal.accentContainer, pal.onAccentContainer))
            col.addView(head)
            val sentence = o.optString("sentence")
            if (sentence.isNotBlank() && sentence != o.optString("label")) col.addView(md(sentence, 15f))
            val effect = o.optString("effect")
            if (effect.isNotBlank()) col.addView(Ui.text(host, effect.replaceFirstChar { it.uppercase() }, 13f * scale, pal.muted).apply {
                setPadding(0, Ui.dp(host, 4), 0, 0)
            })
            col.addView(Ui.button(host, "Choose ${o.optString("letter")}", if (o.optBoolean("lean")) "filled" else "outlined", compact = true) {
                confirmOption(item, o)
            }.apply { textSize = 14f * scale }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 8)
                gravity = Gravity.END
            })
            c.addView(col)
            box.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 8)
            })
        }
        if (item.optBoolean("dismissable")) {
            box.addView(section("Done already?"))
            box.addView(Ui.button(host, "Mark this step done", "outlined", R.drawable.ic_check, compact = true) { confirmDismiss(item) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        // A reminder (1.3) takes Done or Snooze only; the laptop refuses a typed answer to one.
        if (item.optString("kind") != "reminder" && (item.optString("kind") != "followup" || opts.length() > 0)) {
            box.addView(section("Or answer in your own words"))
            val field = TextInputLayout(host, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply {
                hint = "Your answer"
            }
            val edit = TextInputEditText(field.context).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                minLines = 2
                maxLines = 6
            }
            field.addView(edit)
            val key = item.optString("key")
            edit.setText(answerDrafts[key] ?: "")   // what was typed before the sheet closed or the app went away
            edit.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { answerDrafts[key] = s?.toString() ?: "" }
            })
            box.addView(field)
            val att = answerImages.getOrPut(key) { Attachments(host) { answerStrips[key]?.invoke() } }
            val holder = android.widget.FrameLayout(host)
            answerStrips[key] = { holder.removeAllViews(); holder.addView(att.strip()) }
            answerStrips[key]?.invoke()
            box.addView(holder)
            val row = Ui.hbox(host).apply { setPadding(0, Ui.dp(host, 8), 0, 0) }
            row.addView(att.button().apply { iconTint = Ui.tint(pal.muted) })
            row.addView(Ui.button(host, "Send answer", "tonal", R.drawable.ic_send, compact = true) {
                val text = edit.text?.toString()?.trim() ?: ""
                if (text.isNotEmpty() || !att.isEmpty) confirmText(item, text, att)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = Ui.dp(host, 4)
            })
            box.addView(row)
        }
        return box
    }

    private fun section(text: String) = Ui.text(host, text, 13f * scale, pal.accent, bold = true).apply {
        setPadding(0, Ui.dp(host, 22), 0, Ui.dp(host, 4))
        isAccessibilityHeading = true
    }

    private fun md(text: String, sp: Float) = TextView(host).apply {
        this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
        textSize = sp * scale
        setTextColor(pal.ink)
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
        setPadding(0, Ui.dp(host, 10), 0, 0)
    }

    // --- sending -------------------------------------------------------------------------------------------------

    private fun confirmOption(item: JSONObject, o: JSONObject) {
        val who = item.optString("workstream_name")
        if (item.optString("kind") == "reminder") {   // Done or Snooze on a reminder: the to-do list, no worker
            confirm("${o.optString("label")}?", o.optString("sentence"), o.optString("label")) {
                send(item, JSONObject().put("letter", o.optString("letter")), "${o.optString("label")}…", "/api/inbox/answer")
            }
            return
        }
        val msg = "Sends to $who:\n\n${o.optString("reply")}" +
            (o.optString("effect").takeIf { it.isNotBlank() }?.let { "\n\nThen: $it" } ?: "")
        confirm("Choose ${o.optString("letter")} · ${o.optString("label")}?", msg, "Send") {
            send(item, JSONObject().put("letter", o.optString("letter")), "Sending to $who: ${o.optString("letter")} · ${o.optString("label")}", "/api/inbox/answer")
        }
    }

    private fun confirmText(item: JSONObject, text: String, att: Attachments) {
        val who = item.optString("workstream_name")
        val n = att.items.size
        val pics = if (n == 0) "" else "\n\n+ $n image${if (n > 1) "s" else ""}, saved on the laptop for the worker to read."
        confirm("Send your answer?", "Sends to $who:\n\n${text.ifBlank { "(the image)" }}$pics", "Send") {
            val key = item.optString("key")
            if (att.isEmpty) {
                answerDrafts.remove(key)
                send(item, JSONObject().put("text", text), "Sending your answer to $who", "/api/inbox/answer")
                return@confirm
            }
            // Images go up first; the answer then names them by id. A failed upload keeps the draft and the images.
            val images = att.items.toList()
            sheet?.dismiss()
            host.snack(frame, "Uploading ${images.size} image${if (images.size > 1) "s" else ""} for $who…", long = false)
            Thread {
                val result = try { Result.success(att.upload(images)) } catch (e: Exception) { Result.failure(e) }
                host.runOnUiThread {
                    result.onSuccess { ids ->
                        // The draft and its images stay until the laptop takes the answer: a refusal keeps both.
                        send(item, JSONObject().put("text", text).put("images", JSONArray(ids)),
                            "Sending your answer and ${ids.size} image${if (ids.size > 1) "s" else ""} to $who", "/api/inbox/answer") {
                            answerDrafts.remove(key)
                            answerImages.remove(key)?.clear()
                            answerStrips.remove(key)
                        }
                    }.onFailure { e ->
                        host.snack(frame, when (e) {
                            is Api.Unpaired -> "Not paired. Open the menu and pair again."
                            is Api.Failed -> e.message ?: "The image did not upload."
                            else -> "Not sent: cannot reach the laptop. Is Tailscale on?"
                        })
                    }
                }
            }.start()
        }
    }

    private fun confirmDismiss(item: JSONObject) {
        val who = item.optString("workstream_name")
        confirm("Mark this step done?", "Closes the step for $who. Nothing is sent to a worker.", "Mark done") {
            send(item, JSONObject(), "Closing the step for $who", "/api/inbox/dismiss")
        }
    }

    /** Later: the step leaves the cards for the quiet Later row at once; nothing closes and nothing is sent. */
    private fun putOff(item: JSONObject) {
        val key = item.optString("key")
        val body = JSONObject().put("key", key).put("version", item.optString("version"))
        sheet?.dismiss()
        deferred.add(key)
        if (selected == key) selected = null
        last?.let { render(it) }
        Thread {
            val code = try { host.api.postJson("/api/inbox/later", body, timeoutS = 20).first } catch (e: Exception) { 0 }
            host.runOnUiThread {
                if (code !in 200..299) {
                    deferred.remove(key)
                    last?.let { render(it) }
                    host.snack(frame, if (code == 0) "Could not reach the laptop. The step is still here." else "That step changed. Look again.")
                }
                poller.now()
            }
        }.start()
    }

    private fun confirm(title: String, message: String, yes: String, action: () -> Unit) {
        host.track(MaterialAlertDialogBuilder(host)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show())
    }

    private fun send(item: JSONObject, body: JSONObject, line: String, path: String, accepted: (() -> Unit)? = null) {
        val key = item.optString("key")
        val clientId = java.util.UUID.randomUUID().toString().replace("-", "")
        body.put("key", key).put("version", item.optString("version")).put("client_id", clientId)
        frame.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        sheet?.dismiss()
        val mark = Pending(line, clientId)
        pending[key] = mark
        mine[clientId] = System.currentTimeMillis()
        if (selected == key) selected = null
        last?.let { render(it) }
        Thread {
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
                    code = -1; why = "Not paired. Open the menu and pair again."
                } catch (e: Exception) {
                    code = 0
                }
                if (code == 0) lost = true
                val unknown = code == 0 || (lost && code >= 500)
                if (!unknown || attempt == waits.size) break
                host.runOnUiThread { mark.checking = true; last?.let { render(it) } }
                try { Thread.sleep(waits[attempt]) } catch (e: InterruptedException) { }
            }
            host.runOnUiThread {
                mark.checking = false
                when {
                    code == 202 -> {
                        accepted?.invoke()
                        mark.accepted = true
                        mine[json.optString("id")] = System.currentTimeMillis()
                        last?.let { render(it) }
                    }
                    // The laptop's own answer row already showed up: that is the outcome, no extra line.
                    mark.clientId in jobClients -> accepted?.invoke()
                    code == 0 || (lost && code >= 500) -> {
                        if (pending[key] === mark) pending.remove(key)
                        last?.let { render(it) }
                        host.snack(frame, "Not confirmed: the laptop did not answer for a minute. Check CoS before sending again.")
                    }
                    else -> {
                        if (pending[key] === mark) pending.remove(key)
                        last?.let { render(it) }
                        host.snack(frame, json.optString("text").ifBlank { why.ifBlank { "Not sent (HTTP $code)." } })
                    }
                }
                poller.now()
            }
        }.start()
    }
}
