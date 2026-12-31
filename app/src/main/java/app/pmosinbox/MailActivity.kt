package app.pmosinbox

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.view.textclassifier.TextClassifier
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One whole message, from the phone's own copy at once and from the laptop behind it (Switchboard 2.0.0, rt-31cfdc5bba6f). The text is plain: no picture is fetched and no link in it can be tapped. Gmail's
 * website is the only way out (GmailSite). All of it shows and can be pictured (Abhi, Wed Dec 30 2026: "Don't worry about hiding
 * anything in Switchboard. It's my personal app so just show everything").
 * Every email button in the app lands here (rt-cf19fb9d5169): the Gmail app can't open one email from a link. So does every
 * "Open the email" link. What he can do about it stays under it, whatever the email is doing (MailBar).
 */
class MailActivity : LockedActivity() {

    private lateinit var api: Api
    private lateinit var pal: Palette
    private lateinit var box: LinearLayout
    private lateinit var choices: MailBar
    private var loaded = false
    private var seq = 0
    private val key get() = intent.getStringExtra(KEY).orEmpty()
    private val title get() = intent.getStringExtra(TITLE).orEmpty()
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
        choices = MailBar(this, api, key, ActionSheet(this, api, object : ActionSheet.Where {
            override val page get() = "mail"
            override val anchor get() = root
            override val stale get() = false
            override fun changed() { if (loaded) choices.draw() }
            override fun ask() {}
            // A tap closes the email. What came of it, and Undo, show on the page he comes back to.
            override fun left(i: TodayItem) = finish()
            override fun closed(i: TodayItem) = finish()
            override fun back(i: TodayItem, line: String) {}
        }), prefs.textPercent / 100f) { LockedActivity.tell(it) }
        choices.site = intent.getStringExtra(LINK).orEmpty()
        root.addView(Ui.column(choices.view, 720), TodayLook.wide())
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = Ui.barInsets(insets, withIme = false)
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            Ui.consumed(insets)
        }
        setContentView(root)
    }

    override fun onUnlockedContent() {
        if (loaded) return
        loaded = true
        choices.open()
        load()
    }

    private fun load() {
        val mine = ++seq
        val scale = prefs.textPercent / 100f
        box.removeAllViews()
        box.addView(MailParts.muted(this, pal, scale, MailParts.LOADING))
        val store = CardStore.at(filesDir)
        Thread {
            val had = MailLogic.kept(store, key, title)
            if (had != null) runOnUiThread {
                if (isDestroyed || mine != seq) return@runOnUiThread
                box.removeAllViews()
                MailParts.show(this, pal, scale, box, had.first, heading = had.first.title, age = CardRules.age(had.second, System.currentTimeMillis()))
                choices.site = had.first.link
            }
            val ticket = store.ticket()
            val (whole, why) = MailLogic.read(api, key, title) { store.put(CardStore.Kind.MAIL, key, "", it.toString(), System.currentTimeMillis(), ticket) }
            runOnUiThread {
                if (isDestroyed || mine != seq || whole == null && had != null) return@runOnUiThread     // the kept one stays, with its age
                if (whole == had?.first && had != null && CardRules.age(had.second, System.currentTimeMillis()).isEmpty()) return@runOnUiThread
                box.removeAllViews()
                if (whole != null) { MailParts.show(this, pal, scale, box, whole, heading = whole.title); choices.site = whole.link }
                else if (MailLogic.olderLaptop(key, why)) box.addView(TodayLook.button(this, "Open the email's page",
                    TodayLook.main(TodayLook.side(pal.night), pal.night), filled = true, sp = 16f * scale) { Opener.oldPage(this, api, key) }, TodayLook.wide(dp(12)))
                else MailParts.failed(this, pal, scale, box, why) { load() }
            }
        }.start()
    }

    companion object {
        const val KEY = "key"
        const val SOURCE = "source"
        const val TITLE = "title"
        const val LINK = "link"

        /** A nudge's whole email. */
        fun openNudge(c: Context, i: NudgesLogic.Item) {
            if (!again(MailLogic.NUDGE + i.id)) c.startActivity(Intent(c, MailActivity::class.java)
                .putExtra(KEY, MailLogic.NUDGE + i.id).putExtra(SOURCE, "Email").putExtra(TITLE, i.title).putExtra(LINK, i.link))
        }

        /** An email from an "Open the email" link in the CoS chat, a briefing or a report. `key` is MailLogic.linked's. */
        fun openLinked(c: Context, key: String) { if (again(key)) return; c.startActivity(Intent(c, MailActivity::class.java).putExtra(KEY, key).putExtra(SOURCE, "Email")) }

        /** A second tap on the same link while its page is still opening: one page is enough (code review). */
        private fun again(key: String): Boolean {
            val now = android.os.SystemClock.uptimeMillis()
            return (key == lastKey && now - lastAt < 1000L).also { lastKey = key; lastAt = now }
        }
        private var lastKey = ""
        private var lastAt = 0L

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
