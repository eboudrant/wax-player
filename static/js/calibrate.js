// ─────────────────────────────────────────────────────────────────
//  TIMING CALIBRATION of the VU meters (server/calibrate.py): a click track plays on the device, the listener taps
//  along with the beat, and the delay between the device's count and its speakers can be saved as the device's meter
//  timing. Taps carry the event's own time on the server's clock (serverOffset, player.js), not when they were sent.
// ─────────────────────────────────────────────────────────────────

const Calibration = (() => {
  let udn = '';
  let name = '';
  let run = null;       // the server's answer: token, state, position, clicks, taps, delay_ms, spread_ms, ok
  let poll = null;
  let taps = 0;
  let round = 0;        // counts openings, closings and starts: an answer to one before is nothing for the window as it is now
  const $ = id => document.getElementById(id);

  function _post(path, body, zone = udn) {
    return fetch(path, {
      method: 'POST',
      headers: { ...waxHeaders({ 'Content-Type': 'application/json' }), 'X-Wax-Zone': zone },  // the device being set
      body: JSON.stringify(body),
    }).then(async r => {
      const j = await r.json();
      if (!r.ok) throw new Error(j.error || r.status);
      return j;
    });
  }

  function _body(html) { $('calibrate-body').innerHTML = html; }

  /** The device plays from another source (radio, Spotify...): the calibration stops it for good. */
  function _otherSource() {
    const s = playerState;
    if (!s?.external || s.zone !== udn) return '';
    return s.now?.source || 'Another source';
  }

  function _intro() {
    _body(`
      <p class="text-sm text-on-surface">A click plays on <b>${esc(name)}</b> for about 20 seconds: a few seconds of quiet, then one
        click a second. Tap along with the clicks, in rhythm, as you hear them.</p>
      <p class="text-xs text-outline mt-3">${_otherSource() ? `${esc(_otherSource())} on ${esc(name)} stops and does not come back by itself.`
        : 'What plays now stops and comes back afterwards, at the same place.'} The click plays at the volume set now: turn it down first if
        you need to.</p>
      <div class="flex justify-end gap-2 mt-6">
        <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
        <button class="btn-primary-new" data-on-click="Calibration.start()"><i class="bi bi-play-fill"></i> Start</button>
      </div>`);
  }

  function _tapScreen() {
    _body(`
      <p id="cal-hint" class="text-sm text-on-surface text-center">Starting…</p>
      <button id="cal-tap" class="cal-tap" aria-label="Tap along with the clicks">Tap</button>
      <div id="cal-dots" class="flex justify-center gap-1.5 mt-4" aria-hidden="true"></div>
      <p id="cal-estimate" class="text-center text-xs text-outline mt-3 h-4"></p>
      <div class="flex justify-end mt-5"><button class="btn-ghost-new" data-on-click="Calibration.stop()">Stop</button></div>`);
    $('cal-tap').addEventListener('pointerdown', e => { e.preventDefault(); _tap(e.timeStamp); });
  }

  function _result() {
    const r = run;
    const good = r.ok;
    const verdict = r.delay_ms === null ? 'Not enough taps to measure.'
      : `${esc(name)} plays the sound <b>${r.delay_ms} ms</b> ${r.delay_ms >= 0 ? 'after' : 'before'} its count
         <span class="text-outline">(${r.taps} taps, within ${r.spread_ms} ms)</span>.`;
    const advice = good ? '' : r.delay_ms === null || r.taps < 6
      ? '<p class="text-xs text-outline mt-2">Tap along with every click, from the first ones.</p>'
      : '<p class="text-xs text-outline mt-2">The taps were irregular: try again, tapping steadily with the beat.</p>';
    _body(`
      <p class="text-sm text-on-surface">${verdict}</p>${advice}
      <div class="flex justify-end gap-2 mt-6">
        <button class="btn-ghost-new" data-on-click="Calibration.start()"><i class="bi bi-arrow-repeat"></i> Try again</button>
        ${good ? '<button class="btn-primary-new" data-on-click="Calibration.save()"><i class="bi bi-check2"></i> Save as timing</button>' : ''}
      </div>`);
  }

  function _showProgress() {
    if (!run || !$('cal-hint')) return;
    const first = run.clicks[0];
    const pos = run.position;
    const hint = run.state === 'error' ? run.error
      : pos === null || pos < first - 0.3 ? `Get ready: the clicks start in ${Math.max(1, Math.ceil(first - (pos || 0)))}…`
      : 'Tap along with the clicks';
    $('cal-hint').textContent = hint;
    const n = run.clicks.length;
    $('cal-dots').innerHTML = Array.from({ length: n }, (_, i) => `<span class="cal-dot ${i < taps ? 'on' : ''}"></span>`).join('');
    $('cal-estimate').textContent = run.delay_ms !== null && run.taps >= 3 ? `about ${run.delay_ms} ms` : '';
  }

  async function _poll() {
    clearTimeout(poll);
    if (!run) return;
    const mine = round;
    try {
      const r = await fetch(`/api/calibration?token=${encodeURIComponent(run.token)}`, { headers: { ...waxHeaders(), 'X-Wax-Zone': udn } });
      const j = await r.json();
      if (mine !== round) return;  // closed meanwhile
      if (!r.ok) {  // the run is gone (a server restart): say so, nothing more to follow
        run = null;
        _body(`<p class="text-sm text-danger">${esc(j.error || 'The calibration stopped')}</p>`);
        return;
      }
      run = j;
    } catch (e) { /* offline for a moment: next time */ }
    if (mine !== round) return;
    if (run.state === 'done' || run.state === 'error') {
      if (run.state === 'error') toast(run.error || 'The calibration stopped', 'error');
      _result();
      return;
    }
    _showProgress();
    poll = setTimeout(_poll, 400);
  }

  async function _tap(timeStamp) {
    if (!run || run.state !== 'playing') return;
    taps += 1;
    const mine = round;
    const btn = $('cal-tap');
    btn.classList.remove('hit');
    void btn.offsetWidth;  // restart the flash
    btn.classList.add('hit');
    const at = (performance.timeOrigin + timeStamp + (serverOffset || 0)) / 1000;  // when the finger came down
    try {
      const r = await _post('/api/calibration/tap', { token: run.token, at });
      if (mine !== round) return;
      run = { ...run, ...r };
    } catch (e) { /* a lost tap */ }
    _showProgress();
  }

  async function start() {
    const mine = ++round;
    const zone = udn;
    let began;
    taps = 0;
    run = null;  // the one before, with Try again
    if (serverOffset === null) await pollPlayer();  // the server's clock is needed to place the taps
    if (mine !== round) return;  // closed meanwhile: nothing has started
    _tapScreen();
    try {
      began = await _post('/api/calibration/start', {}, zone);
    } catch (e) {
      if (mine !== round) return;
      run = null;
      _body(`<p class="text-sm text-danger">${esc(e.message)}</p>`);
      return;
    }
    if (mine !== round) {  // closed meanwhile, maybe open again for another device: the music comes back
      _post('/api/calibration/finish', { token: began.token }, zone).catch(() => {});
      return;
    }
    run = began;
    _poll();
  }

  async function stop() {
    if (!run) return;
    const mine = round;
    let last = run;
    clearTimeout(poll);
    try { last = await _post('/api/calibration/finish', { token: run.token }); } catch (e) { /* already over */ }
    if (mine !== round) return;  // closed: the device may take seconds to answer, and the window may be another device's by now
    run = last;
    _result();
  }

  async function save() {
    const mine = round;
    const who = name;
    try {
      const r = await _post('/api/calibration/save', { token: run.token });
      toast(`Timing of ${who} set to ${r.delay_ms} ms`, 'success');
      if (mine === round) AppModal.hide('calibrate-modal');
      if (typeof renderDeviceSettings === 'function') renderDeviceSettings();
      pollPlayer();
    } catch (e) {
      toast(e.message, 'error');
    }
  }

  /** The window is closed, or opened for another device before it was gone: clicks that play stop, and the music comes back. */
  function _leave() {
    if (run?.state === 'playing') stop();
    run = null;
    round++;
    clearTimeout(poll);
  }

  function open(udn_, name_) {
    _leave();
    udn = udn_;
    name = name_;
    $('calibrate-title').textContent = `Timing of ${name}`;
    _intro();
    AppModal.show('calibrate-modal');
  }

  function init() {
    const modal = $('calibrate-modal');
    if (!modal) return;
    modal.addEventListener('modal:hidden', _leave);
    document.addEventListener('keydown', e => {
      if (!run || run.state !== 'playing' || AppModal.top() !== 'calibrate-modal') return;
      if (e.key === ' ' || e.key === 'Enter') {
        e.preventDefault();
        if (!e.repeat) _tap(e.timeStamp);
      }
    });
  }

  return { open, start, stop, save, init };
})();

Acts.of('Calibration', Calibration, 'open save start stop');
