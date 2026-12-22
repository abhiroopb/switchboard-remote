package app.pmosinbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.5.7 (rt-32c7f3a31907): the wmux tab's one composer and its full scrollback. */
class WmuxLogicTest {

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

    // 1.9.5 (rt-e87e75e00c7f): every key and message is typed by the laptop.
    private val surf = "surf-0cdffb7c-3e26-444f-a962-1e7373d69bd5"

    @Test fun onlyAPostNamingOnePaneAndOneRowKeyIsAKey() {
        for (k in listOf("enter", "esc", "tab", "shift-tab", "up", "down", "left", "right", "ctrl-c", "backspace", "1", "2", "3", "y", "n")) {
            assertEquals(WmuxLogic.KeyAsk(surf, k, "client-01"), WmuxLogic.keyAsk("POST", surf, k, "client-01"))
        }
        assertNull(WmuxLogic.keyAsk("GET", surf, "enter", "client-01"))
        assertNull(WmuxLogic.keyAsk("POST", surf, "x", "client-01"))
        assertNull(WmuxLogic.keyAsk("POST", surf, null, "client-01"))
        assertNull(WmuxLogic.keyAsk("POST", "cos", "enter", "client-01"))
        assertNull(WmuxLogic.keyAsk("POST", surf, "enter", "short"))
    }

    @Test fun theLaptopsAnswersKeepTheirMeaning() {
        fun json(state: String, text: String = "", vararg more: Pair<String, String>) = { k: String -> (mapOf("state" to state, "text" to text) + more)[k].orEmpty() }
        assertEquals(WmuxLogic.Sent.Ok, WmuxLogic.sent(200, json("sent")))
        assertEquals(WmuxLogic.Sent.Back("It has a draft."), WmuxLogic.sent(409, json("draft", "It has a draft.")))
        // The words may be in the pane: they never go back in the box, where a second Send would double them.
        assertEquals(WmuxLogic.Sent.InPane("Check it."), WmuxLogic.sent(202, json("unsure", "Check it.")))
        assertEquals(WmuxLogic.Sent.Back(WmuxLogic.OLD_SERVER), WmuxLogic.sent(404) { "" })
        val ask = WmuxLogic.sent(200, json("confirm", "It is working now.", "reason" to "stop", "title" to "Press Ctrl C in x?",
            "proof" to "ab", "yes" to "Press Ctrl C"))
        assertEquals(WmuxLogic.Sent.Ask("stop", "Press Ctrl C in x?", "It is working now.", "ab", "Press Ctrl C"), ask)
    }

    @Test fun aLostAnswerSaysWhetherItMayHaveGone() {
        assertTrue((WmuxLogic.lost(java.net.ConnectException("no")) as WmuxLogic.Sent.Back).message.contains("Nothing was typed"))
        assertTrue((WmuxLogic.lost(java.net.SocketTimeoutException("no")) as WmuxLogic.Sent.Back).message.contains("Check the pane"))
    }

    @Test fun theKeyRowIsOpenUntilHeClosesIt() {
        assertTrue(Js.wmuxSetup().contains("w.localStorage.getItem('sb.keysOpen') !== '0'"))
        assertTrue(Js.wmuxSetup().contains("w.__sbView = view; w.__sbPill = pill;"))
    }

    @Test fun aSendKeepsItsIdOnlyForTheSamePaneTextAndImages() {
        val kept = WmuxLogic.sendKey("surf-a", "yes", listOf("i1")) to "abc"
        assertEquals("abc", ChatLogic.clientIdFor(WmuxLogic.sendKey("surf-a", "yes", listOf("i1")), kept))
        for (other in listOf(WmuxLogic.sendKey("surf-b", "yes", listOf("i1")), WmuxLogic.sendKey("surf-a", "yes", emptyList()),
                             WmuxLogic.sendKey("surf-a", "no", listOf("i1")))) {
            assertTrue(ChatLogic.clientIdFor(other, kept) != "abc")
        }
    }

    @Test fun aFailedSendComesBackAboveNewWordsAndAPasswordNever() {
        assertEquals("first", WmuxLogic.afterFailure("first", " ", false))
        assertEquals("first\nsecond", WmuxLogic.afterFailure("first", "second", false))
        assertEquals("second", WmuxLogic.afterFailure("hunter2", "second", true))
        assertEquals("", WmuxLogic.afterFailure("hunter2", "", true))
    }
}
