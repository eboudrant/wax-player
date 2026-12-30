// ─────────────────────────────────────────────────────────────────
//  LABELS: the record labels, a tab of the library (#library/labels[/<id>], browse.js). Those with two albums or more are cards, as genres are;
//  those with one follow as lines, each leading to its album. The list is the server's (/api/labels, server/labels.py); a label is known by its id.
// ─────────────────────────────────────────────────────────────────

const Labels = (() => {
  let list = null, old = false;  // old: another one is to be asked for
  let asking = null, asked = 0, failed = false, sought = {}, told = '';

  const labelHash = id => browseHash('labels', id);
  const count = (n, one = 'album') => `${n.toLocaleString()} ${one}${n === 1 ? '' : 's'}`;

  /** The labels with the albums of the page itself: one that is not there (any more) does not count. */
  function groups() {
    const by = new Map(albums.map(a => [a.id, a]));
    return (list || []).map(l => ({ key: l.id, name: l.name, albums: l.albums.map(id => by.get(id)).filter(Boolean) })).filter(g => g.albums.length);
  }

  function without() {
    const known = new Set((list || []).flatMap(l => l.albums));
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
    const key = on?.closest('[data-key]')?.dataset.key, seen = on?.matches(':focus-visible');
    renderLibrary();
    if (!on) return;
    const again = key === undefined ? box.querySelector('.album-back') : [...box.querySelectorAll('[data-key]')].find(el => el.dataset.key === key);
    (again?.querySelector('[data-act="row"]') || again)?.focus({ preventScroll: true, focusVisible: seen });
  }

  /** Reads the list. Asked for once more while an answer is on its way: that one may know less, and another follows it. */
  function load() {
    asked++;
    asking ||= read().finally(() => { asking = null; });
    return asking;
  }
  async function read() {
    let got, n;
    try {
      do {
        n = asked;
        got = await apiGet('/api/labels');
      } while (n !== asked);
    } catch (e) {
      failed = !list;  // what is there stays, and is asked for again when the tab is looked at the next time
      if (failed && browseMode === 'labels') redraw();
      return;
    }
    const changed = failed || JSON.stringify(got) !== JSON.stringify(list);
    list = got;
    failed = old = false;
    if (changed && browseMode === 'labels') redraw();
  }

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

  const lineHtml = ({ key, name, albums: [a] }) => `
    <div class="label-line" data-key="${esc(key)}" data-on-click="showAlbum(${a.id})">
      ${a.art_hash ? `<img alt="" src="${esc(artUrl(a, 300))}" loading="lazy" class="w-12 h-12 rounded object-cover shrink-0">`
        : '<span class="w-12 h-12 rounded bg-surface-low flex items-center justify-center shrink-0"><i class="bi bi-vinyl text-outline-v"></i></span>'}
      <span class="min-w-0">
        <span ${rowKey([name, a.title, a.artist].filter(Boolean).join(', '))} class="block text-sm text-on-surface truncate">${esc(name)}</span>
        <span class="block text-xs text-on-surface-v truncate">${esc([a.title, a.artist].filter(Boolean).join(' · '))}</span>
      </span>
    </div>`;

  /** A label is opened: what was typed to find it does not look for its albums too. */
  function show(id) {
    if (document.getElementById('filter-input').value) clearFilter();
    goBrowse('labels', id);
  }

  const cardHtml = g => _groupCardHtml(g, 'bi-vinyl', 'Labels.show(this.dataset.key)').replace('<button ', () => `<button data-key="${esc(g.key)}" `);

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
    box.innerHTML = _browseHeaderHtml([['Labels', labelHash('')]], g ? g.name : id, g ? count(g.albums.length) : 'no album', true);
    return true;
  }

  function filter(id) {
    const ids = new Set(id === NO_GENRE ? without().map(a => a.id) : (list || []).find(l => l.id === id)?.albums);
    return a => ids.has(a.id);
  }

  /** The chips of an album's labels, three at most: each leads to the label's albums. */
  const chips = labels => (labels || []).slice(0, 3).map(l =>
    `<a class="wx-link ${_GENRE_CHIP} text-on-surface-v" href="${esc(labelHash(l.id))}" title="All albums on ${esc(l.name)}">${esc(l.name)}</a>`).join('');

  return { again, chips, draw, drawOne, filter, found, load, seen, show, stale, without };
})();

Acts.of('Labels', Labels, 'again show');
