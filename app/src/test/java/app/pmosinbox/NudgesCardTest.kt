package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Switchboard 1.9.1 Nudges fixes (rt-56f1e0e8b09b): the card's options, his own words, sources, the Gmail link. */
class NudgesCardTest {
    private val wants = listOf(NudgesLogic.Choice("flag", "Show it to me"), NudgesLogic.Choice("archive", "Label and archive"),
        NudgesLogic.Choice("label", "Label only, keep it where it is"), NudgesLogic.Choice("leave", "Leave it alone"))

    private fun item(bucket: String = "archive", wrong: NudgesLogic.Wrong? = null, options: List<NudgesLogic.Option> = emptyList(),
                     chat: Boolean = false) =
        NudgesLogic.Item("1a2b3c4d5e6f7081", "newsletter", "Newsletters", bucket, "", "", "", "News: Widgets", "", "",
            "", false, "letters.example.org", false, wrong, options = options, chat = chat)

    @Test fun tapsMapToWhatTheyDo() {
        assertEquals(NudgesLogic.Tap.Own, NudgesLogic.tap("own", wants, false))
        assertEquals(NudgesLogic.Tap.Nothing, NudgesLogic.tap("ok", wants, false))
        assertEquals(NudgesLogic.Tap.Clear, NudgesLogic.tap("ok", wants, true))
        assertEquals(NudgesLogic.Tap.Mark("flag"), NudgesLogic.tap("flag", wants, false))
        assertEquals(NudgesLogic.Tap.Nothing, NudgesLogic.tap("delete", wants, false))   // never a want the laptop didn't list
        assertEquals(NudgesLogic.Tap.Nothing, NudgesLogic.tap("flag", emptyList(), false))   // a chat has no wants
    }

    @Test fun optionsFromAnOlderLaptopLeaveOutTheBucketItIsIn() {
        val keys = NudgesLogic.optionsFor(item(), wants).map { it.key }
        assertEquals(listOf("ok", "flag", "label", "leave", "own"), keys)
        assertEquals(listOf("own"), NudgesLogic.optionsFor(item(chat = true), wants).map { it.key })
        val laptop = listOf(NudgesLogic.Option("ok", "Looks right", "x"))
        assertEquals(laptop, NudgesLogic.optionsFor(item(options = laptop), wants))
    }

    @Test fun chosenIsHisOwnMarkElseLooksRight() {
        assertEquals("ok", NudgesLogic.chosen(item()))
        assertEquals("flag", NudgesLogic.chosen(item(wrong = NudgesLogic.Wrong("flag", "Show it to me", "email", "", true))))
        assertEquals("", NudgesLogic.chosen(item(wrong = NudgesLogic.Wrong("flag", "Show it to me", "sender", "", false))))
    }

    @Test fun ownWordsChecks() {
        assertEquals("Say what should happen.", NudgesLogic.answerBlocked("  "))
        assertNull(NudgesLogic.answerBlocked("Keep only the Friday one"))
        assertTrue(NudgesLogic.answerBlocked("x".repeat(NudgesLogic.ANSWER_MAX + 1))!!.contains("under"))
        assertTrue(NudgesLogic.answerSaid(200, "", false).ok)
        assertTrue(NudgesLogic.answerSaid(200, "", false).text.startsWith("Sent. A Nudges worker"))
        // 1.9.3 (rt-12bfd55570dd): a typed redirect the laptop applied says what it did.
        val applied = NudgesLogic.answerSaid(200, "", false, " Every new email from example.org is labelled and archived. ")
        assertTrue(applied.ok && applied.reload)
        assertEquals("Done. Every new email from example.org is labelled and archived.", applied.text)
        assertTrue(NudgesLogic.answerSaid(200, "", false, "x".repeat(900)).text.length <= NudgesLogic.LINE_MAX + 6)
        assertTrue(NudgesLogic.answerSaid(0, "", true, "ignored").text.startsWith("Held on the phone"))
        assertTrue(NudgesLogic.answerSaid(0, "", true).text.startsWith("Held on the phone"))
        assertFalse(NudgesLogic.answerSaid(400, "keep it under 1000 characters", false).ok)
        assertEquals("You said: Only Fridays", NudgesLogic.answeredLine(" Only Fridays "))
        assertNull(NudgesLogic.answeredLine(""))
        assertFalse(NudgesLogic.ANSWER_HELD_TITLE.contains("Only"))   // the held title never carries his words
        assertTrue(NudgesLogic.ANSWER in OutboxLogic.PATHS)
    }

    @Test fun sourcesLine() {
        val all = listOf(NudgesLogic.Source("gmail", "Gmail", true, "", ""),
            NudgesLogic.Source("whatsapp", "WhatsApp", false, "Not read yet.", "phone_feed"),
            NudgesLogic.Source("messages", "Messages", false, "Not read yet.", "phone_feed"))
        assertEquals("Reading Gmail. WhatsApp and Messages are off.", NudgesLogic.sourcesLine(all))
        assertEquals("Reading Gmail and WhatsApp. Messages is off.",
            NudgesLogic.sourcesLine(all.map { if (it.source == "whatsapp") it.copy(on = true) else it }))
        assertEquals("", NudgesLogic.sourcesLine(emptyList()))
    }

    @Test fun emailTextFromTheLaptopShowsAsTextWithNoLinks() {
        // What nudge_tab.md_safe sends for: ship_confirm <a@b.example> [here](https://evil.example) *now* #1
        val safe = "ship\\_confirm \\<a@b.example\\> \uff3bhere\uff3d(https:\u2060//evil.example) \\*now\\* \\#1"
        val i = Markdown.inline(safe)
        assertFalse(i.text.contains("\\"))
        assertTrue(i.text.startsWith("ship_confirm <a@b.example>"))
        assertTrue(i.text.endsWith("*now* #1"))
        assertTrue(i.spans.none { it.style == Markdown.Style.LINK || it.style == Markdown.Style.BOLD })
        assertEquals("C:\\Users\\me", Markdown.inline("C:\\Users\\me").text.substringBefore(" "))   // paths keep backslashes
    }

    /** The email shows in Switchboard, and one button goes to it on Gmail's website in Brave (his pick, Thu Dec 31 2026, once the Gmail
     *  app was seen to open only its inbox). */
    @Test fun oneTapOpensTheEmailItselfAndOneButtonOpensItInBrave() {
        assertEquals("/api/nudges/email?id=done-1a2b3c4d5e6f7081", MailLogic.path("nudge:done-1a2b3c4d5e6f7081"))
        assertEquals("/api/nudges/email?id=x%26id%3Dy", MailLogic.path("nudge:x&id=y"))
        assertEquals("/api/today/message?key=msg%3Agmail%3A1", MailLogic.path("msg:gmail:1"))
        val dir = java.io.File("src/main/java/app/pmosinbox")
        val all = dir.listFiles()!!.filter { it.extension == "kt" }.associate { it.name to it.readText() }
        // Every way to Gmail is the one in GmailSite: Brave by name first, never a list of apps, never the Gmail app.
        assertEquals(emptyList<String>(), all.filter { it.value.contains("NudgesLogic.GMAIL_APP") }.keys.toList())
        val site = all.getValue("GmailSite.kt").substringAfter("fun open(")
        assertTrue(site.contains("return go(BRAVE) || browser(activity)?.let(::go) == true"))
        assertTrue(site.contains(".setPackage(pkg)"))
        val bar = all.getValue("MailBar.kt").substringAfter("\"Open in Gmail\"").substringBefore("fun moreButton")
        assertFalse("one tap, no menu", bar.contains("PopupMenu"))
        val tab = all.getValue("NudgesTab.kt")
        assertEquals(1, Regex("\"Open email\", \"\\w+\"(, compact = true)?\\) \\{ MailActivity\\.openNudge\\(").findAll(tab).count())
        // Both kinds of card show the email by themselves, with no tap to load it.
        assertTrue(tab.contains("mail.view(MailLogic.NUDGE + i.id"))
        assertTrue(all.getValue("TodaySheet.kt").contains("mail.view(i.message"))
        assertFalse(tab.contains("ACTION_VIEW"))
        assertFalse(all.getValue("MailActivity.kt").contains("ACTION_VIEW"))
        // Every other link in the app goes through Opener, which knows an email's address.
        val opener = all.getValue("ViewerActivity.kt").substringAfter("object Opener").substringBefore("object OpenerLogic")
        assertEquals(1, Regex("ACTION_VIEW").findAll(opener).count())
        assertTrue(opener.contains("MailLogic.safeLink(url).isNotEmpty()) GmailSite.open(activity, url)"))
    }

    @Test fun aTapThatFinishesAnItemTakesItOffThePageAtOnce() {
        for (id in listOf("was-me", "mine", "expected", "always-fine")) assertTrue(id, TodayLogic.leaves(id, typed = false, handled = false))
        for (id in listOf("not-me", "check", "reply", "todo", "else", "job-retry")) assertFalse(id, TodayLogic.leaves(id, typed = false, handled = false))
        assertFalse(TodayLogic.leaves("mine", typed = true, handled = false))
        assertTrue(TodayLogic.leaves("reopen", typed = false, handled = true))
        assertFalse("a to-read row's button never clears it", TodayLogic.leaves("reopen", typed = false, handled = false))
        assertTrue("while it saves", TodayLogic.hides("v1", "v1", there = true, takenAgo = null))
        assertTrue("until the next list", TodayLogic.hides("v1", "v1", there = true, takenAgo = 5_000))
        assertFalse("a new message in it always shows", TodayLogic.hides("v1", "v2", there = true, takenAgo = null))
        assertFalse("the laptop still lists it a minute later", TodayLogic.hides("v1", "v1", there = true, takenAgo = AnswerLogic.TAKEN_MS))
        // The laptop keeps its version when it moves to Handled, or back to Today: there it always shows.
        for (ago in listOf(null, 0L, 5_000L)) assertFalse(TodayLogic.hides("v1", "v1", there = false, takenAgo = ago))
        assertTrue(TodayLogic.closes(TodayApi.CLEAR, "", ""))
        assertTrue(TodayLogic.closes("/api/inbox/act", "done", ""))
        for (l in listOf("Snooze 1 hour", "Snooze until tomorrow", "Not yet", "Later")) assertFalse(l, TodayLogic.closes("/api/inbox/answer", "", "b", l))
        assertTrue(TodayLogic.closes("/api/inbox/answer", "", "a", "Done"))
        assertTrue(TodayLogic.closes("/api/inbox/answer", "", "a"))
        for (a in listOf("do_later", "do_it", "snooze")) assertFalse(a, TodayLogic.closes("/api/inbox/act", a, ""))
        // The tap draws first, and the request goes after it.
        val run = java.io.File("src/main/java/app/pmosinbox/ActionSheet.kt").readText().substringAfter("fun run(")
        assertTrue(run.indexOf("where.left(i)") in 1 until run.indexOf("api.postJson"))
    }

    @Test fun onlyAnEmailCarriesOpenEmail() {
        val mail = "https://mail.google.com/mail/mu/mp/?authuser=0#cv/All%20Mail/18c0ffee12345678"
        assertTrue(NudgesLogic.hasEmail(item().copy(id = "1a2b3c4d5e6f7081", link = mail)))
        assertTrue(NudgesLogic.hasEmail(item().copy(id = "done-1a2b3c4d5e6f7081", link = mail)))
        assertFalse("a test-set card", NudgesLogic.hasEmail(item().copy(id = "ts-U1", link = mail)))
        assertFalse(NudgesLogic.hasEmail(item(chat = true).copy(id = "1a2b3c4d5e6f7081", link = mail)))
        assertFalse(NudgesLogic.hasEmail(item()))
        assertFalse(NudgesLogic.hasEmail(item().copy(id = "1a2b3c4d5e6f7081", link = "https://mail.google.com.evil.example/")))
    }

    @Test fun theReadingScreenKeepsTheCardsTitleAndSaysWhyItFailed() {
        assertEquals("News: Widgets", MailLogic.heading("", "News: Widgets"))
        assertEquals("Widgets", MailLogic.heading("Widgets", "News: Widgets"))
        assertEquals(MailLogic.NO_SUBJECT, MailLogic.heading("", ""))
        val err = "Gmail could not be read just now."
        assertEquals("Gmail could not be read just now.", MailLogic.failed("nudge:1", 503, err, "Error 503"))
        assertEquals("This email is no longer on the list.", MailLogic.failed("nudge:1", 404, err, "Error 404"))
        assertEquals("Error 500", MailLogic.failed("msg:gmail:1", 500, "", "Error 500"))
    }

    @Test fun theDefaultBrowserFirstAndNeverTheGmailApp() {
        val gm = "com.google.android.gm"
        assertEquals("com.brave.browser", MailLogic.browser(listOf("com.android.chrome", "com.brave.browser"), "com.brave.browser"))
        assertEquals("com.android.chrome", MailLogic.browser(listOf(gm, "com.android.chrome"), gm))
        assertNull(MailLogic.browser(listOf(gm), gm))
        assertNull(MailLogic.browser(emptyList(), "android"))
    }

    @Test fun gmailOpensInABrowserNeverTheGmailApp() {
        assertTrue(NudgesLogic.gmailInBrowser("com.brave.browser"))
        assertFalse(NudgesLogic.gmailInBrowser("com.google.android.gm"))
        assertFalse(NudgesLogic.gmailInBrowser("android"))   // the chooser
        assertFalse(NudgesLogic.gmailInBrowser(null))
        assertTrue(NudgesLogic.gmailLink("https", "mail.google.com"))
        assertFalse(NudgesLogic.gmailLink("intent", "mail.google.com"))
    }
}
