// ─────────────────────────────────────────────────────────────────
//  OUTSIDE (Settings > Outside, server/signin.py, server/door.py): the port where everybody signs in with Google, who may come in and as whom,
//  and the browsers that are signed in. At home only, an admin's. The page is there only when the server has it (OUTSIDE=1, not finished yet).
// ─────────────────────────────────────────────────────────────────
const Outside = (() => {
  const $ = id => document.getElementById(id);
  const FIELD = 'bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3';
  let state = null;
  let setup = false;  // the name and the client again, over saved ones

  async function render() {
    try {
      state = await apiGet('/api/outside');
    } catch (e) {
      if (e.status === 404 || e.status === 403) state = null;  // this server has no such port, or this is not home
      else if (state) $('outside-settings').innerHTML = '<p class="text-danger text-sm">Could not load who comes in from outside.</p>';
      SettingsNav.has('outside', !!state);
      return;
    }
    SettingsNav.has('outside', true);
    _draw();
  }

  const _profiles = chosen => Profiles.list().map(p => `<option value="${esc(p.id)}" ${p.id === chosen ? 'selected' : ''}>${esc(p.name)}</option>`).join('');
  const _day = t => new Date(t * 1000).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' });

  function _draw() {
    const s = state;
    const ready = !!(s.host && s.client_id && s.has_secret);
    const form = !ready || setup;
    SettingsNav.summary('outside', !s.on ? 'closed' : s.open ? `open · ${_count(s.people.length, 'person').replace('persons', 'people')}` : 'could not be opened',
      s.on && !s.open ? '<span class="settings-badge">error</span>' : '');
    $('outside-settings').innerHTML = `
      <div id="outside-switch" class="bg-surface-low rounded-lg px-4 py-3 space-y-2">
        <label class="flex items-center gap-4">
          <i class="bi bi-door-open text-xl text-primary"></i>
          <span class="flex-1 text-sm text-on-surface">Let people in from outside
            <span class="block text-xs text-outline">${s.on ? 'Off closes it at once for everybody.' : ready ? `Opens port ${s.port}, where everybody signs in.` : 'First the name and Google below.'}</span></span>
          <input type="checkbox" class="w-5 h-5" ${s.on ? 'checked' : ''} ${ready || s.on ? '' : 'disabled'} onchange="Outside.turn(this)">
        </label>
        ${s.on && !s.open ? `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> Port ${s.port} could not be opened: another program may have it.</p>` : ''}
        ${s.pin ? '' : '<p class="text-xs text-amber">There is no admin PIN: anyone at home can put people on this list. Set one in Settings > Profiles.</p>'}
      </div>
      <div id="outside-people" class="bg-surface-low rounded-lg px-4 py-3">
        <p class="text-sm text-on-surface">Who may come in</p>
        <p class="text-xs text-outline mb-2">Nobody else does. Each Google account listens as one profile.</p>
        <ul>${s.people.map(p => `
          <li class="flex flex-wrap items-center gap-x-3 gap-y-2 py-2 border-t border-outline-v/20">
            <span class="flex-1 min-w-[11rem] text-sm text-on-surface break-all">${esc(p.address)}${p.came ? '' : '<span class="block text-xs text-outline">has not come in yet</span>'}</span>
            <select class="${FIELD} pr-8" aria-label="Profile of ${esc(p.address)}" data-address="${esc(p.address)}" onchange="Outside.put(this.dataset.address, this.value)">
              ${Profiles.list().some(x => x.id === p.profile) ? '' : '<option value="" selected>No profile: closed</option>'}${_profiles(p.profile)}</select>
            <button class="btn-ghost-new" data-address="${esc(p.address)}" onclick="Outside.away(this.dataset.address)">Remove</button>
          </li>`).join('')}</ul>
        <form class="flex flex-wrap items-center gap-2 pt-2 border-t border-outline-v/20" onsubmit="event.preventDefault(); Outside.add()">
          <input id="outside-address" type="email" required placeholder="Address of a Google account" aria-label="Address of a Google account" autocomplete="off" spellcheck="false" class="${FIELD} flex-1 min-w-[12rem]">
          <select id="outside-profile" aria-label="Listens as" class="${FIELD} pr-8">${_profiles('')}</select>
          <button class="btn-ghost-new" type="submit">Add</button>
        </form>
      </div>
      <div id="outside-browsers" class="bg-surface-low rounded-lg px-4 py-3">
        <p class="text-sm text-on-surface">Signed in now</p>
        ${s.browsers.length ? `<ul class="mt-2">${s.browsers.map(b => `
          <li class="flex flex-wrap items-center gap-x-3 gap-y-1 py-2 border-t border-outline-v/20">
            <span class="flex-1 min-w-[11rem] text-sm text-on-surface break-all">${esc(b.browser || 'A browser')}
              <span class="block text-xs text-outline">${esc(b.address)} · since ${_day(b.made)} · last used ${_day(b.used)}</span></span>
            <button class="btn-ghost-new" data-id="${esc(b.id)}" onclick="Outside.out(this.dataset.id)">Sign out</button>
          </li>`).join('')}</ul>` : '<p class="text-xs text-outline">Nobody.</p>'}
      </div>
      <div id="outside-setup" class="bg-surface-low rounded-lg px-4 py-3 space-y-3">
        <div class="flex flex-wrap items-center gap-3">
          <p class="flex-1 min-w-[11rem] text-sm text-on-surface">The name and Google
            ${ready ? `<span class="block text-xs text-outline break-all">${esc(s.host)}</span>` : ''}</p>
          ${form ? '' : '<button class="btn-ghost-new" onclick="Outside.again()">Change</button>'}
        </div>
        ${form ? `
        <form class="space-y-3" onsubmit="event.preventDefault(); Outside.save()">
          <label class="block text-xs text-outline">The name that leads here from outside
            <input id="outside-host" value="${esc(s.host)}" placeholder="music.example.com" autocomplete="off" autocapitalize="off" spellcheck="false" class="${FIELD} block w-full mt-1"></label>
          <label class="block text-xs text-outline">Client ID
            <input id="outside-client" value="${esc(s.client_id)}" placeholder="….apps.googleusercontent.com" autocomplete="off" autocapitalize="off" spellcheck="false" class="${FIELD} block w-full mt-1 font-mono"></label>
          <label class="block text-xs text-outline">Client secret
            <input id="outside-secret" type="password" placeholder="${s.has_secret ? 'kept, unless you type another one' : ''}" autocomplete="off" class="${FIELD} block w-full mt-1 font-mono"></label>
          <p class="text-xs text-outline">The secret stays on this server, and is never shown again or put in a backup.</p>
          <button class="btn-ghost-new" type="submit">Save</button>
        </form>` : `<p class="text-xs text-outline">The way back that Google asks for: <span class="font-mono text-on-surface break-all select-all">${esc(s.way_back)}</span></p>`}
      </div>`;
  }

  /** A change; the page then shows how things are now, also when it was refused. Whether it was done. */
  async function _tell(what, body, done = '') {
    try {
      state = await _filesPost(`/api/outside/${what}`, body);
      if (done) toast(done, 'success');
    } catch (e) {
      toast(e instanceof TypeError ? 'wax-player cannot be reached' : e.message, 'error');  // TypeError: no answer at all
      return false;
    }
    _draw();
    return true;
  }

  async function turn(box) {
    if (!await _tell('switch', { on: box.checked })) box.checked = !box.checked;
  }

  async function save() {
    if (await _tell('setup', { host: $('outside-host').value, client_id: $('outside-client').value, client_secret: $('outside-secret').value }, 'Saved')) {
      setup = false;
      _draw();
    }
  }

  async function put(address, profile) {
    if (!await _tell('people', { address, profile })) _draw();  // the choice before
  }

  function again() {
    setup = true;
    _draw();
    $('outside-host').focus();
  }

  const add = () => _tell('people', { address: $('outside-address').value, profile: $('outside-profile').value }, 'Added');
  const away = address => confirm(`Remove ${address}? They are signed out everywhere, at once. Their profile stays.`) && _tell('people/remove', { address });
  const out = id => _tell('browsers/remove', { id }, 'Signed out');

  return { render, turn, save, put, again, add, away, out };
})();
