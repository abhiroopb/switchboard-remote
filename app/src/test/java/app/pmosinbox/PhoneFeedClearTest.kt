package app.pmosinbox

import android.app.Notification
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switchboard 2.0.1: what may be cleared, what is counted, and what was followed. Every word here is invented. */
class PhoneFeedClearTest {
    private val chat = ClearRules.Facts(pkg = FeedRules.WHATSAPP, clearable = true, flags = 0, category = Notification.CATEGORY_MESSAGE,
        fullScreen = false, template = "android.app.Notification\$MessagingStyle", media = false, clock = false, buttons = 2,
        title = "Invented Friend", text = "haha nice", cut = false)
    private val home = chat.copy(pkg = FeedRules.GOOGLE_HOME, category = null, template = "", buttons = 0, title = "Invented home",
        text = "Invented lamp is offline")

    @Test fun anOrdinaryChatAndHomeActivityMayClear() {
        assertNull(ClearRules.hold(chat))
        assertNull(ClearRules.hold(home))
    }

    @Test fun whatNeverClears() {
        val never = listOf(
            "app" to chat.copy(pkg = "com.inventedbank.app"), "app" to home.copy(pkg = FeedRules.NEST),
            "app" to home.copy(pkg = "com.google.android.deskclock"), "app" to home.copy(pkg = FeedRules.SHELL),
            "group" to chat.copy(flags = Notification.FLAG_GROUP_SUMMARY),
            "running" to chat.copy(clearable = false), "running" to chat.copy(flags = Notification.FLAG_ONGOING_EVENT),
            "running" to chat.copy(flags = Notification.FLAG_FOREGROUND_SERVICE), "running" to chat.copy(flags = Notification.FLAG_NO_CLEAR),
            "alarm" to chat.copy(flags = Notification.FLAG_INSISTENT), "alarm" to chat.copy(fullScreen = true),
            "alarm" to chat.copy(category = Notification.CATEGORY_ALARM), "call" to chat.copy(category = Notification.CATEGORY_CALL),
            "call" to chat.copy(category = "missed_call"), "media" to chat.copy(category = Notification.CATEGORY_TRANSPORT),
            "directions" to chat.copy(category = Notification.CATEGORY_NAVIGATION), "timer" to chat.copy(category = "stopwatch"),
            "reminder" to chat.copy(category = Notification.CATEGORY_REMINDER), "media" to chat.copy(media = true),
            "media" to chat.copy(template = "android.app.Notification\$MediaStyle"),
            "call" to chat.copy(template = "android.app.Notification\$CallStyle"), "timer" to chat.copy(clock = true),
            "call" to chat.copy(text = "Missed voice call"),
            "alarm" to home.copy(text = "Smoke detected in the invented hall"), "alarm" to home.copy(text = "Front door unlocked"),
            "sign-in" to home.copy(text = "Is it you trying to connect?"),
            "buttons" to home.copy(buttons = 1), "system" to chat.copy(category = null),
            "sign-in" to chat.copy(text = "New login from a device, was this you?"), "alarm" to home.copy(text = "Glass breaking heard"),
            "alarm" to home.copy(text = "Water leaking under the invented sink"), "alarm" to home.copy(text = "Alarms are sounding"),
            "alarm" to home.copy(text = "Garage door is open"),
            "private" to chat.copy(text = "Your invented code is 482913"), "private" to chat.copy(text = "Your lab results are ready"),
            "unread" to chat.copy(text = ""), "unread" to chat.copy(cut = true),
        )
        for ((why, facts) in never) assertEquals(facts.toString(), why, ClearRules.hold(facts))
    }

    @Test fun anAskIsOneKeyAndOneMark() {
        fun ask(key: Any?, mark: Any? = "b".repeat(16)) = JSONObject().put("pkg", FeedRules.WHATSAPP).put("key", key).put("mark", mark)
        val good = ask("a".repeat(16))
        fun asks(vararg o: Any) = ClearRules.asks(JSONObject().put("clear", JSONArray(o.toList())))
        assertEquals(1, asks(good, good).size)
        assertEquals(0, asks(ask("*"), ask(""), ask("A".repeat(16)), ask("a".repeat(16), ""), "all").size)
        assertEquals(0, ClearRules.asks(JSONObject().put("clear", "all")).size)
        assertEquals(0, ClearRules.asks(JSONObject()).size)
        assertEquals(ClearRules.ASKS_MAX, asks(*Array(50) { ask(String.format("%016x", it)) }).size)
    }

    @Test fun aMarkChangesWithTheWordsAndTheTime() {
        val salt = ByteArray(32) { 1 }
        val mark = ClearRules.mark("k", 1, "Invented Friend", "haha", salt)
        assertTrue(mark.matches(Regex("[0-9a-f]{16}")))
        assertEquals(mark, ClearRules.mark("k", 1, "Invented Friend", "haha", salt))
        for (other in listOf(ClearRules.mark("k", 2, "Invented Friend", "haha", salt), ClearRules.mark("k", 1, "Invented Friend", "haha?", salt),
                ClearRules.mark("k", 1, "Invented Friendhaha", "", salt), ClearRules.heldMark("k", 1, salt))) assertNotEquals(mark, other)
    }

    // --- what the reader has followed ---------------------------------------------------------------------------------

    @Test fun whatWasUpBeforeTheReaderIsNeverSure() {
        val f = Followed()
        f.posted("known", "m1"); f.hand("known", "m1")
        assertTrue(f.shows("known", "m1"))
        assertFalse(f.shows("known", "m2"))
        f.look(mapOf("known" to "m1", "old" to "m2"))
        assertFalse(f.isUnsure("known"))
        assertTrue(f.isUnsure("old"))
        f.posted("old", "m3")
        assertTrue("a new message on an old chat doesn't make the old one known", f.isUnsure("old"))
        f.removed("old", settled = true)
        f.posted("old", "m4")
        assertFalse("it went away, so this one is new", f.isUnsure("old"))
    }

    /** Security review, 2.0.1: each of these could have come back as known. */
    @Test fun aDoubtLastsUntilItHasGone() {
        val f = Followed()
        f.posted("a", "m1"); f.doubt("a")          // it said something withheld
        f.posted("a", "m2")                        // and then something harmless on the same chat
        assertTrue(f.isUnsure("a"))
        f.look(mapOf("a" to "m2"))
        assertTrue(f.isUnsure("a"))
        assertTrue(Followed().apply { load(f.save()); look(mapOf("a" to "m2")) }.isUnsure("a"))
        f.look(emptyMap())                         // gone while the reader was away
        f.look(mapOf("a" to "m2"))                 // and the same one is back, unseen
        assertTrue(f.isUnsure("a"))
    }

    @Test fun switchingTheCountOffDropsTheOtherApps() {
        val c = DayCounts()
        c.posted("2027-01-02", "com.invented.music", "k1")
        c.read("2027-01-02", FeedRules.WHATSAPP, sent = true)
        c.keepOnly(setOf(FeedRules.WHATSAPP))
        assertEquals(listOf(FeedRules.WHATSAPP), c.body("2027-01-02").getJSONObject("apps").keys().asSequence().toList())
    }

    @Test fun aChangeWhileTheReaderWasAwayIsNotSure() {
        val before = Followed().apply { for (k in listOf("a", "b", "c")) { posted(k, "m1"); hand(k, "m1") }; posted("c", "m2") }
        val after = Followed().apply { load(before.save()); look(mapOf("a" to "m1", "b" to "m2", "c" to "m2")) }
        assertFalse(after.isUnsure("a"))
        assertTrue(after.isUnsure("b"))
        assertTrue("the app died before its row was handed over", after.isUnsure("c"))
        assertFalse("an unsure one isn't saved as known", after.save().getJSONObject("marks").has("b"))
    }

    /** Security review, 2.0.1: one notification can hold messages that no row ever said. */
    @Test fun severalMessagesAtOnceAreNotWhole() {
        val f = Followed()
        assertTrue(f.whole("a", listOf(10L)))
        f.learn("a", listOf(10L))
        assertTrue("one more", f.whole("a", listOf(10L, 20L)))
        assertFalse("two more", f.whole("a", listOf(10L, 20L, 30L)))
        assertFalse("one that came late, under the newest", f.whole("a", listOf(5L, 10L)))
        assertFalse("a chat it never saw", f.whole("b", listOf(10L, 20L)))
        assertTrue("another in the same moment", f.whole("a", listOf(10L, 10L)))
        assertFalse("two more in one moment", f.whole("a", listOf(10L, 20L, 20L)))
        f.removed("a", settled = true)
        assertTrue("the app puts the one he dealt with up again with a new one", f.whole("a", listOf(10L, 20L)))
        assertTrue(Followed().apply { load(f.save()) }.whole("a", listOf(10L, 20L)))
        assertFalse("gone in a restart and back", Followed().apply { load(f.save()); look(emptyMap()) }.whole("a", listOf(10L, 20L)))
        f.removed("a", settled = false)
        assertFalse("it went without him, so the old one is still his to see", f.whole("a", listOf(10L, 20L)))
    }

    @Test fun eachRowNamesTheOneBeforeIt() {
        val f = Followed()
        assertFalse(f.started("a"))
        assertEquals("", f.hand("a", "m1"))
        assertEquals("m1", f.hand("a", "m2"))
        assertEquals("m2", Followed().apply { load(f.save()) }.hand("a", "m3"))
        assertTrue("the same one after a restart needs no second row", Followed().apply { load(f.save()) }.has("a", "m2"))
        f.removed("a", settled = true)
        assertFalse(f.has("a", "m2"))
        assertEquals("", f.hand("a", "m4"))
    }

    // --- the count of every app ---------------------------------------------------------------------------------------

    @Test fun privateAppsAreCountedTogether() {
        for (pkg in listOf("com.chase.sig.android", "com.inventedhealth.app", "com.cvs.launchers.cvs", "com.azure.authenticator",
                "com.dashlane", "com.konylabs.capitalone", "com.inventbank", "com.invented.moneyapp", "not a name")) assertEquals(pkg, CountRules.OTHER, CountRules.bucket(pkg))
        assertEquals("com.invented.music", CountRules.bucket("com.invented.music"))
        assertEquals("Invented Music", CountRules.label("com.invented.music"))
        assertEquals("WhatsApp", CountRules.label(FeedRules.WHATSAPP))
    }

    @Test fun countsAddUp() {
        val c = DayCounts()
        c.posted("2027-01-02", "com.invented.music", "k1")
        c.posted("2027-01-02", "com.invented.music", "k1")        // the same one changed
        c.posted("2027-01-02", "com.invented.music", "k2")
        c.removed("2027-01-02", "com.invented.music", "k1", his = true)
        c.removed("2027-01-02", "com.invented.music", "k2", his = false)
        assertFalse(c.removed("2027-01-02", "com.invented.music", "never seen", his = true))
        c.posted("2027-01-02", FeedRules.WHATSAPP, "k3")
        assertFalse("Nudges cleared it, which is neither", c.removed("2027-01-02", FeedRules.WHATSAPP, "k3", his = null))
        repeat(3) { c.arrived("2027-01-02", FeedRules.WHATSAPP) }
        c.read("2027-01-02", FeedRules.WHATSAPP, sent = true)
        c.read("2027-01-02", FeedRules.WHATSAPP, sent = false)
        val apps = c.body("2027-01-02").getJSONObject("apps")
        val music = apps.getJSONObject("com.invented.music")
        assertEquals(listOf(2, 1, 1), listOf(music.getInt("n"), music.getInt("him"), music.getInt("self")))
        val wa = apps.getJSONObject(FeedRules.WHATSAPP)
        assertEquals("one came and was never accounted for", 1, wa.getInt("all") - wa.getInt("same") - wa.getInt("sent"))
        assertEquals(listOf("com.invented.music" to 2, FeedRules.WHATSAPP to 1), c.today("2027-01-02"))
        assertFalse("no key is saved", c.save().toString().contains("k1"))
    }

    @Test fun aCountThatCameDuringASendGoesNextTime() {
        val c = DayCounts()
        c.posted("2027-01-02", "com.invented.music", "k1")
        val body = c.body("2027-01-02")
        c.posted("2027-01-02", "com.invented.music", "k2")
        c.sent("2027-01-02", body)
        assertEquals(listOf("2027-01-02"), c.changedDays())
        c.sent("2027-01-02", c.body("2027-01-02"))
        assertEquals(emptyList<String>(), c.changedDays())
    }

    @Test fun onlyTheAppsHeCanSwitchOnKeepTheirNames() {
        val c = DayCounts()
        c.posted("2027-01-02", "com.invented.music", "k1")
        c.posted("2027-01-02", "com.inventedbank.app", "k2")
        c.posted("2027-01-02", FeedRules.WHATSAPP, "k3")
        val names = setOf(FeedRules.WHATSAPP)
        val body = c.body("2027-01-02", names)
        assertEquals("""{"com.whatsapp":{"n":1},"other":{"n":2}}""", body.getJSONObject("apps").let { a ->
            "{" + a.keys().asSequence().sorted().joinToString(",") { "\"$it\":{\"n\":${a.getJSONObject(it).getInt("n")}}" } + "}" })
        c.sent("2027-01-02", body, names)
        assertEquals(emptyList<String>(), c.changedDays())
    }

    @Test fun countsSurviveARestartAndKeepThreeDays() {
        val c = DayCounts()
        for (d in 1..5) c.posted("2027-01-0$d", "com.invented.music", "k$d")
        val again = DayCounts().apply { load(c.save()) }
        assertEquals(c.save().toString(), again.save().toString())
        assertTrue(again.save().length() <= CountRules.DAYS + 1)
        assertEquals(1, again.today("2027-01-05").single().second)
    }
}
