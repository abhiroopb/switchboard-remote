// Pins the wrapped wmux view's pure parts (app/src/main/assets/wmux-pane.js, 1.9.5). Run: node scripts/test-wmux-pane.mjs
// Wrong versions these catch: a paragraph left broken at the laptop's width, two bullets or a menu's options joined into
// one line, a table or box reflowed out of its columns, a sign-in link cut in two, and a password prompt missed.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';

const P = createRequire(import.meta.url)('../app/src/main/assets/wmux-pane.js');
const COLS = 60;
const rows = (...lines) => lines.map((l) => (typeof l === 'string' ? { text: l, soft: false } : l));
const shape = (list) => JSON.parse(JSON.stringify(P.reflow(list, COLS).map((b) => [b.kind, b.rows, b.glue])));
let n = 0;
const test = (name, fn) => { fn(); n++; console.log('ok', name); };

test('a paragraph cut at the laptop width is joined with a space', () => {
  assert.deepEqual(shape(rows('● The laptop types every key and message, using the same path',
    '  that fixed Page Up last week.')), [['text', [0, 1], ['', ' ']]]);
});
test('short lines stay apart', () => {
  assert.equal(P.reflow(rows('  Done.', '  Next step is mine.'), COLS).length, 2);
});
test('bullets, numbers and menu options never join', () => {
  const long = 'x'.repeat(50);
  for (const [a, b] of [[`  - ${long}`, '  - two'], [`  1. ${long}`, '  2. two'], [`  ❯ 1. ${long}`, '    2. No'],
    [`> /model ${long}`, '  /context  Show it']]) {
    assert.equal(P.reflow(rows(a, b), COLS).length, 2, a);
  }
});
test('a row the terminal wrapped itself joins with nothing between', () => {
  assert.deepEqual(shape(rows('a'.repeat(60), { text: 'bbb', soft: true })), [['text', [0, 1], ['', '']]]);
});
test('tables, boxes and art keep their rows', () => {
  const got = shape(rows('│ Name │ State │', '├──────┼───────┤', '│ One  │ Done  │'));
  assert.deepEqual(got, [['pre', [0, 1, 2], ['', '\n', '\n']]]);
  assert.equal(P.kindOf('one     two     three'), 'pre');
  assert.equal(P.kindOf('⛁ ⛁ ⛶ ⛶'), 'pre');
  assert.equal(P.kindOf('Plain words, and more.'), 'text');
});
test('rules and blanks', () => {
  assert.equal(P.kindOf('─'.repeat(40)), 'rule');
  assert.equal(P.kindOf('▔'.repeat(40)), 'rule');
  assert.equal(P.kindOf('   '), 'blank');
});
test('a sign-in link cut at the edge is whole again', () => {
  const url = 'https://example.com/oauth/authorize?code=true&client=' + 'a'.repeat(30);
  const list = rows(url.slice(0, 60), url.slice(60));
  const [block] = P.reflow(list, COLS);
  assert.deepEqual([...block.rows], [0, 1]);
  const text = block.rows.map((r, i) => block.glue[i] + list[r].text).join('');
  assert.equal(P.linksIn(text)[0].url, url);
});
test('links are web links only, without the full stop', () => {
  assert.equal(P.linksIn('See https://example.com/a. Then stop')[0].url, 'https://example.com/a');
  assert.equal(P.linksIn('javascript:alert(1) file:///c:/x intent://y').length, 0);
});
test('wrapped lines hang under the words, not the bullet', () => {
  assert.equal(P.hangOf('● Done'), 2);
  assert.equal(P.hangOf('  12. Done'), 6);
  assert.equal(P.hangOf('  plain'), 2);
});
test('password prompts are known', () => {
  for (const s of ['Password:', '[sudo] password for sam:', 'Paste code here if prompted >', 'Verification code: ***', 'GitHub token: ',
    'Enter code:', 'Enter MFA code:', 'Access key:', 'again: ', '? Password ›', '? Enter your password >', 'Password [hidden]', '│ Password:    │', 'Enter PIN', 'Password for sam', 'Paste invented-name (hidden; right-click or Ctrl+V, then Enter): ']) {
    assert.equal(P.isSecret(rows('login', s, '')), true, s);
  }
  for (const s of ['Password reset is done.', 'Did you change the password?', 'PS C:\\secret-plans>', '~/code ❯', '(venv) C:\\token\\x>']) {
    assert.equal(P.isSecret(rows(s)), false, s);
  }
  assert.equal(P.isSecret(rows('Password:', '  auto mode on')), false);
  assert.equal(P.isSecret(rows('Paste code here if prompted >', '', ' Esc to cancel')), true);
  assert.equal(P.isSecret(rows('╭──────╮', '│ Password:  │', '╰──────╯')), true);
});
test('every key the row must have is mapped', () => {
  const have = new Set(Object.values(P.KEYS));
  for (const k of ['enter', 'esc', 'tab', 'shift-tab', 'up', 'down', 'left', 'right', 'ctrl-c', 'backspace', '1', '2', '3', 'y', 'n']) {
    assert.ok(have.has(k), k);
  }
});
test('a shell in a folder named after a password is no password prompt', () => {
  for (const line of ['PS C:\\dev\\password-reset> ', 'C:\\dev\\pin>', '~/dev/password-store ❯', '~/dev/2fa-service main ❯',
    '(venv) PS C:\\work\\passwords>', 'sam@box:~/otp ❯', '➜ ~/code/otp ›']) {
    assert.equal(P.isSecret(rows(line)), false, line);
  }
  for (const line of ['Password for C:\\keys\\demo.pfx:', '? Password for ~/demo.key ›']) assert.equal(P.isSecret(rows(line)), true, line);
});
test('a long run of dots after an address takes no time', () => {
  const at = Date.now();
  P.linksIn('http://' + '.'.repeat(120000) + 'a');
  assert.ok(Date.now() - at < 1000);
});
test('256 colors', () => {
  assert.equal(P.color256(196), 'rgb(255,0,0)');
  assert.equal(P.color256(232), 'rgb(8,8,8)');
  assert.equal(P.color256(3), null);
});
console.log(`${n} passed`);
