package app.pmosinbox

import android.app.Notification
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.time.LocalDate

/**
 * The phone feed's notification reader (Switchboard 1.7). Android hands it each notification as it arrives: no
 * polling, no service of its own.
 *
 * Two levels (2.0.1, rt-13b5e627af48). Every app is counted: its name, whether the notification is new, and how it went
 * away, and nothing it says is read. Only an app the owner switched on is read, to log it on the laptop.
 *
 * For a listed app it reads the title, the text (at most 500 characters), the channel, the post time, the key, whether
 * Android marks it a group conversation (1.7.1), the facts ClearRules needs (flags, category, how many buttons), and later
 * how the notification went away. For a one-to-one WhatsApp or Messages chat, and only once he allowed Contacts,
 * PhoneFeedContact also reads who sent it, to say whether that person is saved. Never pictures or any other extra. One
 * whose words are withheld (bank, code, health) sends a row with no words, so the laptop knows something is there that
 * it did not read.
 *
 * Clearing (2.0.1) is one call in one place, clearOne(): one notification, by its key, after the laptop says its record is
 * settled, and only if ClearRules allows it and its words and time are still the ones the laptop recorded. It never
 * replies, snoozes or taps anything, and never clears more than one at a time: PhoneFeedSourceTest fails if that changes.
 *
 * While the feed is paused or nothing is counted or read, it asks Android to unbind it, so it costs nothing.
 */
class PhoneFeedListener : NotificationListenerService() {

    companion object {
        /** Private: the rest of the app reaches the bound reader only through the functions here (security review, 1.7.0). */
        @Volatile private var live: PhoneFeedListener? = null

        fun unbind() {
            live?.let { try { it.requestUnbind() } catch (e: Exception) { } }
        }

        /** An app was switched on: what it has up already was never recorded from its start. */
        fun look() { live?.look() }

        /** Clears what ClearRules allows of these, one by one, and says what happened to each. Null: not connected. */
        fun clear(asks: List<ClearRules.Ask>): List<Pair<ClearRules.Ask, String>>? {
            val reader = live ?: return null
            return asks.map { ask -> ask to try { reader.clearOne(ask) } catch (e: Exception) { "failed" } }
        }
    }

    private lateinit var prefs: Prefs
    /** Hashed keys this reader cleared itself, until Android says they are gone. */
    private val ours: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
    }

    override fun onListenerConnected() {
        live = this
        PhoneFeed.connected = true
        if (!PhoneFeed.collecting(prefs)) {
            try { requestUnbind() } catch (e: Exception) { }
        } else {
            look()
        }
    }

    override fun onListenerDisconnected() {
        if (live === this) live = null
        PhoneFeed.connected = false
    }

    override fun onDestroy() {
        if (live === this) live = null
        PhoneFeed.connected = false
        super.onDestroy()
    }

    /** The package and the user first; nothing else is read for an app that is not on the list. */
    private fun listed(sbn: StatusBarNotification?): String? {
        val pkg = sbn?.packageName ?: return null
        if (!FeedRules.allowed(pkg, prefs.feedApps, LocalDate.now(), PhoneFeed.testBuild())) return null
        if (sbn.user != Process.myUserHandle()) return null
        if (prefs.feedPaused) return null
        return pkg
    }

    /** A group summary repeats its children, and an ongoing notification is a status, not an alert. */
    private fun skipped(n: Notification): Boolean =
        n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) != 0

    /** Whether this one goes in the count of every app. Its name, its user and its flags: never what it says. */
    private fun counted(sbn: StatusBarNotification): Boolean {
        if (prefs.feedPaused || sbn.packageName == packageName || sbn.user != Process.myUserHandle()) return false
        if (!prefs.feedCounts && sbn.packageName !in prefs.feedApps) return false
        return !skipped(sbn.notification ?: return false)
    }

    /** Switchboard's own daily check, or null. Nothing else of Switchboard's is read or counted. */
    private fun ownCheck(sbn: StatusBarNotification): Boolean =
        sbn.packageName == packageName && sbn.notification?.channelId == ClearRules.CHECK_CHANNEL

    private class Read(val facts: ClearRules.Facts, val withheld: Boolean, val mark: String)

    /** What a listed app's notification says, for the record and for clearing alike, so the two can never differ. */
    private fun read(sbn: StatusBarNotification, n: Notification): Read {
        val extras = n.extras
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)
        val big = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
        val rawText = if (!big.isNullOrBlank()) big else extras?.getCharSequence(Notification.EXTRA_TEXT)
        val title = FeedRules.clean(rawTitle, FeedRules.TITLE_MAX)
        val text = FeedRules.clean(rawText, FeedRules.TEXT_MAX)
        val facts = ClearRules.Facts(
            pkg = sbn.packageName, clearable = sbn.isClearable, flags = n.flags, category = n.category,
            fullScreen = n.fullScreenIntent != null, template = extras?.getString(Notification.EXTRA_TEMPLATE) ?: "",
            media = extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true,
            clock = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true,
            buttons = n.actions?.size ?: 0, title = title, text = text,
            cut = (rawTitle?.length ?: 0) > FeedRules.TITLE_MAX || (rawText?.length ?: 0) > FeedRules.TEXT_MAX)
        val withheld = FeedRules.dropReason(sbn.packageName, title, text) != null
        return Read(facts, withheld, PhoneFeed.mark(this, sbn.key, sbn.postTime, if (withheld) null else title to text))
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        PhoneFeed.seen.incrementAndGet()
        if (sbn == null) return
        if (counted(sbn)) PhoneFeed.count(this, sbn)
        if (ownCheck(sbn)) return PhoneFeed.checkArrived(this, sbn)
        val pkg = listed(sbn) ?: return
        PhoneFeed.posted.incrementAndGet()
        val n = sbn.notification ?: return
        if (skipped(n)) return
        val key = PhoneFeed.keyHash(this, sbn.key)
        val got = read(sbn, n)
        val item = JSONObject().put("key", key).put("pkg", pkg).put("at", sbn.postTime).put("mark", got.mark)
        if (got.withheld) {
            // Its words stay here. The row says only that this app has something up that the laptop did not read.
            val again = PhoneFeed.repeats.posted(key, got.mark.hashCode()) == FeedRules.Seen.Verdict.SAME
            PhoneFeed.followed.posted(key, got.mark)
            PhoneFeed.followed.doubt(key)
            PhoneFeed.read(this, sbn, sent = !again)
            if (again) return
            PhoneFeed.dropped.incrementAndGet()
            return PhoneFeed.enqueue(this, item.put("kind", "held"))
        }
        val title = got.facts.title
        val text = got.facts.text
        val verdict = PhoneFeed.repeats.posted(key, (title + "\u0000" + text).hashCode())
        // Why it could never be cleared, in one fixed word (2.0.1). The phone checks again before it clears anything.
        val hold = if (PhoneFeed.followed.isUnsure(key)) "before" else ClearRules.hold(got.facts)
        PhoneFeed.followed.posted(key, got.mark)
        if (hold != null) PhoneFeed.followed.doubt(key)
        PhoneFeed.read(this, sbn, sent = verdict != FeedRules.Seen.Verdict.SAME)
        if (verdict == FeedRules.Seen.Verdict.SAME) return
        PhoneFeed.kept.incrementAndGet()
        item.put("kind", "posted")
            .put("channel", FeedRules.safeChannel(FeedRules.clean(n.channelId, FeedRules.CHANNEL_MAX)))
            .put("title", FeedRules.safeTitle(title))
            .put("text", text)
            .put("update", verdict == FeedRules.Seen.Verdict.UPDATE)
        hold?.let { item.put("hold", it) }
        // Android's own flag for a group conversation (1.7.1), sent only when the notification sets it: a missing flag
        // stays unknown, and the laptop never turns group chatter, or an unknown chat, into a nudge.
        val extras = n.extras
        if (extras?.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION) == true) {
            item.put("group", extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false))
        }
        PhoneFeed.enqueue(this, item, PhoneFeedContact.clues(this, pkg, title, extras))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        val how = FeedRules.removal(reason, REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL, REASON_GROUP_SUMMARY_CANCELED)
        if (sbn != null && counted(sbn)) PhoneFeed.gone(this, sbn, his = how != "other")
        val pkg = listed(sbn) ?: return
        val key = PhoneFeed.keyHash(this, sbn!!.key)
        val n = sbn.notification
        if (n != null && skipped(n)) return
        PhoneFeed.followed.removed(key)
        PhoneFeed.enqueue(this, JSONObject()
            .put("kind", "removed")
            .put("key", key)
            .put("pkg", pkg)
            .put("channel", FeedRules.safeChannel(FeedRules.clean(n?.channelId, FeedRules.CHANNEL_MAX)))
            .put("at", System.currentTimeMillis())
            // Its own word, so the laptop never takes a clear of ours for him opening or dismissing it.
            .put("reason", if (reason == REASON_LISTENER_CANCEL && ours.remove(key)) "nudges" else how))
    }

    // --- clearing (2.0.1) -------------------------------------------------------------------------------------------

    /** What is up now. The only place the reader lists notifications, and it uses only the two below. */
    private fun up(): List<StatusBarNotification>? =
        try { activeNotifications?.filterNotNull() } catch (e: Exception) { null }   // null: Android gave no answer

    /** Marks what a listed app has up that the record does not know from its start: it is never cleared. */
    private fun look() {
        PhoneFeed.today(this)   // what the reader had followed before it was last stopped is loaded first
        val found = HashMap<String, String>()
        for (sbn in up() ?: return) {
            listed(sbn) ?: continue
            val n = sbn.notification ?: continue
            if (!skipped(n)) found[PhoneFeed.keyHash(this, sbn.key)] = read(sbn, n).mark
        }
        PhoneFeed.followed.look(found)
    }

    /** One notification, or one fixed word on why it stays. */
    private fun clearOne(ask: ClearRules.Ask): String {
        if (prefs.feedPaused || prefs.feedClearStopped) return "stopped"
        val sbn = (up() ?: return "failed").firstOrNull { it.packageName == ask.pkg && PhoneFeed.keyHash(this, it.key) == ask.key } ?: return "gone"
        if (ownCheck(sbn)) {
            if (PhoneFeed.mark(this, sbn.key, sbn.postTime, null) != ask.mark) return "changed"
        } else {
            listed(sbn) ?: return "app"
            val got = read(sbn, sbn.notification ?: return "gone")
            if (got.withheld) return "private"
            ClearRules.hold(got.facts)?.let { return it }
            if (PhoneFeed.followed.isUnsure(ask.key)) return "before"
            if (got.mark != ask.mark) return "changed"
        }
        ours.add(ask.key)
        cancelNotification(sbn.key)
        return "cleared"
    }
}
