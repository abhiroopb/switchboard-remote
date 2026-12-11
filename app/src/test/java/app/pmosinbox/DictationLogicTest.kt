package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** rt-001308af7ada: dictation appends to the box and partials replace only the dictated span. */
class DictationLogicTest {

    @Test fun separatorOnlyWhenNeeded() {
        assertEquals("", DictationLogic.separator(""))
        assertEquals("", DictationLogic.separator("hello "))
        assertEquals("", DictationLogic.separator("hello\n"))
        assertEquals(" ", DictationLogic.separator("hello"))
    }

    @Test fun spanIsEmptyUntilThereAreWords() {
        assertEquals("", DictationLogic.spanText(" ", "  "))
        assertEquals(" ship it", DictationLogic.spanText(" ", " ship it "))
    }

    @Test fun partialsReplaceOnlyTheDictatedSpan() {
        val base = "Reply:"
        val sep = DictationLogic.separator(base)
        var text = base
        var len = 0
        for (p in listOf("go", "go ahead", "go ahead with b")) {
            val span = DictationLogic.spanText(sep, p)
            text = DictationLogic.replaceSpan(text, base.length, len, span)
            len = span.length
        }
        assertEquals("Reply: go ahead with b", text)
    }

    @Test fun anEditedBoxIsClampedNotCrashed() {
        // The owner deleted text while dictating: the span start is past the end now.
        assertEquals("ab xyz", DictationLogic.replaceSpan("ab", 10, 5, " xyz"))
        assertEquals(2 to 2, DictationLogic.clamp(2, 10, 5))
        assertEquals(0 to 0, DictationLogic.clamp(0, -3, 4))
    }

    @Test fun errorsReadPlainly() {
        assertEquals(DictationLogic.NO_PACK, DictationLogic.message(13, online = true))
        assertEquals(DictationLogic.NO_PACK, DictationLogic.message(12, online = true))
        assertEquals(DictationLogic.NO_PACK, DictationLogic.message(2, online = false))
        assertEquals(DictationLogic.LOST, DictationLogic.message(2, online = true))
        assertEquals(DictationLogic.BUSY, DictationLogic.message(8, online = true))
        assertEquals(DictationLogic.NO_MATCH, DictationLogic.message(7, online = true))
        assertEquals(DictationLogic.NO_MATCH, DictationLogic.message(6, online = true))
        assertEquals(DictationLogic.PERMISSION, DictationLogic.message(9, online = true))
        assertTrue(DictationLogic.message(99, online = true).contains("error 99"))
    }

    @Test fun onlyMissingLanguageFallsBackToTheDefaultRecognizer() {
        assertTrue(DictationLogic.tryDefault(13))
        assertTrue(DictationLogic.tryDefault(12))
        assertFalse(DictationLogic.tryDefault(7))
    }

    @Test fun noMatchAfterWordsSaysNothing() {
        assertEquals(null, DictationLogic.errorLine(7, true, 5))
        assertEquals(null, DictationLogic.errorLine(6, true, 1))
        assertEquals(DictationLogic.NO_MATCH, DictationLogic.errorLine(7, true, 0))
        assertEquals(DictationLogic.BUSY, DictationLogic.errorLine(8, true, 5))
    }

    @Test fun settingsOnlyWhenAndroidWillNotAskAgain() {
        val a = DictationLogic::afterAsk
        assertEquals(DictationLogic.Asked.GRANTED, a(true, false, false, true))
        // First prompt: "Don't allow" leaves a rationale; Back or a tap outside leaves none. Neither is final.
        assertEquals(DictationLogic.Asked.DENIED, a(false, false, true, false))
        assertEquals(DictationLogic.Asked.DENIED, a(false, false, false, false))
        assertEquals(DictationLogic.Asked.DENIED, a(null, false, false, false))
        // Second refusal: the rationale goes away, Android will not ask again.
        assertEquals(DictationLogic.Asked.SETTINGS, a(false, true, false, false))
        // Dismissing a second prompt keeps the rationale.
        assertEquals(DictationLogic.Asked.DENIED, a(false, true, true, false))
        // Later taps: Android answers no at once, known final.
        assertEquals(DictationLogic.Asked.SETTINGS, a(false, false, false, true))
    }

    @Test fun deniedForGoodNeverGoesStale() {
        val d = DictationLogic::deniedForGoodAfter
        assertTrue(d(DictationLogic.Asked.SETTINGS, false, false))
        assertFalse(d(DictationLogic.Asked.GRANTED, false, true))
        // "Ask every time" in Settings or Android's own reset: a rationale again, so the next dismiss is not final.
        assertFalse(d(DictationLogic.Asked.DENIED, true, true))
        assertEquals(DictationLogic.Asked.DENIED, DictationLogic.afterAsk(false, false, false, d(DictationLogic.Asked.DENIED, true, true)))
        assertTrue(d(DictationLogic.Asked.DENIED, false, true))
        assertFalse(d(DictationLogic.Asked.DENIED, false, false))
    }
}
