/*
 * The wmux tab's pane script (Switchboard 1.9.5, rt-e87e75e00c7f), run after Js.wmuxSetup on every page load.
 *
 * Abhi, Tue Dec 22 2026 MYT: "In the Wmux worker within switchboard I cant take action like clicking enter" and "Is
 * there any way for Wmux to span/wrap and fit?"
 *
 *  - Keys: wmux's own key row, with 1, 2, 3 and Backspace added, laid out so every key shows. Each tap asks the app at
 *    /__switchboard/key, and the laptop types the key. wmux's own path needs a second tap within 1.5 seconds on a pane
 *    that waits on a prompt, and says so only in a small line.
 *  - Wrap: the pane's text drawn again over the terminal at a size that reads on a phone, wrapped to its width. wmux has
 *    no way to resize a terminal from the phone, so the terminal, the laptop's view and the worker are not touched.
 *    Tables, boxes and art keep their columns and scroll sideways. The Fit width button switches it.
 *  - The app is told which pane is open and whether it asks for a password, never what is on it.
 *
 * Everything drawn goes in as text nodes, never as HTML. The functions in `pure` touch no page and are tested by
 * scripts/test-wmux-pane.mjs.
 */
(function (w) {
  'use strict';

  // ---- pure ----------------------------------------------------------------------------------------------------
  var RULE = /^\s*[─━═▔▁_\-]{8,}\s*$/;
  var BOX = /[│┃┌┐└┘├┤┬┴┼╭╮╰╯║╔╗╚╝╠╣╦╩╬┏┓┗┛┣┫█▓▒░▄▀▌▐⛁⛶⛝⛀]/;
  var MARK = /^\s*(?:[●⏺✻✽✶✳✢·•◦▪‣*+\-☐☒☑✓✔✗✘⎿└❯>›]\s|\d{1,3}[.):]\s|[a-zA-Z][.)]\s|#{1,6}\s|\/[a-z])/;
  var URL_END = /https?:\/\/[^\s<>"']+$/;
  var KEYS = {
    'Esc': 'esc', '↑': 'up', '↓': 'down', '↵': 'enter', 'Tab': 'tab', '←': 'left', '→': 'right', '⇧Tab': 'shift-tab',
    '^C': 'ctrl-c', 'y': 'y', 'n': 'n', '^D': 'ctrl-d', '^L': 'ctrl-l', '^R': 'ctrl-r', 'Home': 'home', 'End': 'end',
    '⌫': 'backspace', '1': '1', '2': '2', '3': '3'
  };
  // The last line drawn, under any "Esc to cancel": the same rule as the laptop's phone_wmux.py.
  var SECRET = new RegExp('(?:pass(?:word|phrase|code)|\\bpin\\b|\\botp\\b|2fa|\\bmfa\\b|paste (?:the |your )?(?:\\w+ )?code)' +
    '[^\\n]{0,60}[:>❯›]\\s*[*•]*\\s*$' +
    '|(?:\\bcode\\b|\\bkey\\b|\\btoken\\b|secret|\\bhidden\\b|\\bagain\\b)[^\\n]{0,60}:\\s*[*•]*\\s*$|[\\[(]hidden[\\])]\\s*$' +
    '|^\\W*(?:enter |type )?(?:your |the )?(?:pin|password|passphrase|passcode)(?: for \\S+)?\\s*$', 'i');
  // A shell in a folder named after a password is no password prompt: the line opens with a path.
  var SHELL = /^(?:\([^)]*\) )?(?:PS )?(?:\S+@\S+[: ])?[^\w~\/\\]*(?:[a-z]:[\\/]|~|\/|\\\\).*[>❯›]\s*$/i;
  var FRAME = /^[\s─━╌╭╮╰╯┌┐└┘├┤]*$/, BORDER = /^[\s│┃|]+|[\s│┃|]+$/g;   // a box drawn around the prompt
  var HINT = /^\s*(?:esc|enter) to \w+/i;

  function indentOf(s) { return s.length - s.replace(/^\s+/, '').length; }

  function kindOf(s) {
    if (!s.trim()) return 'blank';
    if (RULE.test(s)) return 'rule';
    var gaps = s.trim().match(/\S {3,}(?=\S)/g);
    if (BOX.test(s) || (gaps && gaps.length >= 2)) return 'pre';
    return 'text';
  }

  // Where wrapped lines of this row start: after its bullet or number.
  function hangOf(s) {
    var m = MARK.exec(s);
    if (!m || /^\s*(?:#|\/)/.test(s)) return indentOf(s);
    return m[0].length;
  }

  // rows: [{text, soft}] with trailing blanks cut; soft = the terminal itself wrapped the row before into this one.
  // Returns blocks {kind, rows: [first..last], hang, glue: [separator before each row]}.
  function reflow(rows, cols) {
    var out = [], cur = null;
    for (var i = 0; i < rows.length; i++) {
      var s = rows[i].text, kind = kindOf(s), prev = i ? rows[i - 1].text : '';
      if (cur && cur.kind === 'text' && rows[i].soft && kind !== 'rule') { cur.rows.push(i); cur.glue.push(''); continue; }
      if (cur && cur.kind === 'text' && kind === 'text') {
        var body = s.trim(), first = body.split(/\s/)[0], full = prev.length + 1 + first.length > cols - 5;
        if (URL_END.test(prev) && prev.length >= cols - 4 && !MARK.test(s)) { cur.rows.push(i); cur.glue.push(''); continue; }
        if (full && !MARK.test(s) && Math.abs(indentOf(s) - cur.hang) <= 1) { cur.rows.push(i); cur.glue.push(' '); continue; }
      }
      if (cur && cur.kind === 'pre' && kind === 'pre') { cur.rows.push(i); cur.glue.push('\n'); continue; }
      cur = { kind: kind, rows: [i], hang: kind === 'text' ? hangOf(s) : 0, glue: [''] };
      out.push(cur);
    }
    return out;
  }

  // [{at, len, url}] for every web link in a line of text; trailing punctuation is not part of it.
  function linksIn(text) {
    var re = /https?:\/\/[^\s<>"'│|]+/g, m, out = [];
    while ((m = re.exec(text))) {
      var n = m[0].length;
      while (n && '.,;:!?)]}'.indexOf(m[0].charAt(n - 1)) >= 0) n--;   // a loop: a pattern took seconds on a long run of dots
      var u = m[0].slice(0, n);
      if (u.length > 10) out.push({ at: m.index, len: u.length, url: u });
    }
    return out;
  }

  function isSecret(rows) {
    for (var i = rows.length - 1; i >= 0; i--) {
      if (FRAME.test(rows[i].text)) continue;
      var last = rows[i].text.replace(BORDER, '');
      if (last && !HINT.test(last)) return !SHELL.test(last) && SECRET.test(last);
    }
    return false;
  }

  function color256(n) {
    if (n < 16) return null;
    if (n > 231) { var g = 8 + (n - 232) * 10; return 'rgb(' + g + ',' + g + ',' + g + ')'; }
    n -= 16;
    var f = function (v) { return v ? 55 + v * 40 : 0; };
    return 'rgb(' + f(Math.floor(n / 36)) + ',' + f(Math.floor(n / 6) % 6) + ',' + f(n % 6) + ')';
  }

  var pure = { kindOf: kindOf, hangOf: hangOf, reflow: reflow, linksIn: linksIn, isSecret: isSecret, color256: color256, KEYS: KEYS };
  if (typeof module !== 'undefined' && module.exports) { module.exports = pure; return; }

  // ---- the page ------------------------------------------------------------------------------------------------
  if (!w.__sbTerm || !w.__sbView || !w.__sbPill) return 'no-setup';
  if (w.__sbPane) { w.__sbPane.look(); return 'again'; }
  var LINES = 1200;   // of a shell's history kept in the wrapped view; the laptop's width has it all
  var NAMES = ['black', 'red', 'green', 'yellow', 'blue', 'magenta', 'cyan', 'white', 'brightBlack', 'brightRed',
    'brightGreen', 'brightYellow', 'brightBlue', 'brightMagenta', 'brightCyan', 'brightWhite'];
  var BASE = ['#2e3436', '#cc0000', '#4e9a06', '#c4a000', '#3465a4', '#75507b', '#06989a', '#d3d7cf', '#555753', '#ef2929',
    '#8ae234', '#fce94f', '#729fcf', '#ad7fa8', '#34e2e2', '#eeeeec'];

  function stored(k) { try { return w.localStorage.getItem(k); } catch (e) { return null; } }
  function store(k, v) { try { w.localStorage.setItem(k, v); } catch (e) { /* private storage off: the choice lasts this page */ } }
  var wrapOn = stored('sb.wrap') !== '0';

  function title() {
    var h = document.querySelector('h1.rc-attach__title');
    return h ? (h.textContent || '').trim().slice(0, 60) : '';
  }

  // --- keys
  var turn = Promise.resolve(), waiting = 0;
  function uid() {
    try { if (w.crypto && w.crypto.randomUUID) return w.crypto.randomUUID(); } catch (e) { /* older WebView */ }
    return 'sb-' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 12);
  }
  function press(key, label) {
    var p = w.__sbView();
    if (!p) { w.__sbPill('Open a pane first', true); return; }
    if (p.operator !== true) { w.__sbPill('This device can only watch the pane', true); return; }
    if (waiting >= 6) { w.__sbPill('The laptop is still typing the last keys', true); return; }
    var name = title();
    follow();
    waiting++;
    turn = turn.then(function () {
      return fetch('/__switchboard/key?s=' + encodeURIComponent(p.s) + '&key=' + encodeURIComponent(key) + '&id=' + uid(),
        { method: 'POST', cache: 'no-store' });
    }).then(function (r) { return r.json(); }).then(function (a) {
      if (a.state === 'sent') w.__sbPill(label + (name ? ' → ' + name : ''));
      else if (a.state !== 'confirm') w.__sbPill(a.text || label + ' did not go', true);   // the app asks for a confirm itself
    }, function () { w.__sbPill(label + ' did not go: the app did not answer', true); }).then(function () { waiting--; look(); });
  }
  document.addEventListener('click', function (e) {
    var b = e.target && e.target.closest ? e.target.closest('button') : null;
    if (!b) return;
    if (b.classList.contains('rc-bar__btn--text') && b.closest('.rc-attach')) {
      e.preventDefault(); e.stopPropagation();
      wrapOn = !wrapOn;
      store('sb.wrap', wrapOn ? '1' : '0');
      w.__sbPill(wrapOn ? 'Wrapped to this screen' : 'The laptop’s width');
      look();
      return;
    }
    if (!b.closest('.rc-keybar')) return;
    var label = (b.textContent || '').trim(), key = KEYS[label];
    if (!key) return;   // ⋯, PgUp and PgDn keep their own handling
    e.preventDefault(); e.stopPropagation();
    press(key, label === '↵' ? 'Enter' : label);
  }, true);

  // The first row of wmux's keys gets the four it lacks. React never changes this row's children, so they stay.
  function addKeys() {
    var row = document.querySelector('.rc-keybar__scroll');
    if (!row || row.dataset.sbKeys) return;
    row.dataset.sbKeys = '1';
    [['1', '1'], ['2', '2'], ['3', '3'], ['⌫', 'Backspace']].forEach(function (k) {
      var b = document.createElement('button');
      b.type = 'button';
      b.className = 'rc-key';
      b.textContent = k[0];
      b.setAttribute('aria-label', k[1]);
      row.appendChild(b);
    });
    var order = ['Esc', '1', '2', '3', 'y', 'n', '⇧Tab', '⌫', '^C', 'Tab', '←', '↑', '↓', '→', '↵'];
    Array.prototype.forEach.call(row.children, function (b) {
      var label = (b.textContent || '').trim();
      b.style.order = String(order.indexOf(label) + 1);
      if (label === '↵') b.classList.add('sb-enter');
    });
  }

  // --- the wrapped view
  var st = document.createElement('style');
  st.textContent =
    "@font-face{font-family:'SB Symbols';src:url('/__switchboard/symbols.woff2') format('woff2');" +
    'unicode-range:U+23E9-23FA,U+2714,U+2718,U+2722,U+2733,U+2736,U+273B,U+273D,U+276E-276F,U+26C0-26C1,U+26DD,U+25CF,U+25D0-25D3,U+2610-2612}' +
    '.rc-keybar__scroll{display:grid!important;grid-template-columns:repeat(8,minmax(0,1fr));padding-right:0!important;' +
    'overflow:visible!important;-webkit-mask-image:none!important;mask-image:none!important}' +
    '.rc-keybar__scroll .rc-key{min-width:0;padding:0;touch-action:manipulation}' +
    '.rc-keybar__scroll .sb-enter{grid-column:span 2;background:var(--accent);color:var(--accent-text);border-color:var(--accent)}' +
    '.rc-keybar__scroll .sb-enter{font-size:0}.rc-keybar__scroll .sb-enter::after{content:"Enter";font-size:15px}' +
    '.rc-key:active{filter:brightness(1.4)}' +
    '.rc-attach .rc-bar__btn--text{font-size:0!important}' +
    '.rc-attach .rc-bar__btn--text::after{content:attr(data-sb-label);font-size:14px}' +
    '#sb-wrap{position:absolute;inset:0;z-index:2;overflow-y:auto;overflow-x:hidden;background:var(--term-bg);' +
    "padding:6px 8px;font:14px/1.42 'SB Symbols',ui-monospace,Menlo,Consolas,'Droid Sans Mono',monospace;" +
    'overscroll-behavior:contain;touch-action:pan-y pinch-zoom;user-select:text;-webkit-user-select:text}' +
    '#sb-wrap[hidden]{display:none}' +
    '#sb-wrap .t{white-space:pre-wrap;overflow-wrap:anywhere}' +
    '#sb-wrap .p{white-space:pre;overflow-x:auto;touch-action:pan-x pan-y;scrollbar-width:none;line-height:1.25}' +
    '#sb-wrap .r{height:1px;margin:.7em 0;background:var(--border)}' +
    '#sb-wrap .b{height:.7em}' +
    '#sb-wrap a{color:var(--accent);text-decoration:underline}' +
    '.rc-term>.rc-term__overlay,.rc-term>.rc-term__pill{z-index:3}' +
    '.rc-term:has(#sb-wrap:not([hidden]))>.rc-term__hint{display:none}';
  (document.head || document.documentElement).appendChild(st);

  function css(t, cell, fg) {
    var th = t.options.theme || {}, n = fg ? cell.getFgColor() : cell.getBgColor();
    if (fg ? cell.isFgDefault() : cell.isBgDefault()) return null;
    if (fg ? cell.isFgRGB() : cell.isBgRGB()) return '#' + ('000000' + (n >>> 0).toString(16)).slice(-6);
    return n < 16 ? th[NAMES[n]] || BASE[n] : color256(n);
  }
  // One row as {text, soft, runs: [{at, text, style}]}; the cursor's cell is shown inverted.
  function readRow(t, buf, y, cell, cursorX) {
    var line = buf.getLine(y), runs = [], text = '', cur = null, th = t.options.theme || {};
    if (!line) return { text: '', soft: false, runs: [] };
    for (var x = 0; x < line.length; x++) {
      line.getCell(x, cell);
      if (cell.getWidth() === 0) continue;
      var ch = cell.getChars() || ' ', fg = css(t, cell, true), bg = css(t, cell, false);
      var inv = !!cell.isInverse() !== (x === cursorX);
      if (inv) { var f = fg; fg = bg || th.background || '#0d1117'; bg = f || th.foreground || '#e6edf3'; }
      var style = (fg ? 'color:' + fg + ';' : '') + (bg ? 'background:' + bg + ';' : '') + (cell.isBold() ? 'font-weight:700;' : '') +
        (cell.isDim() ? 'opacity:.65;' : '') + (cell.isItalic() ? 'font-style:italic;' : '') +
        (cell.isUnderline() ? 'text-decoration:underline;' : '');
      if (!cur || cur.style !== style) { cur = { at: text.length, text: '', style: style }; runs.push(cur); }
      cur.text += ch; text += ch;
    }
    // Trailing blanks with no color of their own go, so a short row never wraps on its padding.
    while (runs.length && /^\s*$/.test(runs[runs.length - 1].text) && runs[runs.length - 1].style.indexOf('background') < 0) runs.pop();
    var last = runs[runs.length - 1];
    if (last && last.style.indexOf('background') < 0) last.text = last.text.replace(/\s+$/, '');
    return { text: text.replace(/\s+$/, ''), soft: line.isWrapped, runs: runs };
  }
  function plain(parent, text, style) {
    var s = document.createElement('span');
    if (style) s.style.cssText = style;
    s.textContent = text;
    parent.appendChild(s);
  }
  // A printed link to wmux's own address stays text: it would open inside this page.
  function elsewhere(l) {
    try { return !w.location || new URL(l.url).origin !== w.location.origin; } catch (e) { return false; }
  }
  function build(block, rows, fg) {
    var el = document.createElement('div');
    if (block.kind === 'blank') { el.className = 'b'; return el; }
    if (block.kind === 'rule') { el.className = 'r'; return el; }
    el.className = block.kind === 'pre' ? 'p' : 't';
    if (fg) el.style.color = fg;
    // The runs of every row in one list, with the glue between rows and a continued row's own indent dropped.
    var parts = [], full = '';
    block.rows.forEach(function (r, i) {
      if (block.glue[i]) { parts.push({ text: block.glue[i], style: '' }); full += block.glue[i]; }
      var skip = block.kind === 'text' && !(rows[r].soft && i) ? indentOf(rows[r].text) : 0;
      rows[r].runs.forEach(function (run) {
        var cut = run.text.slice(Math.min(skip, run.text.length));
        skip -= run.text.length - cut.length;
        if (cut) { parts.push({ text: cut, style: run.style }); full += cut; }
      });
    });
    if (block.kind === 'text') {
      var first = indentOf(rows[block.rows[0]].text), pad = Math.min(block.hang, 6);
      el.style.paddingLeft = pad + 'ch';
      el.style.textIndent = (Math.min(first, 6) - pad) + 'ch';
    }
    var links = linksIn(full).filter(elsewhere), at = 0;
    parts.forEach(function (p) {
      var from = at, end = at + p.text.length, pos = from;
      links.forEach(function (l) {
        var a = Math.max(l.at, pos), b = Math.min(l.at + l.len, end);
        if (a >= b) return;
        if (a > pos) plain(el, full.slice(pos, a), p.style);
        var link = document.createElement('a');
        link.href = l.url;   // http or https only (linksIn); the app opens it outside this page
        link.rel = 'noreferrer noopener';
        link.textContent = full.slice(a, b);
        el.appendChild(link);
        pos = b;
      });
      if (pos < end) plain(el, full.slice(pos, end), p.style);
      at = end;
    });
    return el;
  }

  var box = null, keys = [], anchor = '', stuck = true, last = { s: '', name: '', secret: false }, hooked = null, timer = 0, turns = 0;
  function atEnd() { return !box || box.scrollHeight - box.scrollTop - box.clientHeight < 28; }
  // He stays at the end of the text through new output and the keyboard opening, until he scrolls away himself.
  function toEnd() { if (box && !box.hidden && stuck) box.scrollTop = box.scrollHeight; }
  function follow() { stuck = true; toEnd(); }
  function wipe() { if (box) box.textContent = ''; keys = []; }   // both together: blocks no key knows would stay for good
  // How many blocks at the top of the old text the new text no longer has (a shell's oldest lines), else 0. The first
  // block may have lost lines of its own; it is kept as drawn.
  function gone(next, fg) {
    if (next.length < 5 || keys[0] === next[0]) return 0;
    for (var d = 0; d + 3 < keys.length && d <= 400; d++) {
      if (keys[d + 1] !== next[1] || keys[d + 2] !== next[2] || keys[d + 3] !== next[3]) continue;
      var own = next[0].slice(next[0].indexOf('|') + 1);
      if (keys[d] !== next[0] && (own === fg || keys[d].slice(-own.length) !== own)) return 0;   // fg alone: a line now empty
      keys[d] = next[0];
      return d;
    }
    return 0;
  }
  function draw() {
    timer = 0;
    var t = w.__sbTerm(), host = document.querySelector('.rc-term'), p = w.__sbView();
    var btn = document.querySelector('.rc-attach .rc-bar__btn--text');
    if (btn && btn.dataset.sbLabel !== (wrapOn ? 'Wide' : 'Wrap')) {
      btn.dataset.sbLabel = wrapOn ? 'Wide' : 'Wrap';
      btn.setAttribute('aria-label', wrapOn ? 'Show the laptop’s width' : 'Wrap text to this screen');
    }
    addKeys();
    if (!t || !host || !p) { tell('', '', false); return; }
    if (t !== hooked) {
      hooked = t;
      t.onWriteParsed ? t.onWriteParsed(look) : t.onRender(look);
      if (t.onCursorMove) t.onCursorMove(look);
      var fam = String(t.options.fontFamily || 'monospace');
      if (fam.indexOf('SB Symbols') < 0) t.options.fontFamily = "'SB Symbols'," + fam;   // the symbols the phone lacks
      wipe(); anchor = 'bottom'; stuck = true;
    }
    if (!box || box.parentElement !== host) {
      box = document.createElement('div');
      box.id = 'sb-wrap';
      box.setAttribute('aria-label', 'Pane text');
      box.addEventListener('scroll', function () { stuck = atEnd(); }, { passive: true });
      if (w.ResizeObserver) new w.ResizeObserver(toEnd).observe(box);
      stuck = true;
      host.appendChild(box);
      keys = []; anchor = 'bottom';
    }
    var buf = t.buffer.active, full = buf.type === 'alternate', end = full ? t.rows : buf.baseY + t.rows;
    // Wide only needs the last screen, to know a password prompt.
    var from = !wrapOn ? Math.max(0, end - t.rows) : full ? 0 : Math.max(0, Math.floor((end - LINES) / 200) * 200), cell = buf.getNullCell ? buf.getNullCell() : null, rows = [];
    if (!cell) { box.hidden = true; return; }
    for (var y = from; y < end; y++) rows.push(readRow(t, buf, y, cell, y === buf.baseY + buf.cursorY ? buf.cursorX : -1));
    while (rows.length && !rows[rows.length - 1].text && !rows[rows.length - 1].runs.length) rows.pop();
    tell(p.s, title(), isSecret(rows));
    box.hidden = !wrapOn;
    if (!wrapOn) { wipe(); anchor = 'bottom'; return; }
    var fg = (t.options.theme || {}).foreground || '';
    var blocks = reflow(rows, t.cols), next = blocks.map(function (b) {
      return b.kind + b.hang + '|' + b.rows.map(function (r, i) {
        return b.glue[i] + rows[r].runs.map(function (x) { return x.style + '\u0001' + x.text; }).join('\u0002');
      }).join('\u0003') + fg;
    });
    // Only the blocks that changed are drawn again, so a selection or a sideways scroll elsewhere stays put.
    var a = 0, z = 0, off = full ? 0 : gone(next, fg);
    for (var d = 0; d < off; d++) box.removeChild(box.children[0]);
    if (off) keys = keys.slice(off);
    while (a < keys.length && a < next.length && keys[a] === next[a]) a++;
    while (z < keys.length - a && z < next.length - a && keys[keys.length - 1 - z] === next[next.length - 1 - z]) z++;
    for (var i = keys.length - z - 1; i >= a; i--) box.removeChild(box.children[i]);
    var before = box.children[a] || null;
    for (var j = a; j < next.length - z; j++) box.insertBefore(build(blocks[j], rows, fg), before);
    keys = next;
    // A page swipe moves the view only once the pane has turned the page, which changes most of its blocks. A swipe with
    // nothing to page, or a spinner's tick, moves nothing.
    if (anchor && next.length - a - z > next.length / 2) {
      if (anchor === 'top') { box.scrollTop = 0; stuck = atEnd(); } else follow();
      anchor = '';
    } else toEnd();
  }
  // PgUp and PgDn on a shell: its history is in the wrapped text, so that scrolls. True when handled here.
  function page(dir) {
    var t = w.__sbTerm();
    if (!box || box.hidden || !t || t.buffer.active.type === 'alternate' || t.buffer.active.baseY === 0) return false;
    if (dir < 0 && box.scrollTop <= 1) w.__sbPill('Older lines are in the Wide view');
    box.scrollTop += dir * box.clientHeight * 0.9;
    return true;
  }
  function look() { if (!timer) timer = setTimeout(draw, 60); }

  // Which pane is open, its name and whether it asks for a password: for the box's hint. Never the pane's text.
  function tell(s, name, secret) {
    if (s === last.s && name === last.name && secret === last.secret) return;
    last = { s: s, name: name, secret: secret };
    fetch('/__switchboard/pane?s=' + encodeURIComponent(s) + '&name=' + encodeURIComponent(name) + '&secret=' + (secret ? 1 : 0),
      { method: 'POST', cache: 'no-store' }).catch(function () { /* the app is closing */ });
  }

  function turnPage(dir, where) {
    anchor = where;
    var mine = ++turns;
    setTimeout(function () { if (mine === turns) anchor = ''; }, 2500);   // no page came: later output is no page
    w.__sbKey(dir);
  }
  // A swipe past the end of the wrapped text pages a full-screen app such as Claude Code, which keeps its own history.
  var g = null;
  document.addEventListener('touchstart', function (e) {
    g = box && !box.hidden && box.contains(e.target) && e.touches.length === 1 ?
      { y: e.touches[0].clientY, x: e.touches[0].clientX, top: box.scrollTop <= 48, end: atEnd() } : null;   // 48: less than a swipe left
  }, { passive: true, capture: true });
  document.addEventListener('touchend', function (e) {
    if (!g || !e.changedTouches.length) return;
    var dy = e.changedTouches[0].clientY - g.y, dx = e.changedTouches[0].clientX - g.x, was = g, t = w.__sbTerm();
    g = null;
    if (!t || Math.abs(dy) < 48 || Math.abs(dy) < Math.abs(dx) * 1.5) return;
    if (t.buffer.active.type !== 'alternate' && t.buffer.active.baseY > 0) return;   // its history is already here
    if (dy > 0 && was.top) turnPage(-1, 'bottom');
    else if (dy < 0 && was.end) turnPage(1, 'top');
  }, { passive: true, capture: true });

  w.__sbPane = {
    look: look,
    follow: follow,
    page: page,
    // For the app's Send: the open pane, or "" with none, and whether this device may type.
    state: function () {
      var p = w.__sbView();
      return JSON.stringify({ s: p ? p.s : '', operator: !!p && p.operator === true, name: title(), waiting: waiting });
    }
  };
  new MutationObserver(function (list) {
    for (var i = 0; i < list.length; i++) if (!box || !box.contains(list[i].target)) { look(); return; }
  }).observe(document.documentElement, { childList: true, subtree: true });
  look();
  return 'set';
})(typeof window === 'undefined' ? {} : window);
