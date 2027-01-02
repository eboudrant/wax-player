// ─────────────────────────────────────────────────────────────────
//  ORDER: the library's tabs and the tags above the albums in an order of one's own, each profile's (/api/order, server-kotlin/shared/order.md). Only
//  where the server can (`order` in /api/hello), and changed at home only. Held and dragged (holddrag.js), or by the small menu of each.
//  "Liked" stands before the tags and stays there. The web app opens with the first tab.
// ─────────────────────────────────────────────────────────────────

const Order = (() => {
  const MOST = 200;  // tags that the server keeps
  const PATIENCE = 20000;  // ms: a line that went away unseen must not hold up all that is moved after it
  let now = null;    // what is shown: { tabs, tags, changed }, null: the usual order
  let sure = null;   // the same as the server has said it last. null: it is not known whose order this is, so nothing can be moved: it would be written over
  let usual = null, whose = 0;            // whose: another number with each person
  let waiting = {}, sending = false;      // what was moved and not sent yet: one request after the other, the last order of each counts

  const box = what => document.getElementById(what === 'tabs' ? 'browse-tabs' : 'library-chips');
  const ITEM = { tabs: '[data-mode]', tags: '[data-tag]' };
  const keyOf = el => el.dataset.mode || el.dataset.tag;
  const nameOf = el => el.dataset.tag || el.textContent.trim();
  const may = () => !!sure && !OUTSIDE;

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

  function _shown() {
    place('tabs');
    if (allTags.length) renderChips();  // drawn anew only when something is another
    _describe();
  }

  /** Whose order it is may have changed: read again (profiles.js). Not answered: the usual order, and nothing can be moved. */
  async function load() {
    const mine = ++whose;
    let got = null;
    sure = null;
    waiting = {};
    try {
      if (await Hello.can('order')) got = await apiGet('/api/order');
    } catch (e) { /* the usual order */ }
    if (mine !== whose) return;
    now = sure = got;
    _shown();
  }

  function _save(what, keys) {
    if (!may()) return place(what);  // another person was chosen while a menu was open, or a tab was held
    now = { ...now, [what]: keys.length ? keys : what === 'tabs' ? usual : allTags.map(t => t.tag), changed: [...now.changed.filter(w => w !== what), ...(keys.length ? [what] : [])] };
    waiting[what] = what === 'tags' ? keys.slice(0, MOST) : keys;
    place(what);
    _send();
  }

  /** One after the other. When one fails, all that is not saved goes back to what the server has. */
  async function _send() {
    if (sending) return;
    sending = true;
    const mine = whose;
    try {
      while (mine === whose && Object.keys(waiting).length) {
        const said = waiting;
        waiting = {};
        const got = await apiPost('/api/order', said, PATIENCE);
        if (mine !== whose) break;
        sure = got;
        if (!Object.keys(waiting).length) now = got;
      }
    } catch (e) {
      if (mine === whose) {
        waiting = {};
        now = sure;
        PopMenu.undone();
        toast(say('order.not_saved'), 'error');
      }
    }
    sending = false;
    if (mine === whose) _shown();
    else if (Object.keys(waiting).length) _send();  // the next person's, moved while the last one's was on its way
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
    _save(what, moved(all, seen.map(keyOf), keyOf(el), to));
    el.scrollIntoView({ inline: 'nearest', block: 'nearest' });
    _say(what, el);
  }

  function menu(what, first) {
    const key = keyOf(first), again = () => [...box(what).querySelectorAll(ITEM[what])].find(el => keyOf(el) === key);  // the tags may be drawn again meanwhile
    PopMenu.toggle(first, `order:${key}`, () => {
      const el = again(), seen = _seen(what), at = seen.indexOf(el);  // -1: the tag went while its menu was open
      const go = to => (again() ? move(what, again(), to) : PopMenu.close());
      return [
        { name: say('order.left'), icon: 'bi-arrow-left', stays: true, off: at <= 0, run: () => go(at - 1) },
        { name: say('order.right'), icon: 'bi-arrow-right', stays: true, off: at < 0 || at === seen.length - 1, run: () => go(at + 1) },
        ...(now?.changed?.includes(what) ? [{ name: say('order.usual'), icon: 'bi-arrow-counterclockwise', run: () => { _save(what, []); if (again()) _say(what, again()); } }] : []),
      ];
    }, { again });
  }

  /** Where the web app opens without a place in its address: '' for the albums. Podcasts count also while their tab is hidden: only the first status says
   *  whether there are any, and with `but` they are passed over (init.js). */
  function start(but = '') {
    const there = m => m !== but && (m === 'podcasts' || !document.querySelector(`#browse-tabs [data-mode="${m}"]`).classList.contains('hidden'));
    const first = now ? tabsLike(now.tabs, usual).find(there) : 'albums';
    return first === 'albums' ? '' : browseHash(first, '');
  }

  if (typeof document !== 'undefined' && document.getElementById('browse-tabs')) {  // the lab has the lists without the bar
    for (const what of ['tabs', 'tags']) HoldDrag(box(what), { item: ITEM[what], may, moved: (el, to) => move(what, el, to), menu: el => menu(what, el), done: () => { if (what === 'tags') renderChips(); } });
  }

  return { load, may, place, start, tags, tagsLike, tabsLike, moved };
})();
