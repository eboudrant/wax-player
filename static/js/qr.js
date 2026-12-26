// ─────────────────────────────────────────────────────────────────
//  THE SQUARE CODE (QR code, ISO/IEC 18004) of a text, for a camera to read. Made in the page, by nobody else: the text may be a secret.
//  Letters as bytes, error correction M (a seventh of it may be lost), the smallest size that fits. No library.
// ─────────────────────────────────────────────────────────────────
const QR = (() => {
  // for each size from 1: how many bytes of each block are for corrections, and how many blocks there are
  const FIX = [10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26];
  const BLOCKS = [1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16];
  const LEVEL = 0;  // M, as the format says it

  // the numbers of the correction: powers of 2 in the field of 256, modulo x^8 + x^4 + x^3 + x^2 + 1
  const EXP = [], LOG = [];
  for (let i = 0, x = 1; i < 255; i++, x = x << 1 ^ (x > 127 ? 0x11d : 0)) { EXP[i] = x; LOG[x] = i; }
  const times = (a, b) => (a && b ? EXP[(LOG[a] + LOG[b]) % 255] : 0);

  /** The bytes that correct `data`: what is left when it is divided by the product of (x - 2^i). */
  function _fix(data, n) {
    let by = [1];
    for (let i = 0; i < n; i++) by = [...by, 0].map((v, k) => v ^ (k ? times(by[k - 1], EXP[i]) : 0));
    const left = [...data, ...Array(n).fill(0)];
    for (let i = 0; i < data.length; i++) {
      const lead = left[i];
      if (lead) by.forEach((v, k) => { left[i + k] ^= times(v, lead); });
    }
    return left.slice(data.length);
  }

  /** Where the small squares are, on both ways. */
  function _marks(version) {
    if (version === 1) return [];
    const n = Math.floor(version / 7) + 2, last = version * 4 + 10, step = Math.ceil((last - 6) / (n - 1) / 2) * 2;
    return [6, ...Array.from({ length: n - 1 }, (_, i) => last - step * (n - 2 - i))];
  }

  /** Bits that say `value`, with those that correct it. */
  function _coded(value, by, bits) {
    let left = value << bits;
    for (let i = 31 - Math.clz32(left); i >= bits; i = 31 - Math.clz32(left)) left ^= by << i - bits;
    return value << bits | left;
  }

  function _frame(version) {
    const size = version * 4 + 17;
    const dark = Array.from({ length: size }, () => Array(size).fill(false)), fixed = Array.from({ length: size }, () => Array(size).fill(false));
    const set = (x, y, v) => { if (x >= 0 && y >= 0 && x < size && y < size) { dark[y][x] = v; fixed[y][x] = true; } };
    for (let i = 0; i < size; i++) { set(6, i, i % 2 === 0); set(i, 6, i % 2 === 0); }
    for (const [cx, cy] of [[3, 3], [size - 4, 3], [3, size - 4]]) {
      for (let y = -4; y <= 4; y++) for (let x = -4; x <= 4; x++) { const d = Math.max(Math.abs(x), Math.abs(y)); set(cx + x, cy + y, d !== 2 && d !== 4); }
    }
    const marks = _marks(version), end = marks.length - 1;
    marks.forEach((cx, i) => marks.forEach((cy, j) => {
      if ((i === 0 && j === 0) || (i === 0 && j === end) || (i === end && j === 0)) return;  // a large square is there
      for (let y = -2; y <= 2; y++) for (let x = -2; x <= 2; x++) set(cx + x, cy + y, Math.max(Math.abs(x), Math.abs(y)) !== 1);
    }));
    if (version >= 7) {
      const bits = _coded(version, 0x1f25, 12);
      for (let i = 0; i < 18; i++) { const v = (bits >> i & 1) === 1, a = size - 11 + i % 3, b = Math.floor(i / 3); set(a, b, v); set(b, a, v); }
    }
    return { size, dark, fixed, set };
  }

  function _format({ size, set }, mask) {
    const bits = _coded(LEVEL << 3 | mask, 0x537, 10) ^ 0x5412, at = i => (bits >> i & 1) === 1;
    for (let i = 0; i < 6; i++) set(8, i, at(i));
    set(8, 7, at(6)); set(8, 8, at(7)); set(7, 8, at(8));
    for (let i = 9; i < 15; i++) set(14 - i, 8, at(i));
    for (let i = 0; i < 8; i++) set(size - 1 - i, 8, at(i));
    for (let i = 8; i < 15; i++) set(8, size - 15 + i, at(i));
    set(8, size - 8, true);
  }

  const MASKS = [(x, y) => (x + y) % 2, (x, y) => y % 2, x => x % 3, (x, y) => (x + y) % 3, (x, y) => (Math.floor(x / 3) + Math.floor(y / 2)) % 2,
    (x, y) => x * y % 2 + x * y % 3, (x, y) => (x * y % 2 + x * y % 3) % 2, (x, y) => ((x + y) % 2 + x * y % 3) % 2];

  /** How hard it is to read: long lines of one colour, blocks, what looks like a corner, and more of one colour than of the other. */
  function _hard(dark) {
    const size = dark.length, lines = [...dark, ...dark.map((_, x) => dark.map(row => row[x]))];
    let bad = 0;
    for (const line of lines) {
      const text = line.map(v => (v ? 1 : 0)).join('');
      for (const run of text.match(/0{5,}|1{5,}/g) || []) bad += run.length - 2;
      for (const like of ['10111010000', '00001011101']) for (let i = text.indexOf(like); i >= 0; i = text.indexOf(like, i + 1)) bad += 40;
    }
    let all = 0;
    for (let y = 0; y < size; y++) for (let x = 0; x < size; x++) {
      all += dark[y][x];
      if (x && y && dark[y][x] === dark[y - 1][x] && dark[y][x] === dark[y][x - 1] && dark[y][x] === dark[y - 1][x - 1]) bad += 3;
    }
    return bad + Math.floor(Math.abs(all * 20 - size * size * 10) / (size * size)) * 10;
  }

  /** The rows of the code, true for a dark square; without the white edge of 4 that it needs around it. */
  function rows(text) {
    const bytes = [...new TextEncoder().encode(text)];
    let version = 0, room = 0, whole = 0;
    do {
      if (++version > FIX.length) throw new Error('too long for a code');
      const n = _marks(version).length, size = version * 4 + 17;
      const free = size * size - 3 * 64 - 2 * (size - 16) - 31 - (n ? (n * n - 3) * 25 - (n - 2) * 2 * 5 : 0) - (version >= 7 ? 36 : 0);
      whole = Math.floor(free / 8);
      room = whole - FIX[version - 1] * BLOCKS[version - 1];
    } while (4 + (version < 10 ? 8 : 16) + bytes.length * 8 > room * 8);

    const bits = [];
    const put = (v, n) => { for (let i = n - 1; i >= 0; i--) bits.push(v >> i & 1); };
    put(4, 4);
    put(bytes.length, version < 10 ? 8 : 16);
    bytes.forEach(b => put(b, 8));
    put(0, Math.min(4, room * 8 - bits.length));
    while (bits.length % 8) bits.push(0);
    const data = Array.from({ length: bits.length / 8 }, (_, i) => parseInt(bits.slice(i * 8, i * 8 + 8).join(''), 2));
    for (let i = 0; data.length < room; i++) data.push(i % 2 ? 0x11 : 0xec);

    // in blocks, the last ones a byte longer, then a byte of each in turn
    const blocks = BLOCKS[version - 1], fix = FIX[version - 1], short = Math.floor(room / blocks), long = room % blocks, parts = [];
    for (let i = 0, at = 0; i < blocks; i++) { const n = short + (i >= blocks - long ? 1 : 0); parts.push(data.slice(at, at + n)); at += n; }
    const fixes = parts.map(p => _fix(p, fix)), out = [];
    for (let i = 0; i <= short; i++) for (const p of parts) if (i < p.length) out.push(p[i]);
    for (let i = 0; i < fix; i++) for (const f of fixes) out.push(f[i]);

    const frame = _frame(version), { size, dark, fixed } = frame;
    _format(frame, 0);  // its place is taken
    let i = 0;
    for (let right = size - 1; right > 0; right -= 2) {
      if (right === 6) right = 5;
      const up = (right + 1 & 2) === 0;
      for (let k = 0; k < size; k++) for (const x of [right, right - 1]) {
        const y = up ? size - 1 - k : k;
        if (fixed[y][x]) continue;
        dark[y][x] = i < out.length * 8 && (out[i >> 3] >> 7 - (i & 7) & 1) === 1;
        i++;
      }
    }
    let best = null;
    MASKS.forEach((mask, m) => {
      const tried = dark.map((row, y) => row.map((v, x) => (fixed[y][x] ? v : v !== (mask(x, y) === 0))));
      _format({ size, set: (x, y, v) => { tried[y][x] = v; } }, m);
      const bad = _hard(tried);
      if (!best || bad < best.bad) best = { bad, tried };
    });
    return best.tried;
  }

  /** As a picture that is sharp at every size: black on white with its white edge, whatever the theme. */
  function svg(text, label) {
    const code = rows(text), size = code.length + 8;
    const path = code.map((row, y) => row.map((v, x) => (v ? `M${x + 4} ${y + 4}h1v1h-1z` : '')).join('')).join('');
    return `<svg class="wx-qr" viewBox="0 0 ${size} ${size}" role="img" aria-label="${esc(label)}" shape-rendering="crispEdges"><rect width="${size}" height="${size}" /><path d="${path}" /></svg>`;
  }

  return { rows, svg };
})();
if (typeof module !== 'undefined') module.exports = QR;
