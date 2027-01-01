package app.pmosinbox

import android.content.Context
import android.content.SharedPreferences

/** Where the laptop is, how far the app has read, the inbox pairing cookie, and the app's own settings. Nothing
 *  secret is in the APK. Backups and device transfer are off (data_extraction_rules), so none of this leaves the
 *  device. */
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
        set(v) = sp.edit().putBoolean("paired", v).remove("no_today").apply()   // the next laptop may have a Today page
    var lastEventId: Long
        get() = sp.getLong("last_event", -1L)
        set(v) = sp.edit().putLong("last_event", v).apply()
    var lastOkAt: Long
        get() = sp.getLong("last_ok", 0L)
        set(v) = sp.edit().putLong("last_ok", v).apply()
    /** When the "Can't reach the laptop" warning went out for the current outage (0 = not warned), 1.5.1. */
    var reachWarnedAt: Long
        get() = sp.getLong("reach_warned", 0L)
        set(v) = sp.edit().putLong("reach_warned", v).apply()
    /** When the current run of failed polls began while the phone was online (0 = none), 1.5.1. */
    var reachFailSince: Long
        get() = sp.getLong("reach_fail_since", 0L)
        set(v) = sp.edit().putLong("reach_fail_since", v).apply()
    var asks: Int
        get() = sp.getInt("asks", -1)
        set(v) = sp.edit().putInt("asks", v).apply()

    /**
     * The inbox pairing cookie (Switchboard 1.2). Up to 1.1 it lived in the WebView cookie store, which shares cookies
     * by host and not by port, so the wmux page on port 443 was sent the inbox cookie too. Now only native requests to
     * the inbox port carry it, and no WebView ever holds it (the 1.1 copy is moved here once, see CookieMove).
     */
    var inboxCookie: String?
        get() = sp.getString("inbox_cookie", null)
        set(v) = sp.edit().putString("inbox_cookie", v).commit().let { }

    /** App lock (the owner, Dec 9 2026): fingerprint, face or the phone's PIN on a cold start and after the timeout. */
    var lockEnabled: Boolean
        get() = sp.getBoolean("lock_enabled", true)
        set(v) = sp.edit().putBoolean("lock_enabled", v).apply()
    var lockTimeoutMin: Int
        get() = sp.getInt("lock_timeout_min", 5)
        set(v) = sp.edit().putInt("lock_timeout_min", v).apply()

    /** 2.0.0: the Today page in place of the 1.9.4 Inbox. Off brings the old one back. */
    var todayPage: Boolean
        get() = sp.getBoolean("today_page", true)
        set(v) = sp.edit().putBoolean("today_page", v).remove("no_today").apply()   // off and on asks the laptop at once
    /** The laptop last said it has no Today page (switched off there, or older). Kept, so the app opens on the 1.9.4 Inbox
     *  at once, with or without a connection, and never draws Today first (rt-8bc4d183cd7d). */
    var noToday: Boolean
        get() = sp.getBoolean("no_today", false)
        set(v) = sp.edit().putBoolean("no_today", v).apply()

    /** When the Handled list he last looked at was read (epoch ms), so what finished after it is marked new. */
    var handledLooked: Long
        get() = sp.getLong("handled_looked", 0L)
        set(v) = sp.edit().putLong("handled_looked", v).apply()

    /** Text size for chat, worker reports and the viewer, in percent. */
    var textPercent: Int
        get() = sp.getInt("text_percent", 100)
        set(v) = sp.edit().putInt("text_percent", v.coerceIn(70, 200)).apply()
    /** Text zoom for the wmux tab, in percent. */
    var wmuxTextPercent: Int
        get() = sp.getInt("wmux_text_percent", 100)
        set(v) = sp.edit().putInt("wmux_text_percent", v.coerceIn(50, 250)).apply()

    /** A composer's unsent text (1.4): kept across refreshes, tab reloads and app restarts, per composer. */
    /** 1.6.0 (rt-c92591a346dd): where the owner stopped reading a chat on this device ("cos", "w:<ref>"). */
    fun readPoint(key: String): ReadLogic.Point? {
        val v = sp.getString("read_$key", null) ?: return null
        val id = v.substringBefore('\n')
        val at = v.substringAfter('\n', "")
        return if (id.isBlank() || at.isBlank()) null else ReadLogic.Point(id, at)
    }
    fun setReadPoint(key: String, p: ReadLogic.Point) { sp.edit().putString("read_$key", p.id + "\n" + p.at).apply() }

    fun draft(key: String): String = sp.getString("draft_$key", "") ?: ""
    fun setDraft(key: String, value: String) {
        if (value.isEmpty()) sp.edit().remove("draft_$key").apply() else sp.edit().putString("draft_$key", value.take(8000)).apply()
    }

    /** Composer keys with a saved draft under `prefix` ("inbox:"), for the sweep of answered items. */
    fun draftKeys(prefix: String): List<String> =
        sp.all.keys.filter { it.startsWith("draft_$prefix") }.map { it.removePrefix("draft_") }

    /**
     * A per-install random value the app's own notification taps carry (rt-001308af7ada). MainActivity is exported (it
     * is the launcher and takes pairing links), so any app could start it with "later" or "choose" on an inbox key; a
     * tap acts on a question only when it carries this value, which no other app can read.
     */
    val notifyNonce: String
        // One lock for every Prefs (the watch service and the activity each make their own), so two threads never
        // make two values.
        get() = synchronized(NONCE_LOCK) {
            sp.getString("notify_nonce", null) ?: java.util.UUID.randomUUID().toString().also {
                sp.edit().putString("notify_nonce", it).commit()
            }
        }

    /** The microphone refusal is final (rt-001308af7ada): the mic offers Settings, since Android shows no prompt.
     *  Cleared when the microphone is granted again. */
    var micDeniedForGood: Boolean
        get() = sp.getBoolean("mic_denied_for_good", false)
        set(v) = sp.edit().putBoolean("mic_denied_for_good", v).apply()

    /** Phone feed (1.7): the apps the notification reader may read (empty: off), its pause switch, and when a batch
     *  last reached the laptop. The listener reads `feedApps` on every notification, so it is not copied. */
    var feedApps: Set<String>
        get() = sp.getStringSet("feed_apps", null) ?: emptySet()
        set(v) = sp.edit().putStringSet("feed_apps", HashSet(v)).apply()
    var feedPaused: Boolean
        get() = sp.getBoolean("feed_paused", false)
        set(v) = sp.edit().putBoolean("feed_paused", v).apply()
    /** 2.0.1: a count of every app's notifications, with no words (on unless he switches it off). */
    var feedCounts: Boolean
        get() = sp.getBoolean("feed_counts", true)
        set(v) = sp.edit().putBoolean("feed_counts", v).apply()
    /** 2.0.1: his stop switch for clearing. Written at once, since a clear may be on its way. */
    var feedClearStopped: Boolean
        get() = sp.getBoolean("feed_clear_stopped", false)
        set(v) { sp.edit().putBoolean("feed_clear_stopped", v).commit() }
    /** What the laptop last said: clearing is approved for at least one app. Off until it says so. */
    var feedClearing: Boolean
        get() = sp.getBoolean("feed_clearing", false)
        set(v) { if (v != feedClearing) sp.edit().putBoolean("feed_clearing", v).apply() }
    var feedCheckDay: String
        get() = sp.getString("feed_check_day", "") ?: ""
        set(v) = sp.edit().putString("feed_check_day", v).apply()
    var feedLastSent: Long
        get() = sp.getLong("feed_last_sent", 0L)
        set(v) = sp.edit().putLong("feed_last_sent", v).apply()

    /** Text reading (rt-28475dbb799d): the date of the newest text the laptop took and the ids at that millisecond,
     *  whether the 30-day test set is all sent, the last post, the Nudges card hidden by Not now, and whether the
     *  laptop heard that access was taken away. No text, number or thread is kept here. */
    var smsCursor: Long
        get() = sp.getLong("sms_cursor", 0L)
        set(v) = sp.edit().putLong("sms_cursor", v).apply()
    var smsCursorIds: Set<String>
        get() = sp.getStringSet("sms_cursor_ids", null) ?: emptySet()
        set(v) = sp.edit().putStringSet("sms_cursor_ids", HashSet(v.take(50))).apply()
    var smsBackfillDone: Boolean
        get() = sp.getBoolean("sms_backfill_done", false)
        set(v) = sp.edit().putBoolean("sms_backfill_done", v).apply()
    var smsLastPost: Long
        get() = sp.getLong("sms_last_post", 0L)
        set(v) = sp.edit().putLong("sms_last_post", v).apply()
    var smsCardHidden: Boolean
        get() = sp.getBoolean("sms_card_hidden", false)
        set(v) = sp.edit().putBoolean("sms_card_hidden", v).apply()
    var smsToldRevoked: Boolean
        get() = sp.getBoolean("sms_told_revoked", false)
        set(v) = sp.edit().putBoolean("sms_told_revoked", v).apply()
    /** The highest MMS row id read, the MMS row ids still downloading, and the newest reply time the laptop has. */
    var smsMmsLastId: Long
        get() = sp.getLong("sms_mms_last_id", 0L)
        set(v) = sp.edit().putLong("sms_mms_last_id", v).apply()
    var smsMmsPending: Set<String>
        get() = sp.getStringSet("sms_mms_pending", null)?.toSet() ?: emptySet()
        set(v) = sp.edit().putStringSet("sms_mms_pending", HashSet(v.take(SmsRules.PENDING_MAX))).apply()
    var smsSentPosted: Long
        get() = sp.getLong("sms_sent_posted", 0L)
        set(v) = sp.edit().putLong("sms_sent_posted", v).apply()

    val base: String? get() = host?.let { "${scheme(it)}://$it:$port" }
    /** The laptop's wmux Remote Console: the same tailnet name on the default https port. */
    val wmuxBase: String? get() = host?.let { if (sandboxHost(it)) "http://$it:$SANDBOX_WMUX_PORT" else "https://$it" }

    private companion object {
        val NONCE_LOCK = Any()
    }
}


/** https, always, except the debug build's Tab test harness on 127.0.0.1 (over `adb reverse`, 1.5.6): a release build
 *  is https only, and its network security config refuses cleartext anyway. */
/** The Tab test harness only (a debug build made with -PsbSandbox=true): a sandboxed test server on 127.0.0.1, reached
 *  over adb reverse. Always false in a release build, which pairs only with Tailscale hosts over https. */
internal fun sandboxHost(host: String): Boolean = BuildConfig.DEBUG && BuildConfig.SB_SANDBOX && host == "127.0.0.1"

/** Where that harness serves the phone page of the terminal app. */
internal const val SANDBOX_WMUX_PORT = 9796

internal fun scheme(host: String): String = if (sandboxHost(host)) "http" else "https"
