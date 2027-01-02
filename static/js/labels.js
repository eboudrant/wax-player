// ─────────────────────────────────────────────────────────────────
//  LABELS: the record labels, a tab of the library (#library/labels[/<id>], browse.js). Those with two albums or more are cards, as genres are;
//  those with one follow as lines, each leading to its album. The list is the server's (/api/labels, server/labels.py); a label is known by its id.
//  One can be hidden, for everybody: it leaves the list, its albums stay, and on an album its name leads nowhere. Back in Settings > Hidden labels.
//  Only where the server can (`hidden_labels` in /api/hello, server-kotlin/shared/hidden_labels.md).
// ─────────────────────────────────────────────────────────────────

const Labels = (() => {
  let list = null, old = false;  // old: another one is to be asked for
  let asking = null, asked = 0, failed = false, sought = {}, told = '';
  let away = null, awayOld = false, can = false, turn;  // away: those that are hidden, null: not asked yet; awayOld: another answer is to be asked for; turn: the server's number for the labels

  const labelHash = id => browseHash('labels', id);
  const count = (n, one = 'album') => `${n.toLocaleString()} ${one}${n === 1 ? '' : 's'}`;

  /** The labels with the albums of the page itself: one that is not there (any more) does not count. */
  function groups() {
    const by = new Map(albums.map(a => [a.id, a]));
    return (list || []).map(l => ({ key: l.id, name: l.name, albums: l.albums.map(id => by.get(id)).filter(Boolean) })).filter(g => g.albums.length);
  }

  function without() {
    const known = new Set([...(list || []), ...(away || [])].flatMap(l => l.albums));
    return albums.filter(a => !known.has(a.id));
  }

  /** What the text finds, in the order chosen: {many: cards, single: lines, always by name}. */
  function found(q, sort) {
    const wanted = foldText(q), byName = (x, y) => _cmp(x.name, y.name);
    const all = groups().filter(g => !wanted || foldText(g.name).includes(wanted));
    return {
      many: all.filter(g => g.albums.length > 1).sort((x, y) => (sort === 'count' && y.albums.length - x.albums.length) || byName(x, y)),
      single: all.filter(g => g.albums.length === 1).sort(byName),
    };
  }

  /** The library's page drawn again; what had the focus has it again, where it still is. */
  function redraw() {
    const box = document.getElementById('browse-body'), on = box?.contains(document.activeElement) ? document.activeElement : null;
    const key = on?.closest('[data-key]')?.dataset.key, menu = on?.matches('.label-more'), seen = on?.matches(':focus-visible');
    renderLibrary();
    if (!on) return;
    const again = key === undefined ? box.querySelector('.album-back') : [...box.querySelectorAll(menu ? '.label-more' : '[data-key]:not(.label-more)')].find(el => el.dataset.key === key);
    (again?.querySelector('[data-act="row"]') || again)?.focus({ preventScroll: true, focusVisible: seen });
  }

  /** Reads the list. Asked for once more while an answer is on its way: that one may know less, and another follows it. */
  function load() {
    asked++;
    asking ||= read().finally(() => { asking = null; });
    return asking;
  }
  async function read() {
    let got, gone, n;
    try {
      do {
        n = asked;
        [got, gone] = await Promise.all([apiGet('/api/labels'), _hidden()]);
      } while (n !== asked);
    } catch (e) {
      failed = !list;  // what is there stays, and is asked for again when the tab is looked at the next time
      if (failed && browseMode === 'labels') redraw();
      return;
    }
    const changed = failed || JSON.stringify([got, gone]) !== JSON.stringify([list, away]);
    list = got;
    _away(gone);
    failed = old = false;
    if (changed && browseMode === 'labels') redraw();
  }

  // ── hidden ones ──────────────────────────────────────────

  async function _hidden() {
    can = !!await Hello.can('hidden_labels');
    return can ? apiGet('/api/labels/hidden') : [];
  }

  /** What is hidden now: the names on an album follow, and the page in Settings. */
  function _away(now) {
    away = now;
    awayOld = false;
    for (const el of document.querySelectorAll('[data-label]')) {
      const html = _chip({ id: el.dataset.label, name: el.textContent });
      if (el.outerHTML !== html) el.outerHTML = html;
    }
    renderHidden();
  }

  /** Asked when it is needed and not known: by an album that names a label, and by Settings. */
  let looking = null;
  function look() {
    if ((away && !awayOld) || asking) return;
    looking ||= _hidden().then(now => { if (!away || awayOld) _away(now); }).catch(() => { /* asked again by the next one */ }).finally(() => { looking = null; });
  }

  async function _put(id, hidden) {
    try {
      const now = await apiPost('/api/labels/hidden', { id, hidden });
      if (hidden) list = list?.filter(l => l.id !== id);
      _away(now);
    } catch (e) {
      toast(say('labels.not_saved'), 'error');
      return false;
    }
    load();
    return true;
  }

  /** The label leaves the list, and the next one has the focus. On its own page the list comes instead. */
  async function hide(id, name) {
    const keys = [...document.querySelectorAll('#browse-body .label-more')].map(el => el.dataset.key), at = keys.indexOf(id);
    if (!await _put(id, true)) return;
    if (browseMode === 'labels') {
      if (browseValue === id) {
        window.addEventListener('hashchange', () => setTimeout(() => document.querySelector('#browse-tabs .active')?.focus({ preventScroll: true })), { once: true });  // the list is drawn then
        location.replace(labelHash(''));
      }
      else if (!browseValue) {
        redraw();
        const next = keys[at + 1] ?? keys[at - 1], box = document.getElementById('browse-body');
        ([...box.querySelectorAll('.label-more')].find(el => el.dataset.key === next) || box.querySelector('.label-rest') || document.querySelector('#browse-tabs .active')).focus({ preventScroll: true });
      }
    }
    Toasts.show({ text: say('labels.is_hidden', { name }), kind: 'done', key: 'label', action: [say('common.undo'), () => _undo(id)] });
  }
  async function _undo(id) {
    const had = document.activeElement?.matches('.toast-do');  // its button goes, and the focus with it
    if (!await _put(id, false)) return;
    await load();
    if (had) [...document.querySelectorAll('#browse-body .label-more')].find(el => el.dataset.key === id)?.focus({ preventScroll: true });
  }

  async function showAgain(button, id) {
    const at = [...button.closest('#settings-hidden-labels').querySelectorAll('button')].indexOf(button), name = button.dataset.name;
    Toasts.close('label');  // its Undo is done by this
    if (!await _put(id, false)) return;
    const left = document.querySelectorAll('#settings-hidden-labels button');
    (left[at] || left[at - 1] || document.querySelector('[data-settings-page="labels"] .settings-title')).focus({ preventScroll: true });
    toast(say('labels.is_back', { name }), 'success');
  }

  let drawn = '';
  /** Settings > Hidden labels: there while there are some, and until it is left when the last one went. */
  function renderHidden() {
    const box = document.getElementById('settings-hidden-labels');
    if (!box || !away) return;
    SettingsNav.has('labels', away.length > 0 || location.hash === '#settings/labels');
    SettingsNav.summary('labels', say('labels.how_many', { n: away.length }));
    const by = new Map(albums.map(a => [a.id, a]));
    const html = away.length ? away.map(l => {
      const a = l.albums.map(id => by.get(id)).find(x => x?.art_hash);
      return `<div class="flex items-center gap-3 px-4 py-3">${_pictureHtml(a)}
        <span class="flex-1 min-w-0 text-sm text-on-surface break-words">${esc(l.name)}</span>
        <button class="btn-ghost-new shrink-0" data-key="${esc(l.id)}" data-name="${esc(l.name)}" data-on-click="Labels.showAgain(this, this.dataset.key)" aria-label="${esc(say('labels.show_again_name', { name: l.name }))}">${esc(say('labels.show_again'))}</button>
      </div>`;
    }).join('') : `<p class="px-4 py-3 text-sm text-outline">${esc(say('labels.none_hidden'))}</p>`;
    if (html !== drawn || !box.firstChild) box.innerHTML = drawn = html;  // the same again: a button keeps the focus
  }
  window.addEventListener?.('hashchange', () => { if (away && !away.length) renderHidden(); });

  /** For an admin: it is hidden for everybody, and Settings, where it comes back, are an admin's. */
  const menuHtml = (id, name) => (can && !OUTSIDE && Admins.ok() ? `<button class="label-more" data-key="${esc(id)}" data-name="${esc(name)}" data-on-click="event.stopPropagation(); Labels.menu(this)"
    title="${esc(say('common.more'))}" aria-label="${esc(say('labels.more_about', { name }))}" aria-haspopup="menu" aria-expanded="false"><i class="bi bi-three-dots-vertical"></i></button>` : '');
  const menu = el => PopMenu.toggle(el, `label:${el.dataset.key}`, () => [{ head: el.dataset.name }, { name: say('labels.hide'), icon: 'bi-eye-slash', run: () => hide(el.dataset.key, el.dataset.name) }]);

  function again() {
    failed = false;
    load();
    renderLibrary();
  }

  /** The library was read anew, or the server knows more labels: what is here is shown until the new list has come. */
  function stale() {
    old = true;
    if (asking || browseMode === 'labels') load();
  }

  const soughtText = () => (sought.running && sought.done < sought.total ? `Looking for labels: ${sought.done.toLocaleString()} of ${count(sought.total)}` : '');

  /** /api/status says how far the server's looking is: the line changes in its place, and the list is asked for when there is more. */
  function seen(s) {
    sought = s || {};
    const theirs = typeof playerState === 'undefined' ? undefined : playerState?.labels_turn;
    if (theirs !== undefined && theirs !== turn) {  // somebody hid one in another browser, perhaps
      if (turn !== undefined && away) { awayOld = true; if (list) stale(); if (looking) looking.then(() => { awayOld = true; look(); }); else look(); }  // what was hidden stays so until the answer is here
      turn = theirs;
    }
    if (browseMode !== 'labels') failed = false;  // the next look at the tab asks anew
    const now = `${sought.running} ${sought.done}`;
    if (now === told) return;
    const first = !told;
    told = now;
    if (!first) stale();
    if (browseMode !== 'labels') return;
    const line = document.getElementById('labels-sought');
    if (list && !groups().length) redraw();  // the line stands alone, or the words that there is none yet
    else if (line) line.textContent = soughtText();
  }

  const _pictureHtml = a => (a?.art_hash ? `<img alt="" src="${esc(artUrl(a, 300))}" loading="lazy" class="w-12 h-12 rounded object-cover shrink-0">`
    : '<span class="w-12 h-12 rounded bg-surface-low flex items-center justify-center shrink-0"><i class="bi bi-vinyl text-outline-v"></i></span>');
  const lineHtml = ({ key, name, albums: [a] }) => `
    <div class="label-line" data-key="${esc(key)}" data-on-click="showAlbum(${a.id})">
      ${_pictureHtml(a)}
      <span class="flex-1 min-w-0">
        <span ${rowKey([name, a.title, a.artist].filter(Boolean).join(', '))} class="block text-sm text-on-surface truncate">${esc(name)}</span>
        <span class="block text-xs text-on-surface-v truncate">${esc([a.title, a.artist].filter(Boolean).join(' · '))}</span>
      </span>${menuHtml(key, name)}
    </div>`;

  /** A label is opened: what was typed to find it does not look for its albums too. */
  function show(id) {
    if (document.getElementById('filter-input').value) clearFilter();
    goBrowse('labels', id);
  }

  const cardHtml = g => `<div class="label-card">${_groupCardHtml(g, 'bi-vinyl', 'Labels.show(this.dataset.key)').replace('<button ', () => `<button data-key="${esc(g.key)}" `)}${menuHtml(g.key, g.name)}</div>`;

  /** All of them, into `box`. */
  function draw(box, q, sort) {
    if (old && list && !asking) load();
    if (!list) {
      if (!failed) load();
      box.innerHTML = failed ? moreFailedHtml('Labels.again()')
        : '<div class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>';
      return;
    }
    const { many, single } = found(q, sort), rest = q ? [] : without();
    const none = !groups().length;
    box.innerHTML = `
      <p id="labels-sought" class="text-sm text-outline mb-6 empty:hidden">${soughtText()}</p>
      ${none ? (soughtText() ? '' : '<p class="text-sm text-outline">No label is known yet. They come with the album info, when it may be looked up online.</p>')
        : !many.length && !single.length ? '<p class="text-sm text-outline">Nothing matches.</p>' : ''}
      ${many.length ? `<div class="${_CARD_GRID} ${single.length ? 'mb-12' : ''}">${many.map(cardHtml).join('')}</div>` : ''}
      ${single.length ? `<h3 class="font-label text-xs text-outline uppercase tracking-widest mb-3">With one album · ${count(single.length, 'label')}</h3>
        <div class="label-lines" data-rows="grid">${single.map(lineHtml).join('')}</div>` : ''}
      ${!none && rest.length ? `<a class="label-rest" data-key="${NO_GENRE}" href="${esc(labelHash(NO_GENRE))}">Label not known · ${count(rest.length)}<i class="bi bi-chevron-right"></i></a>` : ''}`;
  }

  /** The head over one label's albums; false while they are not here yet. */
  function drawOne(box, id) {
    if (old && list && !asking) load();
    if (!list) {
      draw(box, '', '');
      return false;
    }
    const g = id === NO_GENRE ? { name: 'Label not known', albums: without() } : groups().find(x => x.key === id);
    box.innerHTML = _browseHeaderHtml([['Labels', labelHash('')]], g ? g.name : id, g ? count(g.albums.length) : 'no album', true, g && id !== NO_GENRE ? menuHtml(id, g.name) : '');
    return true;
  }

  function filter(id) {
    const ids = new Set(id === NO_GENRE ? without().map(a => a.id) : (list || []).find(l => l.id === id)?.albums);
    return a => ids.has(a.id);
  }

  const _chip = l => (away?.some(h => h.id === l.id) ? `<span class="${_GENRE_CHIP} text-on-surface-v" data-label="${esc(l.id)}">${esc(l.name)}</span>`
    : `<a class="wx-link ${_GENRE_CHIP} text-on-surface-v" data-label="${esc(l.id)}" href="${esc(labelHash(l.id))}" title="All albums on ${esc(l.name)}">${esc(l.name)}</a>`);

  /** The chips of an album's labels, three at most: each leads to the label's albums, but for one that is hidden. */
  function chips(labels) {
    if (labels?.length) look();
    return (labels || []).slice(0, 3).map(_chip).join('');
  }

  return { again, chips, draw, drawOne, filter, found, load, look, menu, seen, show, showAgain, stale, without };
})();

Acts.of('Labels', Labels, 'again menu show showAgain');
