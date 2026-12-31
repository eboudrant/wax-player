// ─────────────────────────────────────────────────────────────────
//  BOOKMARKS in an episode of a podcast (server/podcastmarks.py), each person's own. In Now Playing: a button that saves the place at
//  one tap, a flag for each above the waveform, a list at the side, and a dialog with a text and a color.
//  They are read when an episode begins, when Now Playing opens and when the page comes back: no event tells of a change elsewhere.
// ─────────────────────────────────────────────────────────────────

const Bookmarks = (() => {
  const NEAR = 5;        // seconds: no second one so close to another
  const SAVED = 2000;    // ms: how long the button shows that it did
  const FLAG = 24;       // px: a flag takes a tap this far on each side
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
      return;
    }
    if (!on && !of) return;
    of = on ? { id: t.id, duration: t.duration || 0, title: shownTitle(t), names: { podcast: t.podcast, title: t.title } } : null;
    marks = null;
    whole = missed = false;
    turn++;
    clearTimeout(glow);
    _button(false);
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
    if (e) {
      marks = e.marks || [];
      whole = true;
      Podcasts.marksChanged(id, marks.length);
    }
    _draw();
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
    if (!now) missed = true;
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
    const flags = $('npf-marks'), at = flags.contains(document.activeElement) ? document.activeElement.dataset.mark : '';
    const shown = d ? (marks || []).filter(m => m.position <= d) : [], stop = shown.some(m => m.id === at) ? at : shown[0]?.id;
    flags.innerHTML = shown.map(m => `
      <button class="npf-flag" tabindex="${m.id === stop ? 0 : -1}" data-mark="${m.id}" data-color="${m.color}" style="left:${(100 * m.position / d).toFixed(3)}%" title="${esc(says(m))}" aria-label="${esc(says(m))}"><i class="bi bi-bookmark-fill"></i></button>`).join('');
    if (at) flags.querySelector(`[data-mark="${at}"]`)?.focus({ preventScroll: true });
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

  // ── one of them ──────────────────────────────────────────

  function open(id) {
    const m = marks?.find(x => x.id === id);
    if (!m) return;
    if (queueIsOpen() && !window.matchMedia('(min-width: 1024px)').matches) closeQueue();  // it would lie over the dialog
    edits = { ...m, ...of.names };
    $('bookmark-title').textContent = `Bookmark at ${time(m)}`;
    $('bookmark-text').value = m.comment;
    $('bookmark-who').classList.toggle('hidden', !!localStorage.getItem(_wrote()) || marks.some(x => x.comment));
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
    Toasts.show({ text: `Bookmark at ${time(m)} removed`, kind: 'done', key: 'bookmark', actions: [['Undo', '', async () => {
      const again = { ...m, id: newId() };
      if (await _send({ ...again }) && of?.id === m.episode) read();
    }]] });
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
    AppModal.hide('bookmark-edit');
    $('bookmark-text').value = '';
    if (drawerTab === 'marks') closeQueue();
    $('marks-list').innerHTML = '';
    _draw();
  }

  function init() {
    // flags that nearly touch: the one nearest to the finger. From the keyboard: the one that has the focus
    $('npf-marks').addEventListener('click', e => {
      const hit = e.target.closest('.npf-flag');
      if (!hit) return;
      if (!e.detail) return open(hit.dataset.mark);
      const far = el => { const r = el.getBoundingClientRect(); return Math.abs(r.left + r.width / 2 - e.clientX); };
      const near = [...$('npf-marks').children].sort((a, b) => far(a) - far(b))[0];
      open((far(near) <= FLAG ? near : hit).dataset.mark);
    });
    // one stop for all of them, the arrows go on from there (as Keys does for lists)
    $('npf-marks').addEventListener('keydown', e => {
      const by = { ArrowLeft: -1, ArrowRight: 1 }[e.key], flags = [...$('npf-marks').children], next = flags[flags.indexOf(document.activeElement) + by];
      if (!by || e.metaKey || e.ctrlKey || e.altKey) return;
      e.preventDefault();
      e.stopPropagation();
      if (!next) return;
      for (const f of flags) f.tabIndex = f === next ? 0 : -1;
      next.focus({ preventScroll: true });
    });
    $('marks-list').addEventListener('click', e => {
      const id = e.target.closest('.mark-row')?.dataset.mark, m = marks?.find(x => x.id === id);
      if (!m) return;
      if (e.target.closest('.mark-play')) _jump(m);
      else open(id);
    });
    document.addEventListener('visibilitychange', () => { if (!document.hidden) read(); });
  }

  if ($('npf-marks')) init();
  return { onState, read, add, toggle, open, fill, pick, save, remove, playIt, again };
})();

Acts.of('Bookmarks', Bookmarks, 'add pick playIt remove save toggle');
