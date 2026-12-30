// ─────────────────────────────────────────────────────────────────
//  INVITE A DEVICE (Settings > Wax Everywhere, server/invitation.py): who it is for, then a square code that is good once, for some minutes, and
//  below it 8 digits for the same invitation, to type on a device without a camera. The window sees by itself when a device came in. Closing it ends the
//  invitation.
// ─────────────────────────────────────────────────────────────────
const Invite = (() => {
  const $ = id => document.getElementById(id);
  const MODAL = 'invite-modal';
  const LOOK = 2000;     // ms between two looks at the server
  // Above the code, to be read before one points at it
  const HOW = 'Scan it in Wax Player on the device, not with its camera.';
  let who = null;        // the profile it is for
  let given = null;      // the invitation on the page: { id, minutes, until }, by this page's clock
  let device = null;     // the one that came in with it
  let opened = 0;        // windows and codes so far: an answer that is late is not for the next one
  let timer = null;

  function _modal() {
    if ($(MODAL)) return;
    const el = document.createElement('div');
    el.className = 'app-modal';
    el.id = MODAL;
    el.innerHTML = `
      <div class="app-modal-dialog invite-dialog">
        <div class="app-modal-content bg-surface rounded-xl overflow-y-auto p-5">
          <div class="flex items-center justify-between gap-3">
            <h3 id="invite-title" class="font-headline font-bold text-2xl text-on-surface outline-none" tabindex="-1"></h3>
            <button data-dismiss="modal" class="detail-overlay-btn shrink-0" aria-label="Close"><i class="bi bi-x-lg text-sm"></i></button>
          </div>
          <p id="invite-how" class="text-lg font-semibold text-on-surface text-center mt-4 empty:hidden" role="status"></p>
          <div id="invite-picture" class="mt-5"></div>
          <div id="invite-typed" aria-live="polite" class="invite-typed empty:hidden"></div>
          <p id="invite-says" class="text-sm font-semibold text-on-surface text-center mt-5 empty:hidden" role="status"></p>
          <p id="invite-more" class="text-sm text-on-surface-v text-center mt-1 empty:hidden"></p>
          <div id="invite-do" class="flex justify-center gap-2 mt-5 empty:hidden"></div>
        </div>
      </div>`;
    document.body.appendChild(el);
    el.addEventListener('modal:hidden', () => {
      _leave();
      Outside.render();
    });
    addEventListener('pagehide', () => { _leave(); AppModal.hide(MODAL); });  // the page goes away with its window, and may come back without it
  }

  /** One of the things the window shows. `more` changes with the minutes, so it is not read aloud each time. */
  function _show(title, picture, says = '', more = '', buttons = '') {
    $('invite-title').textContent = title;
    $('invite-how').textContent = '';
    $('invite-picture').innerHTML = picture;
    $('invite-typed').innerHTML = '';
    $('invite-says').textContent = says;
    $('invite-more').textContent = more;
    $('invite-do').innerHTML = buttons;
  }

  /** What is on the page is nothing any more, and no answer on its way is for it. */
  function _forget() {
    clearTimeout(timer);
    opened++;
    given = null;
    $('invite-picture').innerHTML = $('invite-typed').innerHTML = '';
  }

  function _leave() {
    const id = given?.id;
    _forget();
    if (id) fetch('/api/outside/invite', { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ take_back: id }), keepalive: true }).catch(() => {});
  }

  function open() {
    _modal();
    AppModal.show(MODAL);  // first: the window of a moment ago may be closing still, and takes its invitation back then
    _leave();
    device = null;
    const list = Profiles.list();
    if (list.length === 1) who = list[0];
    else {
      _show('Who is it for?', `<ul class="border-t border-outline-v/40">${list.map(p => `
        <li class="border-b border-outline-v/40"><button class="invite-who" data-id="${esc(p.id)}" data-on-click="Invite.choose(this.dataset.id)">
          ${Profiles.mark(p)}<span class="flex-1 min-w-0 truncate">${esc(p.name)}</span><i class="bi bi-chevron-right text-sm text-outline"></i></button></li>`).join('')}</ul>`);
    }
    if (list.length === 1) make();
  }

  function choose(id) {
    who = Profiles.list().find(p => p.id === id);
    if (who) make();
  }

  const _empty = inside => `<div class="invite-square">${inside}</div>`;

  /** A new code: the one before is good no more. */
  async function make() {
    _forget();
    const mine = opened;
    _show(`An invitation for ${who.name}`, _empty('<i class="bi bi-hourglass-split" aria-hidden="true"></i>'));
    $('invite-title').focus();
    try {
      const made = await _filesPost('/api/outside/invite', { profile: who.id });
      if (mine !== opened) {  // the window was closed meanwhile
        _filesPost('/api/outside/invite', { take_back: made.id }).catch(() => {});
        return;
      }
      given = { id: made.id, minutes: Math.round(made.good / 60), until: Date.now() + made.good * 1000 };
      $('invite-picture').innerHTML = QR.svg(made.text, `The code of the invitation for ${who.name}`);
      $('invite-how').textContent = HOW;
      $('invite-typed').innerHTML = `<p class="text-sm text-on-surface-v">No camera? Type this code on it, at home</p>
        <p id="invite-code" class="invite-code">${esc(made.code.slice(0, 4))} ${esc(made.code.slice(4))}</p>`;
      _minutes();
      timer = setTimeout(_look, LOOK);
    } catch (e) {
      if (mine !== opened) return;
      const said = ownWords(e);
      _show(`An invitation for ${who.name}`, _empty('<button class="btn-primary-new" data-on-click="Invite.make()">Try again</button>'), `${said[0].toUpperCase()}${said.slice(1)}.`);
    }
  }

  /** Five wrong ones: the server takes no more of them for this invitation. */
  function _codeOver() {
    if ($('invite-code')) $('invite-typed').innerHTML = `<p class="font-semibold text-on-surface">Too many wrong codes.</p>
      <p class="text-sm text-on-surface-v mt-1">Make a new invitation. The square code is still good.</p>
      <button class="btn-ghost-new mt-3" data-on-click="Invite.make()">New code</button>`;
  }

  function _minutes() {
    const left = Math.ceil((given.until - Date.now()) / 60000);
    const more = `It works for ${left > 1 ? `${left} more minutes` : 'less than a minute'}, once. Whoever has it gets in as ${who.name}.`;
    if ($('invite-more').textContent !== more) $('invite-more').textContent = more;
  }

  /** What became of it: the server knows. No answer: the next look tells. */
  async function _look() {
    const mine = opened;
    const s = await apiGet('/api/outside').catch(() => null);
    if (mine !== opened) return;
    const now = s?.invitation?.id === given.id ? s.invitation : null;
    if (now?.device) return _taken(s.devices.find(d => d.id === now.device) || { id: now.device });
    if (s && !(s.on && s.open)) return _over('It is closed to the outside now.', 'Open it again, then make a new invitation.', '<i class="bi bi-door-closed" aria-hidden="true"></i>');
    const again = '<i class="bi bi-clock-history" aria-hidden="true"></i><button class="btn-primary-new" data-on-click="Invite.make()">New code</button>';
    if (Date.now() >= given.until) return _over(`The ${given.minutes} minutes are over.`, 'Nobody gets in with the old code any more.', again);
    if (s && !now) return _over('This code is not good any more.', 'Another one was made since, or something was changed.', again);
    if (now?.code_over) _codeOver();
    _minutes();
    timer = setTimeout(_look, LOOK);
  }

  function _over(says, more, inside) {
    _forget();
    _show(`An invitation for ${who.name}`, _empty(inside), says, more);
  }

  /** It is in; or it took the invitation at home, where the name for outside leads nowhere, and comes in with it later. */
  function _taken(d) {
    _forget();
    device = { id: d.id, name: Outside.deviceName(d, who) };
    _show(`${device.name} ${d.waits ? 'has it' : 'is in'}`, `<div class="invite-in">${Profiles.mark(who)}<i class="bi bi-check-lg" aria-hidden="true"></i></div>`,
      d.waits ? `Open it away from home once, before ${Outside.day(d.waits)}. From then on it works there.` : `It listens as ${who.name}, away from home too.`,
      'Is it the wrong one? Remove it.',
      '<button class="btn-primary-new" data-dismiss="modal">Done</button><button class="btn-ghost-new btn-danger" data-on-click="Invite.remove()">Remove</button>');
  }

  async function remove() {
    if (device && await Outside.removeDevice(device.id, device.name)) AppModal.hide(MODAL);
  }

  return { open, choose, make, remove };
})();

Acts.of('Invite', Invite, 'choose make open remove');
