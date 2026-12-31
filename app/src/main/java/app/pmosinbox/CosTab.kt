package app.pmosinbox

import android.view.View
import android.widget.PopupMenu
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
 *
 * 1.5.4 (rt-97a6f5354f6b; Abhi, Dec 10 2026: "Can you get rid of the unsent messages from CoS. Or give me like a delete
 * option"): hold one of your messages for its menu. One that never reached CoS can be deleted (the laptop then never
 * sends it), and one that is missing or expired can be sent again. "Delete all N unsent" on a held-down message deletes them
 * all. A delivered message is part of CoS history: holding it says so, and offers Copy.
 */
class CosTab(private val host: MainActivity) : Tab {

    private val pal = Palette(host)

    /** Messages sent from this device and not yet seen as a CoS turn. */
    private class Local(val text: String, val at: String, var id: String?, var state: String,
                        val images: List<Attachments.Item> = emptyList()) {
        val sentAt = System.currentTimeMillis()
    }
    private val locals = mutableListOf<Local>()
    /** The text and client id of the last send whose answer never came (rt-001308af7ada): Send again with the same text
     *  reuses the id, so the laptop never queues it twice. */
    private var keptId: Pair<String, String>? = null

    /** 1.4: the last 50 turns with tool-activity lines, older ones on scroll up, the last list cached on this device
     *  so the tab shows at once, and a composer that keeps its focus and draft across refreshes. */
    private val chat = ChatView(host, "CoS", "/api/cos?n=50&activity=1&timeline=1&folds=1",
        { "/api/cos/older?before=${java.net.URLEncoder.encode(it, "UTF-8")}&n=50&timeline=1&folds=1" }, "cos-cache.json",
        "Message CoS", "cos", null, readKey = "cos") { _, text, images -> doSend(text, images) }
    override val view: View get() = chat.view

    /** 1.9.x (rt-9f6ebaaf85f8): the mode CoS runs on; a tap opens the mode sheet. 1.9.3 (rt-ef5d52d82608): it sits
     *  at the end of the status line ("CoS · Idle · Smart ▾"), so it takes no row above the composer. */
    private val modeChip = ModesUi.CosChip(host) { chat.view }

    init {
        chat.setStatusEnd(modeChip.inline)
        chat.composer.withSlashCommands()   // 1.9.5
        chat.onFeed = { json ->
            modeChip.update(json.optJSONObject("mode"))
            reconcile(json.optJSONArray("turns") ?: JSONArray(), json.optJSONArray("outbox") ?: JSONArray())
            alreadyHere(json.optJSONArray("turns") ?: JSONArray())
        }
        chat.tailViews = { tail() }
        chat.strays = { unsent() }
        chat.ownRow = { turn ->
            if (turn.optString("pending") !in ChatLogic.RETRYABLE || turn.optString("outbox_id").isEmpty()) null
            else again({ act("retry", turn.optString("outbox_id"), null) }, { act("delete", turn.optString("outbox_id"), null) })
        }
        host.onOutbox { chat.refreshTail() }   // 1.8.4: a held message's line follows the queue
        chat.onOwnLongPress = { turn, anchor ->
            ownMenu(anchor, turn.optString("outbox_id"), turn.optString("pending"), turn.optString("text"), null)
        }
    }

    /** The chat fetched while the app lock was up. With a message of his still on its way the live feed draws it, so it
     *  never shows twice. */
    fun offer(json: JSONObject, asked: Long) { if (locals.isEmpty()) chat.offer(json, asked) }

    override fun shown() = chat.start()
    override fun hidden() = chat.stop()
    /** 1.6.0: a network change or Refresh asks again without ending the visit (the dashed line stays). */
    override fun reconnect() = chat.restart()
    /** 1.9.x: a tap on the open CoS tab, like a pull down on the chat. */
    override fun refresh() = chat.refresh()
    override fun textSizeChanged() = chat.textSizeChanged()

    /** This device's messages the laptop's feed does not carry yet. Everything else, waiting or missing, is a turn
     *  at its own time (1.5.3): never a row pinned under every later CoS reply. */
    private fun tail(): List<View> =
        listOfNotNull(chat.last?.optJSONObject("dialog")?.let { dialogCard(it) }) + locals.map { m ->
            chat.bubble("user", m.text, m.at, label(m.state), local = m.images, sending = m.state == "sending",
                onLong = { v -> ownMenu(v, m.id.orEmpty(), if (m.id == null) "" else localPending(m.state), m.text, m) },
                below = m.id?.takeIf { localPending(m.state) in ChatLogic.RETRYABLE }?.let { id -> again({ act("retry", id, m) }, { act("delete", id, m) }) })
        } + held()

    /** 1.8.4 (rt-24fa529a1991): messages held on the phone while the laptop could not be reached, after everything
     *  else and in the order they will go. A sent one shows here until the laptop's feed carries it. Holding one
     *  opens the Held list, where it can be edited or cancelled. */
    private fun held(): List<View> {
        val now = System.currentTimeMillis()
        val inFeed = (chat.last?.optJSONArray("outbox") ?: JSONArray()).let { o -> (0 until o.length()).map { o.getJSONObject(it).optString("id") }.toSet() }
        return host.outbox.all().filter { it.kind == "cos" && !OutboxLogic.atItsTime(it) && !(it.state == OutboxLogic.SENT && (it.resultId in inFeed || now - it.doneAt > 30_000)) }
            .map { item ->
                chat.bubble("user", item.text.ifBlank { "(image)" }, chat.time(Instant.ofEpochMilli(item.createdAt).toString()),
                    OutboxLogic.stateLine(item, now) { at -> android.text.format.DateFormat.getTimeFormat(host).format(java.util.Date(at)) },
                    sending = item.state == OutboxLogic.SENDING, onLong = { OutboxSheet(host).show() })
            }
    }

    // --- messages that didn't send (build 40, rt-5400e1978211) ------------------------------------------------------
    // Abhi, Thu Dec 31 2026 ~7:55 AM PT: "This old message is stuck and no way to send it". It sat under every newer message with
    // no button. Now it sits at its own time with Send again and Delete under it.

    /** Unsent messages, and ones the laptop turned out to have (those until the chat shows them, half a minute at most). */
    private fun unsent(): List<ChatView.Stray> {
        val now = System.currentTimeMillis()
        val inFeed = (chat.last?.optJSONArray("outbox") ?: JSONArray()).let { o -> (0 until o.length()).map { o.getJSONObject(it).optString("id") }.toSet() }
        val his = said(chat.last?.optJSONArray("turns") ?: JSONArray())
        val mine = host.outbox.all().filter { it.kind == "cos" && OutboxLogic.atItsTime(it) && OutboxLogic.drawn(it, it.text, it.resultId, now, inFeed, his) }
        if (mine.any { it.state == OutboxLogic.SENT }) { view.removeCallbacks(tidy); view.postDelayed(tidy, OutboxLogic.SHOWN_MS) }
        return mine.map { item ->
            val failed = item.state == OutboxLogic.NOT_SENT
            ChatView.Stray(item.createdAt, "${item.id}|${item.state}|${item.note}|${item.text.hashCode()}") {
                chat.bubble("user", item.text.ifBlank { "(image)" }, chat.time(Instant.ofEpochMilli(item.createdAt).toString()),
                    OutboxLogic.stateLine(item, now) { at -> android.text.format.DateFormat.getTimeFormat(host).format(java.util.Date(at)) },
                    onLong = { OutboxSheet(host).show() },
                    below = if (!failed) null else again(
                        { host.outbox.sendAgain(host.api, item.id) { why -> host.snack(view, why.ifEmpty { "Sending again." }) } },
                        { host.snack(view, if (host.outbox.cancel(item.id)) "Deleted from this phone." else "It is sending right now. Look again in a moment.") }))
            }
        }
    }

    private val tidy = Runnable { if (!host.isDestroyed) chat.refreshTail() }

    /** The two buttons under a message that didn't send. */
    private fun again(send: () -> Unit, delete: () -> Unit): View = Ui.FlowRow(host, Ui.dp(host, 8), end = true).apply {
        setPadding(0, Ui.dp(host, 4), 0, 0)
        for ((name, go) in listOf("Send again" to send, "Delete" to delete)) addView(Ui.button(host, name, "tonal", compact = true) { b ->
            b.isEnabled = false   // one tap, one try; the bubble is drawn again with what came of it
            b.postDelayed({ b.isEnabled = true }, 3_000)
            go()
        }.apply { isFocusableInTouchMode = false; minHeight = Ui.dp(host, 48); minimumHeight = Ui.dp(host, 48) })
    }

    /** His own turns, their words and times. */
    private fun said(turns: JSONArray): List<Pair<String, Long>> = (0 until turns.length()).map { turns.getJSONObject(it) }
        .filter { it.optString("role") == "user" && it.optString("pending").isEmpty() }
        .map { it.optString("text") to OutboxLogic.millis(it.optString("at")) }

    /** A laptop that can't be asked by id: the chat itself shows his words, so they arrived. */
    private fun alreadyHere(turns: JSONArray) {
        val lost = host.outbox.all().filter { it.kind == "cos" && OutboxLogic.byWords(it.state, it.note, it.images.size) }
        if (lost.isEmpty()) return
        val his = said(turns)
        for (item in lost) OutboxLogic.inChat(item.text, item.createdAt, his)?.let { host.outbox.arrived(item.id, "", it) }
    }

    /** The header's "2 not sent": the chat at the first of them. */
    fun showUnsent() = chat.goToStray()

    /** Keep a message on the phone until the laptop answers (1.8.4). True when held; false gives it back to the box. */
    private fun hold(text: String, clientId: String, images: List<Attachments.Item>): Boolean {
        val body = JSONObject().put("text", text).put("client_id", clientId)
        val title = "Message to CoS" + if (images.isEmpty()) "" else " with ${images.size} image${if (images.size > 1) "s" else ""}"
        val why = host.outbox.hold("cos", "/api/cos/send", body, title, "text", images.map { it.jpeg })
        if (why != null) host.snack(view, why)
        return why == null
    }

    // --- a dialog holding the CoS pane (1.7.0, rt-dcb44fd9645b) -----------------------------------------------------
    // Abhi, Dec 12 2026 ~11:00 AM PT: "How do I respond to this in CoS? I don't even see the message in switchboard."
    // The laptop reads the CoS pane and sends any Claude Code dialog it finds (the question and its options). Each
    // option is a button; after a confirm the laptop presses it in the pane, only if that same dialog is still up.

    private fun dialogCard(d: JSONObject): View {
        val opts = d.optJSONArray("options") ?: JSONArray()
        val box = Ui.vbox(host).apply {
            setPadding(Ui.dp(host, 16), Ui.dp(host, 14), Ui.dp(host, 16), Ui.dp(host, 16))
            background = pal.rounded(pal.card, TodayLook.skin(pal.night).let { Ui.dpf(host, it.radius) })
        }
        // Gold, as everywhere else: this waits on him.
        box.addView(Ui.text(host, "CoS is waiting on a choice at the laptop", 14.5f, pal.gold, bold = true))
        box.addView(Ui.text(host, d.optString("question"), 16.5f, pal.ink).apply { setPadding(0, Ui.dp(host, 6), 0, Ui.dp(host, 6)) })
        // The laptop says which options a tap may press: never one that keeps a permission for good, and on a dialog
        // too long for the phone only the ones that decline (security review). The rest wait for the laptop.
        val ok = d.optJSONArray("phone_ok")
        if (d.optBoolean("cut")) box.addView(Ui.text(host, "Part of this dialog is cut off here. Read it at the laptop to say yes.",
            14.5f, pal.muted).apply { setPadding(0, 0, 0, Ui.dp(host, 6)) })
        for (i in 0 until opts.length()) {
            val label = opts.optString(i)
            val allowed = ok?.optBoolean(i, false) ?: false
            val b = Ui.button(host, if (allowed) label else "$label (at the laptop)",
                if (allowed && i == d.optInt("cursor")) "filled" else "tonal") { confirmChoice(d.optString("id"), i, label) }
            if (allowed && i == d.optInt("cursor")) { b.minHeight = Ui.dp(host, 56); b.minimumHeight = Ui.dp(host, 56) }   // the main one
            b.isEnabled = allowed
            if (!allowed) b.alpha = 0.5f   // a disabled tonal button looks like the others otherwise
            box.addView(b, TodayLook.wide(Ui.dp(host, 8)))
        }
        return android.widget.FrameLayout(host).apply {
            setPadding(0, Ui.dp(host, 8), 0, Ui.dp(host, 4))
            addView(box)
        }
    }

    private fun confirmChoice(id: String, index: Int, label: String) {
        host.track(com.google.android.material.dialog.MaterialAlertDialogBuilder(host)
            .setTitle("Press \"$label\" in CoS?")
            .setMessage("The laptop presses this option in the CoS pane, only if the same dialog is still up.")
            .setPositiveButton("Press it") { _, _ -> answerDialog(id, index) }
            .setNegativeButton("Cancel", null)
            .show())
    }

    private fun answerDialog(id: String, index: Int) {
        Thread {
            val msg = try {
                val (code, json) = host.api.postJson("/api/cos/dialog", JSONObject().put("id", id).put("option", index), 45)
                when {
                    code == 404 -> "Update the laptop first: it doesn't know how to answer CoS dialogs yet."
                    else -> json.optString("text").ifBlank { if (json.optBoolean("ok")) "Done." else "Not done (HTTP $code)." }
                }
            } catch (e: Api.Unpaired) {
                "Not paired. Open Settings and pick Pair again."
            } catch (e: java.net.ConnectException) {
                "Cannot reach the laptop. Is Tailscale on? Nothing was pressed."
            } catch (e: Exception) {
                // A timeout may come after the laptop pressed the key: say so, so a second tap waits for the card.
                "No answer from the laptop. The option may have been pressed: check the CoS tab before tapping again."
            }
            host.runOnUiThread {
                host.snack(view, msg)
                chat.now()
            }
        }.start()
    }

    /** A local message's state as the laptop names it: "accepted" is a queued row on the laptop. */
    private fun localPending(state: String) = if (state == "accepted") "queued" else state

    /** 1.9.x (rt-2b6ac204e34d): something shared from another app goes into the box, after what is already typed, and
     *  its images into the strip. Nothing is sent until Send. */
    fun prefill(text: String, images: List<android.net.Uri>) {
        val box = chat.composer.box
        if (text.isNotBlank()) {
            val now = box.text?.toString().orEmpty()
            box.setText(if (now.isBlank()) text else now.trimEnd() + "\n\n" + text)
            box.setSelection(box.text?.length ?: 0)
        }
        if (images.isNotEmpty()) chat.composer.attach.addAll(images)
        focusBox()
    }

    /** The launcher's Message CoS shortcut: the box, focused, with the keyboard up. */
    fun focusBox() {
        val box = chat.composer.box
        box.post {
            box.requestFocus()
            val imm = host.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(box, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    // --- delete, send again, clear (1.5.4) -------------------------------------------------------------------------

    private fun ownMenu(anchor: View, outboxId: String, pending: String, text: String, local: Local?) {
        if (local != null && local.id == null) {
            host.snack(view, "Still sending. Hold it again in a moment.")
            return
        }
        val can = ChatLogic.ownActions(outboxId, pending)
        val p = host.track(PopupMenu(host, anchor))
        if (can.delete) p.menu.add(0, 1, 0, "Delete")
        // 1.9.0: Clear unsent left the app menu; with more than one unsent, holding one offers them all here.
        val unsent = if (can.delete) unsentIds() else emptySet()
        if (unsent.size > 1) p.menu.add(0, 6, 0, "Delete all ${unsent.size} unsent")
        if (can.retry) p.menu.add(0, 2, 1, "Send again")
        p.menu.add(0, 3, 2, "Copy text")
        if (can.note == ChatLogic.DELIVERED_NOTE) p.menu.add(0, 4, 3, "Delivered: can't be deleted").isEnabled = false
        else if (can.note.isNotEmpty()) p.menu.add(0, 5, 3, can.note).isEnabled = false   // before a delete, not after
        p.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> act("delete", outboxId, local)
                2 -> act("retry", outboxId, local)
                3 -> copy(text)
                4 -> host.snack(view, ChatLogic.DELIVERED_NOTE)
                6 -> clearUnsent()
            }
            true
        }
        p.show()
    }

    private fun copy(text: String) {
        val cm = host.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Message", text))
        host.snack(view, "Copied", long = false)
    }

    /** Every message of yours the laptop holds and CoS does not have yet. */
    private fun unsentIds(): Set<String> {
        val turns = chat.last?.optJSONArray("turns") ?: JSONArray()
        val inFeed = (0 until turns.length()).map { turns.getJSONObject(it) }
            .map { it.optString("outbox_id") to it.optString("pending") }
        return (ChatLogic.unsentIds(inFeed) + locals.mapNotNull { m -> m.id?.takeIf { localPending(m.state) in ChatLogic.DELETABLE } }).toSet()
    }

    /** "Delete all N unsent" on a held-down message (1.9.0; it was "Clear unsent messages" in the app menu up to 1.8.4):
     *  every message of yours not in CoS, after a confirm. */
    private fun clearUnsent() {
        val ids = unsentIds()
        if (ids.isEmpty()) {
            host.snack(view, "Nothing unsent. Every message you sent is in CoS.")
            return
        }
        val n = ids.size
        host.track(com.google.android.material.dialog.MaterialAlertDialogBuilder(host)
            .setTitle(if (n == 1) "Delete 1 unsent message?" else "Delete $n unsent messages?")
            .setMessage("They are not in CoS and will never be sent. Messages CoS already has stay in its history.")
            .setPositiveButton("Delete") { _, _ -> act("clear", "", null, ids.toList()) }
            .setNegativeButton("Cancel", null)
            .show())
    }

    /** One delete, retry or clear on the laptop; the chat redraws from its answer. */
    private fun act(action: String, outboxId: String, local: Local?, ids: List<String> = emptyList()) {
        Thread {
            val (ok, msg) = try {
                val body = JSONObject().put("action", action)
                if (outboxId.isNotBlank()) body.put("id", outboxId)
                // Clear names the messages its dialog counted: the laptop never deletes more than that.
                if (action == "clear") body.put("ids", JSONArray(ids))
                val (code, json) = host.api.postJson("/api/cos/outbox", body, 15)
                val laptop = json.optString("text")
                when {
                    code == 404 -> false to "Update the laptop first: it doesn't know how to delete yet."
                    json.optString("state") == "deleted" && action == "clear" -> true to
                        (laptop.ifBlank { json.optInt("count").let { if (it == 1) "Deleted 1 message." else "Deleted $it messages." } })
                    json.optString("state") == "deleted" -> true to laptop.ifBlank { "Deleted. It won't be sent." }
                    json.optString("state") == "accepted" -> true to "Sending again."
                    else -> false to laptop.ifBlank { "Not done (HTTP $code)." }
                }
            } catch (e: Api.Unpaired) {
                false to "Not paired. Open Settings and pick Pair again."
            } catch (e: Exception) {
                false to "Cannot reach the laptop. Is Tailscale on?"
            }
            host.runOnUiThread {
                if (ok) {
                    when (action) {
                        "clear" -> locals.removeAll { it.id != null && it.id in ids }
                        else -> local?.let { locals.remove(it) }
                    }
                    chat.refreshTail()
                }
                host.snack(view, msg)
                chat.now()
            }
        }.start()
    }

    /** Drops each local message once the feed carries it: as a turn of its own (outbox_id), or delivered, which means
     *  the laptop found it in the CoS transcript and CoS's own turn shows it. A message whose row is gone for 30 s
     *  goes too; one never acknowledged goes after 2 minutes (its composer text was restored if the send failed). */
    private fun reconcile(turns: JSONArray, outbox: JSONArray, matchOnly: Boolean = false) {
        val now = System.currentTimeMillis()
        val inFeed = (0 until turns.length()).mapNotNull { turns.getJSONObject(it).optString("outbox_id").ifEmpty { null } }.toSet()
        val it = locals.iterator()
        while (it.hasNext()) {
            val m = it.next()
            val row = (0 until outbox.length()).map { outbox.getJSONObject(it) }.firstOrNull { r -> r.optString("id") == m.id }
            if (row != null) m.state = row.optString("state")
            when {
                !ChatLogic.localStillNeeded(m.id, inFeed, row?.optString("state")) -> it.remove()
                matchOnly || m.state == "sending" -> {}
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

    /** 1.9.5 (rt-e87e75e00c7f; Abhi, Tue Dec 22 2026 MYT: "I also need to be able to give slash commands"): a slash
     *  command goes to CoS as a command, typed by the laptop as it stands. As a message it would arrive as the words
     *  "(phone) /model". It only goes live: one held on the phone could land hours later. */
    private fun doCommand(text: String) {
        val clientId = ChatLogic.clientIdFor(text, keptId)
        keptId = null
        PaneSend(host).go("cos", text, emptyList(), clientId) { got ->
            when (got) {
                is WmuxLogic.Sent.Ok -> host.snackAction(view, "Sent $text to CoS. A menu it opens is in the wmux tab.", "Open wmux", 6000) { host.openWmux() }
                is WmuxLogic.Sent.InPane -> host.snack(view, got.message)
                is WmuxLogic.Sent.Back -> {
                    keptId = text to clientId
                    val typing = chat.composer.box.text.isNotBlank()   // a new message stays; the command is named instead
                    chat.composer.restore(text, emptyList())
                    host.snack(view, if (typing) "$text did not go. ${got.message}" else got.message)
                }
                is WmuxLogic.Sent.Ask -> chat.composer.restore(text, emptyList())   // PaneSend answers these itself
            }
        }
    }

    private fun doSend(text: String, images: List<Attachments.Item>) {
        if (images.isEmpty() && SlashLogic.isCommand(text)) { doCommand(text); return }
        val clientId = ChatLogic.clientIdFor(text, keptId)
        keptId = null
        // 1.8.4: the laptop missed its last check, or something already waits: hold it now, in order, no 15 s wait.
        if (host.outbox.holdFirst()) {
            if (hold(text, clientId, images)) { chat.refreshTail(); chat.toEnd(); host.outbox.kick() }
            else chat.composer.restore(text, images)
            return
        }
        val m = Local(text, chat.time(Instant.now().toString()), null, "sending", images)
        locals.add(m)
        chat.refreshTail()
        chat.toEnd()
        Thread {
            var offline = false
            val (state, id, why) = try {
                // Images go up first (each once, even across a retry); the message then names them by id.
                val ids = chat.composer.attach.upload(images)
                val body = JSONObject().put("text", m.text).put("client_id", clientId)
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
                Triple("failed", null, "Not paired. Open Settings and pick Pair again.")
            } catch (e: Api.Failed) {
                Triple("failed", null, e.message ?: "The image did not upload.")
            } catch (e: java.io.IOException) {
                offline = true   // no answer (or it was lost): held with this client id, so it never goes twice
                Triple("failed", null, "")
            } catch (e: Exception) {
                Triple("failed", null, "Not sent: cannot reach the laptop. Is Tailscale on?")
            }
            host.runOnUiThread {
                m.id = id
                m.state = state
                if (offline) {
                    locals.remove(m)
                    if (hold(text, clientId, images)) host.snack(view, HELD)
                    else chat.composer.restore(m.text, images)
                } else if (state == "failed") {
                    keptId = text to clientId
                    locals.remove(m)
                    chat.composer.restore(m.text, images)   // never lose what was typed, nor what was attached
                    host.snack(view, why)
                }
                // 1.9.0 (Abhi, Sat Dec 19 2026 ~7:00 PM MYT, a screenshot of one message drawn twice): the laptop's feed
                // can carry this message, as a waiting turn of its own, before the send's answer names its id. Match
                // it now against the feed already here, instead of on the next feed, which can be minutes away while
                // CoS is busy.
                // Only a match drops it here: the feed already here may predate this send (code review).
                chat.last?.let { j -> reconcile(j.optJSONArray("turns") ?: JSONArray(), j.optJSONArray("outbox") ?: JSONArray(), matchOnly = true) }
                chat.refreshTail()
                chat.now()
            }
        }.start()
    }
}

/** 1.8.4: what a send that waits on the phone says. */
const val HELD = "The laptop can't be reached, so this is held on the phone. It sends when the laptop is back."

/** A screen in the navigation bar or rail. */
interface Tab {
    val view: View
    fun shown()
    fun hidden()
    fun textSizeChanged() {}
    /** True for a tab that draws its own top row, so the app header hides while it shows (1.5.7: wmux). */
    val fullBleed: Boolean get() = false
    /** A fresh request for the open tab (a network change, Refresh). 1.6.0: chats keep the visit (and its dashed line). */
    fun reconnect() { hidden(); shown() }
    /** A tap on the open tab (1.9.x, the header has no Refresh): ask again, with the pull spinner showing while it
     *  does. A tab without a spinner just reconnects. */
    fun refresh() = reconnect()

    companion object {
        /** A refresh spinner comes down after this even when no answer came (a feed with no version, a laptop
         *  mid-restart), so it never sits there until the tab is left (code review). */
        const val SPIN_CAP_MS = 20_000L
    }
}
