// ─────────────────────────────────────────────────────────────────
//  DEVICE TEST (server/devicetest.py): Settings > Devices, "Test this device". The server plays soft sounds and checks what the device
//  does; this page asks what only an ear or an eye can tell, and shows how each step went. The page asks for news about once a second:
//  that also tells the server somebody is there. Closed in the middle: the test stops, the music and the volume come back.
// ─────────────────────────────────────────────────────────────────

const DeviceTest = (() => {
  // The words are keys of texts (static/texts/), said when they are shown; the names of formats are the same in every language
  const STEPS = {
    flac: 'FLAC', mp3: 'MP3', wav: 'WAV', aiff: 'AIFF', hires: 'FLAC 24/96', pause: 'devicetest.step_pause', seek: 'devicetest.step_seek', next: 'devicetest.step_next',
    gapless: 'devicetest.step_gapless', stop: 'devicetest.step_stop', volume: 'devicetest.step_volume', screen: 'devicetest.step_screen', standby: 'devicetest.step_standby',
  };
  const ORDER = ['flac', 'mp3', 'wav', 'aiff', 'hires', 'pause', 'seek', 'next', 'gapless', 'volume', 'screen', 'stop', 'standby'];  // as they run
  // green: fine, orange: works but, red: does not work; grey says nothing about the device
  const RESULTS = {
    ok: ['bi-check2 text-success', ''], failed: ['bi-x-lg text-danger', 'devicetest.result_failed'], gap: ['bi-exclamation-lg text-warning', 'devicetest.result_gap'],
    off: ['bi-dash-lg text-outline', 'devicetest.result_off'], no: ['bi-dash-lg text-outline', 'devicetest.result_no'],
    skipped: ['bi-dash-lg text-outline', 'devicetest.result_skipped'], untested: ['bi-exclamation-lg text-warning', 'devicetest.result_untested'],
  };
  const VERDICTS = {
    pass: { icon: 'bi-check-circle-fill text-success', title: 'devicetest.pass', line: 'devicetest.pass_about', was: 'devicetest.was_pass' },
    limits: { icon: 'bi-exclamation-circle-fill text-warning', title: 'devicetest.limits', line: 'devicetest.limits_about', was: 'devicetest.was_limits' },
    problems: { icon: 'bi-x-circle-fill text-danger', title: 'devicetest.problems', line: 'devicetest.problems_about', was: 'devicetest.was_problems' },
  };
  const SCREEN = 'Device test';  // the title that the server gives the sound: the device shows it, so it is never translated
  const replay = ['replay', 'devicetest.play_again'];
  const counts = { q: 'devicetest.ask_beeps', a: [['0', 'devicetest.beeps_none'], ['2', '2'], ['3', '3'], ['4', '4'], ['5', '5']] };
  const QUESTIONS = {
    beeps: { ...counts, a: [...counts.a, replay] },
    again: { ...counts, q: 'devicetest.ask_again' },
    paused: { q: 'devicetest.ask_paused', a: [['yes', 'devicetest.yes'], ['no', 'devicetest.paused_no'], ['stopped', 'devicetest.paused_stopped'], replay] },
    pitch: { q: 'devicetest.ask_pitch', a: [['high', 'devicetest.pitch_high'], ['low', 'devicetest.pitch_low'], ['none', 'devicetest.pitch_none']] },
    ready: { q: 'devicetest.ask_ready', more: 'devicetest.ready_about', a: [['play', 'devicetest.ready_play']] },
    steady: { q: 'devicetest.ask_steady',
      a: [['steady', 'devicetest.steady_no'], ['gap', 'devicetest.steady_gap'], ['stopped', 'devicetest.steady_stopped'], replay] },
    quieter: { q: 'devicetest.ask_quieter', a: [['yes', 'devicetest.yes'], ['no', 'devicetest.no']] },
    screen: { q: 'devicetest.ask_screen', picture: true, a: [['yes', 'devicetest.yes'], ['no', 'devicetest.no'], ['none', 'devicetest.screen_none']] },
    standby: { q: 'devicetest.ask_standby', a: [['yes', 'devicetest.standby_yes'], ['skip', 'devicetest.standby_skip']] },
  };
  const LISTEN = {  // while it plays, before a question
    pause: 'devicetest.listen_pause', seek: 'devicetest.listen_seek', next: 'devicetest.listen_next', volume: 'devicetest.listen_volume', stop: 'devicetest.listen_stop',
  };
  const SOUNDS = {  // under the bar: what its mark is (server/devicetest.py, follow)
    gap: 'devicetest.mark_gap', jump: 'devicetest.mark_jump', quieter: 'devicetest.mark_quieter', pause: 'devicetest.mark_pause',
  };
  const PAUSE = { paused: 'devicetest.now_paused', again: 'devicetest.goes_on' };
  /** What a key says; a name that is no key ("FLAC", "2") stays as it is. */
  const _said = (key = '', values) => (key.startsWith('devicetest.') ? say(key, values) : key);
  const MODAL = 'devicetest-modal';
  let device = null;  // as /api/renderers gives it
  let run = null;
  let poll = null;
  let bar = null;     // the tone that plays, drawn: {kind, start (page clock, seconds), length, paused at, drawn}
  let round = 0;      // counts openings, closings and starts: an answer to one before is nothing for the window as it is now
  let shown = '';     // the question on the page: drawn once, so a tap is never lost to a redraw
  const $ = id => document.getElementById(id);

  function _modal() {
    if ($(MODAL)) return;
    const el = document.createElement('div');
    el.className = 'app-modal';
    el.id = MODAL;
    el.innerHTML = `
      <div class="app-modal-dialog">
        <div class="app-modal-content bg-surface rounded-xl overflow-hidden">
          <div class="p-5 space-y-4">
            <div class="flex items-center justify-between gap-3">
              <h3 id="devicetest-title" class="font-headline font-bold text-2xl text-on-surface"></h3>
              <button data-dismiss="modal" class="detail-overlay-btn shrink-0" aria-label="${esc(say('common.close'))}"><i class="bi bi-x-lg text-sm"></i></button>
            </div>
            <div id="devicetest-body"></div>
          </div>
        </div>
      </div>`;
    document.body.appendChild(el);
    el.addEventListener('modal:hidden', _leave);
  }

  /** The window is closed, or opened for another device before it was gone: the test that runs stops with it. */
  function _leave() {
    clearTimeout(poll);
    round++;
    if (run?.state === 'running') {
      _post('stop', { token: run.token }).then(() => toast(say('devicetest.stopped'))).catch(() => {});
    }
    run = null;
  }

  function _post(cmd, body, udn = device.udn) {
    return _filesPost(`/api/devicetest/${cmd}`, { udn, ...body });
  }

  const _body = html => { $('devicetest-body').innerHTML = html; };

  function _intro(error = '') {
    const off = !!(device.capabilities || {}).volume;
    const asleep = device.power === 'standby';  // woken first, apart from the start: the beeps never come as a surprise
    _body(`
      <p class="text-sm text-on-surface">${sayHtml('devicetest.intro', { device: device.name }, { device: v => `<b>${v}</b>` })}</p>
      <ul class="text-xs text-outline mt-3 space-y-1.5 list-disc pl-4">
        <li>${esc(say('devicetest.intro_back'))}</li>
        <li>${off ? sayHtml('devicetest.intro_amplifier', { first: say('devicetest.amplifier_first') }, { first: v => `<b class="text-on-surface">${v}</b>` })
          : esc(say('devicetest.intro_volume'))}</li>
        <li>${esc(say('devicetest.intro_private'))}</li>
      </ul>
      ${asleep ? `<p class="text-sm text-on-surface mt-4"><i class="bi bi-moon-stars text-outline mr-1.5" aria-hidden="true"></i>${esc(say('devicetest.asleep', { device: device.name }))}</p>` : ''}
      ${error ? `<p class="text-sm text-danger mt-3">${esc(error)}</p>` : ''}
      <div class="flex justify-end gap-2 mt-6">
        <button class="btn-ghost-new" data-dismiss="modal">${esc(say('common.cancel'))}</button>
        ${asleep ? `<button id="devicetest-wake" class="btn-primary-new" data-on-click="DeviceTest.wake()"><i class="bi bi-power"></i> ${esc(say('devicetest.wake'))}</button>`
          : `<button class="btn-primary-new" data-on-click="DeviceTest.start()"><i class="bi bi-play-fill"></i> ${esc(say('common.start'))}</button>`}
      </div>`);
  }

  /** The device again, as the server sees it now. */
  const _found = all => { device = all?.renderers?.find(r => r.udn === device.udn) || device; };

  // The page is reloaded or closed in the middle: the test ends with it, else the device stays busy until the server misses the page
  window.addEventListener('pagehide', () => {
    if (run?.state !== 'running') return;
    fetch('/api/devicetest/stop', { method: 'POST', keepalive: true, headers: waxHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ udn: device.udn, token: run.token }) }).catch(() => {});
  });

  async function wake() {
    const udn = device.udn;
    const b = $('devicetest-wake');
    b.disabled = true;
    b.textContent = say('devicetest.waking');  // a few seconds
    let error = '';
    let all = null;
    try {
      all = await _filesPost('/api/renderers/power', { udn, on: true });
    } catch (e) { error = e.message; }
    if (device.udn !== udn || run || !b.isConnected) return;  // another device's test was opened meanwhile
    _found(all);
    _first(error);
  }

  const _tested = () => (device.tested && VERDICTS[device.tested.verdict] && Object.keys(device.tested.steps || {}).length ? device.tested : null);

  /** The page before a test: what the last one here found, with each check to do again, or what the test is. */
  const _first = (error = '') => (_tested() ? _overview(error) : _intro(error));

  /** How each check went. `redo`: a button beside each, to do it again. */
  function _list(results, current = '', redo = false) {
    return `<ul class="grid grid-cols-1 sm:grid-cols-2 gap-x-6 gap-y-1.5 text-xs">${ORDER.map(s => {
      const [icon, note] = RESULTS[results[s]] || [s === current ? 'bi-volume-up-fill text-primary' : 'bi-circle text-outline-v', ''];
      const name = esc(_said(STEPS[s])), again = esc(say('devicetest.check_again', { check: _said(STEPS[s]) }));
      return `<li class="flex items-baseline gap-2" data-step="${s}" data-result="${esc(results[s] || '')}"><i class="bi ${icon}" aria-hidden="true"></i>
        <span class="${results[s] || s === current ? 'text-on-surface' : 'text-outline'}">${name}${note ? ` <span class="text-outline">· ${esc(say(note))}</span>` : ''}</span>${redo ? `<button class="devicetest-redo" data-check="${s}" title="${again}" aria-label="${again}"
          data-on-click="DeviceTest.start(this.dataset.check)"><i class="bi bi-arrow-repeat"></i></button>` : ''}</li>`;
    }).join('')}</ul>`;
  }

  function _running() {
    _body(`
      <div id="devicetest-ask" class="min-h-[8.5rem] pb-4" aria-live="polite"></div>
      <div id="devicetest-sound" class="devicetest-sound"  hidden>
        <div class="devicetest-bar" aria-hidden="true"><span class="devicetest-mark"></span><span class="devicetest-played"></span></div>
        <p class="devicetest-here"></p>
      </div>
      <div id="devicetest-steps" class="border-t border-outline-v/20 pt-4"></div>
      <div class="flex justify-end mt-5"><button class="btn-ghost-new" data-on-click="DeviceTest.stop()">${esc(say('devicetest.stop'))}</button></div>`);
    shown = '';
    bar = null;
    _show();
  }

  /** What plays, drawn: a bar at the place the device reports, or only whether the beeps are over. The page's news come late, never early:
   *  the earliest start is the closest. */
  function _sound() {
    const el = $('devicetest-sound');
    const s = run?.sound;
    if (!el) return;
    el.hidden = !s;
    if (!s) { bar = null; return; }
    const here = el.querySelector('.devicetest-here');
    const text = s.kind === 'beeps' ? say(s.over ? 'devicetest.all_beeps' : 'devicetest.playing') : s.paused ? say('devicetest.paused') : s.cut !== null && SOUNDS[s.kind] ? say(SOUNDS[s.kind]) : '';
    if (here.textContent !== text) here.innerHTML = text ? `<span>${esc(text)}</span>` : '';
    el.dataset.kind = s.kind;
    el.classList.toggle('is-on', s.kind === 'beeps' && !s.over);
    if (s.kind === 'beeps') { bar = null; return; }
    el.classList.toggle('has-mark', s.cut !== null);
    el.style.setProperty('--mark', `${100 * Math.min(1, (s.cut || 0) / s.length)}%`);
    const start = performance.now() / 1000 - s.at;
    const same = bar && bar.kind === s.kind;
    if (same && !s.paused && !bar.paused && start < bar.start + 1.5) {
      bar.start = Math.min(bar.start, start);
      return;
    }
    const going = !!bar;
    bar = { kind: s.kind, start, length: s.length, paused: s.paused ? s.at : 0, drawn: same && s.paused ? bar.drawn : s.at };  // new, also "Play again"
    if (!going) _draw();
  }

  function _draw() {
    const el = $('devicetest-sound');
    if (!bar || !run || !el) return;
    const at = Math.min(bar.paused || performance.now() / 1000 - bar.start, bar.length);
    bar.drawn += (at - bar.drawn) * 0.15;  // a better start moves it on softly
    el.style.setProperty('--played', `${(100 * bar.drawn / bar.length).toFixed(2)}%`);
    requestAnimationFrame(_draw);
  }

  function _show() {
    if (!run || !$('devicetest-ask')) return;
    _sound();
    const step = run.step === 'next' && run.results.next && !run.only ? 'volume' : run.step;
    $('devicetest-steps').innerHTML = _list(run.results, step);
    const phase = run.sound?.kind !== 'pause' ? '' : run.sound.paused ? 'paused' : run.sound.cut === null ? '' : 'again';
    const key = run.ask ? run.ask.id : `step:${step}:${phase}`;
    if (key === shown) return;
    shown = key;
    const q = run.ask && QUESTIONS[run.ask.kind];
    $('devicetest-ask').innerHTML = q ? `
      <p class="text-base text-on-surface text-center">${esc(say(q.q, { title: SCREEN }))}</p>
      ${q.more ? `<p class="text-sm text-outline text-center mt-2">${esc(say(q.more))}</p>` : ''}
      ${q.picture ? `<div class="devicetest-screen" role="img" aria-label="${esc(say('devicetest.screen_about'))}"><img src="/static/icons/icon-512.png" alt=""><span lang="en">${SCREEN}</span></div>` : ''}
      <div class="flex flex-wrap justify-center gap-2 mt-4">${q.a.map(([value, label]) =>
        `<button class="filter-chip" data-value="${value}" data-on-click="DeviceTest.answer(this.dataset.value)">${esc(_said(label))}</button>`).join('')}</div>`
      : `<p class="text-base text-on-surface text-center"><i class="bi bi-ear text-primary mr-2" aria-hidden="true"></i>${esc(_said(STEPS[step]))}…</p>
         <p class="text-sm text-on-surface text-center mt-2">${esc(say(PAUSE[phase] || LISTEN[step] || 'devicetest.listen'))}</p>`;
  }

  function verdictHtml(verdict, results, redo = false) {
    const v = VERDICTS[verdict];
    return `
      <div class="flex items-center gap-3 mb-4"><i class="bi ${v.icon} text-3xl" aria-hidden="true"></i>
        <div><p class="text-base text-on-surface">${esc(say(v.title))}</p><p class="text-xs text-outline">${esc(say(v.line))}</p></div></div>
      ${_list(results, '', redo)}`;
  }

  function _overview(error = '') {
    const t = _tested();
    const asleep = device.power === 'standby';
    _body(`${verdictHtml(t.verdict, t.steps, !asleep)}
      <p class="text-xs text-outline mt-4">${asleep ? `<i class="bi bi-moon-stars mr-1.5" aria-hidden="true"></i>${esc(say('devicetest.asleep_again', { device: device.name }))}`
        : `<i class="bi bi-arrow-repeat mr-1.5" aria-hidden="true"></i>${esc(say('devicetest.redo_about'))}${(device.capabilities || {}).volume ? ` ${esc(say('devicetest.redo_amplifier'))}` : ''}`}</p>
      ${error ? `<p class="text-sm text-danger mt-3">${esc(error)}</p>` : ''}
      <div class="flex flex-wrap justify-end gap-2 mt-6">
        ${asleep ? `<button id="devicetest-wake" class="btn-ghost-new" data-on-click="DeviceTest.wake()"><i class="bi bi-power"></i> ${esc(say('devicetest.wake'))}</button>`
          : `<button class="btn-ghost-new" data-on-click="DeviceTest.all()">${esc(say('devicetest.all_again'))}</button>`}
        <button class="btn-primary-new" data-on-click="DeviceTest.report()"><i class="bi bi-send"></i> ${esc(say('devicetest.send_more'))}</button>
      </div>`);
  }

  function _result() {
    device.tested = { ...device.tested, verdict: run.verdict, steps: run.results };
    _overview();
    if (typeof renderDeviceSettings === 'function') renderDeviceSettings();
  }

  // ── the report (server/devicereport.py): shown whole, then GitHub's form opens in the browser, filled in; the person sends it there ──

  async function report(udn = '') {
    if (udn && !await _load(udn)) return;
    let r;
    try {
      r = await _post('report', { firmware: $('devicetest-firmware')?.value || '' });
    } catch (e) {
      return toast(e.message, 'error');
    }
    $('devicetest-title').textContent = say('devicetest.send');
    _body(`
      <p class="text-sm text-on-surface">${esc(say('devicetest.report_about'))}</p>
      <textarea id="devicetest-report" readonly rows="9" spellcheck="false" aria-label="${esc(say('devicetest.report'))}"
        class="w-full mt-3 bg-surface-low border border-outline-v/40 rounded-md text-xs text-on-surface font-mono p-3">${esc(r.text)}</textarea>
      ${r.volume_off ? `<p class="text-xs text-outline mt-2">${esc(say('devicetest.report_volume'))}</p>` : ''}
      ${r.name_in_model ? `<p class="text-xs text-danger mt-2">${esc(say('devicetest.report_name'))}</p>` : ''}
      ${r.ask_firmware ? `
      <label class="flex flex-wrap items-center gap-3 mt-3 text-xs text-outline"><span>${esc(say('devicetest.firmware'))}</span>
        <input id="devicetest-firmware" maxlength="60" value="${esc(r.firmware)}" data-on-input="DeviceTest.firmware()"
          class="w-40 bg-surface border border-outline-v/40 rounded-md text-xs text-on-surface py-1 px-2"></label>` : ''}
      <p class="text-xs text-outline mt-3">${esc(say('devicetest.github_about'))}</p>
      <div class="flex flex-wrap justify-end gap-2 mt-6">
        <button class="btn-ghost-new" data-on-click="DeviceTest.copy()"><i class="bi bi-clipboard"></i> ${esc(say('devicetest.copy'))}</button>
        <a class="btn-primary-new" id="devicetest-send" href="${esc(r.url)}" target="_blank" rel="noopener noreferrer" data-on-click="DeviceTest.reported()"><i class="bi bi-github"></i> ${esc(say('devicetest.github'))}</a>
      </div>`);
    AppModal.show(MODAL, { staticBackdrop: true });
  }

  /** The report with the firmware that is being typed: only its text and the address, so nothing is drawn anew under a press on the button. */
  function firmware() {
    clearTimeout(typing);
    const wait = on => { if ($('devicetest-send')) $('devicetest-send').inert = on; };
    wait(true);  // no click, no Enter: it still has the letters of before
    typing = setTimeout(async () => {
      const said = $('devicetest-firmware')?.value;
      if (said === undefined) return;
      const r = await _post('report', { firmware: said }).catch(() => null);
      if ($('devicetest-firmware')?.value !== said) return;  // typed on, or closed
      wait(false);
      if (!r) return toast(say('devicetest.firmware_failed'), 'error');
      $('devicetest-report').value = r.text;
      $('devicetest-send').href = r.url;
    }, 250);
  }
  let typing = 0;

  async function copy() {
    const el = $('devicetest-report');
    if (await copyText(el.value)) toast(say('devicetest.copied'), 'success');
    else {
      el.focus();
      el.select();
      toast(say('devicetest.selected'));
    }
  }

  function reported() {
    _post('reported', {}).then(() => renderDeviceSettings()).catch(() => {});
  }

  async function _poll() {
    clearTimeout(poll);
    const token = run?.token;
    if (!token) return;
    try {
      const r = await fetch(`/api/devicetest?udn=${encodeURIComponent(device.udn)}&token=${encodeURIComponent(token)}`, { headers: waxHeaders() });
      const j = await r.json();
      if (run?.token !== token) return;  // closed meanwhile
      if (!r.ok) {  // the server restarted: nothing more to follow
        run = null;
        return _first(say('devicetest.broke_off'));
      }
      run = j;
    } catch (e) { /* offline for a moment: next time */ }
    if (run?.token !== token) return;
    if (run.state === 'running') {
      _show();
      poll = setTimeout(_poll, 700);
    } else if (run.state === 'done') {
      _result();
    } else {
      const why = run.error || say('devicetest.broke_off');
      run = null;
      _first(why);
    }
  }

  /** The whole test, or one check of it again. */
  async function start(step = '') {
    const mine = ++round;
    const { udn } = device;
    let began;
    run = null;
    document.querySelectorAll('#devicetest-body button:not([data-dismiss])').forEach(b => { b.disabled = true; });  // a double click is one start; every way on draws them anew
    $('devicetest-title').textContent = say('devicetest.title');
    try {
      began = await _post('start', step ? { step } : {}, udn);
    } catch (e) {
      const all = await apiGet('/api/renderers').catch(() => null);  // it may have gone to sleep since the page was opened
      if (mine !== round) return;
      _found(all);
      return (step ? _first : _intro)(device.power === 'standby' ? '' : e.message);
    }
    if (mine !== round) {  // closed meanwhile, maybe open again for another device: nobody would answer its questions
      _post('stop', { token: began.token }, udn).catch(() => {});
      return;
    }
    run = began;
    _running();
    poll = setTimeout(_poll, 300);
  }

  async function answer(value) {
    if (!run?.ask) return;
    const ask = run.ask.id;
    const mine = round;
    document.querySelectorAll('#devicetest-ask button').forEach(b => { b.disabled = true; });
    try {
      const r = await _post('answer', { token: run.token, ask, value });
      if (mine !== round) return;
      if (run) run = r;
    } catch (e) {
      if (mine !== round) return;
      toast(e.message, 'error');
      shown = '';  // the buttons again
    }
    clearTimeout(poll);
    poll = setTimeout(_poll, 150);
  }

  async function stop() {
    if (!run) return;
    clearTimeout(poll);
    const token = run.token;
    const mine = round;
    run = null;  // closing the page asks nothing more
    try { await _post('stop', { token }); } catch (e) { /* already over */ }
    if (mine === round) AppModal.hide(MODAL);
    toast(say('devicetest.stopped'));
  }

  async function _load(udn) {
    _leave();
    const all = await apiGet('/api/renderers').catch(() => null);
    device = all?.renderers.find(r => r.udn === udn);
    if (!device) toast(say('devicetest.not_loaded'), 'error');
    else _modal();
    return !!device;
  }

  async function open(udn) {
    if (!await _load(udn)) return;
    $('devicetest-title').textContent = say('devicetest.title');
    _first();
    AppModal.show(MODAL, { staticBackdrop: true });  // a tap beside it must not end the test
  }

  // ── certified models (server/certified.py): people who own one tested it, and their reports were read ──

  const _certified = whole => esc(say(whole ? 'devicetest.certified' : 'devicetest.certified_limits'));

  /** Beside a model's name, in the device picker. */
  function markHtml(d) {
    if (!d.certified || d.rooms?.length) return '';
    const whole = d.certified.status === 'certified';
    const text = _certified(whole);
    return ` <i class="bi ${whole ? 'bi-patch-check-fill text-primary' : 'bi-patch-check text-outline'}" role="img" title="${text}" aria-label="${text}"></i>`;
  }

  /** One line under the picker's list, for the device in use: once, a tap closes it for good. */
  function askHtml(devices) {
    const d = devices.find(r => r.selected && r.ask_test);
    if (!d) return '';
    return `
      <div data-ask-test class="flex items-center gap-3 mt-3 px-3 py-2 rounded-lg bg-surface-low text-xs text-outline">
        <span class="flex-1">${esc(say('devicetest.offer', { model: d.model || d.name }))}</span>
        <button class="text-primary hover:underline shrink-0" data-udn="${esc(d.udn)}" data-on-click="AppModal.hide('renderer-modal'); DeviceTest.open(this.dataset.udn)">${esc(say('devicetest.offer_test'))}</button>
        <button class="shrink-0 hover:text-on-surface" data-udn="${esc(d.udn)}" data-on-click="DeviceTest.later(this)" aria-label="${esc(say('devicetest.offer_later'))}"><i class="bi bi-x-lg"></i></button>
      </div>`;
  }

  async function later(btn) {
    try {
      await _filesPost('/api/devicetest/later', { udn: btn.dataset.udn });
      btn.closest('[data-ask-test]').remove();
    } catch (e) {
      toast(e.message, 'error');
    }
  }

  function _certifiedHtml(c) {
    if (!c) return '';
    const whole = c.status === 'certified';
    const known = ([s, v]) => v === 'gap' || v === 'off' || (STEPS[s] && RESULTS[v]);  // a newer server may know more checks
    const not = Object.entries(c.not_ok).filter(known).map(([s, v]) => (v === 'gap' ? say('devicetest.certified_gap')
      : v === 'off' ? say('devicetest.certified_off') : `${_said(STEPS[s])}: ${_said(RESULTS[v][1])}`));
    return `
      <div data-part="certified" class="w-full pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <i class="bi ${whole ? 'bi-patch-check-fill text-primary' : 'bi-patch-check text-outline'}" aria-hidden="true"></i>
        <span class="text-sm text-on-surface">${_certified(whole)}</span>
        · <a class="hover:underline" href="${esc(c.url)}" target="_blank" rel="noopener noreferrer">${esc(say('devicetest.tested_by', { n: c.people }))}</a>${c.firmware.length ? ` · ${esc(say('devicetest.certified_firmware', { versions: c.firmware.join(', ') }))}` : ''}
        ${not.length ? `<span class="block mt-1">${esc(not.join(' · '))}</span>` : ''}
      </div>`;
  }

  /** In Settings > Devices: offer the test, or what the last one here found. */
  function settingsHtml(d) {
    if (d.udn.startsWith('browser:')) return '';
    const t = d.tested && VERDICTS[d.tested.verdict] ? d.tested : null;
    const day = t && Texts.date(new Date(t.at * 1000), 'day_month');
    return `${_certifiedHtml(d.certified)}
      <div data-part="test" class="w-full flex flex-wrap items-center gap-x-4 gap-y-1 pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <span class="flex-1 min-w-[10rem]"><span class="text-sm text-on-surface">${esc(say('devicetest.name'))}</span> · ${t
          ? `<i class="bi ${VERDICTS[t.verdict].icon}" aria-hidden="true"></i> ${esc(say(VERDICTS[t.verdict].was, { day }))}`
          : `${d.certified ? '' : `${esc(say('devicetest.not_certified'))} `}${esc(say('devicetest.what_it_is'))}`}</span>
        ${t ? `<button class="text-primary hover:underline" data-udn="${esc(d.udn)}" data-on-click="DeviceTest.report(this.dataset.udn)">${esc(say(t.reported ? 'devicetest.sent_again' : 'devicetest.send'))}</button>` : ''}
        <button class="text-primary hover:underline" data-udn="${esc(d.udn)}" data-on-click="DeviceTest.open(this.dataset.udn)">${esc(say(t ? 'devicetest.test_again' : 'devicetest.title'))}</button>
      </div>`;
  }

  return { open, all: () => _intro(), start, wake, answer, stop, report, reported, firmware, copy, settingsHtml, verdictHtml, markHtml, askHtml, later };
})();

Acts.of('DeviceTest', DeviceTest, 'all answer copy firmware later open report reported start stop wake');
