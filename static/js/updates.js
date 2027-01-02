// ─────────────────────────────────────────────────────────────────
//  UPDATES: new versions (server/updates.py, docs/history/app-update.md, docs/self-update.md). The card when a release is newer than this
//  one (once a day per browser at most; its x means "not this version"), Settings > Updates, and the update from the page in the
//  Docker image: the request, the wait while the launcher downloads it and starts it, the reload when wax-player answers again,
//  how it went, and going back to the version before.
// ─────────────────────────────────────────────────────────────────

const Updates = (() => {
  const DISMISSED = 'wp.updateDismissed';  // the version whose card was closed
  const SHOWN = 'wp.updateShown';          // when the card was last shown (once a day)
  const VERSION_SEEN = 'wp.updateVersionSeen';  // the version this browser last used: what is new since is told once
  const FIX_SHOWN = 'wp.updateBaseFix';    // the last fix of Base this browser was told about
  const RESULT_SEEN = 'wp.updateResultSeen';  // the last update's result, shown once
  const GUIDE = 'https://github.com/eboudrant/wax-player/blob/main/docs/install-synology.md#4-updating';
  const OLD_IMAGE = 365 * 86400;  // seconds: then a new one is suggested
  let state = null;
  let timer = 0;
  let down = false;
  let asked = 0;  // when this page asked for an update

  const $ = id => document.getElementById(id);
  const ago = t => {
    const s = Math.max(0, Date.now() / 1000 - t);
    if (s < 90) return 'just now';
    if (s < 5400) return `${Math.round(s / 60)} minutes ago`;
    if (s < 129600) return `${Math.round(s / 3600)} hours ago`;
    return `${Math.round(s / 86400)} days ago`;
  };
  const day = t => new Date(t * 1000).toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
  const when = t => {
    const d = new Date(t * 1000), today = new Date().toDateString() === d.toDateString();
    const time = d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' });
    return today ? `today at ${time}` : `${day(t)} at ${time}`;
  };

  /** A version as it is said: app-2026.1 for 26.1.0 (server/versions.py). The number itself is for requests, links and the project's file. */
  const name = v => state?.names?.[v] || v;
  /** In a sentence of its own: app-2026.1, and "wax-player 0.11.0" for the numbers before these names. */
  const app = v => (name(v) === v ? `Wax Player ${v}` : name(v));

  async function load() {
    state = await apiGet('/api/update');
    return state;
  }

  /** At start: the result of an update that just happened, the card, and the wait when one is on its way. */
  async function init() {
    try { await load(); } catch (e) { return; }
    await Admins.ready();
    if (!Admins.ok()) return;  // an admin's
    _summary();
    await ReleaseNotes.load();
    if (!_resultCard() && !_newHere() && !_card()) _fixCard();
    if (state.release) localStorage.setItem(VERSION_SEEN, state.current);
    if (state.step) {
      asked = Date.now() / 1000;
      _wait();
    }
  }

  /** A newer version: true when its card was shown. */
  function _card() {
    const s = state;
    if (s.auto.next) return false;  // it installs by itself: nothing to press
    if (!s.newer || s.skipped || s.step || localStorage.getItem(DISMISSED) === s.latest) return false;
    if (Date.now() - Number(localStorage.getItem(SHOWN) || 0) < 20 * 3600 * 1000) return false;
    localStorage.setItem(SHOWN, String(Date.now()));
    const notes = ReleaseNotes.waiting();  // their window has the button to update
    actionToast({
      key: 'update', text: `${app(s.latest)} is available`, sub: [s.large_change && 'A large change', ReleaseNotes.headline(notes), `You have ${name(s.current)}`].filter(Boolean).join('. '),
      action: notes.length ? _whatsNew(notes) : _here(s) ? ['Update', confirmUpdate] : HOW, onDismiss: () => localStorage.setItem(DISMISSED, s.latest),
    });
    return true;
  }

  const _here = s => s.can_update && s.local;  // it can be done with a button, in this page
  const HOW = ['How to update', () => { location.hash = '#settings/updates'; }];

  /** A fix of the Docker image (docs/version-names.md): told once for each. */
  function _fixCard() {
    const fix = state.base_fix;
    if (!fix || state.step || localStorage.getItem(FIX_SHOWN) === fix) return;
    localStorage.setItem(FIX_SHOWN, fix);
    actionToast({ key: 'update-base', label: 'Base', text: `${fix} is out`, sub: 'Fixes for what Wax Player runs in', action: HOW });
  }

  /** The "What's new" button of a card: the notes in the app, or the release's page on GitHub when there are none to read here. */
  const _whatsNew = (notes, url) => (notes.length ? ["What's new", () => openNotes(notes)]
    : ["What's new", () => window.open(url, '_blank', 'noopener')]);

  /** The notes of some releases, newest first. Those of a version not installed yet come with its Update button, or lead to how it is done. */
  function openNotes(notes) {
    const s = state, waits = notes.length && !notes[0].installed;
    const newest = waits && notes[0].version === s.latest, how = location.hash !== '#settings/updates';
    ReleaseNotes.open(notes, {
      github: `${s.releases}/tag/v${notes[0].version}`,
      button: newest && _here(s) ? ['<i class="bi bi-download"></i> Update', () => { if (AppModal.top() !== 'update-modal') confirmUpdate(); }] : newest && how ? HOW : null,
    });
  }

  /** The releases this browser has not been told about: since the version it last used, or the one the last update came from. */
  function _unread(from) {
    const seen = localStorage.getItem(VERSION_SEEN) || from || '';
    return seen ? ReleaseNotes.since(seen, state.current) : [];
  }

  /** A newer version than this browser last saw, however it came (a new image): true when its card was shown. */
  function _newHere() {
    const s = state;
    if (!s.release || !localStorage.getItem(VERSION_SEEN) || localStorage.getItem(VERSION_SEEN) === s.current) return false;
    const notes = _unread();
    if (!notes.length) return false;
    actionToast({ label: 'New version', text: `${app(s.current)} is running`, sub: ReleaseNotes.headline(notes), key: 'update-done', action: _whatsNew(notes) });
    return true;
  }

  /** How the last update went, once per browser, within a week: true when a card was shown. */
  function _resultCard() {
    const r = state.result;
    if (!r || !r.at || Number(localStorage.getItem(RESULT_SEEN) || 0) >= r.at || Date.now() / 1000 - r.at > 7 * 86400) return false;
    localStorage.setItem(RESULT_SEEN, String(r.at));
    const ok = OK.includes(r.outcome);
    if (ok && r.to !== state.current) return false;
    const notes = r.outcome === 'updated' ? _unread(r.from) : [];
    const byItself = state.by_debug ? `Installed by the debug access ${when(r.at)}` : state.auto.last ? `Installed by itself ${when(r.at)}` : '';
    const updated = [byItself, ReleaseNotes.headline(notes)].filter(Boolean).join('. ') || 'Your data was backed up first';
    const details = ['Details', () => { location.hash = '#settings/updates'; }];
    const [label, text, sub] = r.outcome === 'updated' ? ['Updated', `${app(r.to)} is running`, updated]
      : r.outcome === 'went_back' ? ['Back', `${app(r.to)} is running again`, 'Your data stays as it was']
      : ['Update', _resultTitle(r), `${name(state.current)} is running. Nothing was lost.`];
    actionToast({ label, text, sub, key: 'update-done',
      action: r.outcome === 'updated' ? _whatsNew(notes, `${state.releases}/tag/v${r.to}`) : details });
    return true;
  }

  const OK = ['updated', 'went_back'];

  function _resultTitle(r) {
    if (r.outcome === 'updated') return `From ${name(r.from)} to ${name(r.to)}`;
    if (r.outcome === 'went_back') return `Back from ${name(r.from)} to ${name(r.to)}`;
    if (r.outcome === 'rolled_back') return `${name(r.to)} did not start`;
    if (r.outcome === 'repaired') return `Files of ${name(r.from)} were damaged`;
    return `${name(r.to)} was not installed`;
  }

  // ── Settings > Updates ──

  function _summary() {
    const s = state;
    if (!s) return;
    const now = name(s.current), next = name(s.latest);
    const text = s.auto.next ? `${now} · ${next} installs by itself`
      : s.newer ? `${now} · ${next} available`
      : s.base_fix ? `${now} · ${s.base_fix} is out`
      : s.release && s.latest && s.latest === s.current ? `${now} · up to date`
      : s.check.offline || !s.check.on ? `${now} · not checked` : now;
    SettingsNav.summary('updates', text, s.newer && !s.auto.next ? `<span class="settings-badge settings-badge-new">${esc(next)}</span>` : '');
  }

  async function render() {
    const box = $('updates-settings');
    _renderLog();  // also when the rest does not come
    try {
      await Promise.all([load(), ReleaseNotes.load()]);
    } catch (e) {
      if (box) box.innerHTML = `<p class="text-sm text-danger">${esc(failureText(e))}</p>`;
      return;
    }
    _summary();
    if (!box) return;
    const s = state, c = s.check;
    const running = s.release ? `Running since ${day(s.started)}${name(s.current) === s.current ? '' : ` · build ${s.current}`}`
      : s.current.startsWith('main') ? 'The main image: it changes with every merge' : 'From a checkout: update it with git pull';
    const latestSub = s.latest ? `${s.published ? `${day(s.published)} · ` : ''}${_notesLink("What's new")}`
      : c.offline ? 'offline mode' : !c.on ? 'not checked' : c.error ? 'GitHub did not answer, tried again later' : 'not checked yet';
    const checkOff = c.offline ? `This server is set to stay offline. To look for new versions, ${state.docker ? 'set METADATA_ONLINE=1 in its project file' : 'start it without --offline, and without METADATA_ONLINE=0'}.`
      : c.locked ? 'Turned off in the project file of this server. To turn it on here, take UPDATE_CHECK away there.' : '';
    box.innerHTML = `
      <p class="settings-sub">Version</p>
      <div class="space-y-2">
        <div id="updates-version" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
          <i class="bi bi-box-seam text-xl text-primary"></i>
          <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">App</p><p class="text-xs text-outline">${esc(running)}</p></div>
          <span class="font-mono text-base text-on-surface">${esc(name(s.current))}</span>
          ${s.release && s.latest && !s.newer ? '<i class="bi bi-check2 text-success" title="The latest release"></i>' : ''}
        </div>
        ${_baseRow()}
        <div id="updates-latest" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
          <i class="bi bi-stars text-xl text-primary"></i>
          <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">Latest release</p><p class="text-xs text-outline">${latestSub}</p></div>
          <span class="font-mono text-base ${s.latest ? 'text-on-surface' : 'text-outline'}">${esc(name(s.latest) || '?')}</span>
        </div>
      </div>
      ${c.on && !c.offline ? `<p class="text-xs text-outline mt-2 px-1"><span id="updates-checked">${c.checked ? `Checked ${ago(c.checked)}` : 'Not checked yet'}</span> ·
        <button class="update-link" data-on-click="Updates.checkNow(this)">Check now</button></p>` : ''}
      <label id="updates-check" class="flex items-start gap-3 bg-surface-low rounded-lg px-4 py-3 mt-3 ${checkOff ? 'opacity-60' : 'cursor-pointer'}">
        <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mt-1" ${c.on && !c.offline ? 'checked' : ''} ${Locked.html(checkOff)}
          data-on-change="Updates.setCheck(this.checked)">
        <span class="flex-1 min-w-0"><span class="block text-sm text-on-surface">Tell me about new versions</span>
          <span class="block text-xs text-outline">${esc(checkOff || 'Checks GitHub once a day, and when you open Settings.')}</span></span>
      </label>
      ${_autoPart()}
      <div id="updates-part">${_updatePart()}</div>
      ${_resultPart()}
      ${ReleaseNotes.list(s.releases)}`;
  }

  /** The end of what the server said, and a button that keeps all of it (server/serverlog.py). For an admin, at home: nothing for anybody else. */
  async function _renderLog() {
    const box = $('updates-log');
    if (!box) return;
    let log;
    try {
      log = await apiGet('/api/log');
    } catch {
      box.innerHTML = '';
      return;
    }
    const at = l => `<span class="text-on-surface-v">${esc(l.at.slice(0, 10) === log.today ? l.at.slice(11) : l.at)}</span>  ${esc(l.text)}`;
    box.innerHTML = `<p class="settings-sub">Server log</p>
      <div class="bg-surface-low rounded-lg px-4 py-3">
        <p class="text-sm text-on-surface">What the server did in the last ${log.days} days, to find out what went wrong.</p>
        ${log.lines.length ? `<pre class="font-mono text-xs text-outline whitespace-pre-wrap break-words mt-3">${log.lines.map(at).join('\n')}</pre>` : ''}
        <a class="btn-primary-new mt-3" href="/api/log/file?profile=${encodeURIComponent(WaxProfile.get())}" download><i class="bi bi-download"></i> Save the log</a>
        ${log.debug ? `<p id="debug-is-on" class="text-sm text-on-surface mt-3">Debug access is on: an AI agent that has the key in ${esc(log.debug)} can look inside this server${log.debug_update ? ', and one with another key may install new versions' : ''}. It can change nothing${log.debug_update ? ' else' : ''}. <code>DEBUG_MCP</code> in the container's settings turns it off and on.</p>` : ''}
        <p class="text-xs text-outline mt-3">It can name your devices with their addresses, your folders, and a file or album that made trouble. It says when music started or paused, not which, and when somebody signed in from outside. No searches and no passwords.</p>
      </div>`;
  }

  /** What is new in the latest release: here when its notes can be read here, else on GitHub. */
  function _notesLink(text) {
    const s = state;
    const here = s.newer ? ReleaseNotes.waiting() : ReleaseNotes.only(s.latest);
    return here.length ? `<button type="button" class="update-link" data-on-click="Updates.latestNotes()">${esc(text)}</button>`
      : `<a class="update-link" href="${esc(s.url)}" target="_blank" rel="noopener">${esc(text)}</a>`;
  }

  const latestNotes = () => openNotes(state.newer ? ReleaseNotes.waiting() : ReleaseNotes.only(state.latest));
  const notesOf = version => openNotes(ReleaseNotes.only(version));

  /** What the app runs in: the Docker image. The project's file has the same name (or a number, which works too). */
  function _baseRow() {
    const s = state, out = s.needs_base ? s.needs_base_name : s.base_fix;
    if (!s.self_update) return '';
    const age = s.image_built ? Date.now() / 1000 - s.image_built : 0;
    const built = s.image_built ? ` · from ${new Date(s.image_built * 1000).toLocaleDateString(undefined, { month: 'short', year: 'numeric' })}` : '';
    return `<div id="updates-base" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <i class="bi bi-hdd-stack text-xl text-primary"></i>
        <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">Base</p>
          <p class="text-xs text-outline">Python and ffmpeg${esc(built)}</p>
          ${out ? `<p class="text-xs text-amber mt-1">${esc(out)} is out: see Update below.</p>`
            : age > OLD_IMAGE ? `<p class="text-xs text-amber mt-1">More than a year old: a new one brings their fixes. <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">How</a></p>` : ''}</div>
        <span class="font-mono text-base text-on-surface-v">${esc(s.base_name || '?')}</span>
        ${s.base_latest ? '<i class="bi bi-check2 text-success" title="The latest Base"></i>' : ''}
      </div>`;
  }

  const STEPS = {
    asked: ['Getting ready', 'The music keeps playing.'],
    downloading: ['Downloading', 'The music keeps playing.'],
    checking: ['Checking', 'The music keeps playing.'],
    starting: ['Starting', 'The music stops for a moment. This page comes back by itself.'],
  };

  /** The steps by hand, in Container Manager or with Docker's commands: a new Base, or a server that cannot update itself. */
  function _byHand() {
    const s = state;
    const image = s.needs_image && /^base-\d{4}\.\d+$/.test(s.needs_base_name) ? s.needs_base_name : s.latest;  // as on Docker Hub
    return `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3">
        ${s.needs_image ? `<p class="text-sm text-on-surface">${esc(name(s.latest))} needs ${esc(s.needs_base_name || 'a new Base')}</p>
          <p class="text-xs text-outline">This page cannot bring it. In Container Manager:</p>`
          : `<p class="text-sm text-on-surface">To update to ${esc(name(s.latest))}, in Container Manager</p>`}
        ${_steps(image)}
        <p class="text-xs text-outline mt-2">Your data is backed up by itself at the first start. <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">The guide</a></p></div>`;
  }

  const _steps = image => `<ol class="list-decimal pl-5 mt-1 text-sm text-on-surface-v space-y-0.5">
          <li><b>Project</b>, open wax-player, <b>Stop</b>.</li>
          <li><b>YAML Configurations</b>: on the image's line, after <span class="font-mono">wax-player:</span> write <span class="font-mono whitespace-nowrap">${esc(image)}</span>.</li>
          <li><b>Save</b>, Build and start the project.</li></ol>
        <details class="update-docker mt-2 text-sm text-on-surface-v">
          <summary class="text-xs update-link cursor-pointer">Not on a Synology? With Docker's commands</summary>
          <p class="text-xs text-outline mt-2">Docker Compose: write <span class="font-mono whitespace-nowrap">${esc(image)}</span> after <span class="font-mono">wax-player:</span> in the file, then</p>
          <pre class="font-mono text-xs whitespace-pre-wrap break-words mt-1">docker compose pull
docker compose up -d</pre>
          <p class="text-xs text-outline mt-2">docker run: these, then the command you installed it with, with this name at its end. Your data stays in its folder.</p>
          <pre class="font-mono text-xs whitespace-pre-wrap break-words mt-1">docker pull eboudrant/wax-player:${esc(image)}
docker stop wax-player
docker rm wax-player</pre></details>`;

  /** A fix of the Docker image: the same steps, and nothing waits for them. */
  function _fixPart() {
    const fix = state.base_fix;
    return fix ? `<div id="updates-base-fix" class="bg-surface-low rounded-lg px-4 py-3 mt-2">
        <p class="text-sm text-on-surface">${esc(fix)} is out</p>
        <p class="text-xs text-outline">Fixes only: Wax Player updates without it too. In Container Manager:</p>
        ${_steps(fix)}
        <p class="text-xs text-outline mt-2"><a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">The guide</a></p></div>` : '';
  }

  /** The switch of automatic updates and its hour (server/autoupdate.py), where wax-player can update itself. */
  function _autoPart() {
    const s = state, a = s.auto;
    if (!s.self_update || !s.release) return '';
    const off = !a.available || !s.local;
    const why = !a.available ? 'Turn on "Tell me about new versions" first.' : !s.local ? 'You can do this only on your local network.'
      : 'When nothing plays. Large changes wait for your click.';
    return `<div id="updates-auto" class="bg-surface-low rounded-lg px-4 py-3 mt-2 ${off ? 'opacity-60' : ''}">
        <label class="flex items-start gap-3 ${off ? '' : 'cursor-pointer'}">
          <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mt-1" ${a.on && a.available ? 'checked' : ''} ${Locked.html(off && why)}
            data-on-change="Updates.setAuto(this.checked)">
          <span class="flex-1 min-w-0"><span class="block text-sm text-on-surface">Install new versions at night</span>
            <span id="updates-auto-why" class="block text-xs text-outline">${esc(why)}</span></span>
        </label>
        ${a.on && a.available ? `<label class="flex items-center gap-2 text-xs text-outline mt-2 pl-7">after
          <input id="updates-auto-time" type="time" value="${esc(a.time)}" ${off ? 'disabled aria-describedby="updates-auto-why"' : ''} data-on-change="Updates.timeTyped(this)"
                 class="bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1 px-2"></label>` : ''}</div>`;
  }

  /** "Today", "Tomorrow" or a date, for the night an update is planned. */
  function _night(t) {
    const d = new Date(t * 1000).toDateString(), now = Date.now();
    return d === new Date(now).toDateString() ? 'Today' : d === new Date(now + 86400000).toDateString() ? 'Tomorrow' : day(t);
  }

  /** In a word or two, why this release waits for a click (docs/auto-update.md). */
  const _large = () => (state.large_change === state.latest ? 'A large change.' : `It brings a large change, made in ${name(state.large_change)}.`);

  function _updatePart() {
    const s = state;
    if (!s.release) return '';
    let body;
    if (s.step) {
      const [what, sub] = STEPS[s.step.state] || STEPS.asked;
      body = `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3"><p class="text-sm text-on-surface">${esc(`${what} ${name(s.step.to)}`)}</p>
        <p class="text-xs text-outline">${sub}</p><div class="update-progress"><i></i></div></div>`;
    } else if (!s.newer) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${s.latest ? 'This is the latest release.' : 'Nothing to update for now.'}</p>`;
    } else if (s.can_update && s.local && s.auto.next) {
      body = `<div id="updates-update" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">${esc(name(s.latest))} installs by itself</p>
          <p class="text-xs text-outline">${esc(_night(s.auto.next))} after ${esc(s.auto.time)}, when nothing plays.</p></div>
        <div class="flex gap-2"><button class="btn-ghost-new" data-on-click="Updates.notThisOne()">Not this one</button>
          <button class="btn-primary-new" data-on-click="Updates.confirmUpdate()"><i class="bi bi-download"></i> Update now</button></div></div>`;
    } else if (s.can_update && s.local) {
      const sub = s.skipped === 'failed' ? `It did not start last time. If it fails again, ${name(s.current)} comes back by itself.`
        : s.skipped === 'left' ? 'You went back from it.'
        : s.auto.why === 'not' ? 'You left it out: it waits for your click. The next one installs by itself.'
        : s.large_change ? `${_large()} Read what is new first. Your data is backed up before it starts.` : 'The music stops for a moment at the end. Your data is backed up first.';
      body = `<div id="updates-update" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">Update to ${esc(name(s.latest))}</p>
          <p class="text-xs text-outline">${esc(sub)}</p></div>
        <button class="btn-primary-new" data-on-click="Updates.confirmUpdate()"><i class="bi bi-download"></i> ${s.skipped === 'failed' ? 'Try again' : 'Update'}</button></div>`;
    } else if (s.can_update) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">An update can only be asked for from the local network.</p>`;
    } else if (s.trial) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${esc(name(s.latest))} can be installed in two minutes, once ${esc(name(s.current))} has proved that it runs.</p>`;
    } else if (s.docker) {
      body = _byHand();
    } else {
      body = `<p id="updates-update" class="text-sm text-outline px-1">Update to ${esc(name(s.latest))} the way Wax Player was installed.</p>`;
    }
    const notes = [
      s.data_from && s.newer ? `Your data was last used with ${name(s.data_from)}, a newer version than this one.` : '',
      s.old_task ? 'The update task in the NAS\'s Task Scheduler is no longer needed: you can delete it, and <span class="font-mono">wax-update.sh</span>.' : '',
    ].filter(Boolean);
    return `<p class="settings-sub">Update</p>${body}${_fixPart()}${_backRow()}${notes.map(n => `<p class="update-note text-xs text-outline mt-2 px-1">${n}</p>`).join('')}`;
  }

  function _backRow() {
    const s = state;
    if (!s.can_go_back || !s.local) return '';
    return `<div id="updates-back" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3 mt-2">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">Go back to ${esc(name(s.previous))}</p>
          <p class="text-xs text-outline">The version before this one is kept.</p></div>
        <button class="btn-ghost-new" data-on-click="Updates.confirmBack()"><i class="bi bi-arrow-counterclockwise"></i> Go back</button></div>`;
  }

  /** The last update, only when it did not work: why, and its details. One that did is in the App row. */
  function _resultPart() {
    const r = state.result;
    if (!r || !r.at || OK.includes(r.outcome)) return '';
    return `<p class="settings-sub">Last update</p>
      <div class="update-result">
        <p class="text-sm text-on-surface font-semibold">${esc(_resultTitle(r))}</p>
        <p class="text-xs text-outline">${esc(when(r.at))}</p>
        <p class="text-sm text-on-surface-v mt-1">${esc(r.message)}</p>
        ${r.log && r.log.length ? `<details class="mt-2"><summary class="text-xs text-primary cursor-pointer">Show details</summary>
          <pre class="update-log">${esc(r.log.join('\n'))}</pre></details>` : ''}
      </div>`;
  }

  // ── actions ──

  async function setCheck(on) {
    try {
      await _filesPost('/api/update/settings', { check: on });
      toast(on ? 'Wax Player tells you about new versions' : 'No more checks for new versions', 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  async function setAuto(on) {
    try {
      const s = await _filesPost('/api/update/auto', { on: on === true });
      toast(s.auto.on ? `New versions install by themselves, after ${s.auto.time}` : 'New versions wait for your click', 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  async function notThisOne() {
    const v = state.latest;
    try {
      await _filesPost('/api/update/auto/not', { version: v });
      toast(`${name(v)} waits for your click`, 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  // A page left open over an update takes the new one's files once nobody uses it: as it is left, or untouched for UNTOUCHED. Never under a
  // finger: after an update, a phone's page went away at the first taps. Until then the old page goes on with the new server.
  const UNTOUCHED = 10 * 60 * 1000;
  let pageVersion = '', serverVersion = '';
  let touchedAt = Date.now();  // or come back to
  for (const what of ['pointerdown', 'keydown', 'wheel', 'visibilitychange']) {
    document.addEventListener(what, () => { touchedAt = Date.now(); }, { capture: true, passive: true });
  }
  document.addEventListener('visibilitychange', () => {
    if (document.hidden && serverVersion !== pageVersion) pollStatus();  // its answer loads the page: without one there is no server to load it from
  });

  /** The version the server says it runs, at each status. */
  function seen(version) {
    serverVersion = version || serverVersion;
    pageVersion = pageVersion || serverVersion;
    _freshen();
  }

  function _freshen() {
    if (serverVersion === pageVersion || Date.now() / 1000 - asked < 900) return;  // asked from this page: _wait() reloads
    if (!document.hidden && Date.now() - touchedAt < UNTOUCHED) return;
    const typing = /^(INPUT|TEXTAREA|SELECT)$/.test(document.activeElement?.tagName || '');
    if (typing || document.querySelector('.app-modal.active') || !$('setup-wizard').classList.contains('hidden') || BrowserPlayer.position() !== null) return;
    location.reload();
  }

  /** Settings was opened: the server asks GitHub, unless it did in the last 10 minutes (server/updates.py). What is known is on the
   *  page already; it is drawn again only when the answer says something else, never under a finger for nothing. */
  async function opened() {
    const told = s => JSON.stringify([s.latest, s.needs_base, s.auto, s.check.error]);
    try {
      if (!state) await load();
      if (!state.check.on || state.check.offline) return;
      const before = told(state);
      const s = await _filesPost('/api/update/check', { opened: true });
      if (told(s) !== before) { await render(); return; }
      state = s;
      const when = $('updates-checked');
      if (when && s.check.checked) when.textContent = `Checked ${ago(s.check.checked)}`;
    } catch (e) { /* nobody asked: the page keeps what it knows */ }
  }

  /** Ask GitHub now, and say what it answered. */
  async function _ask() {
    try {
      const s = await _filesPost('/api/update/check', {});
      toast(s.check.error ? 'GitHub did not answer: try again later' : s.newer ? `${app(s.latest)} is available` : 'This is the latest release', s.check.error ? 'error' : 'success');
      return s;
    } catch (e) {
      toast(String(e.message), 'error');
    }
  }

  async function checkNow(btn) {
    btn.disabled = true;
    btn.textContent = 'Checking…';
    await _ask();
    render();
  }

  /** From the shortcuts menu: a new version opens Settings > Updates, where it can be installed. */
  async function checkFromMenu() {
    toast('Checking for updates');
    if ((await _ask())?.newer) location.hash = '#settings/updates';
  }

  function confirmUpdate() {
    const s = state;
    if (!s?.can_update) return;
    _confirm(`Update to ${name(s.latest)}?`, [
      ...(s.large_change ? [`${_large()} Read what is new first.`] : []),
      `${name(s.latest)} is downloaded and checked while the music plays.`,
      'Then Wax Player restarts: the music stops for a moment. Your data is backed up first.',
      `If ${name(s.latest)} does not start, ${name(s.current)} comes back by itself.`,
    ], _notesLink(`What's new in ${name(s.latest)}`),
    '<i class="bi bi-download"></i> Update', '/api/update', s.latest);
  }

  function confirmBack() {
    const s = state;
    if (!s?.can_go_back) return;
    _confirm(`Go back to ${name(s.previous)}?`, [
      'Wax Player restarts: the music stops for a moment.',
      `Your data stays as ${name(s.current)} left it. What you played and liked since is kept.`,
      `You can update to ${name(s.current)} again later.`,
    ], '<a class="update-link" href="#settings/backup" data-dismiss="modal">The backup made before the update</a> is in Settings > Backup, if the data itself looks wrong.',
    '<i class="bi bi-arrow-counterclockwise"></i> Go back', '/api/update/back', s.previous);
  }

  function _confirm(title, points, foot, button, path, version) {
    $('update-title').textContent = title;
    $('update-body').innerHTML = `
      <ul class="list-disc pl-5 space-y-1 text-on-surface-v">${points.map(p => `<li>${esc(p)}</li>`).join('')}</ul>
      <p class="text-xs text-outline">${foot}</p>
      <div class="flex justify-end gap-2 pt-1">
        <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
        <button id="update-go" class="btn-primary-new">${button}</button>
      </div>`;
    AppModal.show('update-modal');
    $('update-go').addEventListener('click', async () => {
      try {
        state = await _filesPost(path, { version, confirm: version });
        asked = Date.now() / 1000;
        AppModal.hide('update-modal');
        Toasts.close('update');  // its Update button is done with
        if (location.hash !== '#settings/updates') toast(`${name(version)} is on its way: the music plays until it is ready`, 'success');
        render();
        _wait();
      } catch (e) {
        AppModal.hide('update-modal');
        toast(String(e.message), 'error');
      }
    }, { once: true });
  }

  /** While an update is on its way: the page follows it, and loads again once the new version answers: at once in Settings > Updates, where
   *  one looks at it, elsewhere when nobody uses it (_freshen). The same version again (no answer for a moment, or it went back): nothing to load. */
  function _wait() {
    clearTimeout(timer);
    const before = state.current, resultAt = state.result?.at || 0;
    let shown = state.step?.state;
    const step = async () => {
      try {
        const s = await load();
        const done = s.current !== before || (s.result?.at || 0) > resultAt;
        down = false;
        if (s.current !== before) {
          if (location.hash === '#settings/updates' && !document.querySelector('.app-modal.active')) return location.reload();
          asked = 0;
          pageVersion = pageVersion || before;
          return seen(s.current);
        }
        _summary();
        if (s.step?.state !== shown && document.querySelector('[data-settings-page="updates"]:not(.hidden)')) render();
        shown = s.step?.state;
        if (done && !s.step) {  // over without a restart: nothing was changed
          if (!_resultCard()) render();
          return;
        }
        if (!s.step && (!asked || Date.now() / 1000 - asked > 60)) return;  // nothing on its way (any more)
      } catch (e) {
        if (!down) toast('Updating: Wax Player is restarting', 'info');
        down = true;
      }
      timer = setTimeout(step, 2000);
    };
    timer = setTimeout(step, 1000);
  }

  /** The hour: only what says it is drawn again, somebody may still be typing in it. */
  const timeTyped = input => saveSoon(input, setAutoTime);

  async function setAutoTime(input) {
    try {
      await _filesPost('/api/update/auto', { time: input.value }, { keepalive: true });
      await load();
      _summary();
      if (!input.isConnected) render();
      else if ($('updates-part')) $('updates-part').innerHTML = _updatePart();
      toast(`New versions install by themselves, after ${state.auto.time}`, 'success');
    } catch (e) {
      toast(String(e.message), 'error');
      render();
    }
  }

  return { init, render, seen, setCheck, setAuto, timeTyped, notThisOne, checkNow, checkFromMenu, opened, confirmUpdate, confirmBack, latestNotes, notesOf };
})();

Acts.of('Updates', Updates, 'checkNow confirmBack confirmUpdate latestNotes notThisOne notesOf setAuto setCheck timeTyped');
