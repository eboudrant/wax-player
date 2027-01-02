// ─────────────────────────────────────────────────────────────────
//  POPUP MENU: a small list beside the button that opened it, on a cover (library.js AlbumMenu) or in the top bar
//  (shortcuts.js). One at a time, closed by any click elsewhere, by Escape, and when its button moves away.
//  An item: { name, icon, run } does something and closes; { name, icon, says, list } opens a list in its place, `says` what is
//  set now; { name, on, run, mark } in such a list is one choice of several, and the menu stays, to try another (`mark`: a small picture before its name); { name, icon, run, stays: true, off } does something and the menu stays too; `off`: dimmed, it is at an end, but the focus stays and `run` can say so;
//  { head, says }: what the menu is about, no choice ("A / B" on two lines);
//  with `last` the choice closes the menu, and has no tick: its `mark` stands there; `number`: typed, it goes to that item; { line: true } between two.
//  `{ again: () => el }` when what it is about is drawn again meanwhile (a line that was moved): the button as it is now, and the menu goes along with it.
//  `{ list: true }` for a long list: under the button's left edge, as high as there is room, and it begins at the choice made.
// ─────────────────────────────────────────────────────────────────
const PopMenu = (() => {
  const GAP = 6;  // px, to the button and to the edges of the window
  const MOVED = 16;  // px
  const TYPING = 1000;  // ms between two digits of one number
  let menu = null;
  let button = null;
  let key = '';
  let top = 0;  // where the button was when the menu opened
  let long = false;
  let anew = null;
  let typed = '', typedAt = 0;

  function close(focus = false) {
    if (!menu) return;
    _follow();
    menu.remove();
    menu = null;
    if (button.hasAttribute('aria-haspopup')) button.setAttribute('aria-expanded', 'false');
    else button.removeAttribute('aria-expanded');  // a tab or a tag: it is no menu's button
    if (focus) (button.isConnected ? button : button.id && document.getElementById(button.id))?.focus?.({ preventScroll: true });  // drawn again meanwhile: the new one
    button = null;
  }

  /** Under the button, or above it when the window or the player bar is in the way. */
  function _place() {
    const b = button.getBoundingClientRect();
    top = b.top;
    const bar = document.body.classList.contains('np-full-open') ? null : document.getElementById('now-playing')?.getBoundingClientRect();
    const bottom = bar?.height ? Math.min(bar.top, innerHeight) : innerHeight;
    if (long) menu.style.maxHeight = `${Math.floor(Math.max(160, bottom - b.bottom, b.top)) - 2 * GAP}px`;  // whole pixels, as offsetHeight says them
    const { offsetWidth: w, offsetHeight: h } = menu;
    const under = b.bottom + GAP + h <= bottom - GAP || b.top - GAP - h < GAP;  // no room above either: under it, over the bar
    menu.style.top = `${Math.max(GAP, under ? Math.min(b.bottom + GAP, innerHeight - GAP - h) : b.top - GAP - h)}px`;  // no room at all: over its button
    menu.style.left = `${Math.max(GAP, Math.min(long ? b.left : b.right - w, innerWidth - w - GAP))}px`;
  }

  function _itemHtml(it) {
    if (it.line) return '<div class="pop-line" role="separator"></div>';
    if (it.head) return `<div class="pop-head" role="presentation"><p class="pop-head-name">${esc(it.head.split(/\s+\/\s+/).join('\n'))}</p>${it.says ? `<p class="pop-head-says">${esc(it.says)}</p>` : ''}</div>`;
    const choice = it.on !== undefined;
    return `<button type="button" role="${choice ? 'menuitemradio' : 'menuitem'}" tabindex="-1" ${it.off ? 'aria-disabled="true"' : ''} ${choice ? `aria-checked="${it.on}"` : ''} ${it.list ? 'aria-haspopup="menu"' : ''} ${it.number !== undefined ? `data-number="${it.number}"` : ''}>
      ${it.last ? '' : `<i aria-hidden="true" class="bi ${choice ? (it.on ? 'bi-check-lg' : 'pop-no-icon') : it.icon}"></i>`}${it.mark || ''}<span class="pop-name">${esc(it.name)}</span>${it.says ? `<span class="pop-says">${esc(it.says)}</span>` : ''}${it.list ? '<i aria-hidden="true" class="bi bi-chevron-right pop-more"></i>' : ''}</button>`;
  }

  /** The button was drawn again: the new one is what the menu belongs to. */
  function _follow() {
    const now = anew && !button.isConnected ? anew() : null;
    if (!now) return;
    button = now;
    button.setAttribute('aria-expanded', 'true');
  }

  /** The items of `make`, a function: asked again after a choice, for what is set now. `back`: the list this one was opened from. */
  function _show(make, back = null, at = 0) {
    _follow();
    const items = [...(back ? [{ name: back.name, icon: 'bi-chevron-left', back }] : []), ...make()];
    menu.innerHTML = items.map(_itemHtml).join('');
    const about = items.find(it => it.head);
    if (about) menu.setAttribute('aria-label', [about.head, about.says].filter(Boolean).join(', '));  // the focus goes past it
    [...menu.children].forEach((el, i) => {
      const it = items[i];
      if (it.line || it.head) return;
      el.addEventListener('click', () => {
        if (it.back) _show(it.back.make, null, it.back.at);
        else if (it.list) _show(it.list, { name: it.name, make, at: i }, 1);
        else if (it.on !== undefined && !it.last) { it.run(); if (menu) _show(make, back, i); }
        else if (it.stays) { it.run(); if (menu) _show(make, back, i); }
        else { close(true); it.run(); }
      });
    });
    _place();
    const start = menu.children[long ? items.findIndex(it => it.on) : Math.max(at, items.findIndex(it => !it.head))] || menu.firstElementChild;
    if (long) menu.scrollTop = start.offsetTop - (menu.clientHeight - start.offsetHeight) / 2;
    start.focus({ preventScroll: true });
  }

  /** `id`: what the menu is for; asked for again, it closes. */
  function toggle(el, id, make, { list = false, again = null } = {}) {
    const same = button && key === id;
    close();
    if (same) return;
    button = el;
    key = id;
    long = list;
    anew = again;
    typed = '';
    button.setAttribute('aria-expanded', 'true');
    menu = document.createElement('div');
    menu.className = 'pop-menu';
    menu.setAttribute('role', 'menu');
    menu.setAttribute('aria-label', el.getAttribute('aria-label') || el.textContent.trim());
    document.body.appendChild(menu);
    _show(make);
  }

  document.addEventListener('pointerdown', e => {
    if (menu) _follow();  // else a press on the button as it is now would close the menu, and its click open it again
    if (menu && !menu.contains(e.target) && !button.contains(e.target)) close();
  }, true);
  document.addEventListener('keydown', e => {
    if (!menu) return;
    const items = [...menu.querySelectorAll('button')];
    const at = items.indexOf(document.activeElement);
    const to = { ArrowDown: (at + 1) % items.length, ArrowUp: (at <= 0 ? items.length : at) - 1, Home: 0, End: items.length - 1 }[e.key];
    if (to !== undefined) items[to].focus();
    else if (/^[0-9]$/.test(e.key) && !e.ctrlKey && !e.metaKey && !e.altKey && items.some(b => b.dataset.number)) {
      typed = (Date.now() - typedAt < TYPING ? typed : '') + e.key;
      typedAt = Date.now();
      items.find(b => b.dataset.number === typed)?.focus();
    }
    else if (e.key === 'Escape') close(true);
    else if (e.key === 'Tab') { close(true); return; }  // on from the button
    else if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return;  // these would page to another album, under the menu
    e.preventDefault();
    e.stopImmediatePropagation();  // Escape closes the menu only, not the screen under it
  }, true);
  for (const t of ['resize', 'hashchange']) window.addEventListener(t, () => close());
  // a scroll event also comes with nothing moved, or for a list elsewhere: closed only when the button has left its place
  document.addEventListener('scroll', () => { if (button?.isConnected && Math.abs(button.getBoundingClientRect().top - top) > MOVED) close(); }, true);

  /** What it did was not saved: it goes, and its button has the focus again, unless somebody has gone on meanwhile. */
  const undone = () => close(!!menu?.contains(document.activeElement));

  return { toggle, close, undone };
})();
