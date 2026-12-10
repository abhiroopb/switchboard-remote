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
    /** Answers sent from this device: key to the line shown while it goes through. */
    private val pending = LinkedHashMap<String, String>()
    /** Server answer jobs this device started, so their "Sent" line shows for a minute. */
    private val mine = HashMap<String, Long>()
    private var sheet: BottomSheetDialog? = null

    private val poller = Poller(host, "inbox-poll", "/api/inbox", { render(it) }, { problem = it; renderProblem() })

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

    private fun render(json: JSONObject) {
        last = json
        problem = ""
        swipe.isRefreshing = false
        val live = items(json)
        val liveKeys = live.map { it.optString("key") }.toSet()
        // A local "sending" line stays until the laptop's own answer row takes over or the ask has gone.
        val jobs = json.optJSONArray("answers") ?: JSONArray()
        val jobKeys = (0 until jobs.length()).map { jobs.getJSONObject(it).optString("key") }.toSet()
        pending.keys.retainAll { it in liveKeys && it !in jobKeys }
        list.removeAllViews()
        cards.clear()
        host.setBadge(MainActivity.TAB_INBOX, live.size)

        // Answers in flight or just sent from here: one quiet line each.
        val now = System.currentTimeMillis()
        mine.entries.removeAll { now - it.value > 60_000 }
        for (i in 0 until jobs.length()) {
            val j = jobs.getJSONObject(i)
            val state = j.optString("state")
            if (state == "sending" || state == "failed" || (state == "sent" && j.optString("id") in mine)) {
                list.addView(statusLine(j.optString("text"), state))
            }
        }
        pending.values.forEach { list.addView(statusLine(it, "sending")) }

        val shown = live.filter { it.optString("key") !in pending }
        if (shown.isEmpty()) {
            list.addView(empty())
        } else {
            shown.forEach { list.addView(card(it)) }
        }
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
        if (last == null) {
            list.removeAllViews()
            list.addView(Ui.text(host, problem, 15f, pal.muted).apply { setPadding(Ui.dp(host, 6), Ui.dp(host, 16), 0, 0) })
        } else {
            host.snack(frame, problem, long = false)
        }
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
        if (item.optString("kind") != "followup" || opts.length() > 0) {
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
            box.addView(Ui.button(host, "Send answer", "tonal", R.drawable.ic_send, compact = true) {
                val text = edit.text?.toString()?.trim() ?: ""
                if (text.isNotEmpty()) confirmText(item, text)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(host, 8)
            })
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
        val msg = "Sends to $who:\n\n${o.optString("reply")}" +
            (o.optString("effect").takeIf { it.isNotBlank() }?.let { "\n\nThen: $it" } ?: "")
        confirm("Choose ${o.optString("letter")} · ${o.optString("label")}?", msg, "Send") {
            send(item, JSONObject().put("letter", o.optString("letter")), "Sending to $who: ${o.optString("letter")} · ${o.optString("label")}", "/api/inbox/answer")
        }
    }

    private fun confirmText(item: JSONObject, text: String) {
        val who = item.optString("workstream_name")
        confirm("Send your answer?", "Sends to $who:\n\n$text", "Send") {
            answerDrafts.remove(item.optString("key"))
            send(item, JSONObject().put("text", text), "Sending your answer to $who", "/api/inbox/answer")
        }
    }

    private fun confirmDismiss(item: JSONObject) {
        val who = item.optString("workstream_name")
        confirm("Mark this step done?", "Closes the step for $who. Nothing is sent to a worker.", "Mark done") {
            send(item, JSONObject(), "Closing the step for $who", "/api/inbox/dismiss")
        }
    }

    private fun confirm(title: String, message: String, yes: String, action: () -> Unit) {
        host.track(MaterialAlertDialogBuilder(host)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(yes) { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show())
    }

    private fun send(item: JSONObject, body: JSONObject, line: String, path: String) {
        val key = item.optString("key")
        body.put("key", key).put("version", item.optString("version"))
        frame.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        sheet?.dismiss()
        pending[key] = line
        if (selected == key) selected = null
        last?.let { render(it) }
        Thread {
            val (code, json, why) = try {
                val (c, j) = host.api.postJson(path, body)
                Triple(c, j, "")
            } catch (e: Api.Unpaired) {
                Triple(0, JSONObject(), "Not paired. Open the menu and pair again.")
            } catch (e: Exception) {
                Triple(0, JSONObject(), "Not sent: cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                if (code == 202) {
                    mine[json.optString("id")] = System.currentTimeMillis()
                } else {
                    pending.remove(key)
                    val text = json.optString("text").ifBlank { why.ifBlank { "Not sent (HTTP $code)." } }
                    host.snack(frame, text)
                }
                poller.now()
            }
        }.start()
    }
}
