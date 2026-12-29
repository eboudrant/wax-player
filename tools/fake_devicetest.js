// The device test and the timing calibration of the pretend server: nothing sounds, and the demo site has neither. The test asks one question of a
// few kinds, a second or so after another, then says that the device works with limits.
const { steady } = require('./steady.js');

const STEPS = ['flac', 'mp3', 'wav', 'aiff', 'hires', 'pause', 'seek', 'next', 'gapless', 'stop', 'volume', 'screen', 'standby'];
const FOUND = { ...Object.fromEntries(STEPS.map(s => [s, 'ok'])), gapless: 'gap', aiff: 'failed', standby: 'skipped' };
const until = step => Object.fromEntries(STEPS.slice(0, STEPS.indexOf(step)).map(s => [s, FOUND[s]]));
const LONG = 12;  // seconds of the tone that is drawn

// [check, question, what plays, seconds]: a question waits for its answer, a sound goes on after a while
const WHOLE = [
  ['flac', '', { kind: 'beeps', over: false }, 1.5], ['flac', 'beeps', { kind: 'beeps', over: true }], ['seek', 'pitch', null], ['next', 'ready', null],
  ['next', '', { kind: 'gap', at: 4, cut: 6, length: LONG, paused: false }, 3], ['next', 'steady', null], ['screen', 'screen', null],
];

/** The fake API, with a device test and a calibration. `now`: the time in ms. */
function withDeviceTest(api, now = steady) {
  const none = new URLSearchParams();
  const tests = {}, later = new Set();
  let run = null, clicks = null;
  const ok = body => ({ status: 200, body });
  const no = (status, error) => ({ status, body: { error } });
  const renderers = () => {
    const r = api.handle('GET', '/api/renderers', none, {}).body;
    return { ...r, renderers: r.renderers.map(d => ({ ...d, tested: tests[d.udn] || d.tested || null, ask_test: !d.certified && !tests[d.udn] && !later.has(d.udn) })) };
  };

  function test() {
    const { steps, only } = run;
    const passed = (now() - run.since) / 1000;
    if (steps[run.at]?.[3] && passed > steps[run.at][3]) [run.at, run.since] = [run.at + 1, now()];
    const here = steps[run.at];
    const before = only ? tests[run.udn].steps : here ? until(here[0]) : FOUND;
    const results = { ...before };
    if (only && here) delete results[only];
    if (only && !here) results[only] = 'ok';
    const base = { token: run.token, error: '', only, steps: STEPS, results };
    if (!here) {
      if (run.state === 'running') tests[run.udn] = { verdict: 'limits', at: Math.floor(now() / 1000), steps: results };
      run.state = 'done';
      return { ...base, state: 'done', step: only || 'standby', ask: null, sound: null, verdict: 'limits' };
    }
    const sound = here[2]?.at === undefined ? here[2] : { ...here[2], at: here[2].at + passed };
    return { ...base, state: run.state, step: here[0], ask: here[1] ? { id: `q${run.at}`, kind: here[1] } : null, sound, verdict: '' };
  }

  function timing() {
    const at = (now() - clicks.since) / 1000;
    const enough = clicks.taps.length >= 6;
    if (at > 20) clicks.state = 'done';
    return {
      token: clicks.token, state: clicks.state, error: '', position: at, clicks: Array.from({ length: 16 }, (_, i) => 1 + i), length: 20,
      taps: clicks.taps.length, delay_ms: clicks.taps.length >= 3 ? 180 : null, spread_ms: clicks.taps.length >= 3 ? 12 : null, ok: enough,
    };
  }

  return {
    ...api,
    handle: (method, path, params, body) => {
      if (path === '/api/renderers') return ok(renderers());
      if (path === '/api/devicetest/start') {
        const only = body.step || '';
        if (only && !tests[body.udn]) return no(409, 'do the whole test first');
        run = { udn: body.udn, token: `t${Math.floor(now())}`, state: 'running', at: 0, since: now(), only, steps: only ? [[only, only === 'screen' ? 'screen' : 'beeps', null]] : WHOLE };
        return ok(test());
      }
      if (path === '/api/devicetest/report') {
        const text = JSON.stringify({ maker: 'Fernhill Audio', model: 'Stream 2', firmware: body.firmware || '', steps: tests[body.udn]?.steps || FOUND }, null, 2);
        return ok({ text, url: 'https://github.com/eboudrant/wax-player-certified', ask_firmware: true, firmware: body.firmware || '', volume_off: false, name_in_model: false });
      }
      if (path === '/api/devicetest/reported') return ok(renderers());
      if (path === '/api/devicetest/later') {
        later.add(body.udn);
        return ok(renderers());
      }
      if (path.startsWith('/api/devicetest')) {
        if (!run || run.token !== (body.token || params.get('token'))) return no(404, 'this test is over');
        if (path.endsWith('/stop')) run.state = 'stopped';
        if (path.endsWith('/answer') && run.steps[run.at]?.[1] && body.value !== 'replay') [run.at, run.since] = [run.at + 1, now()];
        return ok(test());
      }
      if (path === '/api/calibration/start') {
        clicks = { token: `c${Math.floor(now())}`, state: 'playing', since: now(), taps: [] };
        return ok(timing());
      }
      if (path.startsWith('/api/calibration')) {
        if (!clicks || clicks.token !== (body.token || params.get('token'))) return no(404, 'this calibration is over');
        if (path.endsWith('/save')) return ok({ ok: true });
        if (path.endsWith('/tap') && clicks.state === 'playing') clicks.taps.push(body.at);
        if (path.endsWith('/finish')) clicks.state = 'done';
        return ok(timing());
      }
      return api.handle(method, path, params, body);
    },
  };
}

module.exports = { withDeviceTest };
