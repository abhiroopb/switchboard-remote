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

    // 1.8.0 (rt-9294da759418): the laptop's Whisper.

    @Test fun laptopWordsLandAtTheEnd() {
        assertEquals("Hello world", DictationLogic.appended("", "  Hello world "))
        assertEquals("Reply: ship it", DictationLogic.appended("Reply:", "ship it"))
        assertEquals("Reply: ship it", DictationLogic.appended("Reply: ", "ship it"))
        assertEquals("Reply:", DictationLogic.appended("Reply:", "   "))
    }

    @Test fun recordingClock() {
        assertEquals("0:00", DictationLogic.clock(0))
        assertEquals("0:07", DictationLogic.clock(7_900))
        assertEquals("1:05", DictationLogic.clock(65_000))
        assertEquals("5:00", DictationLogic.clock(DictationLogic.MAX_RECORD_MS.toLong()))
        assertEquals("0:00", DictationLogic.clock(-5))
        assertEquals("Recording 0:12. Tap the mic when you're done.", DictationLogic.recordingLine(12_000))
    }

    @Test fun laptopOutcomes() {
        assertEquals(DictationLogic.Outcome.TEXT, DictationLogic.outcome(200))
        assertEquals(DictationLogic.Outcome.PHONE_INSTEAD, DictationLogic.outcome(404))   // laptop on protocol 12
        assertEquals(DictationLogic.Outcome.PHONE_INSTEAD, DictationLogic.outcome(503))   // off or not set up
        assertEquals(DictationLogic.Outcome.RETRY, DictationLogic.outcome(429))
        assertEquals(DictationLogic.Outcome.RETRY, DictationLogic.outcome(500))
        assertEquals(DictationLogic.Outcome.SHOW, DictationLogic.outcome(403))
        assertEquals(DictationLogic.Outcome.SHOW, DictationLogic.outcome(413))
        assertEquals(DictationLogic.Outcome.SHOW, DictationLogic.outcome(422))
    }

    @Test fun laptopLinesPreferTheLaptopsSentence() {
        assertEquals("That recording is longer than 5 minutes.",
            DictationLogic.laptopLine(422, "  That recording is\nlonger than 5 minutes. "))
        assertTrue(DictationLogic.laptopLine(422, "x".repeat(500)).length <= 200)
        assertTrue(DictationLogic.laptopLine(404, null).contains("Hold the mic"))
        assertTrue(DictationLogic.laptopLine(413, "").contains("too long"))
        assertTrue(DictationLogic.laptopLine(500, null).contains("HTTP 500"))
    }

    @Test fun warmRefusalSwitchesOnlyRightAfterTheTap() {
        assertTrue(DictationLogic.phoneInsteadAfterWarm(null, 1_000))      // no answer: laptop unreachable
        assertTrue(DictationLogic.phoneInsteadAfterWarm(404, 800))
        assertTrue(DictationLogic.phoneInsteadAfterWarm(503, 4_900))
        assertFalse(DictationLogic.phoneInsteadAfterWarm(200, 500))
        assertFalse(DictationLogic.phoneInsteadAfterWarm(429, 500))       // busy: the upload waits its turn
        assertFalse(DictationLogic.phoneInsteadAfterWarm(null, 6_000))     // he's been talking: keep the recording
    }
}
