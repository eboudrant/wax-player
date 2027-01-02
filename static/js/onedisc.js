// ─────────────────────────────────────────────────────────────────
//  ONE DISC: the tracks of a set as one list with numbers of the owner's (server/albumsets.py), in the grouping step (albumsets.js).
//  Which orders there are, what "Order" does and what a typed number does are rules of every client: shared/cases/one-disc.json.
// ─────────────────────────────────────────────────────────────────
const OneDisc = (() => {
  const none = v => v === null || v === undefined;

  /** The orders these tracks can have, the best first. The numbers of the files' names and those of the tags only when every track has one,
   *  and none is there twice. `discs`: the refs of the albums as chosen. A track that is not in the library comes last. */
  function orders(tracks, discs) {
    const here = tracks.filter(t => !t.missing), away = tracks.filter(t => t.missing);
    const sorted = (list, ...by) => [...list].sort((a, b) => by.map(f => f(a) - f(b)).find(d => d) || 0);
    const fits = key => { const all = here.map(key); return !all.some(none) && new Set(all).size === all.length; };
    const out = {};
    if (fits(t => t.file_number)) out.files = sorted(here, t => t.file_number);
    const some = here.some(t => t.tag_disc);  // a disc number: for all of them, or for none
    if (fits(t => (t.tag_number && !!t.tag_disc === some ? `${t.tag_disc}/${t.tag_number}` : null))) out.tags = sorted(here, t => t.tag_disc, t => t.tag_number);
    const byName = [...here].sort((a, b) => (a.file < b.file ? -1 : a.file > b.file ? 1 : 0));
    out.albums = sorted(byName, t => discs.indexOf(t.disc), t => t.tag_disc, t => t.tag_number);
    for (const k of Object.keys(out)) out[k] = [...out[k], ...away];
    return out;
  }

  /** The tracks after a number was typed for one: it goes there and the others make room. More than there are: the last. Nothing, or 0: as before. */
  function numbered(tracks, ref, typed) {
    const n = /^\s*\d+\s*$/.test(String(typed)) ? Number(typed) : 0;
    const from = tracks.findIndex(t => t.ref === ref);
    if (!n || from < 0) return tracks;
    const out = [...tracks];
    out.splice(Math.min(n, tracks.length) - 1, 0, out.splice(from, 1)[0]);
    return out;
  }

  /** `album`: they are of one album, whose discs become one. */
  const orderName = (order, album) => say({ files: 'sets.order_files', tags: album ? 'sets.order_discs' : 'sets.order_tags', albums: album ? 'sets.order_discs' : 'sets.order_albums', hand: 'sets.order_hand' }[order]);

  function rowHtml(t, i, count, { album = false, dragging = false } = {}) {
    const from = t.missing ? say('album.not_here') : album ? say('sets.disc_track', { disc: String(t.tag_disc || 1), track: String(t.tag_number || '?') }) : t.file;
    return `
      <li class="set-disc set-track ${album ? 'of-one' : ''} ${t.missing ? 'missing' : ''} ${dragging ? 'dragging' : ''}" data-key="${esc(t.ref)}">
        <button class="set-grip" type="button" aria-haspopup="menu" aria-expanded="false" aria-label="${esc(say('sets.move', { title: t.title }))}" title="${esc(say('common.move_how'))}"><i class="bi bi-grip-vertical"></i></button>
        <input class="track-number" type="text" inputmode="numeric" autocomplete="off" maxlength="4" value="${i + 1}" aria-label="${esc(say('sets.number_of', { title: t.title, n: i + 1, total: count }))}">
        ${album ? '' : t.art_hash ? `<img src="/art/${esc(t.art_hash)}-300.jpg" alt="" loading="lazy" class="set-track-cover w-10 h-10 rounded object-cover">`
          : '<span class="set-track-cover w-10 h-10 rounded bg-surface-high flex items-center justify-center"><i class="bi bi-vinyl text-outline-v"></i></span>'}
        <span class="min-w-0"><span class="block text-sm text-on-surface truncate">${esc(t.title)}</span><span class="block text-xs text-outline truncate">${esc(from)}</span></span>
        <span class="set-track-length text-xs text-outline tabular-nums">${t.missing ? '' : fmtDuration(t.duration)}</span>
      </li>`;
  }

  return { orders, numbered, orderName, rowHtml };
})();
