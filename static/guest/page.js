// ─────────────────────────────────────────────────────────────────
//  A GUEST OF A JAM (server/guests.py): a name, a search, and what plays and waits. Names and titles come from other people: they are written
//  as text only, never as HTML. The code is taken out of the address at once and kept nowhere but here; the pass is a cookie no script can read.
// ─────────────────────────────────────────────────────────────────
(() => {
  const $ = id => document.getElementById(id);
  const LOOK = 3000;      // ms between two looks at what plays, while the page is seen
  const PATIENCE = 12000; // ms for an answer
  const OUT = ['out', 'away'];  // why a pass is worth nothing any more
  const TYPED = 350;      // ms after the last letter
  const code = location.hash.slice(1);
  const once = Array.from(crypto.getRandomValues(new Uint8Array(16)), b => b.toString(16).padStart(2, '0')).join('');  // asked twice, one guest
  let seen = null;   // the last answer of /jam/now
  let timer = null, searching = null, saying = null;
  let looks = 0, searches = 0;  // an answer that is late is not for what was asked since
  let found = [];
  let some = null;   // songs by chance, shown until something is typed; null: not asked yet
  const added = new Map();  // song -> its line in the queue, for the tick
  const adding = new Map(); // song -> the look after which its plus can be pressed again: no song goes in twice

  if (location.hash) history.replaceState(null, '', '/jam');
  window.addEventListener('hashchange', () => { if (location.hash) location.reload(); });  // another code, opened where this page is already

  // ── asking ───────────────────────────────────────────────

  class No extends Error {
    constructor(words, why) { super(words); this.why = why; }
  }

  async function ask(path, body) {
    let r;
    const how = body ? { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) } : {};
    const stop = new AbortController(), late = setTimeout(() => stop.abort(), PATIENCE);
    try {
      r = await fetch(`/jam/${path}`, { ...how, cache: 'no-store', signal: stop.signal });
      const said = await r.json();
      if (r.ok) return said;
      throw new No(said.error || 'That did not work.', said.why || (r.status === 503 ? 'later' : 'trouble'));
    } catch (e) {
      throw e instanceof No ? e : new No('No connection. Trying again.', 'line');
    } finally {
      clearTimeout(late);
    }
  }

  // ── what is shown ────────────────────────────────────────

  function show(id) {
    for (const m of document.querySelectorAll('main')) m.hidden = m.id !== id;
  }

  function closed(title, words, again = false) {
    clearTimeout(timer);
    seen = null;
    say('');
    $('closed').querySelector('h1').textContent = title;
    $('closed').querySelector('p').textContent = words;
    $('again').hidden = !again;
    show('closed');
    $('closed').querySelector('h1').focus({ preventScroll: true });
  }

  function say(words) {
    clearTimeout(saying);
    $('says').textContent = words;
    if (words) saying = setTimeout(() => { $('says').textContent = ''; }, 5000);
  }

  function el(tag, cls, text) {
    const e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.textContent = text;
    return e;
  }

  function button(cls, sign, name, press) {
    const b = el('button', `round ${cls}`);
    b.type = 'button';
    b.setAttribute('aria-label', name);
    b.append($(sign).content.cloneNode(true));
    b.addEventListener('click', press);
    return b;
  }

  function letter(p) {
    const e = el('span', 'letter', p.letter);
    e.dataset.color = p.color;
    e.setAttribute('aria-hidden', 'true');
    return e;
  }

  function song(row, s, artist, status = '') {
    const picture = s.cover ? el('img', 'cover') : el('span', 'cover');
    if (s.cover) {
      picture.alt = '';
      picture.loading = 'lazy';
      picture.src = `/jam/cover/${s.cover}`;
    }
    const what = el('span', 'what');
    const line = el('span', 'line');
    line.append(el('bdi', 'artist', artist));
    if (status) line.append(el('span', 'status', `${artist ? '\u00a0· ' : ''}${status}`));
    what.append(el('bdi', 'title', s.title), line);
    row.append(picture, what);
    return row;
  }

  /** Draws only what changed; the focus stays on the button of the same song, or goes to the head of the list. */
  function draw(box, key, rows) {
    if (box.dataset.key === key) return;
    box.dataset.key = key;
    const at = box.contains(document.activeElement) ? document.activeElement.dataset.of : '';
    box.replaceChildren(...rows());
    if (at) ([...box.querySelectorAll('button')].find(b => b.dataset.of === at) || box.closest('section').querySelector('h2'))?.focus({ preventScroll: true });
  }

  const off = b => b.getAttribute('aria-disabled') === 'true';  // not `disabled`: that would lose the focus
  const turnOff = (b, is) => (is ? b.setAttribute('aria-disabled', 'true') : b.removeAttribute('aria-disabled'));

  const title = host => `${host}'s jam`;

  function drawJam() {
    const s = seen, me = s.people.find(p => p.number === s.you);
    if (!me) return;
    const h1 = $('jam').querySelector('h1');
    if (h1.textContent !== title(s.host)) h1.textContent = document.title = title(s.host);
    const b = $('me');
    b.textContent = me.letter;
    b.dataset.color = me.color;
    b.setAttribute('aria-label', `${me.name}: leave the jam`);
    b.title = 'Leave the jam';
    const quiet = !s.playing;
    draw($('now'), JSON.stringify([s.now, s.playing, s.may_skip, s.host]), () => {
      if (!s.now) return [el('span', 'what', s.next.length ? `${s.host} has to start the music` : 'Nothing plays now')];
      const row = song(document.createDocumentFragment(), s.now, s.now.artist, quiet ? 'paused' : 'plays now');
      if (s.may_skip && s.playing && s.now.item) {
        const skip = button('', 'skip', `Skip ${s.now.title}`, () => press(skip, 'skip', { item: s.now.item }));
        skip.dataset.of = 'skip';
        row.append(skip);
      }
      return [row];
    });
    draw($('next').querySelector('ul'), JSON.stringify([s.next, s.people, s.you]), () => s.next.map(it => {
      const li = song(el('li', 'row'), it, it.artist);
      const who = s.people.find(p => p.number === it.by);
      if (who) {
        const said = el('span', 'unseen', 'Added by ');
        said.append(el('bdi', '', who.name));
        li.append(letter(who), said);
      }
      if (it.by === s.you) {
        const x = button('', 'cross', `Take ${it.title} out`, () => press(x, 'take', { item: it.item }));
        x.dataset.of = String(it.item);
        li.append(x);
      } else li.append(el('span', 'round no'));  // the letters stay in one column
      return li;
    }));
    $('next').querySelector('.none').textContent = s.next.length ? '' : 'Nothing waits. Add something.';
    const mine = s.next.filter(it => it.by === s.you).length;
    $('mine').replaceChildren(...(mine ? [el('bdi', '', me.name), `, ${mine === 1 ? 'one of your songs is' : `${mine} of your songs are`} waiting`] : []));
    drawFound();
  }

  /** Four songs by chance, once for each time the page is opened. */
  async function bring() {
    if (some) return;
    some = [];
    try {
      some = (await ask('some')).songs;
      if ($('search').value.trim().length < 2) { found = some; drawFound(); }
    } catch { some = null; }  // with the next look
  }

  function drawFound() {
    $('found').hidden = !found.length && !$('found').querySelector('.none').textContent;
    const waits = new Set([...(seen?.next || []), seen?.now].filter(Boolean).map(it => it.item));
    const list = $('found').querySelector('ul');
    draw(list, JSON.stringify(found.map(s => [s.song, waits.has(added.get(s.song)), adding.has(s.song)])), () => found.map(s => {
      const li = song(el('li', 'row'), s, s.artist), there = waits.has(added.get(s.song));
      const b = button('add', there ? 'check' : 'plus', there ? `${s.title} is added` : `Add ${s.title}`, () => add(b, s));
      turnOff(b, there || adding.has(s.song));
      b.dataset.of = s.song;
      li.append(b);
      return li;
    }));
  }

  // ── what is pressed ──────────────────────────────────────

  function failed(e) {
    if (OUT.includes(e.why)) return over(e.why);
    say(e.why === 'line' ? 'No answer. Look at the list, then try again.' : e.message);
  }

  async function press(b, what, body) {
    if (off(b)) return null;
    turnOff(b, true);
    try {
      const said = await ask(what, body);
      say('');
      return said;
    } catch (e) {
      failed(e);
      return null;
    } finally {
      turnOff(b, false);
      if (body.song) adding.set(body.song, looks);
      if (seen) look();
    }
  }

  async function add(b, s) {
    if (off(b)) return;
    adding.set(s.song, Infinity);
    drawFound();
    const said = await press(b, 'add', { song: s.song });
    if (!said || !seen) return;
    added.set(s.song, said.item);
    $('heard').textContent = `${s.title} is added`;  // for a screen reader: whoever sees the page sees the tick
  }

  async function search(again = true) {
    const mine = ++searches, text = $('search').value.trim();
    const none = $('found').querySelector('.none');
    if (text.length < 2) {
      none.textContent = '';
      found = some || [];
      drawFound();
      return;
    }
    try {
      const said = await ask(`search?q=${encodeURIComponent(text)}`);
      if (mine !== searches) return;
      found = said.songs;
      none.textContent = found.length ? '' : 'Nothing found';
      drawFound();
    } catch (e) {
      if (mine !== searches) return;
      if (e.why === 'later' && again) searching = setTimeout(() => search(false), 1000);
      else failed(e);
    }
  }

  async function look() {
    clearTimeout(timer);
    const mine = ++looks;
    try {
      const said = await ask('now');
      if (mine !== looks) return;
      if (!seen) begin();
      if ($('says').dataset.line) { say(''); delete $('says').dataset.line; }
      seen = said;
      for (const [s, after] of adding) if (mine > after) adding.delete(s);
      drawJam();
      bring();
    } catch (e) {
      if (mine !== looks) return;
      if (e.why === 'away' && !code) return over(e.why);
      if (OUT.includes(e.why)) return seen ? over(e.why) : come();
      if (!seen) return closed('No answer', 'Look at your connection, then try again.', true);
      if (e.why === 'line') { say(e.message); $('says').dataset.line = '1'; }
    }
    if (!document.hidden) timer = setTimeout(look, LOOK);
  }

  function begin() {
    show('jam');
    $('jam').querySelector('h1').focus({ preventScroll: true });
  }

  /** `why`: 'left', 'away' (sent away), or the jam is over. */
  function over(why) {
    looks++;
    searches++;
    clearTimeout(searching);
    if (why === 'left') closed('You left the jam', 'To add songs again, scan its code.');
    else if (why === 'away') closed('You are no longer in this jam', 'To add songs again, ask your host for a new code.');
    else closed('This jam is over', 'To add songs again, scan the code of a jam.');
  }

  /** Not in yet: whose jam is it that this code is for? */
  async function come() {
    if (!code) return closed('Scan the code', 'Your host has a code. Scan it to join.');
    try {
      const said = await ask('look', { code });
      $('join').querySelector('h1').textContent = document.title = title(said.host);
      show('join');
      $('name').focus();
    } catch (e) {
      if (e.why === 'code') closed('This code is over', 'Ask for a new one, and scan it.');
      else closed('That did not work', e.message, true);
    }
  }

  $('join').querySelector('form').addEventListener('submit', async ev => {
    ev.preventDefault();
    const b = ev.target.querySelector('button');
    if (b.disabled) return;
    b.disabled = true;
    $('join-says').textContent = '';
    try {
      await ask('join', { code, name: $('name').value, once });
      $('name').blur();
      await look();
    } catch (e) {
      if (e.why === 'code') closed('This code is over', 'Ask for a new one, and scan it.');
      else $('join-says').textContent = e.why === 'line' ? 'No connection. Try again.' : e.message;
    } finally {
      b.disabled = false;
    }
  });

  async function leave() {
    if (!seen || !confirm(`Leave ${title(seen.host)}? Your songs that wait go too.`)) return;
    try {
      await ask('leave', {});
      over('left');
    } catch (e) { failed(e); }
  }
  $('me').addEventListener('click', leave);
  $('leave').addEventListener('click', leave);
  $('search').addEventListener('input', () => {
    clearTimeout(searching);
    searches++;
    searching = setTimeout(search, TYPED);
  });
  $('search').addEventListener('keydown', e => { if (e.key === 'Enter') e.target.blur(); });
  $('again').addEventListener('click', () => { show('wait'); look(); });
  document.addEventListener('visibilitychange', () => { if (!document.hidden && (seen || !$('wait').hidden)) look(); });

  look();
})();
