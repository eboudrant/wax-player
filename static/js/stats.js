// ─────────────────────────────────────────────────────────────────
//  STATS: play counts (a play = half the track or 4 minutes, like Last.fm)
// ─────────────────────────────────────────────────────────────────

let statsDays = Number(localStorage.getItem('wp.statsDays') || 0);  // 0 = all time
let statsTab = localStorage.getItem('wp.statsTab') === 'library' ? 'library' : 'listening';

function setStatsTab(tab) {
  statsTab = tab;
  localStorage.setItem('wp.statsTab', tab);
  renderStats();
}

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
  document.querySelectorAll('.stats-tab').forEach(b => {
    b.classList.toggle('active', b.dataset.tab === statsTab);
    b.setAttribute('aria-selected', String(b.dataset.tab === statsTab));
  });
  document.getElementById('stats-periods').classList.toggle('hidden', statsTab !== 'listening');
  if (statsTab === 'library') return renderLibraryStats();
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

// ── library: what the collection holds ───────────────────

/** 453216735016 -> "453 GB" (decimal units, as disks are sold) */
function fmtSize(bytes) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let v = bytes || 0;
  let i = 0;
  while (v >= 1000 && i < units.length - 1) { v /= 1000; i++; }
  return `${v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)} ${units[i]}`;
}

/** 4399391 s -> "51 days" */
function _playTime(seconds) {
  const h = seconds / 3600;
  return h >= 48 ? `${Math.round(h / 24)} days` : _hours(seconds);
}

function _barRow(label, value, max, right) {
  const pct = max ? Math.max(1, Math.round((value / max) * 100)) : 0;
  return `<div class="py-1.5">
    <div class="flex items-baseline justify-between gap-3 text-sm"><span class="text-on-surface truncate">${esc(label)}</span>
      <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${right}</span></div>
    <div class="lib-bar mt-1.5"><span style="width:${pct}%"></span></div>
  </div>`;
}

function _bars(items, right = it => it.count.toLocaleString()) {
  const max = Math.max(0, ...items.map(it => it.count));
  return items.map(it => _barRow(it.label, it.count, max, right(it))).join('');
}

function _albumRef(a, detail) {
  if (!a) return '';
  return `<div class="queue-row" onclick="showAlbum(${a.id})">${_cover(a.art_hash)}
    <div class="min-w-0"><p class="text-sm text-on-surface truncate">${esc(a.title)}</p><p class="text-xs text-on-surface-v truncate">${esc(a.artist)}</p></div>
    <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${detail}</span></div>`;
}

async function renderLibraryStats() {
  const box = document.getElementById('stats-body');
  let s;
  try {
    s = await apiGet('/api/stats/library');
  } catch (e) {
    box.innerHTML = '<p class="text-danger">Could not load the library statistics.</p>';
    return;
  }
  if (statsTab !== 'library') return;  // switched back meanwhile
  const t = s.totals;
  if (!t.tracks) {
    box.innerHTML = '<div class="text-center py-20 text-outline"><i class="bi bi-collection text-5xl text-outline-v block mb-4"></i><p>The library is empty: add a music folder in Settings.</p></div>';
    return;
  }
  const section = (title, body, note = '') => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${title}</h3>${body}${note}</section>`;
  const pct = n => `${Math.round((n / t.tracks) * 100)}%`;
  const y = s.yours;
  const yours = [
    [y.liked_albums, 'liked albums'], [y.liked_tracks, 'liked tracks'], [y.tagged_albums, 'tagged albums'],
    [y.info_found, 'albums with info'], [y.never_played, 'albums never played'], [y.no_cover, 'albums without cover'],
  ];
  const records = [
    ...s.biggest_albums.slice(0, 3).map(a => _albumRef(a, fmtSize(a.size))),
    s.longest_album ? _albumRef(s.longest_album, `longest album · ${fmtDuration(s.longest_album.duration)}`) : '',
    s.longest_track?.album ? _albumRef({ ...s.longest_track.album, title: s.longest_track.title }, `longest track · ${fmtDuration(s.longest_track.duration)}`) : '',
  ].join('');
  box.innerHTML = `
    <div class="grid grid-cols-2 md:grid-cols-5 gap-3 mb-12">
      ${_statTile(fmtSize(t.size), 'on disk')}${_statTile(t.albums.toLocaleString(), 'albums')}${_statTile(t.tracks.toLocaleString(), 'tracks')}
      ${_statTile(t.artists.toLocaleString(), 'artists')}${_statTile(_playTime(t.duration), 'of music')}
    </div>
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section('Formats', s.formats.map(f => _barRow(f.label, f.tracks, s.formats[0].tracks,
        `${f.tracks.toLocaleString()} tracks · ${pct(f.tracks)} · ${fmtSize(f.size)}`)).join(''))}
      ${section('Audio quality', _bars(s.quality, q => `${q.count.toLocaleString()} · ${pct(q.count)}`),
        s.resolutions.length ? `<p class="font-label text-[10px] uppercase tracking-widest text-outline mt-6 mb-1">Lossless resolutions</p>${_bars(s.resolutions)}` : '')}
      ${section('Decades', _bars(s.decades, d => `${d.count} albums`))}
      ${section('Genres', s.genres.length ? _bars(s.genres, g => `${g.count} albums`) : '<p class="text-sm text-outline">No genre tags.</p>')}
      ${section('Most albums', _bars(s.artists, a => `${a.count} albums`))}
      ${section('Added to the library', _bars(s.added, a => `${a.count} albums`), '<p class="text-xs text-outline-v mt-2">By the date of the files.</p>')}
      ${section('Your collection', `<div class="grid grid-cols-2 gap-3">${yours.map(([n, label]) => _statTile(n.toLocaleString(), label)).join('')}</div>`)}
      ${section('Records', `<div class="space-y-0.5">${records}</div>`)}
      ${s.folders.length > 1 ? section('Folders', s.folders.map(f => _barRow(f.display, f.tracks, t.tracks, `${f.tracks.toLocaleString()} tracks · ${fmtSize(f.size)}`)).join('')) : ''}
    </div>`;
}
