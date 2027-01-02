// ─────────────────────────────────────────────────────────────────
//  EDIT ALBUM: correct an album's title, artist, year and genres (server/albumedits.py), the form #details-modal.
//  What the owner writes sits over the files' tags, which are never changed. Each field offers what the files and
//  MusicBrainz say, and goes back to the files with one tap.
// ─────────────────────────────────────────────────────────────────

const AlbumEdit = (() => {
  const $ = id => document.getElementById(id);
  // each with the keys of its label and of what stands in the empty field
  const FIELDS = [['title', 'album.title', 'album.title'], ['artist', 'album.artist', 'album.artist'], ['year', 'album.year', 'edit.no_year'], ['genre', 'album.genres', 'edit.no_genre']];
  let album = null;    // the album the form is about
  let fields = null;   // {title: {value, files, online, edited}, ...} (GET /api/albums/<id>/details)
  let seq = 0;

  const text = (name, v) => (name === 'year' && !v ? '' : String(v ?? ''));  // year 0: none
  const typed = name => $(`edit-${name}`).value.trim().replace(/\s+/g, ' ');

  // ── one field: its name, its value, where else a value comes from ──

  /** The choices under a field: [label, value], the files first. None when there is nothing to choose between. */
  function sources(name, f, now) {
    const files = text(name, f.files), online = text(name, f.online);
    const out = [[say('edit.files'), files]];
    if (online && online !== files) out.push(['MusicBrainz', online]);
    if (name === 'artist') {
      const other = otherSpelling(now);
      if (other && !out.some(([, v]) => v === other.name)) out.push([say('edit.in_library', { n: other.count }), other.name]);
    }
    return out.length > 1 || now !== files ? out : [];
  }

  function sourcesHtml(name, f, now) {
    return sources(name, f, now).map(([label, v]) => `
      <button type="button" class="edit-source" data-field="${name}" data-value="${esc(v)}" aria-pressed="${v === now}">
        <span class="edit-source-from">${esc(label)}</span><span class="edit-source-value">${esc(v || say('edit.nothing'))}</span></button>`).join('');
  }

  function fieldHtml([name, label, placeholder], f) {
    const now = text(name, f.value);
    const attrs = name === 'year' ? 'inputmode="numeric" maxlength="4"' : `maxlength="300"${name === 'artist' ? ' list="artist-suggestions"' : ''}`;
    return `
      <div class="edit-field" data-field="${name}">
        <div class="edit-field-top">
          <label for="edit-${name}">${esc(say(label))}</label>
          <button type="button" class="edit-undo ${now === text(name, f.files) ? 'hidden' : ''}" data-field="${name}" title="${esc(say('edit.undo_about'))}" aria-label="${esc(say('edit.undo_field', { field: say(label) }))}">${esc(say('edit.undo'))}</button>
        </div>
        <input id="edit-${name}" class="set-field" type="text" autocomplete="off" spellcheck="false" ${attrs} placeholder="${esc(say(placeholder))}" value="${esc(now)}">
        <div class="edit-sources">${sourcesHtml(name, f, now)}</div>
      </div>`;
  }

  // ── the artists of the library: suggested while typing, and another spelling of the same name ──

  const _loose = name => String(name || '').normalize('NFD').replace(/\p{M}/gu, '').toLowerCase().replace(/&/g, ' and ').replace(/^\s*the\s+/, '').replace(/[^\p{L}\p{N}]+/gu, '');

  function _artists() {
    const count = new Map();
    for (const a of albums) if (a.id !== album?.id && a.artist) count.set(a.artist, (count.get(a.artist) || 0) + 1);
    return count;
  }

  /** "Kites" when the library has albums by "The Kites": the spelling most of them have, {name, count}. */
  function otherSpelling(name) {
    const key = _loose(name);
    if (!key) return null;
    const same = [..._artists()].filter(([n]) => n !== name && _loose(n) === key).sort((x, y) => y[1] - x[1]);
    return same.length ? { name: same[0][0], count: same[0][1] } : null;
  }

  // ── the form ──

  async function open() {
    if (!_currentAlbum) return;
    const mine = ++seq;
    const a = _currentAlbum;
    let d;
    try {
      d = await apiGet(`/api/albums/${a.id}/details`);
    } catch (e) {
      toast(failureText(e, say('album.gone')), 'error');
      return;
    }
    if (mine !== seq || _currentAlbum?.id !== a.id) return;
    album = a;
    fields = d.fields;
    $('edit-error').textContent = '';
    $('edit-save').disabled = false;
    $('artist-suggestions').innerHTML = [..._artists().keys()].sort(_cmp).map(n => `<option value="${esc(n)}">`).join('');
    $('edit-fields').innerHTML = FIELDS.map(f => fieldHtml(f, fields[f[0]])).join('');
    showCover(a);
    AlbumTitles.forAlbum(a);
    checkName();
    AppModal.show('details-modal');
    $('edit-body').scrollTop = 0;
    if (!d.names_missing) return;
    try {  // found on MusicBrainz before its title and artist were kept: asked for now, offered when they come
      const more = await apiGet(`/api/albums/${a.id}/details?names=1`);
      if (mine !== seq) return;
      for (const [name] of FIELDS) {
        fields[name].online = more.fields[name].online;
        refresh(name);
      }
    } catch (e) { /* offered next time */ }
  }

  function showCover(a) {
    const src = artUrl(a, 300);
    $('edit-cover').innerHTML = src ? `<img src="${esc(src)}" alt="" class="w-full h-full object-cover">` : '<i class="bi bi-vinyl text-3xl text-outline-v"></i>';
    $('edit-cover-change').textContent = say(src ? 'edit.cover_change' : 'edit.cover_find');
  }

  /** A field changed: its mark and its choices. The input itself is left alone, with its cursor. */
  function refresh(name) {
    const box = $('edit-fields').querySelector(`.edit-field[data-field="${name}"]`);
    if (!box) return;
    const now = typed(name);
    box.querySelector('.edit-undo').classList.toggle('hidden', now === text(name, fields[name].files));
    box.querySelector('.edit-sources').innerHTML = sourcesHtml(name, fields[name], now);
  }

  function set(name, value) {
    $(`edit-${name}`).value = value;
    refresh(name);
    checkName();
  }

  /** Another album by that name: they stay two, the owner may want them as one. */
  function checkName() {
    const title = typed('title').toLowerCase(), artist = artistKey(typed('artist'));
    const twin = title && albums.find(a => a.id !== album.id && a.title.toLowerCase() === title && artistKey(a.artist) === artist);
    const box = $('edit-twin');
    box.classList.toggle('hidden', !twin);
    if (!twin) return;
    const canGroup = !twin.set && !twin.arriving && !album.arriving;
    box.innerHTML = `<p>${sayHtml('edit.twin', { folder: twin.folder }, { folder: v => `<span class="font-mono text-xs break-all">${v}</span>` })}</p>
      ${canGroup ? `<button type="button" class="edit-link" data-on-click="AlbumEdit.group(${twin.id})">${esc(say('edit.group'))}</button>` : ''}`;
  }

  /** What to send: the fields that say something else than before, null for the files' own value. */
  function changes() {
    const out = {};
    for (const [name] of FIELDS) {
      const now = typed(name);
      if (now !== text(name, fields[name].value)) out[name] = now === text(name, fields[name].files) ? null : now;
    }
    return out;
  }

  async function save() {
    const body = changes();
    if (!Object.keys(body).length) {
      AppModal.hide('details-modal');
      return;
    }
    const btn = $('edit-save');
    btn.disabled = true;
    $('edit-error').textContent = '';
    const { id } = album;
    const looked = album.info?.fetched_at || 0;
    const mine = seq;  // the form may be closed while this is saved, and be open for another album
    let saved;
    try {
      const r = await fetch(`/api/albums/${id}/details`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) });
      saved = await r.json().catch(() => ({}));
      if (!r.ok) throw new Error(saved.error || say('common.error_status', { status: String(r.status) }));
    } catch (e) {
      const why = e instanceof TypeError ? failureText(e) : e.message;
      if (mine !== seq || !AppModal.getInstance('details-modal')) return toast(say('edit.not_saved', { why }), 'error');
      $('edit-error').textContent = why;
      btn.disabled = false;
      return;
    }
    if (mine === seq) await AppModal.close('details-modal');
    show(saved);
    toast(say('edit.saved'), 'success');
    await AlbumSets.reload();
    if (saved.looking_up) followLookup(id, looked);
  }

  /** The album page, with the album as the server has it now. */
  function show(a) {
    if (currentView !== 'album' || _currentAlbum?.id !== a.id) return;
    const y = window.scrollY;
    _currentAlbum = a;
    _renderAlbumBody(a);
    window.scrollTo(0, y);
  }

  /** The album is looked up under its new name in the background: the page shows what was found, when it comes. */
  async function followLookup(id, before) {
    for (const wait of [3, 4, 6, 10, 20, 30]) {
      await new Promise(r => setTimeout(r, wait * 1000));
      if (currentView !== 'album' || _currentAlbum?.id !== id || AppModal.top()) return;
      const a = await apiGet(`/api/albums/${id}`).catch(() => null);
      if (a?.info && a.info.fetched_at !== before) {
        _playingAlbums.delete(id);
        if (!AppModal.top()) show(a);
        return;
      }
    }
  }

  async function group(other) {
    const { id } = album;
    await AppModal.close('details-modal');
    AlbumSets.open([id, other]);
  }

  function init() {
    const box = $('edit-fields');
    box.addEventListener('input', e => {
      refresh(e.target.id.slice('edit-'.length));
      checkName();
    });
    box.addEventListener('click', e => {
      const b = e.target.closest('.edit-source, .edit-undo');
      if (!b) return;
      const name = b.dataset.field;
      set(name, b.classList.contains('edit-undo') ? text(name, fields[name].files) : b.dataset.value);
      $(`edit-${name}`).focus({ preventScroll: true });  // the button tapped may be gone: the keyboard stays in the form
    });
  }

  /** The cover picker, opened from the form, changed the cover. */
  function coverChanged(a) {
    if (album?.id === a.id) {
      album = a;
      showCover(a);
    }
  }

  return { open, save, init, group, coverChanged, show, fieldHtml, FIELDS, loose: _loose };
})();

Acts.of('AlbumEdit', AlbumEdit, 'group open save');
