// ─────────────────────────────────────────────────────────────────
//  NOW PLAYING SCREEN (#now): what plays, big buttons, two analog meters. Made for a tablet on a stand, a phone in the car
//  or a screen across the room: everything is large, the screen stays on while it is open, Up next and History open
//  beside it (the same drawer as elsewhere).
//  The needles follow the levels the server measured in the file (server/meters.py), per channel, at the position the
//  sound is at: the server's precise position (state.clock, player.PositionClock) on this page's time (serverOffset),
//  less the device's delay set in Settings. They show the music's own level, as a streamer's own meters do: the volume
//  plays no part. The dial reads dB below digital full scale (meter-scale.js: 0 dB is 0 dBFS RMS), from -40 to +3 (the
//  blue face from -60), spaced as on a real meter, so mastered music swings around the middle of the dial, short of the
//  red; the device's sensitivity (Settings) makes the needles go a smaller or larger part of their way. They swing like
//  a VU meter (IEC 60268-17: 99% of a level in 300 ms, about 1% overshoot) over a level averaged on 250 ms, and a lamp
//  lights on peaks near full scale in the recording.
// ─────────────────────────────────────────────────────────────────

const NowPlaying = (() => {
  const SCALE_MIN = MeterScale.SCALE_MIN.warm;  // the scale, in dB: -40 at rest, 0 where the red starts, +3 at the end
  const SCALE_MAX = MeterScale.SCALE_MAX;
  const BLUE_MIN = MeterScale.SCALE_MIN.blue;   // the blue power meters: -60 dB to +3 dB, a watts scale above
  const SWING_DEG = 47;        // the needle travels from -47 to +47 degrees
  const PEAK_BYTE = (60 - 1) * 4;   // peak above -1 dBFS: the lamp lights
  const STAGE_KEY = 'wp.npStage';   // what the big area shows: the cover or the meters
  const SIDE_KEY = 'wp.npSide';     // the cover, or the album's details in its place

  let open = false;
  let needles = [{ x: 0, v: 0, lamp: 0 }, { x: 0, v: 0, lamp: 0 }];
  let light = 0;               // the meters' lamps: on while playing, dim when paused
  let lastFrame = 0;
  let raf = 0;
  let wakeLock = null;
  let seekDrag = null;         // { pointerId, pos } while the seek bar is dragged; `dot`: pressed, not moved yet, on a bookmark (bookmarks.js)
  let wanted = localStorage.getItem(STAGE_KEY) === 'meters' ? 'meters' : 'cover';
  let stage = wanted;          // what it shows now: an episode without meters, its cover
  let episodeHas = null;       // { id, stage, small, button }: the meters of the episode that plays (np-layout.js); null: not one
  const pressed = new Set();   // the fingers, or the mouse, that are down: nothing changes place meanwhile
  let waits = false;           // what is to change place when it lets go
  let side = localStorage.getItem(SIDE_KEY) === 'details' ? 'details' : 'cover';
  let returnHash = '';         // where Close goes back to when the screen was opened from a link

  const $ = id => document.getElementById(id);

  // ── levels ──────────────────────────────────────────────

  /** dBFS of channel `ch` at `pos` seconds, and whether a peak is near full scale (sound-levels.js). */
  function _level(ch, pos) {
    const { db, peak } = SoundLevels.at(ch, pos);
    return { db, peak: peak >= PEAK_BYTE };
  }

  /** dB on the dial -> its place 0..1 (meter-scale.js): the start and the spacing depend on the face. */
  const _travel = db => MeterScale.travel(db, _face());

  // ── drawing ─────────────────────────────────────────────

  function _size(c) {
    const dpr = window.devicePixelRatio || 1;
    const w = c.clientWidth;
    const h = c.clientHeight;
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) {
      c.width = Math.round(w * dpr);
      c.height = Math.round(h * dpr);
    }
    return { w, h, dpr };
  }

  const MARKS = [[-40, '40'], [-35, ''], [-30, '30'], [-25, ''], [-20, '20'], [-15, ''], [-10, '10'], [-5, '5'], [0, '0'], [3, '+3']];

  // ── faces: the look of the meters, set by the app's theme (--wx-meter-face in styles.css): warm or blue, drawn here, or one
  // of meter-faces.js ──

  const FACE_NAMES = ['warm', 'blue', ...MeterFaces.names];
  let _faceName = 'warm';
  const _face = () => _faceName;
  function _readFace() {
    const f = WaxDesign.token($('np-full'), 'meter-face');
    _faceName = FACE_NAMES.includes(f) ? f : 'warm';
  }

  // wax-design: meter face materials: begin. The colours of the two faces, as drawn objects (a backlit card, blue glass):
  // they belong to the drawings, not to a theme; the warm face's card, band and letter take the theme's roles (_faceRoles).
  const FACES = {
    warm: {
      glow: ['253 226 184', '225 193 152', '150 118 82'],  // the backlight, centre to edge
      ink: '43 33 24', red: '176 42 30', lampOn: '240 70 50', lampOff: '90 40 32', lampHalo: '255 80 50', needle: '31 23 18',
    },
    blue: {
      glass: '3 4 5', window: '1 3 12', glow: ['66 104 255', '52 84 238', '34 56 196'], ink: '6 10 48', shadow: '0 4 30',
      needle: '3 4 10', engraving: '196 210 232', gloss: '255 255 255', shade: '0 0 0',
    },
  };
  // wax-design: meter face materials: end

  // the theme's colours on the warm face, read from the tokens when the screen shows its theme (_showTheme)
  let _faceRoles = null;
  function _readFaceRoles() {
    const t = name => WaxDesign.token($('npf-meters'), name);
    _faceRoles = { card: t('surface-low'), band: t('surface'), line: t('outline-v'), letter: t('primary-dim'), font: t('font-body') };
    return _faceRoles;
  }

  function _drawMeter(c, ch) {
    const { w, h, dpr } = _size(c);
    if (!w || !h) return;
    const ctx = c.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    c.dataset.face = _face();  // the screenshot tests read it
    if (_face() === 'blue') return _drawBlue(c, ch, ctx, w, h);
    const n0 = needles[ch];
    if (MeterFaces.draw(_face(), ctx, w, h, { ch, x: n0.x, lamp: n0.lamp, light, travel: _travel, power: playerState?.meters?.power_w || 150 })) return;
    const r = Math.min(10, h * 0.06);
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(0, 0, w, h, r);
    ctx.clip();
    // the face, lit from behind: warm when playing, nearly dark when not
    const F = FACES.warm;
    const roles = _faceRoles || _readFaceRoles();
    const lit = 0.18 + 0.82 * light;
    const g = ctx.createRadialGradient(w / 2, h * 0.75, h * 0.1, w / 2, h * 0.6, w * 0.75);
    g.addColorStop(0, WaxDesign.color(F.glow[0], lit));
    g.addColorStop(0.6, WaxDesign.color(F.glow[1], lit * 0.92));
    g.addColorStop(1, WaxDesign.color(F.glow[2], lit * 0.85));
    ctx.fillStyle = WaxDesign.color(roles.card);
    ctx.fillRect(0, 0, w, h);
    ctx.fillStyle = g;
    ctx.fillRect(0, 0, w, h);

    const px = w / 2;
    const py = h * 1.08;                  // the pivot, under the bottom edge as on a real meter
    const R = Math.min(h * 0.9, w * 0.62);
    const ang = t => ((-SWING_DEG + 2 * SWING_DEG * t) * Math.PI) / 180;
    const at = (t, rad) => [px + Math.sin(ang(t)) * rad, py - Math.cos(ang(t)) * rad];
    const ink = WaxDesign.color(F.ink, 0.35 + 0.6 * lit);
    const red = WaxDesign.color(F.red, 0.35 + 0.6 * lit);

    // scale: the arc, red from 0 VU up
    const arc = (from, to, rad, color, width) => {
      ctx.beginPath();
      ctx.strokeStyle = color;
      ctx.lineWidth = width;
      ctx.arc(px, py, rad, ang(from) - Math.PI / 2, ang(to) - Math.PI / 2);
      ctx.stroke();
    };
    const t0 = _travel(0);
    arc(_travel(SCALE_MIN), t0, R * 0.78, ink, Math.max(1, h * 0.008));
    arc(t0, _travel(3), R * 0.78, red, Math.max(3, h * 0.035));
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.font = `600 ${Math.max(9, h * 0.085)}px ${roles.font}`;
    for (const [vu, label] of MARKS) {
      const t = _travel(vu);
      const [x1, y1] = at(t, R * 0.78);
      const [x2, y2] = at(t, R * (label ? 0.86 : 0.83));
      ctx.beginPath();
      ctx.strokeStyle = vu >= 0 ? red : ink;
      ctx.lineWidth = Math.max(1, h * (label ? 0.012 : 0.008));
      ctx.moveTo(x1, y1);
      ctx.lineTo(x2, y2);
      ctx.stroke();
      if (label) {
        const [lx, ly] = at(t, R * 0.95);
        ctx.fillStyle = vu >= 0 ? red : ink;
        ctx.fillText(label, lx, ly);
      }
    }
    ctx.font = `600 ${Math.max(8, h * 0.07)}px ${roles.font}`;  // the unit, small
    ctx.fillStyle = ink;
    ctx.fillText('dB', px, h * 0.62);

    // the peak lamp
    const n = needles[ch];
    const lx = w - Math.max(14, h * 0.1);
    const ly = Math.max(14, h * 0.1);
    const lr = Math.max(4, h * 0.035);
    ctx.beginPath();
    ctx.arc(lx, ly, lr, 0, Math.PI * 2);
    ctx.fillStyle = n.lamp > 0.02 ? WaxDesign.color(F.lampOn, 0.35 + 0.65 * n.lamp) : WaxDesign.color(F.lampOff, 0.25 + 0.4 * lit);
    if (n.lamp > 0.02) { ctx.shadowColor = WaxDesign.color(F.lampHalo, 0.9); ctx.shadowBlur = lr * 3 * n.lamp; }
    ctx.fill();
    ctx.shadowBlur = 0;

    // the needle
    const [nx, ny] = at(Math.max(-0.02, n.x), R * 0.93);
    ctx.beginPath();
    ctx.strokeStyle = WaxDesign.color(F.needle);
    ctx.lineWidth = Math.max(1.2, h * 0.012);
    ctx.lineCap = 'round';
    ctx.moveTo(px, py);
    ctx.lineTo(nx, ny);
    ctx.stroke();

    // the bottom band hides the pivot; the channel on it
    const band = h * 0.8;
    ctx.fillStyle = WaxDesign.color(roles.band);
    ctx.fillRect(0, band, w, h - band);
    ctx.fillStyle = WaxDesign.color(roles.line, 0.8);
    ctx.fillRect(0, band, w, 1);
    ctx.font = `700 ${Math.max(9, h * 0.075)}px ${roles.font}`;
    ctx.fillStyle = WaxDesign.color(roles.letter);
    ctx.textAlign = 'left';
    ctx.fillText(ch ? 'R' : 'L', Math.max(10, h * 0.07), band + (h - band) / 2);
    ctx.restore();
  }

  /** The theme's meter face on the screen (its classes: the glass panel and the glow of the blue one). */
  function _showTheme() {
    _readFace();
    const face = _face();
    for (const f of FACE_NAMES) $('npf-meters').classList.toggle(`face-${f}`, f === face);
    for (const f of FACE_NAMES) $('np-full').classList.toggle(`face-${f}`, f === face);
    _readFaceRoles();  // the warm face's card, band and letter, in the theme's colours
    if (typeof Waveform !== 'undefined') Waveform.draw();  // the waveform takes the theme's colours
  }
  document.addEventListener('wx-themechange', () => { if (open) _showTheme(); });
  document.addEventListener('wx-textsizechange', () => { if (open) _fitSoon(); });  // the text took more or less room

  // ── Blue glow: the power meter of a classic amplifier: an electric blue window in black glass, one thick
  // shallow scale band broken every 10 dB, watts above it (the rated power at 0 dB, milliwatts as "m"), decibels below,
  // "WATTS" and "DECIBELS" in a thin geometric type, a fine black needle on a pivot well below the window ──

  /** 0.00015 W -> ".15m", 0.015 -> "15m", 0.15 -> ".15", 1.5 -> "1.5", 150 -> "150". */
  function _watts(v) {
    const fmt = x => (x >= 10 ? String(Math.round(x)) : String(Number(x.toPrecision(2))).replace(/^0(?=\.)/, ''));
    return v < 0.03 ? `${fmt(v * 1000)}m` : fmt(v);
  }

  function _drawBlue(c, ch, ctx, w, h) {
    const n = needles[ch];
    const F = FACES.blue;
    const lit = 0.12 + 0.88 * light;
    ctx.fillStyle = WaxDesign.color(F.glass);  // black glass, with the window cut in it
    ctx.fillRect(0, 0, w, h);
    const m = Math.max(4, h * 0.045);
    const wx = m, wy = m, ww = w - 2 * m, wh = h * 0.84 - m;
    const wr = Math.min(6, h * 0.04);
    ctx.save();
    ctx.beginPath();
    ctx.roundRect(wx, wy, ww, wh, wr);
    ctx.clip();
    // the face: an even electric blue, a little brighter in the middle, dark when the amp sleeps
    ctx.fillStyle = WaxDesign.color(F.window);
    ctx.fillRect(wx, wy, ww, wh);
    const g = ctx.createRadialGradient(w / 2, wy + wh * 0.55, wh * 0.1, w / 2, wy + wh * 0.55, ww * 0.62);
    g.addColorStop(0, WaxDesign.color(F.glow[0], lit));
    g.addColorStop(0.7, WaxDesign.color(F.glow[1], lit * 0.97));
    g.addColorStop(1, WaxDesign.color(F.glow[2], lit * 0.94));
    ctx.fillStyle = g;
    ctx.fillRect(wx, wy, ww, wh);

    // the scale: a shallow arc (its centre far below), its ends near the window's sides
    const SWING = 17;  // degrees from the middle to each end of the band
    const half = ww * 0.39;  // room at both ends for the first and last numbers
    const Ra = half / Math.sin((SWING * Math.PI) / 180);
    const ax = w / 2;
    const ay = wy + wh * 0.5 + Ra * Math.cos((SWING * Math.PI) / 180) - wh * 0.02;  // the band's ends sit at mid height
    const angA = t => ((-SWING + 2 * SWING * t) * Math.PI) / 180;
    const onArc = (t, r) => [ax + Math.sin(angA(t)) * r, ay - Math.cos(angA(t)) * r];
    const ink = WaxDesign.color(F.ink, 0.5 + 0.48 * lit);
    const band = Math.max(3, h * 0.04);
    const gap = (Math.max(1.5, h * 0.012) / Ra);  // radians: the breaks in the band at each 10 dB
    ctx.strokeStyle = ink;
    ctx.lineWidth = band;
    ctx.lineCap = 'butt';
    const stops = [];
    for (let db = BLUE_MIN; db <= 0; db += 10) stops.push(db);
    stops.push(SCALE_MAX);
    const bare = [-50, -40];  // breaks in the band without figures: the steps are narrow there
    for (let i = 0; i + 1 < stops.length; i++) {
      const a0 = angA(_travel(stops[i])) + (i ? gap : 0) - Math.PI / 2;
      const a1 = angA(_travel(stops[i + 1])) - (i + 2 < stops.length ? gap : 0) - Math.PI / 2;
      ctx.beginPath();
      ctx.arc(ax, ay, Ra, a0, a1);
      ctx.stroke();
    }
    // the low end turns down a little, as on the face
    const [ex, ey] = onArc(0, Ra);
    ctx.beginPath();
    ctx.lineWidth = Math.max(1.5, band * 0.45);
    ctx.moveTo(ex - band * 0.1, ey - band * 0.4);
    ctx.lineTo(ex - band * 0.55, ey + band * 0.7);
    ctx.stroke();

    const font = size => `300 ${Math.max(7, size)}px "Avenir Next", Avenir, Futura, "Century Gothic", "Trebuchet MS", sans-serif`;
    ctx.fillStyle = ink;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    const power = playerState?.meters?.power_w || 150;
    ctx.font = font(h * 0.082);
    for (const db of stops) {
      const t = _travel(db);
      const [ux, uy] = onArc(t, Ra + band * 0.5 + h * 0.07);
      const last = db === SCALE_MAX;
      if (last) {  // twice the power, written along the end of the band
        ctx.save();
        const [qx, qy] = onArc(t, Ra);
        ctx.translate(qx + h * 0.02, qy + h * 0.04);
        ctx.rotate((SWING + 22) * Math.PI / 180);
        ctx.font = font(h * 0.062);
        ctx.fillText(_watts(power * 2), h * 0.03, 0);
        ctx.restore();
        continue;
      }
      if (bare.includes(db)) continue;
      ctx.fillText(_watts(power * Math.pow(10, db / 10)), ux, uy);
      const [dx, dy] = onArc(t, Ra - band * 0.5 - h * 0.075);
      ctx.fillText(db === 0 ? '0' : String(db), dx, dy);
    }
    ctx.font = font(h * 0.082);
    ctx.letterSpacing = `${Math.max(1, h * 0.012)}px`;
    ctx.fillText('WATTS', w / 2, wy + wh * 0.13);
    ctx.fillText('DECIBELS', w / 2, wy + wh * 0.86);
    ctx.letterSpacing = '0px';

    // the needle: from a pivot well below the window, through the point of the scale it reads, fine and black
    const px = w / 2;
    const py = wy + wh * 1.55;
    const [tx, ty] = onArc(Math.max(-0.02, n.x), Ra);
    const dx = tx - px, dy = ty - py;
    const len = Math.hypot(dx, dy);
    const reach = len + h * 0.16;
    const nx = px + (dx / len) * reach, ny = py + (dy / len) * reach;
    ctx.lineCap = 'round';
    ctx.save();
    ctx.translate(h * 0.01, h * 0.014);
    ctx.beginPath();
    ctx.strokeStyle = WaxDesign.color(F.shadow, 0.25 * lit);
    ctx.lineWidth = Math.max(1.5, h * 0.012);
    ctx.filter = `blur(${Math.max(1, h * 0.007)}px)`;
    ctx.moveTo(px, py);
    ctx.lineTo(nx, ny);
    ctx.stroke();
    ctx.restore();
    ctx.beginPath();
    ctx.strokeStyle = WaxDesign.color(F.needle);
    ctx.lineWidth = Math.max(1, h * 0.0085);
    ctx.moveTo(px, py);
    ctx.lineTo(nx, ny);
    ctx.stroke();

    // the window's edge, shaded: the face sits behind the glass
    const edge = ctx.createLinearGradient(0, wy, 0, wy + wh);
    edge.addColorStop(0, WaxDesign.color(F.shade, 0.45));
    edge.addColorStop(0.1, WaxDesign.color(F.shade, 0));
    edge.addColorStop(0.88, WaxDesign.color(F.shade, 0));
    edge.addColorStop(1, WaxDesign.color(F.shade, 0.4));
    ctx.fillStyle = edge;
    ctx.fillRect(wx, wy, ww, wh);
    ctx.restore();
    ctx.lineWidth = Math.max(1, h * 0.008);
    ctx.strokeStyle = WaxDesign.color(F.shade, 0.8);
    ctx.beginPath();
    ctx.roundRect(wx, wy, ww, wh, wr);
    ctx.stroke();

    // the channel, engraved in the glass under the window
    ctx.font = font(h * 0.05);
    ctx.letterSpacing = `${Math.max(1, h * 0.012)}px`;
    ctx.fillStyle = WaxDesign.color(F.engraving, 0.5);
    ctx.fillText(ch ? 'RIGHT' : 'LEFT', w / 2, h * 0.92);
    ctx.letterSpacing = '0px';

    // the glass: a soft reflection across the top
    const gloss = ctx.createLinearGradient(0, 0, w * 0.35, h * 0.9);
    gloss.addColorStop(0, WaxDesign.color(F.gloss, 0.09));
    gloss.addColorStop(0.45, WaxDesign.color(F.gloss, 0.02));
    gloss.addColorStop(0.46, WaxDesign.color(F.gloss, 0));
    ctx.fillStyle = gloss;
    ctx.fillRect(0, 0, w, h);
  }

  // ── animation ───────────────────────────────────────────

  function _frame(ts) {
    raf = 0;
    if (!open) return;
    const dt = lastFrame ? Math.min(0.05, (ts - lastFrame) / 1000) : 0;
    lastFrame = ts;
    const s = playerState;
    const playing = !!(s?.playing && s.track && !s.external);
    const pos = SoundLevels.position(s);
    const lamps = s?.track && s.connected !== false ? (playing ? 1 : 0.45) : 0;  // off: nothing to play, or the device sleeps
    light += (lamps - light) * Math.min(1, dt * 4);
    let moving = Math.abs(light - lamps) > 0.01;
    for (const ch of [0, 1]) {
      const n = needles[ch];
      const lv = playing ? _level(ch, pos) : { db: -Infinity, peak: false };
      const target = MeterScale.needle(lv.db, _face(), s?.meters?.sensitivity ?? 100);  // the music's own level: the volume plays no part
      MeterScale.swing(n, target, dt);
      n.lamp = lv.peak ? 1 : Math.max(0, n.lamp - dt * 2.5);
      if (Math.abs(n.v) > 0.001 || Math.abs(target - n.x) > 0.002 || n.lamp > 0) moving = true;
    }
    document.querySelectorAll('#np-full .npf-meter').forEach(c => {
      _drawMeter(c, Number(c.dataset.ch));
      c.dataset.travel = needles[Number(c.dataset.ch)].x.toFixed(2);  // the screenshot tests read it
    });
    _showPosition(_barPosition());
    Lyrics.tick(playing && Date.now() > _holdUntil ? pos : _barPosition());  // after a jump the place that was asked for, until the device is there
    if (playing || moving) raf = requestAnimationFrame(_frame);  // at rest: nothing to redraw until the next update
    else lastFrame = 0;
  }

  function _kick() {
    if (open && !raf) raf = requestAnimationFrame(_frame);
  }

  function _barPosition() {
    return typeof _expected === 'function' ? _expected() : playerState?.position || 0;
  }

  // ── position and seeking ────────────────────────────────

  function _duration() {
    const s = playerState;
    return s?.track?.duration || (s?.external ? s.now?.duration : 0) || 0;
  }

  function _showPosition(pos) {
    const dur = _duration();
    if (seekDrag && !seekDrag.dot) pos = seekDrag.pos;
    const pct = dur ? Math.min(100, Math.max(0, (pos / dur) * 100)) : 0;
    $('npf-fill').style.width = `${pct}%`;
    $('npf-thumb').style.left = `${pct}%`;
    const p = dur ? fmtDuration(pos) : '';
    const d = !dur ? '' : isEpisode(playerState?.track) ? `\u2212${fmtDuration(Math.max(0, dur - pos))}` : fmtDuration(dur);  // an episode: what is left
    if ($('npf-pos').textContent !== p) $('npf-pos').textContent = p;
    if ($('npf-dur').textContent !== d) $('npf-dur').textContent = d;
    const seek = $('npf-seek');  // every frame: the attributes only when they change
    const max = String(Math.round(dur));
    const now = String(Math.round(pos));
    if (seek.getAttribute('aria-valuemax') !== max || seek.getAttribute('aria-valuenow') !== now) {
      seek.setAttribute('aria-valuemax', max);
      seek.setAttribute('aria-valuenow', now);
      seek.setAttribute('aria-valuetext', say('player.time_of', { at: fmtDuration(pos), length: fmtDuration(dur) }));  // not "83"
    }
    if (typeof Waveform !== 'undefined') Waveform.setPosition(pos, dur, 'full');  // the waveform, when the track has one
  }

  const DRAGS = 6;  // px: a finger that moved less has tapped

  function _initSeek() {
    const seek = $('npf-seek');
    attachSeekTip(seek, () => playerState?.track?.duration || 0);
    const posAt = e => {
      const r = seek.getBoundingClientRect();
      return Math.min(1, Math.max(0, (e.clientX - r.left) / r.width)) * (playerState?.track?.duration || 0);
    };
    const xOf = e => e.clientX - seek.getBoundingClientRect().left;
    seek.addEventListener('pointerdown', e => {
      if (!playerState?.track?.duration || e.button > 0 || (seekDrag && !e.isPrimary)) return;  // one finger has it
      e.preventDefault();
      seek.setPointerCapture(e.pointerId);
      seek.classList.add('dragging');
      Jumps.drop();
      const dot = Bookmarks.press(xOf(e), seek.clientWidth, e.pointerType);
      seekDrag = { pointerId: e.pointerId, pos: posAt(e), track: playerState.track.id, from: e.clientX, still: true, dot };
      if (!dot) _showPosition(seekDrag.pos);
    });
    seek.addEventListener('pointermove', e => {
      if (!seekDrag) return e.pointerType === 'touch' ? undefined : Bookmarks.hover(xOf(e), seek.clientWidth);
      if (e.pointerId !== seekDrag.pointerId) return;
      if (seekDrag.still && Math.abs(e.clientX - seekDrag.from) >= DRAGS) seekDrag.still = seekDrag.dot = false;
      if (seekDrag.dot) return;
      seekDrag.pos = (seekDrag.still ? null : Bookmarks.drag(xOf(e), seek.clientWidth)) ?? posAt(e);  // a drag snaps to a bookmark
      _showPosition(seekDrag.pos);
    });
    seek.addEventListener('pointerleave', () => { if (!seekDrag) Bookmarks.hover(null); });
    const end = (e, commit) => {
      if (!seekDrag || e.pointerId !== seekDrag.pointerId) return;
      const { pos, track, dot } = seekDrag;
      seekDrag = null;
      seek.classList.remove('dragging');
      if (Bookmarks.lift(commit) || dot) commit = false;  // it was for a bookmark: the music stays where it is
      if (commit && playerState?.track?.id === track) _seekCommand(pos);  // not in the next one, which began meanwhile
      _kick();
    };
    seek.addEventListener('pointerup', e => end(e, true));
    seek.addEventListener('pointercancel', e => end(e, false));
    seek.addEventListener('keydown', e => {
      const dur = playerState?.track?.duration;
      const step = { ArrowLeft: -10, ArrowRight: 10 }[e.key], mark = { PageDown: -1, PageUp: 1 }[e.key];
      if (dur && mark && Bookmarks.next(mark)) return e.preventDefault();
      if (!dur || !step) return;
      e.preventDefault();
      _seekCommand(Math.min(dur - 1, Math.max(0, _expected() + step)));
      _kick();
    });
  }

  // ── state from the player ───────────────────────────────

  /** The cover or the big meters. An episode's meters come while it plays: never under a finger, then right after it. */
  function _showStage(t) {
    const same = episodeHas && t && episodeHas.id === t.id;
    let has = isEpisode(t) ? { id: t.id, ...NpLayout.episode(t, wanted, same && episodeHas.button !== 'none') } : null;
    // the notes are open in the cover's place: the big meters come once they are closed, or with the button
    if (same && has?.stage === 'meters' && stage === 'cover' && side === 'details') has = { ...has, stage: 'cover', small: 'none' };
    waits = !!same && !!(pressed.size || seekDrag) && has.button !== episodeHas.button;
    if (waits) has = episodeHas;
    if (has?.small !== episodeHas?.small || has?.button !== episodeHas?.button) _fitSoon();
    episodeHas = has;
    const full = $('np-full');
    full.classList.toggle('meters-kept', has?.button === 'kept');
    full.classList.toggle('meters-none', has?.button === 'none');
    if (stage === (has ? has.stage : wanted)) return;
    stage = has ? has.stage : wanted;
    _placeMeters();
  }

  let wholeTitle = '';

  function update(s) {
    if (!open) return;
    _showTheme();
    const t = s?.track;
    const now = !t && s?.external ? s.now : null;
    const episode = isEpisode(t);
    Lyrics.update(s);
    _showStage(t);
    if (episode && !t.meters) SoundLevels.forget();  // asked for once they are there
    else if (t) SoundLevels.want(t.id);
    const src = t?.art_hash ? `/art/${t.art_hash}-800.jpg`
      : now?.art ? `/api/player/art?v=${encodeURIComponent(now.art)}&zone=${encodeURIComponent(s.zone || '')}` : '';
    const cover = $('npf-cover');
    if (cover.dataset.src !== src) {
      cover.dataset.src = src;
      cover.innerHTML = src ? `<img src="${esc(src)}" alt="" data-broken="playing" class="w-full h-full object-cover">` : '<i class="bi bi-vinyl text-outline-v"></i>';
      $('npf-bg').style.backgroundImage = src ? `url("${src.replace(/"/g, '%22')}")` : '';
    }
    const idle = !t && !now;
    const title = t ? shownTitle(t) : now ? (now.title || now.source || say('player.another_source')) : s?.queue_length ? say('player.queued', { n: s.queue_length }) : say('player.nothing');
    const artist = t ? t.artist : now ? (now.artist || '') : s?.queue_length ? say('player.press_play') : say('player.choose_album');
    const albumName = episode ? episodeDay : t ? t.album : now ? (now.source || s.renderer?.name || '') : '';
    // beside the cover one line each (the whole of them on the details side, and as a tooltip)
    if ($('npf-title').textContent !== title) _titleTip(false);
    Marquee.text($('npf-title'), title);
    if (open) Marquee.playing($('npf-title'), _isUnder());
    wholeTitle = t?.title || title;
    $('npf-title').title = _isUnder() ? '' : wholeTitle;  // there it has a tooltip of its own (_titleTip)
    const artistHtml = idle ? esc(artist) : episode ? Podcasts.link(t) : artistLink(artist);  // leaves this screen for the artist page; Back returns here
    drawLinks($('npf-artist'), artistHtml);
    const albumHtml = t && !episode ? albumLink(t) : esc(albumName);
    if (episode) _showDay(t);
    else drawLinks($('npf-album'), albumHtml);
    const aboutIt = say(episode ? 'player.about_episode' : 'player.details');
    $('npf-details-btn').title = $('npf-cover').title = aboutIt;
    $('npf-details-btn').setAttribute('aria-label', aboutIt);
    $('npf-d-title').textContent = t?.title || title;
    drawLinks($('npf-d-artist'), artistHtml);
    if (!episode) drawLinks($('npf-d-album'), albumHtml);
    cover.disabled = idle;  // nothing to tell about
    _showSide();
    _showFacts(t, now);
    _showFactsLine(s);
    playIcon($('npf-play'), s?.playing);  // player.js
    $('npf-play').disabled = idle && !s?.queue_length;
    $('npf-prev').disabled = !t && !s?.has_previous;
    $('npf-next').disabled = !s?.has_next;
    showPlayModes(s);  // player.js: the repeat and shuffle buttons here too
    $('npf-seek').classList.toggle('no-track', !t?.duration);

    const heart = $('npf-heart');
    const key = t && (!episode || Podcasts.follows(t.podcast)) ? `${t.id}:${t.liked}` : '';
    if (heart.dataset.key !== key) {
      heart.dataset.key = key;
      heart.innerHTML = key ? heartButton(episode ? 'episode' : 'track', t.id, t.liked, 'text-2xl', shownTitle(t)) : '';
    }
    const r = s?.renderer;
    const here = r && r.udn === BrowserPlayer.udn;
    $('npf-device-name').textContent = here ? say('device.this_browser') : r ? r.name : say('device.choose');
    $('npf-device').querySelector('i').className = `bi ${DeviceKinds.icon(DeviceKinds.of(r), true)}`;
    $('npf-device').classList.toggle('offline', !!r && !s.connected);
    const vol = !!(s?.can_volume && s.volume !== null);
    $('npf-volume').classList.toggle('hidden', !vol);
    if (vol && !_volumeHeld && Date.now() - _volumeTouched > 2000) showVolume(s.volume);
    $('npf-volume-db').textContent = typeof s?.volume_db === 'number' && s.volume_db > -120 ? `${Math.round(s.volume_db)} dB` : '';
    $('npf-meters-note').classList.toggle('hidden', !now);
    SoundQuality.onState(s);
    _fitIfChanged();
    _kick();
  }

  let factsHtml = '';

  /** The facts line, and the levelling of this album when it is on ("levelled -3.5 dB"). */
  function _showFactsLine(s) {
    const lev = s?.levelling;
    let note = '';
    if (lev?.on) {
      note = lev.status === 'measuring' ? say('player.levelling')
        : typeof lev.gain_db === 'number' && Math.abs(lev.gain_db) >= 0.5 ? say('player.levelled_by', { gain: `${lev.gain_db > 0 ? '+' : '\u2212'}${Texts.short(Math.abs(lev.gain_db), 1)}` })
        : lev.status === 'ready' ? say('player.levelled') : '';
    }
    drawLinks($('npf-facts'), [factsHtml, esc(note)].filter(Boolean).join(' · '));
  }

  /**
   * The details side, under the album name: year, format, genre (another source: what the device says of it), the
   * track's place on the album, and the album's story (album.js, as in the Album tab).
   */
  let factsFor = null;
  let factsKey;                // what the details show: an album id, or another source and its format
  let detailsAlbum = null;     // the playing album once it is in
  async function _showFacts(t, now) {
    if (isEpisode(t)) return _showEpisode(t);
    const id = t?.album_id ?? null;
    const key = id ?? `other:${now?.encoding || ''}`;
    if (factsKey === key) { _showTrackLine(t); return; }  // the same: nothing to build again (the scroll stays)
    factsKey = key;
    factsFor = id;
    detailsAlbum = null;
    factsHtml = id === null ? esc(now?.encoding || '') : '';
    _showFactsLine(playerState);
    _showTrackLine(t);
    $('npf-d-about').innerHTML = '';
    $('npf-details').scrollTop = 0;
    _showMore();
    if (id === null) return;
    let a;
    try { a = await playingAlbum(id); } catch (e) { factsFor = null; factsKey = undefined; return; }  // again at the next update
    if (factsFor !== id) return;
    detailsAlbum = a;
    const genres = [...albumGenres(a).values()].map(g => genreLink(g)).join(', ');
    factsHtml = [esc(a.year), esc(a.format), genres].filter(Boolean).join(' · ');
    _showFactsLine(playerState);
    _showTrackLine(playerState?.track);
    $('npf-d-about').innerHTML = _albumInfoHtml(a, true);
    _showMore();
  }

  /** An episode: when it came out, under its podcast's name, and its notes on the details side. */
  let episodeDay = '';
  /** "Nov 23 · MP3 128 kbit/s", beside the cover; what is not known is left out. */
  function _showDay(t) {
    const sound = fmtSound(t);
    const html = [esc(episodeDay), sound && `<span class="npf-sound">${esc(sound)}</span>`].filter(Boolean).join(' · ');
    drawLinks($('npf-album'), html && `<button data-on-click="NowPlaying.openDrawer('album')" title="${esc(say('player.about_episode'))}">${html}</button>`);
    drawLinks($('npf-d-album'), esc(episodeDay));
  }

  async function _showEpisode(t) {
    const key = `episode:${t.id}:${playerState?.profile || ''}`;  // its notes are for whoever follows it
    factsHtml = esc(fmtSound(t));  // it may be known only once it plays
    if (factsKey === key) return;
    factsKey = key;
    factsFor = detailsAlbum = null;
    _showFactsLine(null);
    _showTrackLine(t);
    $('npf-d-about').innerHTML = '';
    $('npf-details').scrollTop = 0;
    const show = day => { episodeDay = day; _showDay(t); };
    show('');
    let e;
    try { e = await Podcasts.withNotes(t.id); } catch (err) {
      if (err.status !== 404 && factsKey === key) factsKey = undefined;  // again at the next update
      return;  // 404: somebody else's podcast, its name is enough
    }
    if (factsKey !== key) return;
    show(Podcasts.day(e.published));
    $('npf-d-about').innerHTML = Podcasts.notesHtml(e);
    _showMore();
  }

  /** "Track 3 of 10 · Disc 1 of 2 · 4:12 · 5 plays" */
  function _showTrackLine(t) {
    const a = detailsAlbum;
    const tr = t && a?.id === t.album_id ? a.tracks.find(x => x.id === t.id) : null;
    const parts = [];
    if (tr) {
      const discs = new Set(a.tracks.map(x => x.disc_no || 0)).size;
      const onDisc = a.tracks.filter(x => (x.disc_no || 0) === (tr.disc_no || 0)).length;
      if (tr.track_no) parts.push(say('player.track_of', { number: tr.track_no, total: onDisc }));
      if (discs > 1) {
        const name = _discTitle(tr.disc_title, a.title);
        parts.push(say(name ? 'player.disc_of_named' : 'player.disc_of', { number: tr.disc_no || '?', total: discs, name }));
      }
    }
    if (t?.duration) parts.push(fmtDuration(t.duration));
    if (tr?.plays) parts.push(say('count.plays', { n: tr.plays }));
    const text = parts.join(' · ');
    if ($('npf-d-track').textContent !== text) $('npf-d-track').textContent = text;
  }

  /** The album's info was looked up again (album.js refreshAlbumInfo): the details side shows the new one. */
  async function albumChanged(id) {
    if (factsFor !== id) return;
    let a;
    try { a = await playingAlbum(id); } catch (e) { return; }
    if (factsFor !== id) return;  // another album meanwhile: its own data stays
    detailsAlbum = a;
    $('npf-d-about').innerHTML = _albumInfoHtml(a, true);
    _showMore();
  }

  // ── the cover or the details: one square, a tap turns it over (the right column keeps its size) ──

  function _showSide() {
    const none = $('npf-cover').disabled;
    const details = side === 'details' && !none && !lyricsHere;
    $('npf-art').classList.toggle('show-details', details);
    $('npf-cover').inert = details || lyricsHere;
    $('npf-details').inert = !details;
    // the top bar's button: lit while the details show
    const shown = details && stage !== 'meters';
    const btn = $('npf-details-btn');
    btn.disabled = none;
    btn.setAttribute('aria-pressed', String(shown));
    btn.title = say(shown ? 'player.show_cover' : isEpisode(playerState?.track) ? 'player.about_episode' : 'player.details');
    btn.setAttribute('aria-label', btn.title);
    const icon = `bi ${shown ? 'bi-info-circle-fill' : 'bi-info-circle'}`;
    if (btn.firstElementChild?.className !== icon) btn.innerHTML = `<i class="${icon}"></i>`;
    _showMore();
  }

  let lyricsHere = false;  // in the cover's place
  const LEAST_LINES = 4;   // between the title and the buttons: where fewer have room, they take the cover's place

  /** The lyrics where np-layout.js leaves room (`r`): beside the cover in the small meters' place, or in the cover's. */
  function _placeLyrics(r) {
    const full = $('np-full'), box = $('npf-lyrics');
    const on = stage === 'cover' && Lyrics.isOn();
    const pitch = 2 * parseFloat(getComputedStyle(box).fontSize);  // a line and the gap under it (styles.css .npf-lyrics)
    const beside = on && !!r.under && r.room >= LEAST_LINES * pitch;
    lyricsHere = on && !beside;
    full.classList.toggle('lyrics-beside', beside);
    full.classList.toggle('lyrics-here', lyricsHere);
    full.querySelector('.npf-body').style.setProperty('--npf-lyrics', beside ? `${r.room}px` : '');
    Lyrics.moveTo(el => (lyricsHere ? _put(el, $('npf-art')) : _put(el, full.querySelector('.npf-panel'), $('npf-meters-slot'))));
    Lyrics.button(on);
    Lyrics.place(on);
    _showSide();
  }

  /** The button beside the heart. From the big meters: the cover and the lyrics. */
  function toggleLyrics() {
    if (stage === 'meters') {
      stage = wanted = 'cover';
      localStorage.setItem(STAGE_KEY, wanted);
      if (!Lyrics.isOn()) Lyrics.turn(true);
      _placeMeters();
    } else Lyrics.turn(!Lyrics.isOn());
    _fit();
    if (lyricsHere) _cameHere();
    _kick();
  }

  /** The cover and the lyrics change places. */
  function _cameHere() {
    if (motionOk()) $('npf-lyrics').animate([{ opacity: 0 }, { opacity: 1 }], 250);
  }

  const FLIP_MS = 420;  // half of it is in styles.css, .npf-art.flipping
  let flip = null;

  /** Turn the square over, like a sleeve: edge-on in the middle, where the other side takes its place. */
  function _flip(way) {
    const art = $('npf-art');
    flip?.cancel();
    if (!motionOk() || !art.offsetParent) return;
    art.classList.add('flipping');
    const turn = deg => `perspective(1600px) rotateY(${deg}deg)`;
    const a = art.animate([
      { transform: turn(0), easing: 'ease-in' },
      { transform: turn(90 * way), offset: 0.5, easing: 'steps(1, start)' },
      { transform: turn(-90 * way), offset: 0.5, easing: 'ease-out' },
      { transform: turn(0) },
    ], FLIP_MS);
    flip = a;
    a.onfinish = a.oncancel = () => {
      if (flip !== a) return;  // turned back meanwhile: the new turn goes on
      flip = null;
      art.classList.remove('flipping');
    };
  }

  /** `focus`: the keyboard follows (a tap on the cover or the details); not from the top bar's button, a toggle that keeps it. */
  function toggleDetails(focus = true) {
    if (lyricsHere) {  // from the lyrics to the details: one place, one thing in it
      Lyrics.turn(false);
      side = 'cover';
      _fit();
    }
    side = side === 'details' ? 'cover' : 'details';
    localStorage.setItem(SIDE_KEY, side);
    _flip(side === 'details' ? 1 : -1);
    _showSide();
    const to = side === 'details' ? $('npf-details') : $('npf-cover');
    if (focus && !to.inert) to.focus({ preventScroll: true });  // Tab goes on from there, Escape comes back
    if (episodeHas && wanted === 'meters' && side === 'cover') setTimeout(() => update(playerState), FLIP_MS);  // they waited for that
  }

  /** The top bar's info button: the details or the cover again; from the big meters, the cover's place with the details. */
  function showDetails() {
    if ($('npf-cover').disabled) return;
    if (stage === 'meters') {
      stage = wanted = 'cover';
      localStorage.setItem(STAGE_KEY, wanted);
      if (episodeHas) episodeHas = { ...episodeHas, stage };
      side = 'details';
      localStorage.setItem(SIDE_KEY, side);
      _placeMeters();
      _fit();
      if (lyricsHere) {  // they have the same place: the details were asked for
        Lyrics.turn(false);
        _fit();
      }
      _kick();
      return;
    }
    toggleDetails(false);
  }

  /** A fade at the edge where the details go on (scrolled out of the square). */
  function _showMore() {
    const d = $('npf-details');
    d.classList.toggle('more-above', d.scrollTop > 2);
    d.classList.toggle('more-below', d.scrollTop + d.clientHeight < d.scrollHeight - 2);
  }

  /** The level on this screen: the number and the slider (up to the device's limit). */
  function showVolume(v) {
    const max = playerState?.max_volume || 100;
    const range = $('npf-volume-range');
    if (range.max !== String(max)) range.max = max;
    range.value = v;
    range.style.setProperty('--fill', `${Math.min(100, (v / max) * 100)}%`);
    $('npf-volume-value').textContent = v;
  }

  // ── layout: np-layout.js decides from the sizes of the text and the controls ──

  let fitFrame = 0;
  let fitKey = '';
  const VOLUME_ON_TOP = 1100;  // two columns as wide as this have the volume in the top bar: there is room for the device's name in the middle

  /** Lay the screen out again at the next frame (a resize, the drawer, another title, the fonts). */
  function _fitSoon() {
    if (open && !fitFrame) fitFrame = requestAnimationFrame(() => { fitFrame = 0; _fit(); });
  }

  function _fit() {
    const full = $('np-full');
    const body = full.querySelector('.npf-body');
    const info = full.querySelector('.npf-info');
    const note = $('npf-meters-note');
    const W = body.clientWidth;
    const top = full.querySelector('.npf-top').offsetHeight;
    const H = top + body.clientHeight;
    if (!W || !H) return;
    if (document.fonts?.status === 'loading') document.fonts.ready.then(_fitSoon);  // the title's font: again once it is in
    // measured free of the last layout: its column height and meters would squeeze the blocks (the drawer just opened)
    full.classList.remove('npf-aligned', 'npf-halves', 'npf-small-meters', 'npf-one-row', 'lyrics-beside');
    full.classList.toggle('has-lyrics', Lyrics.has());
    body.style.removeProperty('--npf-wave');
    const measure = (wide, across, under = false) => {
      full.classList.toggle('npf-wide', wide);
      full.classList.toggle('npf-across', across);
      full.classList.toggle('npf-under', under);
      full.classList.toggle('npf-one', !wide && !across && stage === 'cover');
      const volume = !$('npf-volume').classList.contains('hidden'), seek = $('npf-seek');
      const row = full.querySelector('.npf-transport');
      const meters = getComputedStyle($('npf-meters'));
      return {
        top,
        scrub: $('npf-scrub').offsetHeight,
        wave: seek.offsetHeight,
        waveMost: !seek.classList.contains('tall') ? seek.offsetHeight : !wide && W <= 600 ? 68 : 80,
        bar: !volume || W >= VOLUME_ON_TOP,
        transport: row.offsetHeight,
        buttons: [...row.querySelectorAll('button')].filter(b => b.offsetWidth).reduce((all, b) => all + b.offsetWidth + 8, -8),
        actions: !under && !full.classList.contains('npf-one') ? $('npf-actions').offsetHeight : volume ? 48 : 0,
        mg: parseFloat(meters.columnGap) || 0,
        none: episodeHas?.small === 'none',
        heart: Lyrics.has() ? 104 : 56,
        note: note.classList.contains('hidden') ? 0 : note.offsetHeight + (parseFloat(meters.rowGap) || 0),
        infoAt: width => {
          info.style.width = `${Math.max(0, width)}px`;
          _cutTitle();
          const h = info.offsetHeight;
          info.style.width = '';
          return h;
        },
      };
    };
    const r = NpLayout.solve({ W, H, stage, measure });
    full.classList.toggle('npf-wide', !!r.wide);
    full.classList.toggle('npf-halves', !!r.halves);
    full.classList.toggle('npf-across', !!r.across);
    full.classList.toggle('npf-aligned', !!r.aligned);
    full.classList.toggle('npf-under', !!r.under);
    full.classList.toggle('npf-one-row', !!r.row);
    full.classList.toggle('npf-one', !!r.one);
    _placeControls(r);
    full.classList.toggle('npf-small-meters', r.meters > 0);
    const set = (name, v) => body.style.setProperty(name, v === undefined ? '' : `${v}px`);
    set('--npf-gap', r.gap);
    set('--npf-art', r.art);
    set('--npf-panel', r.panel);
    set('--npf-meters', r.meters ? Math.floor(r.meters * NpLayout.METER * 2 + (parseFloat(getComputedStyle($('npf-meters')).columnGap) || 0)) : undefined);
    set('--npf-big', r.big);
    set('--npf-panel-h', r.panelH);
    set('--npf-pad', r.pad);
    set('--npf-wave', r.wave);
    set('--npf-block', r.block);
    set('--npf-row', r.row ? full.querySelector('.npf-transport').offsetHeight : undefined);
    _placeLyrics(r);
    _cutTitle();
    if (r.under) Marquee.playing($('npf-title'), true);  // the screen opened, or became wide
    _showMore();
    _kick();
  }

  /** Put where it is not yet. The keyboard stays on it. */
  function _put(el, parent, before = null) {
    if (el.parentElement === parent && el.nextElementSibling === before) return;
    const held = el.contains(document.activeElement) ? document.activeElement : null;
    parent.insertBefore(el, before);
    if (held?.offsetWidth) held.focus({ preventScroll: true });
  }

  /** The volume: in the top bar, or a row above the buttons; the heart: in the buttons' row, or beside the artist. With the big meters and on
   * a phone's side both are in one row under the buttons. */
  function _placeControls(r) {
    const full = $('np-full'), actions = $('npf-actions'), transport = full.querySelector('.npf-transport'), above = (r.one || r.under) && !r.row;
    const held = document.activeElement;  // may have no width between two of these moves
    if (above) _put(actions, transport.parentElement, transport);
    else _put(actions, transport.parentElement);
    const info = full.querySelector('.npf-info');
    _put($('npf-heart'), above ? info : actions, above ? (info.querySelector('#npf-lyrics-btn')) : actions.querySelector('#npf-lyrics-btn, #npf-volume'));
    _put($('npf-lyrics-btn'), above ? info : actions, above ? null : actions.querySelector('#npf-volume'));
    _put($('npf-volume'), r.row ? $('npf-stage-btn').parentElement : actions, r.row ? $('npf-stage-btn') : null);
    if (held !== document.activeElement && full.contains(held) && held.offsetWidth) held.focus({ preventScroll: true });
  }

  const _isUnder = () => $('np-full').classList.contains('npf-under');

  /** An episode's title has two lines, as its end tells one from another. One that needs more has one, and slides (longtitles.js).
   * With the cover each title has one, and fades out where it is cut; under it an episode's keeps two where nothing may slide. */
  function _cutTitle() {
    const title = $('npf-title'), under = _isUnder();
    const cut = () => title.classList.toggle('cut', title.classList.contains('sliding') || title.scrollWidth > title.clientWidth + 1);
    if (under || (motionOk() && $('np-full').classList.contains('npf-one'))) { title.classList.add('one-line'); cut(); return; }
    if (title.classList.contains('sliding')) return;
    title.classList.remove('one-line');
    if (isEpisode(playerState?.track)) title.classList.toggle('one-line', title.scrollHeight > title.clientHeight + parseFloat(getComputedStyle(title).fontSize) / 2);
    cut();
  }

  let tipWait = 0;

  /** The mouse on a cut title beside the cover: the whole name under it, and nothing slides meanwhile. */
  function _titleTip(on) {
    clearTimeout(tipWait);
    const tip = $('npf-title-tip'), title = $('npf-title');
    if (!on) { tip.classList.remove('on'); return; }
    if (!_isUnder() || !title.classList.contains('cut')) return;
    Marquee.stop();
    tipWait = setTimeout(() => {
      const all = $('np-full').getBoundingClientRect(), at = title.getBoundingClientRect();
      tip.textContent = wholeTitle;
      tip.style.left = `${at.left - all.left}px`;
      tip.style.top = `${at.bottom - all.top + 6}px`;
      tip.style.maxWidth = `${all.right - at.left - 16}px`;
      tip.classList.add('on');
    }, 300);
  }

  /** The text beside the cover (one line each, an empty one none) or the big meters (a title on two lines) changed: lay out again. */
  function _fitIfChanged() {
    const key = ['npf-title', 'npf-artist', 'npf-album'].map(id => $(id).textContent).join('\n') + $('npf-meters-note').classList.contains('hidden') + isEpisode(playerState?.track) + $('npf-volume').classList.contains('hidden') + Lyrics.has() + Lyrics.isOn();
    if (key !== fitKey) { fitKey = key; _fitSoon(); }
  }

  // ── open and close ──────────────────────────────────────

  function _placeMeters() {
    const meters = $('npf-meters');
    const target = stage === 'meters' ? $('npf-stage') : $('npf-meters-slot');
    if (meters.parentElement !== target) target.appendChild(meters);
    // the waveform: under the cover, or above the volume when the big meters take the cover's place
    const scrub = $('npf-scrub');
    if (stage === 'meters') {
      _put($('npf-actions'), $('npf-actions').parentElement);
      if (scrub.nextElementSibling !== $('npf-actions')) $('npf-actions').before(scrub);
    } else if (scrub.previousElementSibling !== $('npf-art')) $('npf-art').after(scrub);
    $('np-full').classList.toggle('stage-meters', stage === 'meters');
    const btn = $('npf-stage-btn');
    btn.title = say(stage === 'meters' ? 'player.show_cover' : 'player.big_meters');
    btn.innerHTML = `<i class="bi ${stage === 'meters' ? 'bi-image' : 'bi-speedometer2'}"></i>`;
    btn.setAttribute('aria-pressed', String(stage === 'meters'));
    _showSide();
    _fitSoon();
  }

  function toggleStage() {
    if (episodeHas && episodeHas.button !== 'there') return;
    stage = wanted = stage === 'meters' ? 'cover' : 'meters';
    localStorage.setItem(STAGE_KEY, wanted);
    if (episodeHas) episodeHas = { ...episodeHas, stage, small: 'there' };
    _placeMeters();
    _kick();
  }

  async function _keepAwake() {
    if (!open || document.hidden || wakeLock || !navigator.wakeLock) return;
    try {
      wakeLock = await navigator.wakeLock.request('screen');  // https or localhost only; elsewhere the screen may sleep
      wakeLock.addEventListener('release', () => { wakeLock = null; });
    } catch (e) { wakeLock = null; }
  }

  let _byKeyboard = false;  // the last input: keys or a pointer
  document.addEventListener('keydown', () => { _byKeyboard = true; }, true);
  document.addEventListener('pointerdown', () => { _byKeyboard = false; }, true);

  const SLIDE_MS = 340;
  let slide = null;
  let shown = false;  // once already: a tablet on a stand starts here, with nothing to rise from

  /** The screen rises from the bar, or goes back down to it; `then` once it is there. */
  function _slide(up, then) {
    const el = $('np-full');
    const from = slide ? getComputedStyle(el).transform : up ? 'translateY(100%)' : 'none';  // turned round on its way: from where it is
    if (slide) { slide.onfinish = null; slide.cancel(); slide = null; }
    if (!motionOk() || document.hidden) { then?.(); return; }
    slide = el.animate([{ transform: from }, { transform: up ? 'none' : 'translateY(100%)' }], { duration: SLIDE_MS, easing: 'cubic-bezier(0.22, 0.8, 0.3, 1)', fill: 'forwards' });
    slide.onfinish = () => {
      const done = slide;
      slide = null;
      then?.();
      done.cancel();
    };
  }

  function show() {
    if (open) return;
    open = true;
    const el = $('np-full');
    el.hidden = false;
    el.inert = false;
    document.body.classList.add('np-full-open');
    PageTitle.look();
    episodeHas = null;  // nobody has looked: no place to keep but for what is to come
    waits = false;
    _placeMeters();
    FullScreen.sync();
    update(playerState);
    Bookmarks.read();
    _fit();  // now, not at the next frame: the first frame already laid out
    if (fitFrame) cancelAnimationFrame(fitFrame);
    fitFrame = 0;
    document.querySelectorAll('#np-full .npf-meter').forEach(_size);
    if (shown || !isStand()) _slide(true);  // last: once it moves, nothing heavy is left to do
    shown = true;
    _keepAwake();
    _kick();
    // a ring on Play only when opened from the keyboard: a click or a tap on the cover or the title (not buttons) would show one
    setTimeout(() => $('npf-play').focus({ preventScroll: true, focusVisible: _byKeyboard }), 0);
  }

  function hide() {
    if (!open) return;
    open = false;
    Bookmarks.hush();
    const el = $('np-full');
    el.inert = true;  // on its way down: nothing to press
    _slide(false, () => { el.hidden = true; });
    document.body.classList.remove('np-full-open');
    PageTitle.look();
    if (raf) cancelAnimationFrame(raf);
    raf = 0;
    lastFrame = 0;
    wakeLock?.release().catch(() => {});
    wakeLock = null;  // full screen stays: it is the whole app's (helpers.js FullScreen)
  }

  /** The address made for a tablet on a stand, /?now: the one that opens this screen by itself. #now alone is only where
   *  the page was when it was left: a reload, a tab brought back or an address completed by the browser does not open it. */
  function isStand() {
    return new URLSearchParams(location.search).has('now');
  }

  /** Opened from the bar: a history entry, so Back closes it. */
  function openScreen() {
    if (location.hash === '#now') { show(); return; }
    returnHash = location.hash || '#library';
    location.hash = '#now';  // routeFromHash -> show()
  }

  function close() {
    if (!open) return;
    if (returnHash && history.length > 1) {
      returnHash = '';
      history.back();  // routeFromHash -> hide()
    } else {
      history.replaceState(null, '', '#library');
      routeFromHash('#library');
    }
  }


  function openDrawer(tab) {
    setDrawerTab(tab);
    openQueue();
  }

  /** The top bar's Up next button: opens it beside this screen, or over it on a phone; closes it when it is what shows. */
  function toggleQueue() {
    if (queueIsOpen() && drawerTab === 'queue') closeQueue();
    else openDrawer('queue');
  }

  function init() {
    _initSeek();
    Lyrics.init();
    const up = () => { if (waits) setTimeout(() => update(playerState), 0); };  // what it does comes first
    document.addEventListener('pointerdown', e => {
      if (e.isPrimary) pressed.clear();  // the first one: what is still in there has let go unseen
      pressed.add(e.pointerId);
    }, true);
    for (const ends of ['pointerup', 'pointercancel']) document.addEventListener(ends, e => { pressed.delete(e.pointerId); up(); }, true);
    window.addEventListener('blur', () => { pressed.clear(); up(); });
    document.addEventListener('visibilitychange', () => { if (!document.hidden) { _keepAwake(); _kick(); } });
    // Escape: a dialog or the drawer closes first (their own handlers), then this screen
    document.addEventListener('keydown', e => {
      if (!open || e.key !== 'Escape' || queueIsOpen() || AppModal.top()) return;
      e.stopPropagation();  // this press is not for the page below too
      if (side === 'details' && document.activeElement?.closest?.('#npf-details')) toggleDetails();  // back to the cover first
      else close();
    }, true);
    // space plays and pauses, the arrows go to the previous and next track
    document.addEventListener('keydown', e => {
      if (!open || AppModal.top() || e.target.closest?.('input, select, textarea, [role="slider"], #queue-drawer')) return;
      if (e.key === ' ' && !e.target.closest?.('button')) { e.preventDefault(); if (!e.repeat) togglePlay(); }
    });
    if (window.ResizeObserver) {
      new ResizeObserver(() => { _fitSoon(); _kick(); }).observe($('np-full'));
      // the title block's height: the fonts coming in, another title, the album's story, a line more or less
      let infoH = 0;
      new ResizeObserver(([e]) => {
        const h = Math.round(e.contentRect.height);
        if (h !== infoH) { infoH = h; _fitSoon(); }
      }).observe(document.querySelector('#np-full .npf-info'));
    }
    document.fonts?.addEventListener?.('loadingdone', _fitSoon);
    const details = $('npf-details');
    details.addEventListener('scroll', _showMore, { passive: true });
    details.addEventListener('toggle', _showMore, true);  // a section of the story opened or closed
    // a tap on the details (not on a link, a button, a section's title, or to select text) shows the cover again
    details.addEventListener('click', e => {
      if (e.target.closest('a, button, summary, input') || String(window.getSelection?.() || '')) return;
      toggleDetails();
    });
    initVolumeWheel($('np-full'));  // the mouse wheel anywhere on the screen: louder, quieter
    $('npf-title').addEventListener('pointerenter', e => { if (e.pointerType === 'mouse') _titleTip(true); });
    $('npf-title').addEventListener('pointerleave', () => _titleTip(false));
    attachTouchVolume($('npf-volume-range'), $('npf-volume'));  // a finger: a swipe anywhere on the volume row, any direction
  }

  return { show, hide, update, fitSoon: _fitSoon, openScreen, close, toggleStage, toggleDetails, toggleLyrics, lyricsChanged: () => { if (open) { _fit(); _kick(); } }, showDetails, albumChanged, toggleFullscreen: () => FullScreen.toggle(), showVolume, openDrawer, toggleQueue, init, isStand, isOpen: () => open };
})();

function openNowPlaying() { NowPlaying.openScreen(); }
function closeNowPlaying() { NowPlaying.close(); }

Acts.add({ closeNowPlaying, openNowPlaying });
Acts.of('NowPlaying', NowPlaying, 'openDrawer showDetails toggleDetails toggleLyrics toggleQueue toggleStage');
