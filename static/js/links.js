// ─────────────────────────────────────────────────────────────────
//  LINKS: names that lead to their page. A name with a page is a real link (<a href="#...">: keyboard, middle click,
//  long press and Back are the browser's own); a name without one is plain text. At rest a link looks like the text
//  around it (.wx-link in styles.css).
// ─────────────────────────────────────────────────────────────────

let _artistPages = new Set();
let _genrePages = new Set();
let _pagesOf = null;  // the list of albums the sets were made from (library.js puts a new one when it changes)

function _pages() {
  if (_pagesOf === albums) return;
  _pagesOf = albums;
  _artistPages = new Set(albums.map(a => artistKey(a.artist)));
  _genrePages = new Set(albums.flatMap(a => [...albumGenres(a).keys()]));
}

/** The artist page lists the albums under that name: a guest or the artist of one track on a compilation has none. */
function hasArtistPage(name) {
  _pages();
  const key = artistKey(name);
  return !!key && _artistPages.has(key);
}

/** HTML of an artist's name: a link to the artist page, or the plain name. */
function artistLink(name) {
  if (!hasArtistPage(name)) return esc(name);
  return `<a class="wx-link" href="${esc(artistHash(name))}" title="All albums by ${esc(name)}">${esc(name)}</a>`;
}

/** HTML of the name of a track's album: a link to its page, with the track in sight. Plain when it has none here (another server's, a file
 *  that is gone). `line`: in a line of a list, where only a mouse finds it: a finger there plays the line. */
function albumLink(t, line = false) {
  const id = t.album_id, name = esc(t.album || '');
  if (!name || !(id > 0 && id < 1e12)) return name;  // from there on: another wax-player's (server/otherserver.py FOREIGN)
  return `<a class="wx-link${line ? ' by-mouse' : ''}" href="#album/${id}" data-album="${id}" data-track-in="${Number(t.id) || ''}" title="Go to the album">${name}</a>`;
}

/** HTML of one genre: a link to its albums, or plain text when the library has none under that name (one found online).
 *  `cls`, `plain`: the classes of either, for a chip. */
function genreLink(name, cls = '', plain = cls) {
  const key = String(name).trim().toLowerCase();
  _pages();
  if (!_genrePages.has(key)) return plain ? `<span class="${plain}">${esc(name)}</span>` : esc(name);
  return `<a class="wx-link ${cls}" href="${esc(browseHash('genres', key))}" title="All albums in ${esc(name)}">${esc(name)}</a>`;
}

const _GENRE_CHIP = 'border border-outline-v/30 px-2.5 py-0.5 text-xs font-label rounded-full';

/** The chips of a genre tag, one for each genre in it ("Techno, Electronic"). */
function genreChips(genres) {
  const names = Array.isArray(genres) ? genres : [...albumGenres({ genre: genres }).values()];
  return names.map(g => genreLink(g, `${_GENRE_CHIP} text-on-surface-v`, `${_GENRE_CHIP} text-outline`)).join('');
}

/** HTML of a tag: a link to its albums. */
function tagLink(tag) {
  return `<a class="wx-link" href="${esc(browseHash('tags', tag))}" title="All albums tagged ${esc(tag)}">${esc(tag)}</a>`;
}

/** Puts `html` in `el` only when it changed: the player draws at every poll, and a link replaced under a finger loses its tap. */
function drawLinks(el, html) {
  if (el._drawn === html) return;
  el._drawn = html;
  el.innerHTML = html;
}

// A click on a link is the link's alone: what is around it (the player bar, a row that plays) does not act too. What would
// cover or narrow the page it leads to steps aside: a dialog, the drawer where it lies over the page, the search words.
document.addEventListener('click', e => {
  const link = e.target.closest?.('a.wx-link');
  if (!link) return;
  e.stopPropagation();
  if (e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;  // a new tab or window: this page stays as it is
  if (queueIsOpen() && !window.matchMedia('(min-width: 1024px)').matches) closeQueue();
  if (document.getElementById('filter-input').value) clearFilter();
  const { album, trackIn, ofPodcast, episodeIn } = link.dataset;  // these pages open with the track or the episode in sight
  const go = album ? () => showAlbum(Number(album), Number(trackIn) || null) : ofPodcast ? () => Podcasts.open(Number(ofPodcast), Number(episodeIn)) : null;
  if (!AppModal.top()) {
    if (go) { e.preventDefault(); go(); }
    return;
  }
  e.preventDefault();  // a dialog holds the page's scroll until it is gone: then the page moves on
  let last;
  while (AppModal.top()) {
    last = document.getElementById(AppModal.top());
    AppModal.hide(last.id);
  }
  last.addEventListener('modal:hidden', go || (() => { location.hash = link.hash; }), { once: true });
}, true);
