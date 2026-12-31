// ─────────────────────────────────────────────────────────────────
//  DEVICE TEST (server/devicetest.py): Settings > Devices, "Test this device". The server plays soft sounds and checks what the device
//  does; this page asks what only an ear or an eye can tell, and shows how each step went. The page asks for news about once a second:
//  that also tells the server somebody is there. Closed in the middle: the test stops, the music and the volume come back.
// ─────────────────────────────────────────────────────────────────

const DeviceTest = (() => {
  const STEPS = {
    flac: 'FLAC', mp3: 'MP3', wav: 'WAV', aiff: 'AIFF', hires: 'FLAC 24/96', pause: 'Pause and resume', seek: 'Seek', next: 'Next track',
    gapless: 'No gap between tracks', stop: 'Stop', volume: 'Volume', screen: 'Title and picture on its screen', standby: 'Standby and wake',
  };
  const ORDER = ['flac', 'mp3', 'wav', 'aiff', 'hires', 'pause', 'seek', 'next', 'gapless', 'volume', 'screen', 'stop', 'standby'];  // as they run
  // green: fine, orange: works but, red: does not work; grey says nothing about the device
  const RESULTS = {
    ok: ['bi-check2 text-success', ''], failed: ['bi-x-lg text-danger', 'does not work'], gap: ['bi-exclamation-lg text-warning', 'a short gap'],
    off: ['bi-dash-lg text-outline', "turned off in the device's settings"], no: ['bi-dash-lg text-outline', 'not on this device'],
    skipped: ['bi-dash-lg text-outline', 'skipped'], untested: ['bi-exclamation-lg text-warning', 'could not be tried'],
  };
  const VERDICTS = {
    pass: { icon: 'bi-check-circle-fill text-success', title: 'All good', line: 'Everything Wax Player needs works on this device.' },
    limits: { icon: 'bi-exclamation-circle-fill text-warning', title: 'Works, with limits', line: 'Music plays on this device. What does not work is marked below.' },
    problems: { icon: 'bi-x-circle-fill text-danger', title: 'Problems', line: 'This device does not play well with Wax Player yet.' },
  };
  const counts = { q: 'How many beeps did you hear?', a: [['0', 'None'], ['2', '2'], ['3', '3'], ['4', '4'], ['5', '5']] };
  const QUESTIONS = {
    beeps: { ...counts, a: [...counts.a, ['replay', 'Play again']] },
    again: { ...counts, q: 'Once more: how many beeps now?' },
    paused: { q: 'Did the tone stop for a moment, then go on?',
      a: [['yes', 'Yes'], ['no', 'No, it kept playing'], ['stopped', 'It never came back'], ['replay', 'Play again']] },
    pitch: { q: 'It jumped ahead. Is the tone high or low now?', a: [['high', 'High'], ['low', 'Low'], ['none', 'I hear nothing']] },
    ready: { q: 'Now a gap between two tracks',
      more: 'You will hear one long tone, about 20 seconds. It is two tracks: at the line on the bar, the second takes over. Listen whether the tone breaks off there, even for a moment.',
      a: [['play', 'Play it']] },
    steady: { q: 'Did the tone break off at the line?',
      a: [['steady', 'No, one long tone'], ['gap', 'Yes, for a moment'], ['stopped', 'Yes, and it never came back'], ['replay', 'Play again']] },
    quieter: { q: 'Did it get quieter?', a: [['yes', 'Yes'], ['no', 'No']] },
    screen: { q: "Does the device's own screen show \"Device test\" and a picture?", picture: true, a: [['yes', 'Yes'], ['no', 'No'], ['none', 'It has no screen']] },
    standby: { q: 'Last one: may it go to standby and wake up again? Its amplifier may click.', a: [['yes', 'Yes, try it'], ['skip', 'Skip']] },
  };
  const LISTEN = {  // while it plays, before a question
    pause: 'A low tone plays. In a moment it pauses by itself.', seek: 'The tone jumps ahead: listen whether it is high or low.',
    next: 'One long tone. Does it break off at the line?', volume: 'A tone, then it should get quieter.', stop: 'It goes quiet.',
  };
  const SOUNDS = {  // under the bar: what its mark is (server/devicetest.py, follow)
    gap: 'second track', jump: 'jumps to here', quieter: 'turned down here', pause: 'paused here',
  };
  const PAUSE = { paused: 'Paused now: it should be quiet.', again: 'It goes on: you should hear the tone again.' };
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
              <button data-dismiss="modal" class="detail-overlay-btn shrink-0" aria-label="Close"><i class="bi bi-x-lg text-sm"></i></button>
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
      _post('stop', { token: run.token }).then(() => toast('Test stopped: your music is back')).catch(() => {});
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
      <p class="text-sm text-on-surface">Wax Player plays soft beeps on <b>${esc(device.name)}</b> and asks what you hear. It takes about 4 minutes: stay near it.</p>
      <ul class="text-xs text-outline mt-3 space-y-1.5 list-disc pl-4">
        <li>What plays now stops and comes back afterwards, at the same place.</li>
        <li>${off ? 'Wax Player cannot change the volume here: <b class="text-on-surface">turn your amplifier down first</b>, then up until you hear the beeps.'
          : 'The volume is never turned up. If it is loud now, turn it down first.'}</li>
        <li>Nothing is sent anywhere. You may send the result yourself afterwards.</li>
      </ul>
      ${asleep ? `<p class="text-sm text-on-surface mt-4"><i class="bi bi-moon-stars text-outline mr-1.5" aria-hidden="true"></i>${esc(device.name)} is asleep.</p>` : ''}
      ${error ? `<p class="text-sm text-danger mt-3">${esc(error)}</p>` : ''}
      <div class="flex justify-end gap-2 mt-6">
        <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
        ${asleep ? '<button id="devicetest-wake" class="btn-primary-new" data-on-click="DeviceTest.wake()"><i class="bi bi-power"></i> Wake it up</button>'
          : '<button class="btn-primary-new" data-on-click="DeviceTest.start()"><i class="bi bi-play-fill"></i> Start</button>'}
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
    b.textContent = 'Waking up…';  // a few seconds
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
      return `<li class="flex items-baseline gap-2" data-step="${s}" data-result="${esc(results[s] || '')}"><i class="bi ${icon}" aria-hidden="true"></i>
        <span class="${results[s] || s === current ? 'text-on-surface' : 'text-outline'}">${STEPS[s]}${note ? ` <span class="text-outline">· ${note}</span>` : ''}</span>${redo ? `<button class="devicetest-redo" data-check="${s}" title="Check again: ${STEPS[s]}" aria-label="Check again: ${STEPS[s]}"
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
      <div class="flex justify-end mt-5"><button class="btn-ghost-new" data-on-click="DeviceTest.stop()">Stop the test</button></div>`);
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
    const text = s.kind === 'beeps' ? (s.over ? 'That was all of them' : 'Playing…') : s.paused ? 'paused' : s.cut === null ? '' : SOUNDS[s.kind];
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
      <p class="text-base text-on-surface text-center">${esc(q.q)}</p>
      ${q.more ? `<p class="text-sm text-outline text-center mt-2">${esc(q.more)}</p>` : ''}
      ${q.picture ? `<div class="devicetest-screen" role="img" aria-label="What to look for"><img src="/static/icons/icon-512.png" alt=""><span>Device test</span></div>` : ''}
      <div class="flex flex-wrap justify-center gap-2 mt-4">${q.a.map(([value, label]) =>
        `<button class="filter-chip" data-value="${value}" data-on-click="DeviceTest.answer(this.dataset.value)">${esc(label)}</button>`).join('')}</div>`
      : `<p class="text-base text-on-surface text-center"><i class="bi bi-ear text-primary mr-2" aria-hidden="true"></i>${esc(STEPS[step])}…</p>
         <p class="text-sm text-on-surface text-center mt-2">${PAUSE[phase] || LISTEN[step] || 'Listen: a question follows.'}</p>`;
  }

  function verdictHtml(verdict, results, redo = false) {
    const v = VERDICTS[verdict];
    return `
      <div class="flex items-center gap-3 mb-4"><i class="bi ${v.icon} text-3xl" aria-hidden="true"></i>
        <div><p class="text-base text-on-surface">${v.title}</p><p class="text-xs text-outline">${v.line}</p></div></div>
      ${_list(results, '', redo)}`;
  }

  function _overview(error = '') {
    const t = _tested();
    const asleep = device.power === 'standby';
    _body(`${verdictHtml(t.verdict, t.steps, !asleep)}
      <p class="text-xs text-outline mt-4">${asleep ? `<i class="bi bi-moon-stars mr-1.5" aria-hidden="true"></i>${esc(device.name)} is asleep: wake it up to check something again.`
        : `<i class="bi bi-arrow-repeat mr-1.5" aria-hidden="true"></i>does one check again, on its own.${(device.capabilities || {}).volume ? ' Turn your amplifier down first.' : ''}`}</p>
      ${error ? `<p class="text-sm text-danger mt-3">${esc(error)}</p>` : ''}
      <div class="flex flex-wrap justify-end gap-2 mt-6">
        ${asleep ? '<button id="devicetest-wake" class="btn-ghost-new" data-on-click="DeviceTest.wake()"><i class="bi bi-power"></i> Wake it up</button>'
          : '<button class="btn-ghost-new" data-on-click="DeviceTest.all()">Test everything again</button>'}
        <button class="btn-primary-new" data-on-click="DeviceTest.report()"><i class="bi bi-send"></i> Send the report…</button>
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
    $('devicetest-title').textContent = 'Send the report';
    _body(`
      <p class="text-sm text-on-surface">Good or bad, it helps: others see whether this model works, and it can be certified. This is all that is sent:</p>
      <textarea id="devicetest-report" readonly rows="9" spellcheck="false" aria-label="The report"
        class="w-full mt-3 bg-surface-low border border-outline-v/40 rounded-md text-xs text-on-surface font-mono p-3">${esc(r.text)}</textarea>
      ${r.volume_off ? `<p class="text-xs text-outline mt-2">The volume is off in your device's settings. That is your choice, not a fault: the report only says that this model's volume can be turned on or off.</p>` : ''}
      ${r.name_in_model ? `<p class="text-xs text-danger mt-2">The model carries the name you see for this device. If that name is personal, do not send the report.</p>` : ''}
      ${r.ask_firmware ? `
      <label class="flex flex-wrap items-center gap-3 mt-3 text-xs text-outline"><span>Firmware, if you know it (the maker's app says it)</span>
        <input id="devicetest-firmware" maxlength="60" value="${esc(r.firmware)}" data-on-input="DeviceTest.firmware()"
          class="w-40 bg-surface border border-outline-v/40 rounded-md text-xs text-on-surface py-1 px-2"></label>` : ''}
      <p class="text-xs text-outline mt-3">GitHub opens with the report filled in, and you press Create there. You need a GitHub account. The report is public, with your GitHub name.</p>
      <div class="flex flex-wrap justify-end gap-2 mt-6">
        <button class="btn-ghost-new" data-on-click="DeviceTest.copy()"><i class="bi bi-clipboard"></i> Copy</button>
        <a class="btn-primary-new" id="devicetest-send" href="${esc(r.url)}" target="_blank" rel="noopener noreferrer" data-on-click="DeviceTest.reported()"><i class="bi bi-github"></i> Open GitHub</a>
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
      if (!r) return toast('The firmware could not be added to the report', 'error');
      $('devicetest-report').value = r.text;
      $('devicetest-send').href = r.url;
    }, 250);
  }
  let typing = 0;

  async function copy() {
    const el = $('devicetest-report');
    if (await copyText(el.value)) toast('Report copied', 'success');
    else {
      el.focus();
      el.select();
      toast('Report selected, copy it with the keyboard');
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
        return _first('The test stopped before its end.');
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
      const why = run.error || 'The test stopped before its end.';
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
    $('devicetest-title').textContent = 'Test this device';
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
    toast('Test stopped: your music is back');
  }

  async function _load(udn) {
    _leave();
    const all = await apiGet('/api/renderers').catch(() => null);
    device = all?.renderers.find(r => r.udn === udn);
    if (!device) toast('Could not load the device', 'error');
    else _modal();
    return !!device;
  }

  async function open(udn) {
    if (!await _load(udn)) return;
    $('devicetest-title').textContent = 'Test this device';
    _first();
    AppModal.show(MODAL, { staticBackdrop: true });  // a tap beside it must not end the test
  }

  // ── certified models (server/certified.py): people who own one tested it, and their reports were read ──

  const _people = n => `${n} ${n === 1 ? 'person' : 'people'}`;

  /** Beside a model's name, in the device picker. */
  function markHtml(d) {
    if (!d.certified || d.rooms?.length) return '';
    const whole = d.certified.status === 'certified';
    const text = whole ? 'Certified for Wax Player' : 'Works with Wax Player, with limits';
    return ` <i class="bi ${whole ? 'bi-patch-check-fill text-primary' : 'bi-patch-check text-outline'}" role="img" title="${text}" aria-label="${text}"></i>`;
  }

  /** One line under the picker's list, for the device in use: once, a tap closes it for good. */
  function askHtml(devices) {
    const d = devices.find(r => r.selected && r.ask_test);
    if (!d) return '';
    return `
      <div data-ask-test class="flex items-center gap-3 mt-3 px-3 py-2 rounded-lg bg-surface-low text-xs text-outline">
        <span class="flex-1">${esc(d.model || d.name)} is not certified yet. Test it? About 4 minutes, soft beeps.</span>
        <button class="text-primary hover:underline shrink-0" data-udn="${esc(d.udn)}" data-on-click="AppModal.hide('renderer-modal'); DeviceTest.open(this.dataset.udn)">Test it</button>
        <button class="shrink-0 hover:text-on-surface" data-udn="${esc(d.udn)}" data-on-click="DeviceTest.later(this)" aria-label="Do not ask again for this device"><i class="bi bi-x-lg"></i></button>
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
    const not = Object.entries(c.not_ok).map(([s, v]) => (v === 'gap' ? 'A short gap between tracks'
      : v === 'off' ? "The volume can be turned on or off in the device's settings" : `${STEPS[s]}: ${RESULTS[v][1]}`));
    return `
      <div data-part="certified" class="w-full pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <i class="bi ${whole ? 'bi-patch-check-fill text-primary' : 'bi-patch-check text-outline'}" aria-hidden="true"></i>
        <span class="text-sm text-on-surface">${whole ? 'Certified for Wax Player' : 'Works with Wax Player, with limits'}</span>
        · <a class="hover:underline" href="${esc(c.url)}" target="_blank" rel="noopener noreferrer">tested by ${_people(c.people)}</a>${c.firmware.length ? ` · firmware ${esc(c.firmware.join(', '))}` : ''}
        ${not.length ? `<span class="block mt-1">${esc(not.join(' · '))}</span>` : ''}
      </div>`;
  }

  /** In Settings > Devices: offer the test, or what the last one here found. */
  function settingsHtml(d) {
    if (d.udn.startsWith('browser:')) return '';
    const t = d.tested && VERDICTS[d.tested.verdict] ? d.tested : null;
    const day = t && new Date(t.at * 1000).toLocaleDateString(undefined, { day: 'numeric', month: 'long' });
    return `${_certifiedHtml(d.certified)}
      <div data-part="test" class="w-full flex flex-wrap items-center gap-x-4 gap-y-1 pt-2 mt-2 border-t border-outline-v/20 text-xs text-outline">
        <span class="flex-1 min-w-[10rem]"><span class="text-sm text-on-surface">Device test</span> · ${t
          ? `<i class="bi ${VERDICTS[t.verdict].icon}" aria-hidden="true"></i> tested on ${esc(day)}: ${VERDICTS[t.verdict].title.toLowerCase()}`
          : `${d.certified ? '' : 'not certified yet. '}What works with Wax Player: about 4 minutes, soft beeps`}</span>
        ${t ? `<button class="text-primary hover:underline" data-udn="${esc(d.udn)}" data-on-click="DeviceTest.report(this.dataset.udn)">${t.reported ? 'Report opened on GitHub: again' : 'Send the report'}</button>` : ''}
        <button class="text-primary hover:underline" data-udn="${esc(d.udn)}" data-on-click="DeviceTest.open(this.dataset.udn)">${t ? 'Test again' : 'Test this device'}</button>
      </div>`;
  }

  return { open, all: () => _intro(), start, wake, answer, stop, report, reported, firmware, copy, settingsHtml, verdictHtml, markHtml, askHtml, later };
})();

Acts.of('DeviceTest', DeviceTest, 'all answer copy firmware later open report reported start stop wake');
