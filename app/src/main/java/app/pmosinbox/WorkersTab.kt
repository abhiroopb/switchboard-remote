package app.pmosinbox

import android.graphics.Typeface
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import org.json.JSONObject

/**
 * Every live wmux sidebar tab: emoji and name, Running / Idle / Waiting on you, the activity line, the task summary
 * and its age. Pull to refresh; live over a held request (/api/workers?v=&wait=25). Tap a worker for its latest
 * report and recent visible messages, read only.
 */
class WorkersTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val frame = FrameLayout(host)
    private val swipe = SwipeRefreshLayout(host)
    private val list = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private val note = TextView(host)
    override val view: View get() = frame

    @Volatile private var active = false
    @Volatile private var gen = 0
    private var version = ""
    private var detailRef: String? = null
    private var last: JSONObject? = null

    init {
        val scroll = ScrollView(host)
        val col = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        note.apply { textSize = 13f; setTextColor(pal.muted); setPadding(host.dp(16), host.dp(6), host.dp(16), host.dp(2)) }
        col.addView(note)
        list.setPadding(host.dp(10), host.dp(4), host.dp(10), host.dp(16))
        col.addView(list)
        scroll.addView(col)
        swipe.addView(scroll)
        swipe.setOnRefreshListener { restart() }
        frame.addView(swipe)
    }

    override fun shown() {
        if (active) return
        active = true
        restart()
    }

    override fun hidden() {
        active = false
        gen++
    }

    override fun textSizeChanged() {
        last?.let { render(it) }
    }

    /** Back closes an open worker first. */
    fun back(): Boolean {
        if (detailRef == null) return false
        closeDetail()
        return true
    }

    private fun restart() {
        version = ""
        gen++
        val g = gen
        if (active) Thread({ loop(g) }, "workers-poll").start()
    }

    private fun loop(g: Int) {
        var backoff = 3_000L
        while (active && g == gen) {
            try {
                val wait = if (version.isEmpty()) 0 else 25
                val json = host.api.getJson("/api/workers?v=$version&wait=$wait")
                if (g != gen) return
                backoff = 3_000L
                val v = json.optString("version")
                host.runOnUiThread { swipe.isRefreshing = false }
                if (v != version) {
                    version = v
                    host.runOnUiThread { if (active && g == gen) render(json) }
                } else {
                    pause(1_500)   // the laptop answered early with nothing new
                }
            } catch (e: Api.Unpaired) {
                host.runOnUiThread { swipe.isRefreshing = false; note.text = "Not paired. Open the menu and pair again." }
                pause(30_000)
            } catch (e: Exception) {
                host.runOnUiThread {
                    swipe.isRefreshing = false
                    note.text = "Cannot reach the laptop. Is Tailscale on? (${e.javaClass.simpleName})"
                }
                pause(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun pause(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }

    private fun render(json: JSONObject) {
        last = json
        val rows = json.optJSONArray("workers") ?: return
        val running = (0 until rows.length()).count { rows.getJSONObject(it).optString("state") == "working" }
        val waiting = (0 until rows.length()).count { rows.getJSONObject(it).optString("state") == "blocked" }
        note.text = "${rows.length()} tabs · $running running · $waiting waiting on you · pull down to refresh"
        list.removeAllViews()
        for (i in 0 until rows.length()) list.addView(row(rows.getJSONObject(i)))
    }

    private fun row(w: JSONObject): View {
        val scale = host.prefs.textPercent / 100f
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(host.dp(14), host.dp(10), host.dp(14), host.dp(10))
            background = pal.rounded(pal.card, host.dp(12).toFloat(), host.dp(1), pal.line)
            isClickable = true
            setOnClickListener { openDetail(w.optString("ref"), "${w.optString("emoji")} ${w.optString("name")}".trim()) }
        }
        card.addView(TextView(host).apply {
            text = "${w.optString("emoji")} ${w.optString("name")}".trim() + if (w.optBoolean("is_cos")) "  (CoS)" else ""
            textSize = 17f * scale
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(pal.ink)
        })
        val bits = listOf(w.optString("state_label"), w.optString("activity").takeIf { it != w.optString("state_label") },
            w.optString("age")).filter { !it.isNullOrBlank() }
        card.addView(TextView(host).apply {
            text = "● " + bits.joinToString(" · ")
            textSize = 14f * scale
            setTextColor(pal.stateColor(w.optString("state")))
            setPadding(0, host.dp(2), 0, host.dp(2))
        })
        val reason = w.optString("blocked_reason")
        if (reason.isNotBlank()) card.addView(TextView(host).apply {
            text = reason; textSize = 14f * scale; setTextColor(pal.waiting)
        })
        val summary = w.optString("summary")
        if (summary.isNotBlank()) card.addView(TextView(host).apply {
            text = summary
            textSize = 14f * scale
            setTextColor(pal.muted)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        })
        val wrap = LinearLayout(host).apply { setPadding(0, host.dp(5), 0, host.dp(5)) }
        wrap.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return wrap
    }

    private fun openDetail(ref: String, title: String) {
        detailRef = ref
        val page = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val top = LinearLayout(host).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(Button(host, null, android.R.attr.borderlessButtonStyle).apply {
            text = "‹ Workers"; setOnClickListener { closeDetail() }
        })
        top.addView(TextView(host).apply {
            text = title; textSize = 17f; setTypeface(typeface, Typeface.BOLD); setTextColor(pal.ink)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        page.addView(top)
        val body = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL; setPadding(host.dp(12), 0, host.dp(12), host.dp(24)) }
        body.addView(TextView(host).apply { text = "Loading…"; setTextColor(pal.muted) })
        val scroll = ScrollView(host).apply { addView(body) }
        page.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        frame.addView(page)
        Thread {
            val result = try { host.api.getJson("/api/worker?ref=" + java.net.URLEncoder.encode(ref, "UTF-8")) } catch (e: Exception) { null }
            host.runOnUiThread {
                if (detailRef != ref) return@runOnUiThread
                body.removeAllViews()
                if (result == null) {
                    body.addView(TextView(host).apply { text = "This tab could not be read. It may have closed."; setTextColor(pal.muted) })
                    return@runOnUiThread
                }
                val status = result.optString("status")
                if (status.isNotBlank()) body.addView(label("Task: $status"))
                val report = result.optString("report")
                if (report.isNotBlank()) {
                    body.addView(label("Latest report"))
                    body.addView(card(report, pal.report))
                }
                val msgs = result.optJSONArray("messages")
                if (msgs != null && msgs.length() > 0) {
                    body.addView(label("Recent messages"))
                    for (i in msgs.length() - 1 downTo 0) body.addView(card(msgs.getJSONObject(i).optString("text"), pal.card))
                } else if (report.isBlank()) {
                    body.addView(TextView(host).apply { text = "Nothing visible yet."; setTextColor(pal.muted) })
                }
            }
        }.start()
    }

    private fun label(text: String) = TextView(host).apply {
        this.text = text; textSize = 13f; setTextColor(pal.muted); setPadding(host.dp(4), host.dp(14), 0, host.dp(4))
    }

    private fun card(text: String, bg: Int) = TextView(host).apply {
        this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
        textSize = 15f * host.prefs.textPercent / 100f
        setTextColor(pal.ink)
        setLineSpacing(0f, 1.15f)
        setTextIsSelectable(true)
        movementMethod = LinkMovementMethod.getInstance()
        setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(9))
        background = pal.rounded(bg, host.dp(12).toFloat(), host.dp(1), pal.line)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = host.dp(6)
        }
    }

    private fun closeDetail() {
        detailRef = null
        while (frame.childCount > 1) frame.removeViewAt(frame.childCount - 1)
    }
}
