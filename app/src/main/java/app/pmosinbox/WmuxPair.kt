package app.pmosinbox

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock

/**
 * The wmux pairing link handed over by the laptop (Switchboard 1.2; the owner, Dec 9 2026: "Do it for me"), so pairing
 * the app's wmux tab needs no camera and no typing. The owner clicks Pair a device in wmux on the laptop; a laptop script
 * (wmux_app_pair.py) reads the QR code off the laptop's own screen, checks it, and starts WmuxPairActivity over adb.
 *
 * Who can hand one over: WmuxPairActivity is guarded by android.permission.DUMP, which the adb shell holds and no
 * installed app can (signature, privileged or development only), so only a computer with adb access to this device
 * can start it. The link is held in memory for 2 minutes (wmux's own secret lives 120 s and works once) and is used
 * only when the app is unlocked, paired with the inbox, and the link is wmux on that same laptop. It never leaves the
 * app's process.
 */
object WmuxPair {
    private val FRAGMENT = Regex("^pair=[A-Za-z0-9_-]{20,200}$")
    private const val TTL_MS = 120_000L

    /** True for exactly https://<paired host>/#pair=<secret> (port 443, no user, query or other path). */
    fun validLink(raw: String?, pairedHost: String?): Boolean {
        if (raw == null || pairedHost == null || raw.length > 400) return false
        if (raw.any { it.isWhitespace() || it.isISOControl() } || raw.contains('\\') || raw.contains('@')) return false
        val prefix = "https://$pairedHost"
        if (!raw.startsWith(prefix, ignoreCase = true)) return false
        val rest = raw.substring(prefix.length).removePrefix(":443")
        val frag = when {
            rest.startsWith("/#") -> rest.substring(2)
            rest.startsWith("#") -> rest.substring(1)
            else -> return false
        }
        return FRAGMENT.matches(frag)
    }

    /** The format alone (the host is checked against the pairing when it is used). */
    fun plausible(raw: String?): Boolean {
        if (raw == null) return false
        val u = try { Uri.parse(raw) } catch (e: Exception) { return false }
        val host = u.host ?: return false
        return u.scheme == "https" && PairLink.validHost(host.lowercase()) && validLink(raw, host)
    }

    @Volatile private var held: Pair<String, Long>? = null

    fun hold(link: String) { held = link to SystemClock.elapsedRealtime() }

    /** The held link if it is still fresh; it is cleared either way. */
    fun take(): String? {
        val h = held ?: return null
        held = null
        return h.first.takeIf { SystemClock.elapsedRealtime() - h.second < TTL_MS }
    }

    /** "Samsung Tab" on the tablet, "Pixel" on the phone: the two names the laptop allows. */
    fun deviceName(activity: Activity): String = if (Ui.isTablet(activity)) "Samsung Tab" else "Pixel"
}

/** Started only over adb (see WmuxPair): keeps the link in memory and opens the app, which checks and uses it. */
class WmuxPairActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.getStringExtra("link")
        if (WmuxPair.plausible(link)) {
            WmuxPair.hold(link!!)
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_WMUX_PAIR, true))
        }
        finish()
    }
}
