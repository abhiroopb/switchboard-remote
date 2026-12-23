package app.pmosinbox

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The page a tapped notification opens on (2.0.0, rt-8bc4d183cd7d). It shows the alert's own words at once, and steps aside
 * for the card as soon as the list has it. With no card it says why, and after a failed load it has Try again, so a tap
 * never ends on an empty page. A fold shows a list of just its alerts. It lies over the first tab, behind the app lock,
 * and only MainActivity.consumeIntent opens it, after it has checked the app's own nonce.
 */
class AlertScreen(private val host: MainActivity) {

    private var alert: Alert? = null
    /** The fold this one was picked from, for Back. */
    private var from: Alert? = null
    /** The fold to come back to once the card opened from it is closed. */
    private var behind: Alert? = null
    private var view: View? = null
    private var asked = AlertTap.Asked.NO
    private var problem = ""
    /** When he tapped, or tried again. Each asks the laptop for its list anew. */
    var since = 0L
        private set
    private var drawn: Pair<Alert, AlertTap.Step?>? = null
    /** Only the newest question to the laptop may answer. */
    private var turn = 0
    private var secure = false

    /** What is on screen, for a restart of the app's screen (dark at sunset). */
    val showing: Alert? get() = alert

    fun open(a: Alert) { host.dismissDialogs(typed = false); go(a, null) }

    private fun go(a: Alert, parent: Alert?) {
        drop()
        when (AlertTap.where(a)) {
            AlertTap.Where.COS -> { host.select(MainActivity.TAB_COS); return }
            AlertTap.Where.CARD -> {}
            else -> { alert = a; from = parent; host.select(MainActivity.TAB_INBOX); return }
        }
        alert = a
        from = parent
        since = SystemClock.elapsedRealtime()
        host.select(MainActivity.TAB_INBOX)   // comes back through at(), which looks for the card
        host.window.decorView.postDelayed(tick, TICK_MS)
    }

    /** A tab came on screen. This page belongs over the first one only. */
    fun at(tab: Int) {
        if (tab != MainActivity.TAB_INBOX) drop() else look()
    }

    /** The first tab has a new list, or a saved one. */
    fun moved() {
        if (alert == null) return
        if (problem.isNotEmpty()) { problem = ""; asked = AlertTap.Asked.NO }
        look()
    }

    /** Its list did not load. */
    fun trouble(why: String) {
        if (alert == null) return
        problem = if (why == Poller.RECONNECTING) "" else why
        look()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (alert == null) return
            if (!host.isLocked && host.started) look()
            host.window.decorView.postDelayed(this, TICK_MS)
        }
    }

    private fun look() {
        val a = alert ?: return
        if (host.isLocked || !host.started) return
        if (AlertTap.where(a) != AlertTap.Where.CARD) { draw(a, null); return }
        val found = host.seekCard(a)
        if (found == AlertTap.Found.OPENED) { opened(); return }
        if (found == AlertTap.Found.ABSENT && asked == AlertTap.Asked.NO) ask(a)
        draw(a, AlertTap.step(found, asked, problem, AlertTap.age(a, System.currentTimeMillis()), SystemClock.elapsedRealtime() - since))
    }

    private fun opened() { val list = from; drop(); behind = list }

    /** Not on the list: the laptop is asked for it by name, which finds one that is settled. The older Inbox has no such page. */
    private fun ask(a: Alert) {
        if (a.key.isEmpty() || a.key.startsWith("quiet:") || !host.showsToday) { asked = AlertTap.Asked.NOTHING; return }
        asked = AlertTap.Asked.WAITING
        val mine = ++turn
        Thread {
            var why = ""
            val card = try { host.api.getJson(TodayApi.item(a.key), timeoutS = 20).optJSONObject("card") }
                catch (e: Api.Failed) { if (e.code >= 500) why = e.plain(); null }
                catch (e: Api.Unpaired) { why = "Not paired. Open Settings and pick Pair again."; null }
                catch (e: Exception) { why = "The laptop is out of reach."; null }
            host.runOnUiThread {
                if (mine != turn || alert !== a || host.isFinishing || host.isDestroyed) return@runOnUiThread
                val item = card?.let { TodayItem(it) }?.takeIf { it.key.isNotEmpty() && it.title.isNotEmpty() && !AlertTap.older(a, closedAt(card)) }
                if (item != null) {
                    // Locked or left meanwhile: asked again once he is back.
                    if (host.isLocked || !host.started) asked = AlertTap.Asked.NO else { host.openCard(item); opened() }
                    return@runOnUiThread
                }
                asked = AlertTap.Asked.NOTHING
                problem = why
                look()
            }
        }.start()
    }

    private fun again() {
        problem = ""
        asked = AlertTap.Asked.NO
        turn++
        since = SystemClock.elapsedRealtime()
        alert?.let { draw(it, AlertTap.Step.LOADING) }
        host.askList()
    }

    /** Back, from this page or from the card a fold's list opened. */
    fun back(): Boolean {
        if (alert == null) return false
        val list = from
        if (list != null) go(list, null) else drop()
        return true
    }

    /** A card opened from a fold's list was closed with Back: the list again. */
    fun closed() { behind?.let { behind = null; go(it, null) } }

    /** Another card opened: Back from that one goes to the page, not to a fold's list from before. */
    fun other() { behind = null }

    fun drop() {
        if (secure) { secure = false; host.secureAlert(false) }
        host.window.decorView.removeCallbacks(tick)
        (view?.parent as? ViewGroup)?.removeView(view)
        view = null
        alert = null
        from = null
        behind = null
        drawn = null
        problem = ""
        asked = AlertTap.Asked.NO
        turn++
    }

    // --- drawing --------------------------------------------------------------------------------------------------------

    private fun draw(a: Alert, step: AlertTap.Step?) {
        val line = step?.let { AlertTap.line(it, a, problem) }.orEmpty()
        view?.let { if (drawn == a to step && it.parent != null && it.tag == line) return }
        drawn = a to step
        (view?.parent as? ViewGroup)?.removeView(view)
        val dark = TodayLook.dark(host)
        val skin = TodayLook.skin(dark)
        val scale = host.prefs.textPercent / 100f
        val box = Ui.vbox(host, 20, 0)
        box.addView(Ui.text(host, a.title, 24f * scale, skin.ink).apply {
            typeface = TodayLook.face(host, 700)
            isAccessibilityHeading = true
            setPadding(0, Ui.dp(host, 20), 0, Ui.dp(host, 6))
        })
        if (a.items.isEmpty()) box.addView(Ui.text(host, if (a.id > 0) "Alert from ${host.clockText(a.id)}" else "Alert", 14f * scale, skin.quiet))
        if (a.body.isNotBlank()) box.addView(Ui.text(host, a.body, 17f * scale, skin.ink).apply {
            setPadding(0, Ui.dp(host, 16), 0, 0)
            setLineSpacing(0f, 1.25f)
            setTextIsSelectable(true)
        })
        for (one in a.items) box.addView(row(one, a, skin, scale), TodayLook.wide(Ui.dp(host, 8)))
        val words = if (step == null && a.items.isEmpty()) "This alert has no card. These are all its words." else line
        if (words.isNotEmpty()) box.addView(Ui.text(host, words, 16f * scale, skin.quiet).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, Ui.dp(host, 20), 0, 0)
        })
        val side = TodayLook.side(dark)
        var first = true
        fun button(label: String, go: () -> Unit) {
            box.addView(TodayLook.button(host, label, if (first) TodayLook.main(side, dark) else side, filled = first, sp = 16f * scale) { go() },
                TodayLook.wide(Ui.dp(host, if (first) 24 else 8)))
            first = false
        }
        if (step != null && AlertTap.canRetry(step)) button("Try again") { again() }
        if (a.kind == AlertTap.DIALOG || a.key.startsWith("cd:")) button("Open the CoS chat") { host.select(MainActivity.TAB_COS) }
        button(if (host.showsToday) "Go to Today" else "Go to the Inbox") { drop() }
        box.addView(View(host), LinearLayout.LayoutParams(1, Ui.dp(host, 24)))
        val page = FrameLayout(host).apply {
            tag = line
            isClickable = true   // a tap here never reaches the list behind it
            setBackgroundColor(skin.bg)
            addView(Ui.column(ScrollView(host).apply { isFillViewport = true; addView(box) }, 640))
        }
        androidx.core.view.ViewCompat.setAccessibilityPaneTitle(page, "Alert")
        view = page
        if (AlertTap.private(a) && !secure) { secure = true; host.secureAlert(true) }
        host.overlay(page)
    }

    private fun row(one: Alert, list: Alert, skin: TodayLook.Skin, scale: Float): View = Ui.hbox(host).apply {
        val words = Ui.vbox(host)
        words.addView(Ui.text(host, one.title, 17f * scale, skin.ink, bold = true, maxLines = 3))
        val under = one.body.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        if (under.isNotEmpty()) words.addView(Ui.text(host, under, 15f * scale, skin.quiet, maxLines = 2))
        words.addView(Ui.text(host, host.clockText(one.id), 13f * scale, skin.quiet))
        addView(words, TodayLook.fill())
        addView(TodayLook.chevron(host, skin.quiet))
        background = TodayLook.round(host, skin.surface, skin.radius)
        setPadding(Ui.dp(host, 16), Ui.dp(host, 14), Ui.dp(host, 12), Ui.dp(host, 14))
        minimumHeight = Ui.touch(host)
        TodayLook.ripple(this)
        isClickable = true
        isFocusable = true
        contentDescription = listOf(one.title, under, host.clockText(one.id)).filter { it.isNotEmpty() }.joinToString(". ")
        setOnClickListener { go(one, list) }
    }

    companion object {
        private const val TICK_MS = 3_000L
        private const val EXTRA = "alert"

        /** When a settled card closed, or null. */
        fun closedAt(card: org.json.JSONObject): Long? = card.optJSONObject("closed")?.optString("at")?.let {
            try { java.time.Instant.parse(it).toEpochMilli() } catch (e: Exception) { null } }

        /** An alert as a notification's intent, its extras and the saved state carry it. */
        fun bundle(a: Alert): Bundle = Bundle().apply {
            putLong("id", a.id)
            putString("kind", a.kind)
            putString("key", a.key)
            putString("title", a.title)
            putString("body", a.body)
            if (a.items.isNotEmpty()) putParcelableArrayList("items", ArrayList(a.items.map { bundle(it) }))
        }

        fun read(b: Bundle?, deep: Boolean = true): Alert? {
            if (b == null) return null
            @Suppress("DEPRECATION")
            val items = if (deep) b.getParcelableArrayList<Bundle>("items").orEmpty() else emptyList<Bundle>()
            return Alert(b.getLong("id"), b.getString("kind").orEmpty(), b.getString("key").orEmpty(), b.getString("title").orEmpty(),
                b.getString("body").orEmpty(), items.mapNotNull { read(it, deep = false) })
        }

        fun put(i: Intent, a: Alert): Intent = i.putExtra(EXTRA, bundle(a))
        fun forget(i: Intent) = i.removeExtra(EXTRA)
        fun of(i: Intent): Alert? = read(i.getBundleExtra(EXTRA))
        fun put(b: Bundle, a: Alert) = b.putBundle(EXTRA, bundle(a))
        fun of(b: Bundle?): Alert? = read(b?.getBundle(EXTRA))
    }
}
