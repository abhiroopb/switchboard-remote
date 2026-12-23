package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A page's own script never runs in the file viewer (2.0.0). A crafted page in the emulator checks the same. */
class ViewerPageTest {
    private val viewer = File("src/main/java/app/pmosinbox/ViewerActivity.kt").readText().replace("\r\n", "\n")

    @Test fun onlyTheLaptopSaysAPageIsMarkdown() {
        val note = "https://h/view?ref=a.md"
        fun says(value: String?, url: String = note, main: Boolean = true) =
            ViewerPage.isNote(url, main) { if (it == "X-PMOS-Page") value else "markdown" }
        assertTrue(says("markdown"))
        assertTrue("a name is no matter, the laptop decides", says("markdown", "https://h/view?ref=abc123"))
        assertFalse("a picture inside a page", says("markdown", main = false))
        for (two in listOf("https://h/view", "https://h/view?ref=a.md&ref=b.md", "https://h/view?%72ef=a.md&ref=b.md", "https://h/view?%zz=1&ref=b.md"))
            assertFalse(two, says("markdown", two))
        for (other in listOf(null, "", "compare", "Markdown", "markdown, compare")) assertFalse("$other", says(other))
        val body = viewer.substringAfter("private fun isMarkdownView").substringBefore("\n\n")
        assertTrue(body.contains("markdown[ViewerPage.key(url)] == true"))
        assertTrue(viewer.contains("if (ViewerPage.isNote(key, request.isForMainFrame, header)) markdown[key] = true"))
        assertEquals(1, Regex("markdown\\[key\\] = true").findAll(viewer).count())
        assertFalse("the address decides nothing", body.contains(".md\"") || body.contains("getQueryParameters"))
    }

    @Test fun aJumpInsideANoteIsTheSamePage() {
        assertEquals("https://h/view?ref=a.md", ViewerPage.key("https://h/view?ref=a.md#next"))
        assertEquals("https://h/view?ref=a%23.md", ViewerPage.key("https://h/view?ref=a%23.md"))
    }

    @Test fun everyRequestIsRefusedWhileScriptIsOn() {
        val asks = viewer.substringAfter("override fun shouldInterceptRequest").substringAfter("{\n")
        val first = asks.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(2)
        assertEquals(listOf("val u = request.url", "if (scriptWindow) return refused()"), first)
    }

    @Test fun everyPageCarriesThePolicy() {
        for (part in listOf("script-src", "connect-src", "frame-src", "object-src", "worker-src"))
            assertTrue(part, ViewerPage.POLICY.contains("$part 'none'"))
        assertTrue("a form stays on the laptop: the nudge review page marks with one", ViewerPage.POLICY.contains("form-action 'self'"))
        assertEquals(ViewerPage.POLICY, ViewerPage.HEADERS["Content-Security-Policy"])
        assertTrue(viewer.contains("\"OK\", ViewerPage.HEADERS, bytes.inputStream())"))
    }
}
