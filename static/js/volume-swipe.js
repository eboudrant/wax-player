// ═══════════════════════════════════════════════════════
//  VOLUME SWIPE — how far a finger moves the volume
//
//  Right and up are louder, left and down quieter, by the distance and the speed: fine when slow, further when fast.
//  Up or down is also how a thumb moves by mistake, or to scroll. So what goes further up or down than sideways changes
//  the volume by 5 at most (of 100) in its first quarter of a second, however far or fast, and a quick flick by exactly 5.
//  Nothing louder is ever given in between: what this says is sent as it goes. A finger that stays down goes on from
//  there; what was held back is not made up for.
//
//  Pure (no page): tests/volume-swipe.test.js. The rules of every client: shared/cases/volume-swipe.json.
// ═══════════════════════════════════════════════════════

const TOUCH_VOLUME = {
  slow: 0.25, fast: 1.5, speed: 0.8,  // the gain at a crawl and at its most, the speed (px/ms) of 1x. Tuned on a tablet: 0.4 / 2.5 / 0.6 was too sensitive
  still: 6,  // how far (px) a finger may wander and still be a tap
  held: 250,  // ms of the start of a movement up or down that give one step at most
  flick: 0.5,  // px/ms: as fast as this when it is lifted within that time, exactly one step
  step: 0.05,  // that step, of all the volume there is
};

const VolumeSwipe = (() => {
  const within = (v, low, high) => Math.min(high, Math.max(low, v));

  /** A finger is down at `x`, `y`, `at` ms, with the volume at `value`. `range`: { min, max, width }, the slider's; its max is the device's limit. */
  const start = (x, y, at, value, { min = 0, max = 100, width = 200 } = {}) =>
    ({ x, y, x0: x, y0: y, at, from: at, set: at, value, base: value, speed: 0, tall: 0, wide: 0, moved: false, min, max, width: width || 200, step: Math.max(1, Math.round((max - min) * TOUCH_VOLUME.step)) });

  /** The finger is somewhere else. False: that is still a tap. */
  function moves(s, x, y, at) {
    if (s.moved) return true;
    if (Math.hypot(x - s.x0, y - s.y0) < TOUCH_VOLUME.still) return false;
    s.moved = true;
    s.from = at;  // it may have rested first: the time of a movement begins with the movement
    s.set = Math.max(s.at, at - 50);  // for its speed: when it set out, about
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
  const upright = s => s.tall > s.wide;

  /** The volume (a whole number) once the finger is at `x`, `y`. */
  function to(s, x, y, at) {
    const [dx, dy, since] = [x - s.x, y - s.y, s.at];
    const dt = Math.max(1, at - since);
    s.speed = s.speed * 0.6 + (Math.hypot(dx, dy) / dt) * 0.4;  // smoothed: one jerky event does not leap
    const gain = within(s.speed / TOUCH_VOLUME.speed, TOUCH_VOLUME.slow, TOUCH_VOLUME.fast);
    const by = (dx - dy) * ((s.max - s.min) / s.width) * gain;  // the screen's y grows downwards
    skip(s, x, y, at);
    const free = upright(s) ? within((at - s.from - TOUCH_VOLUME.held) / dt, 0, 1) : 1;  // how much of this way came after the start
    if (free < 1) {  // what a way sideways gave before stays
      s.value = within(s.value + by * (1 - free), Math.min(s.value, s.base - s.step), Math.max(s.value, s.base + s.step));
    }
    s.value = within(s.value + by * free, s.min, s.max);
    return Math.round(s.value);
  }

  /** The finger is lifted: the volume it ends at. */
  function lift(s, at) {
    const speed = Math.hypot(s.x - s.x0, s.y - s.y0) / Math.max(1, at - s.set);
    if (s.moved && upright(s) && at - s.from < TOUCH_VOLUME.held && speed >= TOUCH_VOLUME.flick) {
      s.value = s.y < s.y0 ? Math.max(s.value, s.base + s.step) : Math.min(s.value, s.base - s.step);
      s.value = within(s.value, s.min, s.max);
    }
    return Math.round(s.value);
  }

  return { start, moves, heard, skip, to, lift };
})();

if (typeof module !== 'undefined') module.exports = { TOUCH_VOLUME, VolumeSwipe };
