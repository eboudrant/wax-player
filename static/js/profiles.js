// ─────────────────────────────────────────────────────────────────
//  PROFILES: who listens in this browser (server/profiles.py). Each person has their own likes, history, statistics, incognito and
//  theme; the music, the tags and the queue are everyone's. With one profile nothing of this shows, but for its page in Settings.
//  This browser remembers who it is (WaxProfile, api.js) and is asked once, when there is a second person. Not a lock: anyone can choose
//  anyone, but for an admin once there is a PIN (admins.js).
// ─────────────────────────────────────────────────────────────────
const Profiles = (() => {
  const $ = id => document.getElementById(id);
  let list = [];      // [{ id, name, color }], from /api/status, by their place; everything of before belongs to "main"
  let asked = '';     // the choices last written in "Who is listening?"
  let shown = '';     // what the marks on the page were drawn from
  let answering = ''; // who the server's last status was about
  let choices = null; // GET /api/profiles: the colours, and who can be removed
  let naming = false; // the first person gets a name before there is a second, who comes next
  let opened = 0;  // dialogs so far: an answer that is late is not for the next one
  let editing = '';   // the profile being changed in the dialog, '' for a new one
  let lookedAt = 0;
  let drag = null;    // LineDrag: a line of Settings > Profiles that is held
  let late = null;    // GET /api/profiles, or the answer to a change, that came while a line was held
  let ordered = null; // the ids in the order chosen here, until the server has it
  let sure = null;    // ... and in the order it had last
  let ordering = false;
  let reads = 0;      // an answer that was asked before something changed here is not shown

  const several = () => list.length > 1;
  const find = id => list.find(p => p.id === id);
  /** Who everything of before belongs to, wherever it stands in the order. */
  const first = () => find('main');
  /** Who listens here: the one chosen, else the one the server answers for. */
  const me = () => find(WaxProfile.get()) || find(answering) || first() || null;

  /** A person as a round letter in their colour. `cls`: small, large. */
  function mark(p, cls = '') {
    const letter = [...String(p?.name || '?')][0].toUpperCase();
    return `<span class="person ${cls}" data-person="${esc(p?.color || 'sand')}" aria-hidden="true">${esc(letter)}</span>`;
  }

  /** The letter of who put a track in the queue, when it is somebody else. */
  /** `but`: who needs none, else who listens here. */
  function byMark(by, but = me()?.id) {
    const p = several() && by && by !== but ? find(by) : null;
    return p ? `<span class="person-by" title="Added by ${esc(p.name)}">${mark(p, 'small')}<span class="sr-only">Added by ${esc(p.name)}</span></span>` : '';
  }

  /** The history's first line: whose it is. */
  function historyHead() {
    const p = me();
    return several() && p ? `<div class="history-person">${mark(p, 'small')}<span>What ${esc(p.name)} listened to</span></div>` : '';
  }

  function _draw() {
    const b = $('profile-btn');
    const p = me();
    b.classList.toggle('hidden', !several() && !OUTSIDE);
    if (p) {
      b.innerHTML = mark(p);
      b.title = `${p.name} is listening here`;
      b.setAttribute('aria-label', `${p.name} is listening here. ${OUTSIDE ? 'Sign out' : 'Change who listens'}`);
    }
    if (queueIsOpen()) loadDrawerTab();
    if (currentView !== 'settings') return;
    if (Admins.ok()) renderSettingsPage();
    else Admins.renderNote(list, me());
  }

  /** With every status: who there is. Somebody new, another name, or the one chosen here is gone. */
  function seen(s) {
    if (!Array.isArray(s.profiles)) return;
    list = _inOrder(s.profiles);
    Admins.take(s.admin);
    answering = s.profile || '';
    const mine = WaxProfile.get();
    const gone = mine && !find(mine);
    if (gone) {
      WaxProfile.set('');
      _everythingAgain();
    }
    const now = JSON.stringify([list, WaxProfile.get()]);
    if (now !== shown) {
      shown = now;
      _draw();
    }
    if (several() && !WaxProfile.get()) ask();
    else if (!several()) AppModal.hide('profile-ask');
  }

  /** The player's state says who it is about: when that is not who was chosen here, the list is out of date. */
  function heard(s) {
    const mine = WaxProfile.get();
    if (!mine || !s.profile || s.profile === mine || Date.now() - lookedAt < 5000) return;
    lookedAt = Date.now();
    pollStatus();
  }

  // ── who is listening? ────────────────────────────────────

  function ask() {
    // a tablet on a stand only shows what plays; the first launch comes first
    if (NowPlaying.isStand() || !$('setup-wizard').classList.contains('hidden') || (AppModal.top() && AppModal.top() !== 'profile-ask')) return;
    const html = list.map(p => `<button type="button" class="person-choice" data-profile="${esc(p.id)}" data-on-click="Profiles.choose(this.dataset.profile)">${mark(p, 'large')}<span>${esc(p.name)}</span></button>`).join('');
    if (html !== asked) $('profile-ask-list').innerHTML = asked = html;  // only when it changed: each poll comes here, and the focus stays
    AppModal.show('profile-ask', { staticBackdrop: true, answer: true });
  }

  /** The PIN was not typed after all: who listens here is still to be said. */
  function askAgain() {
    if (several() && !WaxProfile.get()) ask();
  }

  function choose(id) {
    const p = find(id);
    if (!p) return;
    AppModal.hide('profile-ask');
    if (Admins.asks(p)) {
      Admins.enter(() => choose(id), `${p.name} is an admin. This browser remembers the PIN.`);
      return;
    }
    const before = me()?.id;
    WaxProfile.set(id);
    if (id === before && answering === id) {  // who it was already, only never said
      shown = JSON.stringify([list, id]);
      _draw();
      return;
    }
    toast(`${p.name} is listening here`, 'success');
    _everythingAgain();
  }

  /** Everything on the page is about somebody: read again for the one chosen now. The music goes on. */
  function _everythingAgain() {
    shown = '';
    appearanceChoices++;
    _playingAlbums.clear();
    Order.load();
    _albumsJson = '';  // a like changed the albums in place: the same answer as before must be drawn too
    _drawerAlbumId = null;
    for (const heart of ['np-heart', 'npf-heart']) delete $(heart).dataset.key;  // drawn anew also when the next one has not liked it either
    if (currentView !== 'album') { $('detail-body').innerHTML = ''; _currentAlbum = null; }  // gone back to, it would show the hearts of the one before
    _queueVersion = -1;
    Compare.otherPerson();
    Podcasts.again();  // first: the drawer below shows an episode's notes
    _hist.items = [];
    _hist.next = null;
    _hist.key = '';
    _tl.key = '';
    pollStatus();
    pollPlayer();
    if (likedOnly) loadLikedTracks().then(renderLibrary);
    loadAlbums().then(renderLibrary).catch(() => {});
    if ($('filter-input').value.trim()) searchTracks($('filter-input').value);
    if (queueIsOpen()) loadDrawerTab();
    if (currentView === 'stats') renderStats();
    if (currentView === 'settings') renderSettings();
    if (currentView === 'album') reloadAlbumPage();
    Playlists.again();
  }

  window.addEventListener('storage', e => { if (e.key === 'wp.profile') { AppModal.hide('profile-ask'); _everythingAgain(); } });  // chosen in another tab

  // ── outside (api.js OUTSIDE): one person, who signed in with Google ──

  let address = '';

  function signedIn() {
    apiGet('/auth/me').then(m => { address = m.address; }).catch(() => {});
  }

  async function signOut() {
    try {
      const r = await fetch('/auth/out', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: '{}' });
      if (!r.ok && r.status !== 401) throw new Error(String(r.status));
      location.replace('/auth/?why=out');
    } catch (e) {
      toast('Could not sign out: try again', 'error');
    }
  }

  /** The letter in the top bar: who listens, two taps to change. */
  function menu(el) {
    if (OUTSIDE) {
      PopMenu.toggle(el, 'profiles', () => [{ name: 'Sign out', icon: 'bi-box-arrow-right', says: address, run: signOut }]);
      return;
    }
    PopMenu.toggle(el, 'profiles', () => [
      ...list.map(p => ({ name: p.name, mark: mark(p, 'small'), on: p.id === me()?.id, run: () => { PopMenu.close(true); choose(p.id); } })),
      ...(Admins.ok() ? [{ line: true }, { name: 'Profiles…', icon: 'bi-people', run: () => { location.hash = '#settings/profiles'; } }] : []),
    ]);
  }

  // ── Settings > Profiles ──────────────────────────────────

  async function renderSettingsPage(quiet = false) {
    const mine = ++reads;
    try {
      const r = await apiGet('/api/profiles');
      if (mine === reads) _take(r);
    } catch (e) {
      if (mine === reads && quiet !== true) $('settings-profiles').innerHTML = '<p class="text-danger">Could not load the profiles.</p>';
    }
  }

  function _take(r) {
    reads++;
    if (drag?.on()) {  // its places are those of the lines that are drawn
      late = r;
      return;
    }
    choices = r;
    list = _inOrder(r.profiles.map(({ id, name, color, admin, place }) => ({ id, name, color, admin, place })));
    answering = r.profile;
    Admins.renderPin(me());
    _drawLines();
    $('profile-hint').classList.toggle('hidden', !(several() && first()?.name === 'Me'));
    Locked.set($('profile-add'), list.length >= r.most ? `There are ${r.most} profiles, and more are not possible. Remove one first.` : '');
  }

  function _drawLines() {
    const held = document.activeElement?.closest('.person-handle')?.closest('.person-line').dataset.profile;
    SettingsNav.summary('profiles', several() ? list.map(p => p.name).join(', ') : 'Only you');
    const here = me()?.id;
    $('settings-profiles').innerHTML = list.map(p => `
      <div class="person-line flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3" data-profile="${esc(p.id)}">
        ${mark(p)}
        <span class="flex-1 min-w-0">
          <span class="block text-sm text-on-surface truncate">${esc(p.name)}</span>
          <span class="block text-xs text-outline empty:hidden">${[several() && p.id === here && 'Listening here', (several() || Admins.pin()) && p.admin && 'Admin'].filter(Boolean).join(' · ')}</span>
        </span>
        ${several() && p.id !== here ? `<button class="btn-ghost-new" data-profile="${esc(p.id)}" data-on-click="Profiles.choose(this.dataset.profile)">Listen as</button>` : ''}
        <button class="track-action" data-profile="${esc(p.id)}" data-on-click="Profiles.edit(this.dataset.profile)" title="Edit" aria-label="Edit ${esc(p.name)}"><i class="bi bi-pencil"></i></button>
        ${several() ? `<button class="person-handle" title="${esc(say('common.move_how'))}" aria-label="Move ${esc(p.name)}" aria-haspopup="menu" aria-expanded="false"><i class="bi bi-grip-vertical"></i></button>` : ''}
      </div>`).join('');
    if (held) _handle(held)?.focus();
  }

  // ── their order: a line is dragged by its dots, or moved with the arrow keys while the dots have the focus. It is the server's, the same everywhere ──

  const _handle = id => document.querySelector(`.person-line[data-profile="${CSS.escape(id)}"] .person-handle`);

  /** By their place. As chosen here while the server is still being told: an answer that was on its way says the order of before. */
  function _inOrder(people) {
    const last = people.length + 1, at = p => (ordered ? ordered.indexOf(p.id) + 1 : p.place) || last;
    return [...people].sort((a, b) => at(a) - at(b));  // equal ones stay as they came
  }

  const _drawn = () => [..._lines.querySelectorAll('.person-line')].map(l => l.dataset.profile);

  function _move(from, to) {
    const ids = _drawn();  // the lines that were moved: there may be news of the list since they were drawn
    if (!ordered) sure = [...ids];
    ids.splice(to, 0, ...ids.splice(from, 1));
    ordered = ids;
    reads++;  // what was asked before this says the order of before
    if (late) _stayed();
    else {
      list = _inOrder(list);
      _drawLines();
    }
    _sendOrder();
  }

  /** The line is let go: what came meanwhile is shown now. */
  function _stayed() {
    const r = late;
    late = null;
    if (r) _take(r);
  }

  /** One after another: the last order is the one that stays. Not saved, the lines go back to the one that the server has. */
  async function _sendOrder() {
    if (ordering) return;
    ordering = true;
    let failed = false;
    try {
      let r, sent;
      do {
        sent = ordered;
        r = await _post('/api/profiles/order', { ids: sent }, 20000);
        sure = sent;
      } while (sent !== ordered);
      ordered = null;
      _take(r);
    } catch (e) {
      failed = true;
      drag.cancel();
      ordered = sure;
      list = _inOrder(list);
      ordered = null;
      _drawLines();
      PopMenu.undone();
      toast('Could not save the order', 'error');
    }
    ordering = false;
    if (failed) await renderSettingsPage(true);  // somebody may have come or gone
    pollStatus();
  }

  const _tellPlace = id => sayAgain('profile-say', `${find(id)?.name}, ${_drawn().indexOf(id) + 1} of ${_drawn().length}`);

  function _moveMenu(handle) {
    const id = handle.closest('.person-line').dataset.profile, at = () => _drawn().indexOf(id);
    MoveMenu(id, { title: find(id)?.name || '', place: () => [at(), _drawn().length], move: to => { _move(at(), to); _tellPlace(id); }, tell: () => _tellPlace(id), grip: () => _handle(id) });
  }

  const _lines = $('settings-profiles');
  if (_lines) {  // not in the component lab
    drag = LineDrag(_lines, { line: '.person-line', handle: '.person-handle', moved: _move, stayed: _stayed, tapped: _moveMenu });
    _lines.addEventListener('keydown', e => {
      const by = { ArrowUp: -1, ArrowDown: 1 }[e.key], handle = e.target.closest('.person-handle');
      if (!by || !handle) return;
      e.preventDefault();
      const id = handle.closest('.person-line').dataset.profile, ids = _drawn(), from = ids.indexOf(id), to = from + by;
      if (to < 0 || to >= ids.length) return;
      _move(from, to);
      _tellPlace(id);
      _handle(id)?.scrollIntoView({ block: 'nearest' });
    });
  }

  // ── a new one, or another name or colour ─────────────────

  function _field(id, label, value, placeholder = '') {
    return `<label class="block text-xs text-outline"><span class="block mb-1.5">${label}</span>
      <input id="${id}" class="set-field text-on-surface" type="text" maxlength="30" value="${esc(value)}" placeholder="${placeholder}" autocomplete="off" autocapitalize="words"></label>`;
  }

  async function edit(id = '') {
    if (!choices) await renderSettingsPage();
    if (!choices) return;
    // before the second person: "Me" would say nothing to them
    opened++;
    naming = !id && !several() && first()?.name === 'Me';
    _fill(naming ? first().id : id);
    AppModal.show('profile-modal');
    $('profile-name').focus();
  }

  /** The one admin there is: somebody else has to be one first. */
  const _onlyAdmin = p => !!p?.admin && !list.some(x => x.admin && x.id !== p.id);

  /** An admin or not: of use once there is a PIN, and with several people before it, since only an admin sets one. */
  function _adminField(p) {
    if (naming || !(Admins.pin() || (p && several()))) return '';
    const says = _onlyAdmin(p) ? 'The only one: make somebody else an admin first.'
      : Admins.pin() ? 'Can change every setting, with the PIN. No longer one? Change the PIN too.' : 'Can set the PIN. From then on, only admins change the settings.';
    return `<label class="flex items-start gap-3 text-sm text-on-surface"><input id="profile-admin" type="checkbox" class="mt-0.5 rounded bg-surface border-outline-v text-primary focus:ring-0 disabled:opacity-50" ${p?.admin ? 'checked' : ''} ${Locked.html(_onlyAdmin(p) && 'This is the only admin. Make somebody else an admin first.')}>
      <span>Admin <span class="block text-xs text-outline">${says}</span></span></label>`;
  }

  /** The dialog, for one person or for a new one. */
  function _fill(id) {
    editing = id;
    const p = find(id);
    const free = choices.colors.find(c => !list.some(x => x.color === c)) || choices.colors[0];
    $('profile-title').textContent = naming ? 'First, your own name' : p ? 'Edit profile' : 'New profile';
    $('profile-save').textContent = naming ? 'Next' : 'Save';
    $('profile-fields').innerHTML = `
      ${naming ? '<p class="text-sm text-on-surface-v">With two profiles, “Me” does not say who that is. The new one comes next.</p>' : ''}
      ${_field('profile-name', 'Name', p?.name === 'Me' ? '' : p?.name || '', p?.name === 'Me' && !naming ? 'Me' : '')}
      <div class="text-xs text-outline"><span id="profile-color-label" class="block mb-1.5">Colour</span>
        <div class="person-colors" role="radiogroup" aria-labelledby="profile-color-label">
          ${choices.colors.map(c => `<label class="person-color" data-person="${esc(c)}"><input type="radio" name="profile-color" value="${esc(c)}" aria-label="${esc(c)}" ${c === (p?.color || free) ? 'checked' : ''}></label>`).join('')}
        </div></div>
      ${_adminField(p)}`;
    $('profile-remove').classList.toggle('hidden', !choices.profiles.find(x => x.id === id)?.empty || _onlyAdmin(p));
    $('profile-error').textContent = '';
  }

  async function _post(path, body, patience = 0) {  // ms, 0: as long as it takes
    const signal = patience ? AbortSignal.timeout?.(patience) : undefined;
    const r = await fetch(path, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body), signal });
    const answer = await r.json();
    if (!r.ok) throw new Error(answer.error || 'Could not save');
    return answer;
  }

  /** `path` asked, and what came of it shown; what the server says is wrong is said in the dialog. */
  async function _save(what) {
    const save = $('profile-save');
    const mine = opened;
    save.disabled = true;
    try {
      _take(await what());
      if (mine !== opened) return false;
      if (!naming) AppModal.hide('profile-modal');
      pollStatus();
      return true;
    } catch (e) {
      if (mine !== opened) return false;
      const said = String(e.message || 'Could not save');
      $('profile-error').textContent = said[0].toUpperCase() + said.slice(1);
      return false;
    } finally {
      save.disabled = false;
    }
  }

  async function save() {
    const name = $('profile-name').value.trim();
    const color = document.querySelector('[name="profile-color"]:checked')?.value;
    if (naming) {
      if (!name) {
        $('profile-error').textContent = 'Your profile needs a name';
        return;
      }
      if (!await _save(() => _post(`/api/profiles/${editing}`, { name, color }))) return;
      naming = false;
      _fill('');
      $('profile-name').focus();
      return;
    }
    const box = $('profile-admin');
    const admin = box && box.checked !== box.defaultChecked ? { admin: box.checked } : {};  // only when touched: another page may have changed it meanwhile
    if (editing) {
      await _save(() => _post(`/api/profiles/${editing}`, { ...(name || find(editing)?.name !== 'Me' ? { name } : {}), color, ...admin }));  // still "Me": only the colour
      return;
    }
    // whoever makes the first other person is the one who was here: this browser is not asked
    if (!WaxProfile.get()) WaxProfile.set(me().id);
    const done = await _save(() => _post('/api/profiles', { name, color, ...admin }));
    if (done) toast(`${name} can now be chosen with the letter at the top`, 'success');
  }

  async function remove() {
    await _save(() => _post(`/api/profiles/${editing}/remove`, {}));
  }

  return { seen, heard, choose, askAgain, menu, mark, byMark, historyHead, renderSettings: renderSettingsPage, edit, save, remove, signedIn, several, me, list: () => list };
})();

Acts.of('Profiles', Profiles, 'choose edit menu remove save');
