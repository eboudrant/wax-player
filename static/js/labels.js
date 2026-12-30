// ─────────────────────────────────────────────────────────────────
//  LABELS: the record labels, a tab of the library (#library/labels[/<id>], browse.js). Those with two albums or more are cards, as genres are;
//  those with one follow as lines, each leading to its album. The list is the server's (/api/labels, server/labels.py); a label is known by its id.
// ─────────────────────────────────────────────────────────────────

const Labels = (() => {
  let list = null, asking = null, failed = false, sought = {}, told = '';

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

  async function load() {
    if (asking) return asking;
    asking = (async () => {
      try {
        const got = await apiGet('/api/labels');
        const changed = failed || JSON.stringify(got) !== JSON.stringify(list);
        list = got;
        failed = false;
        if (changed && browseMode === 'labels') renderLibrary();
      } catch (e) {
        failed = !list;  // what is there stays
        if (failed && browseMode === 'labels') renderLibrary();
      } finally {
        asking = null;
      }
    })();
    return asking;
  }

  function again() {
    failed = false;
    load();
    renderLibrary();
  }

  /** The library was read anew. */
  function stale() {
    if (list && browseMode === 'labels') load();
    else list = null;
  }

  const soughtText = () => (sought.running && sought.done < sought.total ? `Looking for labels: ${sought.done.toLocaleString()} of ${count(sought.total)}` : '');

  /** /api/status says how far the server's looking is: the line changes in its place, and the list is asked for when there is more. */
  function seen(s) {
    sought = s || {};
    const now = `${sought.running} ${sought.done}`;
    if (now === told) return;
    const first = !told;
    told = now;
    if (browseMode !== 'labels') {
      if (!first) list = null;
      return;
    }
    const line = document.getElementById('labels-sought');
    if (list && !groups().length) renderLibrary();  // the line stands alone, or the words that there is none yet
    else if (line) line.textContent = soughtText();
    if (!first) load();
  }

  const lineHtml = ({ name, albums: [a] }) => `
    <button class="label-line" data-on-click="showAlbum(${a.id})">
      ${a.art_hash ? `<img alt="" src="${esc(artUrl(a, 300))}" loading="lazy" class="w-12 h-12 rounded object-cover shrink-0">`
        : '<span class="w-12 h-12 rounded bg-surface-low flex items-center justify-center shrink-0"><i class="bi bi-vinyl text-outline-v"></i></span>'}
      <span class="min-w-0">
        <span class="block text-sm text-on-surface truncate">${esc(name)}</span>
        <span class="block text-xs text-on-surface-v truncate">${esc([a.title, a.artist].filter(Boolean).join(' · '))}</span>
      </span>
    </button>`;

  const cardHtml = g => _groupCardHtml(g, 'bi-vinyl', 'goBrowse(\'labels\', this.dataset.key)').replace('<button ', `<button data-key="${esc(g.key)}" `);

  /** All of them, into `box`. */
  function draw(box, q, sort) {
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
        <div class="label-lines">${single.map(lineHtml).join('')}</div>` : ''}
      ${!none && rest.length ? `<a class="label-rest" href="${esc(labelHash(NO_GENRE))}">Label not known · ${count(rest.length)}<i class="bi bi-chevron-right"></i></a>` : ''}`;
  }

  /** The head over one label's albums; false while they are not here yet. */
  function drawOne(box, id) {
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

  return { again, chips, draw, drawOne, filter, found, load, seen, stale, without };
})();

Acts.of('Labels', Labels, 'again');
