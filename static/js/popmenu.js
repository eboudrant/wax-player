// ─────────────────────────────────────────────────────────────────
//  POPUP MENU: a small list beside the button that opened it, on a cover (library.js AlbumMenu) or in the top bar
//  (shortcuts.js). One at a time, closed by any click elsewhere, by Escape, and when its button moves away.
//  An item: { name, icon, run } does something and closes; { name, icon, says, list } opens a list in its place, `says` what is
//  set now; { name, on, run, mark } in such a list is one choice of several, and the menu stays, to try another (`mark`: a small picture before its name); { line: true } between two.
// ─────────────────────────────────────────────────────────────────
const PopMenu = (() => {
  const GAP = 6;  // px, to the button and to the edges of the window
  const MOVED = 16;  // px
  let menu = null;
  let button = null;
  let key = '';
  let top = 0;  // where the button was when the menu opened

  function close(focus = false) {
    if (!menu) return;
    menu.remove();
    menu = null;
    button.setAttribute('aria-expanded', 'false');
    if (focus) button.focus({ preventScroll: true });
    button = null;
  }

  /** Under the button, or above it when the window or the player bar is in the way. */
  function _place() {
    const b = button.getBoundingClientRect();
    top = b.top;
    const bar = document.body.classList.contains('np-full-open') ? null : document.getElementById('now-playing')?.getBoundingClientRect();
    const bottom = bar?.height ? Math.min(bar.top, innerHeight) : innerHeight;
    const { offsetWidth: w, offsetHeight: h } = menu;
    const under = b.bottom + GAP + h <= bottom - GAP || b.top - GAP - h < GAP;  // no room above either: under it, over the bar
    menu.style.top = `${Math.max(GAP, under ? b.bottom + GAP : b.top - GAP - h)}px`;
    menu.style.left = `${Math.max(GAP, Math.min(b.right - w, innerWidth - w - GAP))}px`;
  }

  function _itemHtml(it) {
    if (it.line) return '<div class="pop-line" role="separator"></div>';
    const choice = it.on !== undefined;
    return `<button type="button" role="${choice ? 'menuitemradio' : 'menuitem'}" tabindex="-1" ${choice ? `aria-checked="${it.on}"` : ''} ${it.list ? 'aria-haspopup="menu"' : ''}>
      <i aria-hidden="true" class="bi ${choice ? (it.on ? 'bi-check-lg' : 'pop-no-icon') : it.icon}"></i>${it.mark || ''}<span class="pop-name">${esc(it.name)}</span>${it.says ? `<span class="pop-says">${esc(it.says)}</span>` : ''}${it.list ? '<i aria-hidden="true" class="bi bi-chevron-right pop-more"></i>' : ''}</button>`;
  }

  /** The items of `make`, a function: asked again after a choice, for what is set now. `back`: the list this one was opened from. */
  function _show(make, back = null, at = 0) {
    const items = [...(back ? [{ name: back.name, icon: 'bi-chevron-left', back }] : []), ...make()];
    menu.innerHTML = items.map(_itemHtml).join('');
    [...menu.children].forEach((el, i) => {
      const it = items[i];
      if (it.line) return;
      el.addEventListener('click', () => {
        if (it.back) _show(it.back.make, null, it.back.at);
        else if (it.list) _show(it.list, { name: it.name, make, at: i }, 1);
        else if (it.on !== undefined) { it.run(); if (menu) _show(make, back, i); }
        else { close(true); it.run(); }
      });
    });
    _place();
    (menu.children[at] || menu.firstElementChild).focus({ preventScroll: true });
  }

  /** `id`: what the menu is for; asked for again, it closes. */
  function toggle(el, id, make) {
    const same = button && key === id;
    close();
    if (same) return;
    button = el;
    key = id;
    button.setAttribute('aria-expanded', 'true');
    menu = document.createElement('div');
    menu.className = 'pop-menu';
    menu.setAttribute('role', 'menu');
    menu.setAttribute('aria-label', el.getAttribute('aria-label'));
    document.body.appendChild(menu);
    _show(make);
  }

  document.addEventListener('pointerdown', e => {
    if (menu && !menu.contains(e.target) && !button.contains(e.target)) close();
  }, true);
  document.addEventListener('keydown', e => {
    if (!menu) return;
    const items = [...menu.querySelectorAll('button')];
    const at = items.indexOf(document.activeElement);
    const to = { ArrowDown: (at + 1) % items.length, ArrowUp: (at <= 0 ? items.length : at) - 1, Home: 0, End: items.length - 1 }[e.key];
    if (to !== undefined) items[to].focus();
    else if (e.key === 'Escape') close(true);
    else if (e.key === 'Tab') { close(true); return; }  // on from the button
    else return;
    e.preventDefault();
    e.stopImmediatePropagation();  // Escape closes the menu only, not the screen under it
  }, true);
  for (const t of ['resize', 'hashchange']) window.addEventListener(t, () => close());
  // a scroll event also comes with nothing moved, or for a list elsewhere: closed only when the button has left its place
  document.addEventListener('scroll', () => { if (button && Math.abs(button.getBoundingClientRect().top - top) > MOVED) close(); }, true);

  return { toggle, close };
})();
