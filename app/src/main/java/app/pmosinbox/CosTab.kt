package app.pmosinbox

import android.text.InputType
import android.text.method.LinkMovementMethod
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The CoS chat: CoS's replies and your messages, newest at the bottom, live over a held request (/api/cos).
 *
 * Sending is instant (Switchboard 1.2; the owner, Dec 9 2026: sends felt slow). The message shows at once as "Sending",
 * with a light haptic; "Delivered" when the laptop accepts it (it answers at once now, instead of after the whole
 * guarded typing, which took 5 to 7 s); "In CoS" when the laptop has typed it into the CoS tab through its inject
 * guard, which still never types over a turn or a draft. Then CoS's own copy of the turn replaces it.
 */
class CosTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)
    private val status = TextView(host)
    private val list = Ui.vbox(host, 12, 4)
    private val scroll = ScrollView(host)
    private val box = EditText(host)
    override val view: View

    private var last: JSONObject? = null
    private var lastKey = ""

    /** Messages sent from this device and not yet seen as a CoS turn. */
    private class Local(val text: String, val at: String, var id: String?, var state: String,
                        val images: List<Attachments.Item> = emptyList()) {
        val sentAt = System.currentTimeMillis()
        var inCosAt = 0L
        var serverText: String? = null
    }
    private var scrollToEnd = false
    private val locals = mutableListOf<Local>()

    private val poller = Poller(host, "cos-poll", "/api/cos", { render(it) }, { status.text = it; status.setTextColor(pal.muted) })
    private val stripHolder = android.widget.FrameLayout(host)
    private val attach = Attachments(host) { showStrip() }

    init {
        val root = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        status.apply {
            textSize = 13f
            setTextColor(pal.muted)
            setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 6))
            text = "Connecting…"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status)
        scroll.addView(list)
        scroll.isFillViewport = true
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val bar = Ui.hbox(host).apply {
            gravity = Gravity.BOTTOM
            setPadding(Ui.dp(host, 12), Ui.dp(host, 8), Ui.dp(host, 8), Ui.dp(host, 10))
        }
        box.apply {
            hint = "Message CoS"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
            maxLines = 6
            minLines = 1
            textSize = 16f
            minHeight = Ui.touch(host)
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            background = pal.rounded(pal.cardHigh, Ui.dpf(host, 24f))
            setPadding(Ui.dp(host, 18), Ui.dp(host, 12), Ui.dp(host, 18), Ui.dp(host, 12))
        }
        bar.addView(attach.button().apply { iconTint = Ui.tint(pal.muted) })
        bar.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Ui.iconButton(host, R.drawable.ic_send, "Send to CoS") { doSend() }.apply {
            iconTint = Ui.tint(pal.accent)
        })
        stripHolder.setPadding(Ui.dp(host, 16), 0, Ui.dp(host, 16), 0)
        root.addView(stripHolder)
        root.addView(bar)
        view = Ui.column(root, 820)
    }

    private fun showStrip() {
        stripHolder.removeAllViews()
        stripHolder.addView(attach.strip())
    }

    override fun shown() = poller.start()
    override fun hidden() = poller.stop()

    override fun textSizeChanged() {
        lastKey = ""
        last?.let { render(it) }
    }

    private fun render(json: JSONObject) {
        last = json
        val st = json.optJSONObject("status")
        status.text = "CoS is ${st?.optString("label") ?: "unknown"}"
        status.setTextColor(pal.stateColor(st?.optString("state") ?: ""))
        val turns = json.optJSONArray("turns") ?: JSONArray()
        val outbox = json.optJSONArray("outbox") ?: JSONArray()
        reconcile(turns, outbox)
        val lastTurn = turns.optJSONObject(turns.length() - 1)
        val key = "${turns.length()}:${lastTurn?.optString("id")}:${lastTurn?.optString("text")?.hashCode()}:" +
            "${outbox.toString().hashCode()}:${locals.joinToString { it.state + it.id }}"
        if (key == lastKey) return
        lastKey = key
        val atBottom = !scroll.canScrollVertically(1)
        list.removeAllViews()
        for (i in 0 until turns.length()) {
            val t = turns.getJSONObject(i)
            list.addView(bubble(t.optString("role"), t.optString("text"), time(t.optString("at")), "", ids(t)))
        }
        val localIds = locals.mapNotNull { it.id }.toSet()
        for (i in 0 until outbox.length()) {
            val o = outbox.getJSONObject(i)
            if (o.optString("id") in localIds) continue
            val note = when (o.optString("state")) {
                "queued" -> "Waiting, CoS is busy"
                "expired" -> "Not delivered, CoS stayed busy"
                "unconfirmed" -> "CoS did not confirm this one. Check before sending again."
                else -> continue
            }
            list.addView(bubble("user", o.optString("text"), time(o.optString("at")), note, ids(o)))
        }
        locals.forEach { list.addView(bubble("user", it.text, it.at, label(it.state), local = it.images)) }
        if (list.childCount == 0) list.addView(Ui.text(host, "No messages yet.", 15f, pal.muted).apply { setPadding(Ui.dp(host, 8), Ui.dp(host, 16), 0, 0) })
        if (atBottom || scrollToEnd) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        scrollToEnd = false
    }

    /** Moves each local message along by its outbox row's state, and drops it once CoS shows it as a turn. The laptop
     *  rewrites a message before typing it (line breaks, a leading slash, backslashes), so the turn is matched by the
     *  row's own text; a message in CoS for 30 s, or whose row is gone, is dropped too (code review). */
    private fun reconcile(turns: JSONArray, outbox: JSONArray) {
        val now = System.currentTimeMillis()
        val recent = (maxOf(0, turns.length() - 8) until turns.length()).map { turns.getJSONObject(it) }
            .filter { it.optString("role") == "user" }.map { norm(it.optString("text")) }
        val it = locals.iterator()
        while (it.hasNext()) {
            val m = it.next()
            val row = (0 until outbox.length()).map { outbox.getJSONObject(it) }.firstOrNull { r -> r.optString("id") == m.id }
            if (row != null) {
                m.serverText = row.optString("text").ifEmpty { null }
                m.state = when (row.optString("state")) {
                    "delivered" -> "in_cos"
                    "queued" -> "delivered"
                    else -> row.optString("state")
                }
                if (m.state == "in_cos" && m.inCosAt == 0L) m.inCosAt = now
            }
            val seen = norm(m.serverText ?: m.text) in recent || norm(m.text) in recent
            when {
                m.state == "sending" -> {}
                (m.state == "in_cos" || m.id == null) && seen -> it.remove()
                m.inCosAt > 0 && now - m.inCosAt > 30_000 -> it.remove()
                m.id != null && row == null && now - m.sentAt > 30_000 -> it.remove()
                m.id == null && now - m.sentAt > 120_000 -> it.remove()
            }
        }
    }

    private fun norm(s: String) = s.split(Regex("\\s+")).joinToString(" ").trim()

    private fun ids(o: JSONObject): List<String> {
        val a = o.optJSONArray("images") ?: return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    }

    private fun label(state: String) = when (state) {
        "sending" -> "Sending…"
        "delivered" -> "Delivered"
        "in_cos" -> "In CoS"
        "queued" -> "Waiting, CoS is busy"
        "expired" -> "Not delivered, CoS stayed busy"
        "unconfirmed" -> "CoS did not confirm this one. Check before sending again."
        "failed" -> "Not sent. Tap Send again."
        else -> state
    }

    private fun bubble(role: String, text: String, at: String, note: String, images: List<String> = emptyList(),
                       local: List<Attachments.Item> = emptyList()): View {
        val mine = role == "user"
        val scale = host.prefs.textPercent / 100f
        val wrap = Ui.vbox(host).apply {
            gravity = if (mine) Gravity.END else Gravity.START
            setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 2))
        }
        val who = when (role) { "user" -> "You"; "report" -> "Report"; else -> "CoS" }
        val warn = note.startsWith("Not") || note.startsWith("CoS did not")
        wrap.addView(Ui.text(host, listOf(who, at, note).filter { it.isNotEmpty() }.joinToString(" · "), 12f * scale,
            if (warn) pal.error else if (note.isNotEmpty()) pal.accent else pal.muted).apply {
            setPadding(Ui.dp(host, 8), 0, Ui.dp(host, 8), Ui.dp(host, 3))
            if (note.isNotEmpty()) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val bg = when (role) { "report" -> pal.report; "user" -> pal.mine; else -> pal.card }
        val body = TextView(host).apply {
            this.text = Render.markdown(text, { host.openLink(it) }, pal.accent, pal.code, resources.displayMetrics.density)
            textSize = 16f * scale
            setTextColor(if (mine) pal.mineInk else pal.ink)
            setLineSpacing(0f, 1.2f)
            setTextIsSelectable(true)
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(Ui.dp(host, 14), Ui.dp(host, 10), Ui.dp(host, 14), Ui.dp(host, 10))
            background = pal.rounded(bg, Ui.dpf(host, 18f))
            if (note == label("sending")) alpha = 0.75f
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (mine) lp.marginStart = Ui.dp(host, 48) else lp.marginEnd = Ui.dp(host, 24)
        if (text.isNotBlank() || (images.isEmpty() && local.isEmpty())) wrap.addView(body, lp)
        // Attached images (rt-b7265fdc4a3d): thumbnails under the bubble; the laptop's path lines never show here.
        if (local.isNotEmpty()) wrap.addView(Thumbs.localRow(host, local.map { it.thumb }).apply { if (note == label("sending")) alpha = 0.75f })
        else if (images.isNotEmpty()) wrap.addView(Thumbs.row(host, images, mine))
        return wrap
    }

    private fun time(at: String): String = try {
        DateTimeFormatter.ofPattern("h:mm a").withZone(ZoneId.systemDefault()).format(Instant.parse(at))
    } catch (e: Exception) { "" }

    private fun doSend() {
        val text = box.text.toString()
        if (text.isBlank() && attach.isEmpty) return
        box.performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.KEYBOARD_TAP)
        val images = attach.take()
        val m = Local(text.trim(), time(Instant.now().toString()), null, "sending", images)
        locals.add(m)
        scrollToEnd = true
        box.setText("")
        lastKey = ""
        last?.let { render(it) } ?: run { list.addView(bubble("user", m.text, m.at, label(m.state), local = images)) }
        Thread {
            val (state, id, why) = try {
                // Images go up first (each once, even across a retry); the message then names them by id.
                val ids = attach.upload(images)
                val body = JSONObject().put("text", m.text)
                if (ids.isNotEmpty()) body.put("images", JSONArray(ids))
                val (code, json) = host.api.postJson("/api/cos/send", body, 15)
                when (json.optString("state")) {
                    "accepted" -> Triple("delivered", json.optString("id"), "")
                    // A laptop still on the 1.1 server answers after typing: already in CoS, or queued behind a turn.
                    "delivered" -> Triple("in_cos", null, "")
                    "queued" -> Triple("delivered", null, "")
                    "unconfirmed" -> Triple("unconfirmed", null, "")
                    "full" -> Triple("failed", null, "Ten messages are already waiting. Try again once CoS catches up.")
                    "refused" -> Triple("failed", null, json.optString("text").ifBlank { "Not sent." })
                    else -> Triple("failed", null, "Not sent (HTTP $code).")
                }
            } catch (e: Api.Unpaired) {
                Triple("failed", null, "Not paired. Open the menu and pair again.")
            } catch (e: Api.Failed) {
                Triple("failed", null, e.message ?: "The image did not upload.")
            } catch (e: Exception) {
                Triple("failed", null, "Not sent: cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                m.id = id
                m.state = state
                if (state == "failed") {
                    locals.remove(m)
                    if (box.text.isBlank()) box.setText(m.text)   // never lose what was typed
                    attach.restore(images)                         // nor what was attached
                    host.snack(view, why)
                }
                lastKey = ""
                last?.let { render(it) }
                poller.now()
            }
        }.start()
    }
}

/** A screen in the navigation bar or rail. */
interface Tab {
    val view: View
    fun shown()
    fun hidden()
    fun textSizeChanged() {}
}
