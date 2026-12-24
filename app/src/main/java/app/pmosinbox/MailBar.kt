package app.pmosinbox

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import org.json.JSONObject

/**
 * The choices under an open email, fixed at the bottom however long the email is (2.0.0's last build, rt-548377e78567). Abhi, Thu
 * Dec 24 2026: "When the email card is opened. Ensure the action buttons are there". It is the same on every way in: a card on
 * Today, Later or Handled, the Nudges list, an alert, and an "Open the email" link.
 *
 * The laptop picks the choices and names them (today_actions.bar), and this draws them. There is no rule here about which
 * one fits. The ways out to Gmail are the app's own, so they are there with the laptop away too.
 */
class MailBar(private val host: LockedActivity, private val api: Api, private val key: String, private val acts: ActionSheet,
              private val scale: Float, private val say: (String) -> Unit) {

    private val pal = Palette(host)
    private val dark = TodayLook.dark(host)
    private val box = Ui.vbox(host, 20, 0).apply { setPadding(paddingLeft, Ui.dp(host, 12), paddingRight, Ui.dp(host, 8)) }
    private var settled = 0L
    val view: View = capped(host, box) { android.os.SystemClock.uptimeMillis() < settled }
    /** The email's address on Gmail's website, from whichever answer had it first. */
    var site = ""
        set(v) { val safe = MailLogic.safeLink(v); if (safe.isNotEmpty() && safe != field) { field = safe; refresh() } }
    /** False where a box for his own words is already under the bar. */
    var ownWords = true
    private var problem: MailBars.Trouble? = null
    private var loading = false
    private var drawn = ""

    /** What is known now, and the laptop's answer when it comes. Asked for each time it opens: the choices move with the email. */
    fun open() { draw(); load() }

    private fun load() {
        if (loading) return
        loading = true
        problem = null
        Thread {
            var trouble: MailBars.Trouble? = null
            val got = try { MailBars.read(api.getJson(MailBars.path(key), 20)).also { if (it == null) trouble = MailBars.trouble(0, "") } }
                catch (e: Api.Failed) { trouble = MailBars.trouble(e.code, e.body?.optString("message").orEmpty()); null }
                catch (e: Exception) { trouble = MailBars.trouble(0, ""); null }
            host.runOnUiThread {
                loading = false
                if (host.isFinishing || host.isDestroyed) return@runOnUiThread
                problem = trouble
                if (got != null) MailBars.keep(key, got) else if (trouble?.gone == true) MailBars.forget(key)
                refresh()
            }
        }.start()
    }

    /** All the bar draws, and what its buttons send with a tap. */
    private fun face(item: TodayItem?) = (listOf("key", "version", "stamp", "tier", "link", "bar", "more", "work").map { item?.json?.optString(it) } + listOf(item?.let { ActionSheet.doing(it.key) }, problem, site)).joinToString("\n")

    /** Drawn again only when something in it changed. Its buttons may have moved then, so a tap already on its way is dropped
     *  (code review), as on a card (TodaySheet.settle). */
    private fun refresh() {
        if (box.childCount > 0 && face(MailBars.of(key)) == drawn) return
        if (box.childCount > 0) settled = android.os.SystemClock.uptimeMillis() + SETTLE_MS
        draw()
    }

    fun draw() {
        box.removeAllViews()
        val item = MailBars.of(key)
        drawn = face(item)
        val side = TodayLook.side(dark)
        val bar = item?.bar.orEmpty()
        val views = ArrayList<View>()
        if (item != null) {
            (ActionSheet.doing(item.key) ?: if (item.json.optJSONObject("work")?.optString("state") == "working") WORKING else null)
                ?.let { box.addView(MailParts.muted(host, pal, scale, it).apply { setPadding(0, 0, 0, Ui.dp(host, 8)) }) }
            val lead = TodayLogic.leads(bar, item.row.tier)
            for (b in bar) {
                val main = b == lead
                val v = acts.button(item, b, if (main) TodayLook.main(side, dark) else side, (if (main) 17f else 15f) * scale, filled = main, minDp = if (main) 56 else 48) { ask(item, it) }
                if (main) box.addView(v, TodayLook.wide()) else views.add(v)
            }
            if (item.more.isNotEmpty()) views.add(moreButton(host, dark, scale, item.more, { acts.wait(item, it) }) { b -> if (b.asks.isNotEmpty()) ask(item, b) else acts.run(item, b, "") })
            if (ownWords) views.add(TodayLook.button(host, "Something else", side, filled = false, sp = 15f * scale) { ask(item, item.buttons.last()) })
        } else (if (problem == null) WAIT else problem?.line.orEmpty()).takeIf { it.isNotEmpty() }
            ?.let { box.addView(MailParts.muted(host, pal, scale, it).apply { setPadding(0, 0, 0, Ui.dp(host, 4)) }) }
        if (item == null && problem?.again == true) views.add(TodayLook.button(host, "Get the choices again", side, filled = false, sp = 15f * scale) { load(); draw() })
        gmailButton(host, site.ifEmpty { item?.link.orEmpty() }, dark, scale, say)?.let { views.add(it) }
        if (views.isNotEmpty()) box.addView(acts.flow(views), TodayLook.wide(if (box.childCount > 0) Ui.dp(host, 8) else 0))
        box.visibility = if (box.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun ask(i: TodayItem, b: TodayLogic.Button) = WordsSheet.show(host, i.key + " " + b.id, b.label, i.title, b.asks) { text, back -> acts.run(i, b, text, back = back) }

    companion object {
        const val WAIT = "Getting the choices for this email…"
        private const val SETTLE_MS = 500L
        const val WORKING = "PM OS is on it."

        /** As tall as its buttons, up to a share of the screen, and then it scrolls by itself: the email always has room over it.
         *  A touch that starts while `settling` does nothing, whole. */
        fun capped(a: LockedActivity, inside: View, settling: () -> Boolean = { false }): ScrollView = object : ScrollView(a) {
            private var deaf = false
            override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean {
                if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) deaf = settling()
                return deaf || super.dispatchTouchEvent(e)
            }
            override fun onMeasure(w: Int, h: Int) {
                val most = (a.resources.displayMetrics.heightPixels * MOST_OF_SCREEN).toInt()
                val given = View.MeasureSpec.getSize(h)
                val room = if (View.MeasureSpec.getMode(h) == View.MeasureSpec.UNSPECIFIED) most else minOf(given, most)
                super.onMeasure(w, View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST))
            }
        }.apply { addView(inside); isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(Ui.dp(a, 16)); isScrollbarFadingEnabled = false }
        private const val MOST_OF_SCREEN = 0.42f

        /** One way out to Gmail, said for what each does: its website has this email, and its app only opens at the inbox. */
        fun gmailButton(a: LockedActivity, link: String, dark: Boolean, scale: Float, say: (String) -> Unit): View? {
            if (MailLogic.safeLink(link).isEmpty()) return null
            fun site() { if (!GmailSite.open(a, link)) say(GmailSite.NO_BROWSER) }
            return TodayLook.button(a, "Open in Gmail", TodayLook.side(dark), filled = false, sp = 15f * scale) { v ->
                if (!GmailSite.hasApp(a)) { site(); return@button }
                val menu = PopupMenu(a, v)
                menu.menu.add(0, 0, 0, "This email on Gmail's website")
                menu.menu.add(0, 1, 1, "The Gmail app's inbox")
                menu.setOnMenuItemClickListener { m -> if (m.itemId == 0) site() else if (!GmailSite.openApp(a)) say("The Gmail app didn't open."); true }
                a.track(menu).show()
            }
        }

        /** What still fits a finished email and doesn't belong on its face, such as "Not me" on one he cleared. */
        fun moreButton(a: LockedActivity, dark: Boolean, scale: Float, more: List<TodayLogic.Button>, wait: (TodayLogic.Button) -> String,
                       go: (TodayLogic.Button) -> Unit): View =
            TodayLook.button(a, "More", TodayLook.side(dark), filled = false, sp = 15f * scale) { v ->
                val menu = PopupMenu(a, v)
                more.forEachIndexed { n, b -> menu.menu.add(0, n, n, b.label + wait(b)) }
                menu.setOnMenuItemClickListener { m -> more.getOrNull(m.itemId)?.let(go); true }
                a.track(menu).show()
            }.apply { contentDescription = "More choices" }
    }
}

/** The choices for each email, in memory only, so they show at once when he opens one from the list. Main thread. */
object MailBars {
    private val kept = object : LinkedHashMap<String, TodayItem>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, TodayItem>?) = size > MOST
    }
    private const val MOST = 400

    fun path(key: String): String = "/api/today/bar?key=" + java.net.URLEncoder.encode(key, "UTF-8")

    /** One email has one name here, whichever page names it: "msg:gmail:1a2b", "nudge:done-1a2b" and "mail:1a2b". */
    fun name(key: String): String = key.substringAfterLast(':').removePrefix("done-")

    /** The laptop's answer, or null when it has no item in it. */
    fun read(json: JSONObject): TodayItem? = json.optJSONObject("card")?.let { TodayItem(it) }?.takeIf { it.key.isNotEmpty() }

    /** Why the choices aren't here: what to say, whether another try can help, and whether the email left his lists. */
    data class Trouble(val line: String, val again: Boolean, val gone: Boolean = false)

    /** `code` is the laptop's answer, 0 for none. An older laptop has no such page (404): the way to Gmail is there, and nothing
     *  is wrong to him. A refusal is said in the laptop's own words. */
    fun trouble(code: Int, said: String): Trouble = when {
        code == 404 -> Trouble("", again = false)
        code == 409 -> Trouble(said.ifBlank { "This email is no longer on your list." }, again = false, gone = true)
        code == 0 -> Trouble("The laptop didn't answer, so its choices aren't here.", again = true)
        else -> Trouble(said.ifBlank { "The laptop couldn't get the choices for this email." }, again = true)
    }

    fun forget(key: String) { kept.remove(name(key)) }
    fun forgetAll() = kept.clear()

    fun keep(key: String, item: TodayItem) { kept[name(key)] = item }

    /** The Today list came. A list from an older laptop has no choices for an email, and says nothing here. */
    fun keep(items: List<TodayItem>) { for (i in items) if (i.message.isNotEmpty() && i.bar.isNotEmpty()) kept[name(i.message)] = i }

    fun of(key: String): TodayItem? = kept[name(key)]
}
