package app.pmosinbox

import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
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
    onSend: (ChatView, String, List<Attachments.Item>) -> Unit,
) {
    private val pal = Palette(host)
    private val status = TextView(host)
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
    private val content = Ui.vbox(host, 12, 4)
    private val scroll = ScrollView(host)
    val composer = Composer(host, composerHint, draftKey) { text, images -> onSend(this, text, images) }
    val view: View

    var last: JSONObject? = null
        private set
    private val shown = mutableListOf<ChatLogic.Entry>()
    private var hasOlder = false
    private var loadingOlder = false
    /** The owner paged back in this session: keep every turn (the cap would drop what he just loaded). */
    private var loadedOlder = false
    private var scrollToEnd = true
    /** Builds the tail views (set by the owner of this view). */
    var tailViews: () -> List<View> = { emptyList() }
    /** Called with each fresh feed before it is drawn (CoS uses it to move its local messages along). */
    var onFeed: (JSONObject) -> Unit = {}
    /** 1.5.4 (rt-97a6f5354f6b): a long-press on one of your own turns (CoS: Delete, Send again, Copy). Null keeps the
     *  plain text selection. */
    var onOwnLongPress: ((JSONObject, View) -> Unit)? = null

    private var gone = false

    private val poller = Poller(host, "chat-poll", feedPath, { render(it, cached = false) }, { problem(it) },
        if (goneText == null) null else ({ markGone() }))

    init {
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        if (header != null) root.addView(header)
        status.apply {
            textSize = 13f
            setTextColor(pal.muted)
            setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 6))
            text = "$name · Connecting…"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        content.addView(olderRow)
        content.addView(list)
        content.addView(tail)
        content.addView(typing)
        buildTyping()
        scroll.addView(content)
        scroll.isFillViewport = true
        // Focus never moves into the bubbles on a refresh: the field keeps it and the keyboard stays up.
        scroll.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        scroll.setOnScrollChangeListener { _, _, y, _, _ -> if (y < Ui.dp(host, 48)) loadOlder() }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(composer.view)
        view = Ui.column(root, 820)
        cacheFile?.let { readCache(it) }?.let { render(it, cached = true) }
    }

    fun start() { if (!gone) poller.start() }
    fun stop() = poller.stop()
    fun now() = poller.now()

    private val scale get() = host.prefs.textPercent / 100f

    fun textSizeChanged() {
        shown.clear()
        list.removeAllViews()
        last?.let { render(it, cached = false) }
    }

    /** The tab closed: say so once, stop polling, hide the composer. */
    private fun markGone() {
        gone = true
        showTyping(null)
        poller.stop()
        status.text = goneText
        status.setTextColor(pal.muted)
        composer.setVisible(false)
        tail.removeAllViews()
        tail.addView(Ui.text(host, goneText ?: "", 15f, pal.muted).apply { setPadding(Ui.dp(host, 8), Ui.dp(host, 16), 0, 0) })
    }

    private fun problem(text: String) {
        status.text = "$name · $text"
        status.setTextColor(pal.muted)
    }

    // --- drawing -------------------------------------------------------------------------------------------------

    private fun entries(turns: JSONArray): List<ChatLogic.Entry> = (0 until turns.length()).map {
        val t = turns.getJSONObject(it)
        ChatLogic.Entry(t.optString("id"), (t.optString("text") + "|" + t.optString("role") + "|" + t.optJSONArray("images") +
            "|" + t.optString("pending")).hashCode())
    }

    private fun render(json: JSONObject, cached: Boolean) {
        if (!cached) onFeed(json)
        last = json
        val st = json.optJSONObject("status")
        val word = if (cached) null else ChatLogic.typingWord(st?.optString("typing").orEmpty(), st?.optString("activity").orEmpty())
        status.text = if (word != null) "$name is $word…"
            else ChatLogic.statusLine(name, st?.optString("state") ?: "", st?.optString("label") ?: "") + if (cached) " · Updating…" else ""
        status.setTextColor(if (cached) pal.muted else pal.stateColor(st?.optString("state") ?: ""))
        val turns = json.optJSONArray("turns") ?: JSONArray()
        val fresh = entries(turns)
        val atBottom = !scroll.canScrollVertically(1)
        when (val plan = ChatLogic.plan(shown, fresh)) {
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
        refreshTail()
        showTyping(word)
        showOlderRow()
        if (cacheFile != null && !cached) writeCache(cacheFile, json)
        if (atBottom || scrollToEnd) toEnd()
        scrollToEnd = false
    }

    /** Rebuilds only the tail (messages on their way); never the turns. */
    fun refreshTail() {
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
                add.reversed().forEach { i ->
                    list.addView(turnView(turns.getJSONObject(i)), 0)
                    shown.add(0, older[i])
                }
                hasOlder = got.optBoolean("has_older") && add.isNotEmpty()
                if (add.isNotEmpty()) loadedOlder = true
                atStart = !hasOlder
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
            onLong = onOwnLongPress?.takeIf { t.optString("role") == "user" }?.let { f -> { v: View -> f(t, v) } })
    }

    fun ids(o: JSONObject): List<String> {
        val a = o.optJSONArray("images") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    }

    private fun activityLine(text: String): View = Ui.hbox(host).apply {
        setPadding(Ui.dp(host, 10), Ui.dp(host, 4), Ui.dp(host, 10), Ui.dp(host, 4))
        addView(ImageView(host).apply { setImageResource(R.drawable.ic_terminal); imageTintList = Ui.tint(pal.muted) },
            LinearLayout.LayoutParams(Ui.dp(host, 14), Ui.dp(host, 14)))
        addView(Ui.text(host, text, 12f * scale, pal.muted, maxLines = 2).apply { setPadding(Ui.dp(host, 6), 0, 0, 0) })
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = text
    }

    /** A report or callback: a compact card, folded to a few lines with a tap to expand. */
    private fun reportCard(text: String, at: String): View {
        val wrap = Ui.vbox(host).apply { setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 2)) }
        wrap.addView(Ui.text(host, listOf("Report", at).filter { it.isNotEmpty() }.joinToString(" · "), 12f * scale, pal.muted).apply {
            setPadding(Ui.dp(host, 8), 0, Ui.dp(host, 8), Ui.dp(host, 3))
        })
        val body = md(text, 14f, pal.ink).apply {
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            background = pal.rounded(pal.report, Ui.dpf(host, 14f))
            maxLines = 6
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        body.setOnClickListener { body.maxLines = if (body.maxLines == 6) Int.MAX_VALUE else 6 }
        body.contentDescription = null
        wrap.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = Ui.dp(host, 12)
        })
        return wrap
    }

    fun bubble(role: String, text: String, at: String, note: String, images: List<String> = emptyList(),
               local: List<Attachments.Item> = emptyList(), sending: Boolean = false, caption: String = "",
               onLong: ((View) -> Unit)? = null): View {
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
        val body = md(text, 16f, if (mine) pal.mineInk else pal.ink).apply {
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
        return wrap
    }

    private fun md(text: String, sp: Float, color: Int) = TextView(host).apply {
        this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
        textSize = sp * scale
        setTextColor(color)
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
    }

    fun time(at: String): String = try {
        DateTimeFormatter.ofPattern("h:mm a").withZone(ZoneId.systemDefault()).format(Instant.parse(at))
    } catch (e: Exception) { "" }

    // --- cache (app private storage; backups and device transfer are off for the whole app) ------------------------

    private fun readCache(name: String): JSONObject? = try {
        File(host.filesDir, name).takeIf { it.isFile }?.readText()?.let { JSONObject(it) }
    } catch (e: Exception) { null }

    private var cachedVersion = ""

    private fun writeCache(name: String, json: JSONObject) {
        val v = json.optString("version")
        if (v == cachedVersion) return
        cachedVersion = v
        val text = json.toString()
        Thread {
            try {
                val tmp = File(host.filesDir, "$name.tmp")
                tmp.writeText(text)
                tmp.renameTo(File(host.filesDir, name))
            } catch (e: Exception) {
            }
        }.start()
    }
}
