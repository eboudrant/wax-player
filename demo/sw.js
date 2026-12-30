// Demo site service worker: wax-player's web UI runs unchanged, and this worker plays the part of the server.
// - /api/...           the fake API (demo/fake-api.js), with state kept in the Cache Storage between visits
// - /art/<hash>-*.jpg  the album's cover on the Cover Art Archive (the demo stores no images): from the archive's store, else by a redirect
// - /static/...        the UI files, from the site's own folder (GitHub Pages serves it under /<repo>/)
// - the site's page    the app (app.html), once this worker controls the page; index.html is only the loader
/* global WaxFakeData, WaxFakeApi, WaxCatalog, WaxDemoData */
importScripts('fake-data.js', 'catalog.js', 'demo-data.js', 'fake-api.js', 'release-notes.js');

// the demo collection: real albums (demo/catalog.js) with an invented owner's history (demo/demo-data.js)
const DATA = WaxDemoData.createDemoData(WaxCatalog, WaxFakeData);
DATA.releaseNotes = self.WaxReleaseNotes;  // the real ones: demo/build.py writes them from server/releases/

const BASE = new URL('./', self.registration.scope);  // e.g. https://user.github.io/wax-player/
const STATE_CACHE = 'wax-demo-state';
const STATE_URL = new URL('__demo_state', BASE).href;
// bump HISTORY_VERSION when demo-data.js makes another listening history: saved plays and listen ids would not match
const HISTORY_VERSION = 2;
const DATA_VERSION = `catalog-${WaxCatalog.length}-${WaxCatalog[0]?.release || ''}-h${HISTORY_VERSION}`;

let api = null;
const ready = (async () => {
  let saved = null;
  try {
    const r = await (await caches.open(STATE_CACHE)).match(STATE_URL);
    if (r) saved = await r.json();
  } catch (e) { /* first visit, or storage unavailable: start fresh */ }
  if (saved && saved.dataset !== DATA_VERSION) saved = null;  // the collection changed since the last visit: start over
  api = WaxFakeApi.createFakeApi(DATA, saved);
})();

let saveTimer = null;
function save() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(async () => {
    try {
      const cache = await caches.open(STATE_CACHE);
      await cache.put(STATE_URL, new Response(JSON.stringify({ ...api.state(), dataset: DATA_VERSION }), { headers: { 'Content-Type': 'application/json' } }));
    } catch (e) { /* the demo still works, it just forgets */ }
  }, 300);
}

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));

const json = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
const svg = hash => new Response(WaxFakeData.coverSvg(hash), { headers: { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'max-age=86400' } });
const cover = async (hash, size) => {
  const near = DATA.coverNear(hash, size), url = DATA.coverUrl(hash, size);
  if (near) {
    const r = await fetch(near, { credentials: 'omit', referrerPolicy: 'no-referrer' }).catch(() => null);
    if (r?.ok) return r;  // else that cover was replaced there, or the store does not answer: the archive says where it is now
  }
  return url ? Response.redirect(url, 302) : svg(hash);
};

async function apiResponse(request, url) {
  await ready;
  if (url.pathname === '/api/covers/image') {
    const u = url.searchParams.get('u') || '';
    return u.startsWith('https://coverartarchive.org/') ? Response.redirect(u, 302) : svg(u.slice(-16));
  }
  if (url.pathname === '/api/player/art') return json({ error: 'not found' }, 404);
  let body = {};
  if (request.method === 'POST') {
    try {
      body = await request.json();
    } catch (e) {
      body = {};
    }
  }
  const profile = request.headers.get('X-Wax-Profile');  // who listens in this page
  if (profile) url.searchParams.set('profile', profile);
  const res = api.handle(request.method, url.pathname, url.searchParams, body);
  if (res.changed) save();
  return json(res.body, res.status);
}

self.addEventListener('fetch', event => {
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin) return;  // the covers of the Cover Art Archive
  const inBase = url.pathname.startsWith(BASE.pathname);

  if (event.request.mode === 'navigate' && inBase && (url.pathname === BASE.pathname || url.pathname === `${BASE.pathname}index.html`)) {
    event.respondWith(fetch(new URL('app.html', BASE), { cache: 'no-cache' }));
    return;
  }
  if (url.pathname === `${BASE.pathname}__demo/reset` && event.request.method === 'POST') {
    event.respondWith((async () => {
      await ready;
      api.reset();
      await caches.delete(STATE_CACHE);
      return json({ ok: true });
    })());
    return;
  }
  if (url.pathname.startsWith('/api/')) {
    event.respondWith(apiResponse(event.request, url));
    return;
  }
  const art = url.pathname.match(/^\/art\/([a-z0-9]+)-(\d+)\.jpg$/);
  if (art) {
    event.respondWith(cover(art[1], Number(art[2])));
    return;
  }
  if (url.pathname.startsWith('/media/')) {
    event.respondWith(json({ error: 'the demo has no audio' }, 404));
    return;
  }
  if (url.pathname.startsWith('/static/') && BASE.pathname !== '/') {
    event.respondWith(fetch(new URL(url.pathname.slice(1) + url.search, BASE)));
  }
});
