package app.pmosinbox

import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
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

    /** Messages sent from this device and not yet seen as a CoS turn. */
    private class Local(val text: String, val at: String, var id: String?, var state: String,
                        val images: List<Attachments.Item> = emptyList()) {
        val sentAt = System.currentTimeMillis()
        var inCosAt = 0L
        var serverText: String? = null
    }
    private val locals = mutableListOf<Local>()

    /** 1.4: the last 50 turns with tool-activity lines, older ones on scroll up, the last list cached on this device
     *  so the tab shows at once, and a composer that keeps its focus and draft across refreshes. */
    private val chat = ChatView(host, "CoS", "/api/cos?n=50&activity=1",
        { "/api/cos/older?before=${java.net.URLEncoder.encode(it, "UTF-8")}&n=50" }, "cos-cache.json",
        "Message CoS", "cos", null) { _, text, images -> doSend(text, images) }
    override val view: View get() = chat.view

    init {
        chat.onFeed = { json -> reconcile(json.optJSONArray("turns") ?: JSONArray(), json.optJSONArray("outbox") ?: JSONArray()) }
        chat.tailViews = { tail() }
    }

    override fun shown() = chat.start()
    override fun hidden() = chat.stop()
    override fun textSizeChanged() = chat.textSizeChanged()

    /** The outbox rows that need a word (waiting, expired, unconfirmed), then this device's own messages. */
    private fun tail(): List<View> {
        val out = mutableListOf<View>()
        val outbox = chat.last?.optJSONArray("outbox") ?: JSONArray()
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
            out.add(chat.bubble("user", o.optString("text"), chat.time(o.optString("at")), note, chat.ids(o)))
        }
        locals.forEach { out.add(chat.bubble("user", it.text, it.at, label(it.state), local = it.images, sending = it.state == "sending")) }
        return out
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

    private fun doSend(text: String, images: List<Attachments.Item>) {
        val m = Local(text, chat.time(Instant.now().toString()), null, "sending", images)
        locals.add(m)
        chat.refreshTail()
        chat.toEnd()
        Thread {
            val (state, id, why) = try {
                // Images go up first (each once, even across a retry); the message then names them by id.
                val ids = chat.composer.attach.upload(images)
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
                    chat.composer.restore(m.text, images)   // never lose what was typed, nor what was attached
                    host.snack(view, why)
                }
                chat.refreshTail()
                chat.now()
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
