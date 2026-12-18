// ─────────────────────────────────────────────────────────────────
//  UPDATES: new versions (server/updates.py, docs/app-update.md). The card when a release is newer than this one (once a day
//  per browser at most; its x means "not this version"), Settings > Updates, and the update from the page on a NAS: the
//  request, the wait while the NAS's task pulls and restarts, the reload when wax-player answers again, how it went.
// ─────────────────────────────────────────────────────────────────

const Updates = (() => {
  const DISMISSED = 'wp.updateDismissed';  // the version whose card was closed
  const SHOWN = 'wp.updateShown';          // when the card was last shown (once a day)
  const RESULT_SEEN = 'wp.updateResultSeen';  // the last update's result, shown once
  const GUIDE = 'https://github.com/eboudrant/wax-player/blob/main/docs/install-synology.md#4-updating';
  const TASK_GUIDE = 'https://github.com/eboudrant/wax-player/blob/main/docs/install-synology.md#updating-from-wax-players-page-optional';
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
    if (state.pending || state.working) {
      asked = Date.now() / 1000;
      _wait();
    }
  }

  function _card() {
    const s = state;
    if (!s.newer || localStorage.getItem(DISMISSED) === s.latest) return;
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
    if (r.outcome === 'updated' && r.to === state.current) {
      actionToast({ cover: '/static/icon.svg', label: 'Updated', text: `wax-player ${r.to} is running`, sub: 'Your data was backed up first', key: 'update-done', stacked: true,
        actions: [["What's new", 'bi-box-arrow-up-right', () => window.open(state.url && state.latest === r.to ? state.url : `${state.releases}/tag/v${r.to}`, '_blank', 'noopener')]] });
    } else if (r.outcome !== 'updated') {
      const what = r.outcome === 'rolled_back' ? `Back on ${state.current}: ${r.to} did not start` : r.to ? `The update to ${r.to} did not work` : 'An update was refused';
      actionToast({ cover: '/static/icon.svg', label: 'Update', text: what, sub: `Still on ${state.current}. Nothing was lost.`,
        key: 'update-done', stacked: true, actions: [['Details', 'bi-info-circle', () => { location.hash = '#settings/updates'; }]] });
    } else return false;
    return true;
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

  function _taskLine() {
    const t = state.task;
    if (!t.present) return '';
    return `<p class="text-xs text-outline mt-2 px-1"><i class="bi bi-circle-fill text-success text-3xs align-middle"></i> Update task on the NAS: seen ${esc(ago(t.seen))}</p>
      ${t.outdated ? '<p class="text-xs text-amber mt-1 px-1">A newer update script exists: put the new wax-update.sh in the project folder (the guide, Updating).</p>' : ''}`;
  }

  function _updatePart() {
    const s = state;
    if (!s.release) return '';
    let body;
    if (s.pending) {
      body = `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3">
        <div class="flex items-center gap-4"><div class="flex-1 min-w-0"><p class="text-sm text-on-surface">Waiting for the NAS</p>
          <p class="text-xs text-outline">Its update task looks every 5 minutes. You can close this page.</p></div>
          <button class="btn-ghost-new" onclick="Updates.cancel()">Cancel</button></div>
        <div class="update-progress"><i></i></div></div>`;
    } else if (s.working) {
      const what = { pulling: `Downloading ${s.working.to}`, starting: `Starting ${s.working.to}`, rolling_back: `Going back to ${s.working.to}` }[s.working.state] || 'Updating';
      body = `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3"><p class="text-sm text-on-surface">${esc(what)}</p>
        <p class="text-xs text-outline">The music stops for about a minute. This page comes back by itself.</p><div class="update-progress"><i></i></div></div>`;
    } else if (!s.newer) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">${s.latest ? 'This is the latest release.' : 'Nothing to update for now.'}</p>`;
    } else if (s.can_update && s.local) {
      body = `<div id="updates-update" class="flex flex-wrap items-center gap-4 bg-surface-low rounded-lg px-4 py-3">
        <div class="flex-1 min-w-[12rem]"><p class="text-sm text-on-surface">Update to ${esc(s.latest)}</p>
          <p class="text-xs text-outline">The music stops for about a minute. Your data is backed up first.</p></div>
        <button class="btn-primary-new" onclick="Updates.confirmUpdate()"><i class="bi bi-download"></i> Update</button></div>`;
    } else if (s.can_update) {
      body = `<p id="updates-update" class="text-sm text-outline px-1">An update can only be asked for from the local network.</p>`;
    } else if (s.docker) {
      body = `<div id="updates-update" class="bg-surface-low rounded-lg px-4 py-3">
        <p class="text-sm text-on-surface">To update to ${esc(s.latest)}, in Container Manager</p>
        <ol class="list-decimal pl-5 mt-1 text-sm text-on-surface-v space-y-0.5">
          <li><b>Project</b>, open wax-player, <b>Stop</b>.</li>
          <li><b>YAML Configurations</b>: change <span class="font-mono">${esc(s.current)}</span> to <span class="font-mono">${esc(s.latest)}</span>.</li>
          <li><b>Save</b>, Build and start the project.</li></ol>
        <p class="text-xs text-outline mt-2">Your data is backed up by itself at the first start. <a class="update-link" href="${GUIDE}" target="_blank" rel="noopener">The guide</a></p></div>
        <p class="text-xs text-outline mt-2 px-1">To update from this page instead, set up the update task on the NAS once:
          <a class="update-link" href="${TASK_GUIDE}" target="_blank" rel="noopener">how</a>.</p>`;
    } else {
      body = `<p id="updates-update" class="text-sm text-outline px-1">Update to ${esc(s.latest)} the way wax-player was installed.</p>`;
    }
    return `<p class="settings-sub">Update</p>${body}${_taskLine()}`;
  }

  function _resultPart() {
    const r = state.result;
    if (!r || !r.at) return '';
    const ok = r.outcome === 'updated';
    const title = ok ? `From ${r.from} to ${r.to}` : r.to ? `The update to ${r.to} did not work` : 'An update was refused';
    return `<p class="settings-sub">Last update</p>
      <div class="update-result ${ok ? 'update-result-ok' : 'update-result-bad'}">
        <p class="text-sm text-on-surface font-semibold">${esc(title)}</p>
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
    $('update-title').textContent = `Update to ${s.latest}?`;
    $('update-body').innerHTML = `
      <p class="text-on-surface-v">The NAS downloads ${esc(s.latest)} and restarts wax-player.</p>
      <ul class="list-disc pl-5 space-y-1 text-on-surface-v">
        <li>The music stops for about a minute.</li>
        <li>Your data is backed up first.</li>
        <li>If ${esc(s.latest)} does not start, the NAS goes back to ${esc(s.current)} by itself.</li>
      </ul>
      <p class="text-xs text-outline"><a class="update-link" href="${esc(s.url)}" target="_blank" rel="noopener">What's new in ${esc(s.latest)}</a></p>
      <div class="flex justify-end gap-2 pt-1">
        <button class="btn-ghost-new" data-dismiss="modal">Cancel</button>
        <button id="update-go" class="btn-primary-new"><i class="bi bi-download"></i> Update</button>
      </div>`;
    AppModal.show('update-modal');
    $('update-go').addEventListener('click', async () => {
      try {
        state = await _filesPost('/api/update', { version: s.latest, confirm: s.latest });
        asked = Date.now() / 1000;
        AppModal.hide('update-modal');
        Toasts.close('update');  // its Update button is done with
        toast(`Update to ${s.latest} asked for: the NAS takes it within 5 minutes`, 'success');
        render();
        _wait();
      } catch (e) {
        AppModal.hide('update-modal');
        toast(String(e.message), 'error');
      }
    }, { once: true });
  }

  async function cancel() {
    try {
      state = await _filesPost('/api/update/cancel', {});
      toast('Update cancelled');
    } catch (e) {
      toast(String(e.message), 'error');
    }
    render();
  }

  /** While an update is on its way: the page follows it, and reloads once wax-player answers again after a restart. */
  function _wait() {
    clearTimeout(timer);
    const before = state.current, resultAt = state.result?.at || 0;
    const step = async () => {
      try {
        const s = await load();
        const done = s.current !== before || (s.result?.at || 0) > resultAt;
        if (down || (done && s.current !== before)) return location.reload();  // a new server: the page that goes with it
        _summary();
        if (document.querySelector('[data-settings-page="updates"]:not(.hidden)')) render();
        if (done && !s.pending && !s.working) {  // over without a restart: refused, a failed pull, never taken
          if (!_resultCard()) render();
          return;
        }
        if (!s.pending && !s.working && (!asked || Date.now() / 1000 - asked > 40 * 60)) return;  // nothing on its way (any more)
      } catch (e) {
        if (!down) toast('Updating: wax-player is restarting', 'info');
        down = true;
      }
      timer = setTimeout(step, down ? 3000 : 5000);
    };
    timer = setTimeout(step, 3000);
  }

  return { init, render, setCheck, checkNow, confirmUpdate, cancel };
})();
