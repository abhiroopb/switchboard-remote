package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Whole messages and drafts (2.0.0, rt-31cfdc5bba6f). Every name and address is invented. */
class DraftLogicTest {
    private val draft = DraftLogic.Draft("rt-1-a", "Email to Pat", "Garden Shed", "email", "Your Gmail", "pat@friends.example", "Pat",
        "", "", "The shed", "Hi Pat", "", changed = false, yours = false, missing = emptyList(), fingerprint = "f1", at = 0L)

    @Test fun onlyTheMessagesOwnAppOpens() {
        val ok = "https://mail.google.com/mail/u/0/#all/18f"
        assertEquals(ok, MailLogic.safeLink(ok))
        for (bad in listOf("http://mail.google.com/x", "https://mail.google.com.evil.example/", "https://evil.example/mail.google.com",
            "https://mail.google.com@evil.example/", "https://me@mail.google.com/", "https://mail.google.com:8443/", "javascript:alert(1)",
            "intent://mail.google.com#Intent;end", "", "not a link")) assertEquals(bad, "", MailLogic.safeLink(bad))
    }

    @Test fun hiddenCharactersNeverReachTheScreen() {
        assertEquals("pay Pat 10\nnow", MailLogic.plain("pay \u202EPat\u202C 1\u200B0\nnow\u0007"))
    }

    @Test fun theAddressAndAccountAreAlwaysNamed() {
        fun map(d: DraftLogic.Draft) = DraftLogic.fields(d).toMap()
        assertEquals("Pat, pat@friends.example", map(draft)["To"])
        assertEquals("Your Gmail", map(draft)["From"])
        assertEquals("Pat (no address yet)", map(draft.copy(to = "", missing = listOf("address")))["To"])
        assertEquals("Not named yet", map(draft.copy(to = "", toName = ""))["To"])
        assertEquals("Account not named yet", map(draft.copy(account = ""))["From"])
        assertFalse("Cc" in map(draft))
        assertEquals("lee@friends.example", map(draft.copy(bcc = "lee@friends.example"))["Bcc"])
    }

    @Test fun anEditCarriesTheFingerprintHeRead() {
        assertEquals(mapOf("id" to "rt-1-a", "do" to "change", "text" to "Hi Pat, new words", "fingerprint" to "f1"),
            DraftLogic.change(draft, "Hi Pat, new words"))
        assertFalse(DraftLogic.canChange(draft.copy(hidden = "Private.", fingerprint = "")))
        assertEquals("f1", DraftLogic.drop(draft)["fingerprint"])
        assertEquals("f1", DraftLogic.ask(draft, "shorter")["fingerprint"])
        assertTrue(DraftLogic.fields(draft.copy(missing = listOf("unread address")))[0].second.contains("isn't an address"))
        assertFalse(DraftLogic.NO_ANSWER.contains("nothing", ignoreCase = true))
    }

    /** Who is left out, or that a newer message came: read from the laptop, cleaned, and above the words and the Send button. */
    @Test fun theNoteShowsBeforeTheWords() {
        val dir = File("src/main/java/app/pmosinbox")
        assertTrue(File(dir, "DraftLogic.kt").readText().contains("MailLogic.plain(d.optString(\"note\"))"))
        val inside = File(dir, "DraftsActivity.kt").readText().substringAfter("private fun inside(")
        assertTrue("first, for a hidden draft and while he types too",
            inside.lineSequence().drop(1).first().trim().startsWith("if (d.note.isNotBlank()) col.addView(MailActivity.plainText(this, pal, d.note)"))
    }

    @Test fun aRefusalKeepsTheLaptopsWords() {
        assertEquals("The draft changed.", DraftLogic.said(409, "The draft changed."))
        assertTrue(DraftLogic.said(500, "").contains("Nothing changed"))
    }

    /** The promises that live in the screens themselves: no pictures, no live links, no screenshots, no send. */
    @Test fun theScreensKeepTheirPromises() {
        val dir = File("src/main/java/app/pmosinbox")
        val mail = File(dir, "MailActivity.kt").readText()
        val drafts = File(dir, "DraftsActivity.kt").readText()
        for (text in listOf(mail, drafts)) {
            assertTrue(text.contains("blockScreenshots(this)"))
            assertTrue("again on every return", Regex("onStart\\(\\) \\{\\s+super.onStart\\(\\)\\s+(MailActivity\\.)?blockScreenshots").containsMatchIn(text))
            for (word in listOf("WebView", "Linkify", "Html.", "BitmapFactory", "ACTION_SEND", "/send", "mailto:", "setDraft(", "openFileOutput"))
                assertFalse(word, text.contains(word))
        }
        assertTrue(mail.contains("FLAG_SECURE") && mail.contains("TextClassifier.NO_OP") && mail.contains("autoLinkMask = 0"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (name in listOf(".MailActivity", ".DraftsActivity"))
            assertTrue(name, Regex("android:name=\"\\$name\"\\s+android:exported=\"false\"").containsMatchIn(manifest))
    }
}
