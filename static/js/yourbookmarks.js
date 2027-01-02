// ─────────────────────────────────────────────────────────────────
//  "YOUR BOOKMARKS" in the Podcasts tab: those of all episodes, the last made first. Three of them under the podcasts, and all of them with
//  "Show all" or the pill beside "Liked". One is opened, changed and removed in the dialog of bookmarks.js.
//  Only where the server has one answer for all of them: `bookmarks_all` in /api/hello. Else nothing of it is there.
//  Texts and titles are somebody's words: always through esc().
// ─────────────────────────────────────────────────────────────────

const YourBookmarks = (() => {
  const LAST = 3;            // how many stand under the podcasts
  const AGAIN_AFTER = 2000;  // ms: the tab drawn again sooner does not ask the server
  const PATIENCE = 20000;    // ms: one question at a time, so none may hang for ever
  const COLORS = { yellow: 'Yellow', green: 'Green', blue: 'Blue', pink: 'Pink' };

  let all = null;       // { total, items, more }; null: not read, or this server has no such answer
  let showing = false;  // the tab shows all of them, in place of what else it has
  let readAt = 0;
  let person = 0;       // an answer about somebody else is not shown
  let working = false;  // one question at a time: a list that is read anew and its next page would else undo each other
  let wants = {};       // what comes next: { anew, deep: all pages that are here, and not only the first; next: one page more }
  let failed = false;   // the next page could not be had
  let sight = null;     // looks at the end of the list

  const has = () => !!all?.total;
  const shows = () => showing && has();
  const _get = start => apiGet(`/api/podcasts/bookmarks?start=${start}`, PATIENCE);

  /** One that was made meanwhile moves the others: what is here already is left out. */
  function _more(before, next) {
    const here = new Set(before.items.map(m => m.id));
    return { ...next, more: next.more && next.items.length > 0, items: [...before.items, ...next.items.filter(m => !here.has(m.id))] };
  }

  /** The list as it is now. Only its first page is read when that says that nothing was made or taken away; `deep`: every page that is here. */
  async function _anew(deep) {
    const can = await Hello.can('bookmarks_all');
    if (can === null) throw new Error('no answer');
    if (!can) return null;
    const had = all?.items || [];
    let now = await _get(0);
    if (!deep && now.total === all?.total && now.items.every((m, i) => m.id === had[i]?.id)) return { ...all, items: [...now.items, ...had.slice(now.items.length)] };
    for (let n = 0; now.more && now.items.length < had.length && now.items.length > n;) {
      n = now.items.length;
      now = _more(now, await _get(n));
    }
    return now;
  }

  async function _work() {
    if (working) return;
    working = true;
    while (wants.anew || (wants.next && all?.more)) {
      const my = person, { anew, deep } = wants, before = JSON.stringify([all, failed]);
      if (anew) wants.anew = wants.deep = false;
      else wants.next = false;
      try {
        const now = anew ? await _anew(deep) : _more(all, await _get(all.items.length));
        if (my !== person) continue;
        if (!anew && now.total !== all.total) wants.anew = wants.deep = true;  // one was made or taken away elsewhere: this page may have left one out
        all = now;
        failed = false;
      } catch (e) {
        if (my !== person) continue;
        if (e?.status === 404) Hello.forget();  // another server answers here by now
        if (!anew) failed = true;
        else if (deep) wants.deep = true;  // the next time it is read
      }
      readAt = Date.now();
      if (!has()) showing = false;
      if (JSON.stringify([all, failed]) !== before) Podcasts.drawTab();
    }
    wants.next = false;
    working = false;
  }

  function load(deep = false) {
    wants.anew = true;
    wants.deep ||= deep;
    return _work();
  }

  async function rest() {
    const again = !!document.activeElement?.closest?.('[data-on-click="YourBookmarks.rest()"]'), had = all?.items.length;
    wants.next = true;
    await _work();
    if (again && document.activeElement === document.body) document.querySelectorAll('.mark-line [data-act="row"]')[had]?.focus();  // that button is gone: to the first one that came
  }

  // ── what the tab shows ───────────────────────────────────

  function _lineHtml(m) {
    const e = m.item, name = shownTitle(e), at = fmtDuration(m.position);
    const words = e.gone ? 'No longer available' : m.comment ? name : e.podcast_title;
    const said = [m.comment, `bookmark at ${at}`, COLORS[m.color], name, e.podcast_title, e.gone && 'no longer available'].filter(Boolean).join(', ');
    return `
      <div class="mark-line${e.gone ? ' gone' : ''}" data-mark="${esc(m.id)}">
        <span class="pod-cover mark-cover" aria-hidden="true">${Podcasts.cover(e)}</span>
        <div class="min-w-0">
          <p ${rowKey(said)} class="mark-name truncate" data-slide>${esc(m.comment || name)}</p>
          <p class="mark-says"><i class="bi bi-bookmark-fill mark-small" data-color="${esc(m.color)}" aria-hidden="true"></i><span class="truncate">${at} · ${esc(words)}</span></p>
        </div>
        ${e.gone ? '' : `<button class="np-btn mark-play" title="Play from here" aria-label="Play ${esc(name)} from ${at}"><i class="bi bi-play-fill"></i></button>`}
      </div>`;
  }

  /** Under the podcasts: the last three. '' when there are none. */
  const sectionHtml = () => !has() ? '' : `
      <section class="mark-section" aria-label="Your bookmarks">
        <div class="flex items-center justify-between gap-3 mb-4"><h3 class="pod-heading !mb-0">Your bookmarks</h3>${all.total > LAST ? '<button class="btn-ghost-new" data-on-click="YourBookmarks.toggle()">Show all</button>' : ''}</div>
        <div class="mark-lines three" data-rows>${all.items.slice(0, LAST).map(_lineHtml).join('')}</div>
      </section>`;

  const pillHtml = () => !has() ? '' : `<button class="filter-chip ${showing ? 'active' : ''}" aria-pressed="${showing}" data-on-click="YourBookmarks.toggle()"><i class="bi ${showing ? 'bi-bookmark-fill' : 'bi-bookmark'}" aria-hidden="true"></i>Bookmarks</button>`;

  /** All of them. `q`: what is typed in the search, folded; it looks at those that are not here yet too. */
  function allHtml(q) {
    const list = all.items.filter(m => !q || foldText(`${m.comment} ${m.item.title} ${m.item.podcast_title}`).includes(q));
    const end = failed ? moreFailedHtml('YourBookmarks.rest()', 'The next bookmarks') : all.more ? '<div id="marks-rest" class="py-6" aria-hidden="true"></div>' : '';
    return `<h3 class="pod-heading">Your bookmarks <span class="pod-count">${all.total.toLocaleString()}</span></h3>
      <div class="mark-lines" data-rows>${list.map(_lineHtml).join('')}</div>${list.length || all.more ? '' : '<p class="text-sm text-outline">Nothing matches.</p>'}${end}`;
  }

  /** The tab was drawn. */
  function drawn(q) {
    sight?.disconnect();
    sight = null;
    if (Date.now() - readAt > AGAIN_AFTER) load();
    const end = document.getElementById('marks-rest');
    if (!end) return;
    if (q) return void rest();
    sight = new IntersectionObserver(seen => { if (seen.some(x => x.isIntersecting)) rest(); }, { rootMargin: '600px' });
    sight.observe(end);
  }

  function toggle() {
    showing = !showing && has();
    if (showing) Podcasts.showBookmarks();
    readAt = 0;
    Podcasts.drawTab();
    if (!showing) return;
    window.scrollTo(0, 0);
    if (document.activeElement === document.body) document.querySelector('.pod-which-tab [data-on-click="YourBookmarks.toggle()"]')?.focus({ preventScroll: true });  // "Show all" is gone
  }

  const leave = () => { showing = false; };

  /** One was made, changed or removed here (bookmarks.js). */
  function changed() {
    readAt = 0;
    wants.deep = true;
    if (Podcasts.onTab()) load(true);
  }

  /** Something else changed that may have taken some along: a podcast is no longer followed, or again. The first page says whether. */
  function stale() {
    readAt = 0;
    if (Podcasts.onTab()) load();
  }

  /** Another person listens here now, or podcasts were switched. */
  function again() {
    person++;
    all = null;
    wants = {};
    showing = failed = false;
    readAt = 0;
    Hello.forget();  // what it can depends on that switch
  }

  /** A click in the tab. True: it was for one of these. */
  function click(e) {
    const m = all?.items.find(x => x.id === e.target.closest('.mark-line')?.dataset.mark);
    if (!m) return false;
    if (e.target.closest('.mark-play')) Bookmarks.jump(m);
    else Bookmarks.edit(m, { podcast: m.item.podcast, title: m.item.title, gone: m.item.gone });
    return true;
  }

  return { load: () => load(), rest, toggle, shows, sectionHtml, pillHtml, allHtml, drawn, leave, changed, stale, again, click };
})();

Acts.of('YourBookmarks', YourBookmarks, 'rest toggle');
