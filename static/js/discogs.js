// ─────────────────────────────────────────────────────────────────
//  DISCOGS (Settings > Services, server/discogs.py): the owner's personal access token, for covers and missing links
// ─────────────────────────────────────────────────────────────────

let _discogsPoll = null;
let _discogsChange = false;  // the token field again, over a saved token

/** The token's field has something in it, or is about to. */
function _discogsInUse() {
  const token = document.getElementById('discogs-token');
  return !!token && (!!token.value || token === document.activeElement);
}

/** Only while the page shows, and never over a token being typed, or about to be. */
function _discogsLater() {
  clearTimeout(_discogsPoll);
  _discogsPoll = setTimeout(() => {
    if (currentView !== 'settings') return;
    if (_discogsInUse()) _discogsLater();
    else renderDiscogsSettings(true);
  }, 5000);
}

/** `again`: only to say how far the search is. No answer then, or a token begun while it was on its way: the next time tells. */
async function renderDiscogsSettings(again = false) {
  const box = document.getElementById('discogs-settings');
  clearTimeout(_discogsPoll);
  let d;
  try {
    d = await apiGet('/api/discogs');
  } catch (e) {
    if (again) return _discogsLater();
    box.innerHTML = '<p class="text-danger text-sm">Could not load the Discogs settings.</p>';
    return;
  }
  if (again && _discogsInUse()) return _discogsLater();
  const locked = Locked.html(!d.local && 'You can do this only on your local network.'), off = d.local ? '' : 'disabled aria-describedby="discogs-lan"';
  const s = d.search || {};
  const looking = s.running ? `Looking for missing links: ${s.done.toLocaleString()} of ${s.total.toLocaleString()} albums, ${s.found.toLocaleString()} found`
    : s.total ? `Last search: ${s.found.toLocaleString()} link${s.found === 1 ? '' : 's'} found for ${s.done.toLocaleString()} album${s.done === 1 ? '' : 's'}` : '';
  const field = !d.configured || d.error || _discogsChange;
  SettingsNav.summary('services', `Discogs: ${d.configured ? (d.username ? `connected as ${d.username}` : 'connected') : 'no token'}`,
    d.error ? '<span class="settings-badge">error</span>' : '');
  box.innerHTML = `
    <div class="bg-surface-low rounded-lg px-4 py-3 space-y-3">
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <i class="bi bi-vinyl text-xl text-primary"></i>
        <div class="flex-1 min-w-[12rem]">
          <p class="text-sm text-on-surface">${d.configured ? (d.username ? `Connected as ${esc(d.username)}` : 'Connected') : 'No token yet'}</p>
          ${looking && d.configured ? `<p id="discogs-search" class="text-xs text-outline">${looking}</p>` : ''}
        </div>
        ${d.configured ? `${field ? '' : `<button class="btn-ghost-new" ${locked} data-on-click="changeDiscogsToken()">Change token</button>`}
          <button id="discogs-forget" class="btn-ghost-new" ${locked} data-on-click="forgetDiscogsToken()">Remove</button>` : ''}
      </div>
      ${d.error ? `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> ${esc(d.error)}</p>` : ''}
      ${d.configured && !d.online ? '<p class="text-xs text-amber">Online lookups are off for this server: Discogs is not asked anything.</p>' : ''}
      ${field ? `
      <p class="text-xs text-outline">Make a personal access token on
        <a class="text-primary underline" href="https://www.discogs.com/settings/developers" target="_blank" rel="noopener">discogs.com/settings/developers</a>
        (free, with a Discogs account) and paste it here. It stays on this server, and is never shown again or put in a backup.</p>
      <form class="flex flex-wrap items-center gap-2" data-on-submit="event.preventDefault(); saveDiscogsToken()">
        <input id="discogs-token" type="password" placeholder="Personal access token" aria-label="Discogs personal access token" ${off} autocomplete="off" spellcheck="false"
               class="flex-1 min-w-[14rem] bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3 font-mono">
        <button id="discogs-save" class="btn-ghost-new" type="submit" ${locked}>Save</button>
      </form>` : ''}
      ${d.local ? '' : '<p id="discogs-lan" class="text-xs text-amber">The token can only be changed from your local network.</p>'}
    </div>`;
  if (s.running) _discogsLater();
}

function changeDiscogsToken() {
  _discogsChange = true;
  renderDiscogsSettings().then(() => document.getElementById('discogs-token')?.focus());
}

async function saveDiscogsToken() {
  const input = document.getElementById('discogs-token');
  const btn = document.getElementById('discogs-save');
  if (!input.value.trim()) return;
  btn.disabled = true;
  btn.textContent = 'Checking…';
  try {
    await _filesPost('/api/discogs/token', { token: input.value });
    _discogsChange = false;
    toast('Discogs connected', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
    btn.disabled = false;
    btn.textContent = 'Save';
    return;  // the field keeps what was pasted
  }
  renderDiscogsSettings();
}

async function forgetDiscogsToken() {
  if (!confirm('Remove the Discogs token? The links found so far and the covers you chose stay.')) return;
  try {
    await _filesPost('/api/discogs/forget', {});
    toast('Discogs token removed', 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  _discogsChange = false;
  renderDiscogsSettings();
}

// ── the album's page on Discogs (album page, the drawer's Album tab) ──

function discogsChip(album) {
  return `<span class="contents" data-discogs="${album.id}">${album.discogs_url
    ? `<a class="info-chip discogs-chip" href="${esc(album.discogs_url)}" target="_blank" rel="noopener" title="This album on Discogs">Discogs <i class="bi bi-box-arrow-up-right"></i></a>` : ''}</span>`;
}

/** Beside what is shown from Discogs, as its API terms ask for. `page`: where it stands there. */
function discogsCredit(page) {
  return `<p class="discogs-credit">Data provided by <a href="${esc(page || 'https://www.discogs.com')}" target="_blank" rel="noopener">Discogs</a>.</p>`;
}

/** The album's info was looked up again: its chips show the new link. */
function updateDiscogsChips(album) {
  document.querySelectorAll(`[data-discogs="${album.id}"]`).forEach(el => { el.outerHTML = discogsChip(album); });
}

Acts.add({ changeDiscogsToken, forgetDiscogsToken, saveDiscogsToken });
