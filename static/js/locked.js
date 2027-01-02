// ─────────────────────────────────────────────────────────────────
//  A CONTROL THAT IS LOCKED SAYS WHY, and what to do. It looks locked, but the mouse, the keyboard and a finger reach it: then a small bubble has
//  the reason, and nothing else happens. So it is not `disabled`, which nothing reaches: it has its reason in `data-why`, from Locked.html(why) where
//  it is drawn, or Locked.set(el, why). `disabled` stays for what is over in a moment (something is being sent) or at an end (no next song), and for a
//  field whose reason stands beside it: then `aria-describedby` names that sentence. The page tests look at every locked control for its reason.
// ─────────────────────────────────────────────────────────────────

const Locked = (() => {
  const GAP = 8;      // px between the control and its bubble, and from the edge of the window
  let of = null;      // the control whose reason is shown
  let tapped = false; // shown by a click: the mouse going away does not close it

  /** What a control that is drawn gets: `<button ${Locked.html(why)} data-on-click=...>`. '' without a reason: it is not locked. */
  const html = why => (why ? `aria-disabled="true" aria-description="${esc(why)}" data-why="${esc(why)}"` : '');

  function set(el, why) {
    if (!why) {
      if (!el.dataset.why) return;
      el.removeAttribute('data-why');
      el.removeAttribute('aria-disabled');
      el.removeAttribute('aria-description');
      if (of === el) hide();
      return;
    }
    if (el.dataset.why === why) return;
    el.dataset.why = why;
    el.setAttribute('aria-disabled', 'true');
    el.setAttribute('aria-description', why);
    if (of === el) _show(el);
  }

  /** Locked, or not to be pressed for a moment. */
  const is = el => el.disabled || !!el.dataset.why;

  // while a reason is shown: is its control still there, or was it drawn again meanwhile?
  const seen = typeof MutationObserver === 'undefined' ? null
    : new MutationObserver(() => { if (!(of?.isConnected && of.dataset.why && of.getClientRects().length)) hide(); });

  function _show(el) {
    const box = document.getElementById('why-say');
    if (!of) seen.observe(document.body, { childList: true, subtree: true });
    of = el;
    if (box.textContent !== el.dataset.why) box.textContent = el.dataset.why;
    box.classList.add('on');
    const at = el.getBoundingClientRect(), w = box.offsetWidth, h = box.offsetHeight;
    const below = at.bottom + GAP + h <= window.innerHeight - GAP;
    box.style.left = `${Math.max(GAP, Math.min(window.innerWidth - w - GAP, at.left + at.width / 2 - w / 2))}px`;
    box.style.top = `${Math.max(GAP, below ? at.bottom + GAP : at.top - GAP - h)}px`;
  }

  function hide() {
    if (!of) return;
    of = null;
    tapped = false;
    seen.disconnect();
    document.getElementById('why-say').classList.remove('on');
  }

  const _at = e => e.target.closest?.('[data-why]');

  function _stop(e, el) {
    e.preventDefault();
    e.stopImmediatePropagation();
    _show(el);
    tapped = true;
  }

  function _listen() {
    // first of all that hear it: what the control does, and a card under it, hear nothing
    window.addEventListener('click', e => {
      const el = _at(e);
      if (el) _stop(e, el);
      else if (of) hide();
    }, true);
    // Enter in a field presses its form's button
    window.addEventListener('submit', e => {
      const el = e.target.querySelector?.('button[data-why]:is([type="submit"], :not([type]))');
      if (el) _stop(e, el);
    }, true);
    document.addEventListener('pointerover', e => {
      if (e.pointerType !== 'mouse') return;
      const el = _at(e);
      if (el && el !== of) { tapped = false; _show(el); }
      else if (!el && of && !tapped && of !== document.activeElement) hide();
    });
    document.addEventListener('focusin', e => {
      const el = _at(e);
      if (!el) return hide();
      if (el !== of) tapped = false;
      _show(el);
    });
    document.addEventListener('focusout', () => { if (!tapped) hide(); });
    document.addEventListener('keydown', e => {
      if (e.key !== 'Escape' || !of) return;
      hide();
      e.stopPropagation();  // the dialog under it stays
    }, true);
    window.addEventListener('scroll', () => {  // the bubble goes with it: the keyboard's focus scrolls a control into sight
      if (!of) return;
      const at = of.getBoundingClientRect();
      if (!of.getClientRects().length || at.bottom < 0 || at.top > window.innerHeight) hide();
      else _show(of);
    }, { capture: true, passive: true });
    window.addEventListener('resize', hide);
    window.addEventListener('hashchange', hide);
  }

  if (typeof document !== 'undefined' && document.getElementById('why-say')) _listen();
  return { html, set, is, hide };
})();
