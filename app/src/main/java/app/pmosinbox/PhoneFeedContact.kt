package app.pmosinbox

import android.Manifest
import android.app.Notification
import android.app.Person
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * Whether the sender of a one-to-one WhatsApp or Messages notification is saved in his Contacts (rt-5822c93ad981).
 *
 * The laptop drafts a chat reply only for someone he knows, and a name is no proof: anyone can send a text as "Mom".
 * So the sender is looked up by the contact link the chat app attached, or in Messages by the phone number, and never
 * by name. The lookup runs here, on the phone. All that leaves is one word on the item, true or false. No name, number
 * or link from Contacts is kept, logged or sent.
 *
 * Nothing is said (no flag at all) when the lookup did not run: another app, a group, or Contacts not allowed.
 * Any doubt is false. True means the sender the app names is a saved contact: a business he saved counts, and a text
 * sent with a faked copy of a saved number can't be told apart, so the laptop never trusts the words themselves.
 */
object PhoneFeedContact {

    /** One person on the notification: the link the app attached (may be empty), a bot mark, and the key and name the app
     *  gave. The name only tells people on one notification apart. It is never looked up. */
    data class Who(val link: String, val bot: Boolean = false, val key: String = "", val name: String = "") {
        val unnamed: Boolean get() = key.isEmpty() && name.isEmpty()
        /** The same person on this notification: by key when both have one, else by name when both have one. */
        fun same(o: Who): Boolean = when {
            key.isNotEmpty() && o.key.isNotEmpty() -> key == o.key
            name.isNotEmpty() && o.name.isNotEmpty() -> name == o.name
            else -> false
        }
    }

    /** What the lookup needs, copied out of the notification before the listener returns. Held in memory only.
     *  `messages` is false when the notification lists no messages at all, and `me` is the phone's owner on it. */
    class Clues(val pkg: String, val title: String, val messages: Boolean, val senders: List<Who>, val people: List<Who>,
                val me: Who?)

    /** Since this process started, for the Phone feed page: how one app's lookups went. Counts only. */
    class Tally {
        val yesByLink = AtomicInteger()
        val yesByNumber = AtomicInteger()
        val no = AtomicInteger()
        /** The app attached nothing to look up. If every chat lands here, the flag says nothing about his contacts. */
        val unlinked = AtomicInteger()
        /** Contacts gave no answer, so the item says nothing. */
        val failed = AtomicInteger()
    }
    val whatsApp = Tally()
    val messages = Tally()

    private const val MESSAGES_READ = 50

    fun allowed(ctx: Context): Boolean =
        ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    // --- rules (no Android calls, so the unit tests run them) ---------------------------------------------------------

    /** Looked up only for the two chat apps, and only when Android itself marks the chat as not a group. */
    fun asked(pkg: String, group: Boolean?): Boolean =
        (pkg == FeedRules.WHATSAPP || pkg == FeedRules.MESSAGES) && group == false

    /** A title that is already a no: a number, or WhatsApp's "~" in front of a name he hasn't saved. */
    fun namedTitle(title: String): Boolean {
        val t = title.trim()
        return t.any { it.isLetter() } && !t.startsWith("~") && FeedRules.safeTitle(t) == t
    }

    /** The one link to look up, or null on any doubt: no link, two different ones, a sender without one beside a sender
     *  with one, or a bot. The notification's people list (who Android's own Do Not Disturb takes it to be from) stands in
     *  only when one sender has no link of their own and the list holds one person who isn't somebody else, or him. */
    fun link(messages: Boolean, senders: List<Who>, people: List<Who>, me: Who? = null): String? {
        if ((senders + people).any { it.bot }) return null
        val sent = senders.map { it.link }.distinct()
        if (sent.any { it.isNotEmpty() }) return sent.singleOrNull()
        val person = people.distinct().singleOrNull()?.takeIf { it.link.isNotEmpty() } ?: return null
        if (me != null && (person.same(me) || person.link == me.link || (person.name.isNotEmpty() && person.name == me.name))) return null
        if (!messages) return person.link
        val from = senders.firstOrNull() ?: return null
        if (from.unnamed || senders.any { it != from }) return null
        return person.link.takeIf { person.unnamed || person.same(from) }
    }

    /** The lookup key inside a contact link, or null when it is no link to one saved contact. Only the key is used, in a
     *  link built here, so an app can't point the lookup at anything else. Refused: another provider, a query or a
     *  fragment ("encoded" links carry a made-up contact in one), his own card, and a key with no id in it. */
    fun lookupKey(authority: String?, segments: List<String>, query: String?, fragment: String?): String? {
        if (authority != "com.android.contacts" || query != null || fragment != null) return null
        if (segments.size !in 3..4 || segments[0] != "contacts" || segments[1] != "lookup") return null
        if (segments.size == 4 && (segments[3].isEmpty() || segments[3].any { it !in '0'..'9' })) return null
        val key = segments[2]
        // A "%" left after decoding is in no key Contacts writes for an id it was given plain, so it is a no.
        return key.takeIf { it.length <= 2000 && '%' !in it && ids(it) != null }
    }

    /** The ids in a lookup key, one per account the contact is in, or null when any part holds a name only or can't be
     *  read. Parts are split at single dots, and a dot inside an id is written twice. "r" parts are a row's number and then
     *  the name, which Android falls back to when the row is gone: only the number counts here. */
    fun ids(key: String): Set<String>? {
        val out = mutableSetOf<String>()
        for (part in key.replace("..", "\u0000").split(".")) {
            if (ROW.matches(part)) out.add(part.substringBefore('-')) else if (ID.matches(part)) out.add(part) else return null
        }
        return out
    }
    private val ID = Regex("^[0-9]+[ie].+$")
    private val ROW = Regex("^[0-9]+r[0-9]+-.*$")   // Android puts the row's number into its query as it is

    /** The contact Android found is the one the link names: they share an account's id, so a match by name is a no. */
    fun sameContact(asked: String, found: String?): Boolean {
        val a = ids(asked) ?: return false
        val b = ids(found ?: return false) ?: return false
        return a.any { it in b }
    }

    /** Digits and the usual marks between them. Android turns letters into digits, so "1800MOM" would pass as a number. */
    fun plainNumber(raw: String): Boolean = PLAIN_NUMBER.matches(raw) && raw.count { it in '0'..'9' } in 7..15
    private val PLAIN_NUMBER = Regex("^\\+?[0-9 ().-]+$")

    /** The same full number, country code included. Android's own match also accepts a few shared last digits. */
    fun sameNumber(wanted: String?, candidates: List<String?>): Boolean =
        wanted != null && FULL_NUMBER.matches(wanted) && candidates.any { it == wanted }
    private val FULL_NUMBER = Regex("^\\+\\d{8,15}$")

    // --- the notification ---------------------------------------------------------------------------------------------

    /** Reads who sent it, never what it says. Null when the lookup is not for this notification. */
    fun clues(ctx: Context, pkg: String, title: String, extras: Bundle?): Clues? {
        if (extras == null || !allowed(ctx)) return null
        val group = if (extras.containsKey(Notification.EXTRA_IS_GROUP_CONVERSATION))
            extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, true) else null
        if (!asked(pkg, group)) return null
        return try {
            @Suppress("DEPRECATION")
            val me = extras.getParcelable<Person>(Notification.EXTRA_MESSAGING_PERSON)?.let(::who)
            @Suppress("DEPRECATION")
            val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES).orEmpty().toList().takeLast(MESSAGES_READ)
                .filterIsInstance<Bundle>()
            val senders = messages.mapNotNull(::sender).filter { me == null || me.key.isEmpty() || it.key != me.key }
            @Suppress("DEPRECATION")
            val people = extras.getParcelableArrayList<Person>(Notification.EXTRA_PEOPLE_LIST).orEmpty()
                .map(::who)
            Clues(pkg, title, messages.isNotEmpty(), senders, people, me)
        } catch (e: Exception) { null }
    }

    /** Who one message is from. Null for his own reply, which names nobody. A name with no person behind it is kept as a
     *  sender with no link. */
    private fun sender(message: Bundle): Who? {
        @Suppress("DEPRECATION")
        message.getParcelable<Person>("sender_person")?.let { return who(it) }
        return message.getCharSequence("sender")?.let { Who("", name = it.toString()) }
    }

    private fun who(p: Person) = Who(p.uri.orEmpty(), p.isBot, p.key.orEmpty(), p.name?.toString().orEmpty())

    // --- the lookup, on the phone feed's own thread -------------------------------------------------------------------

    fun saved(ctx: Context, clues: Clues): Boolean? {
        if (!allowed(ctx)) return null
        val tally = if (clues.pkg == FeedRules.WHATSAPP) whatsApp else messages
        return try {
            val link = link(clues.messages, clues.senders, clues.people, clues.me)?.let(Uri::parse)
            val usable = link != null && (link.scheme == "content" || (link.scheme == "tel" && clues.pkg == FeedRules.MESSAGES))
            val found = if (usable && namedTitle(clues.title)) find(ctx, link!!) else false
            when {
                !usable -> tally.unlinked
                found == true -> if (link!!.scheme == "tel") tally.yesByNumber else tally.yesByLink
                found == false -> tally.no
                else -> tally.failed
            }.incrementAndGet()
            found
        } catch (e: Exception) {
            tally.failed.incrementAndGet()
            null
        }
    }

    private fun find(ctx: Context, link: Uri): Boolean? {
        if (link.scheme == "tel") return byNumber(ctx, link.schemeSpecificPart.orEmpty())
        val key = lookupKey(link.authority, link.pathSegments, link.encodedQuery, link.encodedFragment) ?: return false
        return byKey(ctx, key)   // null when Contacts gave no answer: nothing is said
    }

    private fun byKey(ctx: Context, key: String): Boolean? {
        val uri = ContactsContract.Contacts.CONTENT_LOOKUP_URI.buildUpon().appendPath(key).build()
        return ctx.contentResolver.query(uri, arrayOf(ContactsContract.Contacts.LOOKUP_KEY), null, null, null)?.use { c ->
            c.moveToFirst() && sameContact(key, Uri.decode(c.getString(0)))   // Contacts hands the key back encoded
        }
    }

    private fun byNumber(ctx: Context, number: String): Boolean? {
        if (!plainNumber(number)) return false
        val country = ctx.getSystemService(TelephonyManager::class.java)?.simCountryIso.orEmpty().uppercase()
        val wanted = PhoneNumberUtils.formatNumberToE164(number, country) ?: return false
        val uri = ContactsContract.PhoneLookup.CONTENT_FILTER_URI.buildUpon().appendPath(wanted).build()
        val columns = arrayOf(ContactsContract.PhoneLookup.NUMBER, ContactsContract.PhoneLookup.NORMALIZED_NUMBER)
        return ctx.contentResolver.query(uri, columns, null, null, null)?.use { c ->
            var same = false
            while (!same && c.moveToNext()) {
                same = sameNumber(wanted, listOf(c.getString(1),
                    c.getString(0)?.let { PhoneNumberUtils.formatNumberToE164(it, country) }))
            }
            same
        }
    }
}
