// ─────────────────────────────────────────────────────────────────
//  HISTORY: the past half of the timeline drawer (Up next is the future), every listen newest first,
//  grouped by day, with how it ended. Back on the player bar walks this list (server/player.py previous()).
// ─────────────────────────────────────────────────────────────────

const DRAWER_TABS = ['history', 'album', 'queue'];  // the past, what plays now, what comes next
let drawerTab = DRAWER_TABS.includes(localStorage.getItem('wp.drawerTab')) ? localStorage.getItem('wp.drawerTab') : 'queue';
const _hist = { items: [], next: null, loading: false, failed: false, key: '' };
let _histObserver = null;

/** 'marks': the bookmarks of the episode that plays (bookmarks.js), in place of the timeline until the drawer closes. */
function setDrawerTab(tab) {
  drawerTab = tab === 'marks' || DRAWER_TABS.includes(tab) ? tab : 'queue';
  if (tab !== 'marks') localStorage.setItem('wp.drawerTab', drawerTab);
  _applyDrawerTab();
  loadDrawerTab();
}

/** Fill the drawer's current tab. */
function loadDrawerTab() {
  if (drawerTab === 'history') loadHistory(true, true);
  else if (drawerTab === 'album') loadDrawerAlbum(true);
  else if (drawerTab === 'marks') Bookmarks.fill();
  else _loadQueue(true, true);
}

function _applyDrawerTab() {
  const panels = { history: 'history-list', album: 'album-panel', queue: 'queue-list' };
  document.getElementById('queue-drawer').classList.toggle('shows-marks', drawerTab === 'marks');
  document.getElementById('marks-list').classList.toggle('hidden', drawerTab !== 'marks');
  litDrawer();
  for (const tab of DRAWER_TABS) {
    const on = tab === drawerTab;
    const btn = document.getElementById(`drawer-tab-${tab}`);
    btn.classList.toggle('active', on);
    btn.setAttribute('aria-selected', String(on));
    document.getElementById(panels[tab]).classList.toggle('hidden', !on);
  }
}

function _dayLabel(ts) {
  const d = new Date(ts * 1000);
  const today = new Date();
  const days = Math.round((new Date(today.toDateString()) - new Date(d.toDateString())) / 86400000);
  if (days === 0) return 'Today';
  if (days === 1) return 'Yesterday';
  const opts = days < 7 ? { weekday: 'long' } : { weekday: 'short', day: 'numeric', month: 'short', year: d.getFullYear() === today.getFullYear() ? undefined : 'numeric' };
  return d.toLocaleDateString(undefined, opts);
}

const _OUTCOME = {
  playing: ['bi-soundwave', 'Playing'],
  finished: ['bi-check2', 'Played to the end'],
  skipped: ['bi-skip-forward', 'Skipped'],
  stopped: ['bi-stop-circle', 'Stopped'],
};

function _historyMeta(it) {
  const at = new Date(it.started_at * 1000).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  const of = it.duration ? ` / ${fmtDuration(it.duration)}` : '';
  const how = {
    playing: 'now playing',
    finished: 'played',
    skipped: `skipped at ${fmtDuration(it.position)}`,
    stopped: `stopped at ${fmtDuration(it.position)}${of}`,
  }[it.outcome] || '';
  return `${at} · ${how}`;
}

function _historyRowHtml(it) {
  const art = it.art_hash ? `<img alt="" src="/art/${esc(it.art_hash)}-300.jpg" class="w-10 h-10 rounded object-cover" loading="lazy">`
    : '<div class="w-10 h-10 rounded bg-surface-low flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></div>';
  const [icon, label] = _OUTCOME[it.outcome] || _OUTCOME.stopped;
  const gone = !it.track_id;
  const canResume = !gone && it.outcome === 'stopped' && it.position >= 10 && it.position < (it.duration || 0) - 10;
  const resume = canResume
    ? `<button class="history-resume" data-on-click="event.stopPropagation();playFromHistory(${it.id}, true)" title="Continue where it stopped">
         <i class="bi bi-play-fill"></i> ${fmtDuration(it.position)}</button>` : '';
  return `
    <div class="queue-row ${it.outcome === 'playing' ? 'current' : ''} ${gone ? 'played' : ''}" data-entry="${it.id}" ${gone ? 'title="No longer in the library"' : `data-on-click="playFromHistory(${it.id}, false)" title="Play this track now"`}>
      ${art}
      <div class="min-w-0">
        <p ${gone ? '' : rowKey([it.title, it.artist].filter(Boolean).join(', '))} data-slide class="queue-title text-sm text-on-surface truncate">${esc(it.title)}</p>
        <p class="text-xs text-on-surface-v truncate">${esc(it.artist)} · ${albumLink({ ...it, id: it.track_id }, true)}</p>
        <p class="history-meta">${esc(_historyMeta(it))}</p>
      </div>
      <div class="flex items-center gap-2">${resume}<i class="bi ${icon} history-outcome ${it.outcome}" title="${label}"></i></div>
    </div>`;
}

function _drawHistory() {
  const list = document.getElementById('history-list');
  const quiet = Profiles.historyHead() + (playerState?.incognito
    ? '<div class="history-incognito"><i class="bi bi-incognito"></i>Incognito is on: what you play now is not recorded.</div>' : '');
  if (!_hist.items.length) {
    list.innerHTML = quiet + '<div class="text-center py-10 text-outline"><i class="bi bi-clock-history text-4xl text-outline-v block mb-3"></i>Nothing played yet. Everything you listen to shows here, newest first.</div>';
    return;
  }
  let html = quiet, day = '';
  for (const it of _hist.items) {
    const d = _dayLabel(it.started_at);
    if (d !== day) {
      day = d;
      html += `<div class="queue-section">${esc(d)}</div>`;
    }
    html += _historyRowHtml(it);
  }
  if (_hist.next && _hist.failed) html += moreFailedHtml('_loadHistoryPage()');
  else if (_hist.next) html += '<div id="history-more" class="py-4 text-center text-xs text-outline">Loading…</div>';
  holdPlace(list, () => Keys.keep(list, () => { list.innerHTML = html; }));
  const more = document.getElementById('history-more');
  if (more) {
    _histObserver?.disconnect();
    _histObserver = new IntersectionObserver(es => { if (es.some(e => e.isIntersecting)) _loadHistoryPage(); }, { root: list, rootMargin: '300px' });
    _histObserver.observe(more);
  }
}

async function _loadHistoryPage() {
  if (_hist.loading || !_hist.next) return;
  _hist.loading = true;
  try {
    const r = await apiGet(`/api/history?before=${_hist.next}&limit=50`);
    _hist.items.push(...r.items);
    _hist.next = r.next_before;
    _hist.failed = false;
  } catch (e) {
    _hist.failed = true;  // its button asks again, never the list by itself
  } finally {
    _hist.loading = false;
  }
  _drawHistory();
}

/** First page again (opening the tab, a new track started). The pages already loaded stay, behind it, unless the tab was just `opened`. */
let _histPending = false, _histOpened = false;
async function loadHistory(force = false, opened = false) {
  if (_hist.loading) {
    _histPending = _histPending || force;  // reload once the current request is done
    _histOpened = _histOpened || opened;
    return;
  }
  _hist.loading = true;
  try {
    const r = await apiGet('/api/history?limit=50');
    const key = JSON.stringify(r.items.slice(0, 3).map(it => [it.id, it.outcome, Math.floor(it.position / 10)]));
    if (!force && key === _hist.key) return;
    _hist.key = key;
    const had = opened ? -1 : _hist.items.findIndex(it => it.id === r.items[r.items.length - 1]?.id);
    _hist.items = [...r.items, ...(had < 0 ? [] : _hist.items.slice(had + 1))];
    if (had < 0) _hist.next = r.next_before;
    if (opened) document.getElementById('history-list').scrollTop = 0;
    _hist.failed = false;
  } catch (e) {
    if (!_hist.items.length) document.getElementById('history-list').innerHTML = moreFailedHtml('loadHistory(true)', 'The history');
    return;
  } finally {
    _hist.loading = false;
    if (_histPending) {
      const anew = _histOpened;
      _histPending = _histOpened = false;
      setTimeout(() => loadHistory(true, anew), 0);
    }
  }
  _drawHistory();
}

async function playFromHistory(id, resume) {
  const name = document.querySelector(`#history-list [data-entry="${id}"] [data-act="row"]`)?.textContent;
  const again = () => playFromHistory(id, resume);
  if (!playerState?.renderer && !await Asleep.hasDevice({ start: 'history/play', again })) return;
  if (Asleep.far() && await Asleep.asks({ start: 'history/play', name, again })) return;
  try {
    if (!await BrowserPlayer.comeHere()) return;
    const sent = WaxZone.get();
    WaxZone.used();
    const r = await fetch(`/api/history/${id}/play`, { method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ resume }) });
    const s = await r.json();
    if (!r.ok) throw new Error(s.error || 'Could not play this track');
    _applyState(s, sent);
    toast(resume ? 'Resuming' : 'Playing now, then the queue goes on', 'success');
    setTimeout(() => loadHistory(true), 1500);
  } catch (e) {
    toast(ownWords(e), 'error');
  }
}

/** Called on every player poll: refresh an open History tab when the current listen changed. */
let _histTrack = null;
function historyOnPlayerState(s) {
  const id = s?.track?.id ?? null;
  if (drawerTab !== 'history' || !queueIsOpen()) {
    _histTrack = id;
    return;
  }
  if (id !== _histTrack) {
    _histTrack = id;
    setTimeout(() => loadHistory(), 1200);  // the server opens the new row at its next poll
  }
}

_applyDrawerTab();

Acts.add({ _loadHistoryPage, loadHistory, playFromHistory, setDrawerTab });
