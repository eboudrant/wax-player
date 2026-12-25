// The music folders of the pretend server, and its first setup: on the demo site neither can be changed. A few folders to look in, all invented.
const TREE = { '/': ['home', 'volume1'], '/home': [], '/volume1': ['music', 'photos'], '/volume1/music': ['Bandcamp', 'Vinyl Rips'], '/volume1/music/Bandcamp': [], '/volume1/music/Vinyl Rips': [], '/volume1/photos': [] };

/** The fake API, with folders that can be added and removed. `fresh`: a new server, that has no music until its setup is finished. */
function withFolders(api, { fresh = false } = {}) {
  const none = new URLSearchParams();
  const first = api.handle('GET', '/api/libraries', none, {}).body;
  let folders = fresh ? [] : first.folders;
  let needed = fresh;
  let online = true;
  const ok = body => ({ status: 200, body });
  const no = error => ({ status: 400, body: { error } });
  return {
    ...api,
    handle: (method, path, params, body) => {
      const now = () => ok({ ...api.handle('GET', '/api/libraries', none, {}).body, folders });
      if (path === '/api/libraries') return now();
      if (path === '/api/fs') {
        const asked = params.get('path') || '/volume1/music';
        const at = asked === '~' ? '/home' : asked;
        if (!TREE[at]) return no(`not a folder: ${at}`);
        return ok({ path: at, parent: at === '/' ? null : at.replace(/\/[^/]*$/, '') || '/', folders: TREE[at] });
      }
      if (path === '/api/libraries/add') {
        if (folders.some(f => f.path === body.path)) return no('this folder is already in the library');
        folders = [...folders, { name: folders.length ? `folder-${folders.length}` : '', path: body.path, display: body.path, primary: !folders.length, available: true, tracks: 0 }];
        return now();
      }
      if (path === '/api/libraries/remove') {
        folders = folders.filter(f => f.name !== body.name);
        return now();
      }
      if (path === '/api/setup') return ok({ needed, folders, metadata_online: online, metadata_online_locked: false, version: 'demo' });
      if (path === '/api/setup/finish') {
        needed = false;
        online = body.metadata_online;
        return ok({ needed });
      }
      const r = api.handle(method, path, params, body);
      if (!needed) return r;
      if (path === '/api/status') return ok({ ...r.body, albums: 0, tracks: 0 });
      return path === '/api/albums' ? ok([]) : r;
    },
  };
}

module.exports = { withFolders };
