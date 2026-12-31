package app.pmosinbox

import android.app.Activity
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.ViewCompat
import org.json.JSONObject

/** How a whole email looks, on its own screen (MailActivity) and inside a card (MailPane), so the two never differ. */
object MailParts {
    const val LOADING = "Loading the email…"
    private const val WAYS = "Pictures and attachments are in Gmail. Its app may open at your inbox, since it has no way in to one email for other apps."

    /** The email. `heading` is the title over it, or "" where the card has already said it. */
    fun show(a: Activity, pal: Palette, scale: Float, box: LinearLayout, m: MailLogic.Whole, heading: String, age: String = "") {
        fun dp(n: Int) = Ui.dp(a, n)
        if (heading.isNotBlank()) box.addView(Ui.text(a, heading, 24f * scale, pal.ink, bold = true).apply {
            ViewCompat.setAccessibilityHeading(this, true); setPadding(dp(4), 0, dp(4), 0); TodayLook.balance(this) })
        val at = if (m.at == 0L) "" else android.text.format.DateUtils.formatDateTime(a, m.at,
            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or
                android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_ALL)
        listOf(m.who, at).filter { it.isNotBlank() }.joinToString(" · ").let { if (it.isNotBlank()) box.addView(muted(a, pal, scale, it)) }
        if (m.files.isNotEmpty()) box.addView(muted(a, pal, scale, "Attached: " + m.files.joinToString(", ")))
        if (age.isNotEmpty()) box.addView(muted(a, pal, scale, age))
        if (m.warning.isNotBlank()) box.addView(Ui.text(a, m.warning, 15f * scale, pal.error).apply { setPadding(dp(4), dp(12), dp(4), 0) })
        // Never a blank: with no text and no reason, it says that there is none.
        val words = MailLogic.words(m)
        box.addView(MailActivity.plainText(a, pal, words).apply {
            textSize = 16f * scale
            background = TodayLook.round(context, pal.card, TodayLook.skin(pal.night).radius)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }, TodayLook.wide(dp(16)).apply { bottomMargin = dp(8) })
        if (m.cut) box.addView(muted(a, pal, scale, "This email is very long. Its end is in Gmail."))
        if (MailLogic.safeLink(m.link).isNotEmpty()) box.addView(muted(a, pal, scale, WAYS))   // the way there is in the bar under it (MailBar)
    }

    /** Why it isn't here, with another try. */
    fun failed(a: Activity, pal: Palette, scale: Float, box: LinearLayout, why: String, again: () -> Unit) {
        box.addView(muted(a, pal, scale, why).apply { ViewCompat.setAccessibilityLiveRegion(this, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE) })
        box.addView(TodayLook.button(a, "Try again", TodayLook.main(TodayLook.side(pal.night), pal.night), filled = true, sp = 16f * scale) { again() },
            TodayLook.wide(Ui.dp(a, 12)).apply { bottomMargin = Ui.dp(a, 8) })
    }

    fun muted(a: Activity, pal: Palette, scale: Float, text: String): View =
        Ui.text(a, text, 14.5f * scale, pal.muted).apply { setPadding(Ui.dp(a, 4), Ui.dp(a, 6), Ui.dp(a, 4), 0) }
}

/**
 * The whole email, inside its own card (rt-cf19fb9d5169). Abhi, Thu Dec 24 2026: "The email didn't load here (always load
 * all the emails)". It loads by itself when the card opens, says so while it does, and offers another try when it fails.
 * The phone keeps it (CardStore), so it shows at once and with no laptop, says how old it is, and is read again quietly behind it
 * (Abhi, Wed Dec 30 2026: "These should be cached on the phone so it opens quicker"). Main thread, except the read.
 */
class MailPane(private val host: MainActivity) {
    /** `saved`: when the phone kept this copy, 0 for one straight from the laptop. */
    private class Got(val whole: MailLogic.Whole?, val why: String, val at: Long, val saved: Long = 0L) {
        val age: String get() = if (saved == 0L) "" else CardRules.age(saved, System.currentTimeMillis())
    }
    private class Spot(val box: LinearLayout, val key: String, val title: String, val pal: Palette, val scale: Float,
                       val arrived: () -> Unit)

    private val got = LinkedHashMap<String, Got>()
    private val loading = HashSet<String>()
    private val store = CardStore.at(host.filesDir)
    /** The one place it shows now. An older card's box is let go. */
    private var spot: Spot? = null

    /** `key` as MailActivity's. `title` is the card's own. `arrived` runs just before the text is drawn, since it can move what is under his finger. */
    fun view(key: String, title: String, pal: Palette, scale: Float, arrived: () -> Unit = {}): View {
        val s = Spot(Ui.vbox(host), key, title, pal, scale, arrived)
        spot = s
        val old = got[key]
        // Read again after a while. The one here stays on screen until the new one has come (code review).
        if (old == null || SystemClock.elapsedRealtime() - old.at > KEEP_MS) load(key, title)
        fill(s)
        return s.box
    }

    /** The laptop answers again: an email that failed gets another try by itself. */
    fun reached() {
        val s = spot ?: return
        val g = got[s.key] ?: return
        if (s.box.isAttachedToWindow && g.whole == null && SystemClock.elapsedRealtime() - g.at > RETRY_MS) load(s.key, s.title)
    }

    private fun again(s: Spot) { got.remove(s.key); load(s.key, s.title); fill(s) }

    private fun load(key: String, title: String) {
        if (!loading.add(key)) return
        val first = got[key]?.whole == null
        Thread {
            if (first) MailLogic.kept(store, key, title)?.let { (m, at) -> host.runOnUiThread {
                if (key in loading && got[key]?.whole == null) {
                    got[key] = Got(m, "", SystemClock.elapsedRealtime(), at)
                    spot?.takeIf { it.key == key }?.let { it.arrived(); fill(it) }
                }
            } }
            val ticket = store.ticket()
            val (whole, why) = MailLogic.read(host.api, key, title) { store.put(CardStore.Kind.MAIL, key, "", it.toString(), System.currentTimeMillis(), ticket) }
            host.runOnUiThread {
                loading.remove(key)
                val old = got.remove(key)
                // A read that failed never takes away the email he has.
                got[key] = if (whole == null && old?.whole != null) Got(old.whole, "", SystemClock.elapsedRealtime(), old.saved)
                    else Got(whole, why, SystemClock.elapsedRealtime())
                while (got.size > KEEP) got.remove(got.keys.first())
                val same = old != null && old.whole == got[key]?.whole && old.why == got[key]?.why && old.age == got[key]?.age
                spot?.takeIf { it.key == key && !same }?.let { it.arrived(); fill(it) }
            }
        }.start()
    }

    private fun fill(s: Spot) {
        s.box.removeAllViews()
        val g = got[s.key]
        when {
            g == null -> s.box.addView(MailParts.muted(host, s.pal, s.scale, MailParts.LOADING), TodayLook.wide(Ui.dp(host, 16)))
            g.whole == null -> MailParts.failed(host, s.pal, s.scale, s.box, g.why) { again(s) }
            else -> {
                // The card's title is often the subject already. A subject it doesn't have goes over the text.
                val said = g.whole.title.takeIf { it.isNotBlank() && it != MailLogic.NO_SUBJECT && !s.title.contains(it, ignoreCase = true) }
                if (said != null) s.box.addView(Ui.text(host, said, 17f * s.scale, s.pal.ink, bold = true).apply {
                    setPadding(Ui.dp(host, 4), Ui.dp(host, 16), Ui.dp(host, 4), 0) })
                MailParts.show(host, s.pal, s.scale, s.box, g.whole, heading = "", age = g.age)
            }
        }
    }

    private companion object {
        const val KEEP = 12
        const val KEEP_MS = 10 * 60_000L
        const val RETRY_MS = 30_000L
    }
}
