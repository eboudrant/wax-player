// ─────────────────────────────────────────────────────────────────
//  SLEEP: in the device picker, the power button of a device that has a standby (Cambridge StreamMagic, server/player.py
//  set_power), and the sleep timer of the device this page plays on (server/sleeptimer.py). Any device has a timer: without a
//  standby it only goes quiet. The volume is never touched.
// ─────────────────────────────────────────────────────────────────
const Sleep = (() => {
  const MINUTES = [15, 30, 45, 60, 90];
  const ASK_FOR = 5000;  // ms the question "Put to sleep?" stays
  const busy = new Set();  // devices on their way to sleep or awake: a few seconds
  let asked = '';  // the device whose music would stop: a second tap says yes
  let askedUntil = 0;

  /** The end of a device's row in the picker; nothing for a device that has no standby or does not say. */
  function button(r) {
    if (!r.power) return '';
    const on = r.power === 'on';
    if (busy.has(r.udn)) return '<span class="power-btn" role="status" aria-label="One moment"><span class="inline-block w-4 h-4 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span></span>';
    if (on && asked === r.udn) return `<button class="filter-chip active shrink-0" data-udn="${esc(r.udn)}" data-on-click="Sleep.power(this.dataset.udn, false)">Stop and sleep</button>`;
    const label = `${on ? 'Put to sleep' : 'Wake'}: ${r.name}`;
    return `<button class="power-btn ${on ? 'on' : ''}" data-udn="${esc(r.udn)}" title="${esc(label)}" aria-label="${esc(label)}"
      data-on-click="${on && r.playing ? 'Sleep.ask(this.dataset.udn)' : `Sleep.power(this.dataset.udn, ${!on})`}"><i class="bi bi-power"></i></button>`;
  }

  /** Something plays there: it is said before it stops. */
  function ask(udn) {
    asked = udn;
    askedUntil = Date.now() + ASK_FOR;
    _refreshRendererList();
    setTimeout(() => {
      if (asked !== udn || Date.now() < askedUntil) return;
      asked = '';
      _refreshRendererList();
    }, ASK_FOR + 50);
  }

  async function power(udn, on) {
    asked = '';
    busy.add(udn);
    _refreshRendererList();
    try {
      const r = await fetch('/api/renderers/power', {
        method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ udn, on }),
      });
      if (!r.ok) toast((await r.json()).error || 'The device did not answer', 'error');  // it did not wake up, for one
    } catch (e) {
      toast(failureText(e), 'error');
    }
    busy.delete(udn);
    _refreshRendererList();
    _schedulePoll(0);
  }

  // ── the timer ──

  const inTime = left => (left < 90 ? 'in a minute' : `in ${Math.round(left / 60)} min`);

  const track = () => (isEpisode(playerState?.track) ? 'episode' : 'track');  // what one line of the queue is called

  /** When the music stops: "in 28 min", "after this album". */
  const when = t => (t.after ? `after this ${t.after === 'track' ? track() : t.after}` : inTime(t.left));

  let open = false;  // its choices are shown: a tap on its line

  function fold(to = !open) {
    open = to;
    timer();
    document.querySelector('#sleep-timer [aria-expanded]')?.focus();  // drawn again: the keyboard stays on it
  }

  function timer(s = playerState) {
    const box = document.getElementById('sleep-timer');
    const r = s?.renderer, t = s?.sleep;
    const ours = !!(s && !s.external && s.queue_length);  // the end of a track or an album is known for our own music only
    const chip = (label, what, on) => `<button class="filter-chip ${on ? 'active' : ''}" aria-pressed="${on}" data-on-click="Sleep.set(${what})">${label}</button>`;
    const does = r && (r.udn === BrowserPlayer.udn ? 'The music pauses' : s.can_sleep ? `${r.name} goes to sleep` : `The music on ${r.name} pauses`);
    const html = !r || s.standby ? '' : `
      <button class="w-full flex items-center gap-2 min-h-11 text-left" aria-expanded="${open}" data-on-click="Sleep.fold()">
        <i class="bi bi-moon-stars ${t ? 'text-primary' : 'text-outline'}"></i>
        <span class="flex-1 text-sm text-on-surface">Sleep timer</span>
        <span class="text-xs ${t ? 'text-primary' : 'text-outline'}">${t ? when(t) : 'Off'}</span>
        <i class="bi bi-chevron-${open ? 'up' : 'down'} text-xs text-outline"></i>
      </button>${open ? `
      <p class="text-xs ${t ? 'text-primary' : 'text-outline'} mb-2">${esc(t ? `${does} ${when(t)}` : does)}${t ? '' : ' after:'}</p>
      <div class="flex flex-wrap gap-2">
        ${MINUTES.map(m => chip(`${m} min`, `{ minutes: ${m} }`, false)).join('')}
        ${ours ? chip(`This ${track()}`, "{ after: 'track' }", t?.after === 'track') + (track() === 'track' ? chip('This album', "{ after: 'album' }", t?.after === 'album') : '') : ''}
        ${t ? '<button class="update-link text-xs" data-on-click="Sleep.set({})">Turn off</button>' : ''}
      </div>` : ''}`;
    if (box.dataset.html !== html) { box.dataset.html = html; box.innerHTML = html; }
    box.classList.toggle('hidden', !html);
  }

  async function set(body) {
    await playerCommand('sleep', body);
    timer();
  }

  /** At every state: the moon beside the device's name, in the top bar and on the Now Playing screen. */
  function update(s) {
    const t = s?.sleep;
    for (const el of document.querySelectorAll('[data-sleep-mark]')) {
      el.classList.toggle('hidden', !t);
      el.title = t ? `Sleep timer: ${when(t)}` : '';
    }
    if (AppModal.getInstance('renderer-modal')) timer(s);
  }

  // ── the same timer in the shortcuts menu (shortcuts.js) ──

  const says = () => (playerState?.sleep ? when(playerState.sleep) : '');

  function choices() {
    const s = playerState, t = s?.sleep;
    if (!s?.renderer || s.standby) return [];
    const after = what => ({ name: `After this ${what === 'track' ? track() : what}`, on: t?.after === what, run: () => set({ after: what }) });
    return [
      ...MINUTES.map(m => ({ name: `In ${m} minutes`, icon: 'bi-clock', run: () => set({ minutes: m }) })),
      ...(!s.external && s.queue_length ? [after('track'), ...(track() === 'track' ? [after('album')] : [])] : []),
      ...(t ? [{ name: 'Turn off', icon: 'bi-x-lg', run: () => set({}) }] : []),
    ];
  }

  /** The picker opens: the line folded. */
  function picker() {
    open = false;
    timer();
  }

  return { choices, says, button, ask, power, set, fold, picker, timer, update };
})();

Acts.of('Sleep', Sleep, 'ask fold power set');
