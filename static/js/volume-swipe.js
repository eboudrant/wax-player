// ═══════════════════════════════════════════════════════
//  VOLUME SWIPE — how far a finger moves the volume
//
//  Right and up are louder, left and down quieter, by the distance and the speed: fine when slow, further when fast.
//  Up or down is also how a thumb moves by mistake, or to scroll. So up or down gives one step (5) at most in any quarter
//  of a second, however far or fast, and a quick flick exactly one. Nothing louder is ever given in between: what this says
//  is sent as it goes. What was held back is not made up for.
//
//  Pure (no page): tests/volume-swipe.test.js. The rules of every client: shared/cases/volume-swipe.json.
// ═══════════════════════════════════════════════════════

const TOUCH_VOLUME = {
  slow: 0.25, fast: 1.5, speed: 0.8,  // the gain at a crawl and at its most, the speed (px/ms) of 1x. Tuned on a tablet: 0.4 / 2.5 / 0.6 was too sensitive
  still: 6,  // how far (px) a finger may wander and still be a tap
  held: 250,  // ms: in any so many, up or down gives one step at most
  flick: 0.5,  // px/ms: as fast as this, and lifted within `held` ms, it gives exactly one
  step: 5,  // that step; with a limit under 50 a tenth of the limit, one at least
  aside: 1.5,  // sideways is what goes so many times further sideways than up or down
};

const VolumeSwipe = (() => {
  const within = (v, low, high) => Math.min(high, Math.max(low, v));

  /** A finger is down at `x`, `y`, `at` ms, with the volume at `value`. `range`: { min, max, width }, the slider's; its max is the device's limit. */
  const start = (x, y, at, value, { min = 0, max = 100, width = 200 } = {}) => ({
    x, y, at, x0: x, y0: y, value, speed: 0, moved: false, first: null,  // first: where it was first seen to move
    from: at, set: at, base: value,  // when the movement began, when it set out, about, and the volume then
    past: [],  // the last `held` ms: at each place { at, v: the volume, tall, wide: how far it came there, up or down and sideways }
    min, max, width: width || 200, step: Math.max(1, Math.min(TOUCH_VOLUME.step, Math.round((max - min) / 10))),
  });

  /** The finger is somewhere else. False: that is still a tap. */
  function moves(s, x, y, at) {
    if (s.moved) return true;
    s.first ||= { x, y, at };
    if (Math.hypot(x - s.x0, y - s.y0) < TOUCH_VOLUME.still) return false;
    s.moved = true;
    s.from = at;  // it may have rested first: the time of a movement begins with the movement
    s.set = Math.max(s.at, at - 50);
    s.past.push({ at, v: s.base, tall: 0, wide: 0 });
    return true;
  }

  /** The device's volume is another one meanwhile: on from there. Its own steps of less than one stay, and what a step was used for stays used. */
  function heard(s, level) {
    const by = level - s.value;
    if (Math.abs(by) < 1) return;
    s.base = Math.round(s.base + by);
    for (const p of s.past) p.v = Math.round(p.v + by);
    s.value = level;
  }

  /** The finger is at `x`, `y` now. The volume is not known at the moment, or not yet: this far does not count for it. */
  function skip(s, x, y, at) {
    s.past.push({ at, v: Math.round(s.value), tall: Math.abs(y - s.y), wide: Math.abs(x - s.x) });
    while (s.past.length > 1 && s.past[1].at <= at - TOUCH_VOLUME.held) s.past.shift();  // the first one: the volume as these ms began
    Object.assign(s, { x, y, at });
  }

  /** By all of the way in the last `held` ms, not by where the finger is now: up and back down is still up and down. */
  function upright(s) {
    const lately = s.past.filter(p => p.at > s.at - TOUCH_VOLUME.held);
    return lately.reduce((n, p) => n + p.wide, 0) <= lately.reduce((n, p) => n + p.tall, 0) * TOUCH_VOLUME.aside;
  }

  /** The volume (a whole number) once the finger is at `x`, `y`. */
  function to(s, x, y, at) {
    const [dx, dy] = [x - s.x, y - s.y];
    s.speed = s.speed * 0.6 + (Math.hypot(dx, dy) / Math.max(1, at - s.at)) * 0.4;  // smoothed: one jerky event does not leap
    const gain = within(s.speed / TOUCH_VOLUME.speed, TOUCH_VOLUME.slow, TOUCH_VOLUME.fast);
    let v = s.value + (dx - dy) * ((s.max - s.min) / s.width) * gain;  // the screen's y grows downwards
    skip(s, x, y, at);
    if (upright(s)) {  // what a way sideways gave before stays
      const was = s.past.map(p => p.v);
      v = within(v, Math.min(s.value, Math.max(...was) - s.step), Math.max(s.value, Math.min(...was) + s.step));
    }
    s.value = within(v, s.min, s.max);
    return (s.past.at(-1).v = Math.round(s.value));
  }

  /** The finger is lifted. The volume that a flick ends at; null: it was none, all is said. */
  function lift(s, at) {
    const far = p => Math.hypot(s.x - p.x, s.y - p.y);
    const speed = Math.max(far({ x: s.x0, y: s.y0 }) / Math.max(1, at - s.set),  // or from where it was first seen to move: it may have rested before
      s.first ? far(s.first) / Math.max(16, at - s.first.at) : 0);
    if (!s.moved || !upright(s) || at - s.from >= TOUCH_VOLUME.held || speed < TOUCH_VOLUME.flick) return null;
    s.value = s.y < s.y0 ? Math.max(s.value, s.base + s.step) : Math.min(s.value, s.base - s.step);
    return Math.round(within(s.value, s.min, s.max));
  }

  return { start, moves, heard, skip, to, lift };
})();

if (typeof module !== 'undefined') module.exports = { TOUCH_VOLUME, VolumeSwipe };
