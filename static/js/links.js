// ─────────────────────────────────────────────────────────────────
//  LINKS: names that lead to their page. A name with a page is a real link (<a href="#...">: keyboard, middle click,
//  long press and Back are the browser's own); a name without one is plain text. At rest a link looks like the text
//  around it (.wx-link in styles.css).
// ─────────────────────────────────────────────────────────────────

let _artistPages = new Set();
let _artistPagesOf = null;  // the list of albums the set was made from (library.js puts a new one when it changes)

/** The artist page lists the albums under that name: a guest or the artist of one track on a compilation has none. */
function hasArtistPage(name) {
  if (_artistPagesOf !== albums) {
    _artistPagesOf = albums;
    _artistPages = new Set(albums.map(a => artistKey(a.artist)));
  }
  const key = artistKey(name);
  return !!key && _artistPages.has(key);
}

/** HTML of an artist's name: a link to the artist page, or the plain name. */
function artistLink(name) {
  if (!hasArtistPage(name)) return esc(name);
  return `<a class="wx-link" href="${esc(artistHash(name))}" title="All albums by ${esc(name)}">${esc(name)}</a>`;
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
  if (!AppModal.top()) return;
  e.preventDefault();  // a dialog holds the page's scroll until it is gone: then the page moves on
  let last;
  while (AppModal.top()) {
    last = document.getElementById(AppModal.top());
    AppModal.hide(last.id);
  }
  last.addEventListener('modal:hidden', () => { location.hash = link.hash; }, { once: true });
}, true);
