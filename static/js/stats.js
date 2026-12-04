// ─────────────────────────────────────────────────────────────────
//  STATS: play counts (a play = half the track or 4 minutes, like Last.fm)
// ─────────────────────────────────────────────────────────────────

let statsDays = Number(localStorage.getItem('wp.statsDays') || 0);  // 0 = all time

function setStatsPeriod(days) {
  statsDays = days;
  localStorage.setItem('wp.statsDays', String(days));
  renderStats();
}

function _ago(ts) {
  const s = Math.max(0, Date.now() / 1000 - ts);
  if (s < 3600) return `${Math.max(1, Math.round(s / 60))} min ago`;
  if (s < 86400) return `${Math.round(s / 3600)} h ago`;
  return new Date(ts * 1000).toLocaleDateString(undefined, { day: 'numeric', month: 'short' });
}

function _statTile(value, label) {
  return `<div class="bg-surface-low rounded-lg p-4">
    <p class="font-headline font-bold text-3xl text-primary tabular-nums">${value}</p>
    <p class="font-label text-[10px] uppercase tracking-widest text-outline mt-1">${label}</p>
  </div>`;
}

function _hours(seconds) {
  const h = seconds / 3600;
  return h >= 10 ? `${Math.round(h)} h` : h >= 1 ? `${h.toFixed(1)} h` : `${Math.round(seconds / 60)} min`;
}

function _statRow(rank, cover, title, sub, count, onclick) {
  return `<div class="queue-row" ${onclick ? `onclick="${onclick}"` : ''}>
    ${cover}
    <div class="min-w-0"><p class="text-sm text-on-surface truncate">${rank ? `<span class="text-outline tabular-nums mr-2">${rank}</span>` : ''}${esc(title)}</p>
      <p class="text-xs text-on-surface-v truncate">${sub}</p></div>
    <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${count}</span>
  </div>`;
}

function _cover(hash) {
  return hash
    ? `<img src="/art/${esc(hash)}-300.jpg" loading="lazy" class="w-10 h-10 rounded object-cover">`
    : '<div class="w-10 h-10 rounded bg-surface-low flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></div>';
}

async function renderStats() {
  const box = document.getElementById('stats-body');
  document.querySelectorAll('.stats-period').forEach(b => b.classList.toggle('active', Number(b.dataset.days) === statsDays));
  let s;
  try {
    s = await apiGet(`/api/stats${statsDays ? `?days=${statsDays}` : ''}`);
  } catch (e) {
    box.innerHTML = '<p class="text-danger">Could not load the statistics.</p>';
    return;
  }
  const t = s.totals;
  if (!t.plays) {
    box.innerHTML = `<div class="text-center py-20 text-outline"><i class="bi bi-bar-chart text-5xl text-outline-v block mb-4"></i>
      <p>No plays ${statsDays ? 'in this period' : 'yet'}. A track counts once you have heard half of it, or 4 minutes.</p></div>`;
    return;
  }
  const section = (title, rows) => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${title}</h3><div class="space-y-0.5">${rows}</div></section>`;
  box.innerHTML = `
    <div class="grid grid-cols-2 md:grid-cols-5 gap-3 mb-12">
      ${_statTile(t.plays, 'plays')}${_statTile(_hours(t.seconds), 'listened')}${_statTile(t.tracks, 'tracks')}
      ${_statTile(t.albums, 'albums')}${_statTile(t.artists, 'artists')}
    </div>
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section('Top albums', s.top_albums.map((a, i) => _statRow(i + 1, _cover(a.art_hash), a.album, esc(a.artist || ''), `${a.plays}×`, a.id ? `showAlbum(${a.id})` : '')).join(''))}
      ${section('Top tracks', s.top_tracks.map((tr, i) => _statRow(i + 1, _cover(tr.art_hash), tr.title, `${esc(tr.artist)} · ${esc(tr.album)}`, `${tr.plays}×`,
        tr.id ? `playerCommand('play', {album_id: ${tr.album_id}, track_id: ${tr.id}})` : '')).join(''))}
      ${section('Top artists', s.top_artists.map((ar, i) => _statRow(i + 1, '<div class="w-10 h-10 rounded-full bg-surface-high flex items-center justify-center"><i class="bi bi-person text-outline"></i></div>',
        ar.artist, `${ar.tracks} tracks`, `${ar.plays}×`, '')).join(''))}
      ${section('Recently played', s.recent.map(r => _statRow(0, _cover(r.art_hash), r.title, `${esc(r.artist)} · ${esc(r.album)}`, _ago(r.played_at), r.album_id ? `showAlbum(${r.album_id})` : '')).join(''))}
    </div>`;
}
