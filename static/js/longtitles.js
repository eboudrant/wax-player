// ─────────────────────────────────────────────────────────────────
//  LONG TITLES
//  TrackTitles: an album's list of tracks. A title takes two lines, "Show all" opens the rest of a longer one (some files of a mix have
//  their whole tracklist as a title: one line for each piece then). Nothing moves there.
//  Marquee: where there is room for one line only. A cut title slides to its end, never two at the same time: the one under the mouse, and
//  on a touch screen, where nothing is under a mouse, only the title that plays, once for each track. Nothing slides where the device asks
//  for less movement: the whole title is a tooltip then.
// ─────────────────────────────────────────────────────────────────

const TrackTitles = (() => {
  const open = new Set();  // ids of the tracks shown whole: an album is drawn again after an edit
  let sizes = null;

  /** The title, a longer one in pieces that take a line each once it is open: "A / B / C". */
  function html(t) {
    const parts = String(t.title ?? '').split(/(\s+\/\s+)/);
    const text = parts.length < 3 ? esc(t.title)
      : parts.map((p, i) => `<span class="${i % 2 ? 'track-cut' : 'track-piece'}">${esc(p)}</span>`).join('');
    return `<p ${rowKey()} class="track-name text-sm text-on-surface">${text}</p>
          <button class="track-more" aria-expanded="${open.has(t.id)}" data-on-click="event.stopPropagation();TrackTitles.toggle(this, ${t.id})">${open.has(t.id) ? 'Show less' : 'Show all'}</button>`;
  }

  function toggle(btn, id) {
    const on = !open.has(id);
    if (on) open.add(id); else open.delete(id);
    btn.closest('.track-row').classList.toggle('whole', on);
    btn.setAttribute('aria-expanded', String(on));
    btn.textContent = on ? 'Show less' : 'Show all';
  }

  /** "Show all" only under a title that two lines do not hold. All read first, then written: an album can have hundreds. */
  function _measure(list) {
    const rows = [...list.querySelectorAll('.track-row:not(.whole)')].map(row => {
      const p = row.querySelector('.track-name');
      return [row, p.scrollHeight > p.clientHeight + 2];
    });
    for (const [row, long] of rows) row.classList.toggle('long', long);
  }

  /** After a list is drawn: measured now, and again when its width or the fonts change. */
  function watch(root) {
    const list = root?.querySelector('.tracklist');
    if (!list) return;
    _measure(list);
    if (!window.ResizeObserver) return;
    if (!sizes) {
      sizes = new ResizeObserver(entries => entries.forEach(e => _measure(e.target)));
      document.fonts?.addEventListener?.('loadingdone', () => document.querySelectorAll('.tracklist').forEach(_measure));
    }
    root.querySelectorAll('.tracklist').forEach(el => sizes.observe(el));
  }

  return { html, toggle, watch, isOpen: id => open.has(id) };
})();

const Marquee = (() => {
  const AREAS = '.queue-row, .tl-track, .pod-line, .pod-go-on, [data-album-id], .np-words, .npf-info';  // what the mouse is over; its [data-slide] is the title that slides
  const SPEED = 50;  // px a second: slow enough to read
  const HOVER_WAIT = 500;  // ms: a mouse on its way elsewhere starts nothing
  const TOUCH_WAIT = 1500;
  const END_WAIT = 2000;
  let now = null;  // the only one: { el, area, timer, anim, line }
  const played = new WeakMap();  // element -> the title it has slid

  const hidden = el => el.scrollWidth - el.clientWidth;

  /** Back to the cut title, as it was. */
  function stop() {
    if (!now) return;
    const { el, timer, anim, line } = now;
    now = null;
    clearTimeout(timer);
    anim?.cancel();
    if (line?.parentNode === el) line.replaceWith(...line.childNodes);
    el.classList.remove('sliding');
  }

  function _slide(back) {
    const me = now;
    const { el } = me;
    if (!el.isConnected || !motionOk() || hidden(el) <= 1) return;
    const line = me.line = document.createElement('span');
    line.className = 'slide-line';
    line.append(...el.childNodes);
    el.append(line);
    el.classList.add('sliding');
    const far = line.offsetWidth - el.clientWidth;
    me.anim = line.animate([{ transform: 'none' }, { transform: `translateX(${-far}px)` }], { duration: far / SPEED * 1000, easing: 'linear', fill: 'forwards' });
    if (back) me.anim.onfinish = () => { me.timer = setTimeout(() => { if (now === me) stop(); }, END_WAIT); };
  }

  function _start(el, area, wait, back) {
    stop();
    now = { el, area };
    now.timer = setTimeout(() => _slide(back), wait);
  }

  /** The title of an element that is drawn again and again (the player's, at each poll): written only when it changes, so a slide goes on. */
  function text(el, title) {
    if (el.textContent === title) return;
    if (now?.el === el) stop();
    el.textContent = title;
  }

  /** The title that plays, told at each poll while it is on screen: without a mouse it slides once for each track. */
  function playing(el) {
    const title = el.textContent;
    if (played.get(el) === title || document.hidden || !el.clientWidth || !window.matchMedia('(hover: none)').matches) return;
    played.set(el, title);
    _start(el, null, TOUCH_WAIT, true);
  }

  document.addEventListener('pointerover', e => {
    if (e.pointerType === 'touch') return;
    const area = e.target.closest?.(AREAS) || null;
    if (area && now?.area === area && now.el.isConnected) return;
    if (now?.area) stop();  // the mouse left it
    const el = area?.querySelector('[data-slide]');
    if (!el || hidden(el) <= 1) return;
    if (motionOk()) _start(el, area, HOVER_WAIT, false);
    else el.title = el.textContent;
  });
  document.documentElement.addEventListener('pointerleave', () => { if (now?.area) stop(); });

  return { text, playing, stop };
})();

Acts.of('TrackTitles', TrackTitles, 'toggle');
