// ─────────────────────────────────────────────────────────────────
//  "YOUR BOOKMARKS" in the Podcasts tab: those of all episodes, the last made first. Three of them under the podcasts, and all of them with
//  "Show all" or the pill beside "Liked". One is opened, changed and removed in the dialog of bookmarks.js.
//  Only where the server has one answer for all of them: `bookmarks_all` in /api/hello. Else nothing of it is there.
//  Texts and titles are somebody's words: always through esc().
// ─────────────────────────────────────────────────────────────────

const YourBookmarks = (() => {
  const LAST = 3;            // how many stand under the podcasts
  const AGAIN_AFTER = 2000;  // ms: the tab drawn again sooner does not ask the server
  const COLORS = { yellow: 'Yellow', green: 'Green', blue: 'Blue', pink: 'Pink' };

  let all = null;       // { total, items, more }; null: not read, or this server has no such answer
  let showing = false;  // the tab shows all of them, in place of what else it has
  let readAt = 0;
  let asked = 0;        // an answer that is late, or about somebody else, is not shown
  let going = false;    // the next ones are on their way
  let failed = false;   // they could not be had
  let sight = null;     // looks at the end of the list

  const has = () => !!all?.total;
  const shows = () => showing && has();

  async function _get(start) {
    return apiGet(`/api/podcasts/bookmarks?start=${start}`);
  }

  /** Read anew, as many as are here already. */
  async function load() {
    const my = ++asked, had = all?.items.length || 0;
    readAt = Date.now();
    let now = null;
    if (await Hello.can('bookmarks_all')) {
      try {
        now = await _get(0);
        while (my === asked && now.more && now.items.length < had) now = _more(now, await _get(now.items.length));
      } catch (e) {
        Hello.forget();  // another server may answer here by now
        if (my === asked) going = false;
        return;
      }
    }
    if (my !== asked) return;
    going = failed = false;
    const same = JSON.stringify(now) === JSON.stringify(all);
    all = now;
    if (!has()) showing = false;
    if (!same) Podcasts.drawTab();
  }

  /** One that was made meanwhile moves the others: what is here already is left out. */
  function _more(before, next) {
    const here = new Set(before.items.map(m => m.id));
    return { ...next, more: next.more && next.items.length > 0, items: [...before.items, ...next.items.filter(m => !here.has(m.id))] };
  }

  async function rest() {
    if (going || !all?.more) return;
    const my = asked;
    going = true;
    failed = false;
    try {
      const next = await _get(all.items.length);
      if (my !== asked) return;
      all = _more(all, next);
    } catch (e) {
      if (my !== asked) return;
      failed = true;
    }
    going = false;
    Podcasts.drawTab();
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
    if (!end || failed) return;
    if (q) return void rest();
    sight = new IntersectionObserver(seen => { if (seen.some(x => x.isIntersecting)) rest(); }, { rootMargin: '600px' });
    sight.observe(end);
  }

  function toggle() {
    showing = !showing && has();
    if (showing) Podcasts.showBookmarks();
    readAt = 0;
    Podcasts.drawTab();
    if (showing) window.scrollTo(0, 0);
  }

  const leave = () => { showing = false; };

  /** One was made, changed or removed here (bookmarks.js). */
  function changed() {
    readAt = 0;
    if (Podcasts.onTab()) load();
  }

  /** Another person listens here now, or podcasts were switched. */
  function again() {
    asked++;
    all = null;
    showing = going = failed = false;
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

  return { load, rest, toggle, shows, sectionHtml, pillHtml, allHtml, drawn, leave, changed, again, click };
})();

Acts.of('YourBookmarks', YourBookmarks, 'rest toggle');
