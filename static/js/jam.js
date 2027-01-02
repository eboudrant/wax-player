// ─────────────────────────────────────────────────────────────────
//  A JAM (server/jam.py, Settings > Experimental): friends add songs to what plays at home. Here the part of whoever is at home: the button in the
//  head of Up next that starts one, the line there while it runs, whose song each one is, and the window "Your jam" with the code for guests.
//  The code comes from /api/jam only, and is drawn while the window is open.
// ─────────────────────────────────────────────────────────────────
const Jam = (() => {
  const $ = id => document.getElementById(id);
  const MODAL = 'jam-modal';
  const LOOK = 3000;  // ms between two looks at the server, while something of the jam is in sight
  let can = '';       // as /api/status says: '' there can be none, 'can', 'runs'
  let now = null;     // the last answer of /api/jam; null: not asked yet
  let at = 0;         // when it came
  let items = null;   // the queue that is shown
  let shown = '';     // the code that is drawn
  let naming = false; // the name is being typed
  let timer = null;
  let asks = 0;       // an answer that is late is not for what was asked since

  const running = () => !!(can && now?.running);
  const _inSight = () => can && !document.hidden && (AppModal.getInstance(MODAL) || (queueIsOpen() && drawerTab === 'queue'));
  /** The device this page plays on: a jam is for one at home, not for a browser. */
  const _here = () => (WaxZone.get().startsWith('browser:') ? null : playerState?.renderer || null);
  const _elsewhere = () => (now.player && _here()?.udn !== now.player.udn ? now.player.name : '');

  /** Somebody's letter in their colour. The host has none of the guests' colours. */
  function _letter(p, cls = '') {
    return `<span class="person ${cls}" data-person="${esc(p.color || 'host')}" aria-hidden="true">${esc(p.letter)}</span>`;
  }
  /** A name as somebody typed it: it turns nothing around it, and is cut by its width. */
  const _around = (html, cls = '') => `<bdi class="jam-name ${cls}">${html}</bdi>`;
  const _name = (name, cls = '') => _around(esc(name), cls);
  /** Whoever looks started it: another person at home may have. */
  const _mine = () => !Profiles.several() || now.by === Profiles.me()?.id;
  const _title = () => say('jam.title', { name: now.name });

  // ── what the server says ─────────────────────────────────

  function seen(jam) {
    const before = can;
    can = jam || '';
    if (!can && now) {  // switched off: there is no answer any more to say that it ended
      const ran = now.running;
      now = null;
      if (AppModal.getInstance(MODAL)) _ended();
      if (ran && queueIsOpen() && drawerTab === 'queue') _loadQueue(true);
    }
    if (before !== can || can === 'runs' || running()) _look();  // for the badge, as often as the server is asked how it is
    draw();
  }

  function _take(answer) {
    const was = JSON.stringify([now?.running, now?.name, now?.guests?.map(g => [g.number, g.name]), now?.player]);
    now = answer;
    at = Date.now();
    draw();
    if (was !== JSON.stringify([now.running, now.name, now.guests?.map(g => [g.number, g.name]), now.player]) && queueIsOpen() && drawerTab === 'queue') _loadQueue(true);
    if (AppModal.getInstance(MODAL)) running() ? _fill() : _ended();
  }

  async function _look() {
    clearTimeout(timer);
    const mine = ++asks;
    if (!can || document.hidden) return;
    const answer = await apiGet('/api/jam', POLL_PATIENCE).catch(() => null);
    if (mine !== asks) return;
    if (answer) _take(answer);
    if (_inSight()) timer = setTimeout(_look, LOOK);
  }

  async function _tell(what, body = {}) {
    clearTimeout(timer);
    const mine = ++asks;  // what is on its way is from before
    try {
      const answer = await _filesPost(`/api/jam/${what}`, body);
      if (mine === asks) _take(answer);
      return true;
    } catch (e) {
      toast(e instanceof TypeError ? say('jam.no_answer') : e.message, 'error');  // TypeError: no answer at all
      return false;
    } finally {
      _look();
    }
  }

  // ── Up next ──────────────────────────────────────────────

  function queue(q) { items = q.items; }

  const _runsHere = () => running() && !_elsewhere() && !playerState?.external;  // the device's own music, or another server's, is nobody's here

  /** Whose song it is, "" when no jam runs here. */
  function mark(it) {
    if (!_runsHere()) return '';
    const other = it.guest ? '' : Profiles.byMark(it.by, now.by);  // somebody else at home
    if (other) return other;
    const who = it.guest ? now.guests.find(g => g.number === it.guest) : now;
    if (!who) return '<span class="person-by"></span>';  // who left while theirs plays
    return `<span class="person-by">${_letter(who, 'small')}<span class="sr-only">${sayHtml('jam.added_by', { name: who.name }, { name: v => _around(v) })}</span></span>`;
  }

  /** Whether a song can go up or down: past the next one of the house's. null: no jam runs here. */
  function steps(it) {
    if (!_runsHere() || !items) return null;
    if (it.guest) return [false, false];
    const own = items.filter(x => !x.guest && x.pos > (items.find(y => y.current)?.pos ?? -1));
    const i = own.findIndex(x => x.pos === it.pos);
    return [i > 0, i >= 0 && i < own.length - 1];
  }

  /** How many take part, on the button of Up next: every page at home shows that one runs. */
  function _badge() {
    const n = running() ? now.guests.length + 1 : 0;
    const title = n ? say('jam.up_next', { n }) : say('queue.up_next');
    for (const id of ['np-queue', 'npf-queue']) {
      const b = $(id);
      if (b.title === title) continue;
      b.title = title;
      b.setAttribute('aria-label', title);
      b.querySelector('.jam-badge')?.remove();
      if (n) b.insertAdjacentHTML('beforeend', `<span class="jam-badge" aria-hidden="true">${n}</span>`);
    }
    showPlayModes(playerState);  // repeat and shuffle rest
  }

  /** The head of the drawer: the button that starts one, or the line of the one that runs. And the button of Up next. */
  function draw() {
    if (can || $('np-queue').querySelector('.jam-badge')) _badge();
    const here = can && queueIsOpen() && drawerTab === 'queue';  // `can` first: this is asked while the page loads
    $('jam-start').classList.toggle('hidden', !(here && now && !now.running && _here()));
    const line = $('jam-line');
    line.classList.toggle('hidden', !(here && running()));
    if (here && running()) {
      const people = [now, ...now.guests], n = people.length, where = _elsewhere();
      const who = n > 1 ? esc(say('jam.people', { n })) : _mine() ? esc(say('jam.only_you')) : sayHtml('jam.only_name', { name: now.name }, { name: v => _around(v) });
      const html = `<span class="jam-letters">${people.slice(0, 5).map(p => _letter(p)).join('')}</span>
        <span class="jam-says">${esc(where ? say('jam.jam_on', { device: where }) : say('jam.jam'))} · ${who}</span><span class="jam-show">${esc(say('jam.show_code'))}</span>`;
      if (line.dataset.html !== html) line.innerHTML = line.dataset.html = html;  // only when it changed: a press and its release stay on one thing
    }
  }

  /** The drawer opened, closed, or shows something else. */
  function drawer() {
    draw();
    if (can) _look();
  }

  async function start() {
    const button = $('jam-start');
    if (button.disabled) return;
    button.disabled = true;  // a device may take seconds
    const begun = await _tell('start');
    button.disabled = false;
    if (begun) {
      $('jam-line').focus({ preventScroll: true });  // where the focus comes back to: the button is gone
      open();
    }
  }

  // ── the window ───────────────────────────────────────────

  function _modal() {
    if ($(MODAL)) return;
    const el = document.createElement('div');
    el.className = 'app-modal';
    el.id = MODAL;
    el.innerHTML = `
      <div class="app-modal-dialog jam-dialog">
        <div class="app-modal-content bg-surface rounded-xl overflow-y-auto p-5">
          <div class="flex items-center justify-between gap-3">
            <h3 class="font-headline font-bold text-2xl text-on-surface outline-none" tabindex="-1">${esc(say('jam.yours'))}</h3>
            <button data-dismiss="modal" class="detail-overlay-btn shrink-0" aria-label="${esc(say('common.close'))}"><i class="bi bi-x-lg text-sm"></i></button>
          </div>
          <div id="jam-called" class="jam-called"></div>
          <div class="jam-halves"><div>
          <div id="jam-code" class="mt-5"></div>
          <p id="jam-scan" class="text-lg font-semibold text-on-surface text-center mt-4 empty:hidden"></p>
          <p id="jam-minutes" class="text-sm text-on-surface-v text-center mt-1"></p>
          <div class="flex justify-center mt-3"><button class="btn-ghost-new" data-on-click="Jam.newCode()">${esc(say('jam.new_code'))}</button></div>
          <p class="text-sm text-on-surface-v text-center mt-5">${esc(say('jam.guests_about'))}</p>
          </div><div>
          <h4 class="jam-in">${esc(say('jam.who'))}</h4>
          <ul id="jam-people"></ul>
          <label class="jam-skip"><span>${esc(say('jam.may_skip'))}</span><input id="jam-may-skip" type="checkbox" role="switch" class="wx-switch" data-on-change="Jam.skip(this)"></label>
          <button class="btn-ghost-new btn-danger jam-end" data-on-click="Jam.end()">${esc(say('jam.end'))}</button>
          <p class="text-sm text-on-surface-v text-center mt-3">${esc(say('jam.ends_itself'))}</p>
          </div></div>
        </div>
      </div>`;
    document.body.appendChild(el);
    el.addEventListener('modal:hidden', () => {
      naming = false;
      shown = '';
      $('jam-code').innerHTML = '';
    });
  }

  function open() {
    if (!running()) return;
    _modal();
    AppModal.show(MODAL);
    _fill();
    _look();
  }

  function _fill() {
    if (!naming) _called();
    const left = now.code_seconds - (Date.now() - at) / 1000, address = left > 0 ? now.address : '';
    if (shown !== (address || 'none')) {
      shown = address || 'none';
      $('jam-code').innerHTML = address ? QR.svg(address, say('jam.code_about')) : '<div class="invite-square"><i class="bi bi-door-closed" aria-hidden="true"></i></div>';
      $('jam-scan').textContent = address ? say('jam.scan') : '';
    }
    const minutes = Math.ceil(left / 60);
    _say('jam-minutes', address ? minutes > 1 ? say('jam.minutes_left', { n: minutes }) : say('jam.last_minute') : say('jam.closed'));
    const html = `<li class="jam-person">${_letter(now)}${_mine() ? `<span class="flex-1 min-w-0">${esc(say('jam.you'))}</span>` : _name(now.name, 'flex-1 min-w-0')}<span class="jam-much">${esc(now.player?.name || '')}</span><span class="jam-no-x"></span></li>${
      now.guests.map(g => `<li class="jam-person">${_letter(g)}${_name(g.name, 'flex-1 min-w-0')}<span class="jam-much">${esc(g.added ? say('jam.added', { n: g.added }) : say('jam.just_joined'))}</span>
        <button class="track-action" data-guest="${g.number}" data-on-click="Jam.away(this.dataset.guest)" title="${esc(say('jam.remove'))}" aria-label="${esc(say('jam.remove_name', { name: g.name }))}"><i class="bi bi-x-lg" aria-hidden="true"></i></button></li>`).join('')}`;
    const list = $('jam-people');
    if (list.dataset.html !== html) {
      const at = list.contains(document.activeElement) ? document.activeElement.dataset.guest : '';
      list.innerHTML = list.dataset.html = html;
      if (at) (list.querySelector(`[data-guest="${at}"]`) || $(MODAL).querySelector('h3')).focus({ preventScroll: true });
    }
    $('jam-may-skip').checked = now.may_skip;
  }

  function _say(id, text) { if ($(id).textContent !== text) $(id).textContent = text; }

  function _ended() {
    AppModal.hide(MODAL);
    toast(say('jam.over'));
  }

  /** What guests see as its name, and the field to change it. */
  function _called() {
    const change = esc(say('jam.change_name'));
    const html = `<span>${sayHtml('jam.friends_see', { title: _title() }, { title: v => _around(v) })}</span><button class="track-action" data-on-click="Jam.rename()" title="${change}" aria-label="${change}"><i class="bi bi-pencil" aria-hidden="true"></i></button>`;
    const el = $('jam-called');
    if (el.dataset.html !== html) el.innerHTML = el.dataset.html = html;
  }

  function rename() {
    if (!running()) return;
    naming = true;
    const el = $('jam-called');
    el.dataset.html = '';
    el.innerHTML = `<input id="jam-name" class="jam-field" type="text" maxlength="20" autocomplete="off" spellcheck="false" aria-label="${esc(say('jam.your_name'))}" data-on-keydown="Jam.typed(event)">
      <button class="btn-primary-new" data-on-click="Jam.named()">${esc(say('common.save'))}</button>`;
    $('jam-name').value = now.name;
    $('jam-name').select();
  }

  function typed(e) {
    if (e.key === 'Enter') named();
    if (e.key !== 'Escape') return;
    e.stopPropagation();  // the window stays
    _namedNow();
  }

  /** The field goes, the pencil has the focus. */
  function _namedNow() {
    naming = false;
    if (!running()) return;
    _called();
    $('jam-called').querySelector('button').focus({ preventScroll: true });
  }

  async function named() {
    const name = $('jam-name').value.trim();
    if (running() && name && name !== now.name && !await _tell('name', { name })) return;
    _namedNow();
  }

  const newCode = () => _tell('code');

  async function skip(input) {
    if (!await _tell('skip', { on: input.checked })) input.checked = !!now?.may_skip;
  }

  function away(number) {
    const g = now?.guests.find(x => x.number === Number(number));
    if (g && confirm(say('jam.remove_ask', { name: g.name }))) _tell('away', { guest: g.number });
  }

  function end() {
    if (confirm(say('jam.end_ask'))) _tell('end');
  }

  document.addEventListener('visibilitychange', () => { if (!document.hidden) _look(); });

  return { seen, drawer, runsHere: _runsHere, queue, mark, steps, start, open, newCode, rename, typed, named, skip, away, end };
})();

Acts.of('Jam', Jam, 'start open newCode rename typed named skip away end');
