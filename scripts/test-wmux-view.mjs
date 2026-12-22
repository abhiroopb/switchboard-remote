// Runs the real wmux-pane.js (1.9.5) against a small invented page and terminal. Run: node scripts/test-wmux-view.mjs
// Wrong versions these catch: old text left under the new after Wide and Wrap (he would answer a prompt that is gone),
// a view that jumps when a swipe had nothing to page, and a long shell drawn afresh on every line.
import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';

const src = fs.readFileSync(new URL('../app/src/main/assets/wmux-pane.js', import.meta.url), 'utf8');
let made = 0, n = 0;
const test = (name, fn) => { fn(); n++; console.log('ok', name); };
class El {
  constructor(tag) { this.tag = tag; this.children = []; this.parentElement = null; this.style = {}; this.dataset = {}; this.hidden = false; this.className = ''; this.on = {}; this._t = ''; this.sets = []; this._st = 0; this.clientHeight = 500; made++;
    this.classList = { contains: (c) => this.className.split(' ').includes(c), add: (c) => { this.className += ' ' + c; } }; }
  get scrollHeight() { return Math.max(this.clientHeight, this.children.length * 20); }
  get scrollTop() { return this._st; }
  set scrollTop(v) { const n = Math.max(0, Math.min(v, this.scrollHeight - this.clientHeight)); this.sets.push(n); if (n !== this._st) { this._st = n; (this.on.scroll || []).forEach((f) => f()); } }
  get textContent() { return this._t; } set textContent(v) { this._t = v; this.children.forEach((c) => { c.parentElement = null; }); this.children = []; }
  setAttribute() {} addEventListener(n, f) { (this.on[n] = this.on[n] || []).push(f); }
  appendChild(c) { this.children.push(c); c.parentElement = this; return c; }
  insertBefore(c, b) { const i = b ? this.children.indexOf(b) : this.children.length; this.children.splice(i, 0, c); c.parentElement = this; return c; }
  removeChild(c) { this.children.splice(this.children.indexOf(c), 1); c.parentElement = null; }
  contains(o) { while (o) { if (o === this) return true; o = o.parentElement; } return false; }
  closest() { return null; }
}
function run(type, lines, viewRows) {
  const host = new El('term'), docEl = new El('html'), doc = {}, timers = [], late = [], calls = [], posts = [];
  const cell = { ch: ' ', getWidth: () => 1, getChars() { return this.ch; }, getFgColor: () => 0, getBgColor: () => 0, isFgRGB: () => false, isBgRGB: () => false, isFgDefault: () => true, isBgDefault: () => true, isInverse: () => 0, isBold: () => 0, isDim: () => 0, isItalic: () => 0, isUnderline: () => 0 };
  const T = { lines, rows: viewRows, cols: 60, options: { theme: { foreground: '#e6edf3' } }, onWriteParsed: () => {}, onCursorMove: () => {},
    buffer: { active: { type, cursorX: 0, cursorY: viewRows - 1, get baseY() { return type === 'alternate' ? 0 : T.lines.length - viewRows; }, getNullCell: () => cell,
      getLine: (y) => { const s = T.lines[y]; return s === undefined ? undefined : { length: 60, isWrapped: false, getCell: (x, c) => { c.ch = s[x] || ' '; } }; } } } };
  let mo = null;
  const w = { location: { origin: 'https://laptop.example' }, __sbTerm: () => T, __sbView: () => ({ s: 'surf', operator: true }), __sbPill: () => mo([{ target: docEl }]), __sbKey: (d) => { calls.push(d); w.__sbPill(); },
    localStorage: { getItem: () => null, setItem() {} } };
  Object.assign(doc, { on: {}, head: new El('head'), documentElement: docEl, querySelector: (q) => (q === '.rc-term' ? host : null), createElement: (t) => new El(t), addEventListener(n, f) { (doc.on[n] = doc.on[n] || []).push(f); } });
  vm.runInNewContext(src, { window: w, document: doc, setTimeout: (f, ms) => (ms > 1000 ? late : timers).push(f), URL, MutationObserver: class { constructor(f) { mo = f; } observe() {} }, fetch: (u) => { posts.push(u); return Promise.resolve(); }, Promise, JSON, Math, Array, String, RegExp, encodeURIComponent });
  const flush = () => { while (timers.length) timers.shift()(); };
  flush();
  const swipe = (from, to) => { const t = host.children[0]; doc.on.touchstart.forEach((f) => f({ target: t, touches: [{ clientX: 100, clientY: from }] })); doc.on.touchend.forEach((f) => f({ changedTouches: [{ clientX: 100, clientY: to }] })); flush(); };
  const toggle = () => { const b = { classList: { contains: (c) => c === "rc-bar__btn--text" }, closest: () => b, textContent: "" }; doc.on.click.forEach((f) => f({ target: b, preventDefault() {}, stopPropagation() {} })); flush(); };
  const swap = () => { w.__sbTerm = () => Object.assign(Object.create(T), { onWriteParsed() {}, onCursorMove() {} }); };
  return { posts, page: (d) => { const r = w.__sbPane.page(d); flush(); return r; }, expire: () => { while (late.length) late.shift()(); }, T, toggle, swap, box: host.children[0], swipe, calls, look: () => { w.__sbPane.look(); flush(); } };
}
const many = (count, from) => Array.from({ length: count }, (_, i) => 'line ' + (i + from) + '.');
const words = (b) => b.children.map((c) => c.children.map((x) => x.textContent).join(''));

test('Wrap after Wide shows only what is on screen now', () => {
  const p = run('alternate', many(60, 0), 60);
  p.toggle();
  p.T.lines = many(60, 500); p.look();
  p.toggle();
  assert.deepEqual(words(p.box), many(60, 500));
  p.T.lines = many(60, 900); p.look();
  assert.deepEqual(words(p.box), many(60, 900));
});
test('a new terminal in the same page starts clean', () => {
  const p = run('alternate', many(60, 0), 60);
  p.T.lines = many(60, 500); p.swap(); p.look();
  assert.deepEqual(words(p.box), many(60, 500));
});
test('a swipe with nothing to page leaves the view at the end, and it goes on following', () => {
  const p = run('alternate', many(60, 0), 60), end = p.box.scrollTop;
  assert.ok(end > 0);
  p.swipe(400, 200);
  assert.deepEqual([p.calls, p.box.scrollTop], [[1], end]);
  p.T.lines = many(59, 0).concat('a spinner ticks.'); p.look();
  assert.equal(p.box.scrollTop, end);
  p.expire();
  p.T.lines = many(60, 300); p.look();
  assert.equal(p.box.scrollTop, end);
});
test('a page that turns shows its top going down and its end going up', () => {
  const p = run('alternate', many(60, 0), 60), end = p.box.scrollTop;
  p.swipe(400, 200);
  p.T.lines = many(60, 60); p.look();
  assert.equal(p.box.scrollTop, 0);
  p.swipe(200, 400);
  p.T.lines = many(60, 0); p.look();
  assert.deepEqual([p.calls, p.box.scrollTop], [[1, -1], end]);
});
test('a long shell draws only its new lines, also when its oldest ones drop off', () => {
  for (const count of [600, 1200, 1399, 1400, 2600]) {
    const p = run('normal', many(count, 0), 40);
    made = 0;
    p.T.lines = p.T.lines.concat(many(1, count)); p.look();
    assert.ok(made < 12, count + ' lines: ' + made + ' built');
    assert.equal(words(p.box).at(-1), 'line ' + count + '.');
    assert.equal(p.box.children.length, words(p.box).length);
  }
  const p = run('normal', many(1000, 0), 40);   // a full buffer: every new line drops the first one
  made = 0;
  p.T.lines = many(1000, 1); p.look();
  assert.ok(made < 12, made + ' built');
  assert.deepEqual(words(p.box), many(1000, 1));
});
test('a first line that was erased goes away', () => {
  const p = run('normal', ['Overwrite report.txt? (y/n)'].concat(many(39, 0)), 40);
  p.T.lines = [''].concat(many(39, 0)); p.look();
  assert.ok(!words(p.box).join('|').includes('Overwrite'));
});
test('PgUp and PgDn move a shell, and leave a full-screen app to the laptop', () => {
  const p = run('normal', many(300, 0), 40), end = p.box.scrollTop;
  assert.equal(p.page(-1), true);
  assert.equal(p.box.scrollTop, end - 450);
  assert.equal(p.page(1), true);
  assert.equal(p.box.scrollTop, end);
  assert.equal(run('alternate', many(60, 0), 60).page(-1), false);
});
test('a link to the laptop itself stays text', () => {
  const p = run('alternate', ['see https://laptop.example/#pair=x', 'and https://example.com/a'].concat(many(58, 0)), 60);
  const links = p.box.children.flatMap((c) => c.children).filter((c) => c.tag === 'a').map((c) => c.href);
  assert.deepEqual(links, ['https://example.com/a']);
});
test('Wide still knows a password prompt, and the page never sends its text', () => {
  const p = run('normal', many(300, 0), 40);
  p.toggle();
  p.T.lines = p.T.lines.concat('Password:'); p.look();
  assert.ok(p.posts.at(-1).endsWith('&secret=1'), p.posts.at(-1));
  assert.ok(p.posts.every((u) => !u.includes('line')));
});
console.log(`${n} passed`);
