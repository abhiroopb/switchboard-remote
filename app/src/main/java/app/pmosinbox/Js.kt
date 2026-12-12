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
          var box = document.querySelector('textarea.rc-composer__box');
          if (!box) return 'no-composer';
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
          w.__sbTerm = term;
          w.__sbScroll = function(dir){
            var t = term();
            if (!t) return 'none';
            if (t.buffer.active.type === 'alternate') return 'alternate';
            t.scrollPages(dir);
            return 'ok';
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
            '.rc-attach__restore{right:calc(52px + var(--safe-right, 0px))!important}';
          (document.head || document.documentElement).appendChild(st);
          function want(){ try { return w.localStorage.getItem('sb.keysOpen') === '1'; } catch(e) { return false; } }
          function sync(){
            var t = term();
            if (t && t.options.scrollback < limit) t.options.scrollback = limit;
            var b = document.querySelector('.rc-bar__btn--keys');
            if (!b || b.dataset.sbSynced) return;
            b.dataset.sbSynced = '1';
            if ((b.getAttribute('aria-pressed') === 'true') !== want()) { w.__sbSyncing = true; b.click(); w.__sbSyncing = false; }
          }
          document.addEventListener('click', function(e){
            var b = e.target && e.target.closest ? e.target.closest('button') : null;
            if (!b) return;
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
            if (w.__sbScroll(dir) === 'ok') { e.preventDefault(); e.stopPropagation(); }
          }, true);
          new MutationObserver(sync).observe(document.documentElement, {childList: true, subtree: true});
          sync();
          return 'set';
        })($SCROLLBACK)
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

    /** A screen up (-1) or down (1) in the phone's view of the pane: "ok", "alternate" (a full-screen app) or "none". */
    fun wmuxScroll(dir: Int): String = "(window.__sbScroll ? window.__sbScroll(${if (dir < 0) -1 else 1}) : 'none')"

    /**
     * The phone page's own scripts as wmux ships them, with the terminal's 1,000-line limit raised to SCROLLBACK
     * (1.5.7). Only the literal `scrollback:1e3` option changes; anything else comes back unchanged, and null when the
     * limit is not there (a later wmux that changed it), so the page loads as wmux sent it.
     */
    fun raiseScrollback(source: String): String? =
        if (source.contains("scrollback:1e3")) source.replace("scrollback:1e3", "scrollback:${SCROLLBACK}") else null
}
