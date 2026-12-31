// ─────────────────────────────────────────────────────────────────
//  10 seconds back and forward in an episode. Quick taps add up: the arrow turns and the number in it counts with each one, the time and
//  the waveform move at once, and one jump of the sum is sent half a second after the last tap. The other button takes away. The sums
//  are rules of every client (shared/cases/jump-taps.json).
// ─────────────────────────────────────────────────────────────────

const Jumps = (() => {
  const STEP = 10;   // seconds
  const WAIT = 500;  // ms after the last tap

  /** Where a jump leads: as server/player.py `jumped`. */
  const to = (at, by, duration) => {
    const end = duration ? Math.max(0, duration - 1) : Infinity;
    return Math.max(0, Math.min(at + by, Math.max(end, by >= 0 ? at : 0)));
  };

  /** The sum after one more tap. At the beginning and at the end one that would lead no further is not counted. */
  function add(at, sum, by, duration) {
    const further = Math.sign(sum) !== -Math.sign(by);
    return further && to(at, sum + by, duration) === to(at, sum, duration) ? sum : sum + by;
  }

  // ── the page ─────────────────────────────────────────────

  let going = null;  // { track, zone, sum, moved, timer }: taps that were not sent yet; `moved`: how far the time shown is from where the music is

  const buttons = way => document.querySelectorAll(`[data-jump="${way}"]`);

  function _numbers(sum) {
    for (const way of [-1, 1]) for (const b of buttons(way)) {
      const n = Math.sign(sum) === way ? Math.abs(sum) : STEP, text = b.querySelector('b');
      text.textContent = n;
      text.classList.toggle('long', n > 99);
    }
  }

  function _turn(way) {
    if (!motionOk()) return;
    for (const b of buttons(way)) {
      b._turns = (b._turns || 0) + way;
      b.querySelector('i').style.rotate = `${b._turns}turn`;  // from where it is: a quick second tap goes on turning (styles.css)
    }
  }

  function press(way) {
    const t = playerState?.track, zone = WaxZone.get();
    if (!isEpisode(t)) return;
    if (going && (going.track !== t.id || going.zone !== zone)) drop();
    going ||= { track: t.id, zone, sum: 0, moved: 0 };
    const at = Math.max(0, _expected() - going.moved);  // player.js: where the music is by now
    going.sum = add(at, going.sum, way * STEP, t.duration);
    going.moved = to(at, going.sum, t.duration) - at;
    _turn(way);
    _numbers(going.sum);
    _optimistic({ pos: at + going.moved, here: false });
    clearTimeout(going.timer);
    going.timer = setTimeout(_send, WAIT);
  }

  const _same = () => WaxZone.get() === going.zone && playerState?.track?.id === going.track;

  function _send() {
    const { sum } = going, go = sum && _same();
    drop(!go);
    if (!go) return;
    document.getElementById('jump-say').textContent = `${Math.abs(sum)} seconds ${sum > 0 ? 'forward' : 'back'}`;
    playerCommand('jump', { seconds: sum });
  }

  /** What waits is not sent: something else plays, or the timeline was taken. */
  function drop(back = true) {
    if (!going) return;
    clearTimeout(going.timer);
    if (back && _same()) {  // the time goes back to where the music is
      _optimistic({ pos: Math.max(0, _expected() - going.moved), here: false });
      _seekDone();
    }
    going = null;
    _numbers(0);
    document.getElementById('jump-say').textContent = '';
  }

  /** From the player's state (podcasts.js). */
  const onState = () => { if (going && !_same()) drop(); };

  return { STEP, to, add, press, drop, onState, waits: () => !!going };
})();

Acts.of('Jumps', Jumps, 'press');
if (typeof module !== 'undefined') module.exports = { Jumps };  // for tests/jumps.test.js
