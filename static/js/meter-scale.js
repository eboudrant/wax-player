// The VU meters' scale and needle (nowplaying.js draws them): where a level read in the file puts the needle.
// The needles show the music's own level, as the streamer's own meters do: the device's volume plays no part, so a quiet
// listening and a loud one read the same. The dial reads dB below digital full scale: 0 dB is 0 dBFS RMS (a full-scale
// square wave; a full-scale sine reads -3), the most a file can hold, so mastered music stays short of the red.
// The dial is spaced as on a real meter: wide steps at the top, narrow ones at the bottom. With even steps of dB most of
// the swing went to levels music never has, and the needle lived in the top part. Spaced, a loud modern master sits a
// little above the middle, most records just below it, a quiet one at about a third. Measured on whole tracks of every
// loudness.
// Pure (no page): tests/meter-scale.test.js.
const MeterScale = (() => {
  const REF_DBFS = 0; // the level, in dBFS RMS (server/meters.py), shown at 0 dB on the dial
  const SCALE_MAX = 3; // the dial's end, in dB: the red runs from 0 to here
  const SCALE_MIN = { warm: -40, blue: -60 }; // the dial's start, per face: the blue power meters read lower
  const SPACING = { warm: 0.012, blue: 0.0165 }; // how much wider the steps get towards the top: the same music in the same place on both
  const LOW = -0.02; // the needle at rest, on its peg
  const HIGH = 1.06; // the far peg
  const AVERAGE_S = 0.1; // the level is averaged over this long on each side: the needle follows the beat, not every hit
  const OMEGA = 2 * Math.PI * 2.1; // the needle's spring: 99% of a level in 300 ms ...
  const DAMPING = 0.8; // ... with a 1.1% overshoot, as the VU standard asks

  const _face = face => (face in SCALE_MIN ? face : 'warm');
  const scaleMin = face => SCALE_MIN[_face(face)];
  const _peg = t => Math.max(LOW, Math.min(HIGH, t));

  /** dBFS RMS of the music -> the dB the dial shows. */
  const reading = dbfs => dbfs - REF_DBFS;

  /** dB on the dial -> its place 0..1 (the marks, and the needle at 100% sensitivity), between the pegs; silence rests on the low one. */
  function travel(db, face = 'warm') {
    if (db === -Infinity || Number.isNaN(db)) return LOW;
    const k = SPACING[_face(face)];
    const start = 10 ** (scaleMin(face) * k);
    return _peg((10 ** (db * k) - start) / (10 ** (SCALE_MAX * k) - start));
  }

  /** dBFS RMS of the music -> needle travel. `sensitivity`, in percent, is the device's setting: the share of its way the
   *  needle goes (the marks do not move); at rest it changes nothing. */
  function needle(dbfs, face = 'warm', sensitivity = 100) {
    const t = travel(reading(dbfs), face);
    return t <= 0 ? t : _peg((t * sensitivity) / 100);
  }

  /** One channel of the server's levels (4 bytes a frame: RMS L, RMS R, peaks; (dBFS + 60) * 4) -> dBFS per frame, each the
   *  power average of the frames around it. The levels are known ahead, so the average looks both ways: no lag. */
  function levels(bytes, ch, rate = 20) {
    const half = Math.round(AVERAGE_S * rate);
    const n = Math.floor(bytes.length / 4);
    const out = new Float32Array(n);
    const power = Float64Array.from({ length: 256 }, (_, b) => (b ? 10 ** ((b / 4 - 60) / 10) : 0));  // 0: silence
    for (let i = 0; i < n; i++) {
      const from = Math.max(0, i - half);
      const to = Math.min(n - 1, i + half);
      let sum = 0;
      for (let j = from; j <= to; j++) sum += power[bytes[j * 4 + ch]];
      out[i] = Math.max(-60, 10 * Math.log10(sum / (to - from + 1)));
    }
    return out;
  }

  /** The level at `frame` (between two measures) of levels(): -Infinity for silence and outside the track. */
  function levelAt(db, frame) {
    const i = Math.floor(frame);
    if (!(i >= 0 && i < db.length)) return -Infinity;
    const next = i + 1 < db.length ? db[i + 1] : db[i];
    const v = db[i] + (next - db[i]) * (frame - i);
    return v > -60 ? v : -Infinity;
  }

  /** Move a needle { x, v } towards `target` for `dt` seconds: a spring between the pegs (semi-implicit Euler, small steps). */
  function swing(n, target, dt) {
    for (let t = dt; t > 0; t -= 1 / 240) {
      const h = Math.min(t, 1 / 240);
      n.v += (OMEGA * OMEGA * (target - n.x) - 2 * DAMPING * OMEGA * n.v) * h;
      n.x += n.v * h;
      if (n.x < LOW) { n.x = LOW; n.v = 0; }
      if (n.x > HIGH) { n.x = HIGH; n.v = 0; }
    }
  }

  return { REF_DBFS, SCALE_MAX, SCALE_MIN, LOW, HIGH, scaleMin, reading, travel, needle, levels, levelAt, swing };
})();

if (typeof module !== 'undefined') module.exports = MeterScale;
