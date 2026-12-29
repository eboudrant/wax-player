// ─────────────────────────────────────────────────────────────────
//  SETS: albums grouped by hand into one multi-disc album (server/albumsets.py)
//  The grouping step (#set-modal), reached from an album's page, the covers selected on the wall, or Settings > Tidy up.
// ─────────────────────────────────────────────────────────────────

const AlbumSets = (() => {
  const $ = id => document.getElementById(id);
  const KEY = d => d.ref || String(d.id);
  let draft = null;      // {set, title, artist, year, cover, discs, more} (GET /api/sets/draft)
  let done = null;       // what to do with the album once it is saved
  let drag = null;       // the disc being moved: {key, pointer}

  const plural = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;

  async function post(path, body = {}) {
    const r = await fetch(path, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) }).catch(() => null);
    const data = await r?.json().catch(() => null) || (r && !r.ok ? {} : null);
    if (!data) {  // no answer, or one that was cut off: done or not, nobody knows
      throw Object.assign(new Error('No answer from wax-player. It may be done all the same: look at your library before you try again.'), { lost: true });
    }
    if (!r.ok) throw new Error(data.error || `error ${r.status}`);
    return data;
  }

  /** The albums changed on the server: the wall, and what is kept about the albums, follow. */
  async function reload() {
    _playingAlbums.clear();
    _drawerAlbumId = null;
    await loadAlbums();
    pollStatus();  // the count of albums in the bar
    pollPlayer();  // the album's name in the player
    if (queueIsOpen()) loadDrawerTab();
  }

  // ── the grouping step ──

  /** Open it for these albums: one (its likely set filled in), several selected, or a set to change.
   *  `then(albumId)`: after saving; without it the album's page opens. */
  async function open(ids, then = null) {
    const r = await fetch(`/api/sets/draft?albums=${ids.join(',')}`).catch(() => null);
    const data = r ? await r.json().catch(() => ({})) : {};
    if (!r?.ok) {
      toast(data.error || 'Could not open the grouping step', 'error');
      return;
    }
    draft = data;
    done = then;
    $('set-heading').textContent = draft.set ? 'Edit set' : 'Group discs';
    $('set-title').value = draft.title;
    $('set-artist').value = draft.artist;
    $('set-year').value = draft.year || '';
    $('set-genre').value = draft.genre || '';
    $('set-search').value = '';
    $('set-found').innerHTML = '';
    $('set-covers').classList.add('hidden');
    $('set-news').textContent = '';
    $('set-error').textContent = '';
    $('set-ungroup').classList.toggle('hidden', !draft.set);
    render();
    AppModal.show('set-modal');
    $('set-body').scrollTop = 0;
  }

  const coverOf = d => (d.art_hash ? `/art/${d.art_hash}-300.jpg` : '');

  function thumb(d, cls = 'w-10 h-10') {
    const src = coverOf(d);
    return src ? `<img src="${esc(src)}" alt="" loading="lazy" class="${cls} rounded object-cover shrink-0">`
      : `<span class="${cls} rounded bg-surface-high flex items-center justify-center shrink-0"><i class="bi bi-vinyl text-outline-v"></i></span>`;
  }

  /** The disc whose cover the set has: the one picked, else the first with a cover. */
  function coverDisc() {
    return draft.discs.find(d => draft.cover && KEY(d) === draft.cover && d.art_hash) || draft.discs.find(d => d.art_hash) || null;
  }

  /** "3", or "3-4" for an album that has two discs itself. */
  function numbers() {
    let n = 0;
    return draft.discs.map(d => {
      const from = n + 1;
      n += Math.max(1, d.disc_count || 1);
      return n > from ? `${from}-${n}` : String(from);
    });
  }

  function render() {
    const c = coverDisc();
    $('set-cover').innerHTML = `${thumb(c || {}, 'w-full h-full')}<span class="set-cover-label">Change</span>`;
    const covers = new Set(draft.discs.map(d => d.art_hash).filter(Boolean));
    $('set-cover').disabled = covers.size < 2;  // every disc has the same one: the set's page can look for others
    const tracks = draft.discs.reduce((n, d) => n + d.track_count, 0);
    const nums = numbers();
    const last = nums.length ? nums[nums.length - 1].split('-').pop() : '0';
    $('set-count').textContent = `${plural(Number(last), 'disc')} · ${plural(tracks, 'track')}`;
    $('set-discs').innerHTML = draft.discs.map((d, i) => `
      <li class="set-disc ${d.missing ? 'missing' : ''} ${drag?.key === KEY(d) ? 'dragging' : ''}" data-key="${esc(KEY(d))}">
        <button class="set-grip" type="button" aria-label="Move ${esc(d.name || d.title)}: drag, or the arrow keys" title="Drag to change the order"><i class="bi bi-grip-vertical"></i></button>
        <span class="set-number">${nums[i]}</span>
        ${thumb(d)}
        <span class="min-w-0">
          <input class="set-name" type="text" autocomplete="off" spellcheck="false" maxlength="300" value="${esc(d.name)}" placeholder="${esc(d.title)}" aria-label="Name of disc ${nums[i]}">
          <span class="block text-xs text-outline truncate">${d.missing ? 'Not in the library right now' : `${plural(d.track_count, 'track')} · ${esc(d.title)}`}</span>
        </span>
        <button class="track-action set-remove" type="button" aria-label="Take ${esc(d.name || d.title)} out" title="Take out"><i class="bi bi-x-lg"></i></button>
      </li>`).join('');
    $('set-more').classList.toggle('hidden', !draft.more.length);
    $('set-more-list').innerHTML = draft.more.map(d => addRow(d)).join('');
    const save = $('set-save');
    if (draft.busy) save.innerHTML = `<span class="inline-block w-3 h-3 border-2 border-current border-t-transparent rounded-full animate-spin"></span> ${draft.busy}`;
    else save.textContent = draft.set ? 'Save' : draft.discs.length < 2 ? 'Group discs' : `Group ${plural(Number(last), 'disc')}`;
    if (!draft.busy) save.style.minWidth = '';
    save.disabled = !!draft.busy || draft.discs.length < 2;
    $('set-ungroup').disabled = !!draft.busy;
    $('set-cancel').textContent = draft.busy ? 'Close' : 'Cancel';  // what runs goes on without the step
    $('set-hint').textContent = draft.discs.length < 2 ? 'Add another disc to make a set.' : 'Your music files are not changed. You can ungroup at any time.';
  }

  function addRow(d) {
    return `<button class="set-add" type="button" data-id="${d.id}">
      ${thumb(d)}
      <span class="min-w-0 text-left"><span class="block text-sm text-on-surface truncate">${esc(d.title)}</span>
        <span class="block text-xs text-on-surface-v truncate">${esc(d.artist)}${d.year ? ` · ${d.year}` : ''} · ${plural(d.track_count, 'track')}</span></span>
      <i class="bi bi-plus-lg text-primary"></i></button>`;
  }

  /** The albums matching the search, without the ones in the set already and other sets. */
  function search() {
    const words = foldText($('set-search').value.trim()).split(/\s+/).filter(Boolean);
    const box = $('set-found');
    if (!words.length) {
      box.innerHTML = '';
      return;
    }
    const inside = new Set(draft.discs.map(d => d.id));
    const says = a => foldText(`${a.title} ${a.artist} ${a.year || ''} ${a.folder}`);
    const found = albums.filter(a => !a.set && !a.arriving && !inside.has(a.id) && words.every(w => says(a).includes(w)));
    box.innerHTML = found.length
      ? found.slice(0, 12).map(addRow).join('') + (found.length > 12 ? `<p class="text-xs text-outline py-2">${found.length - 12} more: type more words.</p>` : '')
      : '<p class="text-xs text-outline py-2">No album matches.</p>';
  }

  function add(id) {
    const known = draft.more.find(d => d.id === id);
    const a = albums.find(x => x.id === id);
    if (!known && !a) return;
    draft.more = draft.more.filter(d => d.id !== id);
    draft.discs.push(known || {
      id, ref: '', name: a.title, title: a.title, artist: a.artist, year: a.year, track_count: a.track_count, duration: a.duration, art_hash: a.art_hash, disc_count: a.discs || 1,
    });
    $('set-search').value = '';
    $('set-found').innerHTML = '';
    render();
    $('set-discs').lastElementChild?.scrollIntoView({ block: 'nearest' });
  }

  function remove(key) {
    draft.discs = draft.discs.filter(d => KEY(d) !== key);
    render();
  }

  function move(key, to) {
    const from = draft.discs.findIndex(d => KEY(d) === key);
    if (from < 0 || to < 0 || to >= draft.discs.length || to === from) return false;
    draft.discs.splice(to, 0, draft.discs.splice(from, 1)[0]);
    render();
    return true;
  }

  // ── moving a disc: drag its handle (finger or mouse), or the arrow keys on it ──

  function dragStart(e) {
    const grip = e.target.closest('.set-grip');
    if (!grip || e.button > 0) return;
    e.preventDefault();
    drag = { key: grip.closest('.set-disc').dataset.key, pointer: e.pointerId };
    $('set-discs').setPointerCapture(e.pointerId);  // the list stays while its rows are drawn again
    render();
  }

  function dragMove(e) {
    if (!drag || e.pointerId !== drag.pointer) return;
    const rows = [...$('set-discs').children];
    const i = rows.findIndex(r => r.dataset.key === drag.key);
    const middle = r => { const b = r.getBoundingClientRect(); return b.top + b.height / 2; };
    let to = i;
    while (to > 0 && e.clientY < middle(rows[to - 1])) to--;
    while (to < rows.length - 1 && e.clientY > middle(rows[to + 1])) to++;
    if (to !== i) move(drag.key, to);
    const body = $('set-body');
    const box = body.getBoundingClientRect();  // near an edge: a long list scrolls along
    if (e.clientY < box.top + 48) body.scrollTop -= 12;
    if (e.clientY > box.bottom - 48) body.scrollTop += 12;
  }

  function dragEnd(e) {
    if (!drag || e.pointerId !== drag.pointer) return;
    drag = null;
    render();
  }

  // ── the cover: one of the discs' ──

  function toggleCovers() {
    const box = $('set-covers');
    const seen = new Set();
    const current = coverDisc()?.art_hash;
    box.innerHTML = draft.discs.filter(d => d.art_hash && !seen.has(d.art_hash) && seen.add(d.art_hash)).map(d => `
      <button class="set-cover-choice ${d.art_hash === current ? 'active' : ''}" type="button" data-key="${esc(KEY(d))}" title="${esc(d.name || d.title)}">${thumb(d, 'w-16 h-16')}</button>`).join('');
    box.classList.toggle('hidden');
  }

  function pickCover(key) {
    const i = draft.discs.findIndex(d => KEY(d) === key);
    if (i < 0) return;
    draft.cover = KEY(draft.discs[i]);
    $('set-covers').classList.add('hidden');
    render();
  }

  // ── saving, ungrouping ──

  /** The step is still open for what was sent: it may have been closed while that was saved, or be open for something else now. */
  const stillOpen = sent => draft === sent && !!AppModal.getInstance('set-modal');

  const SLOW = 5000;  // ms: longer than grouping takes, also for many discs
  let slow = 0;

  /** Sent: the step says so until the answer is there, and takes no second press. */
  function working(text) {
    const sent = draft, button = $('set-save');
    draft.busy = text;
    $('set-error').textContent = $('set-news').textContent = '';
    button.style.minWidth = `${button.offsetWidth}px`;  // it keeps its place under the finger
    render();
    clearTimeout(slow);  // of a try before this one
    slow = setTimeout(() => { if (sent.busy && stillOpen(sent)) $('set-news').textContent = 'It takes longer than usual. You can close this, it goes on.'; }, SLOW);
  }

  /** Not done: said in the step, or in passing when it is gone. */
  function refused(sent, e) {
    sent.busy = '';
    if (e.lost) reload().catch(() => {});  // the wall shows it, once wax-player answers again
    if (!stillOpen(sent)) return toast(e.lost ? e.message : `The set was not changed: ${e.message}`, 'error');
    $('set-news').textContent = '';
    $('set-error').textContent = e.message;
    render();
  }

  /** Done: the step closes, and the album's page opens. Whoever closed the step meanwhile stays where they are. */
  async function finish(sent, id, then = null) {
    const here = stillOpen(sent);
    if (here) await AppModal.close('set-modal');  // the page gets its place back before another one opens
    await reload();
    if (then) then(id);
    else if (here || (currentView === 'album' && _currentAlbum?.set && !albums.some(a => a.id === _currentAlbum.id))) show(id);  // the page of a set that is no more
    else if (currentView === 'album') reloadAlbumPage();
  }

  async function save() {
    if (draft.busy) return;
    const sent = draft, then = done, title = $('set-title').value.trim();
    working(draft.set ? 'Saving…' : 'Grouping…');
    let r;
    try {
      r = await post(draft.set ? `/api/sets/${draft.set}` : '/api/sets', {
        title: $('set-title').value,
        artist: $('set-artist').value,
        year: $('set-year').value.trim(),
        genre: $('set-genre').value,
        cover: draft.cover || '',
        discs: draft.discs.map(d => ({ id: d.id, ref: d.ref, name: d.name })),
      });
    } catch (e) {
      return refused(sent, e);
    }
    Selection.stop();
    toast(sent.set ? 'Set saved' : `Grouped into “${title}”`, 'success');
    await finish(sent, r.album, then);
  }

  /** The album's page; from another album's page, in its place (that album may be a disc of the set now). */
  function show(id) {
    if (!id) {
      if (currentView === 'album') closeAlbum();
    } else if (currentView === 'album') {
      _currentAlbum = null;
      openAlbumPage(id);
    } else {
      showAlbum(id);
    }
  }

  async function ungroup() {
    if (draft.busy) return;
    const sent = draft;
    const { set, title } = sent;
    working('Ungrouping…');
    let r;
    try {
      r = await post(`/api/sets/${set}/ungroup`);
    } catch (e) {
      return refused(sent, e);
    }
    await finish(sent, r.albums[0]);
    actionToast({ label: 'Ungrouped', text: title, sub: `${plural(r.albums.length, 'album')} again`, key: `set:${set}`, actions: [['Undo', 'bi-arrow-counterclockwise', () => restore(set)]] });
  }

  async function restore(set) {
    try {
      const r = await post(`/api/sets/${set}/restore`);
      await reload();
      show(r.album);
    } catch (e) {
      toast(e.message, 'error');
    }
  }

  // ── "Disc 7 of a set of 18?" on an album's page ──

  function hintHtml(album) {
    const h = album.set_hint;
    if (!h) return '';
    const text = h.album
      ? [`Another disc of “${esc(h.title)}”?`, 'It is in the same folder as the discs of that set.']
      : [`Disc ${h.disc} of a set of ${h.count}?`, `Its folder holds ${h.count} discs, shown as ${h.count} albums.`];
    return `
      <div class="set-hint">
        <i class="bi bi-collection text-primary text-lg"></i>
        <div class="set-hint-text"><p class="text-sm font-bold text-on-surface">${text[0]}</p><p class="text-xs text-outline">${text[1]}</p></div>
        <div class="flex gap-2">
          <button class="btn-primary-new" onclick="AlbumSets.open([${h.album ? `${h.album}, ` : ''}${album.id}])">${h.album ? 'Add it' : 'Group discs'}</button>
          <button class="btn-ghost-new" data-place="${esc(h.place)}" onclick="AlbumSets.refuse(this.dataset.place, this.closest('.set-hint'))">Not a set</button>
        </div>
      </div>`;
  }

  async function refuse(place, el) {
    try {
      await post('/api/sets/refuse', { place });
    } catch (e) {
      toast(e.message, 'error');
      return;
    }
    el.remove();
    renderSummary();
    actionToast({ label: 'Not a set', text: 'It is not suggested again', key: 'set-refused', actions: [['Undo', 'bi-arrow-counterclockwise', async () => {
      await post('/api/sets/allow', { place }).catch(e => toast(e.message, 'error'));
      renderSummary();
      if (currentView === 'album' && _currentAlbum) openAlbumPage(_currentAlbum.id);
    }]] });
  }

  // ── Settings > Tidy up: the likely sets ──

  let suggestions = [];

  async function renderSummary() {
    const line = $('sets-summary');
    try {
      suggestions = await apiGet('/api/sets/suggestions');
    } catch (e) {
      line.textContent = 'Discs to group: could not check.';
      return;
    }
    SettingsNav.tidy({ sets: suggestions.length });
    line.textContent = suggestions.length ? `${plural(suggestions.length, 'likely set')} of discs shown as separate albums` : 'No discs to group.';
    $('sets-review').classList.toggle('hidden', !suggestions.length);
    $('sets-body').innerHTML = suggestions.length ? suggestions.map((s, i) => `
      <article class="set-suggestion bg-surface-low rounded-lg p-4" data-index="${i}">
        <div class="flex items-center gap-4">
          <div class="set-stack">${s.discs.slice(0, 3).map(d => thumb(d, 'w-14 h-14')).join('')}</div>
          <div class="min-w-0 flex-1">
            <p class="font-headline font-bold text-on-surface truncate">${esc(s.title)}</p>
            <p class="text-sm text-on-surface-v truncate">${esc(s.artist)}</p>
            <p class="text-xs text-outline">${s.album ? `${plural(s.discs.length, 'disc')} to add to this set` : plural(s.discs.length, 'disc')}</p>
          </div>
        </div>
        <p class="text-xs text-on-surface-v mt-3 line-clamp-2">${s.discs.map(d => esc(d.name)).join(' · ')}</p>
        <p class="font-mono text-2xs text-outline break-all mt-1">${esc(s.folder)}</p>
        <div class="flex gap-2 mt-3">
          <button class="btn-primary-new" onclick="AlbumSets.openSuggestion(${i})">${s.album ? 'Add' : 'Group'}</button>
          <button class="btn-ghost-new" onclick="AlbumSets.refuseSuggestion(${i}, this.closest('article'))">Not a set</button>
        </div>
      </article>`).join('') : '<p class="text-sm text-outline">Nothing left to group.</p>';
  }

  function openSuggestion(i) {
    const s = suggestions[i];
    open([...(s.album ? [s.album] : []), ...s.discs.map(d => d.id)], renderSummary);  // back to the list, with one less
  }

  function init() {
    const bar = $('now-playing');  // how much of a full-screen dialog it covers (the waveform, the text size change it)
    new ResizeObserver(() => document.documentElement.style.setProperty('--np-height', `${bar.offsetHeight}px`)).observe(bar);
    const list = $('set-discs');
    list.addEventListener('pointerdown', dragStart);
    list.addEventListener('pointermove', dragMove);
    for (const end of ['pointerup', 'pointercancel']) list.addEventListener(end, dragEnd);
    list.addEventListener('input', e => {
      const d = draft.discs.find(x => KEY(x) === e.target.closest('.set-disc')?.dataset.key);
      if (d) d.name = e.target.value;
    });
    list.addEventListener('click', e => {
      if (e.target.closest('.set-remove')) remove(e.target.closest('.set-disc').dataset.key);
    });
    list.addEventListener('keydown', e => {
      const step = { ArrowUp: -1, ArrowDown: 1 }[e.key];
      if (!step || !e.target.closest('.set-grip')) return;
      e.preventDefault();
      const key = e.target.closest('.set-disc').dataset.key;
      if (move(key, draft.discs.findIndex(d => KEY(d) === key) + step)) {
        [...list.children].find(r => r.dataset.key === key)?.querySelector('.set-grip').focus();
      }
    });
    for (const id of ['set-found', 'set-more-list']) {
      $(id).addEventListener('click', e => {
        const b = e.target.closest('.set-add');
        if (b) add(Number(b.dataset.id));
      });
    }
    $('set-covers').addEventListener('click', e => {
      const b = e.target.closest('.set-cover-choice');
      if (b) pickCover(b.dataset.key);
    });
  }

  return { open, init, reload, search, save, ungroup, toggleCovers, hintHtml, refuse, renderSummary, openSuggestion, refuseSuggestion: (i, el) => refuse(suggestions[i].place, el) };
})();

// ── selecting covers on the wall, to group them: Select albums in the shortcuts menu, or a long press on a cover ──

const Selection = (() => {
  const LONG_PRESS = 500;  // ms
  let ids = null;     // the albums selected, in the order they were tapped; null: not selecting
  let press = null;   // a finger down on a cover: {timer, x, y}
  let swallow = false;  // the click that follows a long press

  const active = () => ids !== null;

  function _bar() {
    const bar = document.getElementById('select-bar');
    bar.classList.toggle('hidden', !active());
    document.getElementById('library-chips').classList.toggle('select-hidden', active());
    document.body.classList.toggle('selecting', active());
    if (!active()) return;
    document.getElementById('select-count').textContent = ids.length ? `${ids.length} selected` : 'Tap the covers to group';
    document.getElementById('select-group').disabled = ids.length < 2;
  }

  /** The marks on the covers drawn (again). */
  function mark() {
    document.querySelectorAll('#library-grid [data-album-id]').forEach(el => {
      const n = active() ? ids.indexOf(Number(el.dataset.albumId)) : -1;
      el.classList.toggle('selected', n >= 0);
      const button = el.querySelector('[data-act]');  // the card's own, for the keyboard and screen readers
      if (active()) button.setAttribute('aria-pressed', String(n >= 0));
      else button.removeAttribute('aria-pressed');
      let m = el.querySelector('.select-mark');
      if (!active()) {
        m?.remove();
        return;
      }
      if (!m) {
        m = document.createElement('span');
        m.className = 'select-mark';
        el.querySelector('.select-on').appendChild(m);
      }
      m.textContent = n >= 0 ? String(n + 1) : '';
    });
  }

  function start(first = null) {
    ids = first ? [first] : [];
    _bar();
    mark();
  }

  function stop() {
    if (!active()) return;
    ids = null;
    _bar();
    mark();
  }

  function toggle(id) {
    ids = ids.includes(id) ? ids.filter(x => x !== id) : [...ids, id];
    _bar();
    mark();
  }

  /** A tap on a cover: its page, or its selection. */
  function tap(id) {
    if (swallow) return;
    if (active()) toggle(id);
    else showAlbum(id);
  }

  /** The albums were loaded again: the ones gone leave the selection. */
  function refresh() {
    if (active()) ids = ids.filter(id => albums.some(a => a.id === id));
    _bar();
    mark();
  }

  function init() {
    const grid = document.getElementById('library-grid');
    const cancel = () => { clearTimeout(press?.timer); press = null; };
    grid.addEventListener('pointerdown', e => {
      swallow = false;
      const el = e.target.closest('[data-album-id]');
      if (e.pointerType !== 'touch' || !el || e.target.closest('.album-play')) return;
      cancel();
      press = { x: e.clientX, y: e.clientY, timer: setTimeout(() => {
        press = null;
        swallow = true;
        const id = Number(el.dataset.albumId);
        if (active()) toggle(id);
        else start(id);
        navigator.vibrate?.(10);
      }, LONG_PRESS) };
    });
    grid.addEventListener('pointermove', e => { if (press && Math.hypot(e.clientX - press.x, e.clientY - press.y) > 10) cancel(); });
    for (const t of ['pointerup', 'pointercancel']) grid.addEventListener(t, cancel);
    grid.addEventListener('contextmenu', e => { if (swallow || press) e.preventDefault(); });  // the phone's own menu on an image
    document.addEventListener('keydown', e => {
      if (e.key === 'Escape' && active() && currentView === 'library' && !AppModal.top() && !queueIsOpen()) stop();
    });
  }

  return { active, start, stop, tap, mark, refresh, init, toggleMode: () => (active() ? stop() : start()), group: () => AlbumSets.open(ids) };
})();
