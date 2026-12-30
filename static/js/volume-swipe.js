// ═══════════════════════════════════════════════════════
//  VOLUME SWIPE — how far a finger moves the volume
//
//  Right and up are louder, left and down quieter, by the distance and the speed: fine when slow, further when fast.
//  Up or down is also how a thumb moves by mistake, or to scroll. So up or down gives one step (5) at most in its first
//  quarter of a second, and one at most for as long as the finger is fast, however far. A quick flick gives exactly a step.
//  Nothing louder is ever given in between: what this says is sent as it goes. A finger that slows down goes on from
//  there; what was held back is not made up for.
//
//  Pure (no page): tests/volume-swipe.test.js. The rules of every client: shared/cases/volume-swipe.json.
// ═══════════════════════════════════════════════════════

const TOUCH_VOLUME = {
  slow: 0.25, fast: 1.5, speed: 0.8,  // the gain at a crawl and at its most, the speed (px/ms) of 1x. Tuned on a tablet: 0.4 / 2.5 / 0.6 was too sensitive
  still: 6,  // how far (px) a finger may wander and still be a tap
  held: 250,  // ms of the start of a movement up or down that give one step at most
  flick: 0.5,  // px/ms: as fast as this gives one step at most too, and exactly one when it is lifted in its first `held` ms
  step: 5,  // that step; with a limit under 50 a tenth of the limit, one at least
  aside: 1.5,  // sideways is what goes so many times further sideways than up or down
};

const VolumeSwipe = (() => {
  const within = (v, low, high) => Math.min(high, Math.max(low, v));

  /** A finger is down at `x`, `y`, `at` ms, with the volume at `value`. `range`: { min, max, width }, the slider's; its max is the device's limit. */
  const start = (x, y, at, value, { min = 0, max = 100, width = 200 } = {}) => ({
    x, y, at, x0: x, y0: y, value, speed: 0, moved: false, first: null,  // first: where it was first seen to move
    from: at, set: at,  // when the movement began, and when it set out, about
    base: value, tall: 0, wide: 0,  // where the volume was as a stretch began, and how far the finger went since, up or down and sideways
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
    return true;
  }

  /** The device's volume is another one meanwhile: on from there. Its own steps of less than one stay. */
  function heard(s, level) {
    if (Math.abs(level - s.value) < 1) return;
    s.base = Math.round(s.base + level - s.value);
    s.value = level;
  }

  /** The volume is not known at the moment: this far does not count for it. */
  const skip = (s, x, y, at) => Object.assign(s, { x, y, at, tall: s.tall + Math.abs(y - s.y), wide: s.wide + Math.abs(x - s.x) });

  /** By all of the way, not by where the finger is now: up and back down is still up and down. */
  const upright = s => s.wide <= s.tall * TOUCH_VOLUME.aside;

  /** The volume (a whole number) once the finger is at `x`, `y`. */
  function to(s, x, y, at) {
    const [dx, dy] = [x - s.x, y - s.y];
    const dt = Math.max(1, at - s.at);
    const now = Math.hypot(dx, dy) / dt;
    s.speed = s.speed * 0.6 + now * 0.4;  // smoothed: one jerky event does not leap
    const gain = within(s.speed / TOUCH_VOLUME.speed, TOUCH_VOLUME.slow, TOUCH_VOLUME.fast);
    const by = (dx - dy) * ((s.max - s.min) / s.width) * gain;  // the screen's y grows downwards
    const fast = Math.max(s.speed, now) >= TOUCH_VOLUME.flick;
    const late = within((at - s.from - TOUCH_VOLUME.held) / dt, 0, 1);  // how much of this way came after the start
    skip(s, x, y, at);
    const free = !upright(s) ? 1 : fast ? 0 : late;
    if (free < 1) {  // what a way sideways gave before stays
      s.value = within(s.value + by * (1 - free), Math.min(s.value, s.base - s.step), Math.max(s.value, s.base + s.step));
    }
    s.value = within(s.value + by * free, s.min, s.max);
    if (late && !fast) Object.assign(s, { base: Math.round(s.value), tall: 0, wide: 0 });  // the next fast stretch begins here
    return Math.round(s.value);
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
