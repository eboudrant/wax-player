// ─────────────────────────────────────────────────────────────────
//  ADMINS: once an admin has set a PIN, only an admin changes the settings of everybody (server/admins.py, which refuses the others). A browser
//  is asked for it once. The others keep what is theirs: the theme, the text size, the sleep timer, and what the ... menu does on a page.
// ─────────────────────────────────────────────────────────────────
const Admins = (() => {
  const $ = id => document.getElementById(id);
  // In a password field browsers offer to make up a password, or to keep one, whatever `autocomplete` says: so a plain field, with dots (.masked)
  const HIDDEN = CSS.supports('-webkit-text-security', 'disc') ? 'text' : 'password';
  const DIGITS = 'pattern="[0-9]{4,12}" title="4 to 12 digits"';
  // what each dialog asks for, one field at a time. In boxes when the PIN has 4 digits, as every new one: then the 4th sends it, but for `press`
  const KINDS = {
    enter: { title: 'Admin PIN', steps: ['now'], done: 'OK' },
    set: { title: 'Set an admin PIN', steps: ['next', 'again'], done: 'Set the PIN' },
    change: { title: 'Change the PIN', steps: ['now', 'next', 'again'], done: 'Change it' },
    remove: { title: 'Remove the PIN', steps: ['now'], done: 'Remove the PIN', press: true },
  };
  const LABELS = { now: 'The PIN', next: 'New PIN', again: 'Once more' };
  let state = { pin: false, device: false, may: true };  // from /api/status: there is one; typed in this browser; everything can be changed here now
  let known = null;
  const first = new Promise(done => { known = done; });
  let shown = '';
  let kind = 'enter', at = 0, typed = {}, text = '', then = null, opened = 0, boxes = null, sending = false, clock = 0;

  /** Everything can be changed from here now. */
  const ok = () => state.may;
  /** Whether listening as `p` needs the PIN first. */
  const asks = p => state.pin && !state.device && !!p.admin;

  /** With every status, and after a PIN: what is closed here may have changed. */
  function take(s) {
    if (s) state = s;
    known();
    const now = JSON.stringify(state);
    if (now === shown) return;
    const before = shown;
    shown = now;
    $('view-settings').classList.toggle('settings-own', !ok());
    if (currentView !== 'settings') return;
    SettingsNav.again();  // with the first status too: the page was opened before it was known what is closed
    if (before) renderSettings();
  }

  // ── the dialog ───────────────────────────────────────────

  function _open(what, says = '', next = null) {
    AppModal.show('pin-modal');  // first: the end of the one before, when it was still closing, comes now
    _over();
    kind = what;
    text = says;
    then = next;
    _step(0);
  }

  /** Closed, or another one: nothing that is still on its way or counts down acts on the dialog any more. */
  function _over() {
    opened++;
    then = null;
    typed = {};
    clearInterval(clock);
    _sent();
  }

  function _step(n) {
    const steps = KINDS[kind].steps, name = steps[n], last = n === steps.length - 1;
    at = n;
    clearInterval(clock);
    $('pin-title').textContent = KINDS[kind].title;
    $('pin-text').textContent = n ? '' : text;
    $('pin-error').textContent = '';
    $('pin-save').textContent = last ? KINDS[kind].done : 'Next';
    $('pin-save').disabled = false;
    boxes = null;
    if (name === 'now' && !state.four_digits) {  // longer, or not known: a field and a button
      $('pin-buttons').hidden = false;
      $('pin-fields').innerHTML = `<label class="block text-xs text-outline"><span class="block mb-1.5">${LABELS[name]}</span>
        <input id="pin-field" class="set-field masked text-on-surface" type="${HIDDEN}" inputmode="numeric" ${DIGITS} maxlength="12" required autocomplete="off" autocorrect="off" spellcheck="false"
               data-1p-ignore data-lpignore="true" data-bwignore></label>`;
    } else {
      const press = last && KINDS[kind].press;
      $('pin-fields').innerHTML = `${steps.length > 1 ? `<p class="number-boxes-name">${LABELS[name]}</p>` : ''}<div id="pin-boxes"></div>`;
      $('pin-buttons').hidden = true;
      boxes = NumberBoxes.make($('pin-boxes'), {
        name: `${LABELS[name]}, 4 digits.${!last ? ' The 4th one leads to the next step.' : press ? '' : ' The 4th one sends it.'}`,
        changed: () => { $('pin-error').textContent = ''; $('pin-buttons').hidden = true; },
        full: byItself => { if (byItself && !press) next(); else $('pin-buttons').hidden = false; },
      });
    }
    $('pin-field').focus();
  }

  const _sentence = says => says[0].toUpperCase() + says.slice(1) + (/[.!?]$/.test(says) ? '' : '.');

  /** `red`: what was typed is wrong. Not when the server is away. */
  function _wrong(message, step, red = true) {
    if (step !== at) _step(step);
    _ready();  // the same field: a phone's keyboard stays
    $('pin-error').textContent = _sentence(message);
    if (boxes) {
      $('pin-buttons').hidden = true;
      boxes.clear();
      boxes.wrong(red);
    } else $('pin-field').value = '';
    $('pin-field').focus();
  }

  function _ready() {
    clearInterval(clock);
    $('pin-error').textContent = '';
    $('pin-save').disabled = false;
    boxes?.wrong(false);
    boxes?.take(true);
  }

  /** Too many wrong ones: how long still, counted down. Then it is empty and ready, and nothing goes by itself. */
  function _wait(seconds) {
    const until = Date.now() + seconds * 1000, mine = opened;
    const words = n => (n < 90 ? `${n} second${n === 1 ? '' : 's'}` : `${Math.ceil(n / 60)} minutes`);
    // said once to a screen reader, not with every second
    $('pin-error').innerHTML = `<span class="sr-only">Try again in ${words(seconds)}.</span><span aria-hidden="true"></span>`;
    boxes?.take(false);
    $('pin-save').disabled = true;
    const tick = () => {
      if (mine !== opened) return clearInterval(clock);
      const left = Math.ceil((until - Date.now()) / 1000);
      if (left > 0) return void ($('pin-error').lastChild.textContent = `Try again in ${words(left)}.`);
      _ready();
    };
    clock = setInterval(tick, 250);
    tick();
  }

  async function next() {
    const what = kind, steps = KINDS[what].steps, mine = opened;
    if (sending || $('pin-save').disabled || (boxes && boxes.value().length < 4)) return;
    typed[steps[at]] = boxes ? boxes.value() : $('pin-field').value;
    if (steps[at] === 'again' && typed.again !== typed.next) return _wrong('Not the same. Choose it again.', at - 1);
    if (at < steps.length - 1) return _step(at + 1);
    sending = true;
    boxes?.take(false);
    $('pin-save').disabled = true;
    $('pin-wait').hidden = !boxes;
    try {
      const enter = what === 'enter';
      const r = await fetch(enter ? '/api/admin/unlock' : '/api/admin/pin', {
        method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify(enter ? { pin: typed.now } : { pin: typed.next || '', current: typed.now }),
      });
      const answer = await r.json();
      if (!r.ok) {
        if (mine !== opened) return;
        _wrong(answer.error || 'This did not work', r.status === 400 && 'next' in typed ? steps.indexOf('next') : 0, [400, 403, 429].includes(r.status));  // 400: the new one is refused
        if (answer.wait) _wait(answer.wait);
        return;
      }
      const after = mine === opened ? then : null;  // closed meanwhile: the PIN counts, but what needed it is not wanted any more
      if (mine === opened) AppModal.hide('pin-modal');
      take(answer.admin);
      if (!enter) toast({ set: 'Only an admin changes the settings now', change: 'The PIN is changed: other devices are asked for the new one', remove: 'Everybody can change every setting again' }[what], 'success');
      if (after) after();
      pollStatus();
    } catch (e) {
      if (mine === opened) _wrong(UNREACHABLE, 0, false);
    } finally {
      if (mine === opened) _sent();
    }
  }

  function _sent() {
    sending = false;
    $('pin-wait').hidden = true;
  }

  /** The PIN typed here, once; then what needed it. */
  const enter = (after = null, says = 'This browser remembers it.') => _open('enter', says, after);
  const set = () => _open('set', 'Tell it to the people who may change everything. This browser remembers it.');
  const change = () => _open('change', 'Every other device is asked for the new one.');
  const remove = () => _open('remove', 'Everybody can change every setting again, as before there was a PIN.');

  async function forget() {
    try {
      take((await apiPost('/api/admin/lock')).admin);
      toast('This browser is asked for the PIN again', 'success');
    } catch (e) {
      toast('Could not save', 'error');
    }
  }

  // ── Settings ─────────────────────────────────────────────

  /** What the list of Settings says when the rest is closed: how to get in. */
  function renderNote(people, me) {
    const admins = people.filter(p => p.admin);
    $('settings-admin').innerHTML = `<p class="text-sm text-on-surface-v">The other settings are for an admin.</p>
      ${me?.admin ? '<button type="button" class="btn-ghost-new mt-3" data-on-click="Admins.enter()"><i class="bi bi-lock"></i> Enter the PIN</button>'
        : admins.map(p => `<button type="button" class="btn-ghost-new mt-3 mr-2" data-profile="${esc(p.id)}" data-on-click="Profiles.choose(this.dataset.profile)">Listen as ${esc(p.name)}</button>`).join('')}`;
  }

  /** Settings > Profiles: the PIN itself. */
  function renderPin(me) {
    const button = (does, name) => `<button type="button" class="btn-ghost-new" data-on-click="${does}">${name}</button>`;
    $('settings-pin').innerHTML = `
      <p class="text-sm text-on-surface"><i class="bi ${state.pin ? 'bi-lock' : 'bi-unlock'} text-primary mr-2"></i>Admin PIN <span class="text-xs text-outline">· ${state.pin ? 'on' : 'off'}</span></p>
      <p class="text-xs text-outline mt-1 mb-3">${state.pin
        ? 'Only an admin can change the settings, once the PIN was typed on their device. Everybody keeps the music, their theme, the text size, the sleep timer and the corrections of albums.'
        : 'Everybody can change every setting. With a PIN, only an admin can: folders, devices, backups, updates, profiles.'}</p>
      <div class="flex flex-wrap gap-2">${state.pin ? button('Admins.change()', 'Change it') + button('Admins.forget()', 'Ask again on this browser') + button('Admins.remove()', 'Remove it') : me?.admin ? button('Admins.set()', 'Set a PIN') : `<p class="text-xs text-outline">An admin can set one: ${Profiles.list().filter(p => p.admin).map(p => esc(p.name)).join(', ')}.</p>`}</div>
      ${state.pin ? '<p class="text-xs text-outline mt-3">Forgotten? Delete admin.json in Wax Player\'s data folder, on the machine it runs on.</p>' : ''}`;
  }

  document.addEventListener('DOMContentLoaded', () => {
    $('pin-modal').addEventListener('modal:hide', _over);
    $('pin-modal').addEventListener('modal:hidden', () => { $('pin-fields').innerHTML = ''; boxes = null; Profiles.askAgain(); });
  });

  return { ok, asks, take, enter, set, change, remove, forget, next, renderNote, renderPin, ready: () => first, pin: () => state.pin };
})();

Acts.of('Admins', Admins, 'change enter forget next remove set');
