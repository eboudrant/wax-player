// ─────────────────────────────────────────────────────────────────
//  WAVEFORM: SoundCloud style seek bar
//  The server measures each track's loudness once (server/waveform.py); the seek bar draws it as mirrored bars, the
//  played part in the accent color, the part up to the pointer lighter on hover. Click or drag to seek (player.js).
//  An episode's is made while its file comes to the server: the part so far is shown, and grows from left to right, without a stop (wave-front.js).
//  Without a waveform (other source, file that cannot be read) the plain seek line stays.
// ─────────────────────────────────────────────────────────────────

const Waveform = (() => {
  const BAR = 2;
  const GAP = 1;
  // a theme can ask for blocks (--wx-wave-block: their width in pixels, heights in whole blocks) and a pointer where the
  // played part ends (--wx-wave-pointer: its colour)
  const SPLIT = 0.68;  // the bars above the base line; the reflection below takes the rest
  const RISES = 300, SETTLES = 400;  // ms: a part that has just come, and the last step, when all of it is there
  let wave = null;      // { trackId, points, until }: one shape, drawn in every seek bar. until: it goes so far, in seconds; none: it is whole
  let front = null;     // WaveFront: how far it is shown, which is behind what is here. Of `wave` only; null: all of it that is here
  let asked = '';       // the part that was asked for last: which episode, and how far it had come
  let plain = null;     // the episode that was seen without any: its first part rises, one that was there before simply stands
  let loadingId = null;
  let room = false;     // an episode plays: its waveform can come while it does, so its place is kept free
  let comes = null;     // the episode whose waveform is being made
  let waits = false;    // a waveform is there, and a finger on the seek bar
  let none = null;  // the track that has no waveform: the state comes each second, and the server would look at the file each time

  // the colours of the played part, the hovered part ahead, the hovered part behind, the rest: the canvas's own
  // wax-design tokens (--wx-wave-*, styles.css), so each seek bar takes the colours of the theme it is in
  function _colors(c) {
    const s = getComputedStyle(c);
    const v = name => s.getPropertyValue(`--wx-wave-${name}`).trim();
    return {
      played: WaxDesign.color(v('played')),
      playedAhead: WaxDesign.color(v('ahead')),
      hovered: WaxDesign.color(v('hover'), v('hover-alpha')),
      rest: WaxDesign.color(v('rest'), v('rest-alpha')),
      block: Math.max(0, Math.round(Number(v('block')) || 0)),
      pointer: v('pointer') === 'none' ? '' : WaxDesign.color(v('pointer')),
    };
  }

  // the seek bars with a waveform: the player bar, and the Now Playing screen
  // px: the played part's edge as last drawn (playedEdge in helpers.js; -1: nothing drawn)
  const TARGETS = {
    bar: { seek: 'np-seek', canvas: 'np-wave', pos: 0, dur: 0, hover: null, cache: null, px: -1 },
    full: { seek: 'npf-seek', canvas: 'npf-wave', pos: 0, dur: 0, hover: null, cache: null, px: -1 },
  };
  const el = id => document.getElementById(id);

  async function _load(trackId) {
    if (loadingId === trackId || (wave?.trackId === trackId && !wave.until) || none === trackId) return;
    loadingId = trackId;
    let data = null, there = false;
    try {
      const r = await fetch(`/api/tracks/${trackId}/waveform`);
      if (r.ok) data = await r.json();
      there = ![502, 503, 504].includes(r.status);  // the server's own word
    } catch (e) { /* plain seek line */ }
    if (loadingId !== trackId) return;  // the track changed meanwhile
    loadingId = null;
    const grew = front && wave?.trackId === trackId;
    wave = data && Array.isArray(data.points) && data.points.length ? { trackId, points: data.points } : null;
    if (!grew || !wave) front = null;
    else WaveFront.whole(front, performance.now(), _length());
    if (!wave && there) none = trackId;
    asked = '';  // a part that comes now is asked for anew
    _mode();
  }

  /** The part so far of one that is being made. */
  async function _part(trackId, step) {
    if (loadingId || !Object.values(TARGETS).some(t => t.dur) || asked === `${trackId} ${step}`) return;
    asked = `${trackId} ${step}`;
    let data = null;
    try {
      const r = await fetch(`/api/tracks/${trackId}/waveform?part=1`);
      if (r.ok) data = await r.json();
    } catch (e) { /* with the next part */ }
    if (comes !== trackId || loadingId || !data?.points?.length || (wave && !(data.until > wave.until))) return;  // meanwhile another, or all of it
    const first = !wave, now = performance.now();
    wave = { trackId, points: data.points, until: data.until };
    if (!motionOk()) front = null;
    else if (first || !front) front = WaveFront.begin(now, plain === trackId ? 0 : data.until, data.until);  // what was there when the page was opened simply stands
    else WaveFront.more(front, now, data.until);
    if (first) _mode(); else draw();
  }

  const _length = () => Math.max(...Object.values(TARGETS).map(t => t.dur));
  const _held = () => Object.values(TARGETS).some(t => el(t.seek)?.classList.contains('dragging'));

  function _mode() {
    const seeks = Object.values(TARGETS).map(t => el(t.seek)).filter(Boolean);
    waits = !!wave && _held();  // not under a finger: when it lets go
    if (waits) return;
    const tall = !!wave || room;
    for (const e of seeks) {
      if (e.classList.contains('tall') !== tall) {
        e.classList.toggle('tall', tall);
        if (e.id === TARGETS.full.seek && typeof NowPlaying !== 'undefined') NowPlaying.fitSoon();  // as high as there is room
      }
      e.classList.toggle('wave', !!wave);
    }
    document.body.classList.toggle('np-tall-seek', tall);  // the bar is taller: dialogs keep clear of it
    draw();
  }

  function update(s) {
    const t = s?.track;
    const had = room;
    room = !!t && !s.external && isEpisode(t);
    comes = room && !t.waveform && t.waveform_part ? t.id : null;
    if (comes) {
      loadingId = null;
      if (none === comes) none = null;  // there was none, and now there will be
      const other = wave && (wave.trackId !== comes || !wave.until);  // of another track, or of the file that played before
      if (other) wave = front = null;
      if (other) asked = '';
      if (waits || room !== had || other) _mode();
      else if (wave && !_held() && Object.values(TARGETS).some(x => x.cache && x.cache.wave !== wave)) draw();  // what came under a finger
      _part(comes, t.waveform_part);
      return;
    }
    if (!t || s.external || (isEpisode(t) && !t.waveform)) {  // an episode has one a while after it was played first
      plain = room ? t.id : null;
      asked = '';
      loadingId = null;
      if (wave?.until && wave.trackId === t?.id && _held()) return;  // the part was dropped: at the next look after the finger let go
      wave = front = null;
      _mode();
      return;
    }
    if (waits) _mode();
    if (wave?.trackId !== t.id) {
      if (wave || room !== had) { wave = front = null; _mode(); }  // never show the previous track's shape
      _load(t.id);
    } else if (wave.until) _load(t.id);  // all of it is there: the part stays until it has come
  }

  /** Where the track is, for one seek bar ('bar': the player bar, 'full': the Now Playing screen, which previews drags). */
  function setPosition(p, d, which = 'bar') {
    const t = TARGETS[which];
    t.pos = p || 0;
    t.dur = d || 0;
    if (!wave) return;
    // called on every frame: drawn again only when the played part's edge moves, by a part of a pixel
    const c = el(t.canvas);
    if (c && playedEdge(t.pos, t.dur, c.clientWidth) === t.px && c.width === Math.round(c.clientWidth * (window.devicePixelRatio || 1))) return;
    _draw(t);
  }

  /** Bar heights (0..1) for n bars: the loudest point of each bar's share of the track. What is still to come is a flat line. */
  function _bars(n, dur) {
    const pts = wave.points;
    const all = wave.until ? pts.length * Math.max(1, dur / wave.until) : pts.length;  // as many points as the whole of it will have
    const out = new Float32Array(n);
    for (let i = 0; i < n; i++) {
      const from = Math.floor((i * all) / n);
      const to = Math.max(from + 1, Math.floor(((i + 1) * all) / n));
      let m = 0;
      for (let k = from; k < to; k++) if (pts[k] > m) m = pts[k];
      out[i] = Math.max(0.04, Math.pow(m / 255, 1.6));  // curve: louder and quieter passages stand apart
    }
    return out;
  }

  /** The heights at this moment: behind the front what is here, and the last step, when the loudest place is known, is soft as well. */
  function _now(c) {
    const bars = _settled(c);
    return front && c.dur ? bars.map((b, i) => 0.04 + (b - 0.04) * WaveFront.stands(front, (i + 0.5) / c.n * c.dur, c.dur)) : bars;
  }

  function _settled(c) {
    if (!c.rises) return c.bars;
    const x = (performance.now() - c.rises.at) / c.rises.ms;
    if (x >= 1) {
      c.rises = null;
      return c.bars;
    }
    const e = 1 - (1 - x) ** 3;
    return c.bars.map((b, i) => c.rises.from[i] + (b - c.rises.from[i]) * e);
  }

  function draw() {
    for (const t of Object.values(TARGETS)) _draw(t);
  }

  /** Drawn again in a moment: fifteen times a second are enough for a front that moves so slowly, for minutes; thirty for what is over soon. */
  function _again(t, now) {
    if (t.next) return;
    const pause = t.cache.rises || front.ends ? 30 : 62;
    const look = at => {
      if (at - now < pause) t.next = requestAnimationFrame(look);
      else { t.next = 0; _draw(t); }
    };
    t.next = requestAnimationFrame(look);
  }

  function _draw(t) {
    const c = el(t.canvas);
    if (!c || !wave || c.offsetParent === null) return;
    const dpr = window.devicePixelRatio || 1;
    const w = c.clientWidth;
    const h = c.clientHeight;
    if (!w || !h) return;
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) {
      c.width = Math.round(w * dpr);
      c.height = Math.round(h * dpr);
    }
    const ctx = c.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    const colors = _colors(c);
    const bw = colors.block || BAR;
    const gap = colors.block ? Math.max(1, Math.round(colors.block / 2)) : GAP;
    const step = h2 => (colors.block ? Math.max(colors.block, Math.ceil(h2 / colors.block) * colors.block) : h2);
    const n = Math.max(1, Math.floor((w + gap) / (bw + gap)));
    if (!t.cache || t.cache.wave !== wave || t.cache.n !== n || (wave.until && t.cache.dur !== t.dur)) {  // redrawn every frame
      const was = t.cache?.wave.trackId === wave.trackId && t.cache.n === n && t.cache.wave.until ? t.cache : null;
      if (!was || !_held()) {  // nothing moves under a finger
        t.cache = { wave, n, dur: t.dur, bars: _bars(n, t.dur) };
        const from = was ? _settled(was) : null;
        if (from && motionOk()) t.cache.rises = { from, at: performance.now(), ms: wave.until ? RISES : SETTLES };
      }
    }
    const now = performance.now();
    if (front && now > front.moved && !WaveFront.move(front, now, _length(), _held())) front = null;  // once for both seek bars
    const bars = _now(t.cache);
    if (t.cache.rises || front) _again(t, now);
    const base = Math.round(h * SPLIT);
    const hover = t.hover;
    // the played part ends at the exact place, inside a bar if need be: the bars are drawn twice, the played colors
    // clipped to the left of that pixel
    const edge = t.dur ? Math.min(1, t.pos / t.dur) * w : 0;
    t.px = playedEdge(t.pos, t.dur, w);
    const paint = (played) => {
      for (let i = 0; i < n; i++) {
        const x = i * (bw + gap);
        if (played ? x >= edge : x + bw <= edge) continue;
        const at = (i + 0.5) / n;
        if (played) ctx.fillStyle = hover !== null && at > hover ? colors.playedAhead : colors.played;
        else ctx.fillStyle = hover !== null && at <= hover ? colors.hovered : colors.rest;
        const up = Math.min(base - 1, step(Math.max(1, bars[i] * (base - 1))));
        const down = Math.min(h - base - 1, step(Math.max(1, bars[i] * (h - base - 1))));
        ctx.globalAlpha = 1;
        ctx.fillRect(x, base - up, bw, up);
        ctx.globalAlpha = 0.45;  // reflection
        ctx.fillRect(x, base + (colors.block ? Math.min(2, h - base - 1) : 1), bw, down);
      }
    };
    paint(false);
    if (edge > 0) {
      ctx.save();
      ctx.beginPath();
      ctx.rect(0, 0, edge, h);
      ctx.clip();
      ctx.clearRect(0, 0, edge, h);
      paint(true);
      ctx.restore();
    }
    ctx.globalAlpha = 1;
    if (colors.pointer && t.dur) {  // the pointer of a tuning dial, where the played part ends
      ctx.fillStyle = colors.pointer;
      ctx.fillRect(Math.round(Math.min(w - 2, Math.max(0, edge - 1))), 0, 2, h);
    }
  }

  /** A piece of the waveform, larger, in a canvas of its own: `at` says which second is at which pixel. False: there is no waveform. */
  function piece(c, dur, at) {
    const dpr = window.devicePixelRatio || 1, w = c.clientWidth, h = c.clientHeight;
    if (!wave || wave.until || !dur || !w || !h) return false;
    c.width = Math.round(w * dpr);
    c.height = Math.round(h * dpr);
    const ctx = c.getContext('2d'), pts = wave.points, base = Math.round(h * SPLIT);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.fillStyle = _colors(c).rest;
    for (let x = 0; x < w; x += BAR + GAP) {
      const p = Math.min(pts.length - 1, Math.max(0, at(x + BAR / 2) / dur * pts.length - 0.5)), i = Math.floor(p);
      const loud = Math.max(0.04, Math.pow((pts[i] + (p - i) * ((pts[i + 1] ?? pts[i]) - pts[i])) / 255, 1.6));  // between two points: from one to the other
      ctx.globalAlpha = 1;
      ctx.fillRect(x, base - Math.max(1, loud * (base - 1)), BAR, Math.max(1, loud * (base - 1)));
      ctx.globalAlpha = 0.45;
      ctx.fillRect(x, base + 1, BAR, Math.max(1, loud * (h - base - 1)));
    }
    return true;
  }

  function init() {
    for (const t of Object.values(TARGETS)) {
      const seek = el(t.seek);
      if (!seek) continue;
      const ratio = e => {
        const r = seek.getBoundingClientRect();
        return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width));
      };
      seek.addEventListener('pointermove', e => {
        if (!wave || e.pointerType === 'touch') return;
        t.hover = ratio(e);
        _draw(t);
      });
      seek.addEventListener('pointerleave', () => { t.hover = null; if (wave) _draw(t); });
      if (window.ResizeObserver) new ResizeObserver(() => _draw(t)).observe(seek);
    }
  }

  document.addEventListener('wx-themechange', () => draw());  // the theme changed: its colours

  return { update, setPosition, draw, piece, init };
})();
