// ─────────────────────────────────────────────────────────────────
//  ASLEEP: music is started for a device that sleeps. Nothing wakes it unasked: the page asks where to play.
//  Which start asks, and what "Play in this browser" plays, are rules of every client: shared/cases/asleep.json.
// ─────────────────────────────────────────────────────────────────

const Asleep = (() => {
  const STARTS = new Set(['play', 'resume', 'next', 'previous', 'queue/jump', 'history/play']);  // what wakes a device
  const WAKES = 20;  // seconds a device may take to wake up: not asked again meanwhile
  const FRESH = 1500;  // ms: a state older than this is asked for again before a start
  const LOOK = 1500;  // ms: and without an answer by then, the start goes on as it is
  const OLD = 30000;  // ms: but not on a state as old as this, a phone that was put away. Then an answer is needed, and has longer
  const LONG_LOOK = 5000;
  const $ = id => document.getElementById(id);

  /** `start`: the command, or "choose": another device is chosen in the list. `here`: the device is this browser itself.
   *  `playing`: music plays where the page is now. `since`: seconds since "Wake up" was pressed for this device, null for never.
   *  `listed`: there was no device, this start opened the list of them, and this one was chosen there: that is the answer. */
  const asksFor = ({ start, standby, here = false, playing = false, since = null, listed = false }) =>
    !!standby && !here && !listed && (since === null || since >= WAKES) && (start === 'choose' ? playing : STARTS.has(start));

  /** A resume, next, previous or a place of the queue, played here: the tracks of that device's queue, which one first, and where in it.
   *  null: nothing to play. */
  function fromQueue({ start, items, index, position = 0, repeat = 'off', entry = null, pos = null }) {
    const alone = items.length === 1 && items[0].kind === 'episode';
    const at = i => (alone ? { episode: items[0].id, position: 0 } : { track_ids: items.map(t => t.id), index: i, position: 0 });
    if (!items.length) return null;
    if (start === 'queue/jump') {
      const i = items.findIndex(t => (entry !== null ? t.entry === entry : t.pos === pos));
      return i < 0 ? null : at(i);
    }
    const now = items.findIndex(t => t.pos === index);  // -1: nothing was played yet, or it is no longer in the library
    const after = items.findIndex(t => t.pos > index);
    if (start === 'next') return after >= 0 ? at(after) : repeat === 'off' || (repeat === 'one' && items[now]?.kind === 'episode') || items.every(t => t.kind === 'episode') ? null : at(0);
    if (start === 'previous') return at(position > 3 && now >= 0 ? now : Math.max(0, items.filter(t => t.pos < index).length - 1));
    if (now < 0) return at(Math.max(0, after));
    return position < 1 && after < 0 ? at(0) : items[now].kind === 'episode' ? at(now)  // it goes on at its listener's own place
        : { ...at(now), position };  // the queue was over: from its start, as the device would
  }

  /** Music was started and there is no device: the start waits while the list of them is open, and plays on the one that is chosen, once.
   *  Closed, or opened by hand: nothing waits. */
  function waitingStart() {
    let held = null;  // { start }: anything, given back by `chosen`
    let busy = false;
    return {
      opened(start = null) { held = start === null ? null : { start }; busy = false; },
      closed() { held = null; busy = false; },
      /** A device of the list is tapped. false: one is being chosen for this start already. Else what `chosen` or `refused` is told. */
      tapped() {
        if (held && busy) return false;
        busy = !!held;
        return held;
      },
      refused(tap) { if (tap === held) busy = false; },  // another one can be chosen
      /** Something else was started since that tap, and waits for a device of its own. */
      replaced: tap => !!held && held !== tap,
      /** It is chosen: the start that goes there now, or null. */
      chosen(tap) {
        if (!tap || tap !== held) return null;
        held = null;
        busy = false;
        return tap.start;
      },
    };
  }

  /** The page shows another device than the one that a tap was about: nothing is sent, and that is said. */
  function _left(zone) {
    if (WaxZone.get() === zone) return false;
    toast('Another device was chosen meanwhile: press again');
    return true;
  }

  let question = null;  // { start, zone, again, queue }, and { udn, name } of the device chosen in the list
  let woken = { udn: '', at: 0 };
  let halts = 0;  // times the music was stopped on this page

  const sinceWoken = udn => (woken.udn === udn ? (Date.now() - woken.at) / 1000 : null);
  const isOpen = () => !!question && !!AppModal.getInstance('asleep-ask');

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
    const age = Date.now() - _levelAt, old = age > OLD;
    if (old || (!playerState?.playing && age > FRESH)) {  // it may have gone to sleep, or woken up, since: also one that played long ago
      try {
        _applyState(await apiGet('/api/player', old ? LONG_LOOK : LOOK), zone);
      } catch (e) {  // else the state as it was
        if (old) {
          toast(UNREACHABLE, 'error');
          return true;
        }
      }
      if (halts !== stopped) return true;  // stopped meanwhile
      if (_left(zone)) return true;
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

  const forList = waitingStart();

  /** Before a command that starts music, when the page knows no device. False: not sent, the list of them is open, and `again` runs once one is
   *  chosen there. */
  async function hasDevice({ start, body = {}, again }) {
    const named = ['play', 'history/play'].includes(start);
    if (OUTSIDE) return named ? BrowserPlayer.select() : true;  // this browser is the only device
    const zone = WaxZone.get();
    try {  // it may have been found since: after the server started again, or once it has power
      _applyState(await apiGet('/api/player', LOOK), zone);
    } catch (e) { /* as it was */ }
    if (!playerState || playerState.renderer) return true;
    if (!named) {  // it is about the queue of a device that is not there, or of none: another one gets that queue
      const { position, repeat, zone: its } = playerState;
      let music = null;
      try {
        const { items, index } = await apiGet('/api/player/queue', POLL_PATIENCE);
        music = fromQueue({ start, items, index, position: Math.max(1, position || 0), repeat, entry: body.entry, pos: body.pos });  // 1: it did not end
      } catch (e) { /* no answer: the command says so itself */ }
      if (!music) return true;
      const same = again;
      again = () => (its && WaxZone.get() === its ? same() : _playThere(music));
    }
    openRendererPicker(again);
    toast('Choose a device first');
    return false;
  }

  /** What `fromQueue` gave, on the device of the page. */
  async function _playThere({ position, ...music }) {
    const zone = WaxZone.get();
    await playerCommand('play', music);
    if (position >= 5 && WaxZone.get() === zone && playerState.renderer?.udn === zone && playerState.track?.id === music.track_ids?.[music.index]) _seekCommand(position);
  }

  /** The device of the page was chosen in the list for a start that waited: it is woken without a question. */
  function meant() {
    const udn = playerState?.renderer?.udn;
    if (udn) woken = { udn, at: Date.now() };
  }

  /** Another device is chosen in the list while music plays: it would go there. True: asked first. */
  async function choosing(udn, again) {
    const s = playerState;
    // nothing goes along from another source, nor what another wax-player of the house plays (server/otherserver.py FOREIGN)
    const playing = !!s?.playing && !s.external && s.renderer?.udn !== udn && !(s.track?.id >= 1e12);
    if (!playing) return false;
    let devices = _renderersSeen;
    try { devices = (await apiGet('/api/renderers', LOOK)).renderers; } catch (e) { /* the list as it was */ }
    const device = devices.find(d => d.udn === udn);
    if (!device || !asksFor({ start: 'choose', standby: device.power === 'standby', here: udn === BrowserPlayer.udn, playing, since: sinceWoken(udn) })) return false;
    open({ start: 'choose', zone: WaxZone.get(), udn, name: device.name, again }, device.name, '',
      s.renderer.udn === BrowserPlayer.udn ? 'Keep playing in this browser' : `Keep playing on ${s.renderer.name}`);
    return true;
  }

  /** The question is answered, once: a second tap while the dialog goes finds none. */
  function _answered() {
    const q = question;
    question = null;
    AppModal.hide('asleep-ask');
    return q;
  }

  function wake() {
    const q = _answered();
    if (!q || _left(q.zone)) return;
    woken = { udn: q.udn || playerState.renderer.udn, at: Date.now() };
    if (q.udn) toast(`Waking ${q.name}…`);  // the others say it as they are sent
    q.again();
  }

  /** The other answer, inside its tap: a phone lets a page sound only then. */
  async function here() {
    const q = _answered();
    if (!q) return;
    if (q.start === 'choose') return AppModal.hide('renderer-modal');
    if (_left(q.zone) || !await BrowserPlayer.select()) return;
    if (!q.queue) return q.again();
    await _playThere(q.queue);
  }

  /** Each state of the player: the question is over once the device is awake, or the page shows another one. */
  function update(s) {
    if (isOpen() && question.start !== 'choose' && ((s.connected && !s.standby) || WaxZone.get() !== question.zone)) AppModal.hide('asleep-ask');
  }

  /** Each list of the devices: the same for the one that was chosen there. */
  function listed(devices) {
    if (isOpen() && question.start === 'choose' && devices.find(d => d.udn === question.udn)?.power !== 'standby') AppModal.hide('asleep-ask');
  }

  return { asksFor, fromQueue, waitingStart, forList, hasDevice, meant, asks, choosing, wake, here, update, listed, halted: () => { halts += 1; }, far: () => !!playerState?.renderer && playerState.renderer.udn !== BrowserPlayer.udn };
})();

if (typeof module !== 'undefined') module.exports = Asleep;

Acts.of('Asleep', Asleep, 'here wake');
