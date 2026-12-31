// ─────────────────────────────────────────────────────────────────
//  The bookmarks of an episode are dots on its timeline: which ones lie so close that they are one place for a finger, where a drag
//  snaps and lets go, and what a tap means. Rules of every client (shared/cases/bookmark-dots.json), in pixels of the timeline (points,
//  dp elsewhere). Only sums: bookmarks.js shows them, nowplaying.js has the finger.
// ─────────────────────────────────────────────────────────────────

const MarkDots = (() => {
  const CATCH = 8;    // a drag snaps this near to a dot,
  const LEAVE = 12;   // and lets go when it is so far from it
  const CLOSE = 16;   // dots nearer than this to the first of them are one place
  const TAP = 22;     // a tap this near to a dot is meant for it
  const APART = 48;   // in the zoomed piece: the least between two

  /** The dots' places, in order -> the places a finger has: { from, to, at, dots: [the first one's number, how many] }. Measured from the
   *  first of a group, not from one to the next: many in a row never become one long place that holds the finger. */
  function groups(places) {
    const all = [];
    places.forEach((x, i) => {
      const g = all.at(-1);
      if (g && x - g.from < CLOSE) {
        g.to = x;
        g.at = (g.from + x) / 2;
        g.dots[1]++;
      } else all.push({ from: x, to: x, at: x, dots: [i, 1] });
    });
    return all;
  }

  const far = (g, x) => Math.max(g.from - x, x - g.to, 0);

  /** The number of the group nearest to x, -1 when none is within so much. */
  function near(all, x, within) {
    let best = -1;
    all.forEach((g, i) => { if (far(g, x) <= within && (best < 0 || far(g, x) < far(all[best], x))) best = i; });
    return best;
  }

  /** A drag is at x, was held by the group `held`, and began at the group `began` that it has not left yet (-1: none) -> the one that holds it
   *  now, and where it still is since it began. The nearest one within CATCH holds; else the one before, until LEAVE. */
  function drag(all, x, held, began = -1) {
    if (began >= 0 && far(all[began], x) >= LEAVE) began = -1;
    const now = near(all, x, CATCH);
    if (now >= 0 && now === began) return { held: -1, began };
    if (now >= 0) began = -1;  // another one holds: left
    return { held: now >= 0 ? now : held >= 0 && far(all[held], x) < LEAVE ? held : -1, began };
  }

  /** The zoomed piece: where the bookmarks at these seconds stand in it, at least APART from each other and otherwise as in time; and how
   *  wide the piece is: as wide as it may be, wider only when there are too many of them (then it scrolls). */
  function spread(times, room, side) {
    const n = times.length - 1, least = n * APART;
    const span = Math.max(least, Math.min(n * APART * 1.5, room - 2 * side));
    const gaps = times.slice(1).map((t, i) => Math.max(0, t - times[i])), given = gaps.map(() => 0);
    // each gap gets its share of the width; one that would be too narrow gets the least, and the others share what is left
    let left = span, time = gaps.reduce((a, b) => a + b, 0), narrow = true;
    while (narrow) {
      narrow = false;
      gaps.forEach((g, i) => {
        if (given[i] || (time > 0 && g / time * left >= APART)) return;
        given[i] = APART;
        left -= APART;
        time -= g;
        narrow = true;
      });
    }
    const wide = Math.max(room, span + 2 * side);
    let x = (wide - span) / 2;
    return { wide, at: [x, ...gaps.map((g, i) => (x += given[i] || g / time * left))] };
  }

  return { CATCH, TAP, groups, near, drag, spread };
})();

if (typeof module !== 'undefined') module.exports = { MarkDots };  // for tests/mark-dots.test.js
