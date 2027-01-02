// ─────────────────────────────────────────────────────────────────
//  SETS: albums grouped by hand into one multi-disc album (server/albumsets.py)
//  The grouping step (#set-modal), reached from an album's page, the covers selected on the wall, or Settings > Tidy up.
// ─────────────────────────────────────────────────────────────────

const AlbumSets = (() => {
  const $ = id => document.getElementById(id);
  const KEY = d => d.ref || String(d.id);
  let draft = null;      // {set, title, artist, year, cover, discs, more, merged, order_from, tracks} (GET /api/sets/draft)
  let done = null;       // what to do with the album once it is saved
  let drag = null;       // the disc being moved: {key, pointer}

  const plural = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;

  async function post(path, body = {}) {
    const r = await fetch(path, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) }).catch(() => null);
    const data = await r?.json().catch(() => null) || (r && !r.ok ? {} : null);
    if (!data) {  // no answer, or one that was cut off: done or not, nobody knows
      throw Object.assign(new Error('No answer from Wax Player. It may be done all the same: look at your library before you try again.'), { lost: true });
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

  let opening = 0;

  /** Open it for these albums: one (its likely set filled in), several selected, or a set to change.
   *  `then(albumId)`: after saving; without it the album's page opens. `alone`: this one album, whose discs are to be one. */
  async function open(ids, then = null, alone = false) {
    const turn = ++opening;
    const r = await fetch(`/api/sets/draft?albums=${ids.join(',')}${alone ? '&alone=1' : ''}`, { signal: AbortSignal.timeout?.(20000) }).catch(() => null);
    const data = r ? await r.json().catch(() => ({})) : {};
    if (turn !== opening) return;  // tapped again: the last one counts
    if (!r?.ok) {
      toast(data.error || 'Could not open the grouping step', 'error');
      return;
    }
    if (alone && !data.tracks) {  // an older server, behind a page of a newer one
      toast('This Wax Player cannot do that: reload the page', 'error');
      return;
    }
    draft = data;
    done = then;
    // the owner's own order, while another is tried: also when only a track that is away has a place of its own
    if (draft.merged && draft.tracks.some(t => t.missing)) draft.order_from = 'hand';
    draft.hand = draft.order_from === 'hand' ? draft.tracks : null;
    draft.was = draft.set ? JSON.stringify(body(draft)) : '';
    if (alone) draft.merged = true;
    draft.alone = alone || (draft.merged && draft.discs.length === 1);
    $('set-heading').textContent = draft.set ? 'Edit set' : alone ? 'Make one disc' : 'Group discs';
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
    $('set-ungroup').textContent = draft.alone ? `Back to ${plural(draft.discs[0].disc_count, 'disc')}` : 'Ungroup';
    $('set-adding').classList.toggle('hidden', !!draft.alone);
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

  /** Written only when it changed: a button that is pressed right now keeps what is under the finger. */
  function put(id, html) {
    const el = $(id);
    if (el.dataset.html === html) return;
    el.innerHTML = el.dataset.html = html;
  }

  function render() {
    const c = coverDisc();
    $('set-cover').innerHTML = `${thumb(c || {}, 'w-full h-full')}<span class="set-cover-label">Change</span>`;
    const covers = new Set(draft.discs.map(d => d.art_hash).filter(Boolean));
    Locked.set($('set-cover'), covers.size < 2 ? 'Every disc has the same cover. The album’s own page can look for another one.' : '');
    const tracks = draft.discs.reduce((n, d) => n + d.track_count, 0);
    const nums = numbers();
    const last = nums.length ? nums[nums.length - 1].split('-').pop() : '0';
    const choice = !!draft.tracks && Number(last) >= 2 && !(draft.alone && draft.set);  // an older server does not know it; one album made one disc has "Back to 2 discs"
    if (!choice && !draft.alone && draft.discs.length < 2) draft.merged = false;  // an ordinary album is one disc already
    const one = !!draft.merged, all = draft.tracks?.length ?? 0;
    $('set-count').textContent = one ? plural(all, 'track') : `${plural(Number(last), 'disc')} · ${plural(tracks, 'track')}`;
    $('set-one').classList.toggle('hidden', !choice);
    const words = (long, short) => `<span class="hidden sm:inline">${long}</span><span class="sm:hidden">${short}</span>`;
    const [many, single] = [plural(Number(last), 'disc'), words('All on one disc', 'One disc')];
    put('set-one', [[false, draft.alone ? many : words('Each album is a disc', many)], [true, single]].map(([v, text]) =>
      `<button type="button" role="radio" aria-checked="${v === one}" tabindex="${v === one ? 0 : -1}" data-one="${v}">${text}</button>`).join(''));
    $('set-discs').classList.toggle('hidden', one);
    $('set-tracks').classList.toggle('hidden', !one);
    $('set-order').classList.toggle('hidden', !one);
    if (one) {
      put('set-order', `Order: <b>${OneDisc.orderName(draft.order_from, draft.alone)}</b> <i class="bi bi-chevron-down" aria-hidden="true"></i>`);
      drawTracks();
    }
    $('set-discs').innerHTML = draft.discs.map((d, i) => `
      <li class="set-disc ${d.missing ? 'missing' : ''} ${drag?.key === KEY(d) ? 'dragging' : ''}" data-key="${esc(KEY(d))}">
        <button class="set-grip" type="button" aria-label="Move ${esc(d.name || d.title)}: drag, or the arrow keys" title="Drag to change the order"><i class="bi bi-grip-vertical"></i></button>
        <span class="set-number">${nums[i]}</span>
        ${thumb(d)}
        <span class="min-w-0">
          <input class="set-name" type="text" autocomplete="off" spellcheck="false" maxlength="300" value="${esc(d.name)}" placeholder="${esc(d.title)}" aria-label="Name of disc ${nums[i]}">
          <span class="block text-xs text-outline truncate">${d.missing ? 'Not in the library right now' : `${plural(d.track_count, 'track')} · ${esc(d.title)}`}</span>
        </span>
        ${draft.alone ? '' : `<button class="track-action set-remove" type="button" aria-label="Take ${esc(d.name || d.title)} out" title="Take out"><i class="bi bi-x-lg"></i></button>`}
      </li>`).join('');
    $('set-more').classList.toggle('hidden', !draft.more.length || !!draft.alone);
    $('set-more-list').innerHTML = draft.more.map(d => addRow(d)).join('');
    const save = $('set-save');
    if (draft.busy) put('set-save', `<span class="inline-block w-3 h-3 border-2 border-current border-t-transparent rounded-full animate-spin"></span> ${draft.busy}`);
    else put('set-save', draft.set ? 'Save' : one ? `Make one disc<span class="hidden sm:inline"> of ${plural(all, 'track')}</span>` : draft.discs.length < 2 ? 'Group discs' : `Group ${plural(Number(last), 'disc')}`);
    if (!draft.busy) save.style.minWidth = '';
    const enough = one ? all > 1 : draft.discs.length > 1;
    save.disabled = !!draft.busy || (one && !!draft.reading);
    Locked.set(save, enough ? '' : draft.alone ? 'As it is now: nothing to save.' : 'Add another disc first.');
    $('set-ungroup').disabled = !!draft.busy;
    $('set-hint').textContent = one ? `Drag a track, or type its number. Your music files are not changed.${draft.alone ? '' : ' You can ungroup at any time.'}`
      : draft.alone ? 'As it is now: nothing to save.'
        : draft.discs.length < 2 ? 'Add another disc to make a set.' : 'Your music files are not changed. You can ungroup at any time.';
    $('set-cancel').textContent = draft.busy ? 'Close' : 'Cancel';  // what runs goes on without the step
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
    if (draft.tracks) readTracks(draft.discs[draft.discs.length - 1]);
    render();
    $(draft.merged ? 'set-tracks' : 'set-discs').lastElementChild?.scrollIntoView({ block: 'nearest' });
  }

  function remove(key) {
    const gone = draft.discs.find(d => KEY(d) === key);
    draft.discs = draft.discs.filter(d => d !== gone);
    if (draft.tracks && gone) {
      const away = gone.missing && !draft.discs.some(d => d.missing);  // the tracks that are away do not say of which album they were
      const others = list => list.filter(t => t.disc !== (gone.ref || gone.own) && !(away && t.missing));
      draft.hand = draft.hand && others(draft.hand);
      draft.tracks = others(draft.tracks);
      order();
    }
    render();
  }

  // ── all on one disc (onedisc.js) ──

  /** The tracks of an album that was added: to the end of an order made by hand, else where the order puts them. */
  async function readTracks(d) {
    const mine = draft;
    mine.reading = (mine.reading || 0) + 1;
    const r = await fetch(`/api/sets/draft?albums=${d.id}&alone=1`).catch(() => null);
    const read = r?.ok ? await r.json().catch(() => null) : null;
    mine.reading -= 1;
    if (!mine.discs.includes(d)) return stillOpen(mine) && render();  // taken out again meanwhile
    if (!read?.tracks) {
      mine.discs = mine.discs.filter(x => x !== d);
      if (stillOpen(mine)) { toast(`“${d.title}” could not be added`, 'error'); render(); }
      return;
    }
    d.own = read.discs[0].ref;
    if (mine.hand) mine.hand = [...mine.hand, ...read.tracks];
    mine.tracks = [...mine.tracks, ...read.tracks];
    if (!stillOpen(mine)) return;
    order();
    render();  // a number half typed stays: it counts once its field is left
  }

  const orders = () => OneDisc.orders(draft.tracks, draft.discs.map(d => d.ref || d.own));

  /** The tracks in this order, or in the best there is when it does not fit them (any more). */
  function order(name = draft.order_from) {
    const all = { ...orders(), ...(draft.hand ? { hand: draft.hand } : {}) };
    draft.order_from = all[name] ? name : Object.keys(all)[0];
    draft.tracks = all[draft.order_from];
  }

  function pickOrder(button) {
    take(typing());
    render();
    const names = Object.keys(orders());
    if (draft.alone && names.includes('tags')) names.splice(names.indexOf('albums'), 1);  // the same, for one album
    if (draft.hand) names.push('hand');
    PopMenu.toggle(button, 'set-order', () => names.map(n => ({ name: OneDisc.orderName(n, draft.alone), on: n === draft.order_from, last: true, run: () => { order(n); render(); } })));
  }

  /** The tracks as the owner put them, now that this one has moved. */
  function moved(tracks, ref) {
    draft.tracks = draft.hand = tracks;
    draft.order_from = 'hand';
    const t = tracks.find(x => x.ref === ref);
    $('set-say').textContent = `${t.title} is now ${tracks.indexOf(t) + 1} of ${tracks.length}`;
  }

  /** The number typed in this field counts now, before anything else is done with the tracks. By itself it draws nothing. */
  function take(field) {
    if (!field?.typed) return;
    field.typed = false;
    const ref = field.closest('.set-track').dataset.key, tracks = OneDisc.numbered(draft.tracks, ref, field.value);
    field.value = field.defaultValue;
    if (field === typing()) field.select();  // the next digit begins a new number
    if (tracks.some((t, i) => t !== draft.tracks[i])) moved(tracks, ref);
  }

  /** A number still being typed: a tap on a button does not leave the field in every browser. */
  const typing = () => $('set-tracks').querySelector('.track-number:focus');

  /** A number was typed, and the field left. Drawn again once the focus is where Tab or a tap took it. */
  function left(field) {
    const mine = draft;
    if (!field.typed) return;
    take(field);
    setTimeout(() => { if (stillOpen(mine)) render(); });
  }

  let drawing = false;  // a field that goes as its row is drawn again was not left by anyone

  /** The rows of the tracks: the focus stays on its track, and what is half typed there too. */
  function drawTracks() {
    const box = $('set-tracks'), at = document.activeElement, row = box.contains(at) && at.closest('.set-track');
    const key = row && row.dataset.key, number = row && at.matches('.track-number');
    drawing = true;
    box.innerHTML = draft.tracks.map((t, i) => OneDisc.rowHtml(t, i, draft.tracks.length, { album: draft.alone, dragging: drag?.key === t.ref })).join('');
    drawing = false;
    const again = key && [...box.children].find(r => r.dataset.key === key)?.querySelector(number ? '.track-number' : '.set-grip');
    if (!again) return;
    again.focus({ preventScroll: true });  // the list stays where it was scrolled to
    if (number && at.typed) {
      Object.assign(again, { value: at.value, typed: true });
      again.setSelectionRange(at.selectionStart, at.selectionEnd);
    } else if (number) again.select();
  }

  /** The list that shows: of tracks on one disc, else of discs. */
  const shown = () => $(draft.merged ? 'set-tracks' : 'set-discs');
  const place = key => (draft.merged ? draft.tracks.findIndex(t => t.ref === key) : draft.discs.findIndex(d => KEY(d) === key));

  function move(key, to) {
    if (draft.merged) {
      if (to < 0 || to >= draft.tracks.length || to === place(key)) return false;
      moved(OneDisc.numbered(draft.tracks, key, to + 1), key);
      render();
      return true;
    }
    const from = draft.discs.findIndex(d => KEY(d) === key);
    if (from < 0 || to < 0 || to >= draft.discs.length || to === from) return false;
    draft.discs.splice(to, 0, draft.discs.splice(from, 1)[0]);
    if (draft.tracks && draft.order_from === 'albums') order();
    render();
    return true;
  }

  // ── moving a disc: drag its handle (finger or mouse), or the arrow keys on it ──

  function dragStart(e) {
    const grip = e.target.closest('.set-grip');
    if (!grip || e.button > 0) return;
    e.preventDefault();
    take(typing());
    drag = { key: grip.closest('.set-disc').dataset.key, pointer: e.pointerId };
    shown().setPointerCapture(e.pointerId);  // the list stays while its rows are drawn again
    render();
  }

  function dragMove(e) {
    if (!drag || e.pointerId !== drag.pointer) return;
    const rows = [...shown().children];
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

  /** What is sent of a step. */
  const body = d => ({
    title: d.title, artist: d.artist, year: String(d.year || ''), genre: d.genre || '', cover: d.cover || '',
    discs: d.discs.map(x => ({ id: x.id, ref: x.ref, name: x.name })),
    ...(d.tracks ? { merged: !!d.merged, ...(d.merged ? { tracks: d.tracks.map(t => (t.id ? { id: t.id } : { ref: t.ref })) } : {}) } : {}),
  });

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
    if (draft.merged) take(typing());
    const sent = draft, then = done, title = $('set-title').value.trim();
    working(draft.set ? 'Saving…' : 'Grouping…');
    let r;
    try {
      r = await post(draft.set ? `/api/sets/${draft.set}` : '/api/sets', body({
        ...draft, title: $('set-title').value, artist: $('set-artist').value, year: $('set-year').value.trim(), genre: $('set-genre').value,
      }));
    } catch (e) {
      return refused(sent, e);
    }
    Selection.stop();
    const made = sent.merged && !(sent.was && JSON.parse(sent.was).merged);
    if (!made) toast(sent.set ? 'Set saved' : `Grouped into “${title}”`, 'success');
    await finish(sent, r.album, then);
    if (made) actionToast({ kind: 'done', cover: pictureOf(r.album), label: `Made one disc of ${plural(sent.tracks.length, 'track')}`, text: title, key: `one:${r.album}`, action: undo(sent, r) });
  }

  const pictureOf = id => artUrl(albums.find(a => a.id === id) || {});

  /** Back from one disc: a new album is taken apart, a set has its discs again (when none was taken out of it). */
  function undo(sent, r) {
    const was = sent.was ? JSON.parse(sent.was) : null;
    if (was && was.discs.some(d => !sent.discs.some(x => x.ref === d.ref))) return null;
    return ['Undo', async () => {
      try {
        const set = sent.set || (await apiGet(`/api/albums/${r.album}`)).set_id;
        const back = await post(was ? `/api/sets/${set}` : `/api/sets/${set}/ungroup`, was || {});
        await reload();
        show(was ? back.album : back.albums[0]);
      } catch (e) {
        toast(e.message, 'error');
      }
    }];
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
    actionToast({ kind: 'done', cover: pictureOf(r.albums[0]), label: 'Ungrouped', text: title, sub: `${sent.alone ? plural(sent.discs[0].disc_count, 'disc') : plural(r.albums.length, 'album')} again`, key: `set:${set}`, action: ['Undo', () => restore(set)] });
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
          <button class="btn-primary-new" data-on-click="AlbumSets.open([${h.album ? `${h.album}, ` : ''}${album.id}])">${h.album ? 'Add it' : 'Group discs'}</button>
          <button class="btn-ghost-new" data-place="${esc(h.place)}" data-on-click="AlbumSets.refuse(this.dataset.place, this)">Not a set</button>
        </div>
      </div>`;
  }

  async function refuse(place, button) {
    const el = button.closest('.set-hint, article');
    try {
      await post('/api/sets/refuse', { place });
    } catch (e) {
      toast(e.message, 'error');
      return;
    }
    el.remove();
    renderSummary();
    actionToast({ kind: 'done', timeout: 30000, text: 'It is not suggested again', key: 'set-refused', action: ['Undo', async () => {
      await post('/api/sets/allow', { place }).catch(e => toast(e.message, 'error'));
      renderSummary();
      if (currentView === 'album' && _currentAlbum) openAlbumPage(_currentAlbum.id);
    }] });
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
          <button class="btn-primary-new" data-on-click="AlbumSets.openSuggestion(${i})">${s.album ? 'Add' : 'Group'}</button>
          <button class="btn-ghost-new" data-on-click="AlbumSets.refuseSuggestion(${i}, this)">Not a set</button>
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
    const list = $('set-discs'), tracks = $('set-tracks');
    for (const l of [list, tracks]) {
      l.addEventListener('pointerdown', dragStart);
      l.addEventListener('pointermove', dragMove);
      for (const end of ['pointerup', 'pointercancel']) l.addEventListener(end, dragEnd);
      l.addEventListener('keydown', e => {
        const step = { ArrowUp: -1, ArrowDown: 1 }[e.key];
        if (!step || !e.target.closest('.set-grip')) return;
        e.preventDefault();
        const key = e.target.closest('.set-disc').dataset.key;
        if (!move(key, place(key) + step)) return;
        const row = [...l.children].find(r => r.dataset.key === key);
        row?.querySelector('.set-grip').focus();
        row?.scrollIntoView({ block: 'nearest' });
      });
    }
    tracks.addEventListener('input', e => { e.target.typed = true; });
    tracks.addEventListener('focusin', e => { if (e.target.matches('.track-number')) e.target.select(); });
    tracks.addEventListener('focusout', e => { if (!drawing && e.target.matches('.track-number')) left(e.target); });
    tracks.addEventListener('keydown', e => {
      if (e.key !== 'Enter' || !e.target.matches('.track-number')) return;
      take(e.target);
      render();
      typing()?.closest('.set-track').scrollIntoView({ block: 'nearest' });  // it follows its track
    });
    const choose = one => {
      take(typing());
      draft.merged = one;
      render();
      $('set-one').querySelector('[aria-checked="true"]').focus();
    };
    $('set-one').addEventListener('click', e => {
      const b = e.target.closest('[data-one]');
      if (b && !draft.busy) choose(b.dataset.one === 'true');
    });
    $('set-one').addEventListener('keydown', e => {
      if (!/^Arrow/.test(e.key) || draft.busy) return;
      e.preventDefault();
      choose(!draft.merged);
    });
    list.addEventListener('input', e => {
      const d = draft.discs.find(x => KEY(x) === e.target.closest('.set-disc')?.dataset.key);
      if (d) d.name = e.target.value;
    });
    list.addEventListener('click', e => {
      if (e.target.closest('.set-remove')) remove(e.target.closest('.set-disc').dataset.key);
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

  /** On the page of an album that has several discs by itself. */
  const oneHtml = album => {
    const discs = new Set(album.tracks.map(t => t.disc_no || 0)).size;
    return discs < 2 || album.set || album.arriving ? '' : `<div data-home class="one-disc-line"><span>${plural(discs, 'disc')}</span><button type="button" data-on-click="AlbumSets.open([${album.id}], null, true)">Make one disc</button></div>`;
  };

  return { open, pickOrder, oneHtml, init, reload, search, save, ungroup, toggleCovers, hintHtml, refuse, renderSummary, openSuggestion, refuseSuggestion: (i, button) => refuse(suggestions[i].place, button) };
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
    Locked.set(document.getElementById('select-group'), ids.length < 2 ? 'Select two albums or more.' : '');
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

Acts.of('Selection', Selection, 'group stop tap');
Acts.of('AlbumSets', AlbumSets, 'open openSuggestion pickOrder refuse refuseSuggestion save search toggleCovers ungroup');
