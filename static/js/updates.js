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
  const checked = t => {
    const s = Math.max(0, Date.now() / 1000 - t);
    if (s < 90) return say('updates.checked_now');
    if (s < 5400) return say('updates.checked_minutes', { n: Math.round(s / 60) });
    if (s < 129600) return say('updates.checked_hours', { n: Math.round(s / 3600) });
    return say('updates.checked_days', { n: Math.round(s / 86400) });
  };
  const day = t => Texts.date(new Date(t * 1000), 'day');
  const when = t => {
    const d = new Date(t * 1000), today = new Date().toDateString() === d.toDateString();
    const time = Texts.date(d, 'time');
    return today ? say('time.today_at', { time }) : say('time.day_at', { day: day(t), time });
  };

  /** A version as it is said: app-2026.1 for 26.1.0 (server/versions.py). The number itself is for requests, links and the project's file. */
  const name = v => state?.names?.[v] || v;
  /** In a sentence of its own: app-2026.1, and "wax-player 0.11.0" for the numbers before these names. */
  const app = v => (name(v) === v ? say('updates.app_version', { version: v }) : name(v));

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
      key: 'update', text: say('updates.available', { version: app(s.latest) }), sub: [s.large_change && say('updates.large_change'), ReleaseNotes.headline(notes), say('updates.you_have', { version: name(s.current) })].filter(Boolean).join('. '),
      action: notes.length ? _whatsNew(notes) : _here(s) ? [say('updates.update'), confirmUpdate] : _how(), onDismiss: () => localStorage.setItem(DISMISSED, s.latest),
    });
    return true;
  }

  const _here = s => s.can_update && s.local;  // it can be done with a button, in this page
  const _how = () => [say('updates.how'), () => { location.hash = '#settings/updates'; }];

  /** A fix of the Docker image (docs/version-names.md): told once for each. */
  function _fixCard() {
    const fix = state.base_fix;
    if (!fix || state.step || localStorage.getItem(FIX_SHOWN) === fix) return;
    localStorage.setItem(FIX_SHOWN, fix);
    actionToast({ key: 'update-base', label: say('updates.base'), text: say('updates.is_out', { version: fix }), sub: say('updates.base_fix_card'), action: _how() });
  }

  /** The "What's new" button of a card: the notes in the app, or the release's page on GitHub when there are none to read here. */
  const _whatsNew = (notes, url) => (notes.length ? [say('updates.whats_new'), () => openNotes(notes)]
    : [say('updates.whats_new'), () => window.open(url, '_blank', 'noopener')]);

  /** The notes of some releases, newest first. Those of a version not installed yet come with its Update button, or lead to how it is done. */
  function openNotes(notes) {
    const s = state, waits = notes.length && !notes[0].installed;
    const newest = waits && notes[0].version === s.latest, how = location.hash !== '#settings/updates';
    ReleaseNotes.open(notes, {
      github: `${s.releases}/tag/v${notes[0].version}`,
      button: newest && _here(s) ? [`<i class="bi bi-download"></i> ${esc(say('updates.update'))}`, () => { if (AppModal.top() !== 'update-modal') confirmUpdate(); }] : newest && how ? _how() : null,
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
    actionToast({ label: say('updates.new_version'), text: say('updates.is_running', { version: app(s.current) }), sub: ReleaseNotes.headline(notes), key: 'update-done', action: _whatsNew(notes) });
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
    const byItself = state.by_debug ? say('updates.by_debug', { when: when(r.at) }) : state.auto.last ? say('updates.by_itself', { when: when(r.at) }) : '';
    const updated = [byItself, ReleaseNotes.headline(notes)].filter(Boolean).join('. ') || say('updates.backed_up');
    const details = [say('updates.details'), () => { location.hash = '#settings/updates'; }];
    const [label, text, sub] = r.outcome === 'updated' ? [say('updates.card_updated'), say('updates.is_running', { version: app(r.to) }), updated]
      : r.outcome === 'went_back' ? [say('updates.card_back'), say('updates.is_running_again', { version: app(r.to) }), say('updates.data_stays')]
      : [say('updates.card_failed'), _resultTitle(r), say('updates.nothing_lost', { version: name(state.current) })];
    actionToast({ label, text, sub, key: 'update-done',
      action: r.outcome === 'updated' ? _whatsNew(notes, `${state.releases}/tag/v${r.to}`) : details });
    return true;
  }

  const OK = ['updated', 'went_back'];

  function _resultTitle(r) {
    if (r.outcome === 'updated') return say('updates.result_updated', { from: name(r.from), to: name(r.to) });
    if (r.outcome === 'went_back') return say('updates.result_back', { from: name(r.from), to: name(r.to) });
    if (r.outcome === 'rolled_back') return say('updates.result_not_started', { version: name(r.to) });
    if (r.outcome === 'repaired') return say('updates.result_repaired', { version: name(r.from) });
    return say('updates.result_not_installed', { version: name(r.to) });
  }

  // ── Settings > Updates ──

  function _summary() {
    const s = state;
    if (!s) return;
    const now = name(s.current), next = name(s.latest);
    const text = s.auto.next ? `${now} · ${say('updates.installs_itself', { version: next })}`
      : s.newer ? `${now} · ${say('updates.sum_available', { version: next })}`
      : s.base_fix ? `${now} · ${say('updates.is_out', { version: s.base_fix })}`
      : s.release && s.latest && s.latest === s.current ? `${now} · ${say('updates.sum_up_to_date')}`
      : s.check.offline || !s.check.on ? `${now} · ${say('updates.sum_not_checked')}` : now;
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
    const running = s.release ? `${say('updates.running_since', { day: day(s.started) })}${name(s.current) === s.current ? '' : ` · ${say('updates.build', { version: s.current })}`}`
      : say(s.current.startsWith('main') ? 'updates.main_image' : 'updates.checkout');
    const latestSub = s.latest ? `${s.published ? `${day(s.published)} · ` : ''}${_notesLink(say('updates.whats_new'))}`
      : esc(say(c.offline ? 'updates.offline' : !c.on ? 'updates.not_checked' : c.error ? 'updates.no_answer' : 'updates.not_checked_yet'));
    const checkOff = c.offline ? say(state.docker ? 'updates.offline_docker' : 'updates.offline_plain')
      : c.locked ? say('updates.locked') : '';
    box.innerHTML = `
      <p class="settings-sub">${esc(say('updates.version'))}</p>
      <div class="space-y-2">
        <div id="updates-version" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
          <i class="bi bi-box-seam text-xl text-primary"></i>
          <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">${esc(say('updates.app'))}</p><p class="text-xs text-outline">${esc(running)}</p></div>
          <span class="font-mono text-base text-on-surface">${esc(name(s.current))}</span>
          ${s.release && s.latest && !s.newer ? `<i class="bi bi-check2 text-success" title="${esc(say('updates.is_latest'))}"></i>` : ''}
        </div>
        ${_baseRow()}
        <div id="updates-latest" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
          <i class="bi bi-stars text-xl text-primary"></i>
          <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">${esc(say('updates.latest'))}</p><p class="text-xs text-outline">${latestSub}</p></div>
          <span class="font-mono text-base ${s.latest ? 'text-on-surface' : 'text-outline'}">${esc(name(s.latest) || '?')}</span>
        </div>
      </div>
      ${c.on && !c.offline ? `<p class="text-xs text-outline mt-2 px-1"><span id="updates-checked">${esc(c.checked ? checked(c.checked) : say('updates.checked_never'))}</span> ·
        <button class="update-link" data-on-click="Updates.checkNow(this)">${esc(say('updates.check_now'))}</button></p>` : ''}
      <label id="updates-check" class="flex items-start gap-3 bg-surface-low rounded-lg px-4 py-3 mt-3 ${checkOff ? 'opacity-60' : 'cursor-pointer'}">
        <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mt-1" ${c.on && !c.offline ? 'checked' : ''} ${Locked.html(checkOff)}
          data-on-change="Updates.setCheck(this.checked)">
        <span class="flex-1 min-w-0"><span class="block text-sm text-on-surface">${esc(say('updates.tell_me'))}</span>
          <span class="block text-xs text-outline">${esc(checkOff || say('updates.tell_me_about'))}</span></span>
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
      MemoryChart.row();
      return;
    }
    MemoryChart.row(log.memory);
    const at = l => `<span class="text-on-surface-v">${esc(l.at.slice(0, 10) === log.today ? l.at.slice(11) : l.at)}</span>  ${esc(l.text)}`;
    box.innerHTML = `<p class="settings-sub">${esc(say('updates.log'))}</p>
      <div class="bg-surface-low rounded-lg px-4 py-3">
        <p class="text-sm text-on-surface">${esc(say('updates.log_about', { n: log.days }))}</p>
        ${log.lines.length ? `<pre class="font-mono text-xs text-outline whitespace-pre-wrap break-words mt-3">${log.lines.map(at).join('\n')}</pre>` : ''}
        <a class="btn-primary-new mt-3" href="/api/log/file?profile=${encodeURIComponent(WaxProfile.get())}" download><i class="bi bi-download"></i> ${esc(say('updates.log_save'))}</a>
        ${log.debug ? `<p id="debug-is-on" class="text-sm text-on-surface mt-3">${sayHtml(log.debug_update ? 'updates.debug_updates' : 'updates.debug', { file: log.debug, word: 'DEBUG_MCP' }, { word: v => `<code>${v}</code>` })}</p>` : ''}
        <p class="text-xs text-outline mt-3">${esc(say('updates.log_holds'))}</p>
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
    const built = s.image_built ? ` · ${say('updates.base_from', { day: Texts.date(new Date(s.image_built * 1000), 'month_year') })}` : '';
    return `<div id="updates-base" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <i class="bi bi-hdd-stack text-xl text-primary"></i>
        <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">${esc(say('updates.base'))}</p>
          <p class="text-xs text-outline">${esc(say('updates.base_what'))}${esc(built)}</p>
          ${out ? `<p class="text-xs text-amber mt-1">${esc(say('updates.base_out', { version: out }))}</p>`
            : age > OLD_IMAGE ? `<p class="text-xs text-amber mt-1">${esc(say('updates.base_old'))} <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">${esc(say('updates.base_how'))}</a></p>` : ''}</div>
        <span class="font-mono text-base text-on-surface-v">${esc(s.base_name || '?')}</span>
        ${s.base_latest ? `<i class="bi bi-check2 text-success" title="${esc(say('updates.base_latest'))}"></i>` : ''}
      </div>`;
  }

  const STEPS = {
    asked: ['updates.step_asked', 'updates.music_plays'],
    downloading: ['updates.step_downloading', 'updates.music_plays'],
    checking: ['updates.step_checking', 'updates.music_plays'],
    starting: ['updates.step_starting', 'updates.music_stops'],
  };

  /** The steps by hand, in Container Manager or with Docker's commands: a new Base, or a server that cannot update itself. */
  function _byHand() {
    const s = state;
    const image = s.needs_image && /^base-\d{4}\.\d+$/.test(s.needs_base_name) ? s.needs_base_name : s.latest;  // as on Docker Hub
    return `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3">
        ${s.needs_image ? `<p class="text-sm text-on-surface">${esc(s.needs_base_name ? say('updates.needs', { version: name(s.latest), base: s.needs_base_name }) : say('updates.needs_base', { version: name(s.latest) }))}</p>
          <p class="text-xs text-outline">${esc(say('updates.cannot_bring'))}</p>`
          : `<p class="text-sm text-on-surface">${esc(say('updates.by_hand', { version: name(s.latest) }))}</p>`}
        ${_steps(image)}
        <p class="text-xs text-outline mt-2">${esc(say('updates.backed_up_itself'))} <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">${esc(say('updates.guide'))}</a></p></div>`;
  }

  const _bold = v => `<b>${v}</b>`;
  const _mono = v => `<span class="font-mono">${v}</span>`;
  const _whole = v => `<span class="font-mono whitespace-nowrap">${v}</span>`;
  const _steps = image => `<ol class="list-decimal pl-5 mt-1 text-sm text-on-surface-v space-y-0.5">
          <li>${sayHtml('updates.hand_project', { project: say('updates.nas_project'), stop: say('updates.nas_stop') }, { project: _bold, stop: _bold })}</li>
          <li>${sayHtml('updates.hand_yaml', { yaml: say('updates.nas_yaml'), name: 'wax-player:', image }, { yaml: _bold, name: _mono, image: _whole })}</li>
          <li>${sayHtml('updates.hand_save', { save: say('updates.nas_save') }, { save: _bold })}</li></ol>
        <details class="update-docker mt-2 text-sm text-on-surface-v">
          <summary class="text-xs update-link cursor-pointer">${esc(say('updates.docker'))}</summary>
          <p class="text-xs text-outline mt-2">${sayHtml('updates.docker_compose', { image, name: 'wax-player:' }, { image: _whole, name: _mono })}</p>
          <pre class="font-mono text-xs whitespace-pre-wrap break-words mt-1">docker compose pull
docker compose up -d</pre>
          <p class="text-xs text-outline mt-2">${esc(say('updates.docker_run'))}</p>
          <pre class="font-mono text-xs whitespace-pre-wrap break-words mt-1">docker pull eboudrant/wax-player:${esc(image)}
docker stop wax-player
docker rm wax-player</pre></details>`;

  /** A fix of the Docker image: the same steps, and nothing waits for them. */
  function _fixPart() {
    const fix = state.base_fix;
    return fix ? `<div id="updates-base-fix" class="bg-surface-low rounded-lg px-4 py-3 mt-2">
        <p class="text-sm text-on-surface">${esc(say('updates.is_out', { version: fix }))}</p>
        <p class="text-xs text-outline">${esc(say('updates.fix_about'))}</p>
        ${_steps(fix)}
        <p class="text-xs text-outline mt-2"><a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">${esc(say('updates.guide'))}</a></p></div>` : '';
  }

  /** The switch of automatic updates and its hour (server/autoupdate.py), where wax-player can update itself. */
  function _autoPart() {
    const s = state, a = s.auto;
    if (!s.self_update || !s.release) return '';
    const off = !a.available || !s.local;
    const why = say(!a.available ? 'updates.auto_needs_check' : !s.local ? 'updates.auto_only_home' : 'updates.auto_about');
    return `<div id="updates-auto" class="bg-surface-low rounded-lg px-4 py-3 mt-2 ${off ? 'opacity-60' : ''}">
        <label class="flex items-start gap-3 ${off ? '' : 'cursor-pointer'}">
          <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mt-1" ${a.on && a.available ? 'checked' : ''} ${Locked.html(off && why)}
            data-on-change="Updates.setAuto(this.checked)">
          <span class="flex-1 min-w-0"><span class="block text-sm text-on-surface">${esc(say('updates.auto'))}</span>
            <span id="updates-auto-why" class="block text-xs text-outline">${esc(why)}</span></span>
        </label>
        ${a.on && a.available ? `<label class="flex items-center gap-2 text-xs text-outline mt-2 pl-7">${esc(say('updates.auto_after'))}
          <input id="updates-auto-time" type="time" value="${esc(a.time)}" ${off ? 'disabled aria-describedby="updates-auto-why"' : ''} data-on-change="Updates.timeTyped(this)"
                 class="bg-surface border border-outline-v/40 rounded-md text-sm text-on-surface py-1 px-2"></label>` : ''}</div>`;
  }

  /** Today, tomorrow or a date, for the night an update is planned. */
  function _night(t, time) {
    const d = new Date(t * 1000).toDateString(), now = Date.now();
    return d === new Date(now).toDateString() ? say('updates.today', { time }) : d === new Date(now + 86400000).toDateString() ? say('updates.tomorrow', { time })
      : say('updates.on_day', { day: day(t), time });
  }

  /** In a word or two, why this release waits for a click (docs/auto-update.md). */
  const _large = () => (state.large_change === state.latest ? say('updates.large_this') : say('updates.large_between', { version: name(state.large_change) }));

  function _updatePart() {
    const s = state;
    if (!s.release) return '';
    let body;
    if (s.step) {
      const [what, sub] = STEPS[s.step.state] || STEPS.asked;
      body = `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3"><p class="text-sm text-on-surface">${esc(say(what, { version: name(s.step.to) }))}</p>
        <p class="text-xs text-outline">${esc(say(sub))}</p><div class="update-progress"><i></i></div></div>`;
    } else if (!s.newer) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${esc(say(s.latest ? 'updates.this_is_latest' : 'updates.none'))}</p>`;
    } else if (s.can_update && s.local && s.auto.next) {
      body = `<div id="updates-update" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">${esc(say('updates.installs_itself', { version: name(s.latest) }))}</p>
          <p class="text-xs text-outline">${esc(_night(s.auto.next, s.auto.time))}</p></div>
        <div class="flex gap-2"><button class="btn-ghost-new" data-on-click="Updates.notThisOne()">${esc(say('updates.not_this_one'))}</button>
          <button class="btn-primary-new" data-on-click="Updates.confirmUpdate()"><i class="bi bi-download"></i> ${esc(say('updates.update_now'))}</button></div></div>`;
    } else if (s.can_update && s.local) {
      const sub = s.skipped === 'failed' ? say('updates.failed_before', { version: name(s.current) })
        : s.skipped === 'left' ? say('updates.went_back')
        : s.auto.why === 'not' ? say('updates.left_out')
        : s.large_change ? `${_large()} ${say('updates.read_first')} ${say('updates.backup_before')}` : say('updates.stops_at_end');
      body = `<div id="updates-update" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">${esc(say('updates.update_to', { version: name(s.latest) }))}</p>
          <p class="text-xs text-outline">${esc(sub)}</p></div>
        <button class="btn-primary-new" data-on-click="Updates.confirmUpdate()"><i class="bi bi-download"></i> ${esc(say(s.skipped === 'failed' ? 'common.try_again' : 'updates.update'))}</button></div>`;
    } else if (s.can_update) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${esc(say('updates.only_home'))}</p>`;
    } else if (s.trial) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${esc(say('updates.in_two_minutes', { version: name(s.latest), current: name(s.current) }))}</p>`;
    } else if (s.docker) {
      body = _byHand();
    } else {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${esc(say('updates.as_installed', { version: name(s.latest) }))}</p>`;
    }
    const notes = [
      s.data_from && s.newer ? esc(say('updates.newer_data', { version: name(s.data_from) })) : '',
      s.old_task ? sayHtml('updates.old_task', { file: 'wax-update.sh' }, { file: _mono }) : '',
    ].filter(Boolean);
    return `<p class="settings-sub">${esc(say('updates.update_part'))}</p>${body}${_fixPart()}${_backRow()}${notes.map(n => `<p class="update-note text-xs text-outline mt-2 px-1">${n}</p>`).join('')}`;
  }

  function _backRow() {
    const s = state;
    if (!s.can_go_back || !s.local) return '';
    return `<div id="updates-back" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3 mt-2">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">${esc(say('updates.back_to', { version: name(s.previous) }))}</p>
          <p class="text-xs text-outline">${esc(say('updates.back_about'))}</p></div>
        <button class="btn-ghost-new" data-on-click="Updates.confirmBack()"><i class="bi bi-arrow-counterclockwise"></i> ${esc(say('updates.back'))}</button></div>`;
  }

  /** The last update, only when it did not work: why, and its details. One that did is in the App row. */
  function _resultPart() {
    const r = state.result;
    if (!r || !r.at || OK.includes(r.outcome)) return '';
    return `<p class="settings-sub">${esc(say('updates.last'))}</p>
      <div class="update-result">
        <p class="text-sm text-on-surface font-semibold">${esc(_resultTitle(r))}</p>
        <p class="text-xs text-outline">${esc(when(r.at))}</p>
        <p class="text-sm text-on-surface-v mt-1">${esc(r.message)}</p>
        ${r.log && r.log.length ? `<details class="mt-2"><summary class="text-xs text-primary cursor-pointer">${esc(say('updates.show_details'))}</summary>
          <pre class="update-log">${esc(r.log.join('\n'))}</pre></details>` : ''}
      </div>`;
  }

  // ── actions ──

  async function setCheck(on) {
    try {
      await _filesPost('/api/update/settings', { check: on });
      toast(say(on ? 'updates.said_check_on' : 'updates.said_check_off'), 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  async function setAuto(on) {
    try {
      const s = await _filesPost('/api/update/auto', { on: on === true });
      toast(s.auto.on ? say('updates.said_auto_on', { time: s.auto.time }) : say('updates.said_auto_off'), 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  async function notThisOne() {
    const v = state.latest;
    try {
      await _filesPost('/api/update/auto/not', { version: v });
      toast(say('updates.said_waits', { version: name(v) }), 'success');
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
      if (when && s.check.checked) when.textContent = checked(s.check.checked);
    } catch (e) { /* nobody asked: the page keeps what it knows */ }
  }

  /** Ask GitHub now, and say what it answered. */
  async function _ask() {
    try {
      const s = await _filesPost('/api/update/check', {});
      toast(s.check.error ? say('updates.said_no_answer') : s.newer ? say('updates.available', { version: app(s.latest) }) : say('updates.said_latest'), s.check.error ? 'error' : 'success');
      return s;
    } catch (e) {
      toast(String(e.message), 'error');
    }
  }

  async function checkNow(btn) {
    btn.disabled = true;
    btn.textContent = say('updates.checking');
    await _ask();
    render();
  }

  /** From the shortcuts menu: a new version opens Settings > Updates, where it can be installed. */
  async function checkFromMenu() {
    toast(say('updates.said_checking'));
    if ((await _ask())?.newer) location.hash = '#settings/updates';
  }

  function confirmUpdate() {
    const s = state;
    if (!s?.can_update) return;
    _confirm(say('updates.ask', { version: name(s.latest) }), [
      ...(s.large_change ? [`${_large()} ${say('updates.read_first')}`] : []),
      say('updates.ask_downloads', { version: name(s.latest) }),
      say('updates.ask_restarts'),
      say('updates.ask_if_not', { version: name(s.latest), current: name(s.current) }),
    ], _notesLink(say('updates.whats_new_in', { version: name(s.latest) })),
    `<i class="bi bi-download"></i> ${esc(say('updates.update'))}`, '/api/update', s.latest);
  }

  function confirmBack() {
    const s = state;
    if (!s?.can_go_back) return;
    _confirm(say('updates.ask_back', { version: name(s.previous) }), [
      say('updates.ask_back_restarts'),
      say('updates.ask_back_data', { version: name(s.current) }),
      say('updates.ask_back_again', { version: name(s.current) }),
    ], sayHtml('updates.ask_back_backup', { backup: say('updates.the_backup') }, { backup: v => `<a class="update-link" href="#settings/backup" data-dismiss="modal">${v}</a>` }),
    `<i class="bi bi-arrow-counterclockwise"></i> ${esc(say('updates.back'))}`, '/api/update/back', s.previous);
  }

  function _confirm(title, points, foot, button, path, version) {
    $('update-title').textContent = title;
    $('update-body').innerHTML = `
      <ul class="list-disc pl-5 space-y-1 text-on-surface-v">${points.map(p => `<li>${esc(p)}</li>`).join('')}</ul>
      <p class="text-xs text-outline">${foot}</p>
      <div class="flex justify-end gap-2 pt-1">
        <button class="btn-ghost-new" data-dismiss="modal">${esc(say('common.cancel'))}</button>
        <button id="update-go" class="btn-primary-new">${button}</button>
      </div>`;
    AppModal.show('update-modal');
    $('update-go').addEventListener('click', async () => {
      try {
        state = await _filesPost(path, { version, confirm: version });
        asked = Date.now() / 1000;
        AppModal.hide('update-modal');
        Toasts.close('update');  // its Update button is done with
        if (location.hash !== '#settings/updates') toast(say('updates.on_its_way', { version: name(version) }), 'success');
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
        if (!down) toast(say('updates.restarting'), 'info');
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
      toast(say('updates.said_auto_on', { time: state.auto.time }), 'success');
    } catch (e) {
      toast(String(e.message), 'error');
      render();
    }
  }

  return { init, render, seen, setCheck, setAuto, timeTyped, notThisOne, checkNow, checkFromMenu, opened, confirmUpdate, confirmBack, latestNotes, notesOf };
})();

Acts.of('Updates', Updates, 'checkNow confirmBack confirmUpdate latestNotes notThisOne notesOf setAuto setCheck timeTyped');
