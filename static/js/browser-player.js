// ─────────────────────────────────────────────────────────────────
//  PLAY IN THIS BROWSER (server/browser.py)
//  The browser is one more device for the server: it keeps the queue and sends commands as usual, and this page plays
//  them with two <audio> elements (the current track and the next one, preloaded for an almost gapless change).
//  About once a second the page tells the server what it plays and gets back what it should play.
//  Files are sent as they are, but for a switch (Settings > Wax Everywhere): from outside, lossless ones come compressed (server/streamed.py),
//  and as they are after all when that does not work. AIFF, which only Safari plays, goes through PcmPlayer (pcm-player.js)
//  in the other browsers. A track that still cannot be played is skipped, with a message; one whose connection was lost
//  is not: it goes on from the same place when the server answers again.
// ─────────────────────────────────────────────────────────────────

const BrowserPlayer = (() => {
  const ID_RE = /^[A-Za-z0-9_-]{8,64}$/;
  const randomId = () => Array.from(crypto.getRandomValues(new Uint8Array(12)), b => b.toString(16).padStart(2, '0')).join('');
  const stored = (store, key) => {
    let v = store.getItem(key);
    if (!v || !ID_RE.test(v)) { v = randomId(); store.setItem(key, v); }
    return v;
  };
  const client = WAX_CLIENT;  // one device per browser (api.js)
  const tab = stored(sessionStorage, 'wp.browserTab');  // kept across reloads of this tab
  const udn = `browser:${client}`;
  const TELL_MS = 8000;  // so long a Pause or Play waits for an answer before it is said again

  function guessName() {
    const ua = navigator.userAgent;
    const app = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser';
    const os = /iPhone/.test(ua) ? 'iPhone' : /iPad/.test(ua) || (/Mac OS X/.test(ua) && navigator.maxTouchPoints > 1) ? 'iPad'
      : /Android/.test(ua) ? 'Android' : /Mac OS X/.test(ua) ? 'Mac' : /Windows/.test(ua) ? 'Windows' : /Linux/.test(ua) ? 'Linux' : '';
    return os ? `${app} on ${os}` : app;
  }
  const name = guessName();

  const probe = new Audio();
  const nativeAiff = !!(probe.canPlayType('audio/aiff') || probe.canPlayType('audio/x-aiff'));
  const can = !!(probe.canPlayType('audio/mpeg') || probe.canPlayType('audio/flac'));
  const needsPcm = uri => !!uri && !nativeAiff && /\.aiff?\?/i.test(uri);
  let compressed = false;  // the server says so
  const asItIs = new Set();  // tracks that could not be had compressed
  const small = new WeakSet();  // elements that play a compressed one
  const lengths = new WeakMap();  // how long an element's track is, as its header said
  const smaller = uri => (compressed && !asItIs.has(uri) && uri.replace(/^\/media\/(\d+)\.(?:flac|wav|aiff?)\?.*$/i, '/api/files/$1.mp3?stream=1')) || uri;
  let volume = 1;

  function makeEl(pcm) {
    const el = pcm ? new PcmPlayer() : new Audio();
    el.preload = 'auto';
    el.volume = volume;
    el.addEventListener('ended', onEnded);
    el.addEventListener('error', onError);
    el.addEventListener('loadedmetadata', () => lengths.set(el, el.duration));
    return el;
  }
  let curUri = '';
  let nextUri = '';
  let nextLoaded = false;  // the next track is fetched only near the end of this one (see loadNextSoon)
  let cmd = 0;
  let load = -1;  // the server's count of tracks set: the same URL set again starts over
  let seekSeq = -1;
  let want = 'STOPPED';
  let active = false;
  let chosen = false;  // this page was, and has not heard yet what to play
  let blocked = false;  // the browser refused to start without a click
  let error = '';
  let goal = null;  // { el, t }: where that element starts once it knows its file: until then its own clock says 0
  let broken = null;  // the second where the current track broke off, until it is known why (onError)
  let lost = false;  // because the server is not there
  let waits = false;  // it broke off while nothing should be heard: tried again when Play is pressed
  let retried = '';  // the track and place already tried again: a second time there, it is the file
  let told = '';  // the place where the lost connection was said: once is enough, and it is no try of the file
  let held = '';  // "pause" or "resume": done here as it was pressed, and the server has not taken it yet (press)
  let refused = 0;  // how often it said no to it
  let telling = null;  // the promise of `tell`, while it is being told
  let presses = 0;  // changes with each press, and as the server takes one: a sync asked before that is answered with an older word
  let alone = false;  // the server does not answer, and that was said
  let unanswered = 0;  // syncs in a row
  let moves = 0;  // tracks that began by themselves
  let syncing = false;
  let lastSync = 0;
  let timer = null;

  // ── what the page reports ──

  function state() {
    if (!curUri) return 'STOPPED';
    if (broken !== null) return want === 'PLAYING' ? 'TRANSITIONING' : want;
    if (cur.ended) return 'ENDED';
    if (!cur.paused) return cur.readyState >= 3 ? 'PLAYING' : 'TRANSITIONING';
    if (want === 'PLAYING') return blocked || error ? 'PAUSED_PLAYBACK' : 'TRANSITIONING';
    return want;
  }

  function place() {
    return broken ?? (goal?.el === cur ? goal.t : cur.currentTime || 0);
  }

  function report() {
    return {
      cmd, uri: curUri, state: state(), error,
      load, seek: seekSeq,  // said back: a server that started again takes the music as it is (server/player.py goes_on)
      position: place(),
      duration: Number.isFinite(cur.duration) ? cur.duration : 0,
      volume: Math.round(cur.volume * 100),
    };
  }

  // ── applying what the server wants ──

  /** Loads `uri` in a slot; returns the element, a new one when the track needs the other kind of player. */
  function setSrc(el, uri) {
    if (goal?.el === el) goal = null;
    const src = smaller(uri), pcm = needsPcm(src);
    if (el instanceof PcmPlayer !== pcm) {
      el.pause();
      if (el instanceof PcmPlayer) el.src = '';
      else { el.removeAttribute('src'); el.load(); }
      el = makeEl(pcm);
    }
    if (src !== uri) small.add(el);
    else small.delete(el);
    if (pcm) el.src = src;  // loads the header
    else {
      if (src) el.src = src;
      else el.removeAttribute('src');
      el.load();
    }
    return el;
  }

  function startAt(el, t) {
    if (goal?.el === el) goal = null;
    if (el.readyState >= 1) { el.currentTime = t; return; }
    if (!t) return;
    const mine = goal = { el, t };
    el.addEventListener('loadedmetadata', () => {
      if (goal !== mine) return;  // another track or another place since
      goal = null;
      el.currentTime = t;
    }, { once: true });
  }

  function play() {
    if (waits) {
      retried = '';
      goOn();  // which comes here again
      return;
    }
    if (!curUri || error || broken !== null) return;
    cur.play().then(() => { blocked = false; }).catch(e => {
      if (e.name === 'NotAllowedError') {
        if (!blocked) toast('Click anywhere on the page to play in this browser');
        blocked = true;
      }
    });
  }

  function apply(d) {
    if (!d.active) {
      if (active) silence();
      return;
    }
    const first = !active;
    active = true;
    compressed = !!d.compressed;
    if (d.uri !== curUri || d.load !== load) {
      if (d.uri && d.uri === nextUri && d.uri !== curUri) swap();
      else {
        cur = setSrc(cur, d.uri);
        curUri = d.uri;
        if (first) startAt(cur, d.position);  // this page was reloaded during the track: go on from there
      }
      error = '';
      broken = null;
      lost = waits = false;
    } else if (lost) goOn();  // the server answers again
    load = d.load;
    if (d.next_uri !== nextUri) {
      nextUri = d.next_uri;
      if (nextLoaded) nxt = setSrc(nxt, '');
      nextLoaded = false;
      loadNextSoon();
    }
    if (d.seek.seq !== seekSeq) {
      if (broken !== null) broken = d.seek.to;
      else if (!first) startAt(cur, d.seek.to);
      seekSeq = d.seek.seq;
    }
    if (d.volume !== null && d.volume !== undefined) volume = cur.volume = nxt.volume = Math.max(0, Math.min(1, d.volume / 100));
    want = d.want;
    if (want === 'PLAYING') {
      if (cur.paused) play();
    } else cur.pause();  // also when it says it is paused: an AIFF says so while its header is on the way
    cmd = d.cmd;
  }

  /** Pause or Play pressed for the music of this page: it stops or goes on at once, also while the server cannot be reached; then the server is told
   *  (tell). false: another command, or nothing here to pause or play: that is for the server alone. */
  function press(what) {
    if (!active || !curUri || cur.ended || !(what === 'pause' ? want === 'PLAYING' : what === 'resume' && want === 'PAUSED_PLAYBACK')) return false;
    held = what;
    refused = 0;
    presses += 1;
    want = what === 'pause' ? 'PAUSED_PLAYBACK' : 'PLAYING';
    if (what === 'pause') cur.pause();
    else play();
    return true;
  }

  /** Tells the server what was pressed: one after the other, the last one counts. Its answer, or null when it did not take it: told again after the next
   *  sync that is answered. */
  function tell() {
    telling ||= _tell().finally(() => { telling = null; });
    return telling;
  }

  async function _tell() {
    while (held) {
      const what = held;
      const abort = new AbortController();
      const limit = setTimeout(() => abort.abort(), TELL_MS);
      let r = null, s = null;
      try {
        r = await fetch(`/api/player/${what}`, {
          method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json', 'X-Wax-Zone': udn }), body: '{}', signal: abort.signal,
        });
        s = await r.json();
      } catch (e) { /* no answer, or a proxy's for a server that is away */ }
      clearTimeout(limit);
      if (held !== what) continue;  // pressed again meanwhile
      if (r?.ok && s) {
        held = '';
        presses += 1;
        return s;
      }
      // a no of the server itself: once, it may only not have heard of this page for long, and the next sync puts that right
      if (r && s && r.status < 500 && ++refused > 1) {
        held = '';
        toast(s.error || 'The player did not take it', 'error');
      }
      return null;
    }
    return null;
  }

  /** What the server wants, but for what was pressed here and it has not taken yet, or had not as this was asked. A Stop or another track from
   *  elsewhere is newer than that, when it was asked after the press; and so is a server that started again. */
  function _heldOver(d, asked) {
    const since = asked === presses;
    if (!d.active || !d.uri || (since && (d.uri !== curUri || d.load !== load || d.want === 'STOPPED'))) {
      held = '';
      return d;
    }
    if (held) tell().then(s => { if (s) syncSoon(); });
    return held || !since ? { ...d, want } : d;
  }

  /** The music waits and the server does not answer: said once, until it does. */
  function sayLost() {
    if (!alone) toast('The connection to Wax Player was lost: the music goes on when it is back', 'error');
    alone = true;
  }

  // The next track is fetched in the last 30 s of this one, not at once: a preloading media element can keep its
  // connection open for the whole track, and Chrome allows 6 connections to a server for all its tabs together. When
  // they are all taken, the page's syncs wait, and the server takes the browser for gone.
  function loadNextSoon() {
    if (!nextUri || nextLoaded) return;
    const left = Number.isFinite(cur.duration) ? cur.duration - (cur.currentTime || 0) : Infinity;  // not known yet: it only starts, on a slow line
    if (!curUri || left < 30 || cur.ended) {
      nxt = setSrc(nxt, nextUri);
      nextLoaded = true;
    }
  }

  function swap() {
    if (!nextLoaded || nxt.error) nxt = setSrc(nxt, nextUri);  // not fetched yet (a short track, a seek to the end), or it failed: now as the current one, which is heard of
    [cur, nxt] = [nxt, cur];
    curUri = nextUri;
    nextUri = '';
    nextLoaded = false;
    nxt = setSrc(nxt, '');
    error = '';
    broken = null;
    lost = waits = false;
  }

  function silence() {
    active = false;
    want = 'STOPPED';
    cur.pause();
    nxt.pause();
    cur = setSrc(cur, '');
    nxt = setSrc(nxt, '');
    curUri = nextUri = '';
    nextLoaded = false;
    broken = null;
    lost = waits = false;
    metaKey = '';  // the same track can come back here
    if ('mediaSession' in navigator) navigator.mediaSession.metadata = null;
  }

  // ── events of the audio elements (only the current one counts) ──

  /** A proxy answers for a server that is away. */
  const isProxys = status => (status >= 502 && status <= 504) || status >= 520;

  function onEnded(e) {
    if (e.target !== cur) return;
    if (small.has(cur) && cur.currentTime < lengths.get(cur) - 2) {  // Safari takes a line that is cut for the end: the rest as it is
      broken = cur.currentTime;
      asItIs.add(curUri);
      goOn();
      return;
    }
    if (nextUri) {
      swap();
      moves += 1;
      if (want === 'PLAYING') play();
    } else if (held === 'resume') held = '';  // it went on, to its end: told now, it would play again
    syncSoon(0);
  }

  /** An episode's number is above every track's (server/podcasts.py NUMBERS). */
  const _isEpisodes = uri => Number((uri.match(/\/(\d+)\./) || [])[1] || 0) >= 1e11;

  async function _serverIsThere() {
    try {
      const r = await fetch('/api/hello', { signal: AbortSignal.timeout?.(TELL_MS) });
      return r.ok && (await r.json()).app === 'wax-player';  // a proxy has pages of its own
    } catch (err) { return false; }
  }

  /** The track broke off or did not start: is it the connection, or the file? A browser reports a server that is not there as a format
   *  it does not know when it happens at the start, so the server is asked. */
  async function onError(e) {
    if (e.target === nxt && nextLoaded && nxt.error && small.has(nxt)) {
      asItIs.add(nextUri);
      nxt = setSrc(nxt, nextUri);
      return;
    }
    if (e.target !== cur || !curUri || !cur.error || broken !== null) return;
    const [uri, count, code, at] = [curUri, load, cur.error.code, place()];
    broken = at;
    let status = 0;  // no answer is one too
    try {
      const r = await fetch(uri, { headers: { Range: 'bytes=0-1' }, signal: AbortSignal.timeout?.(TELL_MS) });
      r.body?.cancel();
      status = r.status;
    } catch (err) { /* asked below */ }
    // an episode comes from its publisher: the server is there and says 502, or waits for them itself
    const fails = status === 404 || status === 410 || ((status === 502 || (!status && _isEpisodes(uri))) && await _serverIsThere());
    const there = fails || (status && !isProxys(status));
    if (curUri !== uri || load !== count || broken === null) return;  // another track meanwhile
    const here = `${uri} ${Math.floor(at)}`;
    if (!there) {
      lost = true;
      if (told !== here) sayLost();
      told = here;
    } else if (small.has(cur)) {
      asItIs.add(uri);
      goOn();
    } else if (want !== 'PLAYING') waits = true;
    else if ((code === MediaError.MEDIA_ERR_NETWORK || fails) && retried !== here) {
      retried = here;
      goOn();
    } else {
      broken = null;
      skip(fails);
    }
  }

  /** The same track again, from where it broke off. */
  function goOn() {
    const at = broken;
    broken = null;
    lost = waits = false;
    cur = setSrc(cur, curUri);
    startAt(cur, at);
    if (want === 'PLAYING') play();
  }

  /** `fails`: the server has no file to send, and what the browser says of its format means nothing. */
  function skip(fails = false) {
    const ext = (curUri.match(/\.(\w+)\?/) || [])[1] || '';
    const unsupported = !fails && cur.error.code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED;
    error = unsupported ? `${ext.toUpperCase()} does not play in this browser` : 'This track could not be played';
    toast(unsupported && /^aiff?$/i.test(ext) ? `${error} (Safari plays it): skipped` : `${error}: skipped`, 'error');
    syncSoon(0);
    if (WaxZone.get() !== udn || playerState?.has_next) ownCommand('next', { skipped: true });  // nobody pressed it
    else ownCommand('stop');
  }

  let cur = makeEl(false);
  let nxt = makeEl(false);

  // a click lets the page start playing (browsers refuse audio a page starts on its own before any click)
  function unlock() {
    PcmPlayer.unlock();
    if (blocked && want === 'PLAYING') play();
  }
  document.addEventListener('pointerdown', unlock, true);
  document.addEventListener('keydown', unlock, true);

  // ── sync loop ──

  // this page plays on this browser, or the music here goes on while the page looks at another device (it was already
  // playing when this one was chosen). Also right after a server restart: the device comes back with this sync.
  function wanted() {
    return WaxZone.get() === udn || (active && (want === 'PLAYING' || !!held));  // held: a pause that the server has not taken yet
  }

  async function sync() {
    clearTimeout(timer);
    let late = false;
    if (wanted() && !syncing) {
      syncing = true;
      lastSync = Date.now();
      // never more than 5 s: a sync that hangs (a server too busy, no connection free) must not stop the next ones
      const abort = new AbortController();
      const limit = setTimeout(() => abort.abort(), 5000);
      const [before, asked, pressed] = [moves, cmd, presses];
      let answered = false;
      try {
        const r = await fetch('/api/browser/sync', {
          method: 'POST', headers: { 'Content-Type': 'application/json' }, signal: abort.signal,
          body: JSON.stringify({ client, tab, name, report: report() }),
        });
        const d = r.ok ? await r.json() : null;
        answered = !!d || !isProxys(r.status) || r.status === 503;  // 503: also the server's own, when too many browsers play
        late = !!d && moves !== before && d.cmd === asked;  // the next track began meanwhile: this answer is about the last one
        if (d && !late) apply(_heldOver(d, pressed));
      } catch (e) { /* offline or too slow: the next sync tries again */ }
      clearTimeout(limit);
      unanswered = answered ? 0 : unanswered + 1;  // one alone can be a busy line
      if (answered) alone = false;
      else if (unanswered > 1 && active && want === 'PLAYING' && !cur.ended && cur.readyState < 3) sayLost();
      syncing = chosen = false;
      loadNextSoon();
    } else if (!wanted() && active) {
      silence();
    }
    if (active && want === 'PLAYING') Rooms.playedHere();
    timer = setTimeout(sync, late ? 0 : active && want === 'PLAYING' ? 1000 : 2000);
  }

  function syncSoon(ms = 50) {
    clearTimeout(timer);
    timer = setTimeout(sync, ms);
  }

  // ── lock screen and media keys ──

  const _onKey = (action, fn) => { try { navigator.mediaSession.setActionHandler(action, fn); } catch (e) { /* not supported */ } };
  let metaKey = '';
  function onState(s) {
    if (s.zone !== udn) return;  // the state of another device: the lock screen keeps showing what plays here
    if (Date.now() - lastSync > 300) syncSoon();
    if (!active || !('mediaSession' in navigator)) return;
    const t = s.track;
    const key = t ? `${t.id}:${t.art_hash}` : '';
    if (key !== metaKey) {
      metaKey = key;
      navigator.mediaSession.metadata = t ? new MediaMetadata({
        title: shownTitle(t), artist: t.artist, album: t.album,
        artwork: t.art_hash ? [{ src: `/art/${t.art_hash}-300.jpg`, sizes: '300x300', type: 'image/jpeg' }] : [],
      }) : null;
    }
    navigator.mediaSession.playbackState = s.playing ? 'playing' : t ? 'paused' : 'none';
    _keysFor(isEpisode(t));
  }

  /** The lock screen of an episode has 10 seconds back and forward where a track has previous and next. */
  let keysOfEpisode = false;
  function _keysFor(episode) {
    if (keysOfEpisode === episode) return;
    keysOfEpisode = episode;
    const jump = way => () => (WaxZone.get() === udn ? Jumps.press(way) : ownCommand('jump', { seconds: way * Jumps.STEP }));  // the page shows another device: nothing here to count in
    _onKey('previoustrack', episode ? null : () => ownCommand('previous'));
    _onKey('nexttrack', episode ? null : () => ownCommand('next'));
    _onKey('seekbackward', episode ? jump(-1) : null);
    _onKey('seekforward', episode ? jump(1) : null);
  }

  if ('mediaSession' in navigator) {
    const on = _onKey;
    on('play', () => ownCommand('resume'));
    on('pause', () => ownCommand('pause'));
    on('previoustrack', () => ownCommand('previous'));
    on('nexttrack', () => ownCommand('next'));
    on('seekto', d => (WaxZone.get() === udn ? _seekCommand(d.seekTime) : ownCommand('seek', { position: d.seekTime })));
  }

  /** A command for this browser's own device, also while the page shows another one (lock screen, media keys). */
  function ownCommand(cmd, body = {}) {
    if (WaxZone.get() === udn) return playerCommand(cmd, body);
    if (press(cmd)) return tell().then(() => syncSoon(100));
    return fetch(`/api/player/${cmd}`, {
      method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json', 'X-Wax-Zone': udn }), body: JSON.stringify(body),
    }).then(() => syncSoon(100)).catch(() => {});
  }

  async function select() {
    unlockElements();
    if (!nativeAiff) PcmPlayer.context().resume().catch(() => {});  // created in this click, so it may start later
    const from = WaxZone.get();
    try {
      const r = await fetch('/api/browser/select', {
        method: 'POST', headers: waxHeaders({ 'Content-Type': 'application/json' }), body: JSON.stringify({ client, tab, name }),
      });
      const s = await r.json();
      if (!r.ok) throw new Error(s.error || 'Could not play in this browser');
      if (WaxZone.get() !== from) return false;  // another device was chosen meanwhile: that is what counts
      _applyState(s);
      chosen = true;
      syncSoon(0);
      return true;
    } catch (e) {
      toast(ownWords(e) || 'Could not play in this browser', 'error');
      return false;
    }
  }

  /** Before a command that starts music in this browser, inside its click: the page one looks at plays it. Another tab may have become the player
   *  meanwhile (this page was left for a moment), and a phone lets no hidden tab sound. One that plays goes on, and is told from here. false: it could not, and that was said, or another device was chosen
   *  meanwhile. */
  async function comeHere() {
    if (WaxZone.get() !== udn || playerState?.renderer?.udn !== udn || active || chosen || playerState.playing) return true;
    return select();
  }

  // inside the click that chose this browser: some browsers (iOS) only let an element play later if it played once
  // in a click. A muted start and stop of each one, without a source change.
  function unlockElements() {
    for (const el of [cur, nxt]) {
      if (!el.src || el instanceof PcmPlayer) continue;
      const muted = el.muted;
      el.muted = true;
      el.play().then(() => { el.pause(); el.muted = muted; }).catch(() => { el.muted = muted; });
    }
  }

  // a closing page says so at once (the server then knows it is gone without waiting); coming back checks in at once
  window.addEventListener('pagehide', () => {
    if (!active) return;
    fetch('/api/browser/bye', {
      method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ client, tab }),
    }).catch(() => {});
  });
  window.addEventListener('pageshow', e => { if (e.persisted) syncSoon(0); });
  document.addEventListener('visibilitychange', () => { if (!document.hidden) syncSoon(0); });

  const started = sync();  // done once the server has said whether music goes on here

  return {
    udn, name, can, select, comeHere, onState, syncSoon, started, meet: sync, press, tell,
    playing: () => active && want === 'PLAYING',
    /** Pause or Play was pressed here, and the server does not know yet. */
    untold: () => !!held,
    /** The position heard here, more current than the server's (it syncs once a second). */
    position: () => (active && curUri ? place() : null),
  };
})();
