// ─────────────────────────────────────────────────────────────────
//  ALBUM PAGE (#album/<id>): cover, tags, tracklist, album info; Back returns where the owner came from
// ─────────────────────────────────────────────────────────────────

let _detailList = [];
let _detailIndex = 0;

function _chip(text) {
  return `<span class="bg-surface-high/60 px-2.5 py-0.5 text-xs font-label rounded-full text-on-surface-v">${esc(text)}</span>`;
}

// the disc's own album tag, when it says more than the album title ("Karmacoma" in "Singles 90/98"; not "Anthology [CD2]")
function _discTitle(discTitle, albumTitle) {
  const norm = x => (x || '').toLowerCase().replace(/[\s\-_,.]*[(\[]?\s*(cd|disc|disk|disque)\s*\d+\s*[)\]]?\s*$/i, '').replace(/\W+/g, ' ').trim();
  return discTitle && norm(discTitle) && norm(discTitle) !== norm(albumTitle) ? discTitle : '';
}

function _discCount(album) {
  return new Set((album.tracks || []).map(t => t.disc_no || 0)).size;
}

/** "Disc 2 Low Tide", with its cover when the discs of a set have their own, and buttons to play that disc only. */
function _discHeadingHtml(album, t) {
  const own = _discTitle(t.disc_title, album.title);  // a set or a box set: each disc keeps its own title
  const ids = album.tracks.filter(x => x.disc_no === t.disc_no).map(x => x.id).join(',');
  const art = new Set(Object.values(album.disc_art || {}).filter(Boolean)).size > 1 ? album.disc_art[t.disc_no] : '';
  return `<div class="disc-heading" data-disc="${t.disc_no || 0}">
      ${art ? `<img src="/art/${esc(art)}-300.jpg" alt="" loading="lazy" class="w-9 h-9 rounded object-cover shrink-0">` : ''}
      <p class="min-w-0 flex-1 truncate font-label text-3xs uppercase tracking-[0.15em] text-primary">Disc ${t.disc_no || '?'}${own ? ` <span class="text-on-surface-v normal-case tracking-normal text-xs font-body ml-1">${esc(own)}</span>` : ''}</p>
      <span class="flex items-center shrink-0">
        <button class="track-action" data-on-click="playTracks([${ids}])" title="Play this disc" aria-label="Play disc ${t.disc_no}"><i class="bi bi-play-fill"></i></button>
        <button class="track-action" data-on-click="queueTracks([${ids}], 'next')" title="Play this disc next" aria-label="Play disc ${t.disc_no} next"><i class="bi bi-arrow-return-right"></i></button>
        <button class="track-action" data-on-click="queueTracks([${ids}], 'end')" title="Add this disc to the queue" aria-label="Add disc ${t.disc_no} to the queue"><i class="bi bi-plus-lg"></i></button>
      </span>
    </div>`;
}

/** The album's folder, or the folders of a set's discs when they are apart; each with a button to copy it. */
function _pathsHtml(album) {
  return (album.paths || [album.path]).filter(Boolean).map(p => `
        <div class="flex items-start gap-2 bg-surface-low rounded-lg px-3 py-2">
          <i class="bi bi-folder2-open text-primary mt-0.5 shrink-0"></i>
          <span class="album-path flex-1 min-w-0 font-mono text-xs text-on-surface-v break-all select-all">${esc(p)}</span>
          <button class="shrink-0 text-outline hover:text-primary transition-colors" data-on-click="copyAlbumPath(this)" title="Copy the folder path">
            <i class="bi bi-clipboard text-sm"></i>
          </button>
        </div>`).join('');
}

/** `only`: the tracks of this disc, without its heading. A tap plays the whole album from there, whatever is shown. */
function _tracklistHtml(album, only = null) {
  const discs = new Set(album.tracks.map(t => t.disc_no || 0));
  const multiDisc = discs.size > 1;
  let lastDisc = null;
  const various = artistKey(album.artist) === 'various artists' || album.tracks.some(t => t.artist && artistKey(t.artist) !== artistKey(album.artist));
  return album.tracks.map((t, i) => {
    if (only !== null && (t.disc_no || 0) !== only) return '';
    let header = '';
    if (multiDisc && only === null && t.disc_no !== lastDisc) {
      lastDisc = t.disc_no;
      header = _discHeadingHtml(album, t);
    }
    return `${header}
      <div class="track-row track-playable" data-track-id="${t.id}" data-on-click="playAlbum(${album.id}, ${i})" title="Play from here">
        <span class="track-place font-label text-xs text-outline tabular-nums"><span class="track-no">${t.track_no || ''}</span>${PlayingIcon.html('track-now')}<i class="bi bi-play-fill track-play"></i></span>
        <div class="min-w-0">
          <p ${rowKey()} title="${esc(t.title)}" class="track-name text-sm text-on-surface${various && t.artist ? ' truncate' : ''}">${esc(t.title)}</p>
          ${various && t.artist ? `<p class="text-xs text-on-surface-v truncate">${esc(t.artist)}</p>` : ''}
        </div>
        <span class="track-end">
          ${t.plays || t.listened >= 60 ? `<span class="track-plays font-label text-xs text-outline tabular-nums" title="${_playsTitle(t)}">${t.plays} play${t.plays === 1 ? '' : 's'}</span>` : ''}
          <span class="track-length font-label text-sm text-on-surface-v tabular-nums">${fmtDuration(t.duration)}</span>
          <span class="track-buttons" data-on-click="event.stopPropagation()">${heartButton('track', t.id, t.liked, '', t.title)}${Playlists.lineButtons(t.id, t.plays || t.listened >= 60 ? _playsTitle(t) : '')}</span>
        </span>
      </div>`;
  }).join('');
}

function _playsTitle(t) {
  const n = `Played ${t.plays} time${t.plays === 1 ? '' : 's'}`;
  return t.listened >= 60 ? `${n} · ${fmtLength(t.listened)} listened in all` : n;
}

function _renderAlbumBody(album, track = null) {
  const cover = artUrl(album, 800);
  const coverHtml = cover
    ? `<div class="album-cover relative group"><img src="${esc(cover)}" alt="" data-broken="hide">
        <button data-home class="cover-edit-btn" data-on-click="openCoverPicker()" title="Choose another cover" aria-label="Change cover"><i class="bi bi-image"></i> Change cover</button></div>`
    : `<div class="album-cover flex flex-col gap-3 items-center justify-center text-outline-v"><i class="bi bi-vinyl text-6xl"></i>
        <button data-home class="btn-ghost-new" data-on-click="openCoverPicker()"><i class="bi bi-image"></i> Find a cover</button></div>`;
  const prev = _detailIndex > 0;
  const next = _detailIndex < _detailList.length - 1;
  const discs = _discCount(album);
  const tag = document.querySelector(`#album-tags[data-album-id="${album.id}"] .tag-input`);  // the same album again: what is typed there stays
  const typed = tag?.value, typing = !!tag && tag === document.activeElement;

  document.getElementById('detail-body').innerHTML = `
    <div class="flex items-center justify-between gap-3 mb-6">
      <button class="album-back" data-on-click="closeAlbum()" title="Back (Esc)"><i class="bi bi-arrow-left text-lg"></i> Back</button>
      <div class="flex items-center gap-1.5">
        <button class="detail-overlay-btn" data-on-click="_navigateAlbum(-1)" ${prev ? '' : 'disabled'} title="Previous album (←)"><i class="bi bi-chevron-left text-sm"></i></button>
        <button class="detail-overlay-btn" data-on-click="_navigateAlbum(1)" ${next ? '' : 'disabled'} title="Next album (→)"><i class="bi bi-chevron-right text-sm"></i></button>
      </div>
    </div>
    <div class="album-top${Discs.many(album) ? ' many-discs' : ''}">
      <div class="album-top-cover">${coverHtml}${album.cover_page ? discogsCredit(album.cover_page) : ''}</div>
      <div class="min-w-0 space-y-5">
        <div>
          <p class="font-label text-2xs uppercase tracking-[0.15em] font-bold text-primary mb-2">${discs > 1 ? `Album · ${discs} discs` : 'Album'}</p>
          <h3 class="font-headline font-bold text-3xl @xl:text-4xl @5xl:text-5xl text-on-surface tracking-tight leading-tight line-clamp-3 break-words" data-page-name>${esc(album.title)}</h3>
          <a href="${esc(artistHash(album.artist))}" class="block font-headline italic text-xl text-on-surface-v hover:text-primary transition-colors mt-2 truncate"
            title="All albums by ${esc(album.artist)}">${esc(album.artist)}</a>
        </div>
        <div class="album-chips flex flex-wrap gap-1.5">
          ${album.arriving ? `<span class="info-chip arriving-chip" title="The album is still being copied to the music folder: more tracks may come">
            <i class="bi bi-arrow-down-circle"></i> Arriving · ${album.track_count} track${album.track_count === 1 ? '' : 's'} so far</span>` : ''}
          ${album.year ? _chip(album.year) : ''}
          ${album.format ? _chip(album.format) : ''}
          ${discs > 1 ? _chip(`${discs} discs`) : ''}
          ${_chip(`${album.track_count} tracks`)}
          ${_chip(fmtLength(album.duration))}
          ${genreChips(album.genre)}
          ${Labels.chips(album.labels)}
          ${album.plays ? _chip(`${album.plays} plays`) : ''}
          ${album.listened >= 60 ? _chip(`${fmtLength(album.listened)} listened`) : ''}
          ${discogsChip(album)}
        </div>
        <div class="flex flex-wrap items-center gap-2">
          <button class="btn-primary-new btn-compact" data-on-click="playAlbum(${album.id}, 0)" aria-label="Play"><i class="bi bi-play-fill text-lg"></i><span>Play</span></button>
          <button class="btn-ghost-new btn-compact" data-on-click="queueAlbum(${album.id}, 'next')" title="Play after the current track" aria-label="Play next"><i class="bi bi-arrow-return-right"></i><span>Play next</span></button>
          <button class="btn-ghost-new btn-compact" data-on-click="queueAlbum(${album.id}, 'end')" title="Add to the end of the queue" aria-label="Add to queue"><i class="bi bi-plus-lg"></i><span>Add to queue</span></button>
          ${album.set ? `<button data-home class="btn-ghost-new btn-compact" data-on-click="AlbumSets.open([${album.id}])" title="Order and names of the discs, title, cover; ungroup" aria-label="Edit set"><i class="bi bi-collection"></i><span>Edit set</span></button>`
            : '<button data-home class="btn-ghost-new btn-compact" data-on-click="AlbumEdit.open()" title="Title, artist, year, genres and cover" aria-label="Edit"><i class="bi bi-pencil"></i><span>Edit</span></button>'}
          ${heartButton('album', album.id, album.liked, 'text-xl', album.title)}
        </div>
        ${_tagEditorHtml(album)}
        ${AlbumSets.hintHtml(album)}
        ${album.missing_discs?.length ? `<p class="text-xs text-outline"><i class="bi bi-exclamation-triangle text-amber mr-1"></i>Not in the library right now: ${esc(album.missing_discs.join(', '))}. Back when the folder is.</p>` : ''}
      </div>
    </div>
    <div class="grid gap-8 mt-10 @5xl:grid-cols-[minmax(0,1fr)_minmax(320px,420px)] items-start">
      <div class="min-w-0">
        ${AlbumSets.oneHtml(album)}
        ${Discs.html(album, track)}
      </div>
      <div class="space-y-4 min-w-0">
        <div id="album-info">${_albumInfoHtml(album)}</div>
${_pathsHtml(album)}
        ${album.set || album.arriving || album.set_hint ? '' : `<button data-home class="set-link" data-on-click="AlbumSets.open([${album.id}])"><i class="bi bi-collection"></i> Group with other discs</button>`}
      </div>
    </div>`;
  const field = typed || typing ? document.querySelector('#album-tags .tag-input') : null;
  if (field) field.value = typed;
  if (field && typing) field.focus({ preventScroll: true });
  if (typeof _markCurrentTrack === 'function') _markCurrentTrack();
}

// ── about this album (MusicBrainz + Wikipedia, fetched by the server after scans) ──

function _paragraphs(text) {
  return text.split(/\n{1,}/).map(p => p.trim()).filter(Boolean).map(p => `<p>${esc(p)}</p>`).join('');
}

/** `discogs`: the Discogs link with the others; not where the chips above already have it. */
function _albumInfoHtml(album, discogs = false) {
  const info = album.info;
  const refresh = `<button data-home class="text-xs text-outline hover:text-primary transition-colors" data-on-click="refreshAlbumInfo(${album.id}, this)" title="Look this album up again online">
    <i class="bi bi-arrow-repeat"></i> Refresh info</button>`;
  if (!info) {
    return `<div class="flex items-center justify-between text-xs text-outline"><span><i class="bi bi-hourglass-split mr-1"></i>Album info not fetched yet.</span>${refresh}</div>`;
  }
  const all = (info.links || []).filter(l => l.type !== 'Discogs');
  if (discogs && album.discogs_url) all.splice(all[0]?.type === 'MusicBrainz' ? 1 : 0, 0, { type: 'Discogs', url: album.discogs_url });
  const links = all.map(l => `<a href="${esc(l.url)}" target="_blank" rel="noopener" class="about-link">${esc(l.type)} <i class="bi bi-box-arrow-up-right"></i></a>`).join('');
  if (info.status !== 'found') {
    const why = info.status === 'error' ? 'Could not reach the online sources; it will be retried.' : 'No information found online for this album.';
    return `<div class="flex items-center justify-between text-xs text-outline"><span>${why}</span>${refresh}</div>
      ${links ? `<div class="flex flex-wrap gap-2 pt-3">${links}</div>` : ''}`;
  }
  const facts = [];
  if (info.first_release_date) facts.push(`Released ${esc(info.first_release_date)}`);
  if (info.primary_type) facts.push(esc(info.primary_type));
  const genres = genreChips(info.genres || []);
  const sections = (info.sections || []).map(s => `
    <details class="about-section"><summary>${esc(s.title)}</summary><div class="about-text">${_paragraphs(s.text)}</div></details>`).join('');
  const source = info.wikipedia_url
    ? `Text from <a href="${esc(info.wikipedia_url)}" target="_blank" rel="noopener" class="underline hover:text-primary">Wikipedia${info.wikipedia_lang && info.wikipedia_lang !== 'en' ? ` (${esc(info.wikipedia_lang)})` : ''}</a>,
       <a href="https://creativecommons.org/licenses/by-sa/4.0/" target="_blank" rel="noopener" class="underline hover:text-primary">CC BY-SA 4.0</a>. Album data from MusicBrainz.`
    : info.source ? esc(info.source) : 'Album data from MusicBrainz. No Wikipedia article found.';  // source: the demo's own albums
  return `
    <section class="space-y-3 pt-2">
      <div class="flex items-baseline justify-between gap-3">
        <h4 class="font-headline font-bold text-xl text-on-surface">About this album</h4>
        ${refresh}
      </div>
      ${facts.length ? `<p class="font-label text-xs text-outline uppercase tracking-widest">${facts.join(' · ')}</p>` : ''}
      ${genres ? `<div class="flex flex-wrap gap-1.5">${genres}</div>` : ''}
      ${info.lead ? `<div class="about-text">${_paragraphs(info.lead)}</div>` : ''}
      ${sections}
      ${links ? `<div class="flex flex-wrap gap-2 pt-1">${links}</div>` : ''}
      <p class="text-2xs text-outline">${source}</p>
    </section>`;
}

async function refreshAlbumInfo(albumId, btn) {
  btn.disabled = true;
  btn.innerHTML = '<span class="inline-block w-3 h-3 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></span> Looking up…';
  try {
    const album = await apiPost(`/api/albums/${albumId}/info/refresh`);
    _playingAlbums.set(albumId, Promise.resolve(album));
    if (_currentAlbum && _currentAlbum.id === albumId) {
      _currentAlbum = album;
      document.getElementById('album-info').innerHTML = _albumInfoHtml(album);
    }
    updateDiscogsChips(album);
    const inDrawer = document.getElementById('drawer-album-info');
    if (inDrawer && _drawerAlbumId === albumId) inDrawer.innerHTML = _albumInfoHtml(album);
    if (typeof NowPlaying !== 'undefined') NowPlaying.albumChanged(albumId);
  } catch (e) {
    toast('Could not look the album up', 'error');
    btn.disabled = false;
  }
}

// ── the drawer's Album tab: the playing album (tracklist and info) beside any page, the Now Playing screen too ──

const _playingAlbums = new Map();  // album id -> Promise of the album, for the drawer and the Now Playing screen
let _drawerAlbumId = null;

/** The album, from the server once per page load (fresh: `reload`). */
function playingAlbum(id, reload = false) {
  if (reload || !_playingAlbums.has(id)) {
    const p = apiGet(`/api/albums/${id}`);
    p.catch(() => { if (_playingAlbums.get(id) === p) _playingAlbums.delete(id); });
    _playingAlbums.set(id, p);
  }
  return _playingAlbums.get(id);
}

/** Fill the Album tab with what plays; `force`: the tab was just opened (fresh likes and plays). */
async function loadDrawerAlbum(force = false) {
  const el = document.getElementById('album-panel');
  const t = playerState?.track;
  if (!t) {
    _drawerAlbumId = null;
    el.innerHTML = `<div class="text-center py-10 text-outline"><i class="bi bi-vinyl text-4xl text-outline-v block mb-3"></i>
      ${playerState?.external ? 'The device plays from another source.' : 'Nothing playing. The album of the track playing shows here.'}</div>`;
    return;
  }
  if (isEpisode(t)) {
    if (force || _drawerAlbumId !== `episode:${t.id}`) Podcasts.inDrawer(el, t);
    _drawerAlbumId = `episode:${t.id}`;
    return;
  }
  if (!force && _drawerAlbumId === t.album_id) {
    _markCurrentTrack();
    return;
  }
  _drawerAlbumId = t.album_id;
  let album;
  try {
    album = await playingAlbum(t.album_id, force);
  } catch (e) {
    if (_drawerAlbumId === t.album_id) el.innerHTML = moreFailedHtml('loadDrawerAlbum(true)', 'The album');
    return;
  }
  if (_drawerAlbumId !== album.id) return;  // another album meanwhile
  const discs = _discCount(album);
  const cover = artUrl(album, 300);
  el.innerHTML = `
    <div class="flex items-center gap-4 pt-4 pb-3">
      ${cover ? `<img src="${esc(cover)}" alt="" class="w-20 h-20 rounded object-cover shrink-0">` : '<div class="w-20 h-20 rounded bg-surface-low flex items-center justify-center shrink-0"><i class="bi bi-vinyl text-3xl text-outline-v"></i></div>'}
      <div class="min-w-0 flex-1">
        <h4 class="font-headline font-bold text-xl text-on-surface leading-tight line-clamp-2">${albumLink({ id: t.id, album_id: album.id, album: album.title })}</h4>
        <p class="font-headline italic text-on-surface-v truncate">${esc(album.artist)}</p>
        <button class="mt-1 font-label text-2xs uppercase tracking-[0.12em] font-bold text-primary-dim hover:text-primary" data-on-click="showAlbum(${album.id})">
          Album page <i class="bi bi-arrow-right"></i></button>
      </div>
      ${heartButton('album', album.id, album.liked, 'text-xl', album.title)}
    </div>
    <div class="flex flex-wrap gap-1.5 pb-3">
      ${album.year ? _chip(album.year) : ''}
      ${album.format ? _chip(album.format) : ''}
      ${discs > 1 ? _chip(`${discs} discs`) : ''}
      ${_chip(`${album.track_count} tracks`)}
      ${_chip(fmtLength(album.duration))}
      ${genreChips(album.genre)}
          ${Labels.chips(album.labels)}
      ${discogsChip(album)}
    </div>
    <div data-rows class="bg-surface-low rounded-lg py-1 tracklist">${_tracklistHtml(album)}</div>
    <div id="drawer-album-info" class="pt-4">${_albumInfoHtml(album)}</div>`;
  _markCurrentTrack();
  el.querySelector('.track-current')?.scrollIntoView({ block: 'nearest' });
}

// ── likes and tags ───────────────────────────────────────

/** `name`: what it likes, for who hears the page. It stays the same when the heart is pressed: aria-pressed says that. */
function heartButton(kind, id, liked, size, name) {
  liked = _likeGoing(`${kind}:${id}`)?.wanted ?? liked;  // the list may be from before the tap
  return `<button class="heart-btn ${liked ? 'liked' : ''}" data-like="${kind}:${id}" data-on-click="toggleLike('${kind}', ${id}, this)" aria-label="Like ${esc(name)}" aria-pressed="${!!liked}" title="${liked ? 'Unlike' : 'Like'}">
    <i class="bi ${liked ? 'bi-heart-fill' : 'bi-heart'} ${size}"></i></button>`;
}

const _likesGoing = new Map();  // what is on its way: { wanted, saved: what the server knows, going, tail }
const _likeGoing = key => _likesGoing.size ? _likesGoing.get(`${WaxProfile.get()} ${key}`) : undefined;
const LIKE_PATIENCE = 20000;     // ms: a line that went away unseen must not hold up the taps after it

/** The heart shows the tap at once, or a slow line is tapped again to be sure. A second tap takes the first back and is told after it; what
 *  could not be saved goes back to what the server knows. */
async function toggleLike(kind, id, btn) {
  const who = WaxProfile.get();  // it is this person's, also when another one is chosen before it is sent
  const key = `${kind}:${id}`, mine = `${who} ${key}`;
  const was = btn.classList.contains('liked');
  const s = _likesGoing.get(mine) || { wanted: was, saved: was, going: 0, tail: Promise.resolve() };
  const liked = !s.wanted;
  s.wanted = liked;
  s.going++;
  _likesGoing.set(mine, s);
  _likedHere.set(key, Date.now());
  showLike(kind, id, liked);
  const told = s.tail.then(() => apiPost('/api/like', { kind, id, liked }, LIKE_PATIENCE, { 'X-Wax-Profile': who }));
  s.tail = told.then(() => { s.saved = liked; }, () => {});
  let failed = false;
  try {
    await told;
  } catch (e) {
    failed = true;
  }
  await s.tail;
  if (--s.going) return;  // tapped again meanwhile: the last one says how it is
  _likesGoing.delete(mine);
  if (who !== WaxProfile.get()) {  // the page is about somebody else by now
    if (failed) toast('Could not save the like', 'error');
    return;
  }
  if (!failed) _likedHere.set(key, Date.now());
  const hearts = showLike(kind, id, s.saved);
  if (failed) toast('Could not save the like', 'error');
  else WaxParticles[liked ? 'hearts' : 'broken'](btn.isConnected ? btn : hearts.find(b => b.offsetParent) || btn);  // drawn again meanwhile: the new one
  if (typeof onLikesChanged === 'function') onLikesChanged();
}

// Every heart for this item on screen (album page, track rows, search results, now-playing bar).
function showLike(kind, id, liked) {
  const hearts = [...document.querySelectorAll(`[data-like="${kind}:${id}"]`)];
  hearts.forEach(b => {
    b.classList.toggle('liked', liked);
    b.title = liked ? 'Unlike' : 'Like';
    b.setAttribute('aria-pressed', String(liked));
    const i = b.querySelector('i');
    i.classList.toggle('bi-heart-fill', liked);
    i.classList.toggle('bi-heart', !liked);
  });
  if (kind === 'album') {
    const a = albums.find(x => x.id === id);
    if (a) a.liked = liked;
  } else if (kind === 'episode') {
    Playlists.liked(id, liked);  // first: the other may draw its lines again
    Podcasts.showLiked(id, liked);
    if (playerState?.track?.id === id) playerState.track.liked = liked;
  } else {
    for (const list of [_tl.tracks, _searchResults, likedTracks, _currentAlbum?.tracks || []]) for (const t of list) if (t.id === id) t.liked = liked;  // drawn again from these
    Playlists.liked(id, liked);
  }
  return kind === 'episode' ? [...document.querySelectorAll(`[data-like="episode:${id}"]`)] : hearts;  // a row may have got its heart only now
}

// Likes made on another screen come with the player's state. Those of the first answer are in the page already.
const _likedHere = new Map();  // when an item was tapped here: an answer from just before does not undo it
const LIKED_HERE_MS = 3000;
let _likesSeen = null;  // { of: the profile, n: the last one seen }

function likesSaid(state) {
  const said = state.likes || [];
  const last = said.length ? said[said.length - 1].n : 0;
  if (!_likesSeen || _likesSeen.of !== state.profile) { _likesSeen = { of: state.profile, n: last }; return; }
  for (const l of said) if (l.n > _likesSeen.n && _likeGoing(`${l.kind}:${l.id}`)) _likeGoing(`${l.kind}:${l.id}`).saved = l.liked;  // its own answer may be lost
  const news = said.filter(l => l.n > _likesSeen.n && !_likeGoing(`${l.kind}:${l.id}`) && !(Date.now() - _likedHere.get(`${l.kind}:${l.id}`) < LIKED_HERE_MS));
  _likesSeen.n = Math.max(_likesSeen.n, last);
  if (!news.length) return;
  news.forEach(l => showLike(l.kind, l.id, l.liked));
  if (typeof onLikesChanged === 'function') onLikesChanged();
}

function _tagEditorHtml(album) {
  const chips = album.tags.map(t => `
    <span class="tag-chip">${tagLink(t)}<button data-tag="${esc(t)}" data-on-click="removeAlbumTag(${album.id}, this.dataset.tag)" title="Remove tag"><i class="bi bi-x"></i></button></span>`).join('');
  return `
    <div class="flex flex-wrap items-center gap-1.5" id="album-tags" data-album-id="${album.id}">
      <i class="bi bi-tags text-outline mr-1"></i>
      ${chips}
      <input class="tag-input" list="tag-suggestions" aria-label="Add a tag" placeholder="${album.tags.length ? 'Add a tag' : 'Add a tag (e.g. late night)'}"
             autocapitalize="off" autocorrect="off" spellcheck="false"
             data-on-keydown="typedTag(${album.id}, this, event)"
             data-on-input="typedTag(${album.id}, this, event)">
    </div>`;
}

/** A tag picked from the suggestions, not typed: the browser puts in the whole text at once, and says "insertReplacementText"
 *  or, as some do, nothing. A tag typed to its last letter still waits for Enter: it may be the start of a longer one. */
function _tagChosen(e) {
  if (e.inputType && e.inputType !== 'insertReplacementText') return false;
  return [...document.getElementById('tag-suggestions').options].some(o => o.value === e.target.value);
}

/** The field for a new tag: Enter, or one that is picked. */
function typedTag(album, input, e) {
  if (e.type === 'keydown' ? e.key !== 'Enter' || !input.value.trim() : !_tagChosen(e)) return;
  const text = input.value;
  input.value = '';
  addAlbumTag(album, text).then(saved => {
    if (saved) return;
    const field = document.querySelector(`#album-tags[data-album-id="${album}"] .tag-input`);
    if (field && !field.value) field.value = text;  // not typed again
  });
}

let _currentAlbum = null;

let _tagsSaving = Promise.resolve();  // one change after the other: each is made to the tags that the one before left

/** `change` makes the album's new tags from those it has. Tells whether they were saved. The answer may come when another album is on the page. */
function _changeAlbumTags(albumId, change) {
  const album = _currentAlbum;
  if (album?.id !== albumId) return Promise.resolve(true);
  return _tagsSaving = _tagsSaving.then(async () => {
    let tags;
    try {
      ({ tags } = await apiPost(`/api/albums/${albumId}/tags`, { tags: change(album.tags) }, LIKE_PATIENCE));
    } catch (e) {
      toast('Could not save the tags', 'error');
      return false;
    }
    album.tags = tags;
    const a = albums.find(x => x.id === albumId);
    if (a) a.tags = tags;
    if (_currentAlbum?.id === albumId) {
      _currentAlbum.tags = tags;
      _drawAlbumTags();
    }
    loadTags();
    return true;
  });
}

/** The tags again. What is being typed there meanwhile stays. */
function _drawAlbumTags() {
  const box = document.getElementById('album-tags');
  if (!box) return;
  const typed = box.querySelector('.tag-input').value;
  const at = document.activeElement;
  const mine = at === document.body || box.contains(at);
  box.outerHTML = _tagEditorHtml(_currentAlbum);
  const input = document.querySelector('#album-tags .tag-input');
  input.value = typed;
  if (mine) input.focus();
}

function addAlbumTag(albumId, tag) {
  return _changeAlbumTags(albumId, tags => [...tags, tag.trim()]);
}

function removeAlbumTag(albumId, tag) {
  _changeAlbumTags(albumId, tags => tags.filter(t => t !== tag));
}

async function copyAlbumPath(btn) {
  const el = btn.parentElement.querySelector('.album-path');
  if (await copyText(el.textContent)) toast('Folder path copied', 'success');
  else {
    const range = document.createRange();
    range.selectNodeContents(el);
    const sel = window.getSelection();
    sel.removeAllRanges();
    sel.addRange(range);
    toast('Path selected, copy it with the keyboard');
  }
}

let _showSeq = 0;
let _albumFromApp = false;  // the page was opened from inside the app: Back goes back in history

let _albumAfresh = false;  // opened from somewhere in the app: from its top. Else it is gone back to, where it was left

let _albumTrack = null;  // the track the page is opened for

/** Open an album page from anywhere in the app (a new history entry, so the browser's Back works too). `track`: the one it is opened
 *  for: of an album of many discs, its disc. */
function showAlbum(id, track = null) {
  if (currentView === 'album' && location.hash === `#album/${id}`) return track ? _trackInSight(track) : undefined;
  _albumFromApp = true;
  if (location.hash !== `#album/${id}`) _albumAfresh = true;  // a second tap while it is on its way opens nothing more
  _albumTrack = track;
  location.hash = `#album/${id}`;  // routeFromHash opens it
}

const PAGE_WAIT = 250;  // ms: how long the page an album is opened from stays, for the album to arrive

async function openAlbumPage(id) {
  const seq = ++_showSeq;
  PopMenu.close();  // it may be about the album that goes
  const track = _albumTrack;
  _albumTrack = null;
  // out of Now Playing, or with the browser's Back; the page is still there (it is emptied as soon as another album is asked for)
  const back = !_albumAfresh && _currentAlbum?.id === id && !!document.getElementById('detail-body').firstElementChild;
  _albumAfresh = false;
  _detailList = sortedFiltered();
  _detailIndex = Math.max(0, _detailList.findIndex(a => a.id === id));
  if (location.hash !== `#album/${id}`) history.replaceState(null, '', `#album/${id}`);  // startup may have set #library
  const asked = apiGet(`/api/albums/${id}`);
  asked.catch(() => {});  // told below
  const opening = currentView !== 'album';  // from one album to the next: no flight, and nothing to wait for
  if (opening) {
    // the wall stays until the album is here: an empty page, or the album as it was seen last, would show before the cover flies
    await Promise.race([asked.catch(() => {}), new Promise(done => setTimeout(done, PAGE_WAIT))]);
    if (seq !== _showSeq || location.hash !== `#album/${id}`) return;  // gone elsewhere meanwhile
  }
  if (!back) document.getElementById('detail-body').innerHTML = '';
  const place = back ? (opening ? _viewScroll.album : window.scrollY) || 0 : 0;
  if (opening && !place && !track) CoverFlight.leave(id);  // it lands at the page's top
  navigateTo('album');
  window.scrollTo(0, place);
  const wanted = () => seq === _showSeq && location.hash === `#album/${id}`;  // paging fast: only the last album asked for; and not after a Back
  let album;
  try {
    album = await asked;
  } catch (e) {
    if (back && e.status !== 404 && document.getElementById('detail-body').firstElementChild) return;  // no answer just now: the page is still there
    if (wanted()) {
      toast(failureText(e, 'Album not found'), 'error');
      closeAlbum();
    }
    return;
  }
  if (!wanted()) return;
  if (album.set && album.id !== id) {  // an album grouped since: the server answers with its set
    history.replaceState(null, '', `#album/${album.id}`);
    _detailIndex = Math.max(0, _detailList.findIndex(a => a.id === album.id));
  }
  if (!back || track) Discs.leave();  // gone back to, it is the same page: its disc stays
  const y = window.scrollY;
  _currentAlbum = album;
  _renderAlbumBody(album, track);
  if (back) window.scrollTo(0, y);
  if (track) _trackInSight(track);
  else if (!place) CoverFlight.land(id);
  Keys.goTo(document.querySelector('#detail-body .album-back'));
}

/** The page was opened for one track: where it lies further down, it is brought in sight; the top of the page stays where both fit. */
function _trackInSight(id) {
  Discs.showTrack(id);
  const row = document.querySelector(`#detail-body .track-row[data-track-id="${Number(id)}"]`), at = row?.getBoundingClientRect();
  if (at && (at.top < 0 || at.bottom > window.innerHeight * 0.8)) row.scrollIntoView({ block: 'center', behavior: 'instant' });  // the player's bar covers what is lowest
}

/** The open album again, for another person: its likes and plays are theirs. */
async function reloadAlbumPage() {
  const a = _currentAlbum;
  if (!a) return;
  try {
    const album = await apiGet(`/api/albums/${a.id}`);
    if (currentView !== 'album' || _currentAlbum?.id !== a.id) return;
    const y = window.scrollY;
    _currentAlbum = album;
    _renderAlbumBody(album);
    window.scrollTo(0, y);
  } catch (e) { /* the page stays as it is */ }
}

/** The page of an album being copied: shown again with the tracks arrived so far (init.js, when the arrivals change). */
async function refreshArrivingAlbum(arriving) {
  const a = _currentAlbum;
  if (currentView !== 'album' || !a || !(a.arriving || arriving.includes(a.id))) return;
  let album;
  try {
    album = await apiGet(`/api/albums/${a.id}`);
  } catch (e) {
    return;
  }
  if (currentView !== 'album' || _currentAlbum?.id !== a.id) return;
  const y = window.scrollY;
  _currentAlbum = album;
  _renderAlbumBody(album);
  window.scrollTo(0, y);
}

function closeAlbum() {
  if (_albumFromApp) {
    _albumFromApp = false;
    history.back();
  } else {
    location.hash = '#library';  // opened from a link: there is nothing in the app to go back to
  }
}

function _navigateAlbum(delta) {
  const next = _detailList[_detailIndex + delta];
  if (!next) return;
  openAlbumPage(next.id);  // replaces the address: paging does not pile up history entries
}

document.addEventListener('keydown', e => {
  if (currentView !== 'album' || AppModal.top()) return;  // a dialog over the page (cover picker) handles its keys
  if (NowPlaying.isOpen() || e.altKey || e.ctrlKey || e.metaKey) return;  // the page is under that screen; Alt or Command with an arrow is the browser's Back
  // arrows move the cursor in a text field, and seek on the focused seek bar: not the album
  if (e.target.closest?.('input, textarea, select, [role="slider"]')) return;
  if (e.key === 'ArrowLeft') _navigateAlbum(-1);
  if (e.key === 'ArrowRight') _navigateAlbum(1);
  if (e.key === 'Escape' && !(typeof queueIsOpen === 'function' && queueIsOpen())) closeAlbum();  // the drawer closes first
});

Acts.add({ _navigateAlbum, closeAlbum, copyAlbumPath, loadDrawerAlbum, refreshAlbumInfo, removeAlbumTag, showAlbum, toggleLike, typedTag });
