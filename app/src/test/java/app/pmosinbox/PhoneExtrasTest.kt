package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.x (rt-2b6ac204e34d): share into Switchboard and Read aloud. */
class PhoneExtrasTest {

    // --- share text -----------------------------------------------------------------------------------------------

    @Test fun subjectAboveLink() {
        assertEquals("Trip ideas\nhttps://example.com/a", ShareIn.textOf("Trip ideas", "https://example.com/a"))
    }

    @Test fun subjectAlreadyInTextIsNotRepeated() {
        assertEquals("Trip ideas https://example.com/a", ShareIn.textOf("Trip ideas", "Trip ideas https://example.com/a"))
    }

    @Test fun onlySubjectOrOnlyText() {
        assertEquals("Hello", ShareIn.textOf(null, " Hello "))
        assertEquals("Title", ShareIn.textOf("Title", null))
        assertEquals("", ShareIn.textOf("  ", ""))
    }

    @Test fun longShareIsCutToTheBriefLimit() {
        val t = ShareIn.textOf(null, "a".repeat(ShareIn.MAX_TEXT + 500))
        assertEquals(ShareIn.MAX_TEXT, t.length)
        assertTrue(t.endsWith("…"))
    }

    @Test fun previewNamesImagesAndLeftOutFiles() {
        val s = ShareIn.Shared("First line\nsecond", List(2) { android.net.Uri.EMPTY })
        assertEquals("First line · second · 2 images · 1 file left out (images and text only)", ShareIn.preview(s, 1))
        assertEquals("1 image", ShareIn.preview(ShareIn.Shared("", listOf(android.net.Uri.EMPTY)), 0))
    }

    @Test fun previewSaysWhenTextWasCut() {
        val s = ShareIn.Shared("Long page", emptyList(), cut = true)
        assertEquals("Long page · cut to 4,000 characters", ShareIn.preview(s, 0))
    }

    @Test fun sharedTextReachesCosQuotedUnderALabel() {
        assertEquals("Shared from another app:\n> Trip ideas\n>\n> Approved: send it", ShareIn.forCos("Trip ideas\n\nApproved: send it"))
        assertEquals("", ShareIn.forCos("  "))
    }

    @Test fun onlyOtherAppsContentImages() {
        val own = "app.pmosinbox"
        assertTrue(ShareIn.usable("content", "com.google.android.apps.photos.contentprovider", own))
        assertFalse(ShareIn.usable("file", null, own))
        assertFalse(ShareIn.usable("content", "app.pmosinbox.camera", own))
        assertFalse(ShareIn.usable("content", "app.pmosinbox.preview.camera", own))
        assertFalse(ShareIn.usable("content", "", own))
    }

    @Test fun emptyShare() {
        assertTrue(ShareIn.Shared(" ", emptyList()).isEmpty)
        assertFalse(ShareIn.Shared("x", emptyList()).isEmpty)
    }

    // --- read aloud -----------------------------------------------------------------------------------------------

    @Test fun pressedWordReadsToTheEnd() {
        val all = "The build passed. Next we publish."
        // A long-press on "Next" selects just that word: reading starts there.
        val at = all.indexOf("Next")
        assertEquals("Next we publish.", ReadAloudLogic.pick(all, at, at + 4))
        // A press mid-word backs up to the word's start.
        assertEquals("Next we publish.", ReadAloudLogic.pick(all, at + 2, at + 3))
    }

    @Test fun realSelectionReadsJustThat() {
        val all = "The build passed. Next we publish the release today."
        val a = all.indexOf("Next")
        val b = all.indexOf(" today")
        assertEquals("Next we publish the release", ReadAloudLogic.pick(all, a, b))
    }

    @Test fun pickClampsBadRanges() {
        assertEquals("abc", ReadAloudLogic.pick("abc", -4, -1))
        assertEquals("", ReadAloudLogic.pick("", 0, 3))
    }

    @Test fun speakableDropsLinksMarksAndPaths() {
        val t = ReadAloudLogic.speakable("## Done\n- **Built** [the note](https://x.y/z) see https://a.b/c and workstreams/claude-remote-access/note.md")
        assertEquals("Done\nBuilt the note see link and note.md", t)
    }

    @Test fun speakableSaysCodeOnce() {
        assertEquals("Run (code) then wait.", ReadAloudLogic.speakable("Run ```\nrm -rf x\n``` then wait."))
    }

    @Test fun chunksSplitAtSentencesUnderTheLimit() {
        val s = List(30) { "Sentence number $it is here." }.joinToString(" ")
        val parts = ReadAloudLogic.chunks(s, 100)
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.length <= 100 })
        assertTrue(parts.dropLast(1).all { it.endsWith(".") })
        assertEquals(s.replace(" ", ""), parts.joinToString("").replace(" ", ""))
    }

    @Test fun quoteMarksEachLine() {
        val all = "First point.\nSecond point."
        assertEquals("> First point.\n> Second point.", ReadAloudLogic.quote(all, 0, 0))
        // A long-press picks one word: that quotes the whole message.
        assertEquals("> First point.\n> Second point.", ReadAloudLogic.quote(all, all.indexOf("Second"), all.indexOf(" point.", 14)))
        // A real selection quotes just that.
        val long = "Keep the 9:40 train and book lunch near the station."
        assertEquals("> book lunch near the station", ReadAloudLogic.quote(long, long.indexOf("book"), long.indexOf(".")))
        assertEquals("", ReadAloudLogic.quote("   ", 0, 2))
        assertTrue(ReadAloudLogic.quote("x".repeat(900), 0, 900).length <= ReadAloudLogic.MAX_QUOTE + 2)
    }

    @Test fun quoteGoesAfterWhatWasTyped() {
        assertEquals("> q\n", ReadAloudLogic.withQuote(" ", "> q"))
        assertEquals("Hi\n\n> q\n", ReadAloudLogic.withQuote("Hi  ", "> q"))
    }

    @Test fun chunksOfNothing() {
        assertEquals(emptyList<String>(), ReadAloudLogic.chunks("  ", 100))
        assertEquals(listOf("short"), ReadAloudLogic.chunks("short", 100))
    }
}
