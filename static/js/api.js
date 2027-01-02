// ─────────────────────────────────────────────────────────────────
//  API: the browser only talks to wax-player (fat server, thin client)
// ─────────────────────────────────────────────────────────────────

// Away from home, at the port where everybody signs in (server/door.py): a mark of who did, written into the page there. There is no device of
// the house then, no settings and nothing to edit: what is only for home has data-home, and styles.css hides it.
const OUTSIDE = (typeof document !== 'undefined' && document.documentElement?.dataset?.outside) || '';

// Each browser has an id (kept in localStorage) and plays on the device it chose (server/player.py zones). Player
// requests name both, so the server answers about that device: X-Wax-Client and X-Wax-Zone.
let waxClientIsNew = false;  // it has no id yet: opened here for the first time, or all that it knew was cleared
const WAX_CLIENT = (() => {
  const key = OUTSIDE ? `wp.browserId.${OUTSIDE}` : 'wp.browserId';  // somebody else who signs in here has another queue
  let v = localStorage.getItem(key);
  if (!v || !/^[A-Za-z0-9_-]{8,64}$/.test(v)) {
    v = Array.from(crypto.getRandomValues(new Uint8Array(12)), b => b.toString(16).padStart(2, '0')).join('');
    localStorage.setItem(key, v);
    waxClientIsNew = true;
  }
  if (localStorage.getItem('wp.firstOpening')) {  // the server had no answer then: this one decides (rooms.js)
    waxClientIsNew = true;
    localStorage.removeItem('wp.firstOpening');
  }
  return v;
})();

// The device chosen is the browser's, for all its tabs. The room that a tab showed by itself as it opened (rooms.js) is for that tab, and for
// the ones opened later: under a tab that is open already the room, and so what its buttons command, never changes unasked.
const WaxZone = (() => {
  const tab = Math.random().toString(36).slice(2);
  let mine = localStorage.getItem('wp.zone') || '';
  return {
    get() {
      if (OUTSIDE) return `browser:${WAX_CLIENT}`;  // the only one there is
      const by = localStorage.getItem('wp.zoneBy');
      if (!by || by === tab) mine = localStorage.getItem('wp.zone') || '';
      return mine;
    },
    set(udn) {
      if (OUTSIDE) return;
      if (udn) localStorage.setItem('wp.zone', udn); else localStorage.removeItem('wp.zone');
      localStorage.removeItem('wp.zoneBy');
      localStorage.removeItem('wp.zoneBegan');
      localStorage.removeItem('wp.firstOpening');
    },
    show(udn) {
      if (OUTSIDE) return;
      localStorage.setItem('wp.zoneBy', tab);
      localStorage.setItem('wp.zone', udn);
    },
    /** A new browser begins with itself. Until a device is chosen, a room that it is shown is no choice (rooms.js). */
    begin() {
      this.set(`browser:${WAX_CLIENT}`);
      localStorage.setItem('wp.zoneBegan', '1');
    },
    /** Whether a new browser begins with itself could not be decided: at the next opening, unless something is chosen or pressed before. */
    later: () => localStorage.setItem('wp.firstOpening', '1'),
    began: () => !!localStorage.getItem('wp.zoneBegan'),
    /** Something was pressed here. In a room that was only shown, that is a choice: it stays. */
    used() {
      localStorage.removeItem('wp.firstOpening');
      const at = this.get();
      if (!this.began() || at === `browser:${WAX_CLIENT}`) return;
      this.show(at);
      localStorage.removeItem('wp.zoneBegan');
    },
  };
})();

// The profile this browser listens as (server/profiles.py): its likes, history and plays. None chosen: the first one.
const WaxProfile = {
  get: () => (OUTSIDE ? '' : localStorage.getItem('wp.profile') || ''),  // there, whoever signed in
  set: id => { if (id) localStorage.setItem('wp.profile', id); else localStorage.removeItem('wp.profile'); },
};

function waxHeaders(extra = {}) {
  const profile = WaxProfile.get();
  return { 'X-Wax-Client': WAX_CLIENT, 'X-Wax-Zone': WaxZone.get(), ...(profile ? { 'X-Wax-Profile': profile } : {}), ...extra };
}

/** `patience`: ms after which no answer is a failure; without it, as long as the browser waits. */
async function apiGet(path, patience = 0) {
  const who = WaxProfile.get();
  const r = await fetch(path, { cache: 'no-store', headers: waxHeaders(), signal: patience ? AbortSignal.timeout?.(patience) : undefined });
  if (!r.ok) {
    if (OUTSIDE && r.status === 401) location.replace('/auth/?why=out');  // signed out meanwhile, here or at home
    const e = new Error(`${path}: ${r.status}`);
    e.status = r.status;  // the server answered: 404 is "not there", the rest a server error
    e.said = (await r.json().catch(() => null))?.error;  // its own words, if any
    throw e;
  }
  const answer = await r.json();
  return who === WaxProfile.get() ? answer : apiGet(path, patience);  // another person chosen meanwhile: this was about the one before
}

/** What to tell when a request failed: the server is not reachable (no answer at all), or it answered with an error. */
const UNREACHABLE = 'Wax Player cannot be reached';

/** `what` did not come, "The rest" of a list that comes in pages: it is asked for again by a tap, never over and over. */
const moreFailedHtml = (again, what = 'The rest') => `<p class="py-6 text-center text-sm text-on-surface-v">${what} did not load. <button class="wx-link text-primary" data-on-click="${again}">Try again</button></p>`;

function failureText(e, notFound = 'Not found') {
  if (e?.status === 404) return notFound;
  if (e?.status) return `Wax Player had a problem (${e.status}): try again`;
  return `${UNREACHABLE}: is the server running?`;
}

/** The same for an answer that says in its own words what is wrong. TypeError: no answer at all. */
function ownWords(e) {
  return e instanceof TypeError ? UNREACHABLE : e.message;
}

async function apiPost(path, body = {}, patience = 0, extra = {}) {
  const r = await fetch(path, {
    method: 'POST',
    headers: waxHeaders({ 'Content-Type': 'application/json', ...extra }),
    body: JSON.stringify(body),
    signal: patience ? AbortSignal.timeout?.(patience) : undefined,
  });
  if (!r.ok) throw new Error(`${path}: ${r.status}`);
  return r.json();
}
