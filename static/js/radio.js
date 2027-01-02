// ─────────────────────────────────────────────────────────────────
//  RADIO (server-kotlin/shared/radio.md): the Library's Radio tab, an experiment that is off until an admin turns it on, and "Add a station" from the
//  address of its stream. A tile plays its station live, and stops it. Only where the server can: /api/status says `radio`.
//  Names and songs are a stranger's words: always through esc(). An address is told to an admin at home only, and stands in the form alone. Nothing here
//  asks a station: the server does.
// ─────────────────────────────────────────────────────────────────
const Radio = (() => {
  const $ = id => document.getElementById(id);
  const AGAIN_AFTER = 2000;  // ms: the tab drawn again sooner does not ask the server
  const PATIENCE = 30000;    // ms: a station may be slow
  const PAUSE = 700;         // ms without a key: the address is finished
  const COLORS = 4;          // styles.css .rad-1 to .rad-4

  let on = false;       // whether there is radio here
  let changes = 0;      // how often it was changed in this page: a status asked before that is out of date
  let list = null;      // GET /api/radio; null: not asked yet, false: it could not be had
  let askedAt = 0, seq = 0;
  let editing = null;   // the station in the form; null: a new one
  let finding = null;   // what the form knows of its address: { link, busy?, why?, found? }
  let looks = 0, typing = null;
  let image = null;     // the form's picture: a File that was chosen, 'none', or null: as it was
  let preview = '';     // its address while it is shown

  /** One of a few colors, by the name, so always the same. */
  const color = name => [...name].reduce((n, c) => (n * 31 + c.codePointAt(0)) % 9973, 7) % COLORS + 1;
  const _letter = name => ([...name.trim()][0] || '?').toLocaleUpperCase();
  const quality = s => [s.codec.toUpperCase(), s.kbps && say('radio.kbps', { n: String(s.kbps) })].filter(Boolean).join(' ');

  /** Its image, or its letter on a color with rings around it. */
  const pictureHtml = (s, src = s.art_hash && `/art/${s.art_hash}-800.jpg`) => `<span class="rad-letter rad-${color(s.name)}" aria-hidden="true"><b class="font-headline">${esc(_letter(s.name))}</b></span>${src ? `<img src="${esc(src)}" alt="" loading="lazy" data-broken="hide">` : ''}`;

  const plays = id => playerState?.station?.id === id && !!playerState.playing;

  // ── the tab ──────────────────────────────────────────────

  function _tileHtml(s) {
    return `<div class="rad-card" data-station="${s.id}" data-on-click="Radio.press(${s.id})">
      <div class="rad-tile">${pictureHtml(s)}</div>
      <div class="flex items-start gap-1 mt-3">
        <div class="min-w-0 flex-1"><h3 ${rowKey(s.name)} class="rad-name font-headline font-bold text-sm leading-tight text-on-surface truncate">${esc(s.name)}</h3>
          <p class="rad-says text-xs text-on-surface-v mt-1"></p></div>
        ${Admins.ok() && !OUTSIDE ? `<button type="button" class="rad-more" aria-haspopup="menu" aria-expanded="false" aria-label="${esc(say('radio.more', { name: s.name }))}" title="${esc(say('common.more'))}" data-on-click="event.stopPropagation(); Radio.menu(this)"><i class="bi bi-three-dots" aria-hidden="true"></i></button>` : ''}
      </div></div>`;
  }

  function draw() {
    const box = $('browse-body');
    if (Date.now() - askedAt > AGAIN_AFTER) load();
    const many = !!list && list.length > 0;
    $('radio-add-wide').classList.toggle('md:inline-flex', many && Admins.ok());
    if (!list) {
      box.innerHTML = list === null ? '<div class="text-center py-8"><div class="inline-block w-6 h-6 border-2 border-primary/30 border-t-primary rounded-full animate-spin"></div></div>'
        : `<p class="text-sm text-danger">${esc(say('radio.not_loaded'))}</p>`;
      return;
    }
    const q = foldText(_filterText()), some = list.filter(s => !q || foldText(s.name).includes(q));
    const add = cls => (Admins.ok() && !OUTSIDE ? `<button class="btn-primary-new ${cls}" data-on-click="Radio.add()"><i class="bi bi-plus-lg"></i> ${esc(say('radio.add'))}</button>` : '');
    Keys.keep(box, () => {
      box.innerHTML = !many ? `<div class="text-center py-16"><i class="bi bi-broadcast text-5xl text-outline block mb-5"></i>
          <h4 class="text-on-surface font-medium text-lg">${esc(say('radio.none'))}</h4>
          <p class="text-sm text-on-surface-v mt-2 mb-6">${esc(say('radio.none_about'))}</p>${add('')}</div>`
        : some.length ? `${add('md:hidden mb-6')}<div class="${_CARD_GRID}" data-rows="grid">${some.map(_tileHtml).join('')}</div>` : `<p class="text-sm text-outline">${esc(say('common.nothing_matches'))}</p>`;
    });
    mark();
  }

  /** The one that plays says "Live"; the others what they send. */
  function mark() {
    document.querySelectorAll('.rad-card').forEach(card => {
      const s = (list || []).find(x => x.id === Number(card.dataset.station)), name = card.querySelector('.rad-name'), line = card.querySelector('.rad-says');
      if (!s) return;
      const live = plays(s.id), says = live ? say('radio.live') : s.away ? quality(s) : say('radio.home_only');
      const html = `${live ? '<span class="rad-dot" aria-hidden="true"></span>' : ''}${esc(says)}`, label = `${s.name}, ${says}`;
      card.classList.toggle('current', live);
      if (line.innerHTML !== html) line.innerHTML = html;
      if (name.getAttribute('aria-label') !== label) name.setAttribute('aria-label', label);
      name.title = say(live ? 'radio.stop' : 'radio.play');
      if (live) name.setAttribute('aria-current', 'true');
      else name.removeAttribute('aria-current');
    });
  }

  const _onTab = () => browseMode === 'radio' && currentView === 'library';

  async function load() {
    askedAt = Date.now();
    const mine = ++seq;
    const got = await apiGet('/api/radio').catch(() => null);
    if (mine !== seq) return;
    _took(got ? got.stations : list || false);
  }

  function _took(stations) {
    const same = JSON.stringify(stations) === JSON.stringify(list);
    list = stations;
    if (!same && _onTab()) draw();
  }

  /** A tile: plays it, or stops it. */
  function press(id) {
    if (plays(id)) playerCommand('stop');
    else playerCommand('play', { station: id });
  }

  // ── whether there is radio ───────────────────────────────

  function here(now, asked = changes) {
    if (asked !== changes || !!now === on) return;
    on = !!now;
    document.querySelector('.browse-tab[data-mode="radio"]').classList.toggle('hidden', !on);
    if (on) return;
    list = null;
    askedAt = 0;
    AppModal.hide('radio-form');
    if (browseMode === 'radio') {
      setBrowse('albums');
      if (currentView === 'library') location.replace('#library');
    }
  }

  /** Turned on or off in Settings, here. */
  function chosen(now) {
    changes++;
    here(now);
  }

  // ── a station added or edited ────────────────────────────

  function menu(el) {
    const id = Number(el.closest('.rad-card').dataset.station);
    PopMenu.toggle(el, `station:${id}`, () => [
      { name: say('radio.edit'), icon: 'bi-pencil', run: () => edit(id) },
      { name: say('common.remove'), icon: 'bi-trash3', run: () => remove(id) },
    ]);
  }

  const add = () => _open(null);
  const edit = id => _open((list || []).find(s => s.id === id) || null);

  function _open(s) {
    editing = s;
    finding = s ? { link: s.address || '', found: { codec: s.codec, kbps: s.kbps, away: s.away } } : null;
    looks++;
    clearTimeout(typing);
    _picture(null);
    $('radio-title').textContent = say(s ? 'radio.edit_title' : 'radio.add');
    $('radio-address').value = s?.address || '';
    $('radio-name').value = s?.name || '';
    $('radio-file').value = '';
    _form();
    AppModal.show('radio-form');
    setTimeout(() => $(s ? 'radio-name' : 'radio-address').focus(), 50);
  }

  /** The form by what is known of the address. */
  function _form() {
    const f = finding || {}, name = $('radio-name').value.trim();
    $('radio-found').innerHTML = f.busy ? `<span class="text-on-surface-v">${esc(say('radio.looking'))}</span>`
      : f.why ? `<span class="text-danger">${esc(f.why)}</span>`
      : f.found?.known ? `<span class="text-danger">${esc(say('radio.known'))}</span>`
      : f.found ? `<span class="text-green"><i class="bi bi-check-lg" aria-hidden="true"></i> ${esc(say('radio.it_plays', { quality: quality(f.found) }))}</span>` : '';
    $('radio-more').classList.toggle('hidden', !f.found || !!f.found.known);
    const image_ = { name: name || '?', art_hash: image === 'none' ? '' : editing?.art_hash || '' };
    $('radio-picture').innerHTML = preview ? pictureHtml(image_, preview) : pictureHtml(image_);
    $('radio-no-image').classList.toggle('hidden', !preview && !image_.art_hash);
    $('radio-letter').classList.toggle('hidden', !!preview || !!image_.art_hash);
    const yes = $('radio-yes');
    yes.textContent = say(f.why ? 'common.try_again' : editing ? 'common.save' : 'common.add');
    yes.disabled = !!f.busy;
    Locked.set(yes, f.why || f.busy ? '' : !f.found ? say('radio.type_address') : f.found.known ? say('radio.known') : name ? '' : say('radio.type_name'));
  }

  function typed() {
    clearTimeout(typing);
    const link = $('radio-address').value.trim();
    if (finding?.link === link) return _form();
    looks++;  // what was asked for is not wanted any more
    finding = editing && link === editing.address ? { link, found: { codec: editing.codec, kbps: editing.kbps, away: editing.away } } : null;
    _form();
    if (!finding && /\S\.\S/.test(link)) typing = setTimeout(look, PAUSE);
  }

  /** The server's answer; `no` gets its words when it refuses, and nothing is given back. */
  async function _post(path, body, no) {
    try {
      const r = await fetch(`/api/radio/${path}`, { method: 'POST', signal: AbortSignal.timeout?.(PATIENCE), ...(body instanceof File
        ? { headers: waxHeaders({ 'Content-Type': body.type }), body } : { headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify(body) }) });
      const answer = await r.json().catch(() => ({}));
      if (r.ok) return answer;
      no(answer.error && r.status !== 404 ? answer.error[0].toUpperCase() + answer.error.slice(1) : failureText({ status: r.status }, say('radio.gone')));
    } catch (e) { no(failureText(e)); }
    return null;
  }

  async function look() {
    clearTimeout(typing);
    const link = $('radio-address').value.trim(), my = ++looks;
    if (!link) return;
    finding = { link, busy: true };
    _form();
    const found = await _post('look', { link }, why => { if (my === looks) { finding = { link, why }; _form(); } });
    if (my !== looks || !found) return;
    finding = { link, found };
    if (!$('radio-name').value.trim()) $('radio-name').value = found.name;
    _form();
  }

  /** The form's button, or Enter: nothing was found yet: it is looked for. */
  async function yes() {
    const f = finding?.found, name = $('radio-name').value.trim(), my = looks, was = editing;
    if (!f) return look();
    if (f.known || !name) return;
    $('radio-yes').disabled = true;
    const no = why => { if (my === looks) { _form(); toast(why, 'error'); } };
    const file = image instanceof File ? image : null;
    let answer = was ? await _post(`${was.id}/edit`, { name, ...(f.found ? { found: f.found } : {}), ...(image === 'none' ? { image: false } : {}) }, no) : await _post('add', { found: f.found, name }, no);
    if (!answer) return;
    const id = was ? was.id : answer.id;
    if (file) answer = await _post(`${id}/image`, file, why => toast(why, 'error')) || answer;  // the station is there without it
    if (my === looks) AppModal.hide('radio-form');
    seq++;
    _took(answer.stations);
    toast(say(was ? 'radio.saved' : 'radio.added', { name }), 'success');
  }

  function _picture(now) {
    if (preview) URL.revokeObjectURL(preview);
    image = now;
    preview = now instanceof File ? URL.createObjectURL(now) : '';
  }

  function chooseImage() {
    const file = $('radio-file').files?.[0];
    if (!file) return;
    if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) return toast(say('radio.image_kind'), 'error');
    if (file.size > 15 * 1024 * 1024) return toast(say('radio.image_big'), 'error');
    _picture(file);
    _form();
  }

  function noImage() {
    _picture('none');
    $('radio-file').value = '';
    _form();
    $('radio-choose').focus();
  }

  function remove(id) {
    const s = (list || []).find(x => x.id === id);
    if (!s) return;
    Playlists.ask(say('radio.ask_remove', { name: s.name }), say('radio.ask_remove_about'), say('common.remove'), async () => {
      const answer = await _post(`${id}/remove`, {}, why => toast(why, 'error'));
      if (!answer) return;
      seq++;
      _took(answer.stations);
    });
  }

  return { draw, mark, press, here, chosen, changes: () => changes, off: () => !on, menu, add, typed, yes, chooseImage, pick: () => $('radio-file').click(), noImage, color, quality, pictureHtml, plays,
    nameOf: id => (list || []).find(s => s.id === id)?.name || '' };
})();

Acts.of('Radio', Radio, 'add chooseImage menu noImage pick press typed yes');
