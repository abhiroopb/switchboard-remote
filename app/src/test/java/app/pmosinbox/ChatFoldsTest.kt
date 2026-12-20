package app.pmosinbox

import app.pmosinbox.ChatFolds.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CoS chat HTML (1.9.1, rt-420b8c5554fa): folds for <details>, other tags out, placeholders and code untouched. */
class ChatFoldsTest {

    @Test fun plainTurnIsOneTextPart() {
        assertEquals(listOf(Part.Text("The shed heater is on.")), ChatFolds.split("The shed heater is on."))
    }

    @Test fun detailsBlockBecomesAFoldBetweenText() {
        val parts = ChatFolds.split("The heater is fixed.\n\n<details><summary>Details</summary>\n\n- 14 tests pass\n- Log read\n</details>\n\nNeeds you: nothing.")
        assertEquals(3, parts.size)
        assertEquals(Part.Text("The heater is fixed."), parts[0])
        assertEquals(Part.Fold("Details", "- 14 tests pass\n- Log read"), parts[1])
        assertEquals(Part.Text("Needs you: nothing."), parts[2])
    }

    @Test fun summaryTagsAndBoldAreTitleText() {
        val parts = ChatFolds.split("<details open><summary><b>How I checked</b></summary>Read the log.</details>")
        assertEquals(listOf(Part.Fold("How I checked", "Read the log.")), parts)
    }

    @Test fun missingSummaryIsCalledDetails() {
        assertEquals(listOf(Part.Fold("Details", "Tests pass.")), ChatFolds.split("<details>Tests pass.</details>"))
    }

    @Test fun anUnclosedFoldIsShownAsTextSoNothingHides() {
        val parts = ChatFolds.split("Done.\n<details><summary>Signature</summary>Quoted mail.\n\nNeeds you: reply by 5 PM.")
        assertTrue(parts.all { it is Part.Text })
        val all = parts.joinToString(" ") { (it as Part.Text).markdown }
        assertTrue(all.contains("Needs you: reply by 5 PM."))
        assertFalse(all.contains("<"))
    }

    @Test fun placeholdersThatLookLikeTagsStayInATurnWithNoHtml() {
        val text = "Run it with --option <option> and --label <label>. Reply <a> or <b>."
        assertEquals(listOf(Part.Text(text)), ChatFolds.split(text))
    }

    @Test fun aPlaceholderCharacterInTheTurnNeverCrashes() {
        val text = "Odd \u00001\u0000 text <b>bold</b> and \u000099\u0000."
        val parts = ChatFolds.split(text)
        assertEquals(1, parts.size)
        assertFalse((parts[0] as Part.Text).markdown.contains('\u0000'))
    }

    @Test fun foldInsideAFoldIsFlattened() {
        val parts = ChatFolds.split("<details><summary>Outer</summary>A\n<details><summary>Inner</summary>B</details>\nC</details>")
        assertEquals(1, parts.size)
        val fold = parts[0] as Part.Fold
        assertEquals("Outer", fold.title)
        assertTrue(fold.markdown.contains("**Inner**"))
        assertTrue(fold.markdown.contains("B"))
        assertTrue(fold.markdown.endsWith("C"))
        assertFalse(fold.markdown.contains("<"))
    }

    @Test fun strayTagsAreTakenOutKeepingTheirText() {
        assertEquals(Part.Text("Line one\nline **two** and *three* `x`."),
            ChatFolds.split("Line one<br>line <strong>two</strong> and <em>three</em> <code>x</code>.")[0])
        assertEquals(Part.Text("See the note."), ChatFolds.split("See <a href=\"https://example.org\">the note</a>.")[0])
    }

    @Test fun placeholdersCodeAndAutolinksStayAsTyped() {
        val text = "Run it with --path <path> and <task id>.\n\n```\n<details>raw</details>\n```\n\nAlso `<br>` and <https://example.org>."
        assertEquals(listOf(Part.Text(text)), ChatFolds.split(text))
    }

    @Test fun plainKeepsFoldTextForCopy() {
        assertEquals("Fixed.\n\n**Details**\n\nTests pass.", ChatFolds.plain("Fixed.<details><summary>Details</summary>Tests pass.</details>"))
    }
}
