// ─────────────────────────────────────────────────────────────────
//  ORDER: the library's tabs and the tags above the albums in an order of one's own, each profile's (/api/order, server-kotlin/shared/order.md). Only
//  where the server can (`order` in /api/hello), and changed at home only. Held and dragged (holddrag.js), or by the small menu of each.
//  "Liked" stands before the tags and stays there. The web app opens with the first tab.
// ─────────────────────────────────────────────────────────────────

const Order = (() => {
  const MOST = 200;  // tags that the server keeps
  let now = null;    // { tabs, tags, changed }, null: the usual order
  let can = false, asked = 0, usual = null;

  const box = what => document.getElementById(what === 'tabs' ? 'browse-tabs' : 'library-chips');
  const ITEM = { tabs: '[data-mode]', tags: '[data-tag]' };
  const keyOf = el => el.dataset.mode || el.dataset.tag;
  const nameOf = el => el.dataset.tag || el.textContent.trim();
  const may = () => can && !OUTSIDE;

  /** `own` with the others of `usual` at its end, and without what there is no more (server/orders.kt). */
  const tagsLike = (own, all) => [...new Set([...own.filter(t => all.includes(t)), ...all])];

  /** `own`, and each of `all` that it lacks after the one before it there; the first of all at the beginning. */
  function tabsLike(own, all) {
    const out = [...new Set(own.filter(t => all.includes(t)))];
    all.forEach((t, i) => { if (!out.includes(t)) out.splice(i ? out.indexOf(all[i - 1]) + 1 : 0, 0, t); });
    return out;
  }

  /** All of them with `key` at the place `to` among those that are seen: one that is hidden now keeps its place behind its neighbour. */
  function moved(all, seen, key, to) {
    const others = seen.filter(k => k !== key), rest = all.filter(k => k !== key);
    rest.splice(to ? rest.indexOf(others[to - 1]) + 1 : rest.indexOf(others[0]), 0, key);
    return rest;
  }

  /** The elements in this order, each moved only when it has to: what has the focus keeps it, and nothing is drawn anew. */
  function place(what) {
    const els = [...box(what).querySelectorAll(ITEM[what])], on = document.activeElement;
    const keys = els.map(keyOf);
    if (what === 'tabs') usual ||= keys;
    const wanted = what === 'tabs' ? tabsLike(now?.tabs || [], usual) : tagsLike(now?.tags || [], allTags.map(t => t.tag).filter(t => keys.includes(t)));
    if (wanted.join('\n') === keys.join('\n')) return;
    box(what).append(...wanted.map(k => els[keys.indexOf(k)]));
    if (els.includes(on)) on.focus({ preventScroll: true });
  }

  /** The tags as this profile has them (library.js). */
  const tags = all => (now ? tagsLike(now.tags, all.map(t => t.tag)).map(tag => all.find(t => t.tag === tag)) : all);

  function _describe() {
    for (const what of ['tabs', 'tags']) {
      for (const el of box(what).querySelectorAll(ITEM[what])) el.toggleAttribute('aria-describedby', false);
      if (may()) for (const el of box(what).querySelectorAll(ITEM[what])) el.setAttribute('aria-describedby', 'order-how');
    }
  }

  /** Whose order it is may have changed: read again (profiles.js). */
  async function load() {
    const mine = ++asked;
    let got = null;
    try {
      can = !!await Hello.can('order');
      if (can) got = await apiGet('/api/order');
    } catch (e) { /* the usual order */ }
    if (mine !== asked) return;
    now = got;
    place('tabs');
    if (allTags.length) renderChips();  // drawn anew only when something is another
    _describe();
  }

  async function _save(what, keys) {
    const mine = ++asked, was = now;
    now = { ...now, [what]: keys.length ? keys : what === 'tabs' ? usual : allTags.map(t => t.tag), changed: [...(now?.changed || []).filter(w => w !== what), ...(keys.length ? [what] : [])] };
    place(what);
    try {
      const got = await apiPost('/api/order', { [what]: what === 'tags' ? keys.slice(0, MOST) : keys });
      if (mine === asked) now = got;
    } catch (e) {
      if (mine !== asked) return;
      now = was;
      toast(say('order.not_saved'), 'error');
    }
    if (mine === asked) place(what);
  }

  const _seen = what => [...box(what).querySelectorAll(ITEM[what])].filter(el => el.getClientRects().length);

  function _say(what, el) {
    const box = document.getElementById('order-say'), seen = _seen(what);
    box.textContent = '';  // the same words again are said again
    setTimeout(() => { box.textContent = say('order.place', { name: nameOf(el), n: seen.indexOf(el) + 1, of: seen.length }); }, 30);
  }

  function move(what, el, to) {
    const seen = _seen(what);
    if (to < 0 || to >= seen.length) return _say(what, el);  // at an end: it stays, and says where it is
    const all = [...box(what).querySelectorAll(ITEM[what])].map(keyOf);
    const saved = _save(what, moved(all, seen.map(keyOf), keyOf(el), to));
    el.scrollIntoView({ inline: 'nearest', block: 'nearest' });
    _say(what, el);
    return saved;
  }

  function menu(what, first) {
    const key = keyOf(first), again = () => [...box(what).querySelectorAll(ITEM[what])].find(el => keyOf(el) === key);  // the tags may be drawn again meanwhile
    PopMenu.toggle(first, `order:${key}`, () => {
      const el = again(), seen = _seen(what), at = seen.indexOf(el);  // -1: the tag went while its menu was open
      const go = to => { if (again()) move(what, again(), to); };
      return [
        { name: say('order.left'), icon: 'bi-arrow-left', stays: true, off: at <= 0, run: () => go(at - 1) },
        { name: say('order.right'), icon: 'bi-arrow-right', stays: true, off: at < 0 || at === seen.length - 1, run: () => go(at + 1) },
        ...(now?.changed?.includes(what) ? [{ name: say('order.usual'), icon: 'bi-arrow-counterclockwise', run: () => _save(what, []) }] : []),
      ];
    }, { again });
  }

  /** Where the web app opens without a place in its address: '' for the albums. */
  function start() {
    const first = can && now ? tabsLike(now.tabs, usual).find(m => !document.querySelector(`#browse-tabs [data-mode="${m}"]`).classList.contains('hidden')) : 'albums';
    return first === 'albums' ? '' : browseHash(first, '');
  }

  if (typeof document !== 'undefined' && document.getElementById('browse-tabs')) {  // the lab has the lists without the bar
    for (const what of ['tabs', 'tags']) HoldDrag(box(what), { item: ITEM[what], may, moved: (el, to) => move(what, el, to), menu: el => menu(what, el), done: () => { if (what === 'tags') renderChips(); } });
  }

  return { load, may, place, start, tags, tagsLike, tabsLike, moved };
})();
