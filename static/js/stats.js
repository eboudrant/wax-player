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
  if (s < 3600) return say('time.minutes_ago', { n: Math.max(1, Math.round(s / 60)) });
  if (s < 86400) return say('time.hours_ago', { n: Math.round(s / 3600) });
  return new Date(ts * 1000).toLocaleDateString(Texts.locale(), { day: 'numeric', month: 'short' });
}

function _statTile(value, label) {
  return `<div class="bg-surface-low rounded-lg p-4">
    <p class="font-headline font-bold text-3xl text-primary tabular-nums">${esc(value)}</p>
    <p class="font-label text-3xs uppercase tracking-widest text-outline mt-1">${esc(label)}</p>
  </div>`;
}

function _hours(seconds) {
  const h = seconds / 3600;
  return h >= 10 ? say('time.hours', { n: Texts.short(Math.round(h)) }) : h >= 1 ? say('time.hours', { n: Texts.short(h, 1) }) : say('time.minutes', { n: Math.round(seconds / 60) });
}

function _statRow(rank, cover, title, sub, count, onclick) {
  return `<div class="queue-row" ${onclick ? `data-on-click="${onclick}"` : ''}>
    ${cover}
    <div class="min-w-0"><p ${onclick ? rowKey(title) : ''} class="text-sm text-on-surface truncate">${rank ? `<span class="text-outline tabular-nums mr-2">${rank}</span>` : ''}${esc(title)}</p>
      <p class="text-xs text-on-surface-v truncate">${sub}</p></div>
    <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${esc(count)}</span>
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
  document.querySelectorAll('.stats-period').forEach(b => {
    b.classList.toggle('active', Number(b.dataset.days) === statsDays);
    b.setAttribute('aria-pressed', String(Number(b.dataset.days) === statsDays));
  });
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
    box.innerHTML = `<p class="text-danger">${esc(say('stats.not_loaded'))}</p>`;
    return;
  }
  if (statsTab !== 'listening' || days !== statsDays) return;  // switched meanwhile
  _chartTip();
  _lastListening = detail.totals.listens ? detail : null;
  const t = s.totals;
  if (!t.plays && !detail.totals.listens) {
    box.innerHTML = `<div class="text-center py-20 text-outline"><i class="bi bi-bar-chart text-5xl text-outline-v block mb-4"></i>
      <p>${esc(say(statsDays ? 'stats.none_in_period' : 'stats.none_yet'))}</p></div>`;
    return;
  }
  const section = (title, rows) => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${esc(title)}</h3><div class="space-y-0.5" data-rows>${rows}</div></section>`;
  box.innerHTML = `
    <div class="grid grid-cols-2 md:grid-cols-5 gap-3 mb-12">
      ${_statTile(_hours(detail.totals.seconds), say('stats.tile_heard'))}${_statTile(Texts.number(t.plays), say('stats.tile_plays'))}${_statTile(Texts.number(t.tracks), say('stats.tile_tracks'))}
      ${_statTile(Texts.number(t.albums), say('stats.tile_albums'))}${_statTile(Texts.number(t.artists), say('stats.tile_artists'))}
    </div>
    ${_lastListening ? `<div class="space-y-12 mb-12">${_listeningDetailHtml(detail)}</div>` : ''}
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section(say('stats.top_albums'), s.top_albums.map((a, i) => _statRow(i + 1, _cover(a.art_hash), a.album, esc(a.artist || ''), `${a.plays}×`, a.id ? `showAlbum(${a.id})` : '')).join(''))}
      ${section(say('stats.top_tracks'), s.top_tracks.map((tr, i) => _statRow(i + 1, _cover(tr.art_hash), tr.title, `${esc(tr.artist)} · ${albumLink(tr, true)}`, `${tr.plays}×`,
        tr.id ? `playFromTrack(${tr.album_id}, ${tr.id})` : '')).join(''))}
      ${section(say('stats.top_artists'), s.top_artists.map((ar, i) => _statRow(i + 1, '<div class="w-10 h-10 rounded-full bg-surface-high flex items-center justify-center"><i class="bi bi-person text-outline"></i></div>',
        ar.artist, esc(say('count.tracks', { n: ar.tracks })), `${ar.plays}×`, '')).join(''))}
      ${section(say('stats.recent'), s.recent.map(r => _statRow(0, _cover(r.art_hash), r.title, `${esc(r.artist)} · ${esc(r.album)}`, _ago(r.played_at), r.album_id ? `showAlbum(${r.album_id}, ${r.id})` : '')).join(''))}
    </div>`;
}

// ── library: what the collection holds ───────────────────

/** 453216735016 -> "453 GB" (decimal units, as disks are sold) */
function fmtSize(bytes) {
  const units = ['b', 'kb', 'mb', 'gb', 'tb'];
  let v = bytes || 0;
  let i = 0;
  while (v >= 1000 && i < units.length - 1) { v /= 1000; i++; }
  return say(`size.${units[i]}`, { n: v >= 100 || i === 0 ? String(Math.round(v)) : Texts.short(v, 1) });
}

/** 4399391 s -> "51 days" */
function _playTime(seconds) {
  const h = seconds / 3600;
  return h >= 48 ? say('time.days', { n: Math.round(h / 24) }) : _hours(seconds);
}

// What the server calls a group, always in English: here it is said in the page's language. Any other name (a format, a genre) stays as it is
const _GROUPS = {
  'Unknown': 'stats.unknown', 'Hi-res': 'stats.hires', 'CD quality': 'stats.cd', 'Lossy': 'stats.lossy',
  'Same year': 'stats.age_same', '1 to 4 years': 'stats.age_1', '5 to 19 years': 'stats.age_5', '20 to 49 years': 'stats.age_20', '50 years or more': 'stats.age_50',
};
function _groupName(label) {
  const decade = /^(\d{4})s$/.exec(label);
  return decade ? say('stats.decade', { year: decade[1] }) : Object.hasOwn(_GROUPS, label) ? say(_GROUPS[label]) : label;
}
const _group = label => esc(_groupName(label));

/** `name`: the label's HTML, when it leads somewhere (a genre). */
function _barRow(label, value, max, right, name = esc(label)) {
  const pct = max ? Math.max(1, Math.round((value / max) * 100)) : 0;
  return `<div class="py-1.5">
    <div class="flex items-baseline justify-between gap-3 text-sm"><span class="text-on-surface truncate">${name}</span>
      <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${esc(right)}</span></div>
    <div class="lib-bar mt-1.5"><span style="width:${pct}%"></span></div>
  </div>`;
}

function _bars(items, right = it => Texts.number(it.count), name = esc) {
  const max = Math.max(0, ...items.map(it => it.count));
  return items.map(it => _barRow(it.label, it.count, max, right(it), name(it.label))).join('');
}

function _albumRef(a, detail) {
  if (!a) return '';
  return `<div class="queue-row" data-on-click="showAlbum(${a.id})">${_cover(a.art_hash)}
    <div class="min-w-0"><p ${rowKey()} class="text-sm text-on-surface truncate">${esc(a.title)}</p><p class="text-xs text-on-surface-v truncate">${esc(a.artist)}</p></div>
    <span class="font-label text-xs text-outline tabular-nums whitespace-nowrap">${esc(detail)}</span></div>`;
}

async function renderLibraryStats() {
  const box = document.getElementById('stats-body');
  let s;
  try {
    s = await apiGet('/api/stats/library');
  } catch (e) {
    if (statsTab !== 'library') return;
    box.innerHTML = `<p class="text-danger">${esc(say('stats.library_not_loaded'))}</p>`;
    return;
  }
  if (statsTab !== 'library') return;  // switched back meanwhile
  const t = s.totals;
  if (!t.tracks) {
    box.innerHTML = `<div class="text-center py-20 text-outline"><i class="bi bi-collection text-5xl text-outline-v block mb-4"></i><p>${esc(say('stats.library_empty'))}</p></div>`;
    return;
  }
  const section = (title, body, note = '') => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${esc(title)}</h3>${body}${note}</section>`;
  const pct = n => Texts.percent(n / t.tracks);
  const albums = it => say('count.albums', { n: it.count });
  const y = s.yours;
  const yours = [
    [y.liked_albums, say('stats.tile_liked_albums')], [y.liked_tracks, say('stats.tile_liked_tracks')], [y.tagged_albums, say('stats.tile_tagged_albums')],
    [y.info_found, say('stats.tile_info_found')], [y.never_played, say('stats.tile_never_played')], [y.no_cover, say('stats.tile_no_cover')],
  ];
  const records = [
    ...s.biggest_albums.slice(0, 3).map(a => _albumRef(a, fmtSize(a.size))),
    s.longest_album ? _albumRef(s.longest_album, `${say('stats.longest_album')} · ${fmtDuration(s.longest_album.duration)}`) : '',
    s.longest_track?.album ? _albumRef({ ...s.longest_track.album, title: s.longest_track.title }, `${say('stats.longest_track')} · ${fmtDuration(s.longest_track.duration)}`) : '',
  ].join('');
  box.innerHTML = `
    <div class="grid grid-cols-2 md:grid-cols-5 gap-3 mb-12">
      ${_statTile(fmtSize(t.size), say('stats.tile_on_disk'))}${_statTile(Texts.number(t.albums), say('stats.tile_albums'))}${_statTile(Texts.number(t.tracks), say('stats.tile_tracks'))}
      ${_statTile(Texts.number(t.artists), say('stats.tile_artists'))}${_statTile(_playTime(t.duration), say('stats.tile_of_music'))}
    </div>
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section(say('stats.formats'), s.formats.map(f => _barRow(f.label, f.tracks, s.formats[0].tracks,
        `${say('count.tracks', { n: f.tracks })} · ${pct(f.tracks)} · ${fmtSize(f.size)}`)).join(''))}
      ${section(say('stats.quality'), _bars(s.quality, q => `${Texts.number(q.count)} · ${pct(q.count)}`, _group),
        s.resolutions.length ? `<p class="font-label text-3xs uppercase tracking-widest text-outline mt-6 mb-1">${esc(say('stats.resolutions'))}</p>${_bars(s.resolutions)}` : '')}
      ${section(say('stats.decades'), _bars(s.decades, albums, _group))}
      ${section(say('stats.genres'), s.genres.length ? _bars(s.genres, albums, g => genreLink(g)) : `<p class="text-sm text-outline">${esc(say('stats.no_genres'))}</p>`)}
      ${section(say('stats.most_albums'), _bars(s.artists, albums, artistLink))}
      ${section(say('stats.added'), _bars(s.added, albums, _group), `<p class="text-xs text-outline-v mt-2">${esc(say('stats.added_note'))}</p>`)}
      ${section(say('stats.collection'), `<div class="grid grid-cols-2 gap-3">${yours.map(([n, label]) => _statTile(Texts.number(n), label)).join('')}</div>`)}
      ${section(say('stats.records'), `<div class="space-y-0.5" data-rows>${records}</div>`)}
      ${s.folders.length > 1 ? section(say('stats.folders'), s.folders.map(f => _barRow(f.display, f.tracks, t.tracks, `${say('count.tracks', { n: f.tracks })} · ${fmtSize(f.size)}`)).join('')) : ''}
    </div>`;
}

// ── listening in detail: over time, when, what, skips (GET /api/stats/listening, server/listenstats.py) ──

let statsGrain = localStorage.getItem('wp.statsGrain') || 'auto';
let _lastListening = null;

function setStatsGrain(g) {
  statsGrain = g;
  localStorage.setItem('wp.statsGrain', g);
  if (!_lastListening) return;
  const box = document.getElementById('stats-over-time'), at = document.activeElement;
  const held = box.contains(at), seen = held && at.matches(':focus-visible');
  box.innerHTML = _overTimeHtml(_lastListening);
  if (held) box.querySelector('[data-grain][aria-pressed="true"]').focus({ preventScroll: true, focusVisible: seen });  // drawn anew: the keyboard stays on it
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
  if (grain === 'month') return d.toLocaleDateString(Texts.locale(), { month: long ? 'long' : 'short', year: long || d.getMonth() === 0 ? 'numeric' : undefined });
  const s = d.toLocaleDateString(Texts.locale(), { day: 'numeric', month: 'short', ...(long ? { year: 'numeric' } : {}) });
  return grain === 'week' && long ? say('stats.week_of', { date: s }) : long && grain === 'day' ? d.toLocaleDateString(Texts.locale(), { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }) : s;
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

const _axisLabel = v => (v === 0 ? '0' : v < 3600 ? say('time.minutes', { n: Math.round(v / 60) }) : say('time.hours', { n: Texts.short(v / 3600) }));

function _overTimeHtml(s) {
  const first = s.days ? s.days : Math.round((Date.now() - _localDay(s.per_day[0].day)) / _DAY_MS) + 1;
  const grain = statsGrain === 'auto' ? _autoGrain(first) : statsGrain;
  const series = _series(s, grain);
  const { top, ticks } = _ticks(Math.max(1, ...series.map(b => b.seconds)));
  const gap = series.length > 120 ? 0 : series.length > 60 ? 1 : 2;
  const labelEvery = Math.max(1, Math.ceil(series.length / 6));
  const nothing = say('stats.nothing_played');
  const last = series.findLastIndex(b => b.seconds);
  const cols = series.map((b, i) => {
    const h = b.seconds ? Math.max(1.5, (b.seconds / top) * 100) : 0;
    const tip = `${_bucketLabel(b.date, grain, true)}|${b.seconds ? _hours(b.seconds) : nothing}${b.listens ? ` · ${say('count.tracks', { n: b.listens })}` : ''}`;
    return `<div class="tl-col" ${_mark(tip, i === last)}><span style="height:${h}%"></span></div>`;
  }).join('');
  const xlabels = series.map((b, i) => (i % labelEvery === 0 ? `<span style="left:${((i + 0.5) / series.length) * 100}%">${esc(_bucketLabel(b.date, grain))}</span>` : '')).join('');
  const grains = ['auto', 'day', 'week', 'month', 'year']
    .map(g => `<button class="filter-chip ${statsGrain === g ? 'active' : ''}" data-grain="${g}" aria-pressed="${statsGrain === g}" data-on-click="setStatsGrain('${g}')">${esc(say(`stats.grain_${g}`))}</button>`).join('');
  const grid = ticks.map(v => `<div class="tl-grid" style="bottom:${(v / top) * 100}%"><span>${esc(_axisLabel(v))}</span></div>`).join('');
  const about = esc(say(`stats.per_${grain}`));
  return `
    <div class="flex flex-wrap items-baseline justify-between gap-3 mb-4">
      <p class="text-sm text-on-surface-v">${about}</p>
      <div class="flex flex-wrap gap-2">${grains}</div>
    </div>
    <div class="tl-chart" role="group" aria-label="${about}">
      <div aria-hidden="true">${grid}</div>
      <div class="tl-cols" data-marks="${series.length}" style="gap:${gap}px">${cols}</div>
    </div>
    <div class="tl-x" aria-hidden="true">${xlabels}</div>
    <div class="sr-only">
      <p>${esc(say('stats.empty_left_out'))}</p>
      <table><caption>${about}</caption>
        <thead><tr><th scope="col">${esc(say(`stats.grain_${grain}`))}</th><th scope="col">${esc(say('stats.col_heard'))}</th><th scope="col">${esc(say('stats.col_tracks'))}</th></tr></thead>
        <tbody>${series.filter(b => b.seconds).map(b => `<tr><th scope="row">${esc(_bucketLabel(b.date, grain, true))}</th><td>${esc(_hours(b.seconds))}</td><td>${esc(Texts.number(b.listens))}</td></tr>`).join('')}</tbody></table>
    </div>`;
}

const _weekday = d => new Date(2024, 0, 1 + d).toLocaleDateString(Texts.locale(), { weekday: 'short' });  // 0: Monday
const _weekdays = d => say(['stats.mondays', 'stats.tuesdays', 'stats.wednesdays', 'stats.thursdays', 'stats.fridays', 'stats.saturdays', 'stats.sundays'][d]);
const _hourLabel = h => new Date(2000, 0, 1, h).toLocaleTimeString(Texts.locale(), { hour: 'numeric' });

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
  const nothing = say('stats.nothing_played'), times = Array.from({ length: 24 }, (_, h) => _hourLabel(h));
  const { hour: peak, best } = _heatPeak(s.heatmap);
  const cells = s.heatmap.map((row, d) => `<span class="hm-day" aria-hidden="true">${esc(_weekday(d))}</span>` + row.map((v, h) => {
    const step = _heatStep(v, max);
    const tip = `${say('stats.slot', { weekdays: _weekdays(d), hour: times[h] })}|${v ? _hours(v) : nothing}`;
    return `<span class="hm-cell hm-${step}" ${_mark(tip, d === best[1] && h === best[2])}></span>`;
  }).join('')).join('');
  const hours = [0, 6, 12, 18].map(h => `<span style="grid-column:${h + 2}">${esc(times[h])}</span>`).join('');
  const strong = v => `<span class="text-on-surface">${v}</span>`;
  const most = { hour: times[peak], slot: say('stats.slot_at', { weekdays: _weekdays(best[1]), hour: times[best[2]] }) };
  return `
    <div class="hm" role="group" aria-label="${esc(say('stats.heatmap_about'))}" data-marks="24">${cells}<span></span><div class="hm-hours" aria-hidden="true">${hours}</div></div>
    <div class="sr-only"><table><caption>${esc(say('stats.heatmap_about'))}</caption>
      <thead><tr><th scope="col">${esc(say('stats.col_weekday'))}</th>${times.map(t => `<th scope="col">${esc(t)}</th>`).join('')}</tr></thead>
      <tbody>${s.heatmap.map((row, d) => `<tr><th scope="row">${esc(_weekdays(d))}</th>${row.map(v => `<td>${esc(_hours(v))}</td>`).join('')}</tr>`).join('')}</tbody></table></div>
    <div class="flex flex-wrap items-center justify-between gap-3 mt-4 text-xs text-outline">
      <p>${sayHtml('stats.peak', most, { hour: strong, slot: strong })}</p>
      <div class="flex items-center gap-1.5">${esc(say('stats.less'))} ${[1, 2, 3, 4, 5].map(i => `<span class="hm-cell hm-${i} hm-key"></span>`).join('')} ${esc(say('stats.more'))}</div>
    </div>`;
}

function _shareBars(items, name = esc) {
  const total = items.reduce((n, it) => n + it.seconds, 0) || 1;
  const max = Math.max(0, ...items.map(it => it.seconds));
  return items.map(it => _barRow(it.label, it.seconds, max, `${_hours(it.seconds)} · ${Texts.percent(it.seconds / total)}`, name(it.label))).join('');
}

const _pct = v => (v == null ? '–' : Texts.percent(v));

function _dateLong(day) {
  return _localDay(day).toLocaleDateString(Texts.locale(), { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' });
}

function _listeningDetailHtml(s) {
  const section = (title, body, note = '') => `<section><h3 class="font-headline font-bold text-2xl text-on-surface mb-3">${esc(title)}</h3>${body}${note ? `<p class="text-xs text-outline-v mt-2">${esc(note)}</p>` : ''}</section>`;
  const ls = s.longest_session;
  const sessionTip = ls ? `${new Date(ls.start * 1000).toLocaleDateString(Texts.locale(), { day: 'numeric', month: 'short' })}, ${say('count.tracks', { n: ls.listens })}` : '';
  const lib = s.library;
  const meter = (n, total, label) => _barRow(label, n, total, `${say('stats.of', { n, total })} · ${Texts.percent(total ? Math.max(n ? 0.01 : 0, n / total) : 0)}`);
  const skipped = s.most_skipped.map(tr => _statRow(0, _cover(tr.art_hash), tr.title, `${esc(tr.artist)} · ${esc(tr.album)}`,
    say('stats.of', { n: tr.skips, total: tr.listens }), tr.album_id ? `showAlbum(${tr.album_id}, ${tr.id})` : '')).join('');
  const full = s.top_full_albums.map((a, i) => _statRow(i + 1, _cover(a.art_hash), a.album, esc(a.artist || ''), `${a.times}×`, a.id ? `showAlbum(${a.id})` : '')).join('');
  const o = s.outcomes;
  const closed = o.finished + o.skipped + o.stopped;
  const seg = (n, cls, label) => (n ? `<span class="${cls}" style="flex:${n}" data-tip="${esc(`${label}|${Texts.number(n)} · ${Texts.percent(n / closed)}`)}"></span>` : '');
  const ended = { finished: say('stats.finished'), skipped: say('stats.skipped'), stopped: say('stats.stopped') };
  const key = what => `<span><i class="oc-key oc-${what}"></i>${esc(say('stats.with_share', { what: ended[what], share: _pct(o[what] / closed) }))}</span>`;
  return `
    ${section(say('stats.over_time'), `<div id="stats-over-time">${_overTimeHtml(s)}</div>
      <div class="grid grid-cols-2 md:grid-cols-4 gap-3 mt-8">
        ${_statTile(s.busiest_day ? _hours(s.busiest_day.seconds) : '–', `${say('stats.tile_busiest_day')}${s.busiest_day ? ` · ${_dateLong(s.busiest_day.day)}` : ''}`)}
        ${_statTile(say('time.days', { n: s.streak.current }), say('stats.tile_current_streak'))}
        ${_statTile(say('time.days', { n: s.streak.longest }), say('stats.tile_longest_streak'))}
        ${_statTile(ls ? _hours(ls.end - ls.start) : '–', `${say('stats.tile_longest_session')}${sessionTip ? ` · ${sessionTip}` : ''}`)}
      </div>`)}
    ${section(say('stats.when'), _heatmapHtml(s))}
    <div class="grid md:grid-cols-2 gap-x-12 gap-y-12">
      ${section(say('stats.genres'), _shareBars(s.genres, g => genreLink(g)), say('stats.genres_note'))}
      ${section(say('stats.decades'), _shareBars(s.decades, _group), say('stats.decades_note'))}
      ${section(say('stats.formats'), _shareBars(s.formats, _group))}
      ${section(say('stats.quality'), _shareBars(s.quality, _group))}
      ${section(say('stats.ages'), _shareBars(s.ages, _group), say('stats.ages_note'))}
      ${section(say('stats.of_library'), meter(lib.albums, lib.albums_total, say('stats.albums_heard')) + meter(lib.tracks, lib.tracks_total, say('stats.tracks_heard')))}
    </div>
    ${section(say('stats.skips'), `
      <div class="grid grid-cols-2 md:grid-cols-4 gap-3 mb-6">
        ${_statTile(_pct(s.skip_rate), say('stats.tile_skipped'))}${_statTile(_pct(s.completion), say('stats.tile_completion'))}
        ${_statTile(Texts.number(s.full_albums), say('stats.tile_full_albums'))}${_statTile(Texts.number(s.sessions), say('stats.tile_sessions'))}
      </div>
      ${closed ? `<div class="outcome-bar" role="img" aria-label="${esc(say('stats.outcomes_about'))}">${seg(o.finished, 'oc-finished', ended.finished)}${seg(o.skipped, 'oc-skipped', ended.skipped)}${seg(o.stopped, 'oc-stopped', ended.stopped)}</div>
      <div class="flex flex-wrap gap-x-5 gap-y-1 mt-2 text-xs text-on-surface-v">
        ${key('finished')}
        ${key('skipped')}
        ${key('stopped')}
      </div>` : ''}
      <div class="grid md:grid-cols-2 gap-x-12 gap-y-12 mt-10">
        <div><h4 class="font-label text-3xs uppercase tracking-widest text-outline mb-2">${esc(say('stats.most_skipped'))}</h4>
          <div class="space-y-0.5" data-rows>${skipped || `<p class="text-sm text-outline">${esc(say('stats.no_skipped'))}</p>`}</div></div>
        <div><h4 class="font-label text-3xs uppercase tracking-widest text-outline mb-2">${esc(say('stats.full'))}</h4>
          <div class="space-y-0.5" data-rows>${full || `<p class="text-sm text-outline">${esc(say('stats.no_full'))}</p>`}</div></div>
      </div>`)}`;
}

// The marks of a chart (a column, a square) are one Tab stop: the arrows go from one to the next (data-marks: so many in a row), Home and End to the ends of the
// row, and the bubble of the mouse shows, until Escape. The one with the focus has the bubble's words as its name. All the numbers are in a table beside the chart
const _mark = (tip, stop) => `data-tip="${esc(tip)}"${stop ? ` tabindex="0" role="img" aria-label="${esc(_markName(tip))}"` : ''}`;
const _markName = tip => tip.replace('|', ': ');

function _toMark(from, key) {
  const box = from.closest('[data-marks]'), marks = [...box.querySelectorAll('[data-tip]')], row = Number(box.dataset.marks);
  const at = marks.indexOf(from), start = at - (at % row);
  const to = { ArrowLeft: at - 1, ArrowRight: at + 1, ArrowUp: at - row, ArrowDown: at + row, Home: start, End: Math.min(marks.length, start + row) - 1 }[key];
  if (to === undefined || (row === marks.length && /Up|Down/.test(key))) return false;
  const next = marks[to];
  if (!next) return true;
  for (const name of ['tabindex', 'role', 'aria-label']) from.removeAttribute(name);
  next.tabIndex = 0;
  next.setAttribute('role', 'img');
  next.setAttribute('aria-label', _markName(next.dataset.tip));
  next.focus({ focusVisible: true });
  return true;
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
  const held = () => (document.activeElement?.matches('[data-marks] [data-tip]:focus-visible') ? document.activeElement : null);
  document.addEventListener('scroll', () => (held() && !tip.classList.contains('hidden') ? show({ target: held() }) : tip.classList.add('hidden')), true);
  document.addEventListener('focusin', e => { if (e.target === held()) show(e); });
  document.addEventListener('focusout', () => tip.classList.add('hidden'));
  document.addEventListener('keydown', e => {
    const at = e.target.closest?.('[data-marks] [data-tip]');
    if (!at || e.ctrlKey || e.metaKey || e.altKey) return;
    if (e.key === 'Escape' && !tip.classList.contains('hidden')) tip.classList.add('hidden');
    else if (!_toMark(at, e.key)) return;
    e.preventDefault();
    e.stopPropagation();
  }, true);
  return tip;
}

Acts.add({ setStatsGrain, setStatsPeriod, setStatsTab });
