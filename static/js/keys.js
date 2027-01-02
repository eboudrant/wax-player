// ─────────────────────────────────────────────────────────────────
//  KEYS: the cards and rows with the keyboard
//  The title of a card or a row is its button (rowKey() in helpers.js, data-act="row"): Enter or Space does what a click on the row does,
//  so there is one way for each thing. The row itself is no button: it has buttons of its own (the heart, Play next).
//  A list (data-rows) is one stop for Tab: the arrows go from row to row, Tab to the buttons of the row and then out of the list. A wall
//  of a thousand albums is passed with two presses. A list drawn again keeps the focus where it was (Keys.keep).
// ─────────────────────────────────────────────────────────────────

const Keys = (() => {
  const ROW = '[data-album-id], .queue-row, .track-row, .tl-track, .pl-line, .pod-line, .label-line, .mark-row, .mark-line, .ly-line';
  const FOCUSABLE = 'a[href], button:not(:disabled), input:not(:disabled), select:not(:disabled), [tabindex="0"]';
  const last = new WeakMap();  // a list -> the row it was left on
  let used = false;            // the last thing touched was the keyboard, not a mouse or a finger
  let tabbing = false;         // Tab is moving the focus
  let leaving = false;         // on the way out of a list

  const _shown = el => el.getClientRects().length > 0 && getComputedStyle(el).visibility !== 'hidden';
  const _lost = () => { const at = document.activeElement; return !at || at === document.body || !_shown(at); };
  const _stop = row => row?.querySelector('[data-act="row"]');
  const _controls = el => [...el.querySelectorAll(FOCUSABLE)].filter(_shown);

  /** The list and the row an element is in; null outside a list. */
  function _place(el) {
    const list = el?.closest?.('[data-rows]');
    const row = list && el.closest(ROW);
    return row && list.contains(row) ? { list, row } : null;
  }

  const _columns = list => (list.dataset.rows === 'grid' ? getComputedStyle(list).gridTemplateColumns.split(' ').length : 1);

  function _arrow(e, { list, row }) {
    const stops = [...list.querySelectorAll('[data-act="row"]')];
    const at = stops.indexOf(_stop(row));
    const columns = _columns(list);
    const side = columns > 1 || list.dataset.rows === 'grid';
    const to = { ArrowDown: at + columns, ArrowUp: at - columns, Home: 0, End: stops.length - 1,
      ...(side ? { ArrowRight: at + 1, ArrowLeft: at - 1 } : {}) }[e.key];
    if (at < 0 || to === undefined) return;
    e.preventDefault();  // the page does not scroll by itself: the row in focus is brought into view
    const below = e.key === 'ArrowDown' && to >= stops.length && Math.floor(at / columns) < Math.floor((stops.length - 1) / columns);
    stops[below ? stops.length - 1 : to]?.focus();
  }

  /** Tab inside a row: its title first, then its buttons; after them what is no row (the heading of a disc), or out of the list. */
  function _tab(e, { list, row }) {
    const stop = _stop(row);
    const own = [stop, ..._controls(row).filter(el => el !== stop)].filter(Boolean);
    const inside = own[own.indexOf(document.activeElement) + (e.shiftKey ? -1 : 1)];
    const side = e.shiftKey ? Node.DOCUMENT_POSITION_PRECEDING : Node.DOCUMENT_POSITION_FOLLOWING;
    const all = [...list.querySelectorAll(FOCUSABLE)];
    if (e.shiftKey) all.reverse();
    const next = inside || all.find(el => !el.closest(ROW) && (row.compareDocumentPosition(el) & side) && _shown(el));
    if (next) {
      e.preventDefault();
      next.focus();
      return;
    }
    leaving = true;  // from the last one of the list (the first, going back) the browser itself goes on outside
    all.reverse().find(_shown)?.focus({ preventScroll: true });
    leaving = false;
  }

  document.addEventListener('keydown', e => {
    used = true;
    tabbing = e.key === 'Tab';
  }, true);
  document.addEventListener('pointerdown', () => { used = tabbing = false; }, true);

  document.addEventListener('keydown', e => {
    if (e.defaultPrevented || e.ctrlKey || e.metaKey || e.altKey) return;
    const act = e.target.closest?.('[data-act]');
    if (act && (e.key === 'Enter' || e.key === ' ')) {
      e.preventDefault();
      if (!e.repeat) act.click();
      return;
    }
    const place = _place(e.target);
    if (!place) return;
    if (e.key === 'Tab') _tab(e, place);
    // a title clicked with the mouse has the focus too, unseen: the arrows scroll the page then, as ever
    else if (!e.shiftKey && !e.target.matches('input, select, textarea') && e.target.matches(':focus-visible')) _arrow(e, place);
  });

  document.addEventListener('focusin', e => {
    if (leaving) return;
    const byTab = tabbing;
    tabbing = false;
    const place = _place(e.target);
    if (!place) return;
    const { list, row } = place;
    if (byTab && !list.contains(e.relatedTarget)) {  // Tab into a list, either way: to the row it was left on, at first the first one
      const was = last.get(list);
      const stop = _stop(was?.isConnected && list.contains(was) ? was : list.querySelector('.ly-line.sung:not(.ly-pause)') || list.querySelector(ROW));  // in the lyrics first the line that is sung
      if (stop && stop !== e.target) {
        stop.focus();
        return;
      }
    }
    last.set(list, row);
  });

  /** Draws a list again: what had the focus in it has it again, on the same album or track where it still is, else in the same place. */
  function keep(box, draw) {
    const place = box.contains(document.activeElement) ? _place(document.activeElement) : null;
    const name = r => r.dataset.albumId || r.dataset.entry || r.dataset.trackId || r.dataset.episode || r.dataset.mark;
    const at = place && [...box.querySelectorAll(ROW)].indexOf(place.row);
    // by its name, not by its place: "Move down" is off on the last row, and what follows it is "Remove"
    const control = place && (document.activeElement.title || '');
    const visible = place && document.activeElement.matches(':focus-visible');
    const id = !place && box.contains(document.activeElement) && document.activeElement.id;  // a button between the rows (Clear)
    const seen = id && document.activeElement.matches(':focus-visible');
    draw();
    if (id) (document.getElementById(id) || _stop(box.querySelector(ROW)))?.focus({ preventScroll: true, focusVisible: seen });
    if (!place) return;
    const rows = [...box.querySelectorAll(ROW)].filter(_stop);
    const row = (name(place.row) && rows.find(r => name(r) === name(place.row))) || rows[Math.min(at, rows.length - 1)];
    if (row) ((control && _controls(row).find(el => el.title === control)) || _stop(row)).focus({ preventScroll: true, focusVisible: visible });
  }

  /** A page or a panel is there: a keyboard goes on from this element of it. Nothing for a mouse, or when the focus is somewhere already. */
  function goTo(el, always = false) {
    if (used && el && (always || _lost())) el.focus({ preventScroll: true });
  }

  /** Back from an album to the wall: to the card it was opened from. */
  const home = id => goTo(_stop(document.querySelector(`#library-grid [data-album-id="${Number(id)}"]`)));

  return { keep, goTo, home };
})();
