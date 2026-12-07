// ─────────────────────────────────────────────────────────────────
//  API: the browser only talks to wax-player (fat server, thin client)
// ─────────────────────────────────────────────────────────────────

// Each browser has an id (kept in localStorage) and plays on the device it chose (server/player.py zones). Player
// requests name both, so the server answers about that device: X-Wax-Client and X-Wax-Zone.
const WAX_CLIENT = (() => {
  let v = localStorage.getItem('wp.browserId');
  if (!v || !/^[A-Za-z0-9_-]{8,64}$/.test(v)) {
    v = Array.from(crypto.getRandomValues(new Uint8Array(12)), b => b.toString(16).padStart(2, '0')).join('');
    localStorage.setItem('wp.browserId', v);
  }
  return v;
})();

const WaxZone = {
  get: () => localStorage.getItem('wp.zone') || '',
  set: udn => { if (udn) localStorage.setItem('wp.zone', udn); else localStorage.removeItem('wp.zone'); },
};

function waxHeaders(extra = {}) {
  return { 'X-Wax-Client': WAX_CLIENT, 'X-Wax-Zone': WaxZone.get(), ...extra };
}

async function apiGet(path) {
  const r = await fetch(path, { cache: 'no-store', headers: waxHeaders() });
  if (!r.ok) throw new Error(`${path}: ${r.status}`);
  return r.json();
}

async function apiPost(path, body = {}) {
  const r = await fetch(path, {
    method: 'POST',
    headers: waxHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(body),
  });
  if (!r.ok) throw new Error(`${path}: ${r.status}`);
  return r.json();
}
