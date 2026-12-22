package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** What his fingerprint signs, and what the app says came of it (2.0.0, rt-7a982e06ed4a). Every address is invented. */
class SendLogicTest {
    private val top = mapOf<String, Any?>("ok" to true, "draft" to "rt-1-a", "nonce" to "n".repeat(32), "reply_to" to "m1", "minutes" to 10)
    private val fields = mapOf<String, Any?>("from" to "me@example.com", "to" to "sam@example.com", "cc" to "kim@example.com", "bcc" to "",
        "subject" to "Re: Café on Friday", "body" to "Friday works 👍\nSee https://example.com/menu",
        "links" to "https://example.com/menu", "attachments" to "")
    private val answers = mapOf<String, Any?>("from" to "Sam", "subject" to "Café on Friday")

    private fun email(t: Map<String, Any?> = top, f: Map<String, Any?> = fields, draft: String = "rt-1-a") =
        SendLogic.email(t, f, answers, draft)

    @Test fun signsTheSameBytesAsTheLaptop() {
        // The same email and hash are in test_phone_send.py, so the two sides can't drift apart.
        val hash = java.security.MessageDigest.getInstance("SHA-384").digest(SendLogic.statement(email()!!))
            .joinToString("") { "%02x".format(it) }
        assertEquals("7eed32fd51953c7b86ddb92db8e5b6abced1def48bb5148ea933a8b7f5b5489418309c9ea6197840c44fcd4f050aa87c", hash)
    }

    @Test fun everyFieldIsShownEvenAnEmptyOne() {
        val lines = email()!!.lines
        assertEquals(listOf("From", "To", "Cc", "Bcc", "Subject", "Links", "Attachments"), lines.map { it.first })
        assertEquals("None", lines.toMap()["Bcc"])
        assertEquals("kim@example.com", lines.toMap()["Cc"])
    }

    @Test fun nothingToSignWhenAPartIsMissingOrHidden() {
        assertNotNull(email())
        assertNull("another draft", email(draft = "rt-2-a"))
        assertNull(email(top + ("ok" to false)))
        assertNull(email(top + ("nonce" to "short")))
        assertNull(email(top - "reply_to"))
        for (name in SendLogic.FIELDS) assertNull(name, email(f = fields - name))
        assertNull("a field this app doesn't know", email(f = fields + ("reply_all" to "yes")))
        assertNull("not text", email(f = fields + ("bcc" to 7)))
        for (c in listOf("\u202E", "\u200B", "\u2066", "\r", "\u0000", "\u2060", "\uFEFF", "\u00AD", "\u061C", "\u3164", "\uDB40\uDC41"))
            assertNull("hidden character", email(f = fields + ("to" to "sam$c@example.com")))
    }

    @Test fun theKeyCodeIsTheOneCosReads() = assertEquals("7481 2ac7 4c39 3148", SendLogic.code("invented key"))

    @Test fun theLineForCosIsTheOneTheLaptopLooksFor() = assertEquals("Let this phone send: 7481 2ac7 4c39 3148", SendLogic.line(SendLogic.code("invented key")))

    @Test fun theRequestCarriesNothingThatCouldHoldIt() {
        val r = SendLogic.request(email()!!, byteArrayOf(1, 2, 3))
        assertEquals(setOf("id", "nonce", "signature"), r.keys)
        assertEquals("AQID", r["signature"])
    }

    @Test fun hisOwnCodeIsShownOnlyWhenTheLaptopHoldsThatKey() {
        assertEquals(SendLogic.Page.EMAIL, SendLogic.page(true, "ready", "", "aaaa"))
        assertEquals("the key is gone since", SendLogic.Page.SET_UP, SendLogic.page(true, "ready", "", ""))
        assertEquals(SendLogic.Page.SET_UP, SendLogic.page(false, "none", "", "aaaa"))
        assertEquals(SendLogic.Page.WAITING, SendLogic.page(false, "waiting", "aaaa", "aaaa"))
        assertEquals("another key", SendLogic.Page.SET_UP, SendLogic.page(false, "waiting", "bbbb", "aaaa"))
        assertEquals(SendLogic.Page.SET_UP, SendLogic.page(false, "waiting", "", ""))
        assertEquals("off, or a refusal", SendLogic.Page.NO, SendLogic.page(false, "", "", "aaaa"))
    }

    @Test fun anApprovalNeverLivesLongerThanTenMinutes() {
        assertEquals(10, email(top + ("minutes" to 100000))!!.minutes)
        assertEquals(1, email(top + ("minutes" to -5))!!.minutes)
        assertEquals(10, email(top - "minutes")!!.minutes)
    }

    @Test fun everyoneItGoesToIsNamedAboveTheButton() =
        assertEquals("To pat@example.com\nCc lee@example.com\nBcc kim@example.com",
            SendLogic.terms(email(f = fields + mapOf("to" to "pat@example.com", "cc" to "lee@example.com", "bcc" to "kim@example.com"))!!))

    @Test fun aCharacterThisPhoneDoesNotKnowIsNeverSigned() = assertNull(email(f = fields + ("body" to "Friday\u2065 works")))

    @Test fun theLineAboveTheButtonNamesEveryoneItGoesTo() {
        assertEquals("To sam@example.com\nCc kim@example.com", SendLogic.terms(email()!!))
        assertEquals("To sam@example.com\nCc kim@example.com\nBcc lee@example.com", SendLogic.terms(email(f = fields + ("bcc" to "lee@example.com"))!!))
    }

    @Test fun lettersFromAnotherAlphabetAreNamed() {
        assertEquals("", SendLogic.odd(email()!!))
        assertEquals("It has letters from another alphabet: \u0430.", SendLogic.odd(email(f = fields + ("links" to "https://ex\u0430mple.com"))!!))
        assertEquals("It has letters from another alphabet: \u0435.", SendLogic.odd(email(f = fields + ("cc" to "k\u0435m@example.com"))!!))
        assertEquals("It has letters from another alphabet: \u03BF.", SendLogic.odd(email(f = fields + ("subject" to "Hell\u03BF \u03BF"))!!))
    }

    @Test fun onlyAClearYesIsSentAndOnlyAClearNoIsNotSent() {
        assertEquals(SendLogic.End.SENT, SendLogic.end(200, true, "sent"))
        assertEquals(SendLogic.End.REFUSED, SendLogic.end(409, false, ""))
        assertEquals(SendLogic.End.UNKNOWN, SendLogic.end(409, false, "unknown"))
        assertEquals(SendLogic.End.UNKNOWN, SendLogic.end(503, false, ""))
        assertEquals(SendLogic.End.UNKNOWN, SendLogic.end(200, null, ""))
        assertEquals(SendLogic.End.UNKNOWN, SendLogic.end(0, null, ""))
    }
}
