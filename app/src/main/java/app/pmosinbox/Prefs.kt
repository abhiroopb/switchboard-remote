package app.pmosinbox

import android.content.Context
import android.content.SharedPreferences

/** The app keeps where the laptop is, how far it has read, and its own settings. The pairing cookies live in the
 *  WebView's own cookie store; nothing secret is in the APK or in these preferences. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("inbox", Context.MODE_PRIVATE)

    var host: String?
        get() = sp.getString("host", null)
        set(v) = sp.edit().putString("host", v).apply()
    var port: Int
        get() = sp.getInt("port", 8443)
        set(v) = sp.edit().putInt("port", v).apply()
    var paired: Boolean
        get() = sp.getBoolean("paired", false)
        set(v) = sp.edit().putBoolean("paired", v).apply()
    var lastEventId: Long
        get() = sp.getLong("last_event", -1L)
        set(v) = sp.edit().putLong("last_event", v).apply()
    var lastOkAt: Long
        get() = sp.getLong("last_ok", 0L)
        set(v) = sp.edit().putLong("last_ok", v).apply()
    var asks: Int
        get() = sp.getInt("asks", -1)
        set(v) = sp.edit().putInt("asks", v).apply()

    /** App lock (Abhi, Dec 9 2026): fingerprint, face or the phone's PIN on a cold start and after the timeout. */
    var lockEnabled: Boolean
        get() = sp.getBoolean("lock_enabled", true)
        set(v) = sp.edit().putBoolean("lock_enabled", v).apply()
    var lockTimeoutMin: Int
        get() = sp.getInt("lock_timeout_min", 5)
        set(v) = sp.edit().putInt("lock_timeout_min", v).apply()

    /** Text size for chat, worker reports and the viewer, in percent. */
    var textPercent: Int
        get() = sp.getInt("text_percent", 100)
        set(v) = sp.edit().putInt("text_percent", v.coerceIn(70, 200)).apply()
    /** Text zoom for the wmux tab, in percent. */
    var wmuxTextPercent: Int
        get() = sp.getInt("wmux_text_percent", 100)
        set(v) = sp.edit().putInt("wmux_text_percent", v.coerceIn(50, 250)).apply()

    val base: String? get() = host?.let { "https://$it:$port" }
    /** The laptop's wmux Remote Console: the same tailnet name on the default https port. */
    val wmuxBase: String? get() = host?.let { "https://$it" }
}
