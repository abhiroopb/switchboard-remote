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

    /** 1.5.8: swipes reach wmux from anywhere in the pane, and a full-screen app gets Page Up and Page Down. */
    @Test fun swipesOnAFullScreenAppTypePageKeys() {
        val js = Js.wmuxSetup()
        // xterm's scroll box below the text follows the wrap's touch rule instead of letting the browser take the swipe.
        assertTrue(js.contains(".rc-term__wrap--pan *{touch-action:pan-x!important}"))
        assertTrue(js.contains(".rc-term__wrap:not(.rc-term__wrap--pan) *{touch-action:none!important}"))
        // wmux's own connection stays as the fallback, as its PgUp and PgDn buttons send them, never for a watch-only device.
        assertTrue(js.contains("p.client.request({t: 'key', s: p.s, nonce: nonce(), key: dir < 0 ? 'pageup' : 'pagedown'})"))
        assertTrue(js.contains("if (p.operator !== true) { pill('This device can only watch the pane', true); return; }"))
        // Finger down is Page Up; wmux's own key button is never doubled (its click stops here when the key is sent).
        assertTrue(js.contains("var dir = g.acc > 0 ? -1 : 1;"))
        assertTrue(js.contains("else if (w.__sbKey(dir) !== 'key') return;"))
        // At most one key per 120 ms (wmux allows 20 a second) and two pages of travel banked at most.
        assertTrue(js.contains("Date.now() - g.last >= 120"))
        assertTrue(js.contains("g.acc = Math.max(-2 * s, Math.min(2 * s, g.acc + d));"))
        // Travel wmux's own pan takes on a tall screen never counts toward a key, and a flick needs 48 px of the rest.
        assertTrue(js.contains("if (wmuxTakes(d)) return;\n") || js.contains("if (wmuxTakes(d)) return;"))
        assertTrue(js.contains("if (g.sent === 0 && Math.abs(g.free) >= 48)"))
        // Only fingers counted at touch-down end the gesture.
        assertTrue(js.contains("if (!g || e.pointerType !== 'touch' || !g.ids[e.pointerId]) return;"))
    }

    /** 1.5.9: every page key goes to the laptop through the app, which types it with wmux's own command. */
    @Test fun pageKeysGoThroughTheLaptop() {
        val js = Js.wmuxSetup()
        assertTrue(js.contains("var url = '/__switchboard/scroll?s=' + encodeURIComponent(p.s)"))
        assertTrue(js.contains("fetch(url, {method: 'POST', cache: 'no-store', credentials: 'omit'})"))
        // A normal screen scrolls the phone's copy; an unreachable laptop falls back to wmux's connection.
        assertTrue(js.contains("if (j.state === 'normal') { var t = term(); if (t) t.scrollPages(dir); return; }"))
        assertTrue(js.contains("if (j.state === 'unavailable') { viaSocket(p, dir, label); return; }"))
        // Keys go one at a time, and the menu and wmux's PgUp scroll the phone only while it has more to show.
        assertTrue(js.contains("keys = keys.then(function(){"))
        assertTrue(js.contains("if (canScroll(t, dir)) { t.scrollPages(dir); return 'ok'; }"))
        // A swipe asks when the phone's copy is full screen or has no history at all.
        assertTrue(js.contains("t.buffer.active.type === 'alternate' || t.buffer.active.baseY === 0"))
        assertTrue(js.contains("#sb-pill{"))
    }

    @Test fun wmuxsConnectionIsTriedOnlyWhenTheAskNeverArrived() {
        assertTrue(WmuxLogic.neverArrived(Api.Unpaired()))
        assertTrue(WmuxLogic.neverArrived(java.net.ConnectException("refused")))
        assertTrue(WmuxLogic.neverArrived(java.net.UnknownHostException("x")))
        assertTrue(!WmuxLogic.neverArrived(java.net.SocketTimeoutException("read")))
        assertTrue(!WmuxLogic.neverArrived(java.io.IOException("reset")))
        val js = Js.wmuxSetup()
        // The key queue can never stay rejected, a watch-only device types nothing, and at most 3 keys wait.
        assertTrue(js.contains(".catch(function(){ pill(label + ' did not go', true); })"))
        assertTrue(js.contains("if (p.operator !== true) { pill('This device can only watch the pane', true); return 'key'; }"))
        assertTrue(js.contains("if (waiting >= 3) return 'key';"))
        // wmux's own refusal shows as a red pill.
        assertTrue(js.contains("var ok = !x || x.ok !== false;"))
    }

    @Test fun onlyAPostNamingOnePaneAndOneDirectionIsAPageKey() {
        val s = "surf-0cdffb7c-3e26-444f-a962-1e7373d69bd5"
        assertEquals(s to "up", WmuxLogic.scrollAsk("POST", s, "up"))
        assertEquals(s to "down", WmuxLogic.scrollAsk("post", s, "down"))
        assertEquals(null, WmuxLogic.scrollAsk("GET", s, "up"))
        assertEquals(null, WmuxLogic.scrollAsk("POST", s, "left"))
        assertEquals(null, WmuxLogic.scrollAsk("POST", s + "x", "up"))
        assertEquals(null, WmuxLogic.scrollAsk("POST", "surf-x", "up"))
        assertEquals(null, WmuxLogic.scrollAsk("POST", null, "up"))
        assertEquals(null, WmuxLogic.scrollAsk(null, s, "up"))
    }

    // 1.7.0 (rt-dcb44fd9645b): "Open a pane in wmux first, then send." with the CoS pane open after a wmux restart.
    @Test fun aClosedKeysBarIsOpenedAndTheSendTriedAgain() {
        assertEquals(WmuxLogic.SendStep.Again(350), WmuxLogic.sendStep("retry", 1, false))
        assertEquals(WmuxLogic.SendStep.Again(350), WmuxLogic.sendStep("retry", 2, false))
        assertTrue(WmuxLogic.sendStep("retry", WmuxLogic.SEND_TRIES, false) is WmuxLogic.SendStep.GiveBack)
    }

    @Test fun aPaneWithNoComposerIsReboundOnceThenTheOwnerIsTold() {
        assertEquals(WmuxLogic.SendStep.Rebind, WmuxLogic.sendStep("unbound", 1, false))
        val after = WmuxLogic.sendStep("unbound", 2, true)
        assertTrue(after is WmuxLogic.SendStep.GiveBack)
        assertTrue((after as WmuxLogic.SendStep.GiveBack).message.contains("view-only"))
    }

    @Test fun theOtherAnswersKeepTheirMeaning() {
        assertEquals(WmuxLogic.SendStep.Confirm, WmuxLogic.sendStep("sent", 1, false))
        assertEquals(WmuxLogic.SendStep.GiveBack("Open a pane in wmux first, then send."), WmuxLogic.sendStep("no-composer", 1, false))
        assertTrue(WmuxLogic.sendStep("busy", 1, false) is WmuxLogic.SendStep.GiveBack)
        assertTrue(WmuxLogic.sendStep("", 1, false) is WmuxLogic.SendStep.GiveBack)
    }

    @Test fun reopenStopsOnlyWhenThePaneCannotBeFound() {
        assertNull(WmuxLogic.reopenGiveBack("opened"))
        assertNull(WmuxLogic.reopenGiveBack("waiting"))
        assertTrue(WmuxLogic.reopenGiveBack("missing")!!.contains("no longer"))
        assertTrue(WmuxLogic.reopenGiveBack("ambiguous")!!.contains("More than one"))
        assertTrue(WmuxLogic.reopenGiveBack("unknown")!!.contains("open the pane again"))
    }

    @Test fun theSendScriptOpensTheKeysBarWithoutSavingItAsTheOwnersChoice() {
        val js = Js.composeAndSend("hi")
        assertTrue(js.contains("w.__sbSyncing = true; keys.click(); w.__sbSyncing = false"))
        assertTrue(js.contains("return 'retry'"))
        assertTrue(js.contains("return 'unbound'"))
        assertTrue(Js.restoreKeys().contains("sb.keysOpen"))
        assertTrue(Js.wmuxReopen().contains("txt(b, '.rc-card__ws') === want.ws"))
        assertTrue(Js.wmuxRebind().contains("last.label === shown"))
    }
}
