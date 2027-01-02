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
      else if (state) $('outside-settings').innerHTML = `<p class="text-danger text-sm">${esc(say('outside.not_loaded'))}</p>`;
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
    if (d.toDateString() === now.toDateString()) return say('outside.today', { time: Texts.date(d, 'time') });
    return say('outside.on_day', { day: Texts.date(d, d.getFullYear() === now.getFullYear() ? 'day_month' : 'day_month_year') });
  }

  const _step = (n, done) => `<span class="outside-step ${done ? 'done' : ''}">${done ? `<i class="bi bi-check-lg" aria-label="${esc(say('common.done'))}"></i>` : n}</span>`;

  /** Why it is closed, when nobody here turned it off. */
  const WHY = {
    pin: 'outside.why_pin',
    update: 'outside.why_update',
  };
  const _why = () => (WHY[state.why] && !state.forbidden ? `<p id="outside-why" class="text-xs text-amber mt-2"><i class="bi bi-exclamation-triangle"></i> ${esc(say(WHY[state.why]))}</p>` : '');

  /** Without an admin PIN there is nothing else here (server/handler.py _door_state). */
  const _pinFirst = () => `
      <div id="outside-pin" class="${BOX}">
        <p class="text-sm text-on-surface">${esc(say('outside.pin_first'))}<span class="block text-xs text-outline mt-0.5">${esc(say('outside.pin_about'))}</span></p>
        ${_why()}
        ${Profiles.me()?.admin === false ? `<p class="text-xs text-outline mt-3">${esc(say('outside.pin_admin'))}</p>`
    : `<button class="btn-ghost-new mt-3" data-on-click="Admins.set()">${esc(say('outside.pin_set'))}</button>`}
      </div>`;

  function _switch(ready) {
    const s = state;
    const says = s.forbidden ? say('outside.forbidden')
      : s.on ? say('outside.is_on', { host: s.host })
      : ready ? say('outside.is_ready', { port: String(s.port) }) : say('outside.is_not_ready');
    return `
      <div id="outside-switch" class="${BOX}">
        <label class="flex items-center gap-4">
          <span class="flex-1 text-sm text-on-surface">${esc(say('outside.switch'))}<span class="block text-xs text-outline mt-0.5">${esc(says)}</span></span>
          <input type="checkbox" role="switch" class="wx-switch" ${s.on ? 'checked' : ''} ${Locked.html(s.on ? '' : s.forbidden ? say('outside.locked_forbidden') : ready ? '' : say('outside.locked_steps'))} data-on-change="Outside.turn(this)">
        </label>
        ${s.on && !s.open && !s.forbidden ? `<p class="text-xs text-danger mt-2"><i class="bi bi-exclamation-triangle"></i> ${esc(say('outside.port_taken', { port: String(s.port) }))}</p>` : ''}
        ${s.on && s.open ? _leads() : ''}
        ${_why()}
      </div>`;
  }

  /** Where the address was seen to lead (server/outsidecheck.py). */
  function _seen() {
    const c = state.check, { host } = state, phone = () => ` ${say('outside.with_phone')}`;
    if (checking) return `<i class="bi bi-hourglass-split mr-1"></i> ${esc(say('outside.checking', { host }))}`;
    if (!c) return `<i class="bi bi-question-circle mr-1"></i> ${esc(say('outside.not_checked', { host }))}`;
    const v = { host, port: String(state.port), home: String(state.home_port) };  // a port is a name, not a number: no comma in it
    const found = {
      home: () => (c.port === 80 ? say('outside.found_http', v) : c.port === state.home_port ? say('outside.found_home_port', { host, port: v.home }) : say('outside.found_home', v)),
      outside: () => say('outside.found_outside', v),
      partly: () => (c.port ? say('outside.found_partly_port', { ...v, other: String(c.port) }) : say('outside.found_partly', v) + phone()),
      inside: () => say('outside.found_inside', v) + phone(),
      other: () => (c.status ? say('outside.found_other_status', { ...v, status: String(c.status) }) : say('outside.found_other', v)) + phone(),
      no_name: () => say('outside.found_no_name', v),
    }[c.found];
    const says = found ? found() : say('outside.found_nobody', v) + phone();
    const [tone, icon] = c.found === 'home' ? ['text-danger', 'bi-exclamation-triangle'] : c.found === 'outside' && c.trusted ? ['text-on-surface', 'bi-check-lg'] : ['text-amber', 'bi-question-circle'];
    return `<span class="${tone}"><i class="bi ${icon} mr-1"></i> ${esc(says)}${c.trusted ? '' : ` ${esc(say('outside.not_trusted'))}`}</span>
      <span class="block text-outline mt-0.5">${esc(say('outside.checked', { when: _when(c.at) }))}</span>`;
  }

  /** It stays in the page while the server looks: whoever types elsewhere on it goes on, and the answer is read aloud. */
  const _leads = () => `
      <div id="outside-check" class="flex flex-wrap items-center gap-x-3 gap-y-2 mt-3">
        <p id="outside-seen" class="flex-1 min-w-[12rem] text-xs text-outline" role="status">${_seen()}</p>
        <button class="btn-ghost-new" data-on-click="Outside.check()">${esc(say('outside.check'))}</button>
      </div>`;

  const _addressForm = () => `
    <form class="flex flex-wrap items-end gap-2 mt-3" data-on-submit="event.preventDefault(); Outside.saveAddress(this)">
      <label class="flex-1 min-w-[12rem] text-xs text-outline">${esc(say('outside.address'))}
        <input id="outside-host" value="${state.host ? `https://${esc(state.host)}` : ''}" placeholder="https://music.example.com" inputmode="url" autocomplete="off"
               autocapitalize="off" spellcheck="false" class="${FIELD} block w-full mt-1"></label>
      <button class="btn-ghost-new" type="submit">${esc(say('common.save'))}</button>
    </form>`;

  /** What Google's file said. Asked again each time the page is drawn: the address may be saved after the file was read. */
  function _fileSays() {
    if (!file) return '';
    if (file.problem) return `<span class="text-danger">${esc(say(file.problem))}</span>`;
    const then = esc(say('outside.file_then'));
    if (!state.way_back) return `<span class="text-amber">${esc(say('outside.file_no_address'))} ${then}</span>`;
    if (!file.lines.includes(state.way_back)) {
      return `<span class="text-amber">${esc(say('outside.file_no_line'))} ${then}</span>`;
    }
    return `<span class="text-on-surface"><i class="bi bi-check-lg"></i> ${esc(say('outside.file_good'))} ${then}</span>`;
  }

  const _googlePage = words => `<a class="text-primary underline" href="https://console.cloud.google.com/auth/clients" target="_blank" rel="noopener noreferrer">${words}</a>`;

  const _clientForm = () => `
    <form class="space-y-3 mt-3" data-on-submit="event.preventDefault(); Outside.saveClient(this)">
      <p class="text-xs text-outline">${sayHtml('outside.google_about', { page: say('outside.google_page') }, { page: _googlePage })}</p>
      <div class="text-xs text-outline">${esc(say('outside.google_line'))}
        ${state.way_back ? `<div class="flex items-center gap-2 mt-1"><span id="outside-way-back" class="flex-1 text-sm text-on-surface break-all select-all">${esc(state.way_back)}</span>
          <button type="button" class="btn-ghost-new" aria-label="${esc(say('outside.google_copy'))}" data-on-click="Outside.copy()"><i class="bi bi-clipboard"></i></button></div>`
    : `<span class="block mt-1">${esc(say('outside.google_line_later'))}</span>`}</div>
      <div class="flex flex-wrap items-center gap-x-3 gap-y-2">
        <button type="button" class="btn-ghost-new" data-on-click="pressFileField(this)"><i class="bi bi-filetype-json"></i> ${esc(say('outside.file_choose'))}</button>
        <span class="flex-1 min-w-[12rem] text-xs text-outline">${esc(say('outside.file_paste'))}</span>
        <input id="outside-file" type="file" class="hidden" accept=".json,application/json" aria-label="${esc(say('outside.file'))}" data-on-change="Outside.choose(this)">
      </div>
      <p id="outside-file-says" class="text-xs" role="status">${_fileSays()}</p>
      <label class="block text-xs text-outline">${esc(say('outside.client_id'))}
        <input id="outside-client" value="${esc(state.client_id)}" placeholder="${esc(say('outside.paste'))}" autocomplete="off" autocapitalize="off" spellcheck="false" class="${FIELD} block w-full mt-1"
               data-on-paste="Outside.paste(event)" data-on-input="Outside.typed()"></label>
      <label class="block text-xs text-outline">${esc(say('outside.client_secret'))}
        <input id="outside-secret" type="password" placeholder="${esc(say(state.has_secret ? 'outside.secret_saved' : 'outside.secret_paste'))}" autocomplete="off"
               class="${FIELD} block w-full mt-1" data-on-paste="Outside.paste(event)" data-on-input="Outside.typed()"></label>
      <button class="btn-ghost-new" type="submit">${esc(say('common.save'))}</button>
    </form>`;

  const _shared = () => `<p class="basis-full text-xs text-outline mt-1">${esc(say('outside.shared'))}</p>`;

  const _addForm = first => (adding ? `
    <form id="outside-add" class="flex flex-wrap items-center gap-2 mt-3" data-on-submit="event.preventDefault(); Outside.add(this)">
      <input id="outside-address" type="email" required placeholder="${esc(say('outside.email'))}" aria-label="${esc(say('outside.email'))}" autocomplete="off" spellcheck="false"
             class="${FIELD} flex-1 min-w-[12rem]">
      <select id="outside-profile" aria-label="${esc(say('outside.listens_as'))}" class="${FIELD} pr-8">${_profiles(first ? Profiles.me()?.id : '')}</select>
      <button class="btn-ghost-new" type="submit">${esc(say('outside.add'))}</button>${_shared()}
    </form>` : `<button id="outside-add" class="btn-ghost-new mt-3" data-on-click="Outside.more()"><i class="bi bi-plus-lg"></i> ${esc(say(first ? 'outside.add_yourself' : 'outside.add_person'))}</button>`);

  function _people() {
    return `<ul class="divide-y divide-outline-v/20">${state.people.map(p => {
      const gone = !Profiles.list().some(x => x.id === p.profile);
      const n = state.browsers.filter(b => b.address === p.address).length + _devices().filter(d => d.person === p.address && !d.unused).length;
      const says = gone ? `<span class="text-amber">${esc(say('outside.person_no_profile'))}</span>`
        : esc(n ? say('outside.person_on', { n }) : say(p.came ? 'outside.person_nowhere' : 'outside.person_never'));
      return `
      <li class="flex flex-wrap items-center gap-x-3 gap-y-2 py-3 first:pt-0 last:pb-0">
        <span class="basis-full sm:flex-1 sm:basis-0 min-w-0 text-sm text-on-surface break-all">${esc(p.address)}<span class="block text-xs text-outline mt-0.5">${says}</span></span>
        <select class="${FIELD} pr-8" aria-label="${esc(say('outside.profile_of', { address: p.address }))}" data-address="${esc(p.address)}" data-on-change="Outside.put(this.dataset.address, this.value)">
          ${gone ? `<option value="" selected>${esc(say('outside.no_profile'))}</option>` : ''}${_profiles(p.profile)}</select>
        <button class="btn-ghost-new btn-danger" aria-label="${esc(say('outside.remove_name', { name: p.address }))}" data-address="${esc(p.address)}" data-on-click="Outside.away(this.dataset.address)">${esc(say('common.remove'))}</button>
      </li>`;
    }).join('')}</ul>${!adding && new Set(state.people.map(p => p.profile)).size < state.people.length ? _shared() : ''}`;
  }

  // an older server has no devices
  const _devices = () => state.devices || [];
  const _listed = () => state.browsers.length + _devices().length;
  const _signedIn = () => _listed() - _devices().filter(d => d.waits || d.unused).length;
  const day = at => Texts.date(new Date(at * 1000), 'day_month');

  /** What it says itself, else whose it is. 'A device' is the server's word for one that says nothing. */
  const deviceName = (d, p) => ((d.name || 'A device') !== 'A device' ? d.name : p ? say('outside.device_of', { name: p.name }) : say('outside.a_device'));

  /** With an invitation, or (`person`) let in from outside by somebody on the list. That one is on top until an admin has seen it. */
  function _device(d) {
    const p = Profiles.list().find(x => x.id === d.profile);
    if (d.unused) return { ...d, icon: d.person ? 'bi-person-check' : 'bi-qr-code', name: deviceName(d, p), says: `${p ? `${esc(p.name)}. ` : ''}${esc(say('outside.unused'))}` };
    if (d.person) return { ...d, icon: 'bi-person-check', name: deviceName(d, p),
      says: `${d.new ? `<span class="text-amber">${esc(say('outside.new'))}</span> ` : ''}${esc(say('outside.let_in', { name: _who(d.person), day: day(d.made) }))}${d.used > d.made ? `. ${esc(say('outside.last_used', { when: _when(d.used) }))}` : ''}` };
    return { ...d, icon: 'bi-qr-code', name: deviceName(d, p),
      says: p ? `${esc(p.name)}. ${esc(d.waits ? say('outside.waits', { day: day(d.waits) }) : d.used > d.made ? say('outside.last_used', { when: _when(d.used) }) : say('outside.invited', { when: _when(d.made) }))}`
        : `<span class="text-amber">${esc(say('outside.device_no_profile'))}</span>` };
  }

  /** Browsers and devices together, the last used first. */
  function _list() {
    const all = [..._devices().map(d => ({ ..._device(d), out: 'Outside.takeOut(this.dataset.id)', label: 'outside.remove_name' })),
      ...state.browsers.map(b => ({ ...b, icon: DeviceKinds.icon(DeviceKinds.named(b.browser || '')), name: b.browser || say('outside.a_browser'), says: `${esc(_who(b.address))}. ${esc(say('outside.last_used', { when: _when(b.used) }))}`, out: 'Outside.out(this.dataset.id)', label: 'outside.sign_out_name' }))];
    return `<ul class="divide-y divide-outline-v/20">${all.sort((a, b) => !!b.new - !!a.new || b.used - a.used).map(x => `
      <li class="flex ${x.new ? 'flex-wrap sm:flex-nowrap' : ''} items-center gap-3 py-3 first:pt-0 last:pb-0">
        <i class="bi ${x.icon} text-xl text-primary"></i>
        <span class="flex-1 ${x.new ? 'min-w-[12rem]' : 'min-w-0'} text-sm text-on-surface break-words">${esc(x.name)}
          <span class="block text-xs text-outline mt-0.5">${x.says}</span></span>
        <span class="flex gap-3 ml-auto">
          ${x.new ? `<button class="btn-ghost-new" aria-label="${esc(say('outside.seen_name', { name: x.name }))}" data-id="${esc(x.id)}" data-on-click="Outside.seen(this.dataset.id)">${esc(say('outside.seen'))}</button>` : ''}
          <button class="btn-ghost-new btn-danger" aria-label="${esc(say(x.label, { name: x.name }))}" data-id="${esc(x.id)}" data-on-click="${x.out}">${esc(say('common.remove'))}</button>
        </span>
      </li>`).join('')}</ul>`;
  }

  /** Who was not used outside for so long, the server says that. An older one says nothing. */
  const _idle = () => [..._devices().map(d => ({ ..._device(d), used: d.used, made: d.made })), ...state.browsers.map(b => ({ ...b, name: b.browser || say('outside.a_browser') }))]
    .filter(x => x.idle).sort((a, b) => b.used - a.used);

  function _idleLine() {
    const idle = _idle(), n = idle.length;
    if (!n) return '';
    return `<div id="outside-idle" class="${BOX} flex items-center gap-3 mb-2">
        <i class="bi bi-clock-history text-xl text-primary"></i>
        <p class="flex-1 min-w-0 text-sm text-on-surface break-words">${esc(n === 1 ? say('outside.idle_one', { name: idle[0].name }) : say('outside.idle', { n }))}</p>
        <button class="btn-ghost-new" data-on-click="Outside.cleanUp()">${esc(say('outside.idle_remove', { n }))}</button>
      </div>`;
  }

  /** An invitation needs the open port: a device that scans it comes in there. Shown once a client that can scan was here, or a device is in: to
   * others it would be a button for nothing. The hidden one tells "Find a setting" so. */
  function _invite() {
    if (!state.client && !_devices().length) return '<span id="outside-invite" class="hidden"></span>';
    const open = state.on && state.open;
    return `<button id="outside-invite" class="btn-ghost-new mt-3" ${open ? 'aria-describedby="outside-invite-says"' : Locked.html(say('outside.invite_locked'))} data-on-click="Invite.open()"><i class="bi bi-qr-code"></i> ${esc(say('outside.invite'))}</button>
      <p id="outside-invite-says" class="basis-full text-xs text-outline mt-1">${esc(say(open ? 'outside.invite_about' : 'outside.invite_closed'))}</p>`;
  }

  /** Before it is set up: what to do, in order. */
  function _steps(address, client, people) {
    const step = (id, n, done, title, says, more) => `
      <div ${id ? `id="${id}"` : ''} class="${BOX} flex items-start gap-3">
        ${_step(n, done)}
        <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">${esc(title)}</p><p class="text-xs text-outline mt-0.5">${esc(says)}</p>${more}</div>
      </div>`;
    return `<div class="space-y-2 mt-5">
      ${step('outside-setup', 1, address, say('outside.step_address'), say('outside.step_address_about'), _addressForm())}
      ${step('', 2, client, say('outside.step_google'), say('outside.step_google_about'), _clientForm())}
      ${step('outside-people', 3, people, say('outside.people'), say('outside.step_people_about'),
    (people ? `<div class="mt-3">${_people()}</div>` : '') + _addForm(!people))}
      ${step('', 4, false, say('outside.step_router'), location.port ? say('outside.step_router_about', { port: String(state.port), home: location.port }) : say('outside.step_router_about_plain', { port: String(state.port) }), '')}
    </div>`;
  }

  /** Who is in. Also while the set-up is not whole (nobody on the list any more, say): whatever is left can be removed. */
  const _in = () => `
    <p class="${GROUP}">${esc(say('outside.signed_in'))}</p>
    ${_idleLine()}
    <div id="outside-browsers">
      <div class="${BOX}">${_listed() ? _list() : `<p class="text-sm text-outline">${esc(say('outside.nobody'))}</p>`}</div>
      ${_listed() ? `<p class="text-xs text-outline mt-2">${esc(say(state.browsers.length ? 'outside.unknown_google' : 'outside.unknown'))}</p>` : ''}
      ${state.devices && _listed() > 1 ? `<button id="outside-all" class="btn-ghost-new btn-danger mt-3" data-on-click="Outside.allOut()">${esc(say('outside.remove_all'))}</button>` : ''}
    </div>`;

  /** Its line in the list: what it is for, as the name does not say so, and how it is. Beside a badge there is room for how it is alone. */
  const _summary = ([alone, after], badge = '') => {
    const n = alone === OPEN[0] ? _signedIn() : 0;  // only this one says it: without an admin PIN the server does not tell who is in
    SettingsNav.summary('outside', badge ? say(alone, { n }) : `${say('outside.sum')} · ${say(after, { n })}`, badge);
  };
  const CLOSED = ['outside.sum_closed', 'outside.sum_closed_after'], OPEN = ['outside.sum_open', 'outside.sum_open_after'], FAILED = ['outside.sum_failed', 'outside.sum_failed_after'];

  function _draw(saved = null) {
    const s = state;
    if (!s.pin) {
      _summary(CLOSED);
      $('outside-settings').innerHTML = _pinFirst() + '<span id="outside-invite" class="hidden"></span>';
      return;
    }
    const address = !!s.host, client = !!(s.client_id && s.has_secret), people = s.people.length > 0;
    const ready = address && client && people;
    _summary(!s.on || s.forbidden ? CLOSED : s.open ? OPEN : FAILED,
      s.on && !s.open && !s.forbidden ? `<span class="settings-badge">${esc(say('outside.badge_error'))}</span>` : _devices().some(d => d.new) ? `<span class="settings-badge">${esc(say('outside.badge_new'))}</span>` : '');
    // what is being typed elsewhere on the page stays
    const typed = [...$('outside-settings').querySelectorAll('input:not([type=checkbox])')].filter(i => i.value !== i.defaultValue && !saved?.contains(i)).map(i => [i.id, i.value]);
    const profile = $('outside-profile')?.value;
    $('outside-settings').innerHTML = _switch(ready) + (!ready && !s.on ? `${_steps(address, client, people)}${_listed() ? _in() : ''}<span id="outside-invite" class="hidden"></span>` : `
      <p class="${GROUP}">${esc(say('outside.people'))}</p>
      <div id="outside-people">
        <div class="${BOX}">${people ? _people() : `<p class="text-sm text-outline">${esc(say('outside.nobody'))}</p>`}</div>
        <div class="flex flex-wrap items-center gap-x-2">${adding ? `<div class="basis-full">${_addForm(false)}</div>` : _addForm(false)}${_invite()}</div>
      </div>
      ${_in()}
      <p class="${GROUP}">${esc(say('outside.set_up'))}</p>
      <div id="outside-setup" class="${BOX}">
        <div class="flex items-center gap-3">
          <p class="flex-1 min-w-0 text-sm text-on-surface">${esc(say('outside.address_google'))}<span class="block text-xs text-outline mt-0.5 break-words">${esc(s.host)}. ${esc(say('outside.secret_about'))}</span></p>
          <button class="btn-ghost-new" aria-expanded="${changing}" data-on-click="Outside.change()">${esc(say(changing ? 'common.close' : 'common.change'))}</button>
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
    if (!await _tell('people', { address, profile }, say('outside.added'), form)) adding = true;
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
    if (await copyText(state.way_back)) toast(say('common.copied'), 'success');
    else {
      getSelection().selectAllChildren($('outside-way-back'));
      toast(say('outside.selected'));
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
      file = { problem: web?.client_id ? 'outside.file_no_secret'
        : made?.installed ? 'outside.file_other_type'
          : 'outside.file_wrong' };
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
    else toast(say('outside.file_set_up'));
  }

  function typed() {
    file = null;
    $('outside-file-says').innerHTML = '';
  }

  function out(id) {
    const b = state.browsers.find(x => x.id === id);
    if (b && confirm(say('outside.ask_sign_out', { browser: b.browser || say('outside.this_browser'), name: _who(b.address) }) + _letIn(b.address))) _tell('browsers/remove', { id });
  }

  /** A browser that was lost may have let a device in: that one has its own way in. */
  const _letIn = address => (_devices().some(d => d.person === address) ? ` ${say('outside.ask_let_in_stays')}` : '');

  /** Whether it was removed. */
  async function removeDevice(id, name, person = '') {
    const ask = person ? say('outside.ask_remove_let_in', { device: name, name: _who(person), address: person }) : say('outside.ask_remove_device', { device: name });
    return confirm(ask) && _tell('device', { id, remove: true });
  }

  function takeOut(id) {
    const d = _devices().find(x => x.id === id);
    if (d) removeDevice(id, _device(d).name, d.person);
  }

  /** The admin sees which ones, and since when. The server looks once more whether they are. */
  async function cleanUp() {
    const idle = _idle(), shown = idle.slice(0, 12), more = idle.length - shown.length;
    if (!idle.length) return;
    const lines = shown.map(x => say(x.used > x.made ? 'outside.ask_idle_used' : 'outside.ask_idle_came', { name: x.name, when: _when(x.used) })).concat(more ? [say('outside.ask_idle_more', { n: more })] : []);
    const back = [idle.some(x => x.icon === 'bi-qr-code') && say('outside.ask_idle_devices'), idle.some(x => x.icon !== 'bi-qr-code') && say('outside.ask_idle_people')];
    if (!confirm(`${say('outside.ask_idle', { n: idle.length })}\n\n${lines.join('\n')}\n\n${back.filter(Boolean).join(' ')}`)) return;
    if (!await _tell('idle/remove', { ids: idle.map(x => x.id) })) return;
    const left = new Set([..._devices(), ...state.browsers].map(x => x.id)), n = idle.filter(x => !left.has(x.id)).length;
    toast(n ? say('outside.removed', { n }) : say('outside.removed_none'), n ? 'success' : '');
  }

  const seen = id => _tell('device', { id, seen: true });

  const allOut = () => confirm(`${say('outside.ask_all', { n: _listed() })} ${say(_devices().some(d => !d.person) ? 'outside.ask_all_devices' : 'outside.ask_all_people')}`) && _tell('browsers/remove', { all: true });

  const saveAddress = form => _tell('address', { host: $('outside-host').value }, say('common.saved'), form);
  async function saveClient(form) {
    const was = file;
    file = null;  // the page is drawn again when it is saved
    if (!await _tell('client', { client_id: $('outside-client').value, client_secret: $('outside-secret').value },
      say(was?.lines ? 'outside.saved_file' : 'common.saved'), form)) file = was;
  }
  /** Devices were invited for a profile, not for an address: they stay, and that is said. */
  function away(address) {
    const p = Profiles.list().find(x => x.id === state.people.find(x => x.address === address)?.profile);
    const n = p ? _devices().filter(d => d.profile === p.id && !d.person && !d.unused).length : 0;
    const stay = n ? ` ${say('outside.ask_away_devices', { n, name: p.name })}` : '';
    return confirm(say('outside.ask_away', { address }) + stay) && _tell('people/remove', { address });
  }

  return { render, turn, check, saveAddress, saveClient, add, put, more, change, copy, choose, paste, drop, typed, away, out, takeOut, cleanUp, seen, allOut, removeDevice, deviceName, day };
})();

Acts.of('Outside', Outside, 'add allOut away change check choose cleanUp copy drop more out paste put saveAddress saveClient seen takeOut turn typed');
