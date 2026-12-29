// The backups, Google Drive and Discogs of the pretend server: nothing is written and nobody is asked. The demo site refuses all of it.
const { steady } = require('./steady.js');

const AWAY = 5000;  // ms a restart takes
const TYPED = 6000;  // ms until the code is entered at Google's page

/** The fake API, with backups that can be restored, and services that can be connected. `now`: the time in ms. */
function withCare(api, now = steady) {
  const none = new URLSearchParams();
  const extra = [];  // made before a restore
  const drive = { configured: false, client_id: '', connected: false, account: '', pending: null, error: '', backups: [] };
  const discogs = { configured: false, username: '', error: '', online: true, search: { running: false, done: 0, total: 0, found: 0 }, local: true };
  let away = 0, asked = 0;
  const ok = body => ({ status: 200, body });
  const no = (status, error) => ({ status, body: { error } });

  function backups() {
    if (drive.pending && now() - asked > TYPED) Object.assign(drive, { pending: null, connected: true, account: 'listener@example.com' });
    const s = api.handle('GET', '/api/backup', none, {}).body;
    const upload = s.settings.drive_on && s.backups[0];
    if (upload && drive.connected) drive.backups = [{ ...upload, where: 'drive', id: 'd1' }];
    return { ...s, backups: [...extra, ...s.backups], drive: { ...drive } };
  }

  function post(path, body) {
    if (path === '/api/backup/restore') {
      if (body.confirm !== 'RESTORE') return no(400, 'type RESTORE to confirm');
      const all = backups();
      const b = [...all.backups, ...all.drive.backups].find(x => x.name === body.name && x.where === body.where);
      if (!b) return no(404, 'no such backup');
      extra.unshift({ name: 'wax-player-before-restore-20261223-080000.zip', size: 2.4e6, created: now() / 1000, where: 'local', safety: true });
      away = now() + AWAY;
      return ok({ restored: b.name, created: b.created, safety: extra[0].name, restarting: true });
    }
    if (path === '/api/backup/drive/client') Object.assign(drive, { configured: true, client_id: body.client_id, connected: false, pending: null });
    if (path === '/api/backup/drive/connect') {
      if (!drive.configured) return no(409, 'add the Google API client first');
      drive.pending = { user_code: 'WAXP-LAYR', verification_url: 'https://www.google.com/device', expires: now() / 1000 + 1800, error: '' };
      asked = now();
    }
    if (path === '/api/backup/drive/disconnect') Object.assign(drive, { connected: false, account: '', backups: [] });
    return ok(backups());
  }

  return {
    ...api,
    handle: (method, path, params, body) => {
      if (now() < away) return no(503, 'wax-player starts again');
      if (path === '/api/backup' && method === 'GET') return ok(backups());
      if (path === '/api/backup/restore' || path.startsWith('/api/backup/drive/')) return post(path, body);
      if (path === '/api/backup/now' || path === '/api/backup/settings') {
        const r = api.handle(method, path, params, body);
        return r.status === 200 ? ok(backups()) : r;
      }
      if (path === '/api/discogs') return ok(discogs);
      if (path === '/api/discogs/token') {
        if (body.token === 'wrong') return no(401, 'Discogs refuses this token');
        Object.assign(discogs, { configured: true, username: 'listener', search: { running: false, done: 38, total: 38, found: 5 } });
        return ok(discogs);
      }
      if (path === '/api/discogs/forget') return ok(Object.assign(discogs, { configured: false, username: '', search: { running: false, done: 0, total: 0, found: 0 } }));
      return api.handle(method, path, params, body);
    },
  };
}

module.exports = { withCare };
