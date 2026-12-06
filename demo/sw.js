// Demo site service worker: wax-player's web UI runs unchanged, and this worker plays the part of the server.
// - /api/...           the fake API (demo/fake-api.js), with state kept in the Cache Storage between visits
// - /art/<hash>-*.jpg  generated covers (demo/fake-data.js)
// - /static/...        the UI files, from the site's own folder (GitHub Pages serves it under /<repo>/)
// - the site's page    the app (app.html), once this worker controls the page; index.html is only the loader
/* global WaxFakeData, WaxFakeApi */
importScripts('fake-data.js', 'fake-api.js');

const BASE = new URL('./', self.registration.scope);  // e.g. https://user.github.io/wax-player/
const STATE_CACHE = 'wax-demo-state';
const STATE_URL = new URL('__demo_state', BASE).href;

let api = null;
const ready = (async () => {
  let saved = null;
  try {
    const r = await (await caches.open(STATE_CACHE)).match(STATE_URL);
    if (r) saved = await r.json();
  } catch (e) { /* first visit, or storage unavailable: start fresh */ }
  api = WaxFakeApi.createFakeApi(WaxFakeData, saved);
})();

let saveTimer = null;
function save() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(async () => {
    try {
      const cache = await caches.open(STATE_CACHE);
      await cache.put(STATE_URL, new Response(JSON.stringify(api.state()), { headers: { 'Content-Type': 'application/json' } }));
    } catch (e) { /* the demo still works, it just forgets */ }
  }, 300);
}

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));

const json = (body, status = 200) => new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' } });
const svg = hash => new Response(WaxFakeData.coverSvg(hash), { headers: { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'max-age=86400' } });

async function apiResponse(request, url) {
  await ready;
  if (url.pathname === '/api/covers/image') return svg((url.searchParams.get('u') || '').slice(-16));
  if (url.pathname === '/api/player/art') return json({ error: 'not found' }, 404);
  let body = {};
  if (request.method === 'POST') {
    try {
      body = await request.json();
    } catch (e) {
      body = {};
    }
  }
  const res = api.handle(request.method, url.pathname, url.searchParams, body);
  if (res.changed) save();
  return json(res.body, res.status);
}

self.addEventListener('fetch', event => {
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin) return;  // Tailwind, fonts, icons: straight from their CDN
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
  const art = url.pathname.match(/^\/art\/([a-z0-9]+)-\d+\.jpg$/);
  if (art) {
    event.respondWith(svg(art[1]));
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
