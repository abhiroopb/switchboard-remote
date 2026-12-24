package app.pmosinbox

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.view.textclassifier.TextClassifier
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One whole message, read from the laptop when he opens it and never saved on the phone (Switchboard 2.0.0,
 * rt-31cfdc5bba6f). The text is plain: no picture is fetched and no link in it can be tapped. Gmail's website and the
 * Gmail app are the only ways out (GmailSite). Screenshots work here since 2.0.0's fix build, on his word (Thu Dec 24 2026),
 * except for an email that may hold a code, a password or a key (SecretLook).
 * Every email button in the app lands here (rt-cf19fb9d5169): the Gmail app can't open one email from a link.
 */
class MailActivity : LockedActivity() {

    private lateinit var api: Api
    private lateinit var pal: Palette
    private lateinit var box: LinearLayout
    private var loaded = false
    private var seq = 0
    private val key get() = intent.getStringExtra(KEY).orEmpty()
    private val title get() = intent.getStringExtra(TITLE).orEmpty()
    private val site get() = MailLogic.safeLink(intent.getStringExtra(LINK).orEmpty())
    private val source get() = intent.getStringExtra(SOURCE).orEmpty().ifBlank { "Message" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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

    private var holds = false
    override fun onStart() {
        super.onStart()
        if (holds) blockScreenshots(this)   // applyRecents clears the flag on older Android while the lock is off
    }

    override fun onUnlockedContent() {
        if (loaded) return
        loaded = true
        load()
    }

    private fun load() {
        val mine = ++seq
        box.removeAllViews()
        box.addView(MailParts.muted(this, pal, 1f, MailParts.LOADING))
        Thread {
            val (whole, why) = MailLogic.read(api, key, title)
            runOnUiThread {
                if (isDestroyed || mine != seq) return@runOnUiThread
                box.removeAllViews()
                holds = whole != null && SecretLook.holds(whole.title + "\n" + whole.body)
                if (holds) blockScreenshots(this)
                if (whole != null) MailParts.show(this, pal, 1f, box, whole, heading = whole.title)
                else MailParts.failed(this, pal, 1f, box, why, site) { load() }
            }
        }.start()
    }

    companion object {
        const val KEY = "key"
        const val SOURCE = "source"
        const val TITLE = "title"
        const val LINK = "link"

        /** A nudge's whole email. */
        fun openNudge(c: Context, i: NudgesLogic.Item) = c.startActivity(Intent(c, MailActivity::class.java)
            .putExtra(KEY, MailLogic.NUDGE + i.id).putExtra(SOURCE, "Email").putExtra(TITLE, i.title).putExtra(LINK, i.link))

        /** For a page that shows a sign-in code, a password or a key, and nothing else. */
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
