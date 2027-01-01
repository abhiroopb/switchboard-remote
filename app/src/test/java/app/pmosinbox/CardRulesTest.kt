package app.pmosinbox

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Build 40: what the laptop's new card fields do on the phone, and what the phone keeps (Abhi, Wed Dec 30 2026). */
class CardRulesTest {

    private fun card(vararg more: Pair<String, Any>) = JSONObject().put("key", "t:1").put("version", "v1").put("tier", "todo").put("state", "open")
        .put("title", "Water the tomatoes before Friday").also { j -> more.forEach { (k, v) -> j.put(k, v) } }
    private fun main(by: String, id: String, label: String = "Go") = JSONObject().put("by", by).put("id", id).put("label", label)
    private fun options() = org.json.JSONArray().put(JSONObject().put("letter", "a").put("label", "Yes")).put(JSONObject().put("letter", "b").put("label", "No"))

    @Test fun theOpenCardHasTheSameTitleAsItsRow() {
        val i = TodayItem(card("short" to "Water the tomatoes", "brief" to JSONObject().put("title", "A long one").put("summary", "s")))
        assertEquals("Water the tomatoes", i.title)
        assertEquals(i.title, i.short)
        assertEquals("Water the tomatoes before Friday", TodayItem(card()).title)
    }

    @Test fun theMainButtonIsOnlyEverSomethingTheCardCarries() {
        assertEquals("Yes, do it", TodayItem(card("options" to options(), "main" to main("option", "a", "Yes, do it"))).main?.label)
        assertNull("no such option", TodayItem(card("options" to options(), "main" to main("option", "c"))).main)
        assertNull("no such action", TodayItem(card("main" to main("action", "snooze"))).main)
        assertNull("an unknown way", TodayItem(card("options" to options(), "main" to main("send", "a"))).main)
        assertNull("no words", TodayItem(card("options" to options(), "main" to main("option", "a", " "))).main)
        assertNull("a link the card doesn't show", TodayItem(card("main" to main("link", "https://example.com/x"))).main)
        assertNull("Got it is for what is only to read", TodayItem(card("main" to main("clear", "clear", "Got it"))).main)
        assertNotNull(TodayItem(card("tier" to "read", "main" to main("clear", "clear", "Got it"))).main)
    }

    @Test fun anAlertThatAsksWhetherItWasHimNeverHasAFilledButton() {
        val was = org.json.JSONArray().put(JSONObject().put("id", "was-me").put("label", "That was me")).put(JSONObject().put("id", "not-me").put("label", "Not me"))
            .put(JSONObject().put("id", TodayLogic.ELSE).put("label", "Something else"))
        val i = TodayItem(card("buttons" to was, "main" to main("button", "was-me", "That was me")))
        assertTrue(i.asksWho)
        assertNull(i.main)
    }

    @Test fun leftDropsRightSavesForLaterAndNeitherAnswers() {
        assertEquals(CardRules.Swipe.DROP, CardRules.left(known = true, canDrop = true, read = false))
        assertEquals(CardRules.Swipe.DROP, CardRules.left(known = true, canDrop = true, read = true))
        assertEquals(CardRules.Swipe.LATER, CardRules.right(known = true, canLater = true, read = false))
        assertEquals("an alert, a code: neither", CardRules.Swipe.NONE, CardRules.left(known = true, canDrop = false, read = false))
        assertEquals(CardRules.Swipe.NONE, CardRules.right(known = true, canLater = false, read = false))
        assertEquals("an older laptop keeps Got it on what is only to read", CardRules.Swipe.GOT_IT, CardRules.left(known = false, canDrop = false, read = true))
        assertEquals(CardRules.Swipe.GOT_IT, CardRules.right(known = false, canLater = true, read = true))
        assertEquals("nothing here can approve or send", setOf("NONE", "DROP", "LATER", "GOT_IT"), CardRules.Swipe.entries.map { it.name }.toSet())
    }

    @Test fun anAlertsLater3hIsThreeHoursAndNotADay() {
        val tab = File("src/main/java/app/pmosinbox/TodayTab.kt").readText()
        assertTrue(File("src/main/java/app/pmosinbox/InboxWatchService.kt").readText().contains("\"Later 3h\""))
        assertTrue(tab.contains("n.action == \"later\" -> threeHours(item)"))
        assertTrue(tab.substringAfter("private fun threeHours(").substringBefore("\n    }\n").contains("swipePost(item, \"later\")"))
    }

    @Test fun aCardThatAllowsNothingOnANewLaptopIsNotAnOldLaptopsCard() {
        val quiet = card("tier" to "read")
        assertFalse(TodayItem(quiet).knows)
        assertTrue(TodayItem.says(card("can_drop" to true)))
        assertTrue(TodayItem(quiet.put(TodayItem.KNOWS, true)).knows)
        assertEquals(CardRules.Swipe.NONE, CardRules.left(TodayItem(quiet).knows, TodayItem(quiet).canDrop, read = true))
    }

    @Test fun aSwipeShowsTheDayItSaves() {
        assertEquals("Fri Jan 1", CardRules.laterDay(JSONObject().put("label", "Fri Jan 1").put("date", "2027-01-01").put("heading", "Tomorrow"))?.label)
        assertNull(CardRules.laterDay(JSONObject().put("label", "Soon").put("date", "soon")))
        assertNull(CardRules.laterDay(null))
    }

    @Test fun dropFinishesACardAndMayWaitForTheLaptop() {
        assertTrue(TodayLogic.closes(TodayApi.DROP, "", ""))
        assertTrue(TodayApi.DROP in OutboxLogic.PATHS)
    }

    @Test fun errorsAreTheLaptopsAndThePhonesOwn() {
        val j = JSONObject().put("errors", org.json.JSONArray().put(JSONObject().put("key", "e1").put("title", "The report didn't send").put("retry", true))
            .put(JSONObject().put("title", "no key")))
        assertEquals(listOf("The report didn't send"), CardRules.faults(j).map { it.title })
        assertTrue(CardRules.faults(JSONObject()).isEmpty())
        fun held(state: String, at: Long) = OutboxLogic.Item("abcdefgh1", "today", "/api/today/action", JSONObject().put("text", "Ask Sam"), "Water the tomatoes", "text", at, state)
        val now = 10_000_000L
        assertTrue("one just sent never flashes an error", CardRules.held(listOf(held(OutboxLogic.QUEUED, now - 5_000)), now) { "" }.isEmpty())
        val one = CardRules.held(listOf(held(OutboxLogic.QUEUED, now - CardRules.HELD_MS)), now) { "9:00 AM" }.single()
        assertEquals("Water the tomatoes", one.title)
        assertTrue(one.what.startsWith("Ask Sam"))
        assertTrue(one.retry && one.drop)
        assertEquals("one that wasn't sent shows at once", 1, CardRules.held(listOf(held(OutboxLogic.NOT_SENT, now)), now) { "" }.size)
        assertTrue(CardRules.held(listOf(held(OutboxLogic.SENT, 0)), now) { "" }.isEmpty())
        assertEquals("1 thing didn't go through", CardRules.errorsLine(1))
        assertEquals("3 things didn't go through", CardRules.errorsLine(3))
    }

    @Test fun aSwipeOnAnOpenCardGoesToTheNextOrTheOneBefore() {
        assertEquals("left, past a third", 1, CardRules.lands(-400f, 1000f, 0f, 500f))
        assertEquals("right", -1, CardRules.lands(400f, 1000f, 0f, 500f))
        assertEquals("a short flick left", 1, CardRules.lands(-60f, 1000f, -900f, 500f))
        assertEquals("not far, not fast", 0, CardRules.lands(-100f, 1000f, 0f, 500f))
        assertEquals("pushed back before he let go", 0, CardRules.lands(-400f, 1000f, 900f, 500f))
        assertTrue(CardRules.takesSide(-40f, 10f, 20f))
        assertFalse("mostly down is a scroll", CardRules.takesSide(-40f, 60f, 20f))
        val w = TodayLogic.Walk(listOf("a", "b", "c"))
        assertNull(w.beside(-1))
        assertTrue(w.go(1))
        assertEquals("b", w.at)
        assertEquals("2 of 3", w.place)
        assertEquals("nothing was finished by going there", 3, w.left)
        assertTrue(w.go(1))
        assertFalse("the last one", w.go(1))
        assertEquals("c", w.at)
    }

    @Test fun whatHappensNextStaysOnTheCardUntilTheLaptopSaysMore() {
        TapNow.clear()
        val before = card()
        TapNow.say(before, CardRules.Now("Try again: on its way", "sent"), 1_000)
        assertEquals("Try again: on its way", TapNow.of(before, 2_000)?.line)
        val told = card("now" to JSONObject().put("line", "A worker is next in line.").put("state", "queued"))
        assertEquals("the laptop's own line takes over", "A worker is next in line.", TapNow.of(told, 3_000)?.line)
        TapNow.say(told, CardRules.Now("Not sent. The laptop is away.", "failed"), 4_000)
        assertTrue("a line the laptop had before the tap is older than the tap", TapNow.of(told, 5_000)!!.failed)
        TapNow.drop("t:1")
        assertEquals("A worker is next in line.", TapNow.of(told, 6_000)?.line)
        TapNow.say(before, CardRules.Now("Sent", "sent"), 7_000)
        assertNull("not for ever", TapNow.of(before, 7_000 + 11 * 60_000L))
        TapNow.clear()
    }

    // --- what the phone keeps ------------------------------------------------------------------------------------------------

    private fun <T> store(run: (CardStore, File) -> T): T {
        val dir = Files.createTempDirectory("cards").toFile()
        try { return run(CardStore(File(dir, "cards")), dir) } finally { dir.deleteRecursively() }
    }

    @Test fun aKeptCardComesBackWithItsVersionAndItsAge() = store { s, _ ->
        s.put(CardStore.Kind.CARD, "t:1", "v1", "{\"a\":\"line one\\nline two\"}", 5_000, s.ticket())
        val k = s.get(CardStore.Kind.CARD, "t:1", 6_000)!!
        assertEquals("v1", k.version)
        assertEquals(5_000, k.at)
        assertEquals("{\"a\":\"line one\\nline two\"}", k.text)
        assertNull("another kind is another thing", s.get(CardStore.Kind.MAIL, "t:1", 6_000))
        val bytes = byteArrayOf(0, 10, 13, -1, 10)
        s.put(CardStore.Kind.PICTURE, "/file?ref=x", "", bytes, 5_000, s.ticket())
        assertArrayEquals(bytes, s.get(CardStore.Kind.PICTURE, "/file?ref=x", 6_000)!!.bytes)
        assertNull("two weeks at most", s.get(CardStore.Kind.CARD, "t:1", 5_000 + CardStore.MAX_AGE_MS + 1))
    }

    @Test fun nothingOfACardIsInAFilesName() = store { s, dir ->
        s.put(CardStore.Kind.CARD, "msg:gmail:tomatoes", "v1", "{}", 5_000, s.ticket())
        assertTrue(dir.walk().filter { it.isFile }.none { "tomatoes" in it.name || "gmail" in it.name })
    }

    @Test fun forgettingTheLaptopEmptiesTheStoreAndStopsWhatWasOnItsWay() = store { s, dir ->
        val asked = s.ticket()
        s.put(CardStore.Kind.CARD, "t:1", "v1", "{}", 5_000, asked)
        InboxCache.clearSaved(dir)
        assertNull(s.get(CardStore.Kind.CARD, "t:1", 6_000))
        s.put(CardStore.Kind.CARD, "t:2", "v1", "{}", 6_000, asked)
        assertNull("an answer from before is never kept after", s.get(CardStore.Kind.CARD, "t:2", 6_000))
        s.put(CardStore.Kind.CARD, "t:2", "v1", "{}", 6_000, s.ticket())
        assertNotNull(s.get(CardStore.Kind.CARD, "t:2", 6_000))
    }

    @Test fun aCardWithACodeIsNeverKeptNorAskedFor() {
        val code = TodayItem(card("code" to JSONObject().put("kind", "code")))
        val plain = TodayItem(card())
        assertFalse(code.keeps)
        assertTrue(plain.keeps)
        assertEquals("t:1:v1", CardRules.known(listOf(plain, code)) { "v1" })
        assertEquals("one that isn't here is asked for without a version", "t:1:", CardRules.known(listOf(plain)) { null })
        val long = (1..130).map { TodayItem(card("key" to "t:$it", "version" to "v2")) }
        val asked = CardRules.known(long) { k -> if (k.removePrefix("t:").toInt() <= 110) "v2" else null }.split(",")
        assertEquals("a long list asks first for what isn't here", (111..130).map { "t:$it:" }, asked.take(20))
        assertEquals(CardRules.MOST_KNOWN, asked.size)
        assertTrue(File("src/main/java/app/pmosinbox/CardKeeper.kt").readText().contains("if (!i.keeps || CardRules.coded(card)) return"))
    }

    @Test fun theEmailBehindACodeIsNeverSavedByAnyScreen() = store { s, _ ->
        s.put(CardStore.Kind.MAIL, "msg:gmail:codecard", "", "{}", 5_000, s.ticket())
        s.neverMail(listOf("msg:gmail:codecard"))
        assertNull("off the phone at once", s.get(CardStore.Kind.MAIL, "msg:gmail:codecard", 6_000))
        s.put(CardStore.Kind.MAIL, "msg:gmail:codecard", "", "{}", 6_000, s.ticket())
        assertNull(s.get(CardStore.Kind.MAIL, "msg:gmail:codecard", 6_000))
        s.put(CardStore.Kind.MAIL, "msg:gmail:other", "", "{}", 6_000, s.ticket())
        assertNotNull(s.get(CardStore.Kind.MAIL, "msg:gmail:other", 6_000))
    }

    @Test fun anEmailBehindACodeIsNotSavedUnderAnotherOfItsNames() = store { s, _ ->
        s.put(CardStore.Kind.MAIL, "nudge:done-feed01", "", "{}", 5_000, s.ticket())
        assertNotNull("one email, one copy", s.get(CardStore.Kind.MAIL, "msg:gmail:feed01", 6_000))
        s.neverMail(listOf("msg:gmail:feed01"))
        for (name in listOf("msg:gmail:feed01", "nudge:done-feed01", "nudge:feed01", "mail:feed01")) {
            s.put(CardStore.Kind.MAIL, name, "", "{}", 6_000, s.ticket())
            assertNull(name, s.get(CardStore.Kind.MAIL, name, 6_000))
        }
        assertEquals("another app's message keeps its own name", "msg:whatsapp:feed01", CardStore.one("msg:whatsapp:feed01"))
    }

    @Test fun anErrorGoesBackWithTheVersionHeSaw() {
        val f = CardRules.faults(JSONObject().put("errors", org.json.JSONArray().put(JSONObject().put("key", "e1").put("title", "T").put("version", "v7")))).single()
        assertEquals("v7", f.version)
        assertTrue(File("src/main/java/app/pmosinbox/TodayTab.kt").readText().contains(".put(\"version\", f.version)"))
    }

    @Test fun aCardThatWaitsForTheComputerNeedsNoDay() {
        val i = TodayItem(card("tier" to "later", "put_off" to true, "waits_there" to true, "why" to "Waits until you're at your computer.", "list_heading" to "When you're at your computer"))
        assertTrue(i.putOff)
        assertEquals("When you're at your computer", i.heading)
        assertEquals("Waits until you're at your computer.", i.row.why)
    }

    @Test fun aLinkButtonSaysTheSiteItOpens() {
        fun shows(url: String, label: String) = TodayItem(card("main" to main("link", url, label))).main != null
        assertTrue(shows("https://www.chairs.example/returns/1", "Open return label (chairs.example)"))
        assertTrue(shows("/view?ref=plan.md", "Open the plan"))
        assertFalse("another site", shows("https://evil.example/x", "Open return label (chairs.example)"))
        assertFalse(shows("https://chairs.example.evil.example/x", "Open return label (chairs.example)"))
        assertFalse(shows("https://notchairs.example/x", "Open return label (chairs.example)"))
        assertFalse("not https", shows("http://chairs.example/x", "Open (chairs.example)"))
        assertFalse(shows("https://chairs.example@evil.example/x", "Open (chairs.example)"))
    }

    @Test fun aGmailDraftIsOnlyReadHereAndOpensInGmail() {
        val d = DraftLogic.one(JSONObject().put("id", "g1").put("kind", "gmail").put("fingerprint", "f").put("body", "Hi").put("files", org.json.JSONArray().put("plan.pdf"))
            .put("gmail", JSONObject().put("message", "00000000000000d1")))
        assertFalse(DraftLogic.canChange(d))
        assertFalse(d.canSend)
        assertEquals("https://mail.google.com/mail/u/0/#drafts?compose=00000000000000d1", d.link)
        assertEquals(d.link, MailLogic.safeLink(d.link))
        assertTrue(("Attached" to "plan.pdf") in DraftLogic.fields(d))
        assertEquals("an id of another shape makes no address", "", DraftLogic.link("x/../evil"))
    }

    @Test fun aDropAndALaterCarryWhenHeTapped() {
        for (path in listOf(TodayApi.DROP, TodayApi.LATER, TodayApi.ERROR))
            assertEquals(1_700_000_000_000L, AnswerLogic.times(path, AnswerLogic.Tap(1_700_000_000_000L, 5_000, 3), 6_000, 3)["tapped_at"])
    }

    @Test fun noKeptListHasACardWithACode() {
        fun rows() = org.json.JSONArray().put(card("key" to "plain", "code" to JSONObject.NULL)).put(card("key" to "secret", "code" to JSONObject().put("kind", "device"), "body" to "Enter 4821"))
        val page = JSONObject().put("tag", "t1").put("version", "v1").put("items", rows()).put("sections", JSONObject().put("needs", rows()))
            .put("groups", org.json.JSONArray().put(JSONObject().put("key", "day:x").put("items", rows())))
        val kept = JSONObject(CardRules.kept(page.toString()))
        assertFalse("4821" in kept.toString())
        assertEquals(1, kept.getJSONArray("items").length())
        assertEquals(1, kept.getJSONObject("sections").getJSONArray("needs").length())
        assertEquals(1, kept.getJSONArray("groups").getJSONObject(0).getJSONArray("items").length())
        assertFalse("the laptop must send the whole list next time", kept.has("tag") || kept.getString("version") == "v1")
        val plain = JSONObject().put("tag", "t1").put("items", org.json.JSONArray().put(card("code" to JSONObject.NULL))).toString()
        assertEquals("nothing left out, nothing changed", plain, CardRules.kept(plain))
        for (f in listOf("TodayTab.kt", "InboxTab.kt", "HandledScreen.kt")) assertTrue(f, File("src/main/java/app/pmosinbox/$f").readText().contains("CardRules.kept("))
    }

    @Test fun anOrdinaryInboxCardWithAnEmptyCodeIsKept() {
        assertTrue("the laptop sends code: null on every one", TodayItem(card("code" to JSONObject.NULL)).keeps)
        assertFalse(TodayItem(card("code" to JSONObject())).keeps)
    }

    @Test fun tryAgainKnowsWhichCardItAnswers() {
        fun held(path: String, card: String, body: JSONObject) = OutboxLogic.Item("abcdefgh1", "x", path, body, "T", "text", 0L, card = card)
        assertEquals("k1", OutboxLogic.answers(held("/api/inbox/answer", "k1", JSONObject())))
        assertEquals("k2", OutboxLogic.answers(held(TodayApi.ACTION, "", JSONObject().put("key", "k2").put("id", "k2"))))
        assertEquals("a message to CoS answers no card", "", OutboxLogic.answers(held("/api/cos/send", "", JSONObject().put("id", "x"))))
        for (f in listOf("DraftsActivity.kt", "TodayTab.kt")) File("src/main/java/app/pmosinbox/$f").readText().let {
            assertTrue(f, it.contains("outbox.sendAgain(")); assertFalse(f, it.contains("outbox.retry(")) }
        // Send again asks about the message, and then goes the way that reads the card again first.
        val again = File("src/main/java/app/pmosinbox/Outbox.kt").readText().substringAfter("fun sendAgain(").substringBefore("/** Try again by his tap")
        assertTrue(again.contains("else retryLive(api, id, say)")); assertFalse("never straight out", again.contains(" retry(id)"))
    }

    @Test fun aPasswordHeTypesNeverWaitsOnThePhone() {
        for (t in listOf("The door code is 4471", "Password: correct horse", "Your PIN is 9034", "Password:\u00a0sunflower", "x".repeat(60_001))) assertTrue(t.take(40), TypedSecret.says(t))
        for (t in listOf("Password work for Fern and Kettle, note ab12cd34, 3 of 14 done", "Tell Sam yes, Friday at 12:30", "Use code SAVE20 at checkout")) assertFalse(t, TypedSecret.says(t))
        val sheet = File("src/main/java/app/pmosinbox/ActionSheet.kt").readText()
        assertTrue(sheet.contains("TodayLogic.Away.HOLD -> if (i.asksCode || CardRules.coded(i.json) || TypedSecret.says(text)) no("))
        assertEquals(listOf("Your PIN is 9034"), OutboxLogic.words(JSONObject().put("brief", "Your PIN is 9034").put("id", "x")))
        for ((f, how) in listOf("Outbox.kt" to "OutboxLogic.words(body).any { TypedSecret.says(it) }", "Composer.kt" to "takeUnless(TypedSecret::says)"))
            assertTrue(f, File("src/main/java/app/pmosinbox/$f").readText().contains(how))
        val began = System.nanoTime()
        for (h in listOf("password ".repeat(6_600), "key: ".repeat(12_000), "\n".repeat(60_000), "password\n".repeat(6_600))) TypedSecret.says(h)
        assertTrue("it grows with the length alone", (System.nanoTime() - began) / 1_000_000 < 4_000)
    }

    @Test fun nothingKeptGoesIntoAPhoneBackup() {
        val rules = File("src/main/res/xml/data_extraction_rules.xml").readText()
        for (part in listOf("cloud-backup", "device-transfer")) assertTrue(part, "domain=\"file\"" in rules.substringAfter("<$part>").substringBefore("</$part>"))
    }

    @Test fun theAgeIsSaidOnlyWhenItMatters() {
        assertEquals("", CardRules.age(0, 1_000))
        assertEquals("", CardRules.age(1, 60_000))
        assertEquals("Saved 5 min ago", CardRules.age(1, 1 + 5 * 60_000L))
        assertEquals("Saved 1 hour ago", CardRules.age(1, 1 + 61 * 60_000L))
        assertEquals("Saved 3 days ago", CardRules.age(1, 1 + 3 * 1440 * 60_000L))
    }

    // --- show everything ------------------------------------------------------------------------------------------------------

    /** Abhi, Wed Dec 30 2026: "Don't worry about hiding anything in Switchboard. It's my personal app so just show everything." */
    @Test fun nothingInTheAppHidesWordsOrBlocksAScreenshotForThem() {
        for (f in File("src/main/java/app/pmosinbox").listFiles()!!.filter { it.extension == "kt" }) {
            val t = f.readText()
            for (gone in listOf("SecretLook", "secureMail", "secureContent", "secureAlert", "blockScreenshots", "mayHold")) assertFalse("$gone in ${f.name}", gone in t)
            // The app lock keeps its own block on the recents screen of older phones, and nothing else sets one.
            if (f.name != "AppLock.kt") assertFalse(f.name, "FLAG_SECURE" in t)
        }
        val lock = File("src/main/java/app/pmosinbox/AppLock.kt").readText()
        assertTrue(lock.substringAfter("fun applyRecents()").substringBefore("\n    }").contains("prefs.lockEnabled"))
    }

    @Test fun anEmailWithACodeAndOneTheLaptopMarkedBothShowTheirWords() {
        fun whole(body: String, hidden: String = "") = MailLogic.words(MailLogic.parse(JSONObject().put("title", "Hello").put("body", body).put("hidden", hidden)))
        // Build 37 opened a private email with "may hold a sign-in code or a password" in place of its words.
        assertEquals("Your sign-in code: QWJK-PLMN", whole("Your sign-in code: QWJK-PLMN", hidden = "It may hold a sign-in code or a password."))
        assertEquals("Your parcel is on its way. Tracking number [hidden]", whole("Your parcel is on its way. Tracking number [hidden]"))
        assertEquals("Gmail didn't answer.", whole("", hidden = "Gmail didn't answer."))
        assertEquals("This email has no text to show.", whole(""))
    }

    // --- layout ---------------------------------------------------------------------------------------------------------------

    @Test fun stepsRunTogetherAreAList() {
        val b = Markdown.parse("Do this at the laptop: 1. Open Settings 2. Tap Lock the shed 3. Type `yes`")
        assertEquals(listOf("1.", "2.", "3."), b.filterIsInstance<Markdown.Block.Item>().map { it.marker })
        assertEquals("Do this at the laptop:", (b[0] as Markdown.Block.Paragraph).inline.text)
        assertEquals("a number in a sentence is not a step", 1, Markdown.parse("Version 1. Then version 3. Later on.").size)
        assertEquals("nor in code", 1, Markdown.parse("Run `a 1. B 2. C` now").size)
        assertTrue(BriefCard.blocks("1. Open Settings 2. Tap Lock"))
        assertFalse(BriefCard.blocks("Open Settings."))
    }

    @Test fun anItemThatGoesOnUnderItselfStaysOneItem() {
        val b = Markdown.parse("- Water the tomatoes\n  before Friday\n- Feed the cat\n\nThen rest")
        assertEquals(listOf("Water the tomatoes before Friday", "Feed the cat"), b.filterIsInstance<Markdown.Block.Item>().map { it.inline.text })
        assertEquals("Then rest", (b.last() as Markdown.Block.Paragraph).inline.text)
        assertEquals("a nested item stays its own", 2, Markdown.parse("- One\n  - Two").size)
    }

    @Test fun aTableWithoutItsSidePipesIsATable() {
        val t = TableLogic.split("Plants\n\nBed | Plant\n--- | ---\nNorth | Tomato\nSouth | Bean\n\nDone").filterIsInstance<TableLogic.Piece.Table>().single()
        assertEquals(listOf("Bed", "Plant"), t.head)
        assertEquals(2, t.rows.size)
        assertTrue("a line with a pipe is still a line", TableLogic.split("a | b\nc | d").none { it is TableLogic.Piece.Table })
    }
}
