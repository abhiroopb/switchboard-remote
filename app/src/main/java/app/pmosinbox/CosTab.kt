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
 *
 * 1.5.3 (rt-9c5526cba54b): the chat is in time order. The laptop places each phone message CoS has not shown yet among
 * the turns at the time it was sent, with its state ("Waiting, CoS is busy", "Checking CoS got it…", "Not in CoS"),
 * and says a message is in CoS only once it finds the text in the CoS transcript. This tab draws a message below the
 * turns only between Send and the laptop's next feed.
 */
class CosTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)

    /** Messages sent from this device and not yet seen as a CoS turn. */
    private class Local(val text: String, val at: String, var id: String?, var state: String,
                        val images: List<Attachments.Item> = emptyList()) {
        val sentAt = System.currentTimeMillis()
    }
    private val locals = mutableListOf<Local>()

    /** 1.4: the last 50 turns with tool-activity lines, older ones on scroll up, the last list cached on this device
     *  so the tab shows at once, and a composer that keeps its focus and draft across refreshes. */
    private val chat = ChatView(host, "CoS", "/api/cos?n=50&activity=1&timeline=1",
        { "/api/cos/older?before=${java.net.URLEncoder.encode(it, "UTF-8")}&n=50&timeline=1" }, "cos-cache.json",
        "Message CoS", "cos", null) { _, text, images -> doSend(text, images) }
    override val view: View get() = chat.view

    init {
        chat.onFeed = { json -> reconcile(json.optJSONArray("turns") ?: JSONArray(), json.optJSONArray("outbox") ?: JSONArray()) }
        chat.tailViews = { tail() }
    }

    override fun shown() = chat.start()
    override fun hidden() = chat.stop()
    override fun textSizeChanged() = chat.textSizeChanged()

    /** This device's messages the laptop's feed does not carry yet. Everything else, waiting or missing, is a turn
     *  at its own time (1.5.3): never a row pinned under every later CoS reply. */
    private fun tail(): List<View> =
        locals.map { chat.bubble("user", it.text, it.at, label(it.state), local = it.images, sending = it.state == "sending") }

    /** Drops each local message once the feed carries it: as a turn of its own (outbox_id), or delivered, which means
     *  the laptop found it in the CoS transcript and CoS's own turn shows it. A message whose row is gone for 30 s
     *  goes too; one never acknowledged goes after 2 minutes (its composer text was restored if the send failed). */
    private fun reconcile(turns: JSONArray, outbox: JSONArray) {
        val now = System.currentTimeMillis()
        val inFeed = (0 until turns.length()).mapNotNull { turns.getJSONObject(it).optString("outbox_id").ifEmpty { null } }.toSet()
        val it = locals.iterator()
        while (it.hasNext()) {
            val m = it.next()
            val row = (0 until outbox.length()).map { outbox.getJSONObject(it) }.firstOrNull { r -> r.optString("id") == m.id }
            if (row != null) m.state = row.optString("state")
            when {
                !ChatLogic.localStillNeeded(m.id, inFeed, row?.optString("state")) -> it.remove()
                m.state == "sending" -> {}
                m.id != null && row == null && now - m.sentAt > 30_000 -> it.remove()
                m.id == null && now - m.sentAt > 120_000 -> it.remove()
            }
        }
    }

    private fun label(state: String) = when (state) {
        "sending" -> "Sending…"
        "accepted" -> "Sent to the laptop"
        "failed" -> "Not sent. Tap Send again."
        else -> ChatLogic.pendingNote(state).ifEmpty { "Sent to the laptop" }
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
                    "accepted" -> Triple("accepted", json.optString("id"), "")
                    // A laptop still on the 1.1 server answers after typing: typed, or queued behind a turn.
                    "delivered" -> Triple("typed", null, "")
                    "queued" -> Triple("queued", null, "")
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
