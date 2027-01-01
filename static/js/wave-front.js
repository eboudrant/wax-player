// ─────────────────────────────────────────────────────────────────
//  WAVE FRONT: how a waveform grows that is made while it is shown (waveform.js)
//  The server has a new piece every few seconds. Drawn as they come, the growing stops and starts. So the front runs behind what is here, at a speed
//  that leaves it something until the next piece: it starts later, and it never stands still. A piece that is late makes it slower, never stop.
//  The sums only: no page and no clock in here (tests/wave-front.test.js).
// ─────────────────────────────────────────────────────────────────
const WaveFront = (() => {
  const BEHIND = 1.6;      // pieces that it stays behind: what one more piece takes may be that much longer than the last ones
  const FIRST_MS = 9000;   // between two pieces, until two have come
  const EASES_MS = 2500;   // a change of speed takes about so long to be there
  const WHOLE_MS = 8000;   // never faster than all of it in so long: a short episode is there at once, and is still seen growing
  const ENDS_MS = 2500;    // all of it is here: the rest in about so long
  const SLOPE = 0.07;      // of the whole: so wide is the piece at the front that is still rising

  /** `at`: where it begins, in seconds: 0, or what was there when the page was opened. */
  const begin = (now, at, known) => ({ at, known, speed: 0, moved: now, came: now, between: FIRST_MS, pieces: 1, ends: 0 });

  /** There is more: it is known up to `known` seconds now. */
  function more(f, now, known) {
    if (known <= f.known) return;
    const took = now - f.came;
    f.between = f.pieces > 1 ? f.between + (took - f.between) * 0.4 : took;
    f.pieces += 1;
    f.came = now;
    f.known = known;
  }

  /** All of it is here: `dur` seconds. */
  function whole(f, now, dur) {
    f.known = dur * (1 + SLOPE);  // until the last bar stands
    f.ends = (f.known - f.at) / ENDS_MS;
  }

  /** Moves it to `now`; `still`: a finger is on it, and the time does not count. True while there is something left to come. */
  function move(f, now, dur, still = false) {
    const ms = Math.max(0, now - f.moved);
    f.moved = now;
    const left = f.known - f.at;
    if (still || left <= 0 || !dur) return left > 0 || !f.ends;
    const most = dur / WHOLE_MS, wanted = Math.min(most, f.ends || left / (BEHIND * Math.max(200, f.between)));
    f.speed += (wanted - f.speed) * (1 - Math.exp(-ms / (f.ends ? EASES_MS / 5 : EASES_MS)));
    // what is left gets smaller and never nothing, but at the end
    f.at = f.ends ? Math.min(f.known, f.at + Math.max(f.speed, f.ends * 0.2) * ms) : f.at + left * (1 - Math.exp(-f.speed * ms / left));
    return !f.ends || f.at < f.known;
  }

  /** How far the bar at `second` stands by now: 0 flat, 1 as high as it will be. */
  function stands(f, second, dur) {
    const x = Math.min(1, Math.max(0, (f.at - second) / (dur * SLOPE)));
    return x * x * (3 - 2 * x);
  }

  return { begin, more, whole, move, stands, SLOPE, ENDS_MS, WHOLE_MS };
})();
if (typeof module !== 'undefined') module.exports = WaveFront;
