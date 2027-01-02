// ─────────────────────────────────────────────────────────────────
//  TRACK TITLES ONLINE (server/tracktitles.py), from the form "Edit album": which edition is yours, its titles beside the files' own, and the ones
//  that are ticked are used. The music files stay as they are. The window #titles-modal is always one of: looking, a word that it did not work,
//  other words to search, the editions, the titles of one.
// ─────────────────────────────────────────────────────────────────

const AlbumTitles = (() => {
  const $ = id => document.getElementById(id);
  let album = null;     // { id, title, artist }: what it is about
  let editions = [];    // as the server found them, the best first
  let chosen = null;    // the one whose titles are shown
  let ticked = new Set();  // ids of our tracks
  let words = null;     // { title, artist } that were typed
  let seq = 0;

  const count = (n, one) => `${n.toLocaleString()} ${one}${n === 1 ? '' : 's'}`;

  // ── its line in the form ──

  /** Under the fields. `a`: the album as its page has it. */
  function lineHtml(a) {
    const n = a.titles_edited || 0;
    return `
      <button type="button" class="titles-find" data-on-click="AlbumTitles.open()">
        <i class="bi bi-search" aria-hidden="true"></i>
        <span class="titles-find-text">Find the track titles online${n ? `<small>${n === 1 ? '1 title is' : `${n.toLocaleString()} titles are`} from online</small>` : ''}</span>
        <i class="bi bi-chevron-right" aria-hidden="true"></i>
      </button>
      ${n ? '<button type="button" class="edit-link titles-back" data-on-click="AlbumTitles.toFiles()">Back to the files’ titles</button>' : ''}`;
  }

  function drawLine() { $('edit-titles').innerHTML = lineHtml(album); }

  /** The form opened, for this album. */
  function forAlbum(a) {
    album = a;
    drawLine();
  }

  // ── the window ──

  /** `foot`: its buttons; `back`: to the editions. The one window for all steps: the focus stays in it. */
  function draw(title, body, foot = '', back = false) {
    $('titles-title').textContent = title;
    $('titles-step-back').classList.toggle('hidden', !back);
    $('titles-body').innerHTML = body;
    $('titles-foot').innerHTML = foot;
    $('titles-foot').classList.toggle('hidden', !foot);
    $('titles-body').scrollTop = 0;
    $('titles-modal').focus({ preventScroll: true });
  }

  const word = (strong, small) => `<div class="titles-word"><p role="status">${esc(strong)}</p>${small ? `<small>${esc(small)}</small>` : ''}</div>`;

  function open() {
    words = null;
    AppModal.show('titles-modal');
    look();
  }

  async function look() {
    const mine = ++seq;
    const { id } = album;
    draw('Which one is yours?', `<div class="titles-word"><span class="titles-dots" aria-hidden="true"><i></i><i></i><i></i></span><p role="status">Looking online</p></div>`);
    let found, why = '';
    try {
      const r = await fetch(`/api/albums/${id}/titles/find`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(words || {}) });
      found = await r.json().catch(() => ({}));
      if (!r.ok) why = found.why || found.error || `error ${r.status}`;
    } catch (e) {
      why = failureText(e);
    }
    if (mine !== seq || !AppModal.getInstance('titles-modal')) return;  // closed, or other words meanwhile
    if (why) {
      const [strong, small] = { busy: [found?.error || 'MusicBrainz is busy', 'It often answers a moment later.'], offline: ['No internet', ''], off: ['This server does not look anything up online', ''] }[why] || [why, ''];
      draw('Which one is yours?', word(strong, small), why === 'off' ? '' : '<button type="button" class="btn-primary-new titles-do" data-on-click="AlbumTitles.look()">Try again</button>');
      return;
    }
    editions = found.editions || [];
    if (editions.length) list();
    else other(true);
  }

  function other(nothing = false) {
    const now = words || { title: album.title, artist: album.artist };
    const field = (name, id, label) => `
      <div class="titles-field"><label for="titles-${id}">${label}</label>
        <input id="titles-${id}" class="set-field" type="text" maxlength="300" autocomplete="off" spellcheck="false" value="${esc(now[name])}"></div>`;
    draw(nothing ? 'Nothing found' : 'Search other words', `${field('title', 'name', 'Title')}${field('artist', 'artist', 'Artist')}`,
      '<button type="submit" class="btn-primary-new titles-do">Search</button>', !nothing);
  }

  /** The form is sent: a search with other words, or the titles are used. */
  function submit() {
    if ($('titles-artist')) {
      const typed = { title: $('titles-name').value.trim(), artist: $('titles-artist').value.trim() };
      if (!typed.title) return $('titles-name').focus();
      words = typed;
      look();
    } else if (chosen) use();
  }

  // ── the editions ──

  const years = e => (e.from && e.to !== e.from ? `${e.from} to ${e.to}` : e.from ? String(e.from) : '');

  function editionHtml(e, i) {
    const name = [years(e), e.country].filter(Boolean).join(' · ') || 'Date unknown';
    const what = [e.editions > 1 ? count(e.editions, 'edition') : e.format, count(e.track_count, 'track')].filter(Boolean).join(', ');
    return `
      <button type="button" class="titles-edition" data-on-click="AlbumTitles.pick(${i})">
        <span class="titles-edition-text"><strong>${esc(name)}</strong><span>${esc(what)}</span><span class="titles-first">${esc(e.first.join(', '))}</span></span>
        ${e.fits === null ? '' : `<span class="titles-fit">${e.fits} of ${e.titles.length} fit</span>`}
      </button>`;
  }

  function list() {
    chosen = null;
    draw('Which one is yours?', `<div class="titles-editions">${editions.map(editionHtml).join('')}</div>
      <button type="button" class="titles-find" data-on-click="AlbumTitles.other()"><i class="bi bi-search" aria-hidden="true"></i><span class="titles-find-text">Search other words</span></button>`);
  }

  // ── the titles of one ──

  const changes = t => t.new && !t.same;

  function pick(i) {
    chosen = editions[i];
    ticked = new Set(chosen.titles.filter(t => changes(t) && t.fits !== false).map(t => t.track));
    const discs = new Set(chosen.titles.map(t => t.disc)).size > 1;
    draw('New titles', `
      <div class="titles-table">
        <div class="titles-row titles-head" aria-hidden="true"><span></span><span>${album.titles_edited ? 'Now' : 'In your files'}</span><span></span><span>Online</span><span></span><span></span></div>
        ${chosen.titles.map(t => rowHtml(t, discs)).join('')}
      </div>`, `
      <p id="titles-error" class="text-sm text-danger empty:hidden" role="alert"></p>
      <div class="titles-end"><p>Your music files stay as they are.</p><button id="titles-use" type="submit" class="btn-primary-new titles-do">Use these titles</button></div>`, true);
    counted();
  }

  function rowHtml(t, discs) {
    const no = discs ? `${t.disc}.${t.no}` : t.no || '';
    const note = t.new && t.fits === false ? 'Length does not fit' : t.same ? '' : t.old;
    const inside = `
      <span class="titles-no">${no}</span>
      <span class="titles-old">${esc(t.old)}</span><span class="titles-time">${fmtDuration(t.duration)}</span>
      <span class="titles-new">${esc(t.new || 'No title found')}</span><span class="titles-time${t.fits === false ? ' titles-unlike' : ''}">${t.length ? fmtDuration(t.length) : ''}</span>
      <span class="titles-note">${esc(note)}</span>`;
    if (!changes(t)) return `<div class="titles-row titles-none">${inside}<span></span></div>`;
    return `<label class="titles-row">${inside}<input type="checkbox" class="titles-tick" data-on-change="AlbumTitles.tick(${t.track}, this.checked)" ${ticked.has(t.track) ? 'checked' : ''}
      aria-label="${esc(`${no}: ${t.new}${t.fits === false ? ', length does not fit' : ''}`)}"></label>`;
  }

  function tick(track, on) {
    ticked[on ? 'add' : 'delete'](track);
    counted();
  }

  function counted() { Locked.set($('titles-use'), ticked.size ? '' : 'Select a title first.'); }

  // ── using them, and back ──

  async function send(a, body) {
    const r = await fetch(`/api/albums/${a.id}/titles`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) });
    const answer = await r.json().catch(() => ({}));
    if (!r.ok) throw Object.assign(new Error(answer.error || `error ${r.status}`), { why: answer.why });
    return answer;
  }

  /** The form and the page behind it show the album as it is now. What was typed in the form stays. */
  function changed(now) {
    if (album?.id === now.id) {
      album = now;
      drawLine();
    }
    AlbumEdit.show(now);
    AlbumSets.reload();  // the drawer, the player
    refreshTrackList();
  }

  function said(a, text) {
    Toasts.show({ text, kind: 'done', key: 'titles', action: ['Undo', async () => {
      try {
        changed(await send(a, { undo: true }));
      } catch (e) {
        toast(`The titles were not changed: ${failureText(e, e.message)}`, 'error');
      }
    }] });
  }

  async function use() {
    const a = album, mine = seq;
    const btn = $('titles-use');
    btn.disabled = true;
    $('titles-error').textContent = '';
    try {
      const now = await send(a, { edition: chosen.id, tracks: [...ticked] });
      if (mine === seq) await AppModal.close('titles-modal');
      changed(now);
      said(a, 'Track titles changed');
    } catch (e) {
      if (mine !== seq || !AppModal.getInstance('titles-modal')) return toast(`The titles were not changed: ${e.message}`, 'error');
      if (e.why === 'old') return look();  // the server kept its answer for half an hour: asked anew
      $('titles-error').textContent = e instanceof TypeError ? failureText(e) : e.message;
      btn.disabled = false;
    }
  }

  async function toFiles() {
    const a = album;
    try {
      changed(await send(a, { files: true }));
      said(a, 'The files’ titles are back');
    } catch (e) {
      toast(`The titles were not changed: ${e instanceof TypeError ? failureText(e) : e.message}`, 'error');
    }
  }

  return { forAlbum, open, look, other, submit, list, pick, tick, toFiles };
})();

Acts.of('AlbumTitles', AlbumTitles, 'list look open other pick submit tick toFiles');
