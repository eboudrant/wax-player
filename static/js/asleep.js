// ─────────────────────────────────────────────────────────────────
//  ASLEEP: music is started for a device that sleeps. Nothing wakes it unasked: the page asks where to play.
//  Which start asks, and what "Play in this browser" plays, are rules of every client: shared/cases/asleep.json.
// ─────────────────────────────────────────────────────────────────

const Asleep = (() => {
  const STARTS = new Set(['play', 'resume', 'next', 'previous', 'queue/jump', 'history/play']);  // what wakes a device
  const WAKES = 20;  // seconds a device may take to wake up: not asked again meanwhile
  const FRESH = 1500;  // ms: a state older than this is asked for again before a start
  const LOOK = 1500;  // ms: and without an answer by then, the start goes on as it is
  const $ = id => document.getElementById(id);

  /** `start`: the command, or "choose": another device is chosen in the list. `here`: the device is this browser itself.
   *  `playing`: music plays where the page is now. `since`: seconds since "Wake up" was pressed for this device, null for never. */
  const asksFor = ({ start, standby, here = false, playing = false, since = null }) =>
    !!standby && !here && (since === null || since >= WAKES) && (start === 'choose' ? playing : STARTS.has(start));

  /** A resume, next, previous or a place of the queue, played here: the tracks of that device's queue, which one first, and where in it.
   *  null: nothing to play. */
  function fromQueue({ start, items, index, position = 0, repeat = 'off', entry = null, pos = null }) {
    const at = i => ({ track_ids: items.map(t => t.id), index: i, position: 0 });
    const now = items.findIndex(t => t.pos === index);
    if (!items.length) return null;
    if (start === 'queue/jump') {
      const i = items.findIndex(t => (entry !== null ? t.entry === entry : t.pos === pos));
      return i < 0 ? null : at(i);
    }
    if (start === 'next') return now + 1 < items.length ? at(now + 1) : repeat === 'off' ? null : at(0);
    if (start === 'previous') return at(Math.max(0, position > 3 ? now : now - 1));
    return { ...at(Math.max(0, now)), position: now < 0 ? 0 : position };
  }

  let question = null;  // { start, zone, again, queue }, and { udn, name } of the device chosen in the list
  let woken = { udn: '', at: 0 };
  let halts = 0;  // times the music was stopped on this page

  const sinceWoken = udn => (woken.udn === udn ? (Date.now() - woken.at) / 1000 : null);
  const isOpen = () => !!AppModal.getInstance('asleep-ask');

  function open(q, device, name, here) {
    question = q;
    $('asleep-ask-title').textContent = `${device} is asleep`;
    $('asleep-ask-text').textContent = name ? `Where do you want to play ${name}?` : 'Where do you want to play?';
    $('asleep-ask-wake').textContent = `Wake up ${device}`;
    const b = $('asleep-ask-here');
    b.textContent = here;
    b.disabled = false;
    b.classList.remove('hidden');
    AppModal.show('asleep-ask');
  }

  /** Before a command that starts music on the page's device, when that is not this browser. True: it is not sent now. */
  async function asks({ start, body = {}, name = '', again }) {
    const zone = WaxZone.get(), stopped = halts;
    if (!playerState?.playing && Date.now() - _levelAt > FRESH) {  // it may have gone to sleep, or woken up, since
      try { _applyState(await apiGet('/api/player', LOOK), zone); } catch (e) { /* the state as it was */ }
      if (halts !== stopped || WaxZone.get() !== zone) return true;  // stopped meanwhile, or another device was chosen
    }
    const r = playerState?.renderer;
    if (!r || !playerState.standby) return false;
    if (!asksFor({ start, standby: true, since: sinceWoken(r.udn) })) {
      toast(`Waking ${r.name}…`);
      return false;
    }
    const q = { start, zone, again, queue: null };
    open(q, r.name, name, 'Play in this browser');
    if (!['play', 'history/play'].includes(start)) _takeAlong(q, body);
    _schedulePoll(0);  // the button that was pressed looks as if music played
    return true;
  }

  /** The tap named no music: it is about that device's queue, read now, so that "here" can sound inside its own tap. */
  async function _takeAlong(q, body) {
    const b = $('asleep-ask-here');
    b.disabled = true;
    try {
      const { items, index } = await apiGet('/api/player/queue', POLL_PATIENCE);
      q.queue = fromQueue({ start: q.start, items, index, position: playerState.position || 0, repeat: playerState.repeat, entry: body.entry, pos: body.pos });
    } catch (e) { /* no answer: it cannot be played here */ }
    if (question !== q) return;
    b.disabled = false;
    b.classList.toggle('hidden', !q.queue);
  }

  /** Another device is chosen in the list while music plays: it would go there. True: asked first. */
  function choosing(device, again) {
    const s = playerState;
    if (!device || !asksFor({ start: 'choose', standby: device.power === 'standby', here: device.udn === BrowserPlayer.udn,
      playing: !!s?.playing && !s.external && s.renderer?.udn !== device.udn, since: sinceWoken(device.udn) })) return false;
    open({ start: 'choose', zone: WaxZone.get(), udn: device.udn, name: device.name, again }, device.name, '',
      s.renderer.udn === BrowserPlayer.udn ? 'Keep playing in this browser' : `Keep playing on ${s.renderer.name}`);
    return true;
  }

  function wake() {
    const q = question;
    woken = { udn: q.udn || playerState.renderer.udn, at: Date.now() };
    AppModal.hide('asleep-ask');
    if (q.udn) toast(`Waking ${q.name}…`);  // the others say it as they are sent
    q.again();
  }

  /** The other answer, inside its tap: a phone lets a page sound only then. */
  async function here() {
    const q = question;
    AppModal.hide('asleep-ask');
    if (q.start === 'choose') return AppModal.hide('renderer-modal');
    if (!await BrowserPlayer.select()) return;
    if (!q.queue) return q.again();
    const { position, ...music } = q.queue;
    await playerCommand('play', music);
    if (position >= 5) _seekCommand(position);
  }

  /** Each state of the player: the question is over once the device is awake, or the page shows another one. */
  function update(s) {
    if (isOpen() && question.start !== 'choose' && (!s.standby || WaxZone.get() !== question.zone)) AppModal.hide('asleep-ask');
  }

  /** Each list of the devices: the same for the one that was chosen there. */
  function listed(devices) {
    if (isOpen() && question.start === 'choose' && devices.find(d => d.udn === question.udn)?.power !== 'standby') AppModal.hide('asleep-ask');
  }

  return { asksFor, fromQueue, asks, choosing, wake, here, update, listed, halted: () => { halts += 1; }, far: () => !!playerState?.renderer && playerState.renderer.udn !== BrowserPlayer.udn };
})();

if (typeof module !== 'undefined') module.exports = Asleep;
