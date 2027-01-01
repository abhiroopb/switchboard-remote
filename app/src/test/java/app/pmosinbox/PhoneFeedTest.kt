package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Switchboard 1.7, the phone feed. Every sender, title and text here is invented. */
class PhoneFeedTest {
    private val home = FeedRules.GOOGLE_HOME
    private val dec12 = LocalDate.of(2026, 12, 12)
    private val dec27 = LocalDate.of(2026, 12, 27)

    // --- the allow list --------------------------------------------------------------------------------------------

    @Test fun nothingIsReadByDefault() {
        assertFalse(FeedRules.allowed(home, emptySet(), dec12, false))
    }

    @Test fun onlySwitchedOnOfferedAppsAreRead() {
        val on = setOf(home, "com.example.chat")
        assertTrue(FeedRules.allowed(home, on, dec12, false))
        assertFalse(FeedRules.allowed("com.example.chat", on, dec12, false))   // on the list, never offered
        assertFalse(FeedRules.allowed(FeedRules.NEST, on, dec12, false))       // offered, not switched on
        assertFalse(FeedRules.allowed(null, on, dec12, false))
    }

    @Test fun whatsAppOpensNowAndMessagesFromDec20() {
        // 1.7.1: WhatsApp no longer waits (Abhi, Sun Dec 13 2026 SGT, "2. Build it now"). 1.9.1: Messages is offered
        // from Dec 20 (rt-56f1e0e8b09b), still read only once he switches it on.
        val on = setOf(FeedRules.WHATSAPP, FeedRules.MESSAGES)
        assertTrue(FeedRules.canEnable(FeedRules.WHATSAPP, dec12))
        assertTrue(FeedRules.allowed(FeedRules.WHATSAPP, on, dec12, false))
        assertFalse(FeedRules.allowed(FeedRules.MESSAGES, on, dec12, false))
        assertFalse(FeedRules.allowed(FeedRules.MESSAGES, on, LocalDate.of(2026, 12, 19), false))
        assertTrue(FeedRules.allowed(FeedRules.MESSAGES, on, LocalDate.of(2026, 12, 20), false))
        assertFalse(FeedRules.allowed(FeedRules.MESSAGES, setOf(FeedRules.WHATSAPP), dec27, false))   // not switched on
        assertFalse(FeedRules.canEnable(FeedRules.MESSAGES, dec12))
        assertTrue(FeedRules.canEnable(FeedRules.MESSAGES, dec27))
        assertTrue(FeedRules.canEnable(home, dec12))
    }

    @Test fun whatsAppStillStartsOffUntilSwitchedOn() {
        assertFalse(FeedRules.allowed(FeedRules.WHATSAPP, emptySet(), dec12, false))
        assertFalse(FeedRules.allowed(FeedRules.WHATSAPP, setOf(home), dec12, false))
    }

    @Test fun shellIsATestBuildOnlyEntry() {
        val on = setOf(FeedRules.SHELL)
        assertFalse(FeedRules.allowed(FeedRules.SHELL, on, dec12, testBuild = false))
        assertTrue(FeedRules.allowed(FeedRules.SHELL, on, dec12, testBuild = true))
        assertFalse(FeedRules.canEnable(FeedRules.SHELL, dec12))
    }

    @Test fun bankAppsAreNeverOfferedOrRead() {
        for (pkg in listOf("com.chase.sig.android", "com.wf.wellsfargomobile", "com.infonow.bofa", "com.paypal.android.p2pmobile",
                "com.venmo", "com.squareup.cash", "com.schwab.mobile", "com.example.bank", "com.citi.citimobile")) {
            assertTrue(pkg, FeedRules.bankPackage(pkg))
            assertFalse(pkg, FeedRules.allowed(pkg, setOf(pkg), dec27, true))
        }
        assertTrue(FeedRules.OFFERED.none { FeedRules.bankPackage(it.pkg) })
        assertEquals(listOf(home, FeedRules.NEST, FeedRules.WHATSAPP, FeedRules.MESSAGES, FeedRules.DISCORD, FeedRules.TELEGRAM,
            FeedRules.SIGNAL, FeedRules.INSTAGRAM, FeedRules.MESSENGER, FeedRules.LINKEDIN), FeedRules.OFFERED.map { it.pkg })
        assertTrue(FeedRules.OFFERED.none { CountRules.privatePackage(it.pkg) })
    }

    // --- drops on the phone ----------------------------------------------------------------------------------------

    @Test fun codesAreDropped() {
        assertEquals("code", FeedRules.dropReason(FeedRules.MESSAGES, "Invented Shop", "Your verification code is 482913"))
        assertEquals("code", FeedRules.dropReason(FeedRules.MESSAGES, "Invented Shop", "482913 is your OTP. Do not share it."))
        assertEquals("code", FeedRules.dropReason(FeedRules.WHATSAPP, "Invented App", "Use passcode 4821 to sign in"))
        assertEquals("code", FeedRules.dropReason(FeedRules.MESSAGES, "Invented App", "Your sign-in code: 482 913"))
        assertEquals("code", FeedRules.dropReason(FeedRules.MESSAGES, "Your code", "8812"))
        // Android 15 hides a code from readers: the placeholder carries nothing but "a code came", so it goes too.
        assertEquals("code", FeedRules.dropReason(FeedRules.SHELL, "Shell", "Sensitive notification content hidden"))
        // Numbers without a code word, and code words without a number, are kept.
        assertNull(FeedRules.dropReason(home, "Front door", "Person seen at 10:42"))
        assertNull(FeedRules.dropReason(FeedRules.MESSAGES, "Invented Friend", "Dinner at 7, table for 4 at 2310 Main"))
        assertNull(FeedRules.dropReason(FeedRules.MESSAGES, "Invented Friend", "I'll send you the code later"))
    }

    @Test fun shortCodeSendersAreDropped() {
        assertEquals("short code", FeedRules.dropReason(FeedRules.MESSAGES, "72975", "Thanks for your order"))
        assertEquals("short code", FeedRules.dropReason(FeedRules.MESSAGES, "227-898", "Reply STOP to end"))
        assertEquals("short code", FeedRules.dropReason(FeedRules.MESSAGES, "333", "Carrier notice"))
        assertFalse(FeedRules.shortCodeSender("+1 555 010 0199"))   // a full phone number is a person
        assertFalse(FeedRules.shortCodeSender("Invented Friend"))
        assertFalse(FeedRules.shortCodeSender("12"))
        assertFalse(FeedRules.shortCodeSender(""))
    }

    @Test fun bankSendersAndMoneyTextAreDropped() {
        assertEquals("bank", FeedRules.dropReason(FeedRules.MESSAGES, "Invented Bank", "Hello"))
        assertEquals("bank", FeedRules.dropReason(FeedRules.MESSAGES, "Chase", "A purchase was made"))
        assertEquals("bank", FeedRules.dropReason(FeedRules.WHATSAPP, "Invented Store", "Your card ending in 4242 was charged"))
        assertEquals("bank", FeedRules.dropReason(FeedRules.MESSAGES, "Alerts", "Acct x1234: available balance is low"))
        assertEquals("bank", FeedRules.dropReason("com.example.bank", "Anything", "Anything"))
        assertNull(FeedRules.dropReason(home, "Driveway", "Vehicle seen"))
    }

    @Test fun healthTextIsWithheld() {
        for (text in listOf("Your lab results are ready", "Your prescription is ready for pickup", "Refill due for your medication",
                "Appointment with Dr. Invented on Monday", "Your HIV test came back positive")) {
            assertEquals(text, "health", FeedRules.dropReason(FeedRules.MESSAGES, "Invented Sender", text))
        }
        assertEquals("private", FeedRules.dropReason("com.inventedhealth.app", "Anything", "Anything"))
        assertNull(FeedRules.dropReason(FeedRules.WHATSAPP, "Invented Friend", "The results of the match are in"))
        assertNull(FeedRules.dropReason(FeedRules.WHATSAPP, "Invented Friend", "Dinner at the new place?"))
    }

    // --- fields ----------------------------------------------------------------------------------------------------

    @Test fun fieldsAreCappedPlainText() {
        assertEquals(500, FeedRules.clean("x".repeat(900), FeedRules.TEXT_MAX).length)
        assertEquals("a b", FeedRules.clean("a\u0007b", 10))
        assertEquals("", FeedRules.clean(null, 10))
        assertEquals("<b>x</b>", FeedRules.clean("<b>x</b>", 10))   // kept as typed: the laptop never renders it
    }

    @Test fun keyIsHashedWithThisInstallsSalt() {
        val key = "0|com.whatsapp|7|15550100199@s.whatsapp.net|10123"   // invented
        val a = ByteArray(32) { 1 }
        val b = ByteArray(32) { 2 }
        val h = FeedRules.keyHash(key, a)
        assertTrue(h.matches(Regex("^[0-9a-f]{16}$")))
        assertEquals(h, FeedRules.keyHash(key, a))
        assertNotEquals(h, FeedRules.keyHash(key, b))   // another install's hash says nothing about this one
        assertFalse(h.contains("1555"))
    }

    // Security review, 1.7.0: each of these was kept before.
    @Test fun moreCodeAndBankShapesAreDropped() {
        val m = FeedRules.MESSAGES
        assertEquals("code", FeedRules.dropReason(m, "+1 555 010 0199", "Use 482913 to sign in to Invented"))
        assertEquals("code", FeedRules.dropReason(m, "Invented", "Your temporary password is 48291374"))
        assertEquals("code", FeedRules.dropReason(m, "Invented", "Tap https://example.com/login?t=Zq81mWnB4kPx2LsT9vYe to sign in"))
        assertEquals("code", FeedRules.dropReason(m, "Invented", "Your login code is QX7-TPL"))
        assertEquals("bank", FeedRules.dropReason(m, "+1 555 010 0100", "$1,240.55 withdrawn from checking"))
        assertEquals("bank", FeedRules.dropReason(m, "Invented", "Your payment posted to acct 00012345678"))
        assertEquals("bank", FeedRules.dropReason(m, "INVENTBANK", "Your statement is ready"))
        assertEquals("bank", FeedRules.dropReason(FeedRules.WHATSAPP, "Invented Friend", "My account number is 000123456789"))
        // Still kept: ordinary messages and camera alerts.
        assertNull(FeedRules.dropReason(m, "Sofia", "See you at 7"))
        assertNull(FeedRules.dropReason(FeedRules.GOOGLE_HOME, "Chime", "Someone rang the doorbell"))
        assertNull(FeedRules.dropReason(m, "Invented Friend", "Lunch was $12, I'll pay next time"))
        assertNull(FeedRules.dropReason(m, "Invented Friend", "Try this https://example.com/how-to-make-sourdough-bread"))
        assertNull(FeedRules.dropReason(m, "Invented Friend", "Here: https://maps.example.com/AbCdEfGh12"))
    }

    @Test fun queuedItemsLeaveWithTheirAppOrAge() {
        val now = 1_800_000_000_000L
        val apps = setOf(FeedRules.GOOGLE_HOME)
        assertTrue(FeedRules.stillWanted(FeedRules.GOOGLE_HOME, now - 1000, apps, now, false))
        assertFalse(FeedRules.stillWanted(FeedRules.WHATSAPP, now - 1000, apps, now, false))   // switched off
        assertFalse(FeedRules.stillWanted(FeedRules.GOOGLE_HOME, now - FeedRules.KEEP_MS - 1, apps, now, false))
    }

    @Test fun removalReasons() {
        // Android's REASON_CLICK 1, REASON_CANCEL 2, REASON_CANCEL_ALL 3, REASON_APP_CANCEL 8, REASON_GROUP_SUMMARY_CANCELED 12
        assertEquals("opened", FeedRules.removal(1, 1, 2, 3, 12))
        assertEquals("swiped", FeedRules.removal(2, 1, 2, 3, 12))
        assertEquals("cleared", FeedRules.removal(3, 1, 2, 3, 12))
        assertEquals("cleared", FeedRules.removal(12, 1, 2, 3, 12))   // a swiped group: each child says this
        assertEquals("other", FeedRules.removal(8, 1, 2, 3, 12))
    }

    @Test fun repeatsAreSkippedAndChangesAreUpdates() {
        val seen = FeedRules.Seen(cap = 3)
        assertEquals(FeedRules.Seen.Verdict.NEW, seen.posted("a", 1))
        assertEquals(FeedRules.Seen.Verdict.SAME, seen.posted("a", 1))
        assertEquals(FeedRules.Seen.Verdict.UPDATE, seen.posted("a", 2))
        seen.dropped("b")
        assertTrue(seen.wasDropped("b"))
        assertFalse(seen.wasDropped("a"))
        seen.posted("c", 1); seen.posted("d", 1); seen.posted("e", 1)
        assertEquals(FeedRules.Seen.Verdict.NEW, seen.posted("a", 2))   // the oldest went first
    }

    // --- the queue and when it sends -------------------------------------------------------------------------------

    @Test fun queueKeepsTheNewest200() {
        val q = (1..230).toList()
        assertEquals(200, FeedRules.trimmed(q).size)
        assertEquals(31, FeedRules.trimmed(q).first())
        assertEquals(listOf(1, 2), FeedRules.trimmed(listOf(1, 2)))
    }

    @Test fun batchesStayUnderTheLaptopLimit() {
        assertEquals(20, FeedRules.batchCount(List(50) { 300 }))
        assertEquals(10, FeedRules.batchCount(List(50) { 1100 }))          // 12 KB at most
        assertEquals(1, FeedRules.batchCount(listOf(20_000, 10)))          // one large item still moves
        assertEquals(0, FeedRules.batchCount(emptyList()))
        assertTrue(FeedRules.BATCH_BYTES < 16_384)
    }

    @Test fun sendsOnlyOnExistingMoments() {

        val gap = FeedRules.WATCH_GAP_MS
        assertFalse(FeedRules.shouldSend(0, FeedRules.Moment.OPEN, 10 * gap, 0, false))
        assertTrue(FeedRules.shouldSend(1, FeedRules.Moment.OPEN, 10 * gap, 10 * gap, true))
        assertFalse(FeedRules.shouldSend(19, FeedRules.Moment.FULL, 10 * gap, 10 * gap, false))
        assertTrue(FeedRules.shouldSend(20, FeedRules.Moment.FULL, 10 * gap, 10 * gap, false))
        // After a failed send a full queue waits for the gap: never a post per alert while the laptop is away.
        assertFalse(FeedRules.shouldSend(25, FeedRules.Moment.FULL, 10 * gap, 10 * gap - 1000, true))
        assertTrue(FeedRules.shouldSend(25, FeedRules.Moment.FULL, 10 * gap, 9 * gap, true))
        assertFalse(FeedRules.shouldSend(3, FeedRules.Moment.WATCH, 10 * gap, 10 * gap - 1000, false))
        assertTrue(FeedRules.shouldSend(3, FeedRules.Moment.WATCH, 10 * gap, 9 * gap, false))
    }

    @Test fun itAsksWhatIsSettledOnlyWhileClearingIsOn() {
        val gap = FeedRules.WATCH_GAP_MS
        for (m in FeedRules.Moment.values()) {
            assertFalse(FeedRules.shouldAsk(m, clearing = false, up = 3, now = 10 * gap, lastTry = 0))
            assertFalse(FeedRules.shouldAsk(m, clearing = true, up = 0, now = 10 * gap, lastTry = 0))
        }
        val minute = FeedRules.ANSWER_GAP_MS
        assertFalse(FeedRules.shouldAsk(FeedRules.Moment.ANSWER, true, 1, 10 * gap, 10 * gap - minute + 1))
        assertTrue(FeedRules.shouldAsk(FeedRules.Moment.ANSWER, true, 1, 10 * gap, 10 * gap - minute))
        assertFalse(FeedRules.shouldAsk(FeedRules.Moment.WATCH, true, 1, 10 * gap, 10 * gap - 1))
        assertTrue(FeedRules.shouldAsk(FeedRules.Moment.WATCH, true, 1, 10 * gap, 9 * gap))
        assertFalse(FeedRules.shouldAsk(FeedRules.Moment.FULL, true, 1, 10 * gap, 0))
        assertFalse(FeedRules.shouldSend(1, FeedRules.Moment.ANSWER, 10 * gap, 10 * gap - minute + 1, false))
        assertTrue(FeedRules.shouldSend(1, FeedRules.Moment.ANSWER, 10 * gap, 10 * gap - minute, false))
        assertFalse(FeedRules.shouldSend(1, FeedRules.Moment.ANSWER, 10 * gap, 0, true))
    }

    @Test fun healthOnlyPostsAtMostOncePerOpenAndHalfHour() {

        assertTrue(FeedRules.shouldSendHealth(FeedRules.Moment.OPEN, 1_000, 0))
        assertFalse(FeedRules.shouldSendHealth(FeedRules.Moment.OPEN, 1_000 + FeedRules.HEALTH_GAP_MS - 1, 1_000))
        assertFalse(FeedRules.shouldSendHealth(FeedRules.Moment.WATCH, 10 * FeedRules.HEALTH_GAP_MS, 0))
    }
}

/**
 * The reader never replies, snoozes or taps, and it clears in one place only (2.0.1): one notification, by its key, after
 * ClearRules allows it. None of the calls below may appear in the phone feed code, comments included.
 */
class PhoneFeedSourceTest {
    private val forbidden = listOf("cancelNotifications", "cancelAllNotifications", "cancelAll", "snoozeNotification",
        "Notification.Action", "RemoteInput", "contentIntent", "deleteIntent", "PendingIntent", "actionIntent",
        "getActiveNotifications", "getSnoozedNotifications", "EXTRA_PICTURE", "EXTRA_LARGE_ICON",
        "getNotificationChannels", "migrateNotificationFilter")

    private fun feedFiles(): List<File> {
        val dir = listOf(File("src/main/java/app/pmosinbox"), File("app/src/main/java/app/pmosinbox")).first { it.isDirectory }
        return dir.listFiles { f -> f.name.startsWith("PhoneFeed") && f.name.endsWith(".kt") }!!.sortedBy { it.name }
    }

    @Test fun feedCodeExists() {
        val names = feedFiles().map { it.name }
        assertTrue(names.toString(), names.containsAll(listOf("PhoneFeed.kt", "PhoneFeedListener.kt", "PhoneFeedRules.kt",
            "PhoneFeedActivity.kt")))
    }

    @Test fun noForbiddenCallsInTheFeedCode() {
        for (f in feedFiles()) {
            val text = f.readText()
            for (word in forbidden) assertFalse("${f.name} contains $word", text.contains(word))
        }
    }

    /** Security review, 1.7.0: the rest of the app could reach the bound reader. No file anywhere acts on what is on
     *  screen, and the reader itself stays private to its own file. */
    @Test fun noFileInTheAppActsOnNotifications() {
        val dir = feedFiles().first().parentFile!!
        val anywhere = listOf("cancelNotifications", "cancelAllNotifications", "snoozeNotification", "getActiveNotifications",
            "getSnoozedNotifications", "PhoneFeedListener.live")
        for (f in dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }) {
            val text = f.readText()
            for (word in anywhere) assertFalse("${f.name} contains $word", text.contains(word))
        }
        val listener = feedFiles().first { it.name == "PhoneFeedListener.kt" }.readText()
        assertTrue(listener.contains("@Volatile private var live"))
    }

    /** 2.0.1: one clear call in the whole app, by key, after every check, and one place that lists what is up. */
    @Test fun oneClearCallBehindEveryCheck() {
        val dir = feedFiles().first().parentFile!!
        val all = dir.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.associate { it.name to it.readText() }
        // The inbox watch lists Switchboard's own alerts, through the notification manager, which shows an app no others.
        for ((word, where) in listOf("cancelNotification" to all, "activeNotifications" to all.filterKeys { it.startsWith("PhoneFeed") })) {
            val at = where.filterValues { it.contains(word) }
            assertEquals(word, setOf("PhoneFeedListener.kt"), at.keys)
            assertEquals(word, 1, Regex(word).findAll(at.values.single()).count())
        }
        val listener = all.getValue("PhoneFeedListener.kt")
        val clear = listener.substringAfter("private fun clearOne(").substringBefore("\n    }")
        val call = clear.indexOf("cancelNotification(sbn.key)")
        assertTrue(call > 0)
        for (check in listOf("prefs.feedPaused", "prefs.feedClearStopped", "ask.pkg", "ask.key", "listed(sbn)", "ClearRules.hold(",
                "ask.mark", "isUnsure(")) {
            assertTrue(check, clear.indexOf(check) in 0 until call)
        }
        // Buttons are counted and a full screen alert is noticed. Neither is ever opened or pressed.
        assertEquals(1, Regex("\\bactions\\b").findAll(listener).count())
        assertTrue(listener.contains("n.actions?.size"))
        assertEquals(1, Regex("fullScreenIntent").findAll(listener).count())
        assertTrue(listener.contains("n.fullScreenIntent != null"))
    }

    /** An app that is only counted gives its name, its user and its flags, and nothing it says. */
    @Test fun countingReadsNoWords() {
        val listener = feedFiles().first { it.name == "PhoneFeedListener.kt" }.readText()
        val counted = listener.substringAfter("private fun counted(").substringBefore("\n    }")
        val feed = feedFiles().first { it.name == "PhoneFeed.kt" }.readText()
        val count = feed.substringAfter("fun count(ctx: Context, sbn").substringBefore("\n    }")
        for (text in listOf(counted, count)) for (word in listOf("extras", "EXTRA_", "channelId", "title", "text", "tickerText")) {
            assertFalse(word, text.contains(word))
        }
    }

    /** 1.7.1: the listener reads these notification extras and no others (the group flag is the only new one). */
    @Test fun aBarePhoneNumberTitleNeverLeavesThePhone() {
        assertEquals(FeedRules.UNKNOWN_NUMBER, FeedRules.safeTitle("+1 555 010 0199"))          // invented
        assertEquals(FeedRules.UNKNOWN_NUMBER, FeedRules.safeTitle("+65 9000 0000 (2 messages)"))  // invented
        assertEquals(FeedRules.UNKNOWN_NUMBER, FeedRules.safeTitle("(555) 010-0199"))
        assertEquals("Invented Friend", FeedRules.safeTitle("Invented Friend"))
        assertEquals("Flat 12B", FeedRules.safeTitle("Flat 12B"))
        assertEquals("2024", FeedRules.safeTitle("2024"))
    }

    @Test fun aChannelNeverCarriesAChatId() {
        assertEquals("individual_chat_defaults_3", FeedRules.safeChannel("individual_chat_defaults_3"))
        assertEquals("", FeedRules.safeChannel("custom_15550100199@s.whatsapp.net"))          // invented
        assertEquals("chat", FeedRules.safeChannel("chat : 15550100199@s.whatsapp.net"))
        assertEquals("msg_", FeedRules.safeChannel("msg_15550100199"))
    }

    @Test fun theListenerReadsOnlyTheseExtras() {
        val listener = feedFiles().first { it.name == "PhoneFeedListener.kt" }.readText()
        val read = Regex("Notification\\.(EXTRA_[A-Z_]+)").findAll(listener).map { it.groupValues[1] }.toSet()
        // 2.0.1 added the last four: what kind of notification it is, never what it says.
        assertEquals(setOf("EXTRA_TITLE", "EXTRA_BIG_TEXT", "EXTRA_TEXT", "EXTRA_IS_GROUP_CONVERSATION", "EXTRA_TEMPLATE",
            "EXTRA_MEDIA_SESSION", "EXTRA_SHOW_CHRONOMETER", "EXTRA_TEXT_LINES"), read)
        assertTrue("an app's own summary cancel is not his", listener.contains("reason != REASON_GROUP_SUMMARY_CANCELED"))
        // The lines are counted, never read, and the message list gives its times and nothing else.
        assertTrue(listener.contains("getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.size"))
        val messages = feedFiles().first { it.name == "PhoneFeedMessages.kt" }.readText()
        assertEquals(listOf("EXTRA_MESSAGES"), Regex("EXTRA_[A-Z_]+").findAll(messages).map { it.value }.toList())
        assertEquals(listOf("getLong(\"time\")"), Regex("get\\w+\\(\"\\w+\"\\)").findAll(messages).map { it.value }.toList())
        // No extra by its raw name, no walk over every key, no parcel (the message history carries other senders).
        assertTrue(listener.contains(".put(\"group\""))   // the payload carries the flag when Android sets it
        assertFalse(listener.contains("NotificationCompat"))
        for (word in listOf("\"android.", "keySet", "getParcelable", "extras.get(", "extras?.get(", "EXTRA_MESSAGES",
                "EXTRA_PEOPLE")) {
            assertFalse("listener contains $word", listener.contains(word))
        }
    }

    @Test fun theListenerChecksThePackageFirst() {
        val src = File(feedFiles().first { it.name == "PhoneFeedListener.kt" }.path).readText()
        val posted = src.substringAfter("override fun onNotificationPosted(")
        val firstRead = posted.indexOf("listed(sbn)")
        for (field in listOf(".notification", ".key", ".postTime", "extras", "channelId")) {
            val at = posted.indexOf(field)
            assertTrue("$field is read before the allow list", at < 0 || at > firstRead)
        }
        val listed = src.substringAfter("private fun listed(").substringBefore("\n    }")
        assertTrue(listed.indexOf("packageName") < listed.indexOf("FeedRules.allowed"))
        assertTrue(listed.indexOf("FeedRules.allowed") < listed.indexOf("sbn.user"))
        val removed = src.substringAfter("override fun onNotificationRemoved(")
        assertTrue(removed.indexOf("listed(sbn)") < removed.indexOf(".key"))
    }
}
