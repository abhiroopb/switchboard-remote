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
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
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
 */
class WorkersTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val tablet = Ui.twoPane(host)
    private val frame = FrameLayout(host)
    private val swipe = SwipeRefreshLayout(host)
    private val list = Ui.vbox(host, 12, 4)
    private val note = Ui.text(host, "", 13f, pal.muted)
    private val detailPane = FrameLayout(host)
    override val view: View get() = frame

    private var last: JSONObject? = null
    private var detailRef: String? = null
    private var phoneDetail: View? = null
    private val cards = HashMap<String, MaterialCardView>()
    /** A brief the laptop did not start, kept for the next sheet so nothing typed is lost. */
    private var draft = ""
    /** Images for the new worker's brief, kept with the draft while the sheet closes (rt-b7265fdc4a3d). */
    private var draftStrip: (() -> Unit)? = null
    private val draftImages by lazy { Attachments(host) { draftStrip?.invoke() } }

    private val poller = Poller(host, "workers-poll", "/api/workers", { render(it) }, { swipe.isRefreshing = false; note.text = it })

    init {
        val col = Ui.vbox(host)
        note.setPadding(Ui.dp(host, 18), Ui.dp(host, 8), Ui.dp(host, 18), Ui.dp(host, 2))
        note.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        col.addView(note)
        list.setPadding(Ui.dp(host, 12), Ui.dp(host, 4), Ui.dp(host, 12), Ui.dp(host, 96))   // room for the + button
        col.addView(list)
        swipe.addView(ScrollView(host).apply { addView(col) })
        swipe.setOnRefreshListener { poller.now() }
        swipe.setColorSchemeColors(pal.accent)
        val listSide = FrameLayout(host)
        listSide.addView(swipe)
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

    override fun shown() = poller.start()
    override fun hidden() = poller.stop()
    override fun textSizeChanged() { last?.let { render(it) } }

    /** Back closes an open worker first (phone). */
    fun back(): Boolean {
        val d = phoneDetail ?: return false
        frame.removeView(d)
        phoneDetail = null
        detailRef = null
        return true
    }

    private val scale get() = host.prefs.textPercent / 100f

    private fun render(json: JSONObject) {
        last = json
        swipe.isRefreshing = false
        val rows = json.optJSONArray("workers") ?: JSONArray()
        val launches = json.optJSONArray("launches") ?: JSONArray()
        val running = (0 until rows.length()).count { rows.getJSONObject(it).optString("state") == "working" }
        val waiting = (0 until rows.length()).count { rows.getJSONObject(it).optString("state") == "blocked" }
        note.text = "${rows.length()} tabs · $running running · $waiting waiting on you"
        list.removeAllViews()
        cards.clear()
        for (i in 0 until launches.length()) list.addView(launchRow(launches.getJSONObject(i)))
        for (i in 0 until rows.length()) list.addView(row(rows.getJSONObject(i)))
        highlight()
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
        c.setOnClickListener { openDetail(ref, title) }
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

    private fun openDetail(ref: String, title: String) {
        detailRef = ref
        val body = Ui.vbox(host, 20, 12)
        body.addView(Ui.text(host, "Loading…", 15f, pal.muted))
        val scroll = ScrollView(host).apply { addView(body) }
        if (tablet) {
            highlight()
            detailPane.removeAllViews()
            val page = Ui.vbox(host)
            page.addView(Ui.text(host, title, 20f, pal.ink, bold = true, maxLines = 2).apply { setPadding(Ui.dp(host, 20), Ui.dp(host, 16), Ui.dp(host, 20), 0) })
            page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            detailPane.addView(page)
        } else {
            phoneDetail?.let { frame.removeView(it) }
            val page = Ui.vbox(host).apply { setBackgroundColor(pal.bg); isClickable = true }
            val top = Ui.hbox(host).apply { setPadding(Ui.dp(host, 4), 0, Ui.dp(host, 12), 0) }
            top.addView(Ui.iconButton(host, R.drawable.ic_back, "Back to workers") { back() })
            top.addView(Ui.text(host, title, 18f, pal.ink, bold = true, maxLines = 1), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            page.addView(top)
            page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            frame.addView(Ui.column(page, 820).apply { setBackgroundColor(pal.bg) })
            phoneDetail = frame.getChildAt(frame.childCount - 1)
        }
        Thread {
            val result = try { host.api.getJson("/api/worker?ref=" + java.net.URLEncoder.encode(ref, "UTF-8")) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (detailRef != ref) return@runOnUiThread
                body.removeAllViews()
                if (result == null) {
                    body.addView(Ui.text(host, "This tab could not be read. It may have closed.", 15f, pal.muted))
                    return@runOnUiThread
                }
                val status = result.optString("status")
                if (status.isNotBlank()) body.addView(Ui.text(host, status, 14f * scale, pal.muted).apply { setPadding(0, Ui.dp(host, 4), 0, 0) })
                val report = result.optString("report")
                if (report.isNotBlank()) {
                    body.addView(section("Latest report"))
                    body.addView(block(report, pal.report))
                }
                val msgs = result.optJSONArray("messages")
                if (msgs != null && msgs.length() > 0) {
                    body.addView(section("Recent messages"))
                    for (i in msgs.length() - 1 downTo 0) body.addView(block(msgs.getJSONObject(i).optString("text"), pal.card))
                } else if (report.isBlank()) {
                    body.addView(Ui.text(host, "Nothing visible yet.", 15f, pal.muted))
                }
            }
        }.start()
    }

    private fun section(text: String) = Ui.text(host, text, 13f * scale, pal.accent, bold = true).apply {
        setPadding(0, Ui.dp(host, 18), 0, Ui.dp(host, 4))
        isAccessibilityHeading = true
    }

    private fun block(text: String, bg: Int) = TextView(host).apply {
        this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
        textSize = 15f * scale
        setTextColor(pal.ink)
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
        setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
        background = pal.rounded(bg, Ui.dpf(host, 14f))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(host, 6) }
    }

    // --- new worker ----------------------------------------------------------------------------------------------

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
        // Images go with the brief (rt-b7265fdc4a3d): the worker gets one line per image naming its path on the laptop.
        val holder = android.widget.FrameLayout(host)
        draftStrip = { holder.removeAllViews(); holder.addView(draftImages.strip()) }
        draftStrip?.invoke()
        box.addView(holder)
        val slugs = mutableListOf("")
        val labels = mutableListOf("Auto (the router picks)")
        pick.setAdapter(ArrayAdapter(host, android.R.layout.simple_list_item_1, labels))
        var chosen = 0
        pick.setOnItemClickListener { _, _, pos, _ -> chosen = pos }
        Thread {
            val got = try { host.api.getJson("/api/workstreams", 20) } catch (e: Exception) { null }
            host.runOnUiThread {
                val arr = got?.optJSONArray("workstreams") ?: return@runOnUiThread
                for (i in 0 until arr.length()) {
                    val w = arr.getJSONObject(i)
                    slugs.add(w.optString("slug"))
                    labels.add("${w.optString("emoji")} ${w.optString("name")}".trim())
                }
                pick.setAdapter(ArrayAdapter(host, android.R.layout.simple_list_item_1, labels))
            }
        }.start()
        val actions = Ui.hbox(host).apply { gravity = Gravity.END; setPadding(0, Ui.dp(host, 16), 0, 0) }
        actions.addView(draftImages.button().apply { iconTint = Ui.tint(pal.muted) })
        actions.addView(android.widget.Space(host), LinearLayout.LayoutParams(0, 1, 1f))
        actions.addView(Ui.button(host, "Cancel", "text", compact = true) { d.dismiss() })
        actions.addView(Ui.button(host, "Start", "filled", R.drawable.ic_add, compact = true) {
            val text = brief.text?.toString()?.trim() ?: ""
            if (text.isEmpty()) { briefLayout.error = "Write what the worker should do."; return@button }
            if (text.length > 4000) { briefLayout.error = "Keep it under 4,000 characters."; return@button }
            val slug = slugs.getOrElse(chosen) { "" }
            val where = if (slug.isEmpty()) "the workstream the router picks" else labels[chosen]
            val n = draftImages.items.size
            val pics = if (n == 0) "" else "\n\n+ $n image${if (n > 1) "s" else ""}"
            host.track(MaterialAlertDialogBuilder(host)
                .setTitle("Start this worker?")
                .setMessage("In $where:\n\n${text.take(600)}${if (text.length > 600) "…" else ""}$pics")
                .setPositiveButton("Start") { _, _ -> started = true; d.dismiss(); launch(text, slug) }
                .setNegativeButton("Edit", null)
                .show())
        }.apply { (layoutParams as? LinearLayout.LayoutParams)?.marginStart = Ui.dp(host, 8) })
        box.addView(actions)
        d.setContentView(ScrollView(host).apply { addView(box); setPadding(0, 0, 0, Ui.dp(host, 40)); clipToPadding = false })
        d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        d.behavior.skipCollapsed = true
        host.track(d) { if (!started) draft = brief.text?.toString() ?: "" }   // a dismissed sheet keeps what was typed
        d.show()
        brief.requestFocus()
    }

    private fun launch(brief: String, slug: String) {
        frame.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        val images = draftImages.items.toList()
        Thread {
            val (code, json) = try {
                val ids = draftImages.upload(images)   // each image once, even when the start is retried
                val body = JSONObject().put("brief", brief).put("workstream", slug)
                if (ids.isNotEmpty()) body.put("images", org.json.JSONArray(ids))
                host.api.postJson("/api/workers/new", body, 20)
            } catch (e: Api.Failed) {
                0 to JSONObject().put("text", e.message ?: "The image did not upload.")
            } catch (e: Exception) {
                0 to JSONObject().put("text", "Not started: cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                if (code == 202) draftImages.clear()
                draft = if (code == 202) "" else brief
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
}
