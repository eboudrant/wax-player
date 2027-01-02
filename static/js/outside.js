// ─────────────────────────────────────────────────────────────────
//  WAX EVERYWHERE (Settings > Wax Everywhere, server/signin.py, server/door.py): the port where everybody signs in with Google, who may come in and as whom,
//  and the browsers that are signed in. At home only, an admin's, and only with an admin PIN.
// ─────────────────────────────────────────────────────────────────
const Outside = (() => {
  const $ = id => document.getElementById(id);
  const FIELD = 'bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3';
  const BOX = 'bg-surface-low rounded-lg px-4 py-3';
  const GROUP = 'font-label text-2xs uppercase tracking-[0.12em] font-bold text-primary-dim mt-6 mb-2';
  let state = null;
  let changing = false;  // the address and Google again, over saved ones
  let checking = false;  // the server looks where the address leads
  let adding = false;    // the form for one more person
  let file = null;       // Google's file was read: { problem } or { lines }, the addresses that Google leads back to

  async function render() {
    try {
      state = await apiGet('/api/outside');
    } catch (e) {
      if (e.status === 404 || e.status === 403) state = null;  // an older server or the demo, or this is not home
      else if (state) $('outside-settings').innerHTML = '<p class="text-danger text-sm">Could not load who comes in from outside.</p>';
      SettingsNav.has('outside', !!state);
      return;
    }
    SettingsNav.has('outside', true);
    _draw();
  }

  // ── its parts ────────────────────────────────────────────

  const _profiles = chosen => Profiles.list().map(p => `<option value="${esc(p.id)}" ${p.id === chosen ? 'selected' : ''}>${esc(p.name)}</option>`).join('');
  const _who = address => {
    const p = state.people.find(x => x.address === address);
    return Profiles.list().find(x => x.id === p?.profile)?.name || address;
  };

  function _when(t) {
    const d = new Date(t * 1000), now = new Date();
    if (d.toDateString() === now.toDateString()) return `today, ${d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' })}`;
    return `on ${d.toLocaleDateString(undefined, { day: 'numeric', month: 'long', year: d.getFullYear() === now.getFullYear() ? undefined : 'numeric' })}`;
  }

  const _step = (n, done) => `<span class="outside-step ${done ? 'done' : ''}">${done ? '<i class="bi bi-check-lg" aria-label="Done"></i>' : n}</span>`;

  /** Why it is closed, when nobody here turned it off. */
  const WHY = {
    pin: 'It closed by itself, because there was no admin PIN any more.',
    update: 'An update left it closed. The switch alone opens it now: turn it on if you want it open.',
  };
  const _why = () => (WHY[state.why] && !state.forbidden ? `<p id="outside-why" class="text-xs text-amber mt-2"><i class="bi bi-exclamation-triangle"></i> ${WHY[state.why]}</p>` : '');

  /** Without an admin PIN there is nothing else here (server/handler.py _door_state). */
  const _pinFirst = () => `
      <div id="outside-pin" class="${BOX}">
        <p class="text-sm text-on-surface">First, an admin PIN<span class="block text-xs text-outline mt-0.5">Whoever has it decides who comes in. Without one, that would be anybody at home, so this stays closed.</span></p>
        ${_why()}
        ${Profiles.me()?.admin === false ? '<p class="text-xs text-outline mt-3">Only an admin can set it: Settings > Profiles says who is one.</p>'
    : '<button class="btn-ghost-new mt-3" data-on-click="Admins.set()">Set an admin PIN</button>'}
      </div>`;

  function _switch(ready) {
    const s = state;
    const says = s.forbidden ? 'Closed. The project\'s file of this server forbids it, with OUTSIDE. Take that line away there first.'
      : s.on ? `At ${esc(s.host)}. Off: closed at once for everybody, music that plays there stops too.`
      : ready ? `Closed. On opens port ${s.port} of this server, where everybody signs in.` : 'Closed. The steps below come first.';
    return `
      <div id="outside-switch" class="${BOX}">
        <label class="flex items-center gap-4">
          <span class="flex-1 text-sm text-on-surface">Open to the outside<span class="block text-xs text-outline mt-0.5">${says}</span></span>
          <input type="checkbox" role="switch" class="wx-switch" ${s.on ? 'checked' : ''} ${Locked.html(s.on ? '' : s.forbidden ? 'The project file of this server forbids it. Take OUTSIDE away there first.' : ready ? '' : 'The steps below come first.')} data-on-change="Outside.turn(this)">
        </label>
        ${s.on && !s.open && !s.forbidden ? `<p class="text-xs text-danger mt-2"><i class="bi bi-exclamation-triangle"></i> Port ${s.port} could not be opened: another program may have it.</p>` : ''}
        ${s.on && s.open ? _leads() : ''}
        ${_why()}
      </div>`;
  }

  /** Where the address was seen to lead (server/outsidecheck.py). */
  function _seen() {
    const c = state.check, host = esc(state.host), phone = 'Check it with a phone, its Wi-Fi off.';
    if (checking) return `<i class="bi bi-hourglass-split mr-1"></i> Looking where ${host} leads.`;
    if (!c) return `<i class="bi bi-question-circle mr-1"></i> Where ${host} leads was not checked yet.`;
    const old = { [state.home_port]: `Port ${c.port} answers at ${host}. That is the port for home, without a sign-in: close it on your router now, then check again.`,
      80: `http://${host}, without the s of https, leads to port ${state.home_port}, the one for home, without a sign-in. Take that way away at your proxy or router now, then check again.` };
    const says = {
      home: old[c.port] || `${host} leads to port ${state.home_port}, the one for home, without a sign-in. Send it to port ${state.port} now, then check again.`,
      outside: `${host} leads to port ${state.port}, as it should. This was seen from home: check it once with a phone too, its Wi-Fi off.`,
      partly: c.port ? `Not all of it could be checked: ${host} leads to port ${state.port}, but something answers at its port ${c.port} too. On a phone, its Wi-Fi off, in a browser that was never at your address, http://${host}:${c.port} must not open.`
        : `Not all of it could be checked: one way to ${host} leads to port ${state.port}, another could not be looked at from here. ${phone}`,
      inside: `Could not be checked: here at home, ${host} leads straight into the house. From outside it may lead elsewhere. ${phone}`,
      other: `Could not be checked: something else answers at ${host} from here${c.status ? ` (${c.status})` : ''}. It may be your router's own page, or a proxy that does not reach port ${state.port}. ${phone}`,
      no_name: `Could not be checked: this server does not find the name ${host} yet. A new name can take an hour to be known at home, and may work elsewhere already: check again later. Is it spelled right?`,
    }[c.found] || `Could not be checked: nobody answers at ${host} from here. Many routers do not lead back to their own home. ${phone}`;
    const [tone, icon] = c.found === 'home' ? ['text-danger', 'bi-exclamation-triangle'] : c.found === 'outside' && c.trusted ? ['text-on-surface', 'bi-check-lg'] : ['text-amber', 'bi-question-circle'];
    return `<span class="${tone}"><i class="bi ${icon} mr-1"></i> ${says}${c.trusted ? '' : ' Browsers will not trust its certificate: look at your proxy.'}</span>
      <span class="block text-outline mt-0.5">Checked ${_when(c.at)}</span>`;
  }

  /** It stays in the page while the server looks: whoever types elsewhere on it goes on, and the answer is read aloud. */
  const _leads = () => `
      <div id="outside-check" class="flex flex-wrap items-center gap-x-3 gap-y-2 mt-3">
        <p id="outside-seen" class="flex-1 min-w-[12rem] text-xs text-outline" role="status">${_seen()}</p>
        <button class="btn-ghost-new" data-on-click="Outside.check()">Check the address</button>
      </div>`;

  const _addressForm = () => `
    <form class="flex flex-wrap items-end gap-2 mt-3" data-on-submit="event.preventDefault(); Outside.saveAddress(this)">
      <label class="flex-1 min-w-[12rem] text-xs text-outline">Address
        <input id="outside-host" value="${state.host ? `https://${esc(state.host)}` : ''}" placeholder="https://music.example.com" inputmode="url" autocomplete="off"
               autocapitalize="off" spellcheck="false" class="${FIELD} block w-full mt-1"></label>
      <button class="btn-ghost-new" type="submit">Save</button>
    </form>`;

  /** What Google's file said. Asked again each time the page is drawn: the address may be saved after the file was read. */
  function _fileSays() {
    if (!file) return '';
    if (file.problem) return `<span class="text-danger">${file.problem}</span>`;
    const then = 'Save, then delete the file from your downloads: the secret is in it.';
    if (!state.way_back) return `<span class="text-amber">Both are filled in. Save the address above too: then the file can be checked against it. ${then}</span>`;
    if (!file.lines.includes(state.way_back)) {
      return `<span class="text-amber">Both are filled in, but at Google the line above was missing when this file was made. Add it there as an Authorized redirect URI. The file stays good. ${then}</span>`;
    }
    return `<span class="text-on-surface"><i class="bi bi-check-lg"></i> Both are filled in, and Google has the line above. ${then}</span>`;
  }

  const _clientForm = () => `
    <form class="space-y-3 mt-3" data-on-submit="event.preventDefault(); Outside.saveClient(this)">
      <p class="text-xs text-outline">On <a class="text-primary underline" href="https://console.cloud.google.com/auth/clients" target="_blank" rel="noopener noreferrer">Google's page for sign-ins</a>,
        choose Create client, then Web application. The first time, Google asks for a project and a few details.</p>
      <div class="text-xs text-outline">Give Google this line, as an Authorized redirect URI
        ${state.way_back ? `<div class="flex items-center gap-2 mt-1"><span id="outside-way-back" class="flex-1 text-sm text-on-surface break-all select-all">${esc(state.way_back)}</span>
          <button type="button" class="btn-ghost-new" aria-label="Copy the line for Google" data-on-click="Outside.copy()"><i class="bi bi-clipboard"></i></button></div>`
    : '<span class="block mt-1">It is shown here once the address is saved.</span>'}</div>
      <div class="flex flex-wrap items-center gap-x-3 gap-y-2">
        <button type="button" class="btn-ghost-new" data-on-click="pressFileField(this)"><i class="bi bi-filetype-json"></i> Choose Google's JSON file</button>
        <span class="flex-1 min-w-[12rem] text-xs text-outline">Or paste its text into either field below.</span>
        <input id="outside-file" type="file" class="hidden" accept=".json,application/json" aria-label="Google's JSON file" data-on-change="Outside.choose(this)">
      </div>
      <p id="outside-file-says" class="text-xs" role="status">${_fileSays()}</p>
      <label class="block text-xs text-outline">Client ID, from Google
        <input id="outside-client" value="${esc(state.client_id)}" placeholder="Paste it here" autocomplete="off" autocapitalize="off" spellcheck="false" class="${FIELD} block w-full mt-1"
               data-on-paste="Outside.paste(event)" data-on-input="Outside.typed()"></label>
      <label class="block text-xs text-outline">Client secret, from Google
        <input id="outside-secret" type="password" placeholder="${state.has_secret ? 'Saved. Paste another one to replace it.' : 'Paste it here. It is not shown again.'}" autocomplete="off"
               class="${FIELD} block w-full mt-1" data-on-paste="Outside.paste(event)" data-on-input="Outside.typed()"></label>
      <button class="btn-ghost-new" type="submit">Save</button>
    </form>`;

  const SHARED = '<p class="basis-full text-xs text-outline mt-1">People with the same profile share its likes, history and playlists.</p>';

  const _addForm = first => (adding ? `
    <form id="outside-add" class="flex flex-wrap items-center gap-2 mt-3" data-on-submit="event.preventDefault(); Outside.add(this)">
      <input id="outside-address" type="email" required placeholder="E-mail address at Google" aria-label="E-mail address at Google" autocomplete="off" spellcheck="false"
             class="${FIELD} flex-1 min-w-[12rem]">
      <select id="outside-profile" aria-label="Listens as" class="${FIELD} pr-8">${_profiles(first ? Profiles.me()?.id : '')}</select>
      <button class="btn-ghost-new" type="submit">Add</button>${SHARED}
    </form>` : `<button id="outside-add" class="btn-ghost-new mt-3" data-on-click="Outside.more()"><i class="bi bi-plus-lg"></i> ${first ? 'Add yourself' : 'Add a person'}</button>`);

  function _people() {
    return `<ul class="divide-y divide-outline-v/20">${state.people.map(p => {
      const gone = !Profiles.list().some(x => x.id === p.profile);
      const n = state.browsers.filter(b => b.address === p.address).length + _devices().filter(d => d.person === p.address && !d.unused).length;
      const says = gone ? '<span class="text-amber">The profile is gone: choose another one, nobody gets in without.</span>'
        : n ? `Signed in on ${_count(n, 'device')}.` : p.came ? 'Signed in nowhere now.' : 'Has not signed in yet.';
      return `
      <li class="flex flex-wrap items-center gap-x-3 gap-y-2 py-3 first:pt-0 last:pb-0">
        <span class="basis-full sm:flex-1 sm:basis-0 min-w-0 text-sm text-on-surface break-all">${esc(p.address)}<span class="block text-xs text-outline mt-0.5">${says}</span></span>
        <select class="${FIELD} pr-8" aria-label="Profile of ${esc(p.address)}" data-address="${esc(p.address)}" data-on-change="Outside.put(this.dataset.address, this.value)">
          ${gone ? '<option value="" selected>No profile</option>' : ''}${_profiles(p.profile)}</select>
        <button class="btn-ghost-new btn-danger" aria-label="Remove ${esc(p.address)}" data-address="${esc(p.address)}" data-on-click="Outside.away(this.dataset.address)">Remove</button>
      </li>`;
    }).join('')}</ul>${!adding && new Set(state.people.map(p => p.profile)).size < state.people.length ? SHARED : ''}`;
  }

  // an older server has no devices
  const _devices = () => state.devices || [];
  const _listed = () => state.browsers.length + _devices().length;
  const _signedIn = () => _listed() - _devices().filter(d => d.waits || d.unused).length;
  const day = at => new Date(at * 1000).toLocaleDateString([], { day: 'numeric', month: 'long' });

  /** What it says itself, else whose it is. */
  const deviceName = (d, p) => (p && (d.name || 'A device') === 'A device' ? `${p.name}’s device` : d.name);

  /** With an invitation, or (`person`) let in from outside by somebody on the list. That one is on top until an admin has seen it. */
  function _device(d) {
    const p = Profiles.list().find(x => x.id === d.profile);
    if (d.unused) return { ...d, icon: d.person ? 'bi-person-check' : 'bi-qr-code', name: deviceName(d, p), says: `${p ? `${esc(p.name)}. ` : ''}Not used outside for 90 days: it does not get in there any more.` };
    if (d.person) return { ...d, icon: 'bi-person-check', name: deviceName(d, p),
      says: `${d.new ? '<span class="text-amber">New.</span> ' : ''}Let in from outside by ${esc(_who(d.person))}, ${day(d.made)}${d.used > d.made ? `. Last used ${_when(d.used)}` : ''}` };
    return { ...d, icon: 'bi-qr-code', name: deviceName(d, p),
      says: p ? `${esc(p.name)}. ${d.waits ? `Waits for its first time outside, until ${day(d.waits)}` : d.used > d.made ? `Last used ${_when(d.used)}` : `Invited ${_when(d.made)}`}` : '<span class="text-amber">The profile is gone: it does not get in.</span>' };
  }

  /** Browsers and devices together, the last used first. */
  function _list() {
    const all = [..._devices().map(d => ({ ..._device(d), out: 'Outside.takeOut(this.dataset.id)', label: 'Remove' })),
      ...state.browsers.map(b => ({ ...b, icon: DeviceKinds.icon(DeviceKinds.named(b.browser || '')), name: b.browser || 'A browser', says: `${esc(_who(b.address))}. Last used ${_when(b.used)}`, out: 'Outside.out(this.dataset.id)', label: 'Sign out' }))];
    return `<ul class="divide-y divide-outline-v/20">${all.sort((a, b) => !!b.new - !!a.new || b.used - a.used).map(x => `
      <li class="flex ${x.new ? 'flex-wrap sm:flex-nowrap' : ''} items-center gap-3 py-3 first:pt-0 last:pb-0">
        <i class="bi ${x.icon} text-xl text-primary"></i>
        <span class="flex-1 ${x.new ? 'min-w-[12rem]' : 'min-w-0'} text-sm text-on-surface break-words">${esc(x.name)}
          <span class="block text-xs text-outline mt-0.5">${x.says}</span></span>
        <span class="flex gap-3 ml-auto">
          ${x.new ? `<button class="btn-ghost-new" aria-label="Seen: ${esc(x.name)}" data-id="${esc(x.id)}" data-on-click="Outside.seen(this.dataset.id)">Seen</button>` : ''}
          <button class="btn-ghost-new btn-danger" aria-label="${x.label} ${esc(x.name)}" data-id="${esc(x.id)}" data-on-click="${x.out}">Remove</button>
        </span>
      </li>`).join('')}</ul>`;
  }

  /** Who was not used outside for so long, the server says that. An older one says nothing. */
  const _idle = () => [..._devices().map(d => ({ ..._device(d), used: d.used, made: d.made })), ...state.browsers.map(b => ({ ...b, name: b.browser || 'A browser' }))]
    .filter(x => x.idle).sort((a, b) => b.used - a.used);

  function _idleLine() {
    const idle = _idle(), one = idle.length === 1;
    if (!idle.length) return '';
    return `<div id="outside-idle" class="${BOX} flex items-center gap-3 mb-2">
        <i class="bi bi-clock-history text-xl text-primary"></i>
        <p class="flex-1 min-w-0 text-sm text-on-surface break-words">${one ? esc(idle[0].name) : `${idle.length} of these`} ${one ? 'was' : 'were'} not used away from home for 30 days or more.</p>
        <button class="btn-ghost-new" data-on-click="Outside.cleanUp()">${one ? 'Remove it' : 'Remove them'}…</button>
      </div>`;
  }

  /** An invitation needs the open port: a device that scans it comes in there. Shown once a client that can scan was here, or a device is in: to
   * others it would be a button for nothing. The hidden one tells "Find a setting" so. */
  function _invite() {
    if (!state.client && !_devices().length) return '<span id="outside-invite" class="hidden"></span>';
    const open = state.on && state.open;
    return `<button id="outside-invite" class="btn-ghost-new mt-3" ${open ? 'aria-describedby="outside-invite-says"' : Locked.html('Turn on “Open to the outside” first.')} data-on-click="Invite.open()"><i class="bi bi-qr-code"></i> Invite a device</button>
      <p id="outside-invite-says" class="basis-full text-xs text-outline mt-1">${open ? 'A person signs in with Google, in a browser. An invited device needs no account.'
    : 'Turn on “Open to the outside” first: an invitation needs it.'}</p>`;
  }

  /** Before it is set up: what to do, in order. */
  function _steps(address, client, people) {
    const step = (id, n, done, title, says, more) => `
      <div ${id ? `id="${id}"` : ''} class="${BOX} flex items-start gap-3">
        ${_step(n, done)}
        <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">${title}</p><p class="text-xs text-outline mt-0.5">${says}</p>${more}</div>
      </div>`;
    return `<div class="space-y-2 mt-5">
      ${step('outside-setup', 1, address, 'The address for outside', 'A name of your own that leads to your home. It begins with https.', _addressForm())}
      ${step('', 2, client, 'Google', 'Make a sign-in for this server at Google.', _clientForm())}
      ${step('outside-people', 3, people, 'Who may come in', 'Add yourself: the e-mail address of your Google account, and your profile. Without a list nobody gets in.',
    (people ? `<div class="mt-3">${_people()}</div>` : '') + _addForm(!people))}
      ${step('', 4, false, 'Your router and proxy', `Send the address to port ${state.port} of this server. Never to ${location.port || 'the one you use at home'}: that is the door for home, without a sign-in. If something leads there from before, take it away first.`, '')}
    </div>`;
  }

  /** Who is in. Also while the set-up is not whole (nobody on the list any more, say): whatever is left can be removed. */
  const _in = () => `
    <p class="${GROUP}">Signed in now</p>
    ${_idleLine()}
    <div id="outside-browsers">
      <div class="${BOX}">${_listed() ? _list() : '<p class="text-sm text-outline">Nobody.</p>'}</div>
      ${_listed() ? `<p class="text-xs text-outline mt-2">Something here that nobody knows? Remove it${state.browsers.length ? ', then look at your Google account too' : ''}.</p>` : ''}
      ${state.devices && _listed() > 1 ? '<button id="outside-all" class="btn-ghost-new btn-danger mt-3" data-on-click="Outside.allOut()">Remove all</button>' : ''}
    </div>`;

  /** Its line in the list: what it is for, as the name does not say so, and how it is. Beside a badge there is room for how it is alone. */
  const _summary = (now, badge = '') => SettingsNav.summary('outside', badge ? now : `Listen away from home · ${now[0].toLowerCase()}${now.slice(1)}`, badge);

  function _draw(saved = null) {
    const s = state;
    if (!s.pin) {
      _summary('Closed');
      $('outside-settings').innerHTML = _pinFirst() + '<span id="outside-invite" class="hidden"></span>';
      return;
    }
    const address = !!s.host, client = !!(s.client_id && s.has_secret), people = s.people.length > 0;
    const ready = address && client && people;
    _summary(!s.on || s.forbidden ? 'Closed' : s.open ? `Open, ${_signedIn()} signed in` : 'Could not be opened',
      s.on && !s.open && !s.forbidden ? '<span class="settings-badge">error</span>' : _devices().some(d => d.new) ? '<span class="settings-badge">new device</span>' : '');
    // what is being typed elsewhere on the page stays
    const typed = [...$('outside-settings').querySelectorAll('input:not([type=checkbox])')].filter(i => i.value !== i.defaultValue && !saved?.contains(i)).map(i => [i.id, i.value]);
    const profile = $('outside-profile')?.value;
    $('outside-settings').innerHTML = _switch(ready) + (!ready && !s.on ? `${_steps(address, client, people)}${_listed() ? _in() : ''}<span id="outside-invite" class="hidden"></span>` : `
      <p class="${GROUP}">Who may come in</p>
      <div id="outside-people">
        <div class="${BOX}">${people ? _people() : '<p class="text-sm text-outline">Nobody.</p>'}</div>
        <div class="flex flex-wrap items-center gap-x-2">${adding ? `<div class="basis-full">${_addForm(false)}</div>` : _addForm(false)}${_invite()}</div>
      </div>
      ${_in()}
      <p class="${GROUP}">Set-up</p>
      <div id="outside-setup" class="${BOX}">
        <div class="flex items-center gap-3">
          <p class="flex-1 min-w-0 text-sm text-on-surface">Address and Google<span class="block text-xs text-outline mt-0.5 break-words">${esc(s.host)}. The client secret is saved and never shown.</span></p>
          <button class="btn-ghost-new" aria-expanded="${changing}" data-on-click="Outside.change()">${changing ? 'Close' : 'Change'}</button>
        </div>
        ${changing ? _addressForm() + _clientForm() : ''}
      </div>`);
    for (const [id, value] of typed) if ($(id)) $(id).value = value;
    if (profile && $('outside-profile')) $('outside-profile').value = profile;
  }

  // ── what is done here ────────────────────────────────────

  /** A change, then the page as things are now. Whether it was done. `form`: where it was typed. */
  async function _tell(what, body, done = '', form = null) {
    try {
      state = await _filesPost(`/api/outside/${what}`, body);
    } catch (e) {
      toast(ownWords(e), 'error');
      return false;
    }
    if (done) toast(done, 'success');
    _draw(form);
    return true;
  }

  async function turn(box) {
    const on = box.checked;
    if (!await _tell('switch', { on })) box.checked = !on;
    else if (state.on && state.open) await check();
  }

  /** The server asks its own address: some seconds, when nobody answers. */
  async function check() {
    if (checking) return;
    const show = () => { if (state && $('outside-seen')) $('outside-seen').innerHTML = _seen(); };
    checking = true;
    show();
    try {
      const { check: found } = await _filesPost('/api/outside/check', {});
      if (state) state.check = found;  // another state than before, when something else was changed meanwhile
    } catch (e) {
      toast(ownWords(e), 'error');
    } finally {
      checking = false;
      show();
    }
  }

  async function add(form) {
    const address = $('outside-address').value, profile = $('outside-profile').value;
    adding = false;
    if (!await _tell('people', { address, profile }, 'Added', form)) adding = true;
  }

  /** Another profile for somebody who is on the list; a new one comes from the form (add). */
  async function put(address, profile) {
    if (!state?.people?.some(p => p.address === address)) return;
    if (!await _tell('people', { address, profile })) _draw();  // the choice before
  }

  function more() {
    adding = true;
    _draw();
    $('outside-address').focus();
  }

  function change() {
    changing = !changing;
    file = null;
    _draw();
  }

  async function copy() {
    if (await copyText(state.way_back)) toast('Copied', 'success');
    else {
      getSelection().selectAllChildren($('outside-way-back'));
      toast('Selected: copy it');
    }
  }

  // ── Google's JSON file: read in this page, and only its two values are sent, with Save ──

  function _read(text) {
    let made = null;
    try { made = JSON.parse(text); } catch (e) { /* not even JSON */ }
    const web = made?.web;
    if (web?.client_id && web.client_secret) {
      $('outside-client').value = web.client_id;
      $('outside-secret').value = web.client_secret;
      file = { lines: [].concat(web.redirect_uris || []) };
    } else {
      file = { problem: web?.client_id ? 'This file has no secret in it. At Google, open the client, choose Add secret, and download the file right then: later it is not in it.'
        : made?.installed ? 'This sign-in is of another type. Make one at Google with the type Web application.'
          : 'This is not the file that Google gives for a sign-in. Its name begins with client_secret.' };
    }
    $('outside-file-says').innerHTML = _fileSays();
  }

  async function _open(chosen) {
    const text = chosen.size < 20000 ? await chosen.text().catch(() => '') : '';  // Google's has some hundred bytes
    if ($('outside-client')) _read(text);
  }

  function choose(input) {
    const chosen = input.files[0];
    input.value = '';  // the same file can be chosen again
    if (chosen) _open(chosen);
  }

  /** The text of the file in either field. Anything else is pasted as always. */
  function paste(e) {
    const text = e.clipboardData.getData('text').trim();
    if (!text.startsWith('{')) return;
    e.preventDefault();
    _read(text);
  }

  /** A file dropped anywhere on this page of the settings: the browser would open it, the secret in full view. */
  function drop(e) {
    if (!e.dataTransfer.types.includes('Files')) return;
    e.preventDefault();
    if (e.type !== 'drop' || !e.dataTransfer.files[0]) return;
    if ($('outside-client')) _open(e.dataTransfer.files[0]);
    else toast('It is set up already. To use another file, press Change first');
  }

  function typed() {
    file = null;
    $('outside-file-says').innerHTML = '';
  }

  function out(id) {
    const b = state.browsers.find(x => x.id === id);
    if (b && confirm(`Sign out ${b.browser || 'this browser'}? ${_who(b.address)} can sign in again.${_letIn(b.address)}`)) _tell('browsers/remove', { id });
  }

  /** A browser that was lost may have let a device in: that one has its own way in. */
  const _letIn = address => (_devices().some(d => d.person === address) ? ' A device that they let in stays: remove it too if you do not know it.' : '');

  /** Whether it was removed. */
  async function removeDevice(id, name, person = '') {
    const back = person ? `${_who(person)} can let it in again. To keep them out, remove ${person} from the list.` : 'To come back it needs a new invitation.';
    return confirm(`Remove ${name}? ${back}`) && _tell('device', { id, remove: true });
  }

  function takeOut(id) {
    const d = _devices().find(x => x.id === id);
    if (d) removeDevice(id, _device(d).name, d.person);
  }

  /** The admin sees which ones, and since when. The server looks once more whether they are. */
  async function cleanUp() {
    const idle = _idle(), shown = idle.slice(0, 12), more = idle.length - shown.length;
    if (!idle.length) return;
    const lines = shown.map(x => `${x.name}: ${x.used > x.made ? 'last used' : 'came in'} ${_when(x.used)}`).concat(more ? [`and ${more} more, all before that`] : []);
    const back = [idle.some(x => x.icon === 'bi-qr-code') && 'An invited device needs a new invitation to listen away from home again.', idle.some(x => x.icon !== 'bi-qr-code') && 'People can sign in again.'];
    if (!confirm(`Remove ${idle.length === 1 ? 'this one' : `these ${idle.length}`}? Use at home is not counted.\n\n${lines.join('\n')}\n\n${back.filter(Boolean).join(' ')}`)) return;
    if (!await _tell('idle/remove', { ids: idle.map(x => x.id) })) return;
    const left = new Set([..._devices(), ...state.browsers].map(x => x.id)), n = idle.filter(x => !left.has(x.id)).length;
    toast(n ? `Removed ${n}` : 'Nothing was removed: used again meanwhile', n ? 'success' : '');
  }

  const seen = id => _tell('device', { id, seen: true });

  const allOut = () => confirm(`Remove all ${_listed()}? They are signed out at once. ${_devices().some(d => !d.person) ? 'People can sign in again, invited devices need a new invitation.' : 'They can sign in again.'}`) && _tell('browsers/remove', { all: true });

  const saveAddress = form => _tell('address', { host: $('outside-host').value }, 'Saved', form);
  async function saveClient(form) {
    const was = file;
    file = null;  // the page is drawn again when it is saved
    if (!await _tell('client', { client_id: $('outside-client').value, client_secret: $('outside-secret').value },
      was?.lines ? 'Saved. Now delete Google\'s file from your downloads' : 'Saved', form)) file = was;
  }
  /** Devices were invited for a profile, not for an address: they stay, and that is said. */
  function away(address) {
    const p = Profiles.list().find(x => x.id === state.people.find(x => x.address === address)?.profile);
    const n = p ? _devices().filter(d => d.profile === p.id && !d.person && !d.unused).length : 0;
    const stay = n ? ` ${_count(n, 'invited device')} still ${n > 1 ? 'listen' : 'listens'} as ${p.name}: remove ${n > 1 ? 'them' : 'it'} too, under Signed in now.` : '';
    return confirm(`Remove ${address}? They are signed out everywhere at once.${stay}`) && _tell('people/remove', { address });
  }

  return { render, turn, check, saveAddress, saveClient, add, put, more, change, copy, choose, paste, drop, typed, away, out, takeOut, cleanUp, seen, allOut, removeDevice, deviceName, day };
})();

Acts.of('Outside', Outside, 'add allOut away change check choose cleanUp copy drop more out paste put saveAddress saveClient seen takeOut turn typed');
