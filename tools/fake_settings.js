// GET /api/settings of the pretend server, as server/settingslist.py makes it: the same server/settingslist.json, with the values of the demo's
// fake API. For shared/examples and tests: the page has its own Settings, so the demo site does not need it.
const PAGES = require('../server/settingslist.json');

const EMPTY = { help: '', words: '', choices: [], min: 0, max: 0, step: 0, says: {}, large: false, off: '', with: {} };
const ROW_BYTES = 360;  // server/history.py

function settings(ask) {
  const { renderers, queue_mode, queue_auto } = ask('/api/renderers');
  const h = ask('/api/history/usage'), b = ask('/api/backup').settings;
  const values = {
    queue_mode: queue_auto ? 'auto' : queue_mode, scan_check: ask('/api/libraries').scan.check_min ?? 5, history_limit: h.limit_mb,
    backup_daily: b.local_on, backup_time: b.time, backup_keep: b.keep, backup_library: b.include_library, update_check: false,
    small_stream: ask('/api/settings/small_stream').on,
  };
  const off = { update_check: 'Turned off for this server (UPDATE_CHECK=0).' };
  const question = (id, mb) => {
    const gone = id === 'history_limit' && mb ? h.listens - Math.floor(mb * 1e6 / ROW_BYTES) : 0;
    return gone > 0 ? `This removes your ${gone.toLocaleString('en')} oldest listens.` : '';
  };
  const filled = (list, now, why, extra) => list.filter(s => s.id in now).map(({ home: _, ...s }) => ({
    ...EMPTY, ...s, choices: (s.choices || []).map(c => ({ help: '', ask: question(s.id, c.value), ...c })), value: now[s.id], off: why[s.id] || '', with: extra,
  }));
  const device = r => ({
    max_volume: r.max_volume, idle_sleep: r.idle_sleep, levelling: r.levelling,
    meter_delay: r.meters.delay_ms, meter_sensitivity: r.meters.sensitivity, meter_power: r.meters.power_w,
  });
  return {
    at_home: true,
    pages: PAGES.map(({ id, name, groups }) => ({
      id, name,
      groups: groups.flatMap(g => (g.each
        ? renderers.map(r => ({ name: r.name, about: [r.manufacturer, r.model].filter(Boolean).join(' '), device: r.udn, settings: filled(g.settings, device(r), {}, { udn: r.udn }) }))
        : [{ name: '', about: '', device: '', settings: filled(g.settings, values, off, {}) }])),
    })),
  };
}

/** The fake API, with /api/settings. */
function withSettings(api) {
  const none = new URLSearchParams();
  return {
    ...api,
    handle: (method, path, params, body) => (method === 'GET' && path === '/api/settings'
      ? { status: 200, body: settings(p => api.handle('GET', p, none, {}).body) }
      : api.handle(method, path, params, body)),
  };
}

module.exports = { withSettings };
