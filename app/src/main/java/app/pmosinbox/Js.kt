package app.pmosinbox

/**
 * The script the wmux tab's compose bar runs in the wmux console page: it puts the phone's text into wmux's own
 * composer box (React's value setter plus an input event, so React sees it) and presses its send button, so the
 * text goes through wmux's own cleaning and bracketed paste to the focused pane. The text is passed as a JSON string
 * literal, so nothing in it can break out of the string. Pure Kotlin, unit-tested.
 */
object Js {
    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) {
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch == '<' -> sb.append("\\u003c")           // never closes a <script> context
                ch == ' ' || ch == ' ' || ch.code < 0x20 || ch.code in 0x7f..0x9f ->
                    sb.append(String.format("\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.append('"').toString()
    }

    /**
     * Returns "sent", "busy" (wmux's Send is disabled: the last send is still waiting for the laptop, or a confirm
     * sheet is open, so wmux would drop this one), "no-composer" or "no-send" to the evaluateJavascript callback.
     * "sent" only means the button was pressed: composeState says whether the laptop took it.
     */
    fun composeAndSend(text: String): String = """
        (function(t){
          var w = window;
          var box = document.querySelector('textarea.rc-composer__box');
          if (!box) {
            // wmux draws its composer only while its keys bar is open, and the app keeps that bar closed to match the
            // owner's choice (sb.keysOpen). On a fresh page, after a wmux restart, the bar starts closed and the box
            // is not there (1.7.0, rt-dcb44fd9645b: "Open a pane in wmux first, then send." with CoS open). Open it
            // for this send, without saving that as his choice; it closes again once the laptop takes the text.
            var keys = document.querySelector('.rc-bar__btn--keys');
            if (keys && keys.getAttribute('aria-pressed') !== 'true') {
              w.__sbSyncing = true; keys.click(); w.__sbSyncing = false; w.__sbKeysForSend = true;
              return 'retry';
            }
            // A pane is open but wmux gives it no composer: the pane id is stale (wmux restarted) or this phone is
            // view-only there.
            if (document.querySelector('h1.rc-attach__title')) return 'unbound';
            return 'no-composer';
          }
          var btn = document.querySelector('[class*="rc-composer__send"]');
          if (!btn) return 'no-send';
          if (btn.disabled && box.value !== '') return 'busy';
          var set = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
          set.call(box, t);
          box.dispatchEvent(new Event('input', {bubbles: true}));
          setTimeout(function(){ btn.click(); }, 60);
          return 'sent';
        })(${quote(text)})
    """.trimIndent()

    /**
     * After composeAndSend: "done" once wmux emptied its box (the laptop acknowledged the send; wmux clears the draft
     * only then), "error:<wmux's message>" when it shows a send error (too long, write failed, unconfirmed: wmux keeps
     * the draft), "waiting" meanwhile (or while its confirm sheet is open), "gone" when the composer left the page.
     */
    fun composeState(): String = """
        (function(){
          var err = document.querySelector('.rc-composer__error[role="alert"]');
          if (err) return 'error:' + (err.textContent || '').trim();
          var box = document.querySelector('textarea.rc-composer__box');
          if (!box) return 'gone';
          return box.value === '' ? 'done' : 'waiting';
        })()
    """.trimIndent()

    /** After a send that opened wmux's keys bar for its composer: closed again unless the owner keeps it open. */
    fun restoreKeys(): String = """
        (function(){
          var w = window;
          if (!w.__sbKeysForSend) return 'none';
          w.__sbKeysForSend = false;
          var open = false;
          try { open = w.localStorage.getItem('sb.keysOpen') === '1'; } catch(e) {}
          var keys = document.querySelector('.rc-bar__btn--keys');
          if (open || !keys || keys.getAttribute('aria-pressed') !== 'true') return 'kept';
          w.__sbSyncing = true; keys.click(); w.__sbSyncing = false;
          return 'closed';
        })()
    """.trimIndent()

    /**
     * Step one of a rebind (1.7.0): remember the pane this view shows (the card the owner last opened, when its label
     * is the header's and its workspace is known) and go back to wmux's list. "back", or "unknown" when that is not
     * certain.
     */
    fun wmuxRebind(): String = """
        (function(){
          var w = window, last = w.__sbLastPane || null;
          if (!last) { try { last = JSON.parse(w.sessionStorage.getItem('sb.lastPane') || 'null'); } catch(e) {} }
          var title = document.querySelector('h1.rc-attach__title');
          var shown = title ? (title.textContent || '').trim() : '';
          // Only the pane on screen, known by its label and workspace: the last card tapped counts only when its label
          // is the header's, and a workspace is required, so the text never goes to another pane with that name.
          var want = last && last.label && last.ws && last.label === shown ? last : null;
          if (!want) return 'unknown';
          w.__sbRebind = want;
          var back = document.querySelector('header.rc-bar > button.rc-bar__btn');
          if (title && back) back.click();
          return 'back';
        })()
    """.trimIndent()

    /** Step two: open the one card on wmux's list with that label and workspace. "opened", "waiting" (the list is not
     *  drawn yet), "missing" or "ambiguous". */
    fun wmuxReopen(): String = """
        (function(){
          var want = window.__sbRebind;
          if (!want) return 'missing';
          var cards = Array.prototype.slice.call(document.querySelectorAll('button.rc-card__open'));
          if (!cards.length) return 'waiting';
          function txt(b, sel){ var e = b.querySelector(sel); return e ? (e.textContent || '').trim() : ''; }
          var hit = cards.filter(function(b){
            return txt(b, '.rc-card__label') === want.label && txt(b, '.rc-card__ws') === want.ws;
          });
          if (hit.length !== 1) return hit.length ? 'ambiguous' : 'missing';
          hit[0].click();
          return 'opened';
        })()
    """.trimIndent()

    /** Empties wmux's hidden box (an edit, so wmux also drops its error), once the app has the text back. */
    fun composeClear(): String = """
        (function(){
          var box = document.querySelector('textarea.rc-composer__box');
          if (!box) return 'none';
          var set = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set;
          set.call(box, '');
          box.dispatchEvent(new Event('input', {bubbles: true}));
          return 'cleared';
        })()
    """.trimIndent()

    /**
     * Fills wmux's own pair form (the page a `#pair=` link opens) with this device's name and submits it, so a
     * pairing the laptop handed over (WmuxPairActivity) needs no typing. Returns "submitted", "no-form" (the page is
     * not on its pair step yet) or "busy".
     */
    fun pairSubmit(name: String): String = """
        (function(n){
          var form = document.querySelector('form.rc-full__panel');
          var input = form && form.querySelector('input.rc-field__input');
          if (!form || !input) return 'no-form';
          var btn = form.querySelector('button[type=submit]');
          if (!btn || btn.disabled) return 'busy';
          var set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
          set.call(input, n);
          input.dispatchEvent(new Event('input', {bubbles: true}));
          setTimeout(function(){ btn.click(); }, 80);
          return 'submitted';
        })(${quote(name)})
    """.trimIndent()
    /** The terminal's line limit the phone sets (1.5.7). wmux's laptop side keeps 10,000 lines and sends them all
     *  when a pane opens; its phone page kept only 1,000, so scrolling up "stops after a little bit". */
    const val SCROLLBACK = 10_000

    /**
     * wmux's phone page as one screen with Switchboard (1.5.7, rt-32c7f3a31907; Abhi, Dec 11 2026, with a screenshot
     * of this tab: one slim top row, one composer, the key row collapsible, full scrollback, Page Up and Down that
     * work). Run on every page load and every time the tab shows; it does its setup once per page.
     *
     *  - Style: wmux's own text box and Send row hide (the app's one composer fills and sends it, so wmux's errors and
     *    confirm sheets still show), and so does its bottom panel when nothing else is in it; the pane bar, and the
     *    full-screen restore button, leave room on the right for the app's menu button.
     *  - Key row: wmux's keyboard button keeps its last choice for the next pane, in this page's own storage, closed
     *    until Abhi opens it.
     *  - Page Up and Page Down in wmux's key row scroll the phone's view of the pane, a screen at a time. Only a
     *    full-screen app (the alternate screen) still gets the keys, as wmux meant.
     *  - The terminal keeps SCROLLBACK lines.
     *  - 1.5.8 (rt-9d789ac3ab49): a full-screen app such as Claude Code has no scrollback on the phone (it keeps its
     *    history itself), so a finger swipe on it types Page Up or Page Down into the pane, and so do the app menu's
     *    Page up and Page down. A shell or log pane still scrolls the phone's own view.
     *  - 1.5.9 (rt-7a003e78689b; Abhi on the Pixel, Dec 11 2026 ~11:30 PM PT: "I can't scroll up or down in the Wmux
     *    tab. Even if I click pg up and down"): the laptop's wmux logged no key at all from the Pixel on 1.5.8. Every
     *    Page Up and Page Down (swipe, the app menu, wmux's own PgUp and PgDn) now goes to the app at SCROLL_PATH, and
     *    the app asks the laptop to type it with wmux's own command, only into a pane on the full-screen screen.
     *    wmux's phone connection is the fallback when the laptop's server cannot be reached. A pill over the pane says
     *    each key that went ("▲ Page up") and why one did not. A swipe also asks when the phone's copy has no history
     *    at all, so a full-screen pane the phone shows as a normal screen still scrolls.
     *
     * The terminal object is found through React's own fiber links from the .xterm element (a hook ref holding an
     * object with scrollPages and buffer); when it cannot be found, every key goes to wmux as before.
     */
    fun wmuxSetup(): String = """
        (function(limit){
          var w = window;
          function term(){
            var el = document.querySelector('.xterm');
            for (var n = el, up = 0; n && up < 8; n = n.parentElement, up++) {
              var k = Object.keys(n).find(function(x){ return x.indexOf('__reactFiber$') === 0; });
              for (var f = k ? n[k] : null, d = 0; f && d < 40; f = f.return, d++) {
                for (var h = f.memoizedState, i = 0; h && typeof h === 'object' && i < 80; h = h.next, i++) {
                  var m = h.memoizedState, t = m && typeof m === 'object' ? m.current : null;
                  if (t && typeof t.scrollPages === 'function' && t.buffer && t.options) return t;
                }
              }
            }
            return null;
          }
          // wmux's terminal view's own props (its connection, the pane id, whether this device may type), found the
          // same way: the fiber whose props hold a client with request() and the pane's id.
          function view(){
            var el = document.querySelector('.xterm');
            for (var n = el, up = 0; n && up < 8; n = n.parentElement, up++) {
              var k = Object.keys(n).find(function(x){ return x.indexOf('__reactFiber$') === 0; });
              for (var f = k ? n[k] : null, d = 0; f && d < 40; f = f.return, d++) {
                var p = f.memoizedProps;
                if (p && typeof p === 'object' && p.client && typeof p.client.request === 'function' && typeof p.s === 'string') return p;
              }
            }
            return null;
          }
          function nonce(){
            try { if (w.crypto && w.crypto.randomUUID) return w.crypto.randomUUID(); } catch(e) {}
            return 'sb' + Date.now().toString(36) + Math.random().toString(36).slice(2, 10);
          }
          // One pill over the pane saying what a page key did (1.5.9): a short "▲ Page up", or why it did not go.
          function pill(text, bad){
            var el = document.getElementById('sb-pill');
            if (!el) {
              el = document.createElement('div');
              el.id = 'sb-pill';
              el.setAttribute('role', 'status');
              el.setAttribute('aria-live', 'polite');
              (document.body || document.documentElement).appendChild(el);
            }
            el.textContent = text;
            el.className = bad ? 'sb-bad' : '';
            el.style.opacity = '1';
            clearTimeout(w.__sbPillT);
            w.__sbPillT = setTimeout(function(){ el.style.opacity = '0'; }, bad ? 3000 : 900);
          }
          // wmux's own phone connection, as its PgUp and PgDn keys send them: the fallback when the laptop's server
          // cannot be reached. Never for a watch-only device (a viewer's key trips wmux).
          function viaSocket(p, dir, label){
            if (p.operator !== true) { pill('This device can only watch the pane', true); return; }
            var via = ' (through wmux: the laptop server did not answer)';
            try {
              var r = p.client.request({t: 'key', s: p.s, nonce: nonce(), key: dir < 0 ? 'pageup' : 'pagedown'});
              if (!r || !r.then) { pill(label + via); return; }
              r.then(function(x){
                var ok = !x || x.ok !== false;   // wmux answers {ok:false, code} when it refuses a key
                pill(ok ? label + via : label + ' did not go: wmux said ' + (x.code || 'no'), !ok);
              }, function(){ pill(label + ' did not go: wmux is not connected', true); });
            } catch(e) { pill(label + ' did not go: wmux is not connected', true); }
          }
          var keys = Promise.resolve(), waiting = 0;   // one key at a time, in order, at most 3 waiting
          // Page Up (-1) or Page Down (1) for the open pane, typed by the laptop (1.5.9). The app answers SCROLL_PATH
          // (WmuxTab); the laptop types the key only into a pane on the full-screen screen and says "normal" for any
          // other, which the phone then scrolls itself. A watch-only device types nothing, as wmux rules. Returns at
          // once: 'key' (handled, the pill says how), or 'none' with no pane open.
          w.__sbKey = function(dir){
            var p = view();
            if (!p) return 'none';
            if (p.operator !== true) { pill('This device can only watch the pane', true); return 'key'; }
            if (waiting >= 3) return 'key';   // a long swipe while the laptop is slow: never type pages late
            waiting++;
            var label = (dir < 0 ? '▲ Page up' : '▼ Page down');
            var url = '$SCROLL_PATH?s=' + encodeURIComponent(p.s) + '&dir=' + (dir < 0 ? 'up' : 'down');
            keys = keys.then(function(){
              return fetch(url, {method: 'POST', cache: 'no-store', credentials: 'omit'})
                .then(function(r){ return r.json(); })
                .then(function(j){
                  if (j.state === 'sent') { pill(label); return; }
                  if (j.state === 'normal') { var t = term(); if (t) t.scrollPages(dir); return; }
                  if (j.state === 'unavailable') { viaSocket(p, dir, label); return; }
                  pill(label + ' did not go: ' + (j.text || 'the laptop said no'), true);
                }, function(){ pill(label + ' did not go: the app did not answer', true); });
            }).catch(function(){ pill(label + ' did not go', true); })
              .then(function(){ waiting--; });
            return 'key';
          };
          w.__sbTerm = term;
          // True when the phone's own copy has more to show that way.
          function canScroll(t, dir){
            var b = t.buffer.active;
            return b.type !== 'alternate' && (dir < 0 ? b.viewportY > 0 : b.viewportY < b.baseY);
          }
          w.__sbScroll = function(dir){
            var t = term();
            if (!t) return 'none';
            if (canScroll(t, dir)) { t.scrollPages(dir); return 'ok'; }
            return w.__sbKey(dir);
          };
          var t0 = term();
          if (t0 && t0.options.scrollback < limit) t0.options.scrollback = limit;
          if (w.__sbSetup) return 'again';
          w.__sbSetup = true;
          var st = document.createElement('style');
          st.id = 'sb-style';
          st.textContent = '.rc-composer__row{display:none!important}' +
            '.rc-composer:has(> .rc-composer__error[role="alert"]) > .rc-composer__row{display:flex!important}' +
            '.rc-attach__stack:has(> .rc-composer:only-child > .rc-composer__row:only-child){display:none!important}' +
            '.rc-bar{padding-right:48px!important;box-sizing:border-box}' +
            '.rc-attach__restore{right:calc(52px + var(--safe-right, 0px))!important}' +
            // xterm's own scroll box under the text (.xterm-viewport) is a scroll container with touch-action auto,
            // so wmux's touch rule on the wrap stopped at it and the browser took every swipe that started below the
            // last line, before wmux's swipe code saw it (1.5.8). Inside the wrap, every element follows the wrap.
            '.rc-term__wrap--pan *{touch-action:pan-x!important}' +
            '.rc-term__wrap:not(.rc-term__wrap--pan) *{touch-action:none!important}' +
            '#sb-pill{position:fixed;left:50%;top:72px;transform:translateX(-50%);z-index:2147483000;padding:6px 14px;' +
            'border-radius:16px;background:rgba(32,33,36,.9);color:#fff;font:600 14px/1.3 system-ui,sans-serif;' +
            'max-width:80vw;text-align:center;pointer-events:none;opacity:0;transition:opacity .2s}' +
            '#sb-pill.sb-bad{background:rgba(179,38,30,.94)}' +
            // wmux's own gear in its list header (1.9.0): a second Settings beside the app's. Its theme and language
            // open from the app's Settings, wmux settings (wmuxOpenSettings); text size and Forget have the app's own.
            '.rc-bar > .rc-bar__btn.sb-gear{display:none!important}';
          (document.head || document.documentElement).appendChild(st);
          function want(){ try { return w.localStorage.getItem('sb.keysOpen') === '1'; } catch(e) { return false; } }
          function sync(){
            var t = term();
            if (t && t.options.scrollback < limit) t.options.scrollback = limit;
            var bs = document.querySelectorAll('.rc-bar > .rc-bar__btn:not(.sb-gear)');
            for (var i = 0; i < bs.length; i++) if ((bs[i].textContent || '').trim() === '\u2699') bs[i].classList.add('sb-gear');
            var b = document.querySelector('.rc-bar__btn--keys');
            if (!b || b.dataset.sbSynced) return;
            b.dataset.sbSynced = '1';
            if ((b.getAttribute('aria-pressed') === 'true') !== want()) { w.__sbSyncing = true; b.click(); w.__sbSyncing = false; }
          }
          document.addEventListener('click', function(e){
            var b = e.target && e.target.closest ? e.target.closest('button') : null;
            if (!b) return;
            if (b.classList.contains('rc-card__open')) {   // the pane the owner opened, for a rebind (1.7.0)
              var lab = b.querySelector('.rc-card__label'), ws = b.querySelector('.rc-card__ws');
              w.__sbLastPane = {label: lab ? (lab.textContent || '').trim() : '', ws: ws ? (ws.textContent || '').trim() : ''};
              try { w.sessionStorage.setItem('sb.lastPane', JSON.stringify(w.__sbLastPane)); } catch(x) {}
              return;
            }
            if (b.classList.contains('rc-bar__btn--keys') && !w.__sbSyncing) {
              var open = b.getAttribute('aria-pressed') !== 'true';
              try { w.localStorage.setItem('sb.keysOpen', open ? '1' : '0'); } catch(x) {}
              return;
            }
            if (!b.closest('.rc-keybar')) return;
            // The key's own text first (PgUp, PgDn in every language), then its label (translated by wmux).
            var dir = 0;
            [b.textContent, b.getAttribute('aria-label')].some(function(s){
              var label = (s || '').replace(/\s+/g, '').toLowerCase();
              dir = /^(pgup|pageup)/.test(label) ? -1 : /^(pgdn|pgdown|pagedown)/.test(label) ? 1 : 0;
              return dir !== 0;
            });
            if (!dir) return;
            // The phone's own copy scrolls while it has more to show; otherwise the laptop types the key (1.5.9).
            var tk = term();
            if (!tk) return;   // no terminal found: wmux sends its own key, as before
            if (canScroll(tk, dir)) tk.scrollPages(dir);
            else if (w.__sbKey(dir) !== 'key') return;
            e.preventDefault(); e.stopPropagation();
          }, true);
          // Finger swipes on a full-screen app (1.5.8; Abhi, Dec 11 2026: "I can't seem to scroll on Wmux though").
          // Claude Code runs on the terminal's alternate screen, which has no scrollback, so wmux's own swipe has
          // nothing to scroll. A vertical swipe there types Page Up (finger down) or Page Down (finger up) into the
          // pane, one per `step` of finger travel (a third of the terminal's height), at most one per 120 ms; a short
          // flick (48 px or more) still gives one page, and a page held back by the 120 ms limit goes out on lift.
          // A second finger (pinch) or a sideways start leaves the gesture to wmux, and while wmux still has part of
          // a tall screen to show, its own pan takes the travel and no key is typed for it.
          var g = null;
          function wrapOf(el){ return el && el.closest ? el.closest('.rc-term__wrap') : null; }
          // A full-screen app, or a phone copy with no history at all (the laptop then says which it is, 1.5.9).
          function alt(){ var t = term(); return !!t && (t.buffer.active.type === 'alternate' || t.buffer.active.baseY === 0); }
          function step(){ return Math.max(60, (g && g.wr ? g.wr.clientHeight : 600) / 3); }
          function page(dir){ g.last = Date.now(); g.sent++; w.__sbKey(dir); }
          // True when wmux's own pan still has room to move a tall screen this way (finger down: d > 0).
          function wmuxTakes(d){
            var wr = g.wr, room = wr.scrollHeight - wr.clientHeight;
            return room > 1 && ((d > 0 && wr.scrollTop > 0) || (d < 0 && wr.scrollTop < room - 1));
          }
          document.addEventListener('pointerdown', function(e){
            if (e.pointerType !== 'touch') return;
            var wr = wrapOf(e.target);
            if (!wr) return;
            if (g && Date.now() - g.seen > 1500) g = null;   // a lift the page never saw
            if (g) { g.off = true; g.ids[e.pointerId] = 1; g.fingers++; g.seen = Date.now(); return; }
            var ids = {}; ids[e.pointerId] = 1;
            g = {seen: Date.now(), id: e.pointerId, ids: ids, fingers: 1, x: e.clientX, y: e.clientY, ly: e.clientY,
                 acc: 0, free: 0, on: false, off: false, alt: alt(), wr: wr, last: 0, sent: 0};
          }, true);
          document.addEventListener('pointermove', function(e){
            if (!g || e.pointerId !== g.id) return;
            g.seen = Date.now();
            if (g.off) return;
            if (!g.alt) { g.off = true; return; }
            if (!g.on) {
              var dx = e.clientX - g.x, dy = e.clientY - g.y;
              if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
              if (Math.abs(dy) <= Math.abs(dx)) { g.off = true; return; }
              g.on = true; g.ly = e.clientY;
              if (!wmuxTakes(dy)) g.free = dy;   // the start travel counts toward a flick, unless wmux panned it
              return;
            }
            var d = e.clientY - g.ly;
            g.ly = e.clientY;
            if (wmuxTakes(d)) return;
            g.free += d;
            var s = step();
            g.acc = Math.max(-2 * s, Math.min(2 * s, g.acc + d));
            if (Math.abs(g.acc) >= s && Date.now() - g.last >= 120) {
              var dir = g.acc > 0 ? -1 : 1;
              g.acc -= dir < 0 ? s : -s;
              page(dir);
            }
          }, true);
          function lift(e){
            if (!g || e.pointerType !== 'touch' || !g.ids[e.pointerId]) return;
            delete g.ids[e.pointerId];
            if (e.pointerId === g.id) {
              var s = step();
              if (e.type === 'pointerup' && g.on && !g.off && alt()) {
                if (g.sent === 0 && Math.abs(g.free) >= 48) page(g.free > 0 ? -1 : 1);   // a quick flick
                else if (Math.abs(g.acc) >= s) page(g.acc > 0 ? -1 : 1);               // a page held back by the limit
              }
              g.off = true; g.id = -1;
            }
            if (--g.fingers <= 0) g = null;
          }
          document.addEventListener('pointerup', lift, true);
          document.addEventListener('pointercancel', lift, true);
          new MutationObserver(sync).observe(document.documentElement, {childList: true, subtree: true});
          sync();
          return 'set';
        })($SCROLLBACK)
    """.trimIndent()

    /** wmux's own settings (its hidden gear, 1.9.0), for Settings, wmux settings: "ok" opened, "back" leaving an open pane
     *  for wmux's list first (the gear is pressed when it shows, within 3 s), or "none" with no wmux header yet. */
    fun wmuxOpenSettings(): String = """
        (function(){
          function gear(){
            var bs = document.querySelectorAll('.rc-bar > .rc-bar__btn');
            for (var i = 0; i < bs.length; i++) if ((bs[i].textContent || '').trim() === '\u2699') return bs[i];
            return null;
          }
          var g = gear();
          if (g) { g.click(); return 'ok'; }
          var back = document.querySelector('.rc-bar > .rc-bar__btn:first-child');
          if (!back) return 'none';
          back.click();
          var n = 0, t = setInterval(function(){
            var g2 = gear();
            if (g2 || ++n >= 30) { clearInterval(t); if (g2) g2.click(); }
          }, 100);
          return 'back';
        })()
    """.trimIndent()

    /** wmux's own keyboard button in its pane bar, pressed for the app's keys button. Returns "on", "off" or "none". */
    fun wmuxToggleKeys(): String = """
        (function(){
          var b = document.querySelector('.rc-bar__btn--keys');
          if (!b) return 'none';
          b.click();
          return b.getAttribute('aria-pressed') === 'true' ? 'off' : 'on';
        })()
    """.trimIndent()

    /** A screen up (-1) or down (1): "ok" (the phone's view scrolled), "key" (Page Up or Page Down on its way to the
     *  pane; the page's pill says how it went, 1.5.9) or "none" (no pane open). */
    /** Where the page asks the app for a Page Up or Page Down (1.5.9); WmuxTab answers it and never lets it out. */
    const val SCROLL_PATH = "/__switchboard/scroll"

    fun wmuxScroll(dir: Int): String = "(window.__sbScroll ? window.__sbScroll(${if (dir < 0) -1 else 1}) : 'none')"

    /**
     * The phone page's own scripts as wmux ships them, with the terminal's 1,000-line limit raised to SCROLLBACK
     * (1.5.7). Only the literal `scrollback:1e3` option changes; anything else comes back unchanged, and null when the
     * limit is not there (a later wmux that changed it), so the page loads as wmux sent it.
     */
    fun raiseScrollback(source: String): String? =
        if (source.contains("scrollback:1e3")) source.replace("scrollback:1e3", "scrollback:${SCROLLBACK}") else null
}
