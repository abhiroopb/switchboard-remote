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

    @Test fun gmailAppGetsTheDesktopAddressFirst() {
        val phone = "https://mail.google.com/mail/mu/mp/?authuser=someone%40example.com#cv/All%20Mail/18c0ffee12345678"
        val web = "https://mail.google.com/mail/u/0/#all/18c0ffee12345678"
        assertEquals(web, NudgesLogic.gmailAppLink(phone, web))
        assertEquals(phone, NudgesLogic.gmailAppLink(phone, ""))
        assertEquals(phone, NudgesLogic.gmailAppLink(phone, "https://evil.example/#all/1"))
        assertEquals("", NudgesLogic.gmailAppLink("http://mail.google.com/x", "intent://x"))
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
