package app.pmosinbox

import app.pmosinbox.PhoneFeedContact.Who
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Whether a chat's sender is saved (rt-5822c93ad981). Every name, number and link here is invented. */
class PhoneFeedContactTest {
    private val link = "content://com.android.contacts/contacts/lookup/3152i7a1b2c/17"
    private val friend = Who(link, key = "k1", name = "Invented Friend")
    private val bare = friend.copy(link = "")

    private fun pick(senders: List<Who>, people: List<Who> = emptyList(), messages: Boolean = true) =
        PhoneFeedContact.link(messages, senders, people)

    @Test fun onlyOneToOneChatsInTheTwoChatAppsAreLookedUp() {
        assertTrue(PhoneFeedContact.asked(FeedRules.WHATSAPP, false))
        assertTrue(PhoneFeedContact.asked(FeedRules.MESSAGES, false))
        assertFalse(PhoneFeedContact.asked(FeedRules.WHATSAPP, true))
        assertFalse(PhoneFeedContact.asked(FeedRules.MESSAGES, null))   // Android didn't say: no flag
        assertFalse(PhoneFeedContact.asked(FeedRules.GOOGLE_HOME, false))
    }

    @Test fun aNameAloneIsNeverEnough() {
        val mom = Who("", name = "Mom")
        assertNull(pick(emptyList()))
        assertNull(pick(listOf(mom)))
        assertNull(pick(listOf(mom), listOf(mom)))
        assertNull(pick(emptyList(), listOf(mom), messages = false))
    }

    @Test fun theSendersOwnLinkComesFirst() {
        assertEquals(link, pick(listOf(friend, friend)))
        assertEquals(link, pick(listOf(friend), listOf(Who("tel:+15550100111"))))
    }

    @Test fun thePeopleListStandsInOnlyForTheOneSender() {
        assertEquals(link, pick(listOf(bare, bare), listOf(friend)))
        assertEquals(link, pick(listOf(bare), listOf(Who(link))))               // a link with nobody's name on it
        assertEquals(link, pick(emptyList(), listOf(friend), messages = false))
        assertNull(pick(emptyList(), listOf(friend)))                           // messages, and none from anyone else
        assertNull(pick(listOf(bare), listOf(Who(link, key = "k2", name = "Invented Friend"))))
        assertNull(pick(listOf(Who("", name = "Stranger")), listOf(Who(link, name = "Invented Friend"))))
        assertNull(pick(listOf(Who("")), listOf(friend)))
        // The list names only the phone's owner: by key, by link or by name, that is nobody else (security review).
        val sender = listOf(Who("", name = "Stranger"))
        for (me in listOf(Who("", key = "k1"), Who(link, key = "me"), Who("", name = "Invented Friend"))) {
            assertNull(PhoneFeedContact.link(true, sender, listOf(friend.copy(name = "Invented Friend", key = if (me.key == "k1") "k1" else "")), me))
            assertNull(PhoneFeedContact.link(false, emptyList(), listOf(friend), me))
        }
        assertNull(PhoneFeedContact.link(true, sender, listOf(Who(link)), Who(link, name = "Me")))
        assertEquals(link, PhoneFeedContact.link(true, sender, listOf(Who(link)), Who("", name = "Me")))
        assertNull(pick(listOf(bare, Who("", key = "k2")), listOf(friend)))     // two senders
        assertNull(pick(listOf(bare), listOf(friend, Who("tel:+15550100111"))))
    }

    @Test fun doubtIsNo() {
        for (title in listOf("", "+1 555 010 0199", "(555) 010-0199", "72975", "~ Invented Friend", "+65 9000 0000 (2 messages)")) {
            assertFalse(title, PhoneFeedContact.namedTitle(title))
        }
        assertTrue(PhoneFeedContact.namedTitle("Invented Friend (2 messages)"))
        assertNull(pick(listOf(friend.copy(bot = true))))
        assertNull(pick(listOf(friend), listOf(Who(link, bot = true))))
        assertNull(pick(listOf(friend, Who("", name = "Stranger"))))            // one sender has no link
        assertNull(pick(listOf(friend, Who("tel:+15550100111"))))               // two links
    }

    @Test fun onlyARealContactLinkIsLookedUp() {
        val who = "com.android.contacts"
        fun key(vararg path: String, by: String? = who, query: String? = null, fragment: String? = null) =
            PhoneFeedContact.lookupKey(by, path.toList(), query, fragment)
        assertEquals("3152i7a1b2c", key("contacts", "lookup", "3152i7a1b2c", "17"))
        assertEquals("3152i7a1b2c", key("contacts", "lookup", "3152i7a1b2c"))
        assertEquals("0r12-2A4B.3152i7a1b2c", key("contacts", "lookup", "0r12-2A4B.3152i7a1b2c", "17"))
        // An account's id with dots in it is written with each dot twice, and "..n" is no name part (code review).
        for (dotted in listOf("1234e15550100199@s..example..net", "1234i7a1b.1234e1555@s..example..net")) {
            assertEquals(dotted, key("contacts", "lookup", dotted))
        }
        assertNull(key("contacts", "lookup", "3152i7a1b2c", by = "app.example.provider"))
        assertNull(key("contacts", "lookup", "3152i7a1b2c", by = "10@com.android.contacts"))   // another user's contacts
        assertNull(key("contacts", "lookup", "3152i7a1b2c", by = null))
        assertNull(key("contacts", "17"))                                 // a bare id can point at someone else later
        assertNull(key("contacts", "lookup", "3152i7a1b2c", "photo"))
        assertNull(key("contacts", "lookup", "3152i7a1b2c", "17", "entities"))
        assertNull(key("contacts", "lookup", " "))
        assertNull(key("contacts", "lookup", "profile"))                  // his own card (security review)
        // An "encoded" link carries a made-up contact inside the link itself, and Contacts would read it back as found.
        assertNull(key("contacts", "lookup", "encoded"))
        assertNull(key("contacts", "lookup", "3152i7a1b2c", query = "directory=5"))
        assertNull(key("contacts", "lookup", "3152i7a1b2c", fragment = "{}"))
        // A part that holds only a name would match by name. A row's number is a number.
        for (named in listOf("0n2A4B", "3152i7a1b2c.0n2A4B", "12e5abc...0n2A4B", "0%6E2A4B", "0r1) OR (1-2A", "0r-2A4B", "0r12")) {
            assertNull(named, key("contacts", "lookup", named))
        }
    }

    @Test fun aMatchByNameIsNotTheSameContact() {
        // "r" parts: a row's number, then the name. Android falls back to the name when the row is gone (both reviews).
        assertTrue(PhoneFeedContact.sameContact("0r12-2A4B", "0r12-2A4B"))
        assertTrue(PhoneFeedContact.sameContact("0r12-2A4B", "0r12-5C5C"))      // renamed since
        assertFalse(PhoneFeedContact.sameContact("0r12-2A4B", "0r99-2A4B"))     // another contact with that name
        assertFalse(PhoneFeedContact.sameContact("0r12-2A4B", "7r12-2A4B"))     // another account
        assertTrue(PhoneFeedContact.sameContact("3152i7a1b2c", "3152i7a1b2c.1234e1555@s..example..net"))   // linked since
        assertFalse(PhoneFeedContact.sameContact("3152i7a1b2c", "3152i7a1b2"))
        assertFalse(PhoneFeedContact.sameContact("3152i7a1b2c", "profile"))
        assertFalse(PhoneFeedContact.sameContact("3152i7a1b2c", null))
    }

    @Test fun numbersMatchInFull() {
        assertTrue(PhoneFeedContact.sameNumber("+15550100199", listOf(null, "+15550100199")))
        assertFalse(PhoneFeedContact.sameNumber("+15550100199", listOf("+655550100199", "5550100199", null)))
        assertFalse(PhoneFeedContact.sameNumber(null, listOf(null)))
        assertFalse(PhoneFeedContact.sameNumber("72975", listOf("72975")))
        assertTrue(PhoneFeedContact.plainNumber("+1 (555) 010-0199"))
        for (raw in listOf("", "Mom", "1800MOM", "+1555MOMHOME", "72975", "+15550100199;ext=2", "+1555010019912345678")) {
            assertFalse(raw, PhoneFeedContact.plainNumber(raw))
        }
    }

    // --- the code itself ----------------------------------------------------------------------------------------------

    private fun src(name: String): String =
        listOf(File("src/main/java/app/pmosinbox"), File("app/src/main/java/app/pmosinbox")).first { it.isDirectory }
            .let { File(it, name).readText() }

    /** Contacts are read and never changed, logged, stored or sent: only true or false leaves this file. */
    @Test fun theLookupOnlyReadsAndKeepsNothing() {
        val code = src("PhoneFeedContact.kt")
        for (word in listOf(".insert(", ".update(", ".delete(", "bulkInsert", "applyBatch", "Log.", "println", "File(", "Prefs",
                "JSONObject", "Api(", "http", "DISPLAY_NAME", "EXTRA_TEXT", "EXTRA_BIG_TEXT", "\"text\"")) {
            assertFalse("PhoneFeedContact.kt contains $word", code.contains(word))
        }
        assertTrue(code.contains("fun saved(ctx: Context, clues: Clues): Boolean?"))
        // no permission, no reading: both the notification's people and the lookup stop first
        assertTrue(code.substringAfter("fun clues(").substringBefore("extras.containsKey").contains("!allowed(ctx)) return null"))
        assertTrue(code.substringAfter("fun saved(").substringBefore("link(").contains("if (!allowed(ctx)) return null"))
    }

    /** The listener itself may not read people or messages (PhoneFeedTest). This file may, and reads these and no more. */
    @Test fun theseExtrasAndNoOthersAreRead() {
        val code = src("PhoneFeedContact.kt")
        assertEquals(setOf("EXTRA_IS_GROUP_CONVERSATION", "EXTRA_MESSAGING_PERSON", "EXTRA_MESSAGES", "EXTRA_PEOPLE_LIST"),
            Regex("EXTRA_[A-Z_]+").findAll(code).map { it.value }.toSet())
        assertEquals(setOf("sender_person", "sender"),
            Regex("\\.get\\w*(?:<\\w+>)?\\(\"([^\"]+)\"\\)").findAll(code).map { it.groupValues[1] }.toSet())
        for (word in listOf("\"android.", "keySet", "extras.get(")) assertFalse(word, code.contains(word))
    }

    @Test fun nothingElseInTheAppReadsContacts() {
        val dir = listOf(File("src/main/java/app/pmosinbox"), File("app/src/main/java/app/pmosinbox")).first { it.isDirectory }
        val readers = dir.walkTopDown().filter { it.name.endsWith(".kt") && it.readText().let { t -> "ContactsContract" in t || "com.android.contacts" in t } }.map { it.name }.toList()
        assertEquals(listOf("PhoneFeedContact.kt"), readers)
        assertTrue(src("PhoneFeed.kt").contains("PhoneFeedContact.saved(app, it) }?.let { item.put(\"saved\", it) }"))
    }

    @Test fun theReasonIsOneLineAndAsksNothingElse() {
        assertFalse(FeedRules.CONTACTS_WHY.contains("\n"))
        assertTrue(FeedRules.CONTACTS_WHY.length <= 90)
        assertTrue(FeedRules.CONTACTS_OFF.contains("Everything else works without it"))
        assertEquals("WhatsApp: no message checked yet.", FeedRules.contactsLine("WhatsApp", 0, 0, 0, 0, 0))
        assertEquals("Messages: 3 saved (1 by contact link, 2 by number), 4 not saved, 5 with nothing to look up.",
            FeedRules.contactsLine("Messages", 1, 2, 4, 5, 0))
        assertTrue(FeedRules.contactsLine("Messages", 0, 0, 0, 0, 2).endsWith("0 with nothing to look up, 2 failed."))
    }
}
