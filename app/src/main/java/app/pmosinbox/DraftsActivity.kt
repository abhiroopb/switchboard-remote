package app.pmosinbox

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject

/**
 * Every draft a worker wrote for him, whole: who it goes to, from which account, and the full text (Switchboard 2.0.0,
 * rt-31cfdc5bba6f). He can change it, ask for a rewrite, or drop it, with Undo. Nothing on this screen sends: Send opens
 * SendActivity, which reads the email again from the laptop.
 *
 * Build 40 (Abhi, Wed Dec 30 2026: "Draft is a useful tab, but it never seems to have anything. Store any draft (and unset
 * messages here). It also didn't load for me this time around"): the last list shows at once from the phone, what the laptop
 * couldn't read is said, and what he typed or sent that hasn't gone yet stands here too.
 */
class DraftsActivity : LockedActivity() {

    private lateinit var api: Api
    private lateinit var pal: Palette
    private lateinit var list: LinearLayout
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var root: LinearLayout
    private var drafts: List<DraftLogic.Draft> = emptyList()
    private var line = ""
    /** What the laptop couldn't read, in its words, and why there is no new list. */
    private var missing = ""
    private var problem = ""
    /** When the phone kept the list on screen, 0 for one straight from the laptop. */
    private var savedAt = 0L
    /** His own words that haven't gone: typed on a card, or held for the laptop. */
    private class Unsent(val title: String, val text: String, val state: String, val card: String, val held: String, val again: Boolean, val key: String = "")
    private var unsent: List<Unsent> = emptyList()
    private val outbox by lazy { Outbox.get(this) }
    private val moved: () -> Unit = { if (!isDestroyed && !isLocked && typing.isEmpty()) { readUnsent(); draw() } }
    private var openId = ""
    private var loaded = false
    private var seq = 0
    private var busy = false
    /** The drafts are on this screen. Until then an edit kept from the screen before it still has to be drawn. */
    private var drawn = false

    /** Kept in memory while the screen is built again (dark mode, a new text size), and gone when it closes. */
    class Edit : ViewModel() {
        var typing = ""
        var typed = ""
        /** The draft as he saw it when he began, so a draft that changed since is refused by the laptop, not written over. */
        var on: DraftLogic.Draft? = null
        /** The write still waiting to be answered, and its id. */
        var unanswered: Pair<Map<String, String>, String>? = null
    }
    private val edit by lazy { ViewModelProvider(this)[Edit::class.java] }

    /** What he is typing: "change" or "ask" on `openId`. Kept while the app is away, so a lock never loses it. */
    private var typing: String
        get() = edit.typing
        set(v) { edit.typing = v }
    private var typed: String
        get() = edit.typed
        set(v) { edit.typed = v }
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { stopTyping() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        api = Api(prefs)
        pal = Palette(this)
        openId = edit.on?.id?.takeIf { typing.isNotEmpty() } ?: intent.getStringExtra(ID).orEmpty()
        back.isEnabled = typing.isNotEmpty()
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(12), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { onBackPressedDispatcher.onBackPressed() })
        bar.addView(Ui.text(this, "Drafts", 20f, pal.ink, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        list = Ui.vbox(this, 16, 4)
        swipe = SwipeRefreshLayout(this).apply {
            addView(ScrollView(context).apply { addView(list); isFillViewport = true })
            setOnRefreshListener { load() }
        }
        root.addView(Ui.column(swipe, 720), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = true)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
        onBackPressedDispatcher.addCallback(this, back)
    }

    override fun onUnlockedContent() {
        if (loaded && !stale) return
        loaded = true
        stale = false
        load()
    }

    override fun onStart() { super.onStart(); outbox.listen(moved) }
    override fun onStop() { outbox.unlisten(moved); super.onStop() }

    /** The cards' titles from the last list, by key. Read off the main thread. */
    private var titles: Map<String, String> = emptyMap()
    private fun readTitles(): Map<String, String> = try { TodayApi.list(JSONObject(java.io.File(filesDir, TodayApi.FILE).readText().substringAfter('\n')).optJSONArray("items")).associate { it.optString("key") to TodayItem(it).title } }
        catch (e: Exception) { emptyMap() }

    /** Read again at every load and every change: both live on this phone. */
    private fun readUnsent() {
        val now = System.currentTimeMillis()
        val held = outbox.all().filter { it.waiting || it.state == OutboxLogic.NOT_SENT }.map { Unsent(it.title, it.text,
            OutboxLogic.stateLine(it, now) { at -> FilesLogic.shortTime(java.time.Instant.ofEpochMilli(at).toString(), now, java.util.TimeZone.getDefault()) },
            it.card, it.id, OutboxLogic.canRetry(it, now)) }
        val typed = prefs.draftKeys("").filter { !it.startsWith(TodaySheet.ASKS) }.mapNotNull { k ->
            val text = prefs.draft(k).trim()
            val card = if (k.startsWith("today:") || k.startsWith("inbox:")) k.substringAfter(':') else ""
            if (text.isEmpty()) null else Unsent(if (card.isEmpty()) DraftLogic.where(k) else titles[card] ?: "On a card", text, "Typed, not sent", card, "", false, k)
        }
        unsent = held + typed
    }

    fun load() {
        val mine = ++seq
        swipe.isRefreshing = true
        readUnsent()
        val store = CardStore.at(filesDir)
        val first = drafts.isEmpty() && !drawn
        if (unsent.isNotEmpty() && typing.isEmpty()) draw()
        val ticket = store.ticket()
        Thread {
            val named = readTitles()
            runOnUiThread { if (!isDestroyed && mine == seq && named != titles) { titles = named; readUnsent(); if (unsent.isNotEmpty() && typing.isEmpty()) draw() } }
            // The list from last time, at once and with no laptop.
            if (first) store.get(CardStore.Kind.LIST, "drafts", System.currentTimeMillis())?.let { k ->
                val had = try { JSONObject(k.text) } catch (e: org.json.JSONException) { null }
                if (had != null) runOnUiThread {
                    if (isDestroyed || mine != seq || drafts.isNotEmpty() || typing.isNotEmpty()) return@runOnUiThread
                    drafts = DraftLogic.parse(had)
                    savedAt = k.at
                    draw()
                }
            }
            val got: Any = try { api.getJson(DraftLogic.LIST, 40).also { store.put(CardStore.Kind.LIST, "drafts", "", it.toString(), System.currentTimeMillis(), ticket) } } catch (e: Api.Failed) {
                e.body?.optString("message").orEmpty().ifBlank { e.plain() }
            } catch (e: Api.Unpaired) { "Pair the laptop first (menu, Pair again)." }
            catch (e: Exception) { "Cannot reach the laptop. Pull down to try again." }
            runOnUiThread {
                if (isDestroyed || mine != seq) return@runOnUiThread
                swipe.isRefreshing = false
                if (got is JSONObject) {
                    drafts = DraftLogic.parse(got)
                    line = MailLogic.plain(got.optString("line"))
                    missing = MailLogic.plain(got.optString("missing"))
                    problem = ""
                    savedAt = 0L
                    if (typing.isNotEmpty() && !drawn && drafts.none { it.id == openId }) lost()
                    else if (typing.isEmpty() || !drawn) draw()
                } else {
                    problem = got.toString()
                    if (typing.isEmpty()) draw() else say(problem)
                    if (drafts.isEmpty()) drawn = false   // an editor that stood here is drawn again by the next list
                }
            }
        }.start()
    }

    /** The draft went while the screen was built again. His words stay, to read and copy. */
    private fun lost() {
        val words = typed
        stopTyping()
        if (words.isBlank()) return
        list.addView(muted("That draft is gone. This is what you typed:"), 0)
        list.addView(MailActivity.plainText(this, pal, words).apply { setPadding(0, dp(8), 0, dp(16)) }, 1)
    }

    private fun draw() {
        drawn = true
        list.removeAllViews()
        // An empty list that couldn't be read never says there is nothing.
        if (problem.isNotBlank()) {
            list.addView(muted(problem))
            list.addView(second("Try again") { load() }, full(8))
        }
        CardRules.age(savedAt, System.currentTimeMillis()).let { if (it.isNotEmpty()) list.addView(muted(if (problem.isBlank()) "$it. Refreshing…" else "$it.")) }
        if (missing.isNotBlank()) list.addView(muted(missing))
        if (unsent.isNotEmpty()) {
            list.addView(heading("Not sent yet"))
            unsent.forEach { list.addView(unsentCard(it), full(8)) }
            if (drafts.isNotEmpty()) list.addView(heading("Written for you"))
        }
        if (drafts.isEmpty() && problem.isBlank() && missing.isBlank() && savedAt == 0L && (unsent.isEmpty() || !swipe.isRefreshing))
            list.addView(muted(if (swipe.isRefreshing) "Loading…" else if (unsent.isEmpty()) "No drafts, and nothing of yours waits to be sent." else "No drafts from the laptop."))
        drafts.forEach { d -> list.addView(card(d), full(8)) }
        if (line.isNotBlank()) list.addView(muted(line).apply { setPadding(dp(4), dp(14), dp(4), dp(16)) })
    }

    private fun heading(text: String): View = Ui.text(this, text, 16f, pal.ink, bold = true).apply { isAccessibilityHeading = true; setPadding(dp(4), dp(16), dp(4), 0) }

    /** His own words, whole, with where they stand. The card they are for is a tap away. */
    private fun unsentCard(u: Unsent): View = Ui.card(this, pal).apply {
        addView(Ui.vbox(context, 16, 14).apply {
            addView(Ui.text(context, u.title, 16.5f, pal.ink, bold = true, maxLines = 3))
            addView(muted(u.state))
            if (u.text.isNotBlank()) addView(MailActivity.plainText(this@DraftsActivity, pal, u.text).apply { setPadding(0, dp(12), 0, 0) })
            val row = TodayLook.Grid(context, dp(8))
            if (u.card.isNotEmpty()) row.addView(second("Open the card") { openCard(u.card) })
            if (u.again) row.addView(second("Try again") { outbox.retryLive(api, u.held) { why -> if (why.isNotEmpty() && !isDestroyed) say(why) } })
            row.addView(second("Drop") {
                if (u.held.isNotEmpty()) { if (!outbox.cancel(u.held)) say("It is sending right now. Look again in a moment.") }
                else {
                    val words = prefs.draft(u.key)
                    prefs.setDraft(u.key, "")
                    Composer.dropped(u.key)
                    readUnsent(); draw()
                    say("Dropped.", "Undo") { Composer.dropped(u.key, back = true); prefs.setDraft(u.key, words); readUnsent(); draw() }
                }
            })
            addView(row, full(12))
        })
    }

    /** As a tap on an alert opens one: the app's own way in, after its lock. */
    private fun openCard(key: String) {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_OPEN_INBOX, true).putExtra(MainActivity.EXTRA_INBOX_KEY, key).putExtra(MainActivity.EXTRA_NONCE, prefs.notifyNonce))
        finish()
    }

    private fun card(d: DraftLogic.Draft): View {
        val open = d.id == openId
        val card = Ui.card(this, pal)
        val col = Ui.vbox(this, 16, 14)
        col.addView(Ui.hbox(this).apply {
            gravity = Gravity.TOP
            addView(Ui.text(context, d.title, if (open) 18f else 16.5f, pal.ink, bold = true, maxLines = if (open) 0 else 2), TodayLook.fill())
            addView(android.widget.ImageView(context).apply {
                setImageResource(R.drawable.ic_expand_more)
                imageTintList = Ui.tint(pal.muted)
                rotation = if (open) 180f else 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginStart = dp(8) })
        })
        val at = if (d.at == 0L) "" else FilesLogic.shortTime(java.time.Instant.ofEpochMilli(d.at).truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            .toString(), System.currentTimeMillis(), java.util.TimeZone.getDefault())
        col.addView(muted(listOf(DraftLogic.under(d), at).filter { it.isNotBlank() }.joinToString(" · ")))
        if (open) inside(col, d)
        card.addView(col)
        card.isClickable = typing.isEmpty()
        card.contentDescription = if (open) null else "${d.title}. Tap to read it."
        androidx.core.view.ViewCompat.setStateDescription(card, if (open) "Expanded" else "Collapsed")
        if (typing.isEmpty()) card.setOnClickListener { openId = if (open) "" else d.id; draw() }
        return card
    }

    private fun inside(col: LinearLayout, d: DraftLogic.Draft) {
        if (d.note.isNotBlank()) col.addView(MailActivity.plainText(this, pal, d.note).apply { setPadding(0, dp(12), 0, 0) })
        if (d.hidden.isNotBlank() && d.body.isBlank()) col.addView(MailActivity.plainText(this, pal, d.hidden).apply { setPadding(0, dp(12), 0, 0) })
        else {
            DraftLogic.fields(d).forEach { (name, value) ->
                val row = Ui.hbox(this).apply { gravity = Gravity.TOP; setPadding(0, dp(if (name == "To") 12 else 4), 0, 0) }
                row.addView(Ui.text(this, name, 14f, pal.muted), LinearLayout.LayoutParams((dp(72) * resources.configuration.fontScale.coerceAtLeast(1f)).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
                row.addView(Ui.text(this, value, 14f, pal.ink), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                col.addView(row)
            }
            if (typing != "change") col.addView(MailActivity.plainText(this, pal, d.body).apply { setPadding(0, dp(14), 0, 0) })
        }
        if (typing.isNotEmpty()) { col.addView(editor(d), full(12)); return }
        val dark = TodayLook.dark(this)
        if (d.gmail) {
            MailBar.gmailButton(this, d.link, dark, 1f) { say(it) }?.let { col.addView(it, full(16)) }
            return
        }
        if (d.canSend) {
            col.addView(TodayLook.button(this, "Review and send", TodayLook.main(TodayLook.side(dark), dark), filled = true, sp = 16f, minDp = 56) {
                SendActivity.open(this, d.id)
            }, full(16))
        }
        val row = TodayLook.Grid(this, dp(8))
        if (DraftLogic.canChange(d)) {
            row.addView(second("Change") { startTyping(d, "change", d.body) })
            row.addView(second("Ask for a rewrite") { startTyping(d, "ask", "") })
        }
        row.addView(second("Drop") { drop(d) })
        col.addView(row, full(if (d.canSend) 8 else 16))
    }

    private fun editor(d: DraftLogic.Draft): View {
        val col = Ui.vbox(this)
        val field = EditText(this).apply {
            setText(typed)
            setSelection(text.length)
            hint = if (typing == "change") "The message" else "What should change?"
            contentDescription = hint
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(pal.ink)
            setHintTextColor(pal.muted)
            textSize = 16f
            minLines = if (typing == "change") 6 else 2
            gravity = Gravity.TOP
            background = TodayLook.field(context)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) { typed = s?.toString().orEmpty() }
            })
        }
        col.addView(field, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val label = if (typing == "change") "Save the draft" else "Ask a worker"
        val dark = TodayLook.dark(this)
        col.addView(TodayLook.button(this, label, TodayLook.main(TodayLook.side(dark), dark), filled = true, sp = 16f, minDp = 56) {
            val words = typed.trim()
            if (words.isEmpty()) say("Type it first.")
            else (edit.on ?: d).let { on -> post(if (typing == "change") DraftLogic.change(on, words) else DraftLogic.ask(on, words)) { doneTyping() } }
        }, full(12))
        col.addView(second("Cancel") { stopTyping() }, full(8))
        field.post { field.requestFocus() }
        return col
    }

    private fun second(label: String, onClick: (View) -> Unit) =
        TodayLook.button(this, label, TodayLook.side(TodayLook.dark(this)), filled = false, sp = 15f, onClick = onClick)

    private fun startTyping(d: DraftLogic.Draft, what: String, text: String) { edit.on = d; typing = what; typed = text; back.isEnabled = true; draw() }

    private fun doneTyping() { edit.on = null; typing = ""; typed = ""; back.isEnabled = false }

    private fun stopTyping() { doneTyping(); draw() }

    private fun drop(d: DraftLogic.Draft) = post(DraftLogic.drop(d)) { openId = "" }

    /** One write at a time. `then` runs only when the laptop took it, so typed words are never lost to a refusal. */
    private fun post(body: Map<String, String>, then: () -> Unit) {
        if (busy) return
        busy = true
        val id = edit.unanswered?.takeIf { it.first == body }?.second ?: java.util.UUID.randomUUID().toString().replace("-", "")
        edit.unanswered = body to id
        Thread {
            val got: Pair<Int, JSONObject>? = try { api.postJson(DraftLogic.POST, JSONObject(body).put("client_id", id)) } catch (e: Exception) { null }
            runOnUiThread {
                busy = false
                // On a screen built again meanwhile the words stay, and a second tap carries the same id.
                if (isDestroyed) return@runOnUiThread
                if (got != null) edit.unanswered = null
                val ok = got != null && got.first in 200..299
                if (ok) { then(); draw(); load() }
                val undo = got?.second?.optString("undo").orEmpty()
                say(if (got == null) DraftLogic.NO_ANSWER else DraftLogic.said(got.first, got.second.optString("message")),
                    if (ok && undo == "keep") got!!.second.optString("undo_label").ifBlank { "Undo" } else "") {
                    post(DraftLogic.keep(body.getValue("id"))) { }
                }
            }
        }.start()
    }

    fun say(words: String, action: String = "", onAction: () -> Unit = { }) {
        if (isLocked) return
        Snackbar.make(root, words, if (action.isBlank()) Snackbar.LENGTH_LONG else 8000).apply {
            if (action.isNotBlank()) setAction(action) { onAction() }
        }.show()
    }

    private fun muted(text: String): View = Ui.text(this, text, 14.5f, pal.muted).apply { setPadding(0, dp(4), 0, 0) }
    private fun full(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    companion object {
        const val ID = "id"
        /** A send ended since the list was read, so it is read again when he comes back. */
        @Volatile var stale = false

        fun open(c: Context, id: String = "") = c.startActivity(Intent(c, DraftsActivity::class.java).putExtra(ID, id))
    }
}
