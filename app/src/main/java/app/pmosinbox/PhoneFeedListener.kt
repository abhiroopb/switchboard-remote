package app.pmosinbox

import android.app.Notification
import android.os.Process
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.time.LocalDate

/**
 * The phone feed's notification reader (Switchboard 1.7). Android hands it each notification as it arrives: no
 * polling, no service of its own. It reads only apps the owner switched on, and only to log them on the laptop.
 *
 * For every notification, the first check is the package name against the owner's list, then the device's own
 * user (nothing from a work profile), before any other field is read. For a listed app it reads the title, the
 * text (at most 500 characters), the channel, the post time, the key, whether Android marks it a group conversation
 * (1.7.1), and later how the notification went away. For a one-to-one WhatsApp or Messages chat, and only once he
 * allowed Contacts, PhoneFeedContact also reads who sent it, to say whether that person is saved.
 * Never pictures or any other extra. It never replies, dismisses, snoozes or taps anything: those calls are not in
 * this code, and PhoneFeedSourceTest fails if they appear.
 *
 * While the feed is paused or no app is on, it asks Android to unbind it, so it costs nothing until switched on.
 */
class PhoneFeedListener : NotificationListenerService() {

    companion object {
        /** Private: the rest of the app reaches the bound reader only through unbind() (security review, 1.7.0). */
        @Volatile private var live: PhoneFeedListener? = null

        fun unbind() {
            live?.let { try { it.requestUnbind() } catch (e: Exception) { } }
        }
    }

    private lateinit var prefs: Prefs

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
    }

    override fun onListenerConnected() {
        live = this
        PhoneFeed.connected = true
        if (!PhoneFeed.collecting(prefs)) {
            try { requestUnbind() } catch (e: Exception) { }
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

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        PhoneFeed.seen.incrementAndGet()
        val pkg = listed(sbn) ?: return
        PhoneFeed.posted.incrementAndGet()
        val n = sbn!!.notification ?: return
        if (skipped(n)) return
        val extras = n.extras
        val title = FeedRules.clean(extras?.getCharSequence(Notification.EXTRA_TITLE), FeedRules.TITLE_MAX)
        val big = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
        val text = FeedRules.clean(if (!big.isNullOrBlank()) big else extras?.getCharSequence(Notification.EXTRA_TEXT),
            FeedRules.TEXT_MAX)
        val key = PhoneFeed.keyHash(this, sbn.key)
        if (FeedRules.dropReason(pkg, title, text) != null) {
            PhoneFeed.repeats.dropped(key)
            PhoneFeed.dropped.incrementAndGet()
            return
        }
        val verdict = PhoneFeed.repeats.posted(key, (title + "\u0000" + text).hashCode())
        if (verdict == FeedRules.Seen.Verdict.SAME) return
        PhoneFeed.kept.incrementAndGet()
        val item = JSONObject()
            .put("kind", "posted")
            .put("key", key)
            .put("pkg", pkg)
            .put("channel", FeedRules.safeChannel(FeedRules.clean(n.channelId, FeedRules.CHANNEL_MAX)))
            .put("at", sbn.postTime)
            .put("title", FeedRules.safeTitle(title))
            .put("text", text)
            .put("update", verdict == FeedRules.Seen.Verdict.UPDATE)
        // Android's own flag for a group conversation (1.7.1), sent only when the notification sets it: a missing flag
        // stays unknown, and the laptop never turns group chatter, or an unknown chat, into a nudge.
        if (extras?.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION) == true) {
            item.put("group", extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false))
        }
        PhoneFeed.enqueue(this, item, PhoneFeedContact.clues(this, pkg, title, extras))
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        val pkg = listed(sbn) ?: return
        val key = PhoneFeed.keyHash(this, sbn!!.key)
        if (PhoneFeed.repeats.wasDropped(key)) return
        val n = sbn.notification
        if (n != null && skipped(n)) return
        PhoneFeed.enqueue(this, JSONObject()
            .put("kind", "removed")
            .put("key", key)
            .put("pkg", pkg)
            .put("channel", FeedRules.safeChannel(FeedRules.clean(n?.channelId, FeedRules.CHANNEL_MAX)))
            .put("at", System.currentTimeMillis())
            .put("reason", FeedRules.removal(reason, REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL,
                REASON_GROUP_SUMMARY_CANCELED)))
    }
}
