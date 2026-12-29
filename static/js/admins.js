// ─────────────────────────────────────────────────────────────────
//  ADMINS: once an admin has set a PIN, only an admin changes the settings of everybody (server/admins.py, which refuses the others). A browser
//  is asked for it once. The others keep what is theirs: the theme, the text size, the sleep timer, and what the ... menu does on a page.
// ─────────────────────────────────────────────────────────────────
const Admins = (() => {
  const $ = id => document.getElementById(id);
  // In a password field browsers offer to make up a password, or to keep one, whatever `autocomplete` says: so a plain field, with dots (.masked)
  const HIDDEN = CSS.supports('-webkit-text-security', 'disc') ? 'text' : 'password';
  const DIGITS = 'pattern="[0-9]{4,12}" title="4 to 12 digits"';
  // what each dialog asks for, one field at a time
  const KINDS = {
    enter: { title: 'Admin PIN', steps: ['now'], done: 'OK' },
    set: { title: 'Set an admin PIN', steps: ['next', 'again'], done: 'Set the PIN' },
    change: { title: 'Change the PIN', steps: ['now', 'next', 'again'], done: 'Change it' },
    remove: { title: 'Remove the PIN', steps: ['now'], done: 'Remove it' },
  };
  const LABELS = { now: 'The PIN', next: 'A new PIN, 4 to 12 digits', again: 'The same PIN again' };
  let state = { pin: false, device: false, may: true };  // from /api/status: there is one; typed in this browser; everything can be changed here now
  let known = null;
  const first = new Promise(done => { known = done; });
  let shown = '';
  let kind = 'enter', at = 0, typed = {}, text = '', then = null, opened = 0;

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
    kind = what;
    text = says;
    then = next;
    typed = {};
    opened++;
    _step(0);
    AppModal.show('pin-modal');
    $('pin-field').focus();
  }

  function _step(n) {
    const steps = KINDS[kind].steps, name = steps[n];
    at = n;
    $('pin-title').textContent = KINDS[kind].title;
    $('pin-text').textContent = n ? '' : text;
    $('pin-error').textContent = '';
    $('pin-save').textContent = n < steps.length - 1 ? 'Next' : KINDS[kind].done;
    $('pin-fields').innerHTML = `<label class="block text-xs text-outline"><span class="block mb-1.5">${LABELS[name]}</span>
      <input id="pin-field" class="set-field masked text-on-surface" type="${HIDDEN}" inputmode="numeric" ${DIGITS} maxlength="12" required autocomplete="off" autocorrect="off" spellcheck="false"
             data-1p-ignore data-lpignore="true" data-bwignore></label>`;
    $('pin-field').focus();
  }

  function _wrong(message, step) {
    if (step !== undefined) _step(step);
    $('pin-error').textContent = message[0].toUpperCase() + message.slice(1);
    $('pin-field').value = '';
    $('pin-field').focus();
  }

  async function next() {
    const steps = KINDS[kind].steps, mine = opened;
    typed[steps[at]] = $('pin-field').value;
    if (steps[at] === 'again' && typed.again !== typed.next) return _wrong('The two are not the same: choose it again', at - 1);
    if (at < steps.length - 1) return _step(at + 1);
    $('pin-save').disabled = true;
    try {
      const enter = kind === 'enter';
      const r = await fetch(enter ? '/api/admin/unlock' : '/api/admin/pin', {
        method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify(enter ? { pin: typed.now } : { pin: typed.next || '', current: typed.now }),
      });
      const answer = await r.json();
      if (mine !== opened) return;
      if (!r.ok) return _wrong(answer.error || 'This did not work', r.status === 400 && 'next' in typed ? steps.indexOf('next') : kind === 'set' ? undefined : 0);  // 400: the new one is refused
      const after = then;
      then = null;
      AppModal.hide('pin-modal');
      take(answer.admin);
      if (!enter) toast({ set: 'Only an admin changes the settings now', change: 'The PIN is changed: other devices are asked for the new one', remove: 'Everybody can change every setting again' }[kind], 'success');
      if (after) after();
      pollStatus();
    } catch (e) {
      if (mine === opened) _wrong(UNREACHABLE);
    } finally {
      $('pin-save').disabled = false;
    }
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
      ${me?.admin ? '<button type="button" class="btn-ghost-new mt-3" onclick="Admins.enter()"><i class="bi bi-lock"></i> Enter the PIN</button>'
        : admins.map(p => `<button type="button" class="btn-ghost-new mt-3 mr-2" data-profile="${esc(p.id)}" onclick="Profiles.choose(this.dataset.profile)">Listen as ${esc(p.name)}</button>`).join('')}`;
  }

  /** Settings > Profiles: the PIN itself. */
  function renderPin(me) {
    const button = (what, name) => `<button type="button" class="btn-ghost-new" onclick="Admins.${what}()">${name}</button>`;
    $('settings-pin').innerHTML = `
      <p class="text-sm text-on-surface"><i class="bi ${state.pin ? 'bi-lock' : 'bi-unlock'} text-primary mr-2"></i>Admin PIN <span class="text-xs text-outline">· ${state.pin ? 'on' : 'off'}</span></p>
      <p class="text-xs text-outline mt-1 mb-3">${state.pin
        ? 'Only an admin can change the settings, once the PIN was typed on their device. Everybody keeps the music, their theme, the text size, the sleep timer and the corrections of albums.'
        : 'Everybody can change every setting. With a PIN, only an admin can: folders, devices, backups, updates, profiles.'}</p>
      <div class="flex flex-wrap gap-2">${state.pin ? button('change', 'Change it') + button('forget', 'Ask again on this browser') + button('remove', 'Remove it') : me?.admin ? button('set', 'Set a PIN') : `<p class="text-xs text-outline">An admin can set one: ${Profiles.list().filter(p => p.admin).map(p => esc(p.name)).join(', ')}.</p>`}</div>
      ${state.pin ? '<p class="text-xs text-outline mt-3">Forgotten? Delete admin.json in wax-player\'s data folder, on the machine it runs on.</p>' : ''}`;
  }

  document.addEventListener('DOMContentLoaded', () => $('pin-modal').addEventListener('modal:hidden', () => { then = null; Profiles.askAgain(); }));

  return { ok, asks, take, enter, set, change, remove, forget, next, renderNote, renderPin, ready: () => first, pin: () => state.pin };
})();
