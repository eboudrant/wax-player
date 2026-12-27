// The square code (static/js/qr.js). The marks below are of codes that a real decoder (macOS, CoreImage) read back, letter for letter, on 2026-12-26:
// after a change that alters them, read the new ones with a decoder too.
const test = require('node:test');
const assert = require('node:assert');
const { createHash } = require('node:crypto');
const QR = require('../static/js/qr.js');

const SECRET = 'AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8';
const READ = [
  [`wax-player 1 music.example.com ${SECRET} 192.168.1.20:8780 0123456789abcdef0123456789abcdef`, 8, '6521a8fa13f7486d'],
  [`wax-player://invite/1/music.example.com/${SECRET}/192.168.1.20:8780/0123456789abcdef0123456789abcdef`, 8, '9760722be9d843dc'],
  [`wax-player://invite/1/${'a'.repeat(60)}.${'b'.repeat(60)}.${'c'.repeat(60)}.example/${SECRET}/-/-`, 12, '886adf0da2cc415a'],
  ['A', 1, 'bc9009ae87ca68f1'],
  ['x'.repeat(200), 10, '64e9db0f7dcfa486'],
  [`wax-player 1 ${'a'.repeat(60)}.${'b'.repeat(60)}.${'c'.repeat(60)}.example ${SECRET} - -`, 11, '9dc62d09e69426a9'],
  ['y'.repeat(660), 20, '67df8a8b45564d9f'],
];

test('codes that were read back', () => {
  for (const [text, version, mark] of READ) {
    const rows = QR.rows(text);
    assert.strictEqual(rows.length, version * 4 + 17);
    assert.ok(rows.every(r => r.length === rows.length));
    assert.strictEqual(createHash('sha256').update(rows.map(r => r.map(Number).join('')).join('\n')).digest('hex').slice(0, 16), mark, text.slice(0, 40));
  }
});

test('the longest invitation there can be has room, and more than fits is said', () => {
  assert.ok(QR.rows(`wax-player://invite/1/${'a'.repeat(253)}/${SECRET}/${'b'.repeat(253)}:65535/${'c'.repeat(64)}`));
  assert.throws(() => QR.rows('z'.repeat(700)));
});
