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
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.snackbar.Snackbar
import org.json.JSONObject

/**
 * Every draft a worker wrote for him, whole: who it goes to, from which account, and the full text (Switchboard 2.0.0,
 * rt-31cfdc5bba6f). He can change it, ask for a rewrite, or drop it, with Undo. Nothing on this screen sends: Send opens
 * SendActivity, which reads the email again from the laptop. Screenshots are blocked and nothing is saved on the phone.
 */
class DraftsActivity : LockedActivity() {

    private lateinit var api: Api
    private lateinit var pal: Palette
    private lateinit var list: LinearLayout
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var root: LinearLayout
    private var drafts: List<DraftLogic.Draft> = emptyList()
    private var line = ""
    private var openId = ""
    private var loaded = false
    private var seq = 0
    private var busy = false

    /** What he is typing: "change" or "ask" on `openId`. Kept while the app is away, so a lock never loses it. */
    private var typing = ""
    private var typed = ""
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { stopTyping() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MailActivity.blockScreenshots(this)
        api = Api(prefs)
        pal = Palette(this)
        openId = intent.getStringExtra(ID).orEmpty()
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

    override fun onStart() {
        super.onStart()
        MailActivity.blockScreenshots(this)
    }

    override fun onUnlockedContent() {
        if (loaded && !stale) return
        loaded = true
        stale = false
        load()
    }

    fun load() {
        val mine = ++seq
        swipe.isRefreshing = true
        Thread {
            val got: Any = try { api.getJson(DraftLogic.LIST, 40) } catch (e: Api.Failed) {
                e.body?.optString("message").orEmpty().ifBlank { e.plain() }
            } catch (e: Api.Unpaired) { "Pair the laptop first (menu, Pair again)." }
            catch (e: Exception) { "Cannot reach the laptop. Pull down to try again." }
            runOnUiThread {
                if (isDestroyed || mine != seq) return@runOnUiThread
                swipe.isRefreshing = false
                if (got is JSONObject) {
                    drafts = DraftLogic.parse(got)
                    line = MailLogic.plain(got.optString("line"))
                    if (typing.isEmpty()) draw()
                } else if (drafts.isEmpty()) {
                    list.removeAllViews()
                    list.addView(muted(got.toString()))
                } else say(got.toString())
            }
        }.start()
    }

    private fun draw() {
        list.removeAllViews()
        if (drafts.isEmpty()) {
            list.addView(muted("No drafts are waiting."))
            return
        }
        drafts.forEach { d -> list.addView(card(d), full(8)) }
        if (line.isNotBlank()) list.addView(muted(line).apply { setPadding(dp(4), dp(14), dp(4), dp(16)) })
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
        if (d.hidden.isNotBlank()) col.addView(MailActivity.plainText(this, pal, d.hidden).apply { setPadding(0, dp(12), 0, 0) })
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
        if (d.canSend) {
            val dark = TodayLook.dark(this)
            col.addView(TodayLook.button(this, "Review and send", TodayLook.main(TodayLook.side(dark), dark), filled = true, sp = 16f, minDp = 56) {
                SendActivity.open(this, d.id)
            }, full(16))
        }
        val row = TodayLook.Grid(this, dp(8))
        if (DraftLogic.canChange(d)) {
            row.addView(second("Change") { startTyping("change", d.body) })
            row.addView(second("Ask for a rewrite") { startTyping("ask", "") })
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
            else post(if (typing == "change") DraftLogic.change(d, words) else DraftLogic.ask(d, words)) { typing = ""; typed = ""; back.isEnabled = false }
        }, full(12))
        col.addView(second("Cancel") { stopTyping() }, full(8))
        field.post { field.requestFocus() }
        return col
    }

    private fun second(label: String, onClick: (View) -> Unit) =
        TodayLook.button(this, label, TodayLook.side(TodayLook.dark(this)), filled = false, sp = 15f, onClick = onClick)

    private fun startTyping(what: String, text: String) { typing = what; typed = text; back.isEnabled = true; draw() }

    private fun stopTyping() { typing = ""; typed = ""; back.isEnabled = false; draw() }

    private fun drop(d: DraftLogic.Draft) = post(DraftLogic.drop(d)) { openId = "" }

    /** The write still waiting to be answered, and its id. */
    private var unanswered: Pair<Map<String, String>, String>? = null

    /** One write at a time. `then` runs only when the laptop took it, so typed words are never lost to a refusal. */
    private fun post(body: Map<String, String>, then: () -> Unit) {
        if (busy) return
        busy = true
        if (unanswered?.first != body) unanswered = body to java.util.UUID.randomUUID().toString().replace("-", "")
        val id = unanswered!!.second
        Thread {
            val got: Pair<Int, JSONObject>? = try { api.postJson(DraftLogic.POST, JSONObject(body).put("client_id", id)) } catch (e: Exception) { null }
            runOnUiThread {
                busy = false
                if (got != null) unanswered = null
                if (isDestroyed) return@runOnUiThread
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
