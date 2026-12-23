package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val HOST = "laptop.tail0000.ts.net"

class LinkRouterTest {
    private fun r(s: String) = LinkRouter.route(s, HOST, 8443)

    @Test fun laptopOnlyLinksGoToTheViewer() {
        assertEquals(LinkRouter.Route.Resolve("http://obsidian.localhost:7472/n/abcdef1234"), r("http://obsidian.localhost:7472/n/abcdef1234"))
        assertEquals(LinkRouter.Route.Resolve("http://127.0.0.1:7472/c/abcdef1234"), r("http://127.0.0.1:7472/c/abcdef1234"))
        assertEquals(LinkRouter.Route.Resolve("obsidian://open?vault=pm-os&file=a%2Fb"), r("obsidian://open?vault=pm-os&file=a%2Fb"))
        assertEquals(LinkRouter.Route.Resolve("workstreams/a/b.md"), r("workstreams/a/b.md"))
        assertEquals(LinkRouter.Route.Resolve("file:///C:/x/y.png"), r("file:///C:/x/y.png"))
    }

    @Test fun laptopViewLinks() {
        assertEquals(LinkRouter.Route.Laptop("/view", "workstreams/a b.md"), r("/view?ref=workstreams%2Fa%20b.md"))
        assertEquals(LinkRouter.Route.Laptop("/file", "C:\\x.png"), r("https://$HOST:8443/file?ref=C%3A%5Cx.png"))
        assertEquals(LinkRouter.Route.Ignore, r("https://$HOST:8443/confirm?k=1"))
    }

    @Test fun browserAndRefusals() {
        assertEquals(LinkRouter.Route.Browser("https://claude.ai/artifact/x"), r("https://claude.ai/artifact/x"))
        assertEquals(LinkRouter.Route.Browser("https://$HOST/"), r("https://$HOST/"))   // wmux on 443: browser
        for (bad in listOf("javascript:alert(1)", "intent://x#Intent;end", "content://x/y", "data:text/html,x",
                           "http://example.com/", "pmosinbox://pair?host=x", "", "https://$HOST:8443/view")) {
            assertEquals(bad, LinkRouter.Route.Ignore, r(bad))
        }
    }

    @Test fun paths() {
        assertEquals("/api/resolve?ref=a%2Fb%20c.md", LinkRouter.resolvePath("a/b c.md"))
        assertTrue(LinkRouter.sameOrigin("https://$HOST:8443/x", HOST, 8443))
        assertFalse(LinkRouter.sameOrigin("https://$HOST/x", HOST, 8443))
        assertFalse(LinkRouter.sameOrigin("http://$HOST:8443/x", HOST, 8443))
        assertFalse(LinkRouter.sameOrigin("https://evil.example:8443/x", HOST, 8443))
    }
}

class MarkdownTest {
    @Test fun blocks() {
        val b = Markdown.parse("# Title\n\nSome **bold** and *it* text.\n\n- one\n  - nested\n1. first\n\n```\ncode <b>\n```\n> quoted\n\n---\n| a | b |\n|---|---|\n| 1 | 2 |")
        assertEquals(Markdown.Block.Heading(1, Markdown.Inline("Title", emptyList())), b[0])
        val p = (b[1] as Markdown.Block.Paragraph).inline
        assertEquals("Some bold and it text.", p.text)
        assertEquals(listOf(Markdown.Style.BOLD, Markdown.Style.ITALIC), p.spans.map { it.style })
        assertEquals(0, (b[2] as Markdown.Block.Item).depth)
        assertEquals(1, (b[3] as Markdown.Block.Item).depth)
        assertEquals("1.", (b[4] as Markdown.Block.Item).marker)
        assertEquals(Markdown.Block.Code("code <b>"), b[5])
        assertEquals("quoted", (b[6] as Markdown.Block.Quote).inline.text)
        assertEquals(Markdown.Block.Rule, b[7])
        assertEquals(2, (b[8] as Markdown.Block.Table).rows.size)
    }

    @Test fun links() {
        val i = Markdown.inline("See [the note](http://obsidian.localhost:7472/n/abc123) and https://claude.ai/a/x.")
        assertEquals("See the note and https://claude.ai/a/x.", i.text)
        assertEquals(listOf("http://obsidian.localhost:7472/n/abc123", "https://claude.ai/a/x"), i.spans.map { it.url })
    }

    @Test fun unclosedMarkersStay() {
        assertEquals("2 * 3 = 6 and **open", Markdown.inline("2 * 3 = 6 and **open").text)
        assertEquals("snake_case_name", Markdown.inline("snake_case_name").text)
        assertEquals("`x", Markdown.inline("`x").text)
    }
}

class LockClockTest {
    private var t = 0L
    private val clock = LockClock { t }

    @Test fun coldStartLocks() {
        assertTrue(clock.checkOnForeground(true, 300_000))
        clock.onUnlocked()
        assertFalse(clock.checkOnForeground(true, 300_000))
    }

    @Test fun shortTripKeepsItOpen() {
        clock.onUnlocked()
        clock.onBackground(); t += 299_000
        assertFalse(clock.checkOnForeground(true, 300_000))
        t += 3_600_000                       // long in the foreground: still open
        assertFalse(clock.checkOnForeground(true, 300_000))
    }

    @Test fun longTripLocks() {
        clock.onUnlocked()
        clock.onBackground(); t += 300_000
        assertTrue(clock.checkOnForeground(true, 300_000))
        assertTrue(clock.checkOnForeground(true, 300_000))   // stays locked until unlocked
    }

    @Test fun leavingCountsBeforeAndroidSaysStopped() {
        clock.onUnlocked()
        clock.onLeaving(sure = true); t += 90
        assertTrue("every time, back within a tenth of a second", clock.checkOnForeground(true, 0))
        clock.onUnlocked()
        clock.onLeaving(sure = true); t += 4_000
        assertFalse("five minutes: a short trip keeps it open", clock.checkOnForeground(true, 300_000))
        clock.onLeaving(sure = true); t += 2_000
        clock.onBackground(); t += 298_000
        assertTrue("counted from leaving, not from stopping", clock.checkOnForeground(true, 300_000))
    }

    @Test fun aNotificationTappedOverTheOpenAppNeverAsks() {
        clock.onUnlocked()
        clock.onLeaving(sure = false); t += 40
        assertFalse(clock.checkOnForeground(true, 0))
        clock.onLeaving(sure = false); t += LockClock.BLINK_MS
        assertTrue("a longer pause is a trip away", clock.checkOnForeground(true, 0))
    }

    @Test fun whatCountsAsLeaving() {
        fun leaves(own: Boolean = false, asking: Boolean = false, closing: Boolean = false, prompting: Boolean = false, hint: Boolean = false) =
            LockClock.leaves(own, asking, closing, prompting, hint)
        assertTrue("Home, or another app", leaves(hint = true))
        assertTrue("the screen went off", leaves())
        assertTrue("a file handed to another app as its page closes", leaves(closing = true, hint = true))
        assertTrue("Home over a Settings check", leaves(prompting = true, hint = true))
        assertFalse("another of the app's screens", leaves(own = true, hint = true))
        assertFalse("a photo or a permission", leaves(asking = true, hint = true))
        assertFalse("back to the screen before", leaves(closing = true))
        assertFalse("the unlock prompt itself", leaves(prompting = true))
    }

    @Test fun aStopRightAfterAnUnsurePauseCounts() {
        clock.onUnlocked()
        clock.onLeaving(sure = false); t += 20
        clock.onBackground(); t += 1
        assertTrue(clock.checkOnForeground(true, 0))
    }

    @Test fun offNeverAsks() {
        assertFalse(clock.checkOnForeground(false, 300_000))
        clock.lockNow()
        assertFalse(clock.checkOnForeground(false, 300_000))
        assertTrue(clock.checkOnForeground(true, 300_000))
    }
}

class JsTest {
    @Test fun quoteCannotBreakOut() {
        assertEquals("\"a\\\"b\\\\c\\n\\u003c/script>\\u0007\\u2028\"", Js.quote("a\"b\\c\n</script>\u0007\u2028"))
        assertTrue(Js.pill("x'); evil(); ('", true).contains("(\"x'); evil(); ('\", true)"))
    }

    /** rt-001308af7ada: Needs-you card text as inbox_format.structure writes it renders like chat, and HTML stays text. */
    @Test fun inboxCardMarkdownParsesLikeChat() {
        val b = Markdown.parse("Pick how to **ship** it.\n\n1. Build the `apk`\n2. Run [check](https://example.com/c)\n\n- one\n- <b>two</b>")
        val p = (b[0] as Markdown.Block.Paragraph).inline
        assertEquals("Pick how to ship it.", p.text)
        assertEquals(listOf(Markdown.Style.BOLD), p.spans.map { it.style })
        val one = b[1] as Markdown.Block.Item
        assertEquals("Build the apk", one.inline.text)
        assertEquals(listOf(Markdown.Style.CODE), one.inline.spans.map { it.style })
        val two = b[2] as Markdown.Block.Item
        assertEquals(Markdown.Style.LINK, two.inline.spans.single().style)
        assertEquals("https://example.com/c", two.inline.spans.single().url)
        val last = b.last() as Markdown.Block.Item
        assertEquals("<b>two</b>", last.inline.text)
        assertEquals(emptyList<Markdown.Span>(), last.inline.spans)
    }
}
