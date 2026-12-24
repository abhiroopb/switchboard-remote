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
    private const val WAYS = "Pictures and attachments are on Gmail's website. The Gmail app can't open one email from a link, so it opens at your inbox."

    /** The email. `heading` is the title over it, or "" where the card has already said it. */
    fun show(a: Activity, pal: Palette, scale: Float, box: LinearLayout, m: MailLogic.Whole, heading: String) {
        fun dp(n: Int) = Ui.dp(a, n)
        if (heading.isNotBlank()) box.addView(Ui.text(a, heading, 24f * scale, pal.ink, bold = true).apply {
            ViewCompat.setAccessibilityHeading(this, true); setPadding(dp(4), 0, dp(4), 0); TodayLook.balance(this) })
        val at = if (m.at == 0L) "" else android.text.format.DateUtils.formatDateTime(a, m.at,
            android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME or
                android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_ALL)
        listOf(m.who, at).filter { it.isNotBlank() }.joinToString(" · ").let { if (it.isNotBlank()) box.addView(muted(a, pal, scale, it)) }
        if (m.files.isNotEmpty()) box.addView(muted(a, pal, scale, "Attached: " + m.files.joinToString(", ")))
        if (m.warning.isNotBlank()) box.addView(Ui.text(a, m.warning, 15f * scale, pal.error).apply { setPadding(dp(4), dp(12), dp(4), 0) })
        // Never a blank: with no text and no reason, it says that there is none.
        val words = m.hidden.ifBlank { m.body }.ifBlank { "This email has no text to show." }
        box.addView(MailActivity.plainText(a, pal, words).apply {
            textSize = 16f * scale
            background = TodayLook.round(context, pal.card, TodayLook.skin(pal.night).radius)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }, TodayLook.wide(dp(16)).apply { bottomMargin = dp(8) })
        if (m.cut) box.addView(muted(a, pal, scale, "The rest is long. Read all of it on Gmail's website."))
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
 * Kept in memory only, for a few minutes, so a card drawn again doesn't read it again. Main thread, except the read.
 */
class MailPane(private val host: MainActivity) {
    /** `holds`: it may hold a code, a password or a key (SecretLook), read once, off the main thread. */
    private class Got(val whole: MailLogic.Whole?, val why: String, val at: Long, val holds: Boolean)
    private class Spot(val box: LinearLayout, val key: String, val title: String, val pal: Palette, val scale: Float,
                       val arrived: () -> Unit)

    private val got = LinkedHashMap<String, Got>()
    private val loading = HashSet<String>()
    /** The one place it shows now. An older card's box is let go. */
    private var spot: Spot? = null

    /** `key` as MailActivity's. `title` is the card's own. `arrived` runs just before the text is drawn, since it can move what is under his finger. */
    fun view(key: String, title: String, pal: Palette, scale: Float, arrived: () -> Unit = {}): View {
        val s = Spot(Ui.vbox(host), key, title, pal, scale, arrived)
        spot = s
        s.box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { if (spot === s) guard(s) }
            override fun onViewDetachedFromWindow(v: View) { if (spot === s) host.secureMail(this@MailPane, false) }
        })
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
        Thread {
            val (whole, why) = MailLogic.read(host.api, key, title)
            val holds = whole != null && SecretLook.holds(whole.title + "\n" + whole.body)
            host.runOnUiThread {
                loading.remove(key)
                val old = got.remove(key)
                // A read that failed never takes away the email he has.
                got[key] = if (whole == null && old?.whole != null) Got(old.whole, "", SystemClock.elapsedRealtime(), old.holds)
                    else Got(whole, why, SystemClock.elapsedRealtime(), holds)
                while (got.size > KEEP) got.remove(got.keys.first())
                val same = old != null && old.whole == got[key]?.whole && old.why == got[key]?.why
                spot?.takeIf { it.key == key && !same }?.let { it.arrived(); fill(it) }
            }
        }.start()
    }

    /** An email that may hold a code, a password or a key stays out of screenshots while it is on screen. */
    private fun guard(s: Spot) = host.secureMail(this, Api.guards && s.box.isAttachedToWindow &&
        got[s.key]?.holds == true)

    private fun fill(s: Spot) {
        guard(s)   // before its words are drawn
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
                MailParts.show(host, s.pal, s.scale, s.box, g.whole, heading = "")
            }
        }
    }

    private companion object {
        const val KEEP = 12
        const val KEEP_MS = 10 * 60_000L
        const val RETRY_MS = 30_000L
    }
}
