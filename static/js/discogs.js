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
    box.innerHTML = `<p class="text-danger text-sm">${esc(say('discogs.not_loaded'))}</p>`;
    return;
  }
  if (again && _discogsInUse()) return _discogsLater();
  const locked = Locked.html(!d.local && say('discogs.home_only')), off = d.local ? '' : 'disabled aria-describedby="discogs-lan"';
  const s = d.search || {};
  const looking = s.running ? say('discogs.looking', { done: s.done, total: s.total, found: s.found })
    : s.total ? say('discogs.last_search', { n: s.found, albums: say('count.albums', { n: s.done }) }) : '';
  const field = !d.configured || d.error || _discogsChange;
  SettingsNav.summary('services', say(!d.configured ? 'discogs.sum_none' : d.username ? 'discogs.sum_as' : 'discogs.sum_connected', { name: d.username }),
    d.error ? `<span class="settings-badge">${esc(say('discogs.badge_error'))}</span>` : '');
  box.innerHTML = `
    <div class="bg-surface-low rounded-lg px-4 py-3 space-y-3">
      <div class="flex flex-wrap items-center gap-x-4 gap-y-2">
        <i class="bi bi-vinyl text-xl text-primary"></i>
        <div class="flex-1 min-w-[12rem]">
          <p class="text-sm text-on-surface">${esc(say(!d.configured ? 'discogs.none' : d.username ? 'discogs.connected_as' : 'discogs.connected', { name: d.username }))}</p>
          ${looking && d.configured ? `<p id="discogs-search" class="text-xs text-outline">${esc(looking)}</p>` : ''}
        </div>
        ${d.configured ? `${field ? '' : `<button class="btn-ghost-new" ${locked} data-on-click="changeDiscogsToken()">${esc(say('discogs.change'))}</button>`}
          <button id="discogs-forget" class="btn-ghost-new" ${locked} data-on-click="forgetDiscogsToken()">${esc(say('common.remove'))}</button>` : ''}
      </div>
      ${d.error ? `<p class="text-xs text-danger"><i class="bi bi-exclamation-triangle"></i> ${esc(d.error)}</p>` : ''}
      ${d.configured && !d.online ? `<p class="text-xs text-amber">${esc(say('discogs.offline'))}</p>` : ''}
      ${field ? `
      <p class="text-xs text-outline">${sayHtml('discogs.make', { address: 'discogs.com/settings/developers' }, { address: v => `<a class="text-primary underline" href="https://www.discogs.com/settings/developers" target="_blank" rel="noopener">${v}</a>` })}</p>
      <form class="flex flex-wrap items-center gap-2" data-on-submit="event.preventDefault(); saveDiscogsToken()">
        <input id="discogs-token" type="password" placeholder="${esc(say('discogs.token'))}" aria-label="${esc(say('discogs.token_label'))}" ${off} autocomplete="off" spellcheck="false"
               class="flex-1 min-w-[14rem] bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1.5 px-3 font-mono">
        <button id="discogs-save" class="btn-ghost-new" type="submit" ${locked}>${esc(say('common.save'))}</button>
      </form>` : ''}
      ${d.local ? '' : `<p id="discogs-lan" class="text-xs text-amber">${esc(say('discogs.home_only_token'))}</p>`}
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
  btn.textContent = say('discogs.checking');
  try {
    await _filesPost('/api/discogs/token', { token: input.value });
    _discogsChange = false;
    toast(say('discogs.is_connected'), 'success');
  } catch (e) {
    toast(String(e.message), 'error');
    btn.disabled = false;
    btn.textContent = say('common.save');
    return;  // the field keeps what was pasted
  }
  renderDiscogsSettings();
}

async function forgetDiscogsToken() {
  if (!confirm(say('discogs.ask_remove'))) return;
  try {
    await _filesPost('/api/discogs/forget', {});
    toast(say('discogs.is_removed'), 'success');
  } catch (e) {
    toast(String(e.message), 'error');
  }
  _discogsChange = false;
  renderDiscogsSettings();
}

// ── the album's page on Discogs (album page, the drawer's Album tab) ──

function discogsChip(album) {
  return `<span class="contents" data-discogs="${album.id}">${album.discogs_url
    ? `<a class="info-chip discogs-chip" href="${esc(album.discogs_url)}" target="_blank" rel="noopener" title="${esc(say('discogs.this_album'))}">Discogs <i class="bi bi-box-arrow-up-right"></i></a>` : ''}</span>`;
}

/** Beside what is shown from Discogs, as its API terms ask for, in their own words: not translated. `page`: where it stands there. */
function discogsCredit(page) {
  return `<p class="discogs-credit">Data provided by <a href="${esc(page || 'https://www.discogs.com')}" target="_blank" rel="noopener">Discogs</a>.</p>`;
}

/** The album's info was looked up again: its chips show the new link. */
function updateDiscogsChips(album) {
  document.querySelectorAll(`[data-discogs="${album.id}"]`).forEach(el => { el.outerHTML = discogsChip(album); });
}

Acts.add({ changeDiscogsToken, forgetDiscogsToken, saveDiscogsToken });
