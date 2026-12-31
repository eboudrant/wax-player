// ─────────────────────────────────────────────────────────────────
//  SOUND LEVELS: how loud the track that plays is at each moment, as the server measured it in the file (server/meters.py)
//  One answer for a whole track, asked for once however many want it: the VU meters (nowplaying.js) and the playing line's speaker.
//  PlayingIcon: the speaker in place of a playing track's number. It stands still, its three waves come and go with the music. It asks for
//  the levels only while its line is on the screen, the page is looked at and the music has played for a moment (SETTLED): an open page alone
//  costs the server nothing. Still, with all its waves: paused, no levels, or a device that asks for less movement.
//  The sums (LevelSums) need no page: tests/sound-levels.test.js.
// ─────────────────────────────────────────────────────────────────

const LevelSums = (() => {
  const FAINT = 0.16;      // a wave that is out
  const FIRST = 0.1, NEXT = 0.26, FADE = 0.16;  // where the inner wave begins, how much further each next one, and how far until it is full
  const AROUND = 5;        // s before and after a second of the track that say what is loud there: its beat is seen in a quiet part too
  const LOUD = 0.9, QUIET = 0.3;    // what is loud there lights all waves, what is quiet none
  const LEAST = 6, MOST = 24;       // dB between the two
  const UP = 0.04, DOWN = 0.15;     // s: up fast, down slowly

  /** The server's bytes (RMS left, RMS right, two peaks; a quarter of a dB each from -60 dBFS) -> how full the waves are, 0..1, at each frame. */
  function fullness(bytes, rate = 20) {
    const n = Math.floor(bytes.length / 4), db = new Float32Array(n);
    for (let i = 0; i < n; i++) {
      const [l, r] = [bytes[i * 4], bytes[i * 4 + 1]];
      db[i] = l || r ? 10 * Math.log10(((l ? 10 ** (l / 40) : 0) + (r ? 10 ** (r / 40) : 0)) / 2) : 0;  // both sides together, dB above the floor
    }
    const full = new Float32Array(n), second = Math.max(1, Math.round(rate));
    for (let from = 0; from < n; from += second) {
      const sorted = db.slice(Math.max(0, from - AROUND * second), from + (AROUND + 1) * second).filter(v => v > 0).sort();
      if (!sorted.length) continue;
      const at = q => sorted[Math.floor(q * sorted.length)];
      const top = at(LOUD), range = Math.min(MOST, Math.max(LEAST, top - at(QUIET)));
      for (let i = from; i < Math.min(n, from + second); i++) full[i] = db[i] > 0 ? Math.max(0, Math.min(1, (db[i] - top + range) / range)) : 0;
    }
    return full;
  }

  /** The strength of the three waves, the inner one first. */
  const waves = full => [0, 1, 2].map(i => FAINT + (1 - FAINT) * Math.max(0, Math.min(1, (full - FIRST - i * NEXT) / FADE)));

  const follow = (now, target, dt) => now + (target - now) * (1 - Math.exp(-dt / (target > now ? UP : DOWN)));

  return { fullness, waves, follow, FAINT };
})();

const SoundLevels = (() => {
  let levels = null;   // { trackId, rate, bytes, db: [left, right], full }; bytes null: this track has none (another file type, an error)
  let loading = null;  // { trackId } while one is fetched

  /** `trackId` plays, and somebody shows its levels. */
  async function want(trackId) {
    if (loading?.trackId === trackId || levels?.trackId === trackId) return;
    levels = null;
    const mine = loading = { trackId };
    let data = null, later = true;  // no answer: asked again
    try {
      const r = await fetch(`/api/tracks/${trackId}/meters`);
      if (r.ok) data = await r.json();
      later = [502, 503, 504].includes(r.status);  // too much at once from outside, or a proxy before a server that is away
    } catch (e) { /* nothing moves meanwhile */ }
    if (later) await new Promise(done => setTimeout(done, 2000));  // then who shows them asks again, for the track that plays by then
    if (loading !== mine) return;  // another track meanwhile
    loading = null;
    if (later) return;
    if (!data?.levels) { levels = { trackId, bytes: null }; return; }  // remembered: not asked again for this track
    const bin = atob(data.levels);
    const bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    const rate = data.rate || 20;
    levels = { trackId, rate, bytes, db: [0, 1].map(ch => MeterScale.levels(bytes, ch, rate)), full: LevelSums.fullness(bytes, rate) };
  }

  /** dBFS of channel `ch` at `pos` seconds (RMS, averaged: meter-scale.js), and the peak there as the server's byte. */
  function at(ch, pos) {
    if (!levels?.bytes) return { db: -Infinity, peak: 0 };
    const f = pos * levels.rate;
    return { db: MeterScale.levelAt(levels.db[ch], f), peak: levels.bytes[Math.floor(f) * 4 + 2 + ch] || 0 };
  }

  /** How full the speaker's waves are at `pos`, 0..1; null: no levels of this track here. */
  const full = (trackId, pos) => (levels?.trackId === trackId && levels.bytes ? levels.full[Math.floor(pos * levels.rate)] ?? 0 : null);

  /** The position the speakers are at: the server's precise position on this page's time, less the device's delay. */
  function position(s) {
    const delay = (s?.meters?.delay_ms || 0) / 1000;
    if (s?.track && s.renderer?.udn === BrowserPlayer.udn) {
      const p = BrowserPlayer.position();  // playing in this page: its own clock is exact
      if (p !== null) return p - delay;
    }
    const c = s?.clock;
    if (c && serverOffset !== null) {
      const p = c.position + ((Date.now() + serverOffset) / 1000 - c.at);
      return Math.min(p, s.track?.duration || p) - delay;
    }
    return (typeof _expected === 'function' ? _expected() : s?.position || 0) - delay;  // not precise yet (the first seconds of a track): the bar's position
  }

  return { want, at, full, position, forget: () => { levels = loading = null; } };
})();

const PlayingIcon = (() => {
  const SETTLED = 3000;  // ms of a track before its levels are asked for: who goes through an album asks for none
  const EACH = 33;       // ms between two pictures: the levels are 20 a second
  const LINES = ':is(.track-current, .pl-line.current, .queue-row.current) .playing-icon';
  const seen = new Set();  // those on the screen
  let eyes = null, since = null, raf = 0, last = 0, now = 0;

  // the speaker of Bootstrap Icons (volume-up-fill, MIT) in four pieces: itself, and the waves from the inner one on
  const html = (cls = '') => `<svg class="playing-icon ${cls}" viewBox="0 0 16 16" fill="currentColor" role="img" aria-label="Playing"><path d="M6.717 3.55A.5.5 0 0 1 7 4v8a.5.5 0 0 1-.812.39L3.825 10.5H1.5A.5.5 0 0 1 1 10V6a.5.5 0 0 1 .5-.5h2.325l2.363-1.89a.5.5 0 0 1 .529-.06"/><path class="wave" d="M8.707 11.182A4.5 4.5 0 0 0 10.025 8a4.5 4.5 0 0 0-1.318-3.182L8 5.525A3.5 3.5 0 0 1 9.025 8 3.5 3.5 0 0 1 8 10.475z"/><path class="wave" d="M10.121 12.596A6.48 6.48 0 0 0 12.025 8a6.48 6.48 0 0 0-1.904-4.596l-.707.707A5.48 5.48 0 0 1 11.025 8a5.48 5.48 0 0 1-1.61 3.89z"/><path class="wave" d="M11.536 14.01A8.47 8.47 0 0 0 14.026 8a8.47 8.47 0 0 0-2.49-6.01l-.708.707A7.48 7.48 0 0 1 13.025 8c0 2.071-.84 3.946-2.197 5.303z"/></svg>`;

  const _show = (el, waves) => el.querySelectorAll('.wave').forEach((w, i) => { w.style.opacity = waves ? waves[i].toFixed(2) : ''; });

  /** Is it on top there? Not under the Now Playing screen, a window, or the drawer, which is as wide as a phone. */
  function _uncovered(el) {
    const b = el.getBoundingClientRect(), top = document.elementFromPoint(b.left + b.width / 2, b.top + b.height / 2);
    return !!top && el.closest('.track-row, .pl-line, .queue-row').contains(top);
  }

  /** Those that somebody can see. */
  function _inSight() {
    for (const el of seen) if (!el.isConnected) seen.delete(el);
    return document.hidden ? [] : [...seen].filter(el => el.matches(LINES) && _uncovered(el));
  }

  function _track() {
    const s = playerState, t = s?.track;
    return s?.playing && t && !s.external && motionOk() && (!isEpisode(t) || t.meters) ? t.id : null;
  }

  function _frame(ts) {
    raf = 0;
    const id = _track(), icons = _inSight();
    if (!icons.length || SoundLevels.full(id, 0) === null) return look();  // at rest until the next state of the player
    raf = requestAnimationFrame(_frame);
    if (ts - last < EACH) return;
    now = LevelSums.follow(now, SoundLevels.full(id, SoundLevels.position(playerState)), Math.min(0.2, (ts - last) / 1000));
    last = ts;
    icons.forEach(el => _show(el, LevelSums.waves(now)));
  }

  /** What plays, or what is drawn, may have changed: with each state of the player (player.js), and when a line comes into sight. */
  function look() {
    const icons = document.querySelectorAll(LINES);
    if (window.IntersectionObserver) {
      eyes ||= new IntersectionObserver(es => {
        es.forEach(e => (e.isIntersecting ? seen.add(e.target) : seen.delete(e.target)));
        look();
      });
      icons.forEach(el => { if (!el.dataset.watched) { el.dataset.watched = '1'; eyes.observe(el); } });
    }
    const id = _track();
    if (id !== since?.id) since = id === null ? null : { id, at: performance.now() };
    if (id === null || SoundLevels.full(id, 0) === null) icons.forEach(el => _show(el, null));  // still
    if (raf || id === null || !_inSight().length) return;
    if (SoundLevels.full(id, 0) !== null) raf = requestAnimationFrame(_frame);
    else if (performance.now() - since.at >= SETTLED) SoundLevels.want(id);
  }

  return { html, look };
})();

if (typeof module !== 'undefined') module.exports = LevelSums;
