// ─────────────────────────────────────────────────────────────────
//  STATS: play counts (a play = half the track or 4 minutes, like Last.fm), and the listening history in detail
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
    <p class="font-label text-3xs uppercase tracking-widest text-outline mt-1">${label}</p>
  </div>`;
}

function _hours(seconds) {
  const h = seconds / 3600;
  return h >= 10 ? `${Math.round(h)} h` : h >= 1 ? `${h.toFixed(1)} h` : `${Math.round(seconds / 60)} min`;
}

function _statRow(rank, cover, title, sub, count, onclick) {
  return `<div class="queue-row" ${onclick ? `data-on-click="${onclick}"` : ''}>
    ${cover}
    <div class="min-w-0"><p ${onclick ? rowKey(title) : ''} class="text-sm text-on-surface truncate">${rank ? `<span class="text-outline tabular-nums mr-2">${rank}</span>` : ''}${esc(title)}</p>
      <p class="text-xs text-on-surface-v truncate">${sub}</p></div>
    <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${count}</span>
  </div>`;
}

function _cover(hash) {
  return hash
    ? `<img alt="" src="/art/${esc(hash)}-300.jpg" loading="lazy" class="w-10 h-10 rounded object-cover">`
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
  let s, detail;
  const days = statsDays;
  try {
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || '';
    const tz = `zone=${encodeURIComponent(zone)}&tz=${-new Date().getTimezoneOffset()}`;  // the minutes for a zone the server does not know
    [s, detail] = await Promise.all([
      apiGet(`/api/stats${days ? `?days=${days}` : ''}`),
      apiGet(`/api/stats/listening?${tz}${days ? `&days=${days}` : ''}`),
    ]);
  } catch (e) {
    if (statsTab !== 'listening' || days !== statsDays) return;
    box.innerHTML = '<p class="text-danger">Could not load the statistics.</p>';
    return;
  }
  if (statsTab !== 'listening' || days !== statsDays) return;  // switched meanwhile
  _chartTip();
  _lastListening = detail.totals.listens ? detail : null;
  const t = s.totals;
  if (!t.plays && !detail.totals.listens) {
    box.innerHTML = `<div class="text-center py-20 text-outline"><i class="bi bi-bar-chart text-5xl text-outline-v block mb-4"></i>
      <p>No plays ${statsDays ? 'in this period' : 'yet'}. A track counts once you have heard half of it, or 4 minutes.</p></div>`;
    return;
  }
  const section = (title, rows) => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${title}</h3><div class="space-y-0.5" data-rows>${rows}</div></section>`;
  box.innerHTML = `
    <div class="grid grid-cols-2 md:grid-cols-5 gap-3 mb-12">
      ${_statTile(_hours(detail.totals.seconds), 'heard')}${_statTile(t.plays.toLocaleString(), 'plays')}${_statTile(t.tracks.toLocaleString(), 'tracks')}
      ${_statTile(t.albums.toLocaleString(), 'albums')}${_statTile(t.artists.toLocaleString(), 'artists')}
    </div>
    ${_lastListening ? `<div class="space-y-12 mb-12">${_listeningDetailHtml(detail)}</div>` : ''}
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section('Top albums', s.top_albums.map((a, i) => _statRow(i + 1, _cover(a.art_hash), a.album, esc(a.artist || ''), `${a.plays}×`, a.id ? `showAlbum(${a.id})` : '')).join(''))}
      ${section('Top tracks', s.top_tracks.map((tr, i) => _statRow(i + 1, _cover(tr.art_hash), tr.title, `${esc(tr.artist)} · ${albumLink(tr, true)}`, `${tr.plays}×`,
        tr.id ? `playFromTrack(${tr.album_id}, ${tr.id})` : '')).join(''))}
      ${section('Top artists', s.top_artists.map((ar, i) => _statRow(i + 1, '<div class="w-10 h-10 rounded-full bg-surface-high flex items-center justify-center"><i class="bi bi-person text-outline"></i></div>',
        ar.artist, `${ar.tracks} tracks`, `${ar.plays}×`, '')).join(''))}
      ${section('Recently played', s.recent.map(r => _statRow(0, _cover(r.art_hash), r.title, `${esc(r.artist)} · ${esc(r.album)}`, _ago(r.played_at), r.album_id ? `showAlbum(${r.album_id}, ${r.id})` : '')).join(''))}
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

/** `name`: the label's HTML, when it leads somewhere (a genre). */
function _barRow(label, value, max, right, name = esc(label)) {
  const pct = max ? Math.max(1, Math.round((value / max) * 100)) : 0;
  return `<div class="py-1.5">
    <div class="flex items-baseline justify-between gap-3 text-sm"><span class="text-on-surface truncate">${name}</span>
      <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${right}</span></div>
    <div class="lib-bar mt-1.5"><span style="width:${pct}%"></span></div>
  </div>`;
}

function _bars(items, right = it => it.count.toLocaleString(), name = esc) {
  const max = Math.max(0, ...items.map(it => it.count));
  return items.map(it => _barRow(it.label, it.count, max, right(it), name(it.label))).join('');
}

function _albumRef(a, detail) {
  if (!a) return '';
  return `<div class="queue-row" data-on-click="showAlbum(${a.id})">${_cover(a.art_hash)}
    <div class="min-w-0"><p ${rowKey()} class="text-sm text-on-surface truncate">${esc(a.title)}</p><p class="text-xs text-on-surface-v truncate">${esc(a.artist)}</p></div>
    <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${detail}</span></div>`;
}

async function renderLibraryStats() {
  const box = document.getElementById('stats-body');
  let s;
  try {
    s = await apiGet('/api/stats/library');
  } catch (e) {
    if (statsTab !== 'library') return;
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
        s.resolutions.length ? `<p class="font-label text-3xs uppercase tracking-widest text-outline mt-6 mb-1">Lossless resolutions</p>${_bars(s.resolutions)}` : '')}
      ${section('Decades', _bars(s.decades, d => `${d.count} albums`))}
      ${section('Genres', s.genres.length ? _bars(s.genres, g => `${g.count} albums`, g => genreLink(g)) : '<p class="text-sm text-outline">No genre tags.</p>')}
      ${section('Most albums', _bars(s.artists, a => `${a.count} albums`, artistLink))}
      ${section('Added to the library', _bars(s.added, a => `${a.count} albums`), '<p class="text-xs text-outline-v mt-2">By the date of the files.</p>')}
      ${section('Your collection', `<div class="grid grid-cols-2 gap-3">${yours.map(([n, label]) => _statTile(n.toLocaleString(), label)).join('')}</div>`)}
      ${section('Records', `<div class="space-y-0.5" data-rows>${records}</div>`)}
      ${s.folders.length > 1 ? section('Folders', s.folders.map(f => _barRow(f.display, f.tracks, t.tracks, `${f.tracks.toLocaleString()} tracks · ${fmtSize(f.size)}`)).join('')) : ''}
    </div>`;
}

// ── listening in detail: over time, when, what, skips (GET /api/stats/listening, server/listenstats.py) ──

let statsGrain = localStorage.getItem('wp.statsGrain') || 'auto';
let _lastListening = null;

function setStatsGrain(g) {
  statsGrain = g;
  localStorage.setItem('wp.statsGrain', g);
  if (_lastListening) document.getElementById('stats-over-time').innerHTML = _overTimeHtml(_lastListening);
}

const _DAY_MS = 86400000;
const _localDay = s => { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d); };
const _iso = d => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;

/** Bucket start of a day for a grain (weeks start on Monday). */
function _bucketOf(d, grain) {
  if (grain === 'week') return new Date(d.getFullYear(), d.getMonth(), d.getDate() - ((d.getDay() + 6) % 7));
  if (grain === 'month') return new Date(d.getFullYear(), d.getMonth(), 1);
  if (grain === 'year') return new Date(d.getFullYear(), 0, 1);
  return d;
}

function _nextBucket(d, grain) {
  if (grain === 'week') return new Date(d.getFullYear(), d.getMonth(), d.getDate() + 7);
  if (grain === 'month') return new Date(d.getFullYear(), d.getMonth() + 1, 1);
  if (grain === 'year') return new Date(d.getFullYear() + 1, 0, 1);
  return new Date(d.getFullYear(), d.getMonth(), d.getDate() + 1);
}

function _autoGrain(spanDays) {
  return spanDays <= 45 ? 'day' : spanDays <= 400 ? 'week' : spanDays <= 1500 ? 'month' : 'year';
}

function _bucketLabel(d, grain, long = false) {
  if (grain === 'year') return String(d.getFullYear());
  if (grain === 'month') return d.toLocaleDateString(undefined, { month: long ? 'long' : 'short', year: long || d.getMonth() === 0 ? 'numeric' : undefined });
  const s = d.toLocaleDateString(undefined, { day: 'numeric', month: 'short', ...(long ? { year: 'numeric' } : {}) });
  return grain === 'week' && long ? `Week of ${s}` : long && grain === 'day' ? d.toLocaleDateString(undefined, { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }) : s;
}

/** Every bucket from the start of the period (or the first listen) to today, empty ones included. */
function _series(s, grain, now = new Date()) {
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const first = s.days ? new Date(now.getFullYear(), now.getMonth(), now.getDate() - s.days + 1) : _localDay(s.per_day[0].day);
  const by = new Map();
  for (const d of s.per_day) {
    const k = _iso(_bucketOf(_localDay(d.day), grain));
    const e = by.get(k) || { seconds: 0, listens: 0 };
    e.seconds += d.seconds;
    e.listens += d.listens;
    by.set(k, e);
  }
  const out = [];
  for (let d = _bucketOf(first, grain); d <= today && out.length < 2000; d = _nextBucket(d, grain)) {
    out.push({ date: d, ...(by.get(_iso(d)) || { seconds: 0, listens: 0 }) });
  }
  return out;
}

/** Round axis ticks in hours (or minutes for small values). */
function _ticks(maxSeconds) {
  const steps = [300, 600, 900, 1800, 3600, 7200, 3 * 3600, 5 * 3600, 10 * 3600, 20 * 3600, 50 * 3600, 100 * 3600, 200 * 3600, 500 * 3600];
  const step = steps.find(st => maxSeconds / st <= 4) || steps[steps.length - 1];
  const top = Math.max(step, Math.ceil(maxSeconds / step) * step);
  const ticks = [];
  for (let v = 0; v <= top; v += step) ticks.push(v);
  return { top, ticks };
}

const _axisLabel = v => (v === 0 ? '0' : v < 3600 ? `${Math.round(v / 60)} min` : `${+(v / 3600).toFixed(1)} h`);

function _overTimeHtml(s) {
  const first = s.days ? s.days : Math.round((Date.now() - _localDay(s.per_day[0].day)) / _DAY_MS) + 1;
  const grain = statsGrain === 'auto' ? _autoGrain(first) : statsGrain;
  const series = _series(s, grain);
  const { top, ticks } = _ticks(Math.max(1, ...series.map(b => b.seconds)));
  const gap = series.length > 120 ? 0 : series.length > 60 ? 1 : 2;
  const labelEvery = Math.max(1, Math.ceil(series.length / 6));
  const cols = series.map((b, i) => {
    const h = b.seconds ? Math.max(1.5, (b.seconds / top) * 100) : 0;
    const tip = `${_bucketLabel(b.date, grain, true)}|${b.seconds ? _hours(b.seconds) : 'Nothing played'}${b.listens ? ` · ${b.listens} ${b.listens === 1 ? 'track' : 'tracks'}` : ''}`;
    return `<div class="tl-col" data-tip="${esc(tip)}"><span style="height:${h}%"></span></div>`;
  }).join('');
  const xlabels = series.map((b, i) => (i % labelEvery === 0 ? `<span style="left:${((i + 0.5) / series.length) * 100}%">${esc(_bucketLabel(b.date, grain))}</span>` : '')).join('');
  const grains = [['auto', 'Auto'], ['day', 'Day'], ['week', 'Week'], ['month', 'Month'], ['year', 'Year']]
    .map(([g, label]) => `<button class="filter-chip ${statsGrain === g ? 'active' : ''}" data-on-click="setStatsGrain('${g}')">${label}</button>`).join('');
  const grid = ticks.map(v => `<div class="tl-grid" style="bottom:${(v / top) * 100}%"><span>${_axisLabel(v)}</span></div>`).join('');
  return `
    <div class="flex flex-wrap items-baseline justify-between gap-3 mb-4">
      <p class="text-sm text-on-surface-v">Time heard per ${grain}</p>
      <div class="flex flex-wrap gap-2">${grains}</div>
    </div>
    <div class="tl-chart" role="img" aria-label="Time heard per ${grain}">
      ${grid}
      <div class="tl-cols" style="gap:${gap}px">${cols}</div>
    </div>
    <div class="tl-x">${xlabels}</div>`;
}

const _WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
const _WEEKDAYS_LONG = ['Mondays', 'Tuesdays', 'Wednesdays', 'Thursdays', 'Fridays', 'Saturdays', 'Sundays'];
const _hourLabel = h => new Date(2000, 0, 1, h).toLocaleTimeString([], { hour: 'numeric' });

/** The step of a slot, 0 to 5, against the busiest one. */
const _heatStep = (v, max) => (v ? Math.min(5, Math.ceil((v / max) * 5)) : 0);

/** The hour with most listening over the week, and the busiest slot: [seconds, weekday, hour]. */
function _heatPeak(heatmap) {
  let best = [0, 0, 0];
  heatmap.forEach((row, d) => row.forEach((v, h) => { if (v > best[0]) best = [v, d, h]; }));
  const byHour = Array.from({ length: 24 }, (_, h) => heatmap.reduce((n, row) => n + row[h], 0));
  return { hour: byHour.indexOf(Math.max(...byHour)), best };
}

/** Weekday by hour: one hue, from the surface to the primary color, in 5 steps (sequential). */
function _heatmapHtml(s) {
  const max = Math.max(1, ...s.heatmap.flat());
  const cells = s.heatmap.map((row, d) => `<span class="hm-day">${_WEEKDAYS[d]}</span>` + row.map((v, h) => {
    const step = _heatStep(v, max);
    const tip = `${_WEEKDAYS_LONG[d]}, ${_hourLabel(h)}|${v ? _hours(v) : 'Nothing played'}`;
    return `<span class="hm-cell hm-${step}" data-tip="${esc(tip)}"></span>`;
  }).join('')).join('');
  const hours = [0, 6, 12, 18].map(h => `<span style="grid-column:${h + 2}">${_hourLabel(h)}</span>`).join('');
  const { hour: peak, best } = _heatPeak(s.heatmap);
  return `
    <div class="hm" role="img" aria-label="Time heard by weekday and hour">${cells}<span></span><div class="hm-hours">${hours}</div></div>
    <div class="flex flex-wrap items-center justify-between gap-3 mt-4 text-xs text-outline">
      <p>Most often around <span class="text-on-surface">${_hourLabel(peak)}</span>; busiest slot <span class="text-on-surface">${_WEEKDAYS_LONG[best[1]]} at ${_hourLabel(best[2])}</span>.</p>
      <div class="flex items-center gap-1.5">Less ${[1, 2, 3, 4, 5].map(i => `<span class="hm-cell hm-${i} hm-key"></span>`).join('')} More</div>
    </div>`;
}

function _shareBars(items, name = esc) {
  const total = items.reduce((n, it) => n + it.seconds, 0) || 1;
  const max = Math.max(0, ...items.map(it => it.seconds));
  return items.map(it => _barRow(it.label, it.seconds, max, `${_hours(it.seconds)} · ${Math.round((it.seconds / total) * 100)}%`, name(it.label))).join('');
}

const _pct = v => (v == null ? '–' : `${Math.round(v * 100)}%`);

function _dateLong(day) {
  return _localDay(day).toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
}

function _listeningDetailHtml(s) {
  const section = (title, body, note = '') => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${title}</h3>${body}${note ? `<p class="text-xs text-outline-v mt-2">${note}</p>` : ''}</section>`;
  const ls = s.longest_session;
  const sessionTip = ls ? `${new Date(ls.start * 1000).toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}, ${ls.listens} tracks` : '';
  const lib = s.library;
  const meter = (n, total, label) => _barRow(label, n, total, `${n.toLocaleString()} of ${total.toLocaleString()} · ${total ? Math.max(n ? 1 : 0, Math.round((n / total) * 100)) : 0}%`);
  const skipped = s.most_skipped.map(tr => _statRow(0, _cover(tr.art_hash), tr.title, `${esc(tr.artist)} · ${esc(tr.album)}`,
    `${tr.skips} of ${tr.listens}`, tr.album_id ? `showAlbum(${tr.album_id}, ${tr.id})` : '')).join('');
  const full = s.top_full_albums.map((a, i) => _statRow(i + 1, _cover(a.art_hash), a.album, esc(a.artist || ''), `${a.times}×`, a.id ? `showAlbum(${a.id})` : '')).join('');
  const o = s.outcomes;
  const closed = o.finished + o.skipped + o.stopped;
  const seg = (n, cls, label) => (n ? `<span class="${cls}" style="flex:${n}" data-tip="${label}|${n.toLocaleString()} · ${Math.round((n / closed) * 100)}%"></span>` : '');
  return `
    ${section('Over time', `<div id="stats-over-time">${_overTimeHtml(s)}</div>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-3 mt-8">
        ${_statTile(s.busiest_day ? _hours(s.busiest_day.seconds) : '–', `busiest day${s.busiest_day ? ` · ${_dateLong(s.busiest_day.day)}` : ''}`)}
        ${_statTile(`${s.streak.current} ${s.streak.current === 1 ? 'day' : 'days'}`, 'current streak')}
        ${_statTile(`${s.streak.longest} ${s.streak.longest === 1 ? 'day' : 'days'}`, 'longest streak')}
        ${_statTile(ls ? _hours(ls.end - ls.start) : '–', `longest session${sessionTip ? ` · ${sessionTip}` : ''}`)}
      </div>`)}
    ${section('When you listen', _heatmapHtml(s))}
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section('Genres', _shareBars(s.genres, g => genreLink(g)), 'By time heard.')}
      ${section('Decades', _shareBars(s.decades), 'Of the release.')}
      ${section('Formats', _shareBars(s.formats))}
      ${section('Audio quality', _shareBars(s.quality))}
      ${section('New or old music', _shareBars(s.ages), 'How old the album was when you played it.')}
      ${section('Of your library', meter(lib.albums, lib.albums_total, 'Albums heard') + meter(lib.tracks, lib.tracks_total, 'Tracks heard'))}
    </div>
    ${section('Skips and completion', `
      <div class="grid grid-cols-2 md:grid-cols-4 gap-3 mb-6">
        ${_statTile(_pct(s.skip_rate), 'skipped')}${_statTile(_pct(s.completion), 'heard on average')}
        ${_statTile(s.full_albums.toLocaleString(), 'albums start to finish')}${_statTile(s.sessions.toLocaleString(), 'sessions')}
      </div>
      ${closed ? `<div class="outcome-bar" role="img" aria-label="How tracks ended">${seg(o.finished, 'oc-finished', 'Played to the end')}${seg(o.skipped, 'oc-skipped', 'Skipped')}${seg(o.stopped, 'oc-stopped', 'Stopped')}</div>
      <div class="flex flex-wrap gap-x-5 gap-y-1 mt-2 text-xs text-on-surface-v">
        <span><i class="oc-key oc-finished"></i>Played to the end ${_pct(o.finished / closed)}</span>
        <span><i class="oc-key oc-skipped"></i>Skipped ${_pct(o.skipped / closed)}</span>
        <span><i class="oc-key oc-stopped"></i>Stopped ${_pct(o.stopped / closed)}</span>
      </div>` : ''}
      <div class="grid md:grid-cols-2 gap-x-12 gap-y-12 mt-10">
        <div><h4 class="font-label text-3xs uppercase tracking-widest text-outline mb-2">Most skipped</h4>
          <div class="space-y-0.5" data-rows>${skipped || '<p class="text-sm text-outline">No track skipped twice.</p>'}</div></div>
        <div><h4 class="font-label text-3xs uppercase tracking-widest text-outline mb-2">Played start to finish</h4>
          <div class="space-y-0.5" data-rows>${full || '<p class="text-sm text-outline">No album played start to finish yet.</p>'}</div></div>
      </div>`)}`;
}

// one tooltip for every chart mark with data-tip="title|value"
function _chartTip() {
  let tip = document.getElementById('chart-tip');
  if (tip) return tip;
  tip = document.createElement('div');
  tip.id = 'chart-tip';
  tip.className = 'chart-tip hidden';
  document.body.appendChild(tip);
  const show = e => {
    const el = e.target.closest?.('[data-tip]');
    if (!el || !document.getElementById('stats-body').contains(el)) return tip.classList.add('hidden');
    const [title, value] = el.dataset.tip.split('|');
    tip.innerHTML = `<p class="text-outline">${esc(title)}</p><p class="text-on-surface tabular-nums">${esc(value || '')}</p>`;
    tip.classList.remove('hidden');
    const r = el.getBoundingClientRect();
    const w = tip.offsetWidth, h = tip.offsetHeight;
    tip.style.left = `${Math.min(window.innerWidth - w - 8, Math.max(8, r.left + r.width / 2 - w / 2))}px`;
    tip.style.top = `${Math.max(8, r.top - h - 8)}px`;
  };
  document.addEventListener('pointerover', show);
  document.addEventListener('click', show);
  document.addEventListener('scroll', () => tip.classList.add('hidden'), true);
  return tip;
}

Acts.add({ setStatsGrain, setStatsPeriod, setStatsTab });
