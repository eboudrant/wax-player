// ─────────────────────────────────────────────────────────────────
//  BOOKMARKS in an episode of a podcast (server/podcastmarks.py), each person's own. In Now Playing: a button that saves the place at
//  one tap, a dot for each on the waveform (what a finger does there: mark-dots.js), a list at the side, and a dialog with a text and a color.
//  They are read when an episode begins, when Now Playing opens, when the page comes back, and when the player's state says that they changed
//  (`marks_turn`), here or on another device.
// ─────────────────────────────────────────────────────────────────

const Bookmarks = (() => {
  const NEAR = 5;        // seconds: no second one so close to another
  const SAVED = 2000;    // ms: how long the button shows that it did
  const STAYS = 3000;    // ms: what a bookmark says, once the finger that snapped to it is gone
  const AGAIN = 5000;    // ms after a read that failed
  const SIDE = 34;       // px: from the zoomed piece's edge to its first dot, room for half of a time
  const COLORS = [['', 'No color'], ['yellow', 'Yellow'], ['green', 'Green'], ['blue', 'Blue'], ['pink', 'Pink']];
  const $ = id => document.getElementById(id);

  let of = null;         // the episode they are of: { id, duration, title, names }
  let marks = null;      // by place; null: not read yet
  let whole = false;     // whether `marks` is all there are, not only what was saved before they were read
  let turn = 0;          // counts what makes an answer on its way out of date
  let person = 0;        // counts who listens: what one began is never sent, nor shown, as the next one's
  let waits = 0;         // changes on their way
  let reading = 0;       // the turn of a read on its way
  let missed = false;    // it was overtaken by a change: read once more after the last one
  let last = Promise.resolve();  // one change at a time: a new one is there before it gets a color
  let edits = null;      // the one in the dialog, with its episode's names
  let color = '';        // chosen there
  let glow = 0;
  let finger = null;     // on the timeline: { key, began: the places that hold it, and where it began; tap: what is meant if it does not move; closes; mouse }
  let tip = null;        // what is said above the timeline: { key, kind }, `kind`: 'over' (a pointer or a finger is there), 'stays', 'zoom'
  let tipEnds = 0;

  const newId = () => [...crypto.getRandomValues(new Uint8Array(16))].map(b => b.toString(16).padStart(2, '0')).join('');  // randomUUID wants https
  const time = m => fmtDuration(m.position);
  const colorName = m => (COLORS.find(([c]) => c === m.color) || COLORS[0])[1];
  const says = m => [`Bookmark at ${time(m)}`, m.color && colorName(m), m.comment].filter(Boolean).join(', ');
  const inList = () => queueIsOpen() && drawerTab === 'marks';
  const _wrote = () => `wp.markText.${Profiles.me()?.id || 'main'}`;  // this person saved a text here before

  /** At every state of the player. */
  function onState(s) {
    const t = s?.track, on = isEpisode(t) && Podcasts.follows(t.podcast);
    if (on && of?.id === t.id) {
      if (!of.duration && t.duration) { of.duration = t.duration; _draw(); }
      if (t.marks_turn !== undefined && t.marks_turn !== of.turn) { of.turn = t.marks_turn; read(); }
      return;
    }
    if (!on && !of) return;
    of = on ? { id: t.id, duration: t.duration || 0, title: shownTitle(t), turn: t.marks_turn, names: { podcast: t.podcast, title: t.title } } : null;
    marks = null;
    whole = missed = false;
    turn++;
    clearTimeout(glow);
    _button(false);
    finger = null;
    _hush();
    if (drawerTab === 'marks') closeQueue();
    _draw();
    if (of) read();
  }

  async function read() {
    if (!of || document.hidden) return;
    if (waits) { missed = true; return; }  // it could be from before the change
    const my = reading = ++turn, id = of.id;
    const e = await apiGet(`/api/podcasts/episodes/${id}`).catch(() => null);
    if (my !== turn) return;
    reading = 0;
    if (!e) {  // the next state reads again, but not each of them
      setTimeout(() => { if (of?.id === id && my === turn) of.turn = undefined; }, AGAIN);
      return;
    }
    const same = whole && JSON.stringify(e.marks || []) === JSON.stringify(marks);
    marks = e.marks || [];
    whole = true;
    Podcasts.marksChanged(id, marks.length);
    if (!same) _draw();
  }

  /** The server's answer to a change; null when it did not take it (Podcasts.post said why): then the marks are read again. undefined: another
   *  person listens here by now, and nothing is to be done with it. */
  async function _send(body) {
    const my = person;
    if (reading) missed = true;
    reading = 0;
    turn++;
    waits++;
    const sent = last.then(() => my === person ? Podcasts.post('bookmark', body) : null);
    last = sent;
    const now = await sent;
    if (my !== person) return undefined;
    waits--;
    if (now) YourBookmarks.changed();
    else missed = true;
    if (!waits && missed) {
      missed = false;
      read();
    }
    return now;
  }

  function _keep(list) {
    marks = list.sort((a, b) => a.position - b.position || (a.id < b.id ? -1 : 1));
    if (whole) Podcasts.marksChanged(of.id, marks.length);
    _draw();
  }

  /** The button: the place where the sound is now. Nothing opens. */
  async function add() {
    if (!of) return;
    const position = Math.round(Math.max(0, Math.min(_expected(), of.duration || Infinity)) * 10) / 10;
    if (marks?.some(m => Math.abs(m.position - position) < NEAR)) return;
    const mark = { id: newId(), episode: of.id, position, color: '', comment: '' };
    _keep([...(marks || []), mark]);
    _button(true);
    clearTimeout(glow);
    glow = setTimeout(() => _button(false), SAVED);
    const now = await _send({ id: mark.id, episode: mark.episode, position });
    if (now) _say(`Bookmark at ${time(mark)} saved`);
    else if (now === null) {
      _button(false);
      if (of?.id === mark.episode && marks) _keep(marks.filter(m => m.id !== mark.id));
    }
  }

  function _button(full) {
    $('npf-bookmark').querySelector('i').className = `bi ${full ? 'bi-bookmark-fill' : 'bi-bookmark'}`;
  }

  function _say(words) {
    $('npf-mark-say').textContent = words;
  }

  // ── what shows them ──────────────────────────────────────

  function _draw() {
    const n = marks?.length || 0, d = of?.duration || 0;
    document.body.classList.toggle('has-bookmarks', !!of);
    $('npf-marks-open').classList.toggle('hidden-place', !n);
    $('npf-marks-open').disabled = !n;
    $('npf-marks-n').textContent = n || '';
    $('npf-marks-open').setAttribute('aria-label', n === 1 ? '1 bookmark' : `${n} bookmarks`);
    const dots = $('npf-marks'), at = dots.contains(document.activeElement) ? document.activeElement.dataset.mark : '';
    const shown = _shown(), stop = shown.some(m => m.id === at) ? at : shown[0]?.id;
    dots.innerHTML = shown.map(m => `
      <button class="npf-dot" tabindex="${m.id === stop ? 0 : -1}" data-mark="${m.id}" data-color="${m.color}" style="left:${(100 * m.position / d).toFixed(3)}%" aria-label="${esc(says(m))}"></button>`).join('');
    if (at) dots.querySelector(`[data-mark="${at}"]`)?.focus({ preventScroll: true });
    if (tip && !tip.key.split(' ').every(id => shown.some(m => m.id === id))) _hush();  // removed meanwhile
    _held();
    if (inList()) fill();
  }

  /** The list at the side, as Up next (history.js). */
  function fill() {
    const list = $('marks-list');
    Keys.keep(list, () => {
      list.innerHTML = !marks?.length ? '<p class="text-sm text-outline px-2 py-6">No bookmarks in this episode.</p>' : marks.map(m => `
        <div class="mark-row" data-mark="${m.id}">
          <i class="bi bi-bookmark-fill mark-sign" data-color="${m.color}" aria-hidden="true"></i>
          <div class="min-w-0"><p ${rowKey(says(m))} class="mark-time">${time(m)}</p>${m.comment ? `<p class="mark-text">${esc(m.comment)}</p>` : ''}</div>
          <button class="np-btn mark-play" title="Play from here" aria-label="Play from ${time(m)}"><i class="bi bi-play-fill"></i></button>
        </div>`).join('');
    });
    $('marks-of').textContent = of?.title || '';
  }

  function toggle() {
    if (inList()) closeQueue();
    else NowPlaying.openDrawer('marks');
  }

  // ── the dots under a finger or a pointer ─────────────────

  const _shown = () => of?.duration ? (marks || []).filter(m => m.position <= of.duration) : [];

  /** The places a finger has on a timeline so wide: what mark-dots.js says, with the bookmarks of each and a key that stays when others come. */
  function _places(width) {
    const shown = _shown();
    return MarkDots.groups(shown.map(m => m.position / of.duration * width)).map(g => {
      const all = shown.slice(g.dots[0], g.dots[0] + g.dots[1]);
      return { ...g, marks: all, key: all.map(m => m.id).join(' '), position: (all[0].position + all.at(-1).position) / 2 };
    });
  }

  /** Pressed at x: whether that is for a bookmark (or closes the zoomed piece), and the music is not to move unless a drag begins. */
  function press(x, width, pointer) {
    const mouse = pointer === 'mouse', zoomed = tip?.kind === 'zoom' ? tip.key : '';
    const all = _places(width), hit = all[MarkDots.near(all, x, mouse ? MarkDots.CATCH : MarkDots.TAP)];
    finger = { key: '', began: all[MarkDots.near(all, x, MarkDots.CATCH)]?.key || '', tap: hit, closes: !!zoomed, mouse };
    if (zoomed && hit?.key === zoomed) finger.tap = null;  // once more on what opened it: closed
    if (tip?.kind !== 'over') _hush();
    _quiet(!!hit || finger.closes);
    return !!hit || finger.closes;
  }

  /** Dragged to x -> the place it snaps to, null when it is free. */
  function drag(x, width) {
    if (!finger) return null;
    finger.tap = null;
    finger.closes = false;
    const all = _places(width), is = key => all.findIndex(p => p.key === key), now = MarkDots.drag(all, x, is(finger.key), is(finger.began)), g = all[now.held];
    finger.began = all[now.began]?.key || '';
    if (!g) {
      finger.key = '';
      _hush();
      _quiet(false);
      return null;
    }
    if (g.key !== finger.key) {
      finger.key = g.key;
      if (!finger.mouse) navigator.vibrate?.(8);  // where the browser has it
      _tell(g, 'over', g.marks.length > 1);
    }
    return g.position;
  }

  /** The finger is gone -> whether it was for a bookmark, and the music stays where it is. */
  function lift(commit) {
    const f = finger, held = tip && f?.key === tip.key ? tip : null;
    finger = null;
    _quiet(false);
    if (!f) return false;
    if (!commit) {
      _hush();
      return true;
    }
    if (f.closes && !f.tap) return true;
    if (f.tap) {
      if (f.tap.marks.length > 1) _tell(f.tap, 'zoom');
      else {
        _hush();
        open(f.tap.marks[0].id);
      }
      return true;
    }
    if (!held) return false;
    if (held.many) _kind('zoom');
    else _stay();
    return held.many;
  }

  /** A mouse over the timeline, nothing pressed. */
  function hover(x, width) {
    if (tip && tip.kind !== 'over') return;
    const all = x === null ? [] : _places(width), g = all[MarkDots.near(all, x, MarkDots.CATCH)];
    if (!g) _hush();
    else if (g.key !== tip?.key) _tell(g, 'over');
  }

  /** From the seek bar with Page Up and Page Down: to the next bookmark, or the one before, and says it. False: there are none. */
  function next(by) {
    const shown = _shown(), now = _expected();
    if (!shown.length) return false;
    const m = by > 0 ? shown.find(x => x.position > now + 1) : shown.findLast(x => x.position < now - 2);  // just begun: the one before
    if (m) {
      _seekCommand(m.position);
      _say(says(m));
    }
    return true;
  }

  function _quiet(on) {
    $('npf-scrub').classList.toggle('on-mark', on || !!tip);  // the time under the pointer gives way
  }

  function _held() {
    const ids = tip?.key.split(' ') || [];
    for (const dot of $('npf-marks').children) dot.classList.toggle('held', ids.includes(dot.dataset.mark));
  }

  function _kind(kind) {
    tip.kind = kind;
    $('npf-mark-tip').classList.toggle('stays', kind !== 'over');
  }

  function _hush() {
    clearTimeout(tipEnds);
    if (!tip) return;
    const box = $('npf-mark-tip');
    if (box.contains(document.activeElement)) $('npf-seek').focus({ preventScroll: true });
    tip = null;
    box.className = 'npf-mark-tip';
    setTimeout(() => { if (!tip) box.innerHTML = ''; }, 200);  // once it has faded: nothing of a bookmark stays in the page
    _held();
    _quiet(false);
  }

  function _stay() {
    _kind('stays');
    clearTimeout(tipEnds);
    tipEnds = setTimeout(_hush, STAYS);
  }

  /** What is said above the dots of one place: a bookmark's time and text; of several their number under a mouse, else the zoomed piece. */
  function _tell(g, kind, zoomed = kind === 'zoom') {
    const box = $('npf-mark-tip'), many = g.marks.length > 1, [m] = g.marks, room = $('npf-scrub').clientWidth;
    clearTimeout(tipEnds);
    if (box.contains(document.activeElement)) $('npf-seek').focus({ preventScroll: true });  // the one chosen there goes
    tip = { key: g.key, many };
    box.className = `npf-mark-tip on${zoomed ? ' zoomed' : ''}`;
    if (zoomed) {
      const width = Math.min(room, 340), { wide, at } = MarkDots.spread(g.marks.map(x => x.position), width, SIDE);
      box.innerHTML = `<div class="mark-piece" style="width:${wide}px" role="group" aria-label="${g.marks.length} bookmarks close together"><canvas class="mark-piece-wave" aria-hidden="true"></canvas>${g.marks.map((x, i) => `
        <button class="mark-choice" data-mark="${x.id}" data-color="${x.color}" style="left:${at[i].toFixed(1)}px" aria-label="${esc(says(x))}"><span>${time(x)}</span></button>`).join('')}</div>`;
      box.style.width = `${width}px`;
      // the seconds between the dots as wide as they stand, before and after them as in the narrowest gap
      const p = g.marks.map(x => x.position), slow = Math.min(...p.slice(1).map((s, i) => (s - p[i]) / (at[i + 1] - at[i])));
      const when = x => {
        const i = at.findIndex(a => a > x);
        if (i > 0) return p[i - 1] + (p[i] - p[i - 1]) * (x - at[i - 1]) / (at[i] - at[i - 1]);
        return i ? p.at(-1) + (x - at.at(-1)) * slow : p[0] + (x - at[0]) * slow;
      };
      box.classList.toggle('plain', !Waveform.piece(box.querySelector('canvas'), of.duration, when));
    } else {
      box.style.width = '';
      box.innerHTML = many ? `<p class="mark-tip-time">${g.marks.length} bookmarks</p><p class="mark-tip-text">${g.marks.slice(0, 4).map(time).join(', ')}${g.marks.length > 4 ? ', ...' : ''}</p>`
        : `<p class="mark-tip-time"><i class="bi bi-bookmark-fill mark-tip-sign" data-color="${m.color}" aria-hidden="true"></i>${time(m)}</p>${m.comment ? `<p class="mark-tip-text">${esc(m.comment)}</p>` : ''}`;
    }
    // above the timeline, as wide as it at most; where there is no room above (a phone on its side) below it
    const half = box.offsetWidth / 2, x = g.position / of.duration * room, bar = $('npf-scrub').getBoundingClientRect(), all = $('np-full').getBoundingClientRect();
    const above = bar.top - all.top - box.offsetHeight - 10;
    box.style.left = `${bar.left - all.left + Math.min(room - half, Math.max(half, x))}px`;
    box.style.top = `${above >= 8 ? above : $('npf-seek').getBoundingClientRect().bottom - all.top + 10}px`;
    _kind(kind);
    _quiet(true);
    _held();
  }

  /** One of the zoomed piece: plays from there, and says for a while which one it is. */
  function _choose(id) {
    const m = marks?.find(x => x.id === id);
    if (!m) return;
    _jump({ ...m, episode: of.id });
    _tell({ marks: [m], key: m.id, position: m.position }, 'over');
    _stay();
  }

  // ── one of them ──────────────────────────────────────────

  function open(id) {
    const m = marks?.find(x => x.id === id);
    if (m) edit(m, of.names);
  }

  /** `names`: of its episode; `gone`: that one is in its podcast no longer, and may not play. */
  function edit(m, names) {
    if (queueIsOpen() && !window.matchMedia('(min-width: 1024px)').matches) closeQueue();  // it would lie over the dialog
    edits = { id: m.id, episode: m.episode, position: m.position, color: m.color, comment: m.comment, ...names };
    $('bookmark-play').classList.toggle('hidden', !!names.gone);
    $('bookmark-title').textContent = `Bookmark at ${time(m)}`;
    $('bookmark-text').value = m.comment;
    $('bookmark-who').classList.toggle('hidden', !!localStorage.getItem(_wrote()) || !!m.comment || !!marks?.some(x => x.comment));
    $('bookmark-colors').innerHTML = COLORS.map(([c, name]) => `<label class="mark-color" data-color="${c}" title="${name}"><input type="radio" name="bookmark-color" value="${c}" aria-label="${name}" data-on-change="Bookmarks.pick(this.value)"${c === m.color ? ' checked' : ''}></label>`).join('');
    color = m.color;
    AppModal.show('bookmark-edit');
  }

  function pick(c) {
    color = c;
  }

  async function save() {
    const m = edits, comment = $('bookmark-text').value.trim();
    if (!m) return;
    const change = { ...(color !== m.color ? { color } : {}), ...(comment !== m.comment ? { comment } : {}) };
    if (!Object.keys(change).length) return AppModal.hide('bookmark-edit');
    $('bookmark-save').disabled = true;
    const now = await _send({ id: m.id, ...change });
    $('bookmark-save').disabled = false;
    if (!now) return;  // what was typed stays
    if (comment) localStorage.setItem(_wrote(), '1');
    if (now.gone) {
      toast('This bookmark was removed meanwhile', 'info');
      if (of?.id === m.episode) read();
    } else if (of?.id === m.episode && marks) _keep([...marks.filter(x => x.id !== now.id), now]);
    if (edits === m) AppModal.hide('bookmark-edit');
  }

  /** Without a question, but with a way back: a new one like it, as a number that was taken away never comes back. */
  async function remove() {
    const m = edits;
    if (!m) return;
    const mark = marks?.find(x => x.id === m.id) || m;
    AppModal.hide('bookmark-edit');
    if (of?.id === m.episode && marks) _keep(marks.filter(x => x.id !== m.id));
    const now = await _send({ id: m.id, gone: true });
    if (now === null && of?.id === m.episode && marks && !marks.some(x => x.id === m.id)) _keep([...marks, mark]);
    if (!now) return;
    Toasts.show({ text: `Bookmark at ${time(m)} removed`, kind: 'done', key: 'bookmark', action: ['Undo', async () => {
      const { gone, ...mark } = m;  // its podcast and title go along: an episode that left its feed is known by them
      if (await _send({ ...mark, id: newId() }) && of?.id === m.episode) read();
    }] });
  }

  function _jump(m) {
    if (playerState?.track?.id === m.episode) _seekCommand(m.position);
    else playerCommand('play', { episode: m.episode, at: m.position });
  }

  function playIt() {
    const m = edits;
    AppModal.hide('bookmark-edit');
    if (m) _jump(m);
  }

  /** Another person listens here now (profiles.js), or podcasts were switched: nothing of the one before stays. */
  function again() {
    turn++;
    person++;
    of = marks = edits = null;
    last = Promise.resolve();
    waits = reading = 0;
    whole = missed = false;
    clearTimeout(glow);
    _button(false);
    _say('');
    Toasts.close('bookmark');
    finger = null;
    _hush();
    $('npf-mark-tip').innerHTML = '';
    AppModal.hide('bookmark-edit');
    $('bookmark-text').value = '';
    if (drawerTab === 'marks') closeQueue();
    $('marks-list').innerHTML = '';
    _draw();
  }

  function init() {
    // a finger's place is the whole timeline (press, above); these are for the keyboard and a screen reader
    $('npf-marks').addEventListener('click', e => {
      const hit = e.target.closest('.npf-dot');
      if (hit) open(hit.dataset.mark);
    });
    // one stop for all of them, the arrows go on from there (as Keys does for lists)
    $('npf-marks').addEventListener('keydown', e => {
      const by = { ArrowLeft: -1, ArrowRight: 1 }[e.key], dots = [...$('npf-marks').children], to = dots[dots.indexOf(document.activeElement) + by];
      if (!by || e.metaKey || e.ctrlKey || e.altKey) return;
      e.preventDefault();
      e.stopPropagation();
      if (!to) return;
      for (const d of dots) d.tabIndex = d === to ? 0 : -1;
      to.focus({ preventScroll: true });
    });
    $('npf-mark-tip').addEventListener('click', e => {
      const one = e.target.closest('.mark-choice'), id = tip?.key;
      if (one) return _choose(one.dataset.mark);
      if (tip?.kind !== 'stays') return;
      _hush();
      open(id);
    });
    document.addEventListener('pointerdown', e => { if (tip && !finger && !e.target.closest?.('#npf-mark-tip, #npf-seek')) _hush(); }, true);
    window.addEventListener('resize', _hush);
    document.addEventListener('wx-themechange', _hush);
    document.addEventListener('keydown', e => {
      if (e.key !== 'Escape' || tip?.kind !== 'zoom') return;
      e.stopImmediatePropagation();  // it closes the piece, not the screen under it
      _hush();
    }, true);
    $('marks-list').addEventListener('click', e => {
      const id = e.target.closest('.mark-row')?.dataset.mark, m = marks?.find(x => x.id === id);
      if (!m) return;
      if (e.target.closest('.mark-play')) _jump(m);
      else open(id);
    });
    document.addEventListener('visibilitychange', () => { if (!document.hidden) read(); });
  }

  if ($('npf-marks')) init();
  return { onState, read, add, toggle, open, edit, jump: _jump, fill, pick, save, remove, playIt, again, press, drag, lift, hover, next, hush: _hush };
})();

Acts.of('Bookmarks', Bookmarks, 'add pick playIt remove save toggle');
