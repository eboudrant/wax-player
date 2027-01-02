// ─────────────────────────────────────────────────────────────────
//  WHAT'S NEW: the release notes people read (server/releasenotes.py, docs/release-notes.md): the window that tells one release or
//  several, from the cards and Settings > Updates (updates.js), and the list of past releases there. "Show me" leads to the setting or the
//  page an entry is about, for a version that is installed. The text is plain text, whatever it holds.
// ─────────────────────────────────────────────────────────────────

const ReleaseNotes = (() => {
  let releases = [];  // newest first

  const $ = id => document.getElementById(id);
  const day = date => Texts.date(new Date(`${date}T12:00:00`), 'day_month_year');
  const order = v => v.split('.').reduce((n, x) => n * 1000 + Number(x), 0);
  const isNumber = v => /^\d{1,3}\.\d{1,3}\.\d{1,3}$/.test(v || '');

  /** Never an obstacle: without an answer, there is nothing to tell. */
  async function load() {
    try {
      releases = (await apiGet('/api/update/notes')).releases || [];
    } catch (e) {
      releases = [];
    }
  }

  const waiting = () => releases.filter(r => !r.installed);
  const only = version => releases.filter(r => r.version === version);
  /** After a version, up to another: what somebody who skipped a few has not read. */
  const since = (from, to) => (isNumber(from) && isNumber(to) ? releases.filter(r => r.installed && order(r.version) > order(from) && order(r.version) <= order(to)) : []);

  /** In a line, for a card: "Calmer VU meters, and 2 more". */
  function headline(list) {
    const titles = list.flatMap(r => r.items.map(i => i.title));
    const more = titles.length - 1 + list.reduce((n, r) => n + r.also.length, 0);
    return !titles.length ? '' : more ? say('notes.and_more', { title: titles[0], n: more }) : titles[0];
  }

  function _html(r) {
    const item = i => `<div class="notes-item"><h4>${esc(i.title)}</h4>${i.text ? `<p>${esc(i.text)}</p>` : ''}
      ${i.show && r.installed ? `<button type="button" class="notes-show" data-show="${esc(i.show)}">${esc(say('notes.show'))} <i class="bi bi-arrow-right-short"></i></button>` : ''}</div>`;
    return `${r.items.map(item).join('')}
      ${r.also.length ? `<div class="notes-also"><b>${esc(say('notes.also'))}</b><ul>${r.also.map(a => `<li>${esc(a.text)}</li>`).join('')}</ul></div>` : ''}
      ${r.soon ? `<p class="notes-also"><b>${esc(say('notes.soon'))}</b><br>${esc(r.soon)}</p>` : ''}`;
  }

  /** The window. `button`: [html, what it does] beside the link to GitHub, once the window has closed. */
  function open(list, { github, button }) {
    if (!list.length) return;
    const [first] = list, one = list.length === 1;
    $('notes-title').textContent = say('updates.whats_new_in', { version: first.name });
    $('notes-date').textContent = one ? day(first.date) : say('notes.before', { n: list.length - 1 });
    $('notes-body').innerHTML = one ? _html(first) : list.map(r => `<h3 class="notes-version">${esc(r.name)}<span>${esc(day(r.date))}</span></h3>${_html(r)}`).join('');
    $('notes-body').scrollTop = 0;
    $('notes-foot').innerHTML = `<a class="text-xs text-outline hover:text-primary flex-1 min-w-0" href="${esc(github)}" target="_blank" rel="noopener">${esc(say('notes.every_change'))} <i class="bi bi-box-arrow-up-right"></i></a>
      ${button ? `<button class="btn-ghost-new" data-dismiss="modal">${esc(say('common.not_now'))}</button><button id="notes-go" class="btn-primary-new">${button[0]}</button>`
        : `<button class="btn-primary-new" data-dismiss="modal">${esc(say('common.close'))}</button>`}`;
    if (button) $('notes-go').addEventListener('click', () => _leave(button[1]), { once: true });
    $('notes-body').querySelectorAll('[data-show]').forEach(b => b.addEventListener('click', () => _leave(() => SettingsNav.reveal(b.dataset.show))));
    AppModal.show('notes-modal');
  }

  /** Closes the window, then goes on: a closing window puts the page back where it was scrolled to. */
  function _leave(then) {
    $('notes-modal').addEventListener('modal:hidden', then, { once: true });
    AppModal.hide('notes-modal');
  }

  /** Settings > Updates: a line for this version and for the one before it (server/releasenotes.py SHOWN), then GitHub's page of them all. */
  function list(github) {
    const past = releases.filter(r => r.installed);
    if (!past.length) return '';
    const row = r => `<button type="button" class="settings-cat" data-version="${esc(r.version)}" data-on-click="Updates.notesOf(this.dataset.version)">
        <span class="settings-cat-text"><span class="settings-cat-name">${esc(r.name)} <span class="text-xs text-outline font-normal">${esc(day(r.date))}</span></span>
          <span class="settings-cat-sum">${esc(r.items.map(i => i.title).join(' · ') || r.also[0]?.text || '')}</span></span>
        <i class="bi bi-chevron-right settings-chev"></i></button>`;
    return `<div id="updates-notes"><p class="settings-sub">${esc(say('notes.title'))}</p>${past.map(row).join('')}
      <p class="text-xs text-outline px-1">${sayHtml('notes.older', { older: say('notes.older_releases') }, { older: v => `<a class="update-link" href="${esc(github)}" target="_blank" rel="noopener">${v}</a>` })}</p></div>`;
  }

  return { load, waiting, only, since, headline, open, list };
})();
