// ─────────────────────────────────────────────────────────────────
//  COMPARE: two albums side by side, whole, with what differs marked (#compare/<left>,<right>). From the library's selection, with exactly two albums
//  in it (albumsets.js Selection); the left one is the one chosen first. Only looking: nothing is changed or removed here.
//  Which track is which: by title first, wherever it stands, then by its place when the lengths are about the same. `pairs`, `facts` and `sum` know no
//  page: tests/compare.test.js. All from GET /api/albums/<id>, so any server will do.
// ─────────────────────────────────────────────────────────────────

const Compare = (() => {
  const NEAR = 3;  // seconds: a length differs from here on; two copies of one recording differ by some tenths

  // ── what is the same, and what is not ────────────────────

  const _place = t => `${t.disc_no || 1} ${t.track_no}`;  // no disc number is the first disc
  const _about = (a, b) => Math.abs((a.duration || 0) - (b.duration || 0)) < NEAR;

  /** The places in `list` that stand in their order, as many as can be: the others were moved. A track more at the beginning moves nothing. */
  function _inOrder(list) {
    const best = list.map(() => 1), from = list.map(() => -1);
    list.forEach((v, i) => { for (let j = 0; j < i; j++) if (list[j] < v && best[j] + 1 > best[i]) { best[i] = best[j] + 1; from[i] = j; } });
    const stay = new Set();
    for (let i = best.indexOf(Math.max(...best)); i >= 0; i = from[i]) stay.add(i);
    return stay;
  }

  /** [{ left, right, differs: ['title', 'length', 'quality', 'place'] }], in the order of the left album; a track that only one has has null beside it,
   *  behind the one it follows. */
  function pairs(left, right) {
    const free = new Set(right.map((t, i) => i)), of = left.map(() => -1);
    const take = same => left.forEach((l, i) => {
      if (of[i] >= 0) return;
      for (const r of free) if (same(l, right[r])) { of[i] = r; free.delete(r); return; }
    });
    const names = new Map([...left, ...right].map(t => [t, foldText(t.title).trim()]));  // once each: a box can have hundreds
    const title = (l, r) => names.get(l) === names.get(r);
    take((l, r) => title(l, r) && _place(l) === _place(r));
    take((l, r) => title(l, r) && _about(l, r));
    take(title);
    take((l, r) => !!l.track_no && _place(l) === _place(r) && _about(l, r));  // files without a number are all 0: that is no place
    const both = of.map((r, i) => [i, r]).filter(([, r]) => r >= 0), stay = _inOrder(both.map(([, r]) => r));
    const moved = new Set(both.filter((_, n) => !stay.has(n)).map(([i]) => i));
    const rows = left.map((l, i) => {
      const r = right[of[i]] || null;
      const differs = !r ? [] : [!title(l, r) && 'title', !_about(l, r) && 'length', _quality(l) !== _quality(r) && 'quality', moved.has(i) && 'place'].filter(Boolean);
      return { left: l, right: r, differs };
    });
    for (const n of [...free].sort((a, b) => a - b)) {
      const before = n ? rows.findIndex(row => row.right === right[n - 1]) : -1;
      rows.splice(before + 1, 0, { left: null, right: right[n], differs: [] });
    }
    return rows;
  }

  const _genres = a => [...albumGenres(a).values()].join(', ');
  const _day = at => Texts.date(new Date(at * 1000), 'day_month_year');

  /** What each album says of itself, as it is shown: { key, left, right, same }. What neither of them knows is left out. */
  function facts(a, b) {
    const all = {
      year: x => String(x.year || ''), quality: x => x.format || '', tracks: x => say('count.tracks', { n: x.track_count }), length: x => fmtLength(x.duration),
      genre: _genres, plays: x => say('compare.plays', { n: x.plays || 0 }),
      label: x => (x.labels || []).map(l => l.name).join(', '), tags: x => (x.tags || []).join(', '), folder: x => (x.paths || [x.path || x.folder]).filter(Boolean).join('\n'), added: x => (x.added_at ? _day(x.added_at) : ''),
    };
    return Object.entries(all).map(([key, of]) => ({ key, left: of(a), right: of(b) })).filter(f => f.left || f.right).map(f => ({ ...f, same: f.left === f.right }));
  }

  /** The sentence at the top. */
  function sum(rows) {
    const same = rows.filter(r => r.left && r.right), titles = same.filter(r => r.differs.includes('title')).length;
    const only = { left: rows.filter(r => !r.right), right: rows.filter(r => !r.left) }, n = same.length;
    if (!n) return say('compare.none');
    if (only.left.length && only.right.length) return `${say('compare.some', { n })} ${say('compare.only_each', { left: only.left.length, right: only.right.length })}`;
    const first = titles === 0 ? say('compare.same', { n }) : titles === 1 ? say('compare.same_one_title', { n }) : say('compare.same_titles', { n, titles });
    const side = only.left.length ? 'left' : 'right', more = only[side];
    if (!more.length) return first;
    return `${first} ${more.length === 1 ? say(`compare.more_one_${side}`, { title: (more[0].left || more[0].right).title }) : say(`compare.more_${side}`, { n: more.length })}`;
  }

  // ── the page ─────────────────────────────────────────────

  let ids = [], shown = '', seq = 0, fromApp = false, went = 0, known = '';
  const box = () => document.getElementById('compare-body');
  const hash = (a, b) => `#compare/${a},${b}`;

  function open(a, b) {
    fromApp = true;
    shown = '';
    location.hash = hash(a, b);  // routeFromHash
  }

  /** Back to the selection as it was. */
  function close() {
    if (fromApp) {
      fromApp = false;
      window.addEventListener('hashchange', () => setTimeout(() => document.getElementById('select-compare')?.focus({ preventScroll: true })), { once: true });
      history.back();
    } else {  // opened by its address: there is no selection to go back to
      window.addEventListener('hashchange', () => setTimeout(() => document.querySelector('#browse-tabs .active')?.focus({ preventScroll: true })), { once: true });
      location.hash = '#library';
    }
  }

  async function show(a, b) {
    const key = hash(a, b), mine = ++seq;
    ids = [a, b];
    if (location.hash !== key) history.replaceState(null, '', key);
    const from = currentView;
    navigateTo('compare');
    if (shown === key && box().querySelector('table')) {  // back from one of the two: where it was left
      if (from !== 'compare') window.scrollTo(0, _viewScroll.compare || 0);
      if (went) box().querySelector(`[data-side-title="${went}"]`)?.focus({ preventScroll: true });
      went = 0;
      return look();
    }
    shown = key;
    window.scrollTo(0, 0);
    box().innerHTML = `${_headHtml()}<p class="text-sm text-outline" role="status">${esc(say('compare.loading'))}</p>`;
    _title().focus({ preventScroll: true });
    let got;
    try {
      got = await Promise.all([a, b].map(id => apiGet(`/api/albums/${id}`)));
    } catch (e) {
      if (mine !== seq) return;
      shown = '';
      box().innerHTML = `${_headHtml()}<p class="text-sm text-danger mb-3" role="alert">${esc(say('compare.failed'))}</p>
        <button class="btn-ghost-new" data-on-click="Compare.again()">${esc(say('common.try_again'))}</button>`;
      return;
    }
    if (mine !== seq) return;
    const had = box().contains(document.activeElement);
    known = JSON.stringify(got);
    box().innerHTML = _html(...got);
    if (had) _title().focus({ preventScroll: true });
  }

  /** Both asked again without a word: one may have been corrected meanwhile, or another person is here. Drawn anew only when something differs. */
  async function look() {
    const mine = ++seq;
    let got;
    try { got = await Promise.all(ids.map(id => apiGet(`/api/albums/${id}`))); } catch (e) { return; }  // what is there stays
    const now = JSON.stringify(got);
    if (mine !== seq || now === known) return;
    known = now;
    const stops = () => [...box().querySelectorAll('a, button, [tabindex]')], at = stops().indexOf(document.activeElement), y = window.scrollY;
    box().innerHTML = _html(...got);
    if (currentView !== 'compare') return;
    window.scrollTo(0, y);
    if (at >= 0) (stops()[at] || _title()).focus({ preventScroll: true });
  }

  /** Another person: the hearts and the plays are theirs (profiles.js). */
  function otherPerson() {
    if (currentView !== 'compare') shown = '';
    else if (shown && box().querySelector('table')) look();
    else if (ids.length) again();
  }
  const again = () => show(...ids);
  const _title = () => box().querySelector('[data-page-name]');

  const _headHtml = () => `<div class="flex items-center justify-between gap-3 mb-4">
      <h2 class="font-headline font-bold text-3xl text-on-surface" tabindex="-1" data-page-name>${esc(say('compare.title'))}</h2>
      <button class="cmp-close" data-on-click="Compare.close()" title="${esc(say('common.close'))}" aria-label="${esc(say('common.close'))}"><i class="bi bi-x-lg"></i></button>
    </div>`;

  const SIDES = ['left', 'right'];
  const _chips = ['year', 'quality', 'tracks', 'length', 'genre', 'plays'];
  const _hidden = words => `<span class="sr-only">${esc(words)}</span>`;
  const _nameOf = key => say({ tracks: 'compare.track_name', plays: 'compare.play_name', year: 'album.year' }[key] || `compare.${key}`);
  const _unknown = v => v || say('compare.unknown');

  /** A round fact. One that differs says the other side's value too, for who does not see the two beside each other. */
  function _chipHtml(f, side) {
    const other = side === 'left' ? 'right' : 'left';
    return `<li class="cmp-chip ${f.same ? '' : 'cmp-other'}">${esc(_unknown(f[side]))}${f.same ? '' : _hidden(say(`compare.the_${other}`, { value: _unknown(f[other]) }))}</li>`;
  }

  function _albumHtml(a, side, all, otherCover) {
    const name = say(`compare.${side}_name`, { title: a.title });
    return `<section class="cmp-album" aria-label="${esc(name)}">
      <div class="cmp-top">
        <a class="cmp-link" href="#album/${a.id}" data-side-title="${a.id}" data-on-click="event.preventDefault(); Compare.album(${a.id})" aria-label="${esc(`${name}, ${a.artist}`)}">
          ${a.art_hash ? `<img alt="" src="${esc(artUrl(a, 800))}" class="cmp-cover" data-broken="hide">` : '<span class="cmp-cover cmp-no-cover"><i class="bi bi-vinyl"></i></span>'}
          <span class="cmp-names"><span class="cmp-title font-headline font-bold text-on-surface">${esc(a.title)}</span><span class="cmp-artist text-on-surface-v">${esc(a.artist)}</span></span>
        </a>${otherCover ? _hidden(say('compare.other_cover')) : ''}
        <div class="flex flex-wrap items-center gap-2">
          <button class="btn-primary-new" data-on-click="playAlbum(${a.id}, 0)" aria-label="${esc(say(`compare.play_${side}`, { title: a.title }))}"><i class="bi bi-play-fill text-lg"></i><span>${esc(say('queue.play'))}</span></button>
          ${heartButton('album', a.id, a.liked, 'text-xl', say(`compare.${side}_name`, { title: a.title }))}
        </div>
      </div>
      <ul class="cmp-chips">${all.filter(f => _chips.includes(f.key)).map(f => _chipHtml(f, side)).join('')}</ul>
    </section>`;
  }

  // the roles are written out: a row that is a grid is no row of a table any more for some browsers, and its cells then belong to nothing
  const _headings = (a, b) => `<thead role="rowgroup" class="sr-only"><tr role="row"><td role="cell"></td>${[a, b].map((x, i) => `<th role="columnheader" scope="col">${esc(say(`compare.${SIDES[i]}_name`, { title: x.title }))}</th>`).join('')}</tr></thead>`;

  const _factRow = f => `<tr role="row" class="${f.same ? '' : 'cmp-other'}"><th role="rowheader" scope="row" class="sr-only">${esc(say(`compare.${f.key}`))}${f.same ? '' : `, ${esc(say('compare.different'))}`}</th>
      ${SIDES.map(side => `<td role="cell"><span class="cmp-fact"><span class="cmp-name" aria-hidden="true">${esc(say(`compare.${f.key}`))}</span><span class="cmp-value">${esc(_unknown(f[side]))}</span></span></td>`).join('')}</tr>`;

  function _trackCell(t, row, side, discs) {
    if (!t) return `<td role="cell" class="cmp-not"><span class="cmp-track"><span></span><span>${esc(say('compare.not_here'))}</span></span></td>`;
    const words = !row.left || !row.right ? [say('compare.only_here')] : row.differs.map(d => say(`compare.other_${d}`));
    const quality = row.differs.includes('quality') ? ` · ${_quality(t)}` : '';
    return `<td role="cell" class="${words.length ? 'cmp-other' : ''}"><span class="cmp-track"><span class="cmp-no">${discs ? `${t.disc_no || 1}.` : ''}${t.track_no || ''}</span>
      <span class="cmp-song">${esc(t.title)}</span><span class="cmp-words">${esc(words.join(', '))}${esc(quality)}</span><span class="cmp-time">${esc(fmtDuration(t.duration))}</span></span></td>`;
  }

  function _html(a, b) {
    const rows = pairs(a.tracks, b.tracks), all = facts(a, b), other = all.filter(f => !f.same), otherCover = (a.art_hash || '') !== (b.art_hash || '');
    const discs = [...a.tracks, ...b.tracks].some(t => t.disc_no > 1), about = [a, b].some(x => x.info?.status === 'found');
    const names = [...other.map(f => _nameOf(f.key)), ...(otherCover ? [say('compare.cover')] : [])];
    const tracks = ['length', 'quality', 'place'].map(d => [d, rows.filter(r => r.differs.includes(d)).length]).filter(([, n]) => n).map(([d, n]) => say(`compare.tracks_${d}`, { n }));
    const more = [...tracks, ...(names.length ? [say('compare.also', { names: names.join(', ') })] : [])];  // for who does not see the marks
    return `${_headHtml()}
      <p class="cmp-sum text-on-surface">${esc(sum(rows))}${more.length ? _hidden(` ${more.join(' ')}`) : ''}</p>
      <div class="cmp-two">${_albumHtml(a, 'left', all, otherCover)}${_albumHtml(b, 'right', all, otherCover)}</div>
      <table role="table" class="cmp-table cmp-facts" aria-label="${esc(say('compare.facts_name'))}">${_headings(a, b)}<tbody role="rowgroup">${all.filter(f => !_chips.includes(f.key)).map(_factRow).join('')}</tbody></table>
      <table role="table" class="cmp-table cmp-tracks" aria-label="${esc(say('compare.track_name'))}">${_headings(a, b)}<tbody role="rowgroup">${rows.map((r, i) => `<tr role="row"><th role="rowheader" scope="row" class="sr-only">${esc(say('compare.row', { n: i + 1 }))}</th>${_trackCell(r.left, r, 'left', discs)}${_trackCell(r.right, r, 'right', discs)}</tr>`).join('')}</tbody></table>
      ${about ? `<div class="cmp-two cmp-about">${[a, b].map((x, i) => `<section aria-label="${esc(say(`compare.about_${SIDES[i]}`, { title: x.title }))}">${x.info?.status === 'found' ? _albumInfoHtml(x, true) : ''}</section>`).join('')}</div>` : ''}`;
  }

  /** One of the two is opened: Back comes here again, to its title. */
  function album(id) {
    went = id;
    showAlbum(id);
  }

  document.addEventListener('keydown', e => {
    if (currentView === 'compare' && e.key === 'Escape' && !AppModal.top() && !queueIsOpen() && !NowPlaying.isOpen()) close();
  });

  return { open, close, show, again, album, otherPerson, pairs, facts, sum };
})();

Acts.of('Compare', Compare, 'again album close');
