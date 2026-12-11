package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * 1.5.4 file viewer: what becomes tappable in CoS, Inbox and Workers text, where a tap goes, and the Files and share
 * helpers. Wrong impls these catch: a vault path, a dated file name, a Windows path or a file:/// link left as plain
 * text (the owner, Dec 10 2026: none of them opened on the phone); a path in a code span not tappable; a link that
 * starts inside a word or a URL; trailing punctuation swallowed into a link; a Windows path routed nowhere; a share
 * file name that climbs out of the cache folder.
 */
class FilesViewerTest {
    private fun links(text: String) = Markdown.inline(text).spans.filter { it.style == Markdown.Style.LINK }.map { it.url }

    @Test fun vaultPathsAndFileNames() {
        assertEquals(listOf("workstreams/claude-remote-access/2026-12-10-tailscale-policy-tests.md"),
            links("Note: workstreams/claude-remote-access/2026-12-10-tailscale-policy-tests.md"))
        assertEquals(listOf("2026-12-10-tailscale-policy-tests.md"), links("Note: 2026-12-10-tailscale-policy-tests.md. Resume next."))
        assertEquals(listOf("outputs/reviews/2026-12-10-x.md"), links("(see outputs/reviews/2026-12-10-x.md)"))
        assertEquals(listOf("workstreams/a/assets/compare/2026-12-10-switchboard-1-4.html"),
            links("Compare: workstreams/a/assets/compare/2026-12-10-switchboard-1-4.html, then decide"))
        assertEquals(listOf(".amp/in/rt-0123456789ab/shot.png"), links("Shot at .amp/in/rt-0123456789ab/shot.png"))
        assertEquals(listOf("people/jane-doe.md"), links("Profile people/jane-doe.md"))
    }

    @Test fun windowsPathsAndFileLinks() {
        assertEquals(listOf("C:\\Users\\me\\AppData\\Local\\pm-os\\ios-ports\\app\\docs\\shot.png"),
            links("Screenshot: C:\\Users\\me\\AppData\\Local\\pm-os\\ios-ports\\app\\docs\\shot.png"))
        assertEquals(listOf("C:/Users/me/Dropbox/Development/pm-os/workstreams/a/b.md"),
            links("at C:/Users/me/Dropbox/Development/pm-os/workstreams/a/b.md."))
        assertEquals(listOf("file:///C:/Users/me/pm-os/workstreams/a/assets/compare/x.html"),
            links("[Compare 6 images] file:///C:/Users/me/pm-os/workstreams/a/assets/compare/x.html"))
        assertEquals(listOf("file:///C:/x/y.png"), links("[Cover option 1](file:///C:/x/y.png)"))
    }

    @Test fun codeSpans() {
        val i = Markdown.inline("Saved to `workstreams/a/2026-12-10-b.md` and ran `python3 x.py`.")
        assertEquals("Saved to workstreams/a/2026-12-10-b.md and ran python3 x.py.", i.text)
        assertEquals(listOf("workstreams/a/2026-12-10-b.md"), i.spans.filter { it.style == Markdown.Style.LINK }.map { it.url })
        assertEquals(2, i.spans.count { it.style == Markdown.Style.CODE })
        assertTrue(Markdown.isFileRef("obsidian://open?vault=pm-os&file=x"))
        assertFalse(Markdown.isFileRef("system/scripts/phone_files.py"))   // not a type the viewer opens
        assertFalse(Markdown.isFileRef("git log --oneline"))
    }

    @Test fun notInsideWordsOrUrls() {
        assertEquals(emptyList<String>(), links("myworkstreams/a/b.md"))
        assertEquals(listOf("https://example.com/workstreams/a/b.md"), links("https://example.com/workstreams/a/b.md"))
        assertEquals(emptyList<String>(), links("rt-2026-12-10-x.md"))
        assertEquals(emptyList<String>(), links("Version 2026-12-10 shipped."))
        assertEquals(emptyList<String>(), links("workstreams/a/b.mdx"))
        assertEquals(emptyList<String>(), links("snake_case_name and 2 * 3"))
    }

    /** A long unbroken run of path-like text (a pasted log) renders in linear time. */
    @Test fun longRunsStayFast() {
        for (unit in listOf("workstreams/a,", "C:\\x,", "2026-12-10-a,")) {
            val text = unit.repeat(48_000 / unit.length)
            val started = System.nanoTime()
            Markdown.inline(text)
            val ms = (System.nanoTime() - started) / 1_000_000
            assertTrue("$unit took $ms ms", ms < 1500)
        }
        assertEquals(listOf("workstreams/a/b.md"), links("workstreams/a,".repeat(2000) + " workstreams/a/b.md"))
    }

    @Test fun routes() {
        assertEquals(LinkRouter.Route.Resolve("C:\\Users\\me\\x.png"), LinkRouter.route("C:\\Users\\me\\x.png", "h.ts.net", 8443))
        assertEquals(LinkRouter.Route.Resolve("C:/Users/me/x.md"), LinkRouter.route("C:/Users/me/x.md", "h.ts.net", 8443))
        assertEquals(LinkRouter.Route.Resolve("2026-12-10-x.md"), LinkRouter.route("2026-12-10-x.md", "h.ts.net", 8443))
        assertEquals(LinkRouter.Route.Ignore, LinkRouter.route("javascript:alert(1)", "h.ts.net", 8443))
        assertEquals(LinkRouter.Route.Ignore, LinkRouter.route("c:alert", "h.ts.net", 8443))
    }

    @Test fun shareHelpers() {
        assertEquals("C:\\a\\b.md", Share.refOf("/view?ref=C%3A%5Ca%5Cb.md"))
        assertEquals("workstreams/a b.md", Share.refOf("https://h.ts.net:8443/view?x=1&ref=workstreams%2Fa%20b.md"))
        assertNull(Share.refOf("/view?x=1"))
        assertNull(Share.refOf(null))
        assertEquals("passwd", Share.safeName("../../etc/passwd", "f"))
        assertEquals("shot.png", Share.safeName("C:\\x\\shot.png", "f"))
        assertEquals("f", Share.safeName("..", "f"))
        assertEquals("a_b.md", Share.safeName("a b.md", "f"))
    }

    @Test fun shortTimes() {
        val la = TimeZone.getTimeZone("America/Los_Angeles")
        val now = FilesLogic.parse("2026-12-11T05:00:00Z")!!          // Thu Dec 10, 9:00 PM PT
        assertEquals("8:15 PM", FilesLogic.shortTime("2026-12-11T04:15:00Z", now, la))
        assertEquals("Tue 9:00 AM", FilesLogic.shortTime("2026-12-08T17:00:00Z", now, la))
        assertEquals("Nov 20", FilesLogic.shortTime("2026-11-20T17:00:00Z", now, la))
        assertEquals("", FilesLogic.shortTime("bad", now, la))
    }
}
