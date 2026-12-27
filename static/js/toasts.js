// ─────────────────────────────────────────────────────────────────
//  TOASTS: one stack at the bottom of the screen, newest at the bottom. Three show; older ones fold into a
//  "+N more" chip that spreads the stack open. A toast is swiped away (left or right, finger or mouse), closed with its
//  x, or leaves on its own: notifications (a new album, with Go to and Play) after 30 s, feedback after 4 s (8 s with a button, as Undo), errors
//  after 8 s; the clocks stop while the pointer or a finger is on the stack. The same toast twice refreshes the first.
//  toast(msg, type) and actionToast({...}) (helpers.js) come here.
// ─────────────────────────────────────────────────────────────────

const Toasts = (() => {
  const SHOWN = 3;
  const TIMEOUTS = { done: 8000, info: 4000, success: 4000, error: 8000, notify: 30000 };
  const items = [];  // oldest first: { el, key, kind, remaining, started, timer }
  let paused = false;
  let expanded = false;
  let box = null;

  const now = () => performance.now();

  function _box() {
    if (box) return box;
    box = document.getElementById('toast-container');
    box.setAttribute('role', 'region');
    box.setAttribute('aria-label', 'Notifications');
    box.innerHTML = `<div class="toast-more hidden"><button class="toast-more-btn" type="button"></button>
      <button class="toast-clear" type="button">Clear all</button></div><div class="toast-list" aria-live="polite"></div>`;
    box.querySelector('.toast-more-btn').onclick = () => { expanded = !expanded; _layout(); };
    box.querySelector('.toast-clear').onclick = () => [...items].forEach(t => _close(t, 0));
    // the clocks stop while the pointer or a finger is on the stack
    box.addEventListener('pointerenter', e => { if (e.pointerType === 'mouse') _pause(true); });
    box.addEventListener('pointerleave', e => { if (e.pointerType === 'mouse') _pause(false); });
    const again = () => { if (items.length) _place(); };
    window.addEventListener('resize', again);
    document.addEventListener('modal:hidden', again, true);  // under a dialog that fills a phone the player bar is lower
    box.addEventListener('keydown', e => {
      if (e.key === 'Escape' && items.length) { e.stopPropagation(); _close(items[items.length - 1], 0); }
    });
    return box;
  }

  function _pause(on) {
    if (paused === on) return;
    paused = on;
    box?.classList.toggle('paused', on);
    for (const t of items) on ? _stop(t) : _start(t);
  }

  function _start(t) {
    clearTimeout(t.timer);
    if (paused || t.swiping) return;
    t.started = now();
    t.timer = setTimeout(() => _close(t), t.remaining);
  }

  function _stop(t) {
    clearTimeout(t.timer);
    if (t.started) t.remaining = Math.max(0, t.remaining - (now() - t.started));
    t.started = 0;
  }

  /** Just above whatever is fixed at the bottom of the screen (the player bar, the phone's tab bar), else near the edge. */
  function _place() {
    let top = window.innerHeight;
    for (const id of ['now-playing', 'bottom-nav']) {
      const el = document.getElementById(id);
      if (!el || getComputedStyle(el).display === 'none') continue;
      const r = el.getBoundingClientRect();
      if (r.height && r.top > window.innerHeight / 2) top = Math.min(top, r.top);  // a bar along the bottom (the player bar sits on the tab bar)
    }
    _box().style.bottom = `${Math.round(window.innerHeight - top) + 12}px`;
  }

  /** Which toasts show: the newest SHOWN, or all of them when the stack is spread open. */
  function _layout() {
    _place();
    const more = items.length - SHOWN;
    if (more <= 0) expanded = false;
    items.forEach((t, i) => t.el.classList.toggle('folded', !expanded && i < items.length - SHOWN));
    const bar = _box().querySelector('.toast-more');
    bar.classList.toggle('hidden', items.length < 2);
    const btn = bar.querySelector('.toast-more-btn');
    btn.classList.toggle('hidden', more <= 0);
    btn.textContent = expanded ? 'Show less' : `+${more} more`;
    btn.setAttribute('aria-expanded', String(expanded));
    box.classList.toggle('expanded', expanded);
  }

  /** Closes a toast; dx (0 or the swipe's distance) when the owner closed it: its onDismiss is told (not on a timeout, an action, clear()). */
  function _close(t, dx) {
    const i = items.indexOf(t);
    if (i < 0) return;
    if (dx !== undefined) t.onDismiss?.();
    items.splice(i, 1);
    clearTimeout(t.timer);
    t.el.classList.add('closing');
    t.el.style.transform = dx ? `translateX(${dx > 0 ? 120 : -120}%)` : '';
    t.el.style.opacity = '0';
    setTimeout(() => t.el.remove(), 250);
    _layout();
  }

  /** A drag sideways: past a third of the width, or a flick, and the toast flies off; else it springs back. */
  function _swipe(t) {
    const el = t.el;
    let start = null;
    el.addEventListener('pointerdown', e => {
      if (e.button !== 0 || e.target.closest('button, a')) return;
      start = { x: e.clientX, y: e.clientY, at: now(), id: e.pointerId, moved: false };
      t.swiping = true;
      _stop(t);
    });
    el.addEventListener('pointermove', e => {
      if (!start || e.pointerId !== start.id) return;
      const dx = e.clientX - start.x;
      if (!start.moved) {
        if (Math.abs(dx) < 6) return;
        if (Math.abs(e.clientY - start.y) > Math.abs(dx)) { start = null; t.swiping = false; _start(t); return; }  // a scroll
        start.moved = true;
        el.setPointerCapture(e.pointerId);
        el.classList.add('dragging');
      }
      el.style.transform = `translateX(${dx}px)`;
      el.style.opacity = String(Math.max(0.2, 1 - Math.abs(dx) / el.offsetWidth));
    });
    const end = e => {
      if (!start || e.pointerId !== start.id) return;
      const dx = e.clientX - start.x;
      const speed = Math.abs(dx) / Math.max(1, now() - start.at);
      const moved = start.moved;
      start = null;
      t.swiping = false;
      el.classList.remove('dragging');
      if (moved && (Math.abs(dx) > el.offsetWidth / 3 || speed > 0.6)) return _close(t, dx);
      el.style.transform = '';
      el.style.opacity = '';
      _start(t);
    };
    el.addEventListener('pointerup', end);
    el.addEventListener('pointercancel', end);
  }

  /**
   * Show a toast. kind: info, success, error (feedback: a line of text), done (that, with a button: Undo) or notify (a cover, a label, two lines and
   * buttons: [label, icon, fn]). key: the same key refreshes the toast already up instead of adding one; its
   * words stay and its buttons do what the new ones do, so one key always says the same, with as many buttons. onDismiss: called
   * when the owner closes it (its x, a swipe, Esc, Clear all), not when it times out or a button is pressed. stacked: the
   * buttons on a line of their own, for a title that must be read whole.
   */
  function show({ text, sub = '', label = '', cover = '', actions = [], kind = 'info', key = '', timeout = 0, onDismiss = null, stacked = false }) {
    _box();
    key = key || `${kind}:${label}:${text}:${sub}`;
    const same = items.find(t => t.key === key);
    if (same) {  // shown again: its time again, and it comes down to the newest place
      Object.assign(same, { actions, onDismiss });  // its button is about what was done last
      _stop(same);
      same.remaining = timeout || TIMEOUTS[kind] || TIMEOUTS.info;
      items.splice(items.indexOf(same), 1);
      items.push(same);
      box.querySelector('.toast-list').appendChild(same.el);
      same.el.style.setProperty('--life', `${same.remaining}ms`);
      same.el.classList.remove('fresh');
      void same.el.offsetWidth;  // restart the progress line
      same.el.classList.add('fresh');
      _layout();
      _start(same);
      return same.el;
    }
    const el = document.createElement('div');
    const rich = kind === 'notify';
    el.className = `app-toast ${kind} ${rich ? 'action-toast' : ''} ${rich && stacked ? 'action-toast-stacked' : ''} fresh`;
    if (kind === 'error') el.setAttribute('role', 'alert');
    el.innerHTML = rich
      ? `${cover ? `<img src="${esc(cover)}" alt="" class="action-toast-cover">` : '<i class="bi bi-vinyl action-toast-cover action-toast-icon"></i>'}
        <div class="action-toast-text">${label ? `<p class="action-toast-label">${esc(label)}</p>` : ''}<p class="action-toast-title">${esc(text)}</p>${sub ? `<p class="action-toast-sub">${esc(sub)}</p>` : ''}</div>
        ${stacked ? '<button class="action-toast-close" aria-label="Close"><i class="bi bi-x-lg"></i></button>' : ''}
        <div class="action-toast-actions">
          ${actions.map(([name, icon], i) => `<button class="action-toast-btn ${i === actions.length - 1 ? 'primary' : ''}" data-i="${i}"><i class="bi ${icon}"></i> ${esc(name)}</button>`).join('')}
          ${stacked ? '' : '<button class="action-toast-close" aria-label="Close"><i class="bi bi-x-lg"></i></button>'}
        </div><span class="toast-life" aria-hidden="true"></span>`
      : `<span class="toast-text"></span>${actions.map(([name], i) => `<button class="toast-do" data-i="${i}">${esc(name)}</button>`).join('')}<button class="toast-close" aria-label="Close"><i class="bi bi-x-lg"></i></button>`;
    if (!rich) el.querySelector('.toast-text').textContent = text;
    const t = { el, key, kind, remaining: timeout || TIMEOUTS[kind] || TIMEOUTS.info, started: 0, timer: 0, swiping: false, actions, onDismiss };
    el.style.setProperty('--life', `${t.remaining}ms`);
    el.querySelectorAll('[data-i]').forEach(b => { b.onclick = () => { t.actions[Number(b.dataset.i)][2](); _close(t); }; });
    el.querySelector('.action-toast-close, .toast-close').onclick = () => _close(t, 0);
    _swipe(t);
    items.push(t);
    box.querySelector('.toast-list').appendChild(el);
    _layout();
    _start(t);
    return el;
  }

  function clear() {
    [...items].forEach(t => _close(t));
  }

  /** Takes the toast with that key away (it no longer applies); its onDismiss is not told. */
  function close(key) {
    const t = items.find(x => x.key === key);
    if (t) _close(t);
  }

  return { show, clear, close, count: () => items.length };
})();
