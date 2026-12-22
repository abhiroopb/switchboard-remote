package app.pmosinbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.textclassifier.TextClassifier
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * One whole message, read from the laptop when he opens it and never saved on the phone (Switchboard 2.0.0,
 * rt-31cfdc5bba6f). Screenshots, screen sharing and the recents picture are blocked. The text is plain: no picture is
 * fetched and no link in it can be tapped. "Open in Email" is the only way out, to the message in its own app.
 */
class MailActivity : LockedActivity() {

    private lateinit var api: Api
    private lateinit var pal: Palette
    private lateinit var box: LinearLayout
    private var loaded = false
    private var seq = 0
    private val key get() = intent.getStringExtra(KEY).orEmpty()
    private val source get() = intent.getStringExtra(SOURCE).orEmpty().ifBlank { "Message" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blockScreenshots(this)
        api = Api(prefs)
        pal = Palette(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(pal.bg) }
        val bar = Ui.hbox(this).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        bar.addView(Ui.iconButton(this, R.drawable.ic_back, "Back") { finish() })
        bar.addView(Ui.text(this, source, 20f, pal.ink, bold = true).apply { isAccessibilityHeading = true },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        box = Ui.vbox(this, 16, 8)
        root.addView(Ui.column(ScrollView(this).apply { addView(box); isFillViewport = true }, 720),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        blockScreenshots(this)   // applyRecents clears the flag on older Android while the lock is off
    }

    override fun onUnlockedContent() {
        if (loaded) return
        loaded = true
        load()
    }

    private fun load() {
        val mine = ++seq
        box.removeAllViews()
        box.addView(muted("Reading it from your laptop."))
        Thread {
            val got: Any = try { api.getJson(MailLogic.path(key), 40) } catch (e: Api.Failed) {
                e.body?.optString("message").orEmpty().ifBlank { e.plain() }
            } catch (e: Api.Unpaired) { "Pair the laptop first (menu, Pair again)." } catch (e: Exception) { "Cannot reach the laptop." }
            runOnUiThread {
                if (isDestroyed || mine != seq) return@runOnUiThread
                box.removeAllViews()
                if (got is JSONObject) show(MailLogic.parse(got)) else {
                    box.addView(muted(got.toString()))
                    box.addView(Ui.button(this, "Try again", "tonal") { load() }, wrap(12))
                }
            }
        }.start()
    }

    private fun show(m: MailLogic.Whole) {
        box.addView(Ui.text(this, m.title, 24f, pal.ink, bold = true).apply { isAccessibilityHeading = true; setPadding(dp(4), 0, dp(4), 0); TodayLook.balance(this) })
        val at = if (m.at == 0L) "" else android.text.format.DateUtils.formatDateTime(this, m.at,
            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or
                android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_ALL)
        listOf(m.who, at).filter { it.isNotBlank() }.joinToString(" · ").let { if (it.isNotBlank()) box.addView(muted(it)) }
        if (m.files.isNotEmpty()) box.addView(muted("Attached: " + m.files.joinToString(", ")))
        if (m.warning.isNotBlank()) box.addView(Ui.text(this, m.warning, 15f, pal.error).apply { setPadding(dp(4), dp(12), dp(4), 0) })
        if (m.hidden.isNotBlank()) box.addView(plainText(this, pal, m.hidden).apply(paper), full(16))
        else box.addView(plainText(this, pal, m.body).apply(paper), full(16))
        if (m.cut) box.addView(muted("The rest is long. Open it in its own app to read all of it."))
        val dark = TodayLook.dark(this)
        val go = m.hidden.isNotBlank()   // nothing to read here, so opening it is the one thing to do
        if (m.link.isNotBlank()) box.addView(TodayLook.button(this, "Open in $source",
            TodayLook.side(dark).let { if (go) TodayLook.main(it, dark) else it }, filled = go, sp = 16f, minDp = if (go) 56 else 48) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(m.link))) } catch (e: Exception) { }
        }, full(12))
    }

    private fun muted(text: String): View = Ui.text(this, text, 14.5f, pal.muted).apply { setPadding(dp(4), dp(6), dp(4), 0) }

    /** What the message sits on. */
    private val paper: TextView.() -> Unit = {
        background = TodayLook.round(context, pal.card, TodayLook.skin(pal.night).radius)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    private fun full(top: Int) = TodayLook.wide(dp(top)).apply { bottomMargin = dp(8) }

    private fun wrap(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top); bottomMargin = dp(16) }

    companion object {
        const val KEY = "key"
        const val SOURCE = "source"

        /** `key` is a Today item's `message`, `source` its `source` ("Email"). */
        fun open(c: Context, key: String, source: String) =
            c.startActivity(Intent(c, MailActivity::class.java).putExtra(KEY, key).putExtra(SOURCE, source))

        fun blockScreenshots(a: android.app.Activity) = a.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        /** Someone's words as text only: no link, number or address in them can be tapped, and Android suggests nothing. */
        fun plainText(c: Context, pal: Palette, words: String): TextView = Ui.text(c, words, 16f, pal.ink).apply {
            autoLinkMask = 0
            linksClickable = false
            setTextClassifier(TextClassifier.NO_OP)
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.25f)
        }
    }
}
