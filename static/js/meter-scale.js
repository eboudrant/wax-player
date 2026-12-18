// The VU meters' scale (nowplaying.js draws them): where a level read in the file puts the needle.
// The needles show the music's own level, as the streamer's own meters do: the device's volume plays no part, so a quiet
// listening and a loud one read the same. The dial reads dB below digital full scale: 0 dB is 0 dBFS RMS (a full-scale
// square wave; a full-scale sine reads -3), the most a file can hold, so mastered music stays short of the red: a loud
// modern master swings around -10 to -7, most records around -14 to -10, a quiet one around -20 to -15. Checked on whole
// tracks of every loudness (see CHANGES/2026-12-18_fix-meters-no-volume.md).
// Pure (no page): tests/meter-scale.test.js.
const MeterScale = (() => {
  const REF_DBFS = 0; // the level, in dBFS RMS (server/meters.py), shown at 0 dB on the dial
  const SCALE_MAX = 3; // the dial's end, in dB: the red runs from 0 to here
  const SCALE_MIN = { warm: -40, blue: -60 }; // the dial's start, per face: the blue power meters read lower
  const LOW = -0.02; // the needle at rest, on its peg
  const HIGH = 1.06; // the far peg

  const scaleMin = face => SCALE_MIN[face] ?? SCALE_MIN.warm;

  /** dBFS RMS of the music -> the dB the dial shows. */
  const reading = dbfs => dbfs - REF_DBFS;

  /** dB on the dial -> needle travel 0..1 (even steps of dB), between the pegs; silence rests on the low one. */
  function travel(db, face = 'warm') {
    if (db === -Infinity || Number.isNaN(db)) return LOW;
    const lo = scaleMin(face);
    return Math.max(LOW, Math.min(HIGH, (db - lo) / (SCALE_MAX - lo)));
  }

  /** dBFS RMS of the music -> needle travel. */
  const needle = (dbfs, face = 'warm') => travel(reading(dbfs), face);

  return { REF_DBFS, SCALE_MAX, SCALE_MIN, LOW, HIGH, scaleMin, reading, travel, needle };
})();

if (typeof module !== 'undefined') module.exports = MeterScale;
