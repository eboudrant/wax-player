// ─────────────────────────────────────────────────────────────────
//  UPDATES: new versions (server/updates.py, docs/app-update.md, docs/self-update.md). The card when a release is newer than this
//  one (once a day per browser at most; its x means "not this version"), Settings > Updates, and the update from the page in the
//  Docker image: the request, the wait while the launcher downloads it and starts it, the reload when wax-player answers again,
//  how it went, and going back to the version before.
// ─────────────────────────────────────────────────────────────────

const Updates = (() => {
  const DISMISSED = 'wp.updateDismissed';  // the version whose card was closed
  const SHOWN = 'wp.updateShown';          // when the card was last shown (once a day)
  const RESULT_SEEN = 'wp.updateResultSeen';  // the last update's result, shown once
  const GUIDE = 'https://github.com/eboudrant/wax-player/blob/main/docs/install-synology.md#4-updating';
  const OLD_IMAGE = 365 * 86400;  // seconds: then a new image is suggested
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

  async function load() {
    state = await apiGet('/api/update');
    return state;
  }

  /** At start: the result of an update that just happened, the card, and the wait when one is on its way. */
  async function init() {
    try { await load(); } catch (e) { return; }
    _summary();
    if (!_resultCard()) _card();
    if (state.step) {
      asked = Date.now() / 1000;
      _wait();
    }
  }

  function _card() {
    const s = state;
    if (!s.newer || s.skipped || s.step || localStorage.getItem(DISMISSED) === s.latest) return;
    if (Date.now() - Number(localStorage.getItem(SHOWN) || 0) < 20 * 3600 * 1000) return;
    localStorage.setItem(SHOWN, String(Date.now()));
    const actions = [["What's new", 'bi-box-arrow-up-right', () => window.open(s.url, '_blank', 'noopener')]];
    actions.push(s.can_update && s.local ? ['Update', 'bi-download', confirmUpdate] : ['How to update', 'bi-info-circle', () => { location.hash = '#settings/updates'; }]);
    actionToast({
      key: 'update', cover: '/static/icon.svg', label: 'New version', text: `wax-player ${s.latest} is available`, sub: `You have ${s.current}`,
      actions, stacked: true, onDismiss: () => localStorage.setItem(DISMISSED, s.latest),
    });
  }

  /** How the last update went, once per browser, within a week: true when a card was shown. */
  function _resultCard() {
    const r = state.result;
    if (!r || !r.at || Number(localStorage.getItem(RESULT_SEEN) || 0) >= r.at || Date.now() / 1000 - r.at > 7 * 86400) return false;
    localStorage.setItem(RESULT_SEEN, String(r.at));
    const ok = OK.includes(r.outcome);
    if (ok && r.to !== state.current) return false;
    const notes = () => window.open(`${state.releases}/tag/v${r.to}`, '_blank', 'noopener');
    const details = ['Details', 'bi-info-circle', () => { location.hash = '#settings/updates'; }];
    const [label, text, sub] = r.outcome === 'updated' ? ['Updated', `wax-player ${r.to} is running`, 'Your data was backed up first']
      : r.outcome === 'went_back' ? ['Back', `wax-player ${r.to} is running again`, 'Your data stays as it was']
      : ['Update', _resultTitle(r), `${state.current} is running. Nothing was lost.`];
    actionToast({ cover: '/static/icon.svg', label, text, sub, key: 'update-done', stacked: true,
      actions: [r.outcome === 'updated' ? ["What's new", 'bi-box-arrow-up-right', notes] : details] });
    return true;
  }

  const OK = ['updated', 'went_back'];

  function _resultTitle(r) {
    if (r.outcome === 'updated') return `From ${r.from} to ${r.to}`;
    if (r.outcome === 'went_back') return `Back from ${r.from} to ${r.to}`;
    if (r.outcome === 'rolled_back') return `${r.to} did not start`;
    if (r.outcome === 'repaired') return `Files of ${r.from} were damaged`;
    return `${r.to} was not installed`;
  }

  // ── Settings > Updates ──

  function _summary() {
    const s = state;
    if (!s) return;
    const text = s.newer ? `${s.current} · ${s.latest} available`
      : s.release && s.latest && s.latest === s.current ? `${s.current} · up to date`
      : s.check.offline || !s.check.on ? `${s.current} · not checked` : s.current;
    SettingsNav.summary('updates', text, s.newer ? `<span class="settings-badge settings-badge-new">${esc(s.latest)}</span>` : '');
  }

  async function render() {
    const box = $('updates-settings');
    try {
      await load();
    } catch (e) {
      if (box) box.innerHTML = `<p class="text-sm text-danger">${esc(failureText(e))}</p>`;
      return;
    }
    _summary();
    if (!box) return;
    const s = state, c = s.check;
    const running = s.release ? `since ${day(s.started)}`
      : s.current.startsWith('main') ? 'the main image: it changes with every merge' : 'from a checkout: update it with git pull';
    const latestSub = s.latest ? `${s.published ? `${day(s.published)} · ` : ''}<a class="update-link" href="${esc(s.url)}" target="_blank" rel="noopener">What's new</a>`
      : c.offline ? 'offline mode' : !c.on ? 'not checked' : c.error ? 'GitHub did not answer, tried again later' : 'not checked yet';
    const checkOff = c.offline ? 'Offline mode: wax-player does not go online.' : c.locked ? 'Off for this server (UPDATE_CHECK=0).' : '';
    box.innerHTML = `
      <p class="settings-sub">Version</p>
      <div class="space-y-2">
        <div id="updates-version" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
          <i class="bi bi-box-seam text-xl text-primary"></i>
          <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">Running</p><p class="text-xs text-outline">${esc(running)}</p></div>
          <span class="font-mono text-base text-on-surface">${esc(s.current)}</span>
          ${s.release && s.latest && !s.newer ? '<i class="bi bi-check2 text-success" title="The latest release"></i>' : ''}
        </div>
        ${_imageRow()}
        <div id="updates-latest" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
          <i class="bi bi-stars text-xl text-primary"></i>
          <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">Latest release</p><p class="text-xs text-outline">${latestSub}</p></div>
          <span class="font-mono text-base ${s.latest ? 'text-on-surface' : 'text-outline'}">${esc(s.latest || '?')}</span>
        </div>
      </div>
      ${c.on && !c.offline ? `<p class="text-xs text-outline mt-2 px-1">${c.checked ? `Checked ${ago(c.checked)}` : 'Not checked yet'} ·
        <button class="update-link" onclick="Updates.checkNow(this)">Check now</button></p>` : ''}
      <label id="updates-check" class="flex items-start gap-3 bg-surface-low rounded-lg px-4 py-3 mt-3 ${checkOff ? 'opacity-60' : 'cursor-pointer'}">
        <input type="checkbox" class="rounded bg-surface border-outline-v text-primary focus:ring-0 mt-1" ${c.on && !c.offline ? 'checked' : ''} ${checkOff ? 'disabled' : ''}
          onchange="Updates.setCheck(this.checked)">
        <span class="flex-1 min-w-0"><span class="block text-sm text-on-surface">Tell me about new versions</span>
          <span class="block text-xs text-outline">${esc(checkOff || 'Asks GitHub once a day which version is the latest. Nothing about you or your music is sent.')}</span></span>
      </label>
      ${_updatePart()}
      ${_resultPart()}`;
  }

  /** The Docker image around the code: its number is the one in the project's file. */
  function _imageRow() {
    const s = state;
    if (!s.self_update) return '';
    const age = s.image_built ? Date.now() / 1000 - s.image_built : 0;
    const built = s.image_built ? ` · from ${new Date(s.image_built * 1000).toLocaleDateString(undefined, { month: 'short', year: 'numeric' })}` : '';
    return `<div id="updates-image" class="flex items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <i class="bi bi-hdd-stack text-xl text-primary"></i>
        <div class="flex-1 min-w-0"><p class="text-sm text-on-surface">Docker image</p>
          <p class="text-xs text-outline">Python and ffmpeg${esc(built)} · the number in the project's file</p>
          ${age > OLD_IMAGE ? `<p class="text-xs text-amber mt-1">More than a year old. A new one brings their fixes: change that number to ${esc(s.latest || s.current)}. <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">How</a></p>` : ''}</div>
        <span class="font-mono text-base text-on-surface-v">${esc(s.image)}</span>
      </div>`;
  }

  const STEPS = {
    asked: ['Getting ready', 'The music keeps playing.'],
    downloading: ['Downloading', 'The music keeps playing.'],
    checking: ['Checking', 'The music keeps playing.'],
    starting: ['Starting', 'The music stops for a moment. This page comes back by itself.'],
  };

  /** The three steps in Container Manager: a new image, or a server that cannot update itself. */
  function _byHand() {
    const s = state, number = s.image || s.current;
    return `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3">
        ${s.needs_image ? `<p class="text-sm text-on-surface">${esc(s.latest)} needs a new image</p>
          <p class="text-xs text-outline">It cannot be done from this page. In Container Manager:</p>`
          : `<p class="text-sm text-on-surface">To update to ${esc(s.latest)}, in Container Manager</p>`}
        <ol class="list-decimal pl-5 mt-1 text-sm text-on-surface-v space-y-0.5">
          <li><b>Project</b>, open wax-player, <b>Stop</b>.</li>
          <li><b>YAML Configurations</b>: change <span class="font-mono">${esc(number)}</span> to <span class="font-mono">${esc(s.latest)}</span>.</li>
          <li><b>Save</b>, Build and start the project.</li></ol>
        <p class="text-xs text-outline mt-2">Your data is backed up by itself at the first start. <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">The guide</a></p></div>`;
  }

  function _updatePart() {
    const s = state;
    if (!s.release) return '';
    let body;
    if (s.step) {
      const [what, sub] = STEPS[s.step.state] || STEPS.asked;
      body = `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3"><p class="text-sm text-on-surface">${esc(`${what} ${s.step.to}`)}</p>
        <p class="text-xs text-outline">${sub}</p><div class="update-progress"><i></i></div></div>`;
    } else if (!s.newer) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${s.latest ? 'This is the latest release.' : 'Nothing to update for now.'}</p>`;
    } else if (s.can_update && s.local) {
      const sub = s.skipped === 'failed' ? `It did not start last time. If it fails again, ${s.current} comes back by itself.`
        : s.skipped === 'left' ? 'You went back from it.' : 'The music stops for a moment at the end. Your data is backed up first.';
      body = `<div id="updates-update" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">Update to ${esc(s.latest)}</p>
          <p class="text-xs text-outline">${esc(sub)}</p></div>
        <button class="btn-primary-new" onclick="Updates.confirmUpdate()"><i class="bi bi-download"></i> ${s.skipped === 'failed' ? 'Try again' : 'Update'}</button></div>`;
    } else if (s.can_update) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">An update can only be asked for from the local network.</p>`;
    } else if (s.trial) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${esc(s.latest)} can be installed in two minutes, once ${esc(s.current)} has proved that it runs.</p>`;
    } else if (s.docker) {
      body = _byHand();
    } else {
      body = `<p id="updates-update" class="text-sm text-outline px-1">Update to ${esc(s.latest)} the way wax-player was installed.</p>`;
    }
    const notes = [
      s.data_from && s.newer ? `Your data was last used with ${s.data_from}, a newer version than this one.` : '',
      s.old_task ? 'The update task in the NAS\'s Task Scheduler is no longer needed: you can delete it, and <span class="font-mono">wax-update.sh</span>.' : '',
    ].filter(Boolean);
    return `<p class="settings-sub">Update</p>${body}${_backRow()}${notes.map(n => `<p class="update-note text-xs text-outline mt-2 px-1">${n}</p>`).join('')}`;
  }

  function _backRow() {
    const s = state;
    if (!s.can_go_back || !s.local) return '';
    return `<div id="updates-back" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3 mt-2">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">Go back to ${esc(s.previous)}</p>
          <p class="text-xs text-outline">The version before this one is kept.</p></div>
        <button class="btn-ghost-new" onclick="Updates.confirmBack()"><i class="bi bi-arrow-counterclockwise"></i> Go back</button></div>`;
  }

  function _resultPart() {
    const r = state.result;
    if (!r || !r.at) return '';
    const ok = OK.includes(r.outcome);
    return `<p class="settings-sub">Last update</p>
      <div class="update-result ${ok ? 'update-result-ok' : 'update-result-bad'}">
        <p class="text-sm text-on-surface font-semibold">${esc(_resultTitle(r))}</p>
        <p class="text-xs text-outline">${esc(when(r.at))}${ok ? ' · it worked' : ''}</p>
        ${ok ? '' : `<p class="text-sm text-on-surface-v mt-1">${esc(r.message)}</p>`}
        ${r.log && r.log.length ? `<details class="mt-2"><summary class="text-xs text-primary cursor-pointer">Show details</summary>
          <pre class="update-log">${esc(r.log.join('\n'))}</pre></details>` : ''}
      </div>`;
  }

  // ── actions ──

  async function setCheck(on) {
    try {
      await _filesPost('/api/update/settings', { check: on });
      toast(on ? 'wax-player tells you about new versions' : 'No more checks for new versions', 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  async function checkNow(btn) {
    btn.disabled = true;
    btn.textContent = 'Checking…';
    try {
      const s = await _filesPost('/api/update/check', {});
      toast(s.check.error ? 'GitHub did not answer: try again later' : s.newer ? `wax-player ${s.latest} is available` : 'This is the latest release', s.check.error ? 'error' : 'success');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  function confirmUpdate() {
    const s = state;
    if (!s?.can_update) return;
    _confirm(`Update to ${s.latest}?`, [
      `${s.latest} is downloaded and checked while the music plays.`,
      'Then wax-player restarts: the music stops for a moment. Your data is backed up first.',
      `If ${s.latest} does not start, ${s.current} comes back by itself.`,
    ], `<a class="update-link" href="${esc(s.url)}" target="_blank" rel="noopener">What's new in ${esc(s.latest)}</a>`,
    '<i class="bi bi-download"></i> Update', '/api/update', s.latest);
  }

  function confirmBack() {
    const s = state;
    if (!s?.can_go_back) return;
    _confirm(`Go back to ${s.previous}?`, [
      'wax-player restarts: the music stops for a moment.',
      `Your data stays as ${s.current} left it. What you played and liked since is kept.`,
      `You can update to ${s.current} again later.`,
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
        if (location.hash !== '#settings/updates') toast(`${version} is on its way: the music plays until it is ready`, 'success');
        render();
        _wait();
      } catch (e) {
        AppModal.hide('update-modal');
        toast(String(e.message), 'error');
      }
    }, { once: true });
  }

  /** While an update is on its way: the page follows it, and reloads once wax-player answers again after a restart. */
  function _wait() {
    clearTimeout(timer);
    const before = state.current, resultAt = state.result?.at || 0;
    let shown = state.step?.state;
    const step = async () => {
      try {
        const s = await load();
        const done = s.current !== before || (s.result?.at || 0) > resultAt;
        if (down || (done && s.current !== before)) return location.reload();  // a new server: the page that goes with it
        _summary();
        if (s.step?.state !== shown && document.querySelector('[data-settings-page="updates"]:not(.hidden)')) render();
        shown = s.step?.state;
        if (done && !s.step) {  // over without a restart: nothing was changed
          if (!_resultCard()) render();
          return;
        }
        if (!s.step && (!asked || Date.now() / 1000 - asked > 60)) return;  // nothing on its way (any more)
      } catch (e) {
        if (!down) toast('Updating: wax-player is restarting', 'info');
        down = true;
      }
      timer = setTimeout(step, 2000);
    };
    timer = setTimeout(step, 1000);
  }

  return { init, render, setCheck, checkNow, confirmUpdate, confirmBack };
})();
