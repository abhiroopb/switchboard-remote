package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.5.7 (rt-32c7f3a31907): the wmux tab's one composer and its full scrollback. */
class WmuxLogicTest {

    @Test fun textAloneIsUnchanged() {
        assertEquals("look at this", WmuxLogic.withImagePaths("look at this", emptyList()))
    }

    @Test fun imagePathsFollowTheText() {
        assertEquals("look at this\n\nImage: C:/u/a.jpg\nImage: C:/u/b.jpg",
            WmuxLogic.withImagePaths("look at this  ", listOf("C:/u/a.jpg", "C:/u/b.jpg")))
    }

    @Test fun imageWithNoText() {
        assertEquals("Image: C:/u/a.jpg", WmuxLogic.withImagePaths("", listOf("C:/u/a.jpg", " ")))
    }

    @Test fun onlyWmuxPhoneScriptsArePatched() {
        assertEquals("remote--VzXokSr.js", WmuxLogic.assetName("/assets/remote--VzXokSr.js"))
        assertEquals("remote-console-protocol-Cy6cIaMd.js", WmuxLogic.assetName("/assets/remote-console-protocol-Cy6cIaMd.js"))
        assertEquals("remote--VzXokSr.js", WmuxLogic.assetName("/remote/assets/remote--VzXokSr.js"))
        assertNull(WmuxLogic.assetName("/assets/index-D6wUXRBE.js"))
        assertNull(WmuxLogic.assetName("/assets/remote-QA471kvr.css"))
        assertNull(WmuxLogic.assetName("/assets/../secret/remote-x.js"))
        assertNull(WmuxLogic.assetName("/api/remote-x.js?x=1"))
        assertNull(WmuxLogic.assetName(null))
    }

    @Test fun scrollbackIsRaisedOnlyWhereWmuxSetIt() {
        val src = "let a=new r({disableStdin:!0,cols:80,rows:24,scrollback:1e3,cursorBlink:!1})"
        val out = WmuxLogic.run { Js.raiseScrollback(src) }!!
        assertTrue(out.contains("scrollback:${Js.SCROLLBACK},"))
        assertEquals(src.replace("scrollback:1e3", "scrollback:10000"), out)
        assertNull(Js.raiseScrollback("let a=new r({scrollback:5e3})"))
    }

    @Test fun setupScriptCarriesTheLimitAndHidesOnlyWmuxsTextRow() {
        val js = Js.wmuxSetup()
        assertTrue(js.endsWith("})(10000)"))
        assertTrue(js.contains(".rc-composer__row{display:none!important}"))
        assertTrue(!js.contains(".rc-composer{"))   // errors and confirm sheets stay visible
        assertTrue(js.contains("__reactFiber$"))
        assertEquals("(window.__sbScroll ? window.__sbScroll(-1) : 'none')", Js.wmuxScroll(-3))
        assertEquals("(window.__sbScroll ? window.__sbScroll(1) : 'none')", Js.wmuxScroll(2))
    }

    @Test fun onlyPatchedScriptsAreKept() {
        assertTrue(WmuxLogic.isPatched("a({scrollback:${Js.SCROLLBACK}})".toByteArray()))
        assertTrue(!WmuxLogic.isPatched("a({scrollback:1e3})".toByteArray()))
        assertTrue(!WmuxLogic.isPatched("a({scrollback:".toByteArray()))   // a cut-off copy
    }

    @Test fun javascriptResultsAreDecoded() {
        assertEquals("done", WmuxLogic.jsString("\"done\""))
        assertEquals("error:Too long \"x\"\nnow é", WmuxLogic.jsString("\"error:Too long \\\"x\\\"\\nnow \\u00e9\""))
        assertEquals("", WmuxLogic.jsString("null"))
        assertEquals("", WmuxLogic.jsString(null))
        assertEquals("", WmuxLogic.jsString("\"bad\\\""))
    }

    @Test fun sendRefusesWhileWmuxIsStillSendingAndWatchesForItsError() {
        val send = Js.composeAndSend("hi")
        assertTrue(send.indexOf("'busy'") in 0 until send.indexOf("set.call(box, t)"))   // checked before the box is touched
        val state = Js.composeState()
        assertTrue(state.contains(".rc-composer__error[role=\"alert\"]"))
        assertTrue(state.contains("'done'") && state.contains("'waiting'") && state.contains("'gone'"))
        assertTrue(Js.wmuxSetup().contains("> .rc-composer__row{display:flex!important}"))   // a late error shows wmux's row
    }

    @Test fun pageKeysMatchTheirTextBeforeTheTranslatedLabel() {
        val js = Js.wmuxSetup()
        assertTrue(js.indexOf("b.textContent, b.getAttribute('aria-label')") > 0)
    }
}
