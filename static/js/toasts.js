// ─────────────────────────────────────────────────────────────────
//  SHORT MESSAGES: one at a time, as wide as its words, over the player bar. It opens out of its sign (a tick, "!", "i", or the cover of what it is
//  about) and has one button at most. The next one takes its place, but for an error: that one stays 4 s before anything else but another error
//  comes. It leaves on its own: feedback after 4 s (8 s with a button, as Undo), errors after 8 s, a notice (a new album, a new version) after 30 s,
//  which comes back once for the rest of its time when something else was said meanwhile. Swiped down or sideways, or Esc, it goes at once. Its clock
//  stops while the pointer, a finger or the focus is on it. The same message twice is one. toast(msg, type) and actionToast({...}) (helpers.js) come here.
// ─────────────────────────────────────────────────────────────────

const Toasts = (() => {
  const TIMEOUTS = { done: 8000, info: 4000, success: 4000, error: 8000, notify: 30000 };
  const ERROR_STAYS = 4000;
  const NOTICE_BACK = 4000;
  const LEAVES = 250;  // as long as its way out in styles.css
  const SPRING = 'cubic-bezier(0.3, 1.35, 0.5, 1)';
  const SIGNS = {
    done: '<svg viewBox="0 0 24 24"><path pathLength="1" d="m6.8 12.4 3.6 3.6 6.8-7.6"/></svg>',
    error: '<svg viewBox="0 0 24 24"><path d="M12 6.2v7M12 17.2v.1"/></svg>',
    info: '<svg viewBox="0 0 24 24"><path d="M12 11v6.6M12 6.9v.1"/></svg>',
  };
  let shown = null;  // { el, key, kind, remaining, started, timer, at }
  let waiting = [];  // what comes when that one has gone: one line of feedback at most, then the notices
  let next = 0;      // the timer of what waits for an error
  const held = { pointer: false, focus: false };  // what is on it: its clock stops
  let box = null;

  const now = () => performance.now();
  const isNotice = t => t.kind === 'notify';

  function _box() {
    if (box) return box;
    box = document.getElementById('toast-container');
    box.setAttribute('role', 'region');
    box.setAttribute('aria-label', 'Notifications');
    box.innerHTML = '<div class="toast-list" aria-live="polite"></div>';
    // its clock stops while the pointer, a finger or the focus is on it
    box.addEventListener('pointerover', e => { if (e.pointerType === 'mouse') _hold('pointer', true); });
    box.addEventListener('pointerout', e => { if (e.pointerType === 'mouse' && !box.contains(e.relatedTarget)) _hold('pointer', false); });
    box.addEventListener('focusin', e => { if (e.target.matches(':focus-visible')) _hold('focus', true); });
    box.addEventListener('focusout', () => _hold('focus', false));
    const again = () => { if (shown) _place(); };
    window.addEventListener('resize', again);
    document.addEventListener('modal:hidden', again, true);  // under a dialog that fills a phone the player bar is lower
    box.addEventListener('keydown', e => {
      if (e.key === 'Escape' && shown) { e.stopPropagation(); _close(shown, {}); }
    });
    // from anywhere on the page too, but for a notice: that Esc was perhaps for a menu, and the notice would not come again
    document.addEventListener('keydown', e => { if (e.key === 'Escape' && shown && !isNotice(shown)) _close(shown, {}); });
    return box;
  }

  const _paused = () => held.pointer || held.focus;
  const _free = () => Object.assign(held, { pointer: false, focus: false });

  function _hold(what, on) {
    const was = _paused();
    held[what] = on;
    if (shown && was !== _paused()) was ? _start(shown) : _stop(shown);
  }

  function _start(t) {
    clearTimeout(t.timer);
    if (_paused() || t.swiping) return;
    t.started = now();
    t.timer = setTimeout(() => _close(t), t.remaining);
  }

  function _stop(t) {
    clearTimeout(t.timer);
    if (t.started) t.remaining = Math.max(0, t.remaining - (now() - t.started));
    t.started = 0;
  }

  /** On top of whatever is fixed at the bottom of the screen (the player bar, the phone's tab bar), else near the edge. */
  function _place() {
    let top = window.innerHeight;
    for (const id of ['now-playing', 'bottom-nav']) {
      const el = document.getElementById(id);
      if (!el || getComputedStyle(el).display === 'none') continue;
      const r = el.getBoundingClientRect();
      if (r.height && r.top > window.innerHeight / 2) top = Math.min(top, r.top);  // a bar along the bottom (the player bar sits on the tab bar)
    }
    _box().style.bottom = `${Math.round(window.innerHeight - top)}px`;
  }

  /** Takes it away. `by`: how far it was swiped ({ x, y }; {} for Esc) when somebody closed it: its onDismiss is told (not on a timeout, an action, clear()). */
  function _close(t, by) {
    if (by) t.onDismiss?.();
    if (t !== shown) { waiting = waiting.filter(w => w !== t); return; }
    clearTimeout(t.timer);
    shown = null;
    _free();
    t.el.classList.add('closing');
    t.el.style.transform = by?.x ? `translateX(${by.x > 0 ? 120 : -120}%)` : motionOk() ? `translateY(${(by?.y || 0) + 34}px)` : '';
    t.el.style.opacity = '0';
    setTimeout(() => t.el.remove(), LEAVES);
    clearTimeout(next);
    if (waiting.length) next = setTimeout(_next, LEAVES + 300);  // what waits comes once this one is gone
  }

  /** What waits comes, once an error has had its time. */
  function _next() {
    clearTimeout(next);
    if (!waiting.length) return;
    const left = shown ? ERROR_STAYS - (now() - shown.at) : 0;
    if (shown && (shown.kind !== 'error' || isNotice(waiting[0]))) return;  // a notice waits for its end
    if (left > 0) next = setTimeout(_next, left);
    else _put(waiting.shift());
  }

  /** A drag down or sideways: far enough, or a flick, and it is gone; else it springs back. */
  function _swipe(t) {
    const el = t.el;
    let start = null;
    el.addEventListener('pointerdown', e => {
      if (e.button !== 0 || e.target.closest('button, a')) return;
      start = { x: e.clientX, y: e.clientY, at: now(), id: e.pointerId, moved: false, down: false };
      t.swiping = true;
      _stop(t);
      el.setPointerCapture(e.pointerId);  // its end is told also when it is let go outside
    });
    const way = e => (start.down ? { y: Math.max(0, e.clientY - start.y) } : { x: e.clientX - start.x });
    el.addEventListener('pointermove', e => {
      if (!start || e.pointerId !== start.id) return;
      const dx = Math.abs(e.clientX - start.x), dy = Math.abs(e.clientY - start.y);
      if (!start.moved) {
        if (Math.max(dx, dy) < 6) return;
        start.moved = true;
        start.down = dy > dx;
        el.classList.add('dragging');
      }
      const { x = 0, y = 0 } = way(e);
      el.style.transform = `translate(${x}px, ${y}px)`;
      el.style.opacity = String(Math.max(0.2, 1 - Math.abs(x) / el.offsetWidth - y / 120));
    });
    const end = e => {
      if (!start || e.pointerId !== start.id) return;
      const by = way(e), far = Math.abs(by.x || by.y || 0), moved = start.moved;
      const enough = far > (start.down ? 24 : el.offsetWidth / 3) || (far > 10 && far / Math.max(1, now() - start.at) > 0.6);
      start = null;
      t.swiping = false;
      el.classList.remove('dragging');
      if (e.type === 'pointerup' && moved && enough) return _close(t, by);
      el.style.transform = '';
      el.style.opacity = '';
      if (e.type === 'pointerup' && !moved) el.classList.toggle('whole');  // a tap: all of a text that was cut
      _start(t);
    };
    el.addEventListener('pointerup', end);
    el.addEventListener('pointercancel', end);
  }

  function _draw(t) {
    const el = document.createElement('div');
    const small = [t.label, t.sub].filter(Boolean).join(' \u00b7 ');
    const sign = t.kind === 'error' ? 'error' : t.kind === 'done' || t.kind === 'success' ? 'done' : 'info';
    el.className = `app-toast ${t.kind}${isNotice(t) ? ' action-toast' : ''}`;
    if (t.kind === 'error') el.setAttribute('role', 'alert');
    el.innerHTML = `<div class="toast-in${t.cover ? ' covered' : ''}">
      ${t.cover ? `<img src="${esc(t.cover)}" alt="" class="toast-cover" data-broken="hide">` : `<span class="toast-sign ${sign}"${sign === 'error' ? ' role="img" aria-label="Error"' : ' aria-hidden="true"'}>${SIGNS[sign]}</span>`}
      <div class="toast-words"><p class="toast-text">${esc(t.text)}</p>${small ? `<p class="toast-small">${esc(small)}</p>` : ''}</div>
      ${t.action ? `<button class="toast-do" type="button">${esc(t.action[0])}</button>` : ''}</div>`;
    const button = el.querySelector('.toast-do');
    if (button) button.onclick = () => { if (t !== shown) return; const run = t.action[1]; _close(t); run(); };  // twice quickly: once
    t.el = el;
    _swipe(t);
    return el;
  }

  const _wide = el => `${Math.ceil(el.getBoundingClientRect().width)}px`;  // never a part of a pixel less, or its words need a second line

  /** On the screen, in the place of what was there. */
  function _put(t) {
    clearTimeout(next);
    const list = _box().querySelector('.toast-list'), before = shown;
    let from = 48, was = null;
    if (before) {
      _stop(before);
      from = before.el.offsetWidth;
      was = before.el.querySelector('.toast-in');
      was.style.width = _wide(was);  // its words stay on their lines while they fade
      before.el.remove();
      if (isNotice(before) && !before.back && before.key !== t.key) {  // it comes back, once, for the rest of its time and 4 s at least
        Object.assign(before, { back: true, remaining: Math.max(before.remaining, NOTICE_BACK) });
        waiting = [...waiting.filter(w => w.key !== before.key), before];
      }
    }
    const el = _draw(t);
    _free();
    shown = t;
    Object.assign(t, { at: now(), started: 0, swiping: false });  // one that comes back may have gone under a finger
    list.appendChild(el);
    _place();
    _move(el, from, was);
    _start(t);
    _next();
  }

  /** It rises as a round with its sign and opens to its width; after another one the shape goes from that width to its own, and the words cross. */
  function _move(el, from, was) {
    if (!el.animate) return;
    if (!motionOk()) { el.animate([{ opacity: was ? 0.4 : 0 }, { opacity: 1 }], 200); return; }
    const to = el.offsetWidth, inside = el.querySelector('.toast-in');
    inside.style.width = _wide(inside);  // its words are laid out for the width it will have
    const opens = el.animate([{ width: `${from}px` }, { width: `${to}px` }], { duration: 420, delay: was ? 0 : 90, easing: SPRING, fill: 'backwards' });
    opens.onfinish = opens.oncancel = () => { inside.style.width = ''; };
    if (was) {
      was.classList.add('toast-was');
      was.setAttribute('aria-hidden', 'true');
      el.appendChild(was);
      was.animate([{ opacity: 1 }, { opacity: 0 }], 140).onfinish = () => was.remove();
    } else {
      el.animate([{ transform: 'translateY(34px)', opacity: 0 }, { opacity: 1, offset: 0.4 }, { transform: 'none', opacity: 1 }], { duration: 380, easing: SPRING });
    }
    for (const part of inside.querySelectorAll(was ? '.toast-sign, .toast-cover, .toast-words, .toast-do' : '.toast-words, .toast-do')) part.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 200, delay: was ? 90 : 220, fill: 'backwards' });
    inside.querySelector('.toast-sign.done path')?.animate([{ strokeDashoffset: 1 }, { strokeDashoffset: 0 }], { duration: 260, delay: was ? 150 : 300, easing: 'ease-out', fill: 'backwards' });
  }

  /**
   * Say something. kind: info, success, error, done (with a button: Undo) or notify (a notice, 30 s). cover: a picture in place of the sign. label, sub: a small
   * second line. action: [name, fn], the one button. key: the same key is the same message: it is not said twice, its time begins again and its
   * button does what the new one does. onDismiss: called when somebody closes it (a swipe, Esc), not when it leaves by itself or its button is pressed.
   */
  function show({ text, sub = '', label = '', cover = '', action = null, kind = 'info', key = '', timeout = 0, onDismiss = null }) {
    const t = { text, sub, label, cover, action, kind, onDismiss, key: key || `${kind}:${label}:${text}:${sub}`, remaining: timeout || TIMEOUTS[kind] || TIMEOUTS.info, started: 0, timer: 0, at: 0, swiping: false };
    if (shown?.key === t.key && shown.text === text && shown.sub === sub) {
      Object.assign(shown, { action, onDismiss, remaining: t.remaining, started: 0, at: now() });  // its button is about what was done last
      _start(shown);
      _next();  // what waits for an error waits for this one
      return;
    }
    waiting = waiting.filter(w => w.key !== t.key);
    const stays = shown?.kind === 'error' && kind !== 'error' && (isNotice(t) || now() - shown.at < ERROR_STAYS);
    if (!stays && !(shown && isNotice(t) && !isNotice(shown))) return _put(t);
    waiting = isNotice(t) ? [...waiting, t] : [t, ...waiting.filter(isNotice)];
    _next();
  }

  function clear() {
    waiting = [];
    if (shown) _close(shown);
  }

  /** Takes the message with that key away (it no longer applies); its onDismiss is not told. */
  function close(key) {
    waiting = waiting.filter(w => w.key !== key);
    if (shown?.key === key) _close(shown);
  }

  return { show, clear, close };
})();
