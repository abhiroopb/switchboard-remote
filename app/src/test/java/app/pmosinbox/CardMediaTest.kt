package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A card's pictures (1.9.3, rt-4b4b0b517dfa): only the laptop's own pages, each under its option. */
class CardMediaTest {
    private val view = "/view?ref=workstreams%2Fdemo%2Fmockups%2F1-today.png"
    private val file = "/file?ref=workstreams%2Fdemo%2Fmockups%2F1-today.png"

    @Test fun keepsThePicturesOwnPageAndThumbnail() {
        val m = CardMedia.keep("a", "1 today", view, file)!!
        assertEquals(CardMedia.Media("a", "1 today", view, file), m)
    }

    @Test fun dropsLinksTheAppMayNotOpenOrFetch() {
        assertNull(CardMedia.keep("a", "x", "javascript:alert(1)", ""))
        assertNull(CardMedia.keep("a", "x", "http://example.com/x", ""))
        assertNull(CardMedia.keep("a", "x", "/api/inbox/answer?letter=a", ""))
        assertNull(CardMedia.keep("a", "x", "/view?ref=a b.png", ""))
        assertNull(CardMedia.keep("zz", "x", view, file))
        assertNull(CardMedia.keep("k", "x", view, file))
    }

    @Test fun aThumbnailOnlyForTheSameLaptopFile() {
        assertEquals("", CardMedia.keep("a", "x", view, "/file?ref=other.png")!!.thumb)
        assertEquals("", CardMedia.keep("a", "x", view, "https://example.com/x.png")!!.thumb)
        assertEquals("", CardMedia.keep("", "Figma", "https://www.figma.com/file/abc", file)!!.thumb)
    }

    @Test fun picturesGoUnderTheirOptionAndTheCardsOwnApart() {
        val all = listOf(CardMedia.keep("a", "1", view, file)!!, CardMedia.keep("b", "2", view, file)!!,
            CardMedia.keep("", "All", view, file)!!, CardMedia.keep("A", "3", view, file)!!)
        assertEquals(listOf("1", "3"), CardMedia.forOption(all, "a").map { it.label })
        assertEquals(listOf("All"), CardMedia.cardLevel(all).map { it.label })
    }

    @Test fun labelsAreOneShortLine() {
        assertEquals("a b", CardMedia.keep("a", "  a\n b ", view, file)!!.label)
        assertEquals("Open", CardMedia.keep("a", "", view, file)!!.label)
        assertEquals(48, CardMedia.keep("a", "x".repeat(80), view, file)!!.label.length)
    }

    @Test fun thumbnailsDecodeDownsampled() {
        assertEquals(8, CardMedia.sampleSize(2400, 1080, 112))
        assertEquals(1, CardMedia.sampleSize(100, 100, 112))
        assertEquals(1, CardMedia.sampleSize(0, 0, 112))
        assertEquals(32, CardMedia.sampleSize(112, 20000, 112))   // long and thin: the long side bounds it too
    }
}
