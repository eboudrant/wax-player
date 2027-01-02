// ─────────────────────────────────────────────────────────────────
//  LYRICS of the track that plays, on the Now Playing screen: from a file beside the music, an experiment (Settings > Experimental). The button beside the
//  heart is there only for a track that has some. On two columns they stand between the title and the buttons, where the small meters are; else in the
//  cover's place (nowplaying.js says where, by np-layout.js).
//  The top of the sung line stands at a third of the height. A scroll by hand, or the keyboard in the lines, stops the following; the button "Current line",
//  a tap on a line or the next track starts it again. The words are a stranger's text: never written as HTML.
//  LyricLines: the sums, without a page (tests/lyrics.test.js).
// ─────────────────────────────────────────────────────────────────

const LyricLines = (() => {
  const BREAK = 5;  // seconds without words: from here on three dots say so

  /** The line whose time has come, its place in the list; -1: none yet (server-kotlin/shared/cases/lyrics.json). */
  function at(lines, pos) {
    let from = 0, to = lines.length;
    while (from < to) {
      const mid = (from + to) >> 1;
      if (lines[mid].at <= pos) from = mid + 1; else to = mid;
    }
    return from - 1;
  }

  /** What is shown of the lines: the words, and a pause where it is long enough. `i`: its place among all of them. */
  function shown(lines) {
    return lines.map((l, i) => ({ ...l, i, end: lines[i + 1]?.at }))
      .filter(l => l.text.trim() || (l.end !== undefined && l.end - l.at >= BREAK))
      .map(l => ({ ...l, pause: !l.text.trim() }));
  }

  /** The sung one of those that are shown: a short pause leaves the line before it. */
  const sung = (rows, pos) => at(rows, pos);

  /** How many of the three dots are lit in a pause: one after the other, all of them in its last third. */
  const dots = (row, pos) => Math.max(1, Math.min(3, 1 + Math.floor((3 * (pos - row.at)) / (row.end - row.at))));

  /** How far the lines are scrolled for a line at `top`, `height` high, in a box `box` high: its top at a third, and higher when the rest of it has no room. */
  const scroll = (top, height, box) => Math.round(top - Math.max(0, Math.min(box / 3, box - height)));

  return { at, shown, sung, dots, scroll, BREAK };
})();

const Lyrics = typeof document === 'undefined' ? null : (() => {
  const KEY = 'wp.npLyrics';
  const AGAIN = 5000;  // ms after an answer that did not come
  const $ = id => document.getElementById(id);

  let wanted = localStorage.getItem(KEY) === '1';
  let track = null;     // the one that plays, when it has lyrics
  let words = null;     // { id, kind, rows } of that track; { id, none } when there are none after all; { id, failed } for a while
  let drawn = null;     // the words on the page
  let sungAt = -2;      // the line that is marked
  let follows = true;
  let tapped = null;    // { at, i }: a line that was chosen, until the music is there (a device takes whole seconds)
  let moved = false;    // a line is brought to its place by us

  const has = () => !!track && !(words?.id === track && words.none);
  /** Whether they are to show; the big meters may be in their place. */
  const isOn = () => wanted && has();

  async function _load(id) {
    words = { id, loading: true };
    let got;
    try {
      const a = await apiGet(`/api/tracks/${id}/lyrics`);
      got = a.kind === 'synced' ? { id, kind: a.kind, rows: LyricLines.shown(a.lines) } : { id, kind: 'plain', rows: a.lines };
      if (!got.rows.length) got = { id, none: true };
    } catch (e) {
      got = e.status === 404 ? { id, none: true } : { id, failed: true };
    }
    if (track !== id) return;
    words = got;
    if (got.failed) setTimeout(() => { if (track === id && words === got) { words = null; update(playerState); } }, AGAIN);
    NowPlaying.lyricsChanged();
  }

  /** With each state of the player. */
  function update(s) {
    const t = s?.track;
    const id = t?.lyrics && !isEpisode(t) ? t.id : null;
    if (id !== track) {
      track = id;
      words = null;
      follows = true;
      tapped = null;
    }
    if (isOn() && !words) _load(id);
  }

  /** The button: says whether they show. */
  function button(shows) {
    const b = $('npf-lyrics-btn');
    b.classList.toggle('hidden', !has());
    b.setAttribute('aria-pressed', String(shows));
    const icon = `bi ${shows ? 'bi-chat-left-quote-fill' : 'bi-chat-left-quote'}`;
    if (b.firstElementChild.className !== icon) b.firstElementChild.className = icon;
  }

  function turn(on) {
    wanted = on;
    localStorage.setItem(KEY, on ? '1' : '0');
    follows = true;
    update(playerState);
  }

  // ── the lines ───────────────────────────────────────────

  const _el = (tag, cls, text) => {
    const el = document.createElement(tag);
    el.className = cls;
    if (text !== undefined) el.textContent = text;
    return el;
  };

  function _line(row, n) {
    const p = _el('p', 'ly-line');
    if (row.pause) {
      p.classList.add('ly-pause');
      p.setAttribute('aria-hidden', 'true');
      for (let i = 0; i < 3; i++) p.append(_el('i', 'ly-dot'));
      return p;
    }
    const b = _el('button', 'ly-words');
    b.dataset.act = 'row';
    b.dataset.onClick = `Lyrics.play(${n})`;
    b.setAttribute('aria-description', 'Play from here');
    row.text.split('\n').forEach((text, i) => b.append(_el('span', i ? 'ly-second' : 'ly-first', text)));
    p.append(b);
    return p;
  }

  function _draw() {
    if (drawn === words) return;
    drawn = words;
    sungAt = -2;
    const box = $('npf-ly-lines');
    box.replaceChildren();
    box.scrollTop = 0;
    const synced = words?.kind === 'synced';
    box.toggleAttribute('data-rows', synced);
    box.tabIndex = synced ? -1 : 0;  // without lines to choose, the box itself takes the arrow keys
    $('npf-lyrics').classList.toggle('plain', words?.kind === 'plain');
    if (!words?.rows) { box.append(_el('p', 'ly-say', words?.failed ? 'The lyrics did not come. Trying again.' : '')); return; }
    if (synced) box.append(...words.rows.map(_line));
    else box.append(...words.rows.map(l => _el('p', 'ly-text', l.text || '\u00a0')));
  }

  /** Where they stand, or how large, may have changed (nowplaying.js _fit). */
  function place(shows) {
    const box = $('npf-lyrics');
    if (box.hidden === shows) box.hidden = !shows;
    if (!shows) return;
    _draw();
    const lines = $('npf-ly-lines');
    lines.style.setProperty('--ly-box', `${lines.clientHeight}px`);  // the room above the first line and under the last
    if (follows) _bring(false);
    _edges();
  }

  const _rowEl = i => $('npf-ly-lines').children[i];

  /** The sung line to its place: a short way glides, a long one fades. */
  function _bring(glide = true) {
    const box = $('npf-ly-lines');
    if (words?.kind !== 'synced') return;
    const el = _rowEl(Math.max(0, sungAt));
    if (!el) return;
    const to = Math.max(0, LyricLines.scroll(el.offsetTop, el.offsetHeight, box.clientHeight));
    const far = Math.abs(to - box.scrollTop);
    if (far < 1) return;
    moved = true;
    const near = far <= box.clientHeight;
    box.scrollTo({ top: to, behavior: glide && near && motionOk() ? 'smooth' : 'instant' });
    if (glide && !near && motionOk()) box.animate([{ opacity: 0 }, { opacity: 1 }], 250);
  }

  /** A line that an edge cuts fades out there; a whole one keeps its full contrast. */
  function _edges() {
    const box = $('npf-ly-lines');
    const from = box.scrollTop, to = from + box.clientHeight;
    const pad = 0.35 * parseFloat(getComputedStyle(box).fontSize);  // half the gap between two lines (styles.css --ly-gap): no word is cut there
    const cut = edge => [...box.children].some(el => el.offsetTop + pad + 1 < edge && el.offsetTop + el.offsetHeight - pad - 1 > edge);
    box.classList.toggle('cut-above', from > 0 && cut(from));
    box.classList.toggle('cut-below', to < box.scrollHeight && cut(to));
    _where();
  }

  /** "Current line", with the way to it. */
  function _where() {
    const b = $('npf-ly-now'), box = $('npf-ly-lines');
    const away = words?.kind === 'synced' && !follows;
    $('npf-lyrics').classList.toggle('by-hand', away);
    b.hidden = !away;
    if (!away) return;
    const el = _rowEl(Math.max(0, sungAt));
    const up = !!el && el.offsetTop < box.scrollTop + box.clientHeight / 3;
    b.firstElementChild.className = `bi ${up ? 'bi-arrow-up' : 'bi-arrow-down'}`;
  }

  function _byHand() {
    if (words?.kind !== 'synced' || !follows) return;
    follows = moved = false;
    _edges();
  }

  /** With each picture of the screen: the line that is sung now. */
  function tick(pos) {
    if ($('npf-lyrics').hidden || words?.kind !== 'synced') return;
    if (tapped && (pos >= tapped.at || pos < tapped.at - 3)) tapped = null;
    const i = tapped ? tapped.i : LyricLines.sung(words.rows, pos);
    if (i !== sungAt) {
      const was = _rowEl(sungAt), is = _rowEl(i);
      was?.classList.remove('sung');
      was?.querySelector('.ly-words')?.removeAttribute('aria-current');
      is?.classList.add('sung');
      is?.querySelector('.ly-words')?.setAttribute('aria-current', 'true');
      const first = sungAt === -2;
      sungAt = i;
      if (follows) _bring(!first);
      else _where();
    }
    const row = words.rows[i];
    if (row?.pause) {
      const lit = motionOk() ? LyricLines.dots(row, pos) : 3;
      const el = _rowEl(i);
      if (el.dataset.lit !== String(lit)) el.dataset.lit = lit;
    }
  }

  /** A tap on a line: the music goes there. */
  function play(i) {
    const row = words?.rows?.[i];
    if (!row || playerState?.track?.id !== words.id) return;
    tapped = { at: row.at, i };
    follows = true;
    _seekCommand(Math.floor(row.at));
    tick(row.at - 0.001);
    _bring();
    _edges();
  }

  function now() {
    follows = true;
    _edges();  // the lines have their whole height again
    _bring();
    const el = _rowEl(Math.max(0, sungAt))?.querySelector('.ly-words');
    if (document.activeElement === $('npf-ly-now') || document.activeElement === document.body) {
      keeps = true;
      (el || _rowEl(0)?.querySelector('.ly-words'))?.focus({ preventScroll: true });
      keeps = false;
    }
  }
  let keeps = false;  // the focus is put on the sung line by the button: that is no reason to stop following

  function init() {
    const box = $('npf-ly-lines');
    box.addEventListener('scroll', _edges, { passive: true });
    box.addEventListener('wheel', e => { if (Math.abs(e.deltaY) > Math.abs(e.deltaX)) _byHand(); }, { passive: true });
    box.addEventListener('touchmove', _byHand, { passive: true });  // a tap does not move
    box.addEventListener('focusin', e => { if (!keeps && e.target.matches(':focus-visible')) _byHand(); });
  }

  return { update, button, turn, place, tick, play, now, init, isOn, has };
})();

if (typeof module !== 'undefined') module.exports = LyricLines;
if (typeof Acts !== 'undefined')  // none in the tests; they read the next line as it stands
Acts.of('Lyrics', Lyrics, 'play now');
