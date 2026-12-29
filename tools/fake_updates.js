// The new versions and the release notes of the pretend server: once GitHub is asked there is a newer one, and it can update itself and restart. Nothing is downloaded. The demo site is no release: it has none of it.
const { steady } = require('./steady.js');

const RELEASES = 'https://github.com/eboudrant/wax-player/releases';
const NAMES = { '26.8.0': 'app-2026.8', '26.9.0': 'app-2026.9', '26.10.0': 'app-2026.10' };
const TIMES = [['asked', 1500], ['downloading', 2500], ['checking', 1500], ['starting', 4000]];  // ms of each step; it is away during the last one

const NOTES = [
  { version: '26.10.0', name: 'app-2026.10', date: '2026-12-01', installed: false, soon: 'Longer nights with more music.', also: [{ title: '', text: 'Covers open faster.', show: '', for: '' }],
    items: [
      { title: 'Your music on the balcony', text: 'The page now opens in a second, also far from the router.', show: '', for: '' },
      { title: 'Calmer VU meters', text: 'The needles move with the music, not before it.', show: 'Meter sensitivity', for: '' },
    ] },
  { version: '26.9.0', name: 'app-2026.9', date: '2026-11-20', installed: true, soon: '', also: [{ title: '', text: 'Tap the name to go to the top.', show: '', for: '' }],
    items: [
      { title: 'A more fluid experience', text: 'The player, the covers and the album pages open and close in one smooth movement.', show: '#now', for: '' },
      { title: 'Shortcuts', text: 'The button with three dots is on every page.', show: '#library', for: '' },
      { title: 'How often to look for new music', text: 'The folders are looked at as often as you like.', show: 'Look for new music', for: '' },
    ] },
];

/** The fake API of a server that can update itself. `now`: the time in ms. */
function withUpdates(api, now = steady) {
  let current = '26.9.0', previous = '26.8.0', result = null, run = null, left = false, latest = '26.9.0', checked = now() / 1000 - 7200;
  const started = now() / 1000 - 86400 * 20;
  const ok = body => ({ status: 200, body });
  const no = (status, error) => ({ status, body: { error } });

  /** The step under way; once they are all over, the other version runs. */
  function step() {
    if (!run) return null;
    let t = now() - run.at;
    for (const [state, ms] of TIMES) {
      if (t < ms) return { state, to: run.to, at: run.at / 1000 };
      t -= ms;
    }
    result = { from: current, to: run.to, outcome: run.back ? 'went_back' : 'updated', message: '', at: now() / 1000, log: [] };
    [previous, current, left, run] = [run.back ? '' : current, run.to, run.back, null];
    return null;
  }

  function state() {
    const s = step(), newer = current !== latest;
    return {
      current, names: NAMES, release: true, docker: true, started, check: { on: true, locked: false, offline: false, checked, error: '' },
      latest, published: 1796083200, url: `${RELEASES}/tag/v${latest}`, releases: RELEASES, newer,
      self_update: true, image: 'base-2026.1', image_built: 1790000000, base: 1, base_name: 'base-2026.1', base_fix: '', base_latest: true, needs_base: 0, needs_base_name: '', needs_image: false,
      large_change: '', skipped: newer && left ? 'left' : '', previous, data_from: '', trial: false, step: s, result, old_task: false,
      can_update: newer && !s, can_go_back: !!previous && !s, local: true, auto: { available: true, on: false, time: '04:00', why: '', next: 0, urgent: false, last: false },
    };
  }

  return {
    ...api,
    handle: (method, path, params, body) => {
      if (step()?.state === 'starting') return no(503, 'wax-player starts again');
      if (path === '/api/update' && method === 'GET') return ok(state());
      if (path === '/api/update/notes') return ok({ releases: NOTES.map(r => ({ ...r, installed: r.version !== '26.10.0' || current === '26.10.0' })) });
      if (path === '/api/update/check') {
        [checked, latest] = [now() / 1000, '26.10.0'];
        return ok(state());
      }
      if (path === '/api/update' || path === '/api/update/back') {
        const s = state(), back = path.endsWith('/back');
        if (body.confirm !== body.version) return no(400, 'confirm the version');
        if (!(back ? s.can_go_back : s.can_update) || body.version !== (back ? previous : s.latest)) return no(409, 'an update is already on its way');
        run = { to: body.version, back, at: now() };
        return ok(state());
      }
      if (path === '/api/update/auto/not') return ok(state());
      const r = api.handle(method, path, params, body);
      if (path === '/api/hello' && r.status === 200) return ok({ ...r.body, version: current });
      return r;
    },
  };
}

module.exports = { withUpdates };
