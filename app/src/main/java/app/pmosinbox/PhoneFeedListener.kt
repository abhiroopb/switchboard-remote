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

        /** Clears what ClearRules allows of these, one by one, and says why each of the others stays. No word means Android
         *  was asked, and onNotificationRemoved says when it has gone. Null: not connected. */
        fun clear(asks: List<ClearRules.Ask>): List<Pair<ClearRules.Ask, String?>>? {
            val reader = live ?: return null
            return asks.map { ask -> ask to try { reader.clearOne(ask) } catch (e: Exception) { "failed" } }
        }
    }

    private lateinit var prefs: Prefs
    /** Hashed keys this reader cleared itself, with when and the mark, until Android says they are gone. */
    private val ours = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, String>>()
    /** When each of the last clears happened, for the cap on an hour. Used on the phone feed's own thread only. */
    private val cleared = ArrayDeque<Long>()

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

    private class Read(val facts: ClearRules.Facts, val withheld: Boolean, val mark: String, val times: List<Long>?)

    /** What a listed app's notification says, for the record and for clearing alike, so the two can never differ. */
    private fun read(sbn: StatusBarNotification, n: Notification): Read {
        val extras = n.extras
        val rawTitle = extras?.getCharSequence(Notification.EXTRA_TITLE)
        val big = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
        val rawText = if (!big.isNullOrBlank()) big else extras?.getCharSequence(Notification.EXTRA_TEXT)
        val title = FeedRules.clean(rawTitle, FeedRules.TITLE_MAX)
        val text = FeedRules.clean(rawText, FeedRules.TEXT_MAX)
        // A chat that lists no messages can't show whether one was missed, and a list of lines holds more than was read.
        val times = if (ClearRules.chat(sbn.packageName)) PhoneFeedMessages.times(extras) else null
        val lines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.size ?: 0
        val more = lines > 1 || (ClearRules.chat(sbn.packageName) && times == null)
        val facts = ClearRules.Facts(
            pkg = sbn.packageName, clearable = sbn.isClearable, flags = n.flags, category = n.category,
            fullScreen = n.fullScreenIntent != null, template = extras?.getString(Notification.EXTRA_TEMPLATE) ?: "",
            media = extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true,
            clock = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true,
            buttons = n.actions?.size ?: 0, title = title, text = text,
            cut = more || (rawTitle?.length ?: 0) > FeedRules.TITLE_MAX || (rawText?.length ?: 0) > FeedRules.TEXT_MAX)
        val withheld = FeedRules.dropReason(sbn.packageName, title, text) != null
        val mark = PhoneFeed.mark(this, sbn.key, times?.max() ?: n.`when`.takeIf { it > 0 } ?: sbn.postTime, if (withheld) null else title to text)
        return Read(facts, withheld, mark, times)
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
        PhoneFeed.arrived(this, sbn)
        val key = PhoneFeed.keyHash(this, sbn.key)
        val got = read(sbn, n)
        val item = JSONObject().put("key", key).put("pkg", pkg).put("at", sbn.postTime).put("mark", got.mark)
        if (got.withheld) {
            // Its words stay here. The row says only that this app has something up that the laptop did not read.
            val again = PhoneFeed.repeats.posted(key, got.mark.hashCode()) == FeedRules.Seen.Verdict.SAME || PhoneFeed.followed.has(key, got.mark)
            PhoneFeed.followed.posted(key, got.mark)
            PhoneFeed.followed.doubt(key)
            if (again) return PhoneFeed.read(this, sbn, sent = false)
            PhoneFeed.dropped.incrementAndGet()
            PhoneFeed.enqueue(this, item.put("kind", "held").put("prev", PhoneFeed.followed.hand(key, got.mark)))
            return PhoneFeed.read(this, sbn, sent = true)
        }
        val title = got.facts.title
        val text = got.facts.text
        // By the mark, so the laptop always has a row for what is up now, and the same words sent again are a new message.
        val seen = PhoneFeed.repeats.posted(key, got.mark.hashCode())
        // Why it could never be cleared, in one fixed word (2.0.1). The phone checks again before it clears anything.
        val followed = PhoneFeed.followed
        val verdict = if (followed.has(key, got.mark)) FeedRules.Seen.Verdict.SAME else seen
        val hold = when {
            followed.isUnsure(key) -> "before"
            got.times != null && !followed.whole(key, got.times) -> "unread"   // more came than this one row can say
            // It went up again with no row of its own, so the laptop has no record of this one.
            verdict == FeedRules.Seen.Verdict.SAME && !followed.started(key) -> "unread"
            else -> ClearRules.hold(got.facts)
        }
        followed.posted(key, got.mark)
        if (hold != null) followed.doubt(key) else got.times?.let { followed.learn(key, it) }
        if (verdict == FeedRules.Seen.Verdict.SAME) return PhoneFeed.read(this, sbn, sent = false)
        PhoneFeed.kept.incrementAndGet()
        item.put("kind", "posted")
            .put("channel", FeedRules.safeChannel(FeedRules.clean(n.channelId, FeedRules.CHANNEL_MAX)))
            .put("title", FeedRules.safeTitle(title))
            .put("text", text)
            .put("update", verdict == FeedRules.Seen.Verdict.UPDATE)
        hold?.let { item.put("hold", it) }
        item.put("prev", followed.hand(key, got.mark))
        // Android's own flag for a group conversation (1.7.1), sent only when the notification sets it: a missing flag
        // stays unknown, and the laptop never turns group chatter, or an unknown chat, into a nudge.
        val extras = n.extras
        if (extras?.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION) == true) {
            item.put("group", extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false))
        }
        PhoneFeed.enqueue(this, item, PhoneFeedContact.clues(this, pkg, title, extras))
        PhoneFeed.read(this, sbn, sent = true)   // last, since it saves what the reader knows: never more than it handed over
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        val how = FeedRules.removal(reason, REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL, REASON_GROUP_SUMMARY_CANCELED)
        val byReader = reason == REASON_LISTENER_CANCEL
        if (sbn != null && ownCheck(sbn)) return PhoneFeed.checkGone(this, sbn, ours = byReader)
        if (sbn != null && counted(sbn)) PhoneFeed.gone(this, sbn, his = if (byReader) null else how != "other")
        val pkg = listed(sbn) ?: return
        val key = PhoneFeed.keyHash(this, sbn!!.key)
        val n = sbn.notification
        if (n != null && skipped(n)) return
        val mine = ours.remove(key)?.takeIf { byReader && System.currentTimeMillis() - it.first < 60_000L }
        // An app that takes its own group summary down gives the same reason as his swipe, so that one is never taken as his.
        val his = how != "other" && reason != REASON_GROUP_SUMMARY_CANCELED
        PhoneFeed.followed.removed(key, settled = his || (mine != null && PhoneFeed.followed.shows(key, mine.second)))
        PhoneFeed.enqueue(this, JSONObject()
            .put("kind", "removed")
            .put("key", key)
            .put("pkg", pkg)
            .put("channel", FeedRules.safeChannel(FeedRules.clean(n?.channelId, FeedRules.CHANNEL_MAX)))
            .put("at", System.currentTimeMillis())
            // Its own word, so the laptop never takes a clear of ours for him opening or dismissing it.
            .put("reason", if (mine != null) "nudges" else how))
        if (mine != null) PhoneFeed.cleared(this, pkg, key, mine.second)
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

    /** Asks Android to clear one notification, or says in one fixed word why it stays. */
    private fun clearOne(ask: ClearRules.Ask): String? {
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
        val now = System.currentTimeMillis()
        while (cleared.isNotEmpty() && now - cleared.first() > 60 * 60_000L) cleared.removeFirst()
        if (cleared.size >= ClearRules.HOUR_MAX) return "stopped"
        cleared.addLast(now)
        ours[ask.key] = now to ask.mark
        cancelNotification(sbn.key)
        return null
    }
}
