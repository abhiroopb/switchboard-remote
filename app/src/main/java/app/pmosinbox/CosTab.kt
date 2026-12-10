package app.pmosinbox

import android.graphics.Typeface
import android.text.InputType
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The CoS chat: CoS's replies and Abhi's messages as formatted text, newest at the bottom, live over a held request
 * (/api/cos?v=&wait=25). A normal text box with the phone keyboard; Send goes to /api/cos/send, which types it into
 * the CoS tab through the inject guard, or queues it ("queued, CoS is busy") until CoS is free.
 */
class CosTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val status = TextView(host)
    private val list = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(host)
    private val box = EditText(host)
    private val send = Button(host)
    override val view: View

    @Volatile private var active = false
    @Volatile private var gen = 0
    private var poller: Thread? = null
    private var version = ""
    private var lastKey = ""
    private var sending = false

    init {
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        status.apply {
            textSize = 13f
            setTextColor(pal.muted)
            setPadding(host.dp(16), host.dp(6), host.dp(16), host.dp(6))
            text = "CoS: connecting…"
        }
        root.addView(status)
        list.setPadding(host.dp(10), host.dp(4), host.dp(10), host.dp(12))
        scroll.addView(list)
        scroll.isFillViewport = true
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = LinearLayout(host).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(host.dp(8), host.dp(6), host.dp(8), host.dp(8))
            background = pal.rounded(pal.card, 0f)
        }
        box.apply {
            hint = "Message CoS"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            maxLines = 6
            minLines = 1
            textSize = 16f
            background = pal.rounded(pal.bg, host.dp(18).toFloat(), host.dp(1), pal.line)
            setPadding(host.dp(14), host.dp(10), host.dp(14), host.dp(10))
        }
        bar.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        send.apply {
            text = "Send"
            setOnClickListener { doSend() }
        }
        bar.addView(send)
        root.addView(bar)
        view = root
    }

    override fun shown() {
        if (active) return
        active = true
        restart()
    }

    override fun hidden() {
        active = false
        gen++
        poller?.interrupt()
        poller = null
    }

    override fun textSizeChanged() {
        lastKey = ""
        restart()
    }

    /** A fresh poll now. An older poll thread may still sit in a blocking read; its generation retires it. */
    private fun restart() {
        version = ""
        gen++
        poller?.interrupt()
        val g = gen
        if (active) poller = Thread({ loop(g) }, "cos-poll").also { it.start() }
    }

    private fun loop(g: Int) {
        var backoff = 3_000L
        while (active && g == gen) {
            try {
                val wait = if (version.isEmpty()) 0 else 25
                val json = host.api.getJson("/api/cos?v=$version&wait=$wait")
                backoff = 3_000L
                val v = json.optString("version")
                if (g != gen) return
                if (v != version) {
                    version = v
                    host.runOnUiThread { if (active && g == gen) render(json) }
                } else {
                    sleep(1_500)   // the laptop answered early with nothing new (its long-poll slots were full)
                }
            } catch (e: InterruptedException) {
                return
            } catch (e: Api.Unpaired) {
                host.runOnUiThread { status.text = "Not paired. Open the menu and pair again." }
                sleep(30_000)
            } catch (e: Exception) {
                host.runOnUiThread { status.text = "CoS: cannot reach the laptop. Is Tailscale on? (${e.javaClass.simpleName})" }
                sleep(backoff)
                backoff = (backoff * 2).coerceAtMost(60_000L)
            }
        }
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { }
    }

    private fun render(json: JSONObject) {
        val st = json.optJSONObject("status")
        val label = st?.optString("label") ?: "unknown"
        status.text = "CoS is $label"
        status.setTextColor(pal.stateColor(st?.optString("state") ?: ""))
        val turns = json.optJSONArray("turns")
        val outbox = json.optJSONArray("outbox")
        val last = turns?.optJSONObject(turns.length() - 1)
        // The last turn's text is part of the key: a reply that grows under the same message id must re-render.
        val key = "${turns?.length()}:${last?.optString("id")}:${last?.optString("text")?.hashCode()}:${outbox?.toString()?.hashCode()}"
        if (key == lastKey) return
        lastKey = key
        val atBottom = !scroll.canScrollVertically(1)
        list.removeAllViews()
        if (turns != null) {
            for (i in 0 until turns.length()) {
                val t = turns.getJSONObject(i)
                list.addView(bubble(t.optString("role"), t.optString("text"), t.optString("at")))
            }
        }
        if (outbox != null) {
            for (i in 0 until outbox.length()) {
                val o = outbox.getJSONObject(i)
                when (o.optString("state")) {
                    "queued" -> list.addView(bubble("queued", o.optString("text"), o.optString("at")))
                    "expired" -> list.addView(bubble("expired", o.optString("text"), o.optString("at")))
                    "unconfirmed" -> list.addView(bubble("unconfirmed", o.optString("text"), o.optString("at")))
                }
            }
        }
        if (list.childCount == 0) {
            list.addView(TextView(host).apply { text = "No messages yet."; setTextColor(pal.muted); setPadding(host.dp(8), host.dp(16), 0, 0) })
        }
        if (atBottom || turns?.length() == list.childCount) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun bubble(role: String, text: String, at: String): View {
        val mine = role == "user" || role == "queued" || role == "expired" || role == "unconfirmed"
        val wrap = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, host.dp(6), 0, host.dp(2))
        }
        val who = when (role) {
            "user" -> "You"
            "report" -> "Report"
            "queued" -> "You · queued, CoS is busy"
            "expired" -> "You · not delivered (CoS stayed busy)"
            "unconfirmed" -> "You · CoS did not confirm this one. Check the chat before sending again."
            else -> "CoS"
        }
        wrap.addView(TextView(host).apply {
            this.text = listOf(who, time(at)).filter { it.isNotEmpty() }.joinToString(" · ")
            textSize = 12f
            setTextColor(if (role == "queued" || role == "expired" || role == "unconfirmed") pal.waiting else pal.muted)
            setPadding(host.dp(6), 0, host.dp(6), host.dp(2))
        })
        val body = TextView(host).apply {
            this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
            textSize = 16f * host.prefs.textPercent / 100f
            setTextColor(pal.ink)
            setLineSpacing(0f, 1.15f)
            setTextIsSelectable(true)
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(9))
            background = pal.rounded(when (role) { "report" -> pal.report; "assistant" -> pal.card; else -> pal.mine },
                host.dp(14).toFloat(), host.dp(1), pal.line)
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (mine) lp.marginStart = host.dp(40) else lp.marginEnd = host.dp(24)
        wrap.addView(body, lp)
        return wrap
    }

    private fun time(at: String): String = try {
        DateTimeFormatter.ofPattern("h:mm a").withZone(ZoneId.systemDefault()).format(Instant.parse(at))
    } catch (e: Exception) { "" }

    private fun doSend() {
        val text = box.text.toString()
        if (text.isBlank() || sending) return
        sending = true
        send.isEnabled = false
        Thread {
            val (msg, clear) = try {
                val (code, json) = host.api.postJson("/api/cos/send", JSONObject().put("text", text))
                when (json.optString("state")) {
                    "delivered" -> "Sent to CoS" to true
                    "queued" -> "Queued, CoS is busy. It goes in when CoS is free." to true
                    "unconfirmed" -> "Typed into CoS, but it did not confirm. Check the chat before sending again." to true
                    "full" -> "Ten messages are already waiting. Try again once CoS catches up." to false
                    else -> "Not sent (HTTP $code)" to false
                }
            } catch (e: Api.Unpaired) {
                "Not paired. Open the menu and pair again." to false
            } catch (e: Exception) {
                "Not sent: cannot reach the laptop (${e.javaClass.simpleName})" to false
            }
            host.runOnUiThread {
                sending = false
                send.isEnabled = true
                if (clear) box.setText("")
                Toast.makeText(host, msg, Toast.LENGTH_SHORT).show()
                restart()
            }
        }.start()
    }
}

/** A screen in the bottom bar. */
interface Tab {
    val view: View
    fun shown()
    fun hidden()
    fun textSizeChanged() {}
}
