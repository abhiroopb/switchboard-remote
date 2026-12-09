package app.pmosinbox

import android.content.Context
import android.content.SharedPreferences

/** The app keeps only where the inbox is and how far it has read. The pairing cookie lives in the WebView's own
 *  cookie store; nothing secret is in the APK or in these preferences. */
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

    val base: String? get() = host?.let { "https://$it:$port" }
}
