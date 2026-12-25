// ─────────────────────────────────────────────────────────────────
//  The install guide's form: the project's file for this NAS, to download or copy (demo/guide.py builds the page).
//  Made from the guide's own example, so the version and the settings are always the guide's. Nothing is sent anywhere.
// ─────────────────────────────────────────────────────────────────

/** A line of a YAML list, quoted when it has something YAML or Compose would read another way (a space, a $). */
function yamlItem(text) {
  const t = text.replaceAll('$', '$$$$');  // "$$" is a plain $ for Compose
  return /^[\w./:=+-]+$/.test(t) ? t : `"${t.replaceAll('\\', '\\\\').replaceAll('"', '\\"')}"`;
}

/** What is wrong with a folder's location, or ''. */
function pathError(path, what) {
  if (!path.startsWith('/')) return `${what}: the location starts with /, for example /volume1/music`;
  if (/[:\n\r\t]/.test(path)) return `${what}: a ":" cannot be used here`;
  if (!/^\/[^/]+\/./.test(path)) return `${what}: the location of a folder, for example /volume1/music`;
  return '';
}

const tidy = path => path.trim().replace(/(.)\/+$/, '$1');

/** The guide's example with these settings, without its remarks. */
function composeFile(example, { music, data, tz }) {
  const lines = example.split('\n').map(l => l.replace(/\s+#.*$/, '')).filter(l => l.trim());
  return lines.map(l => {
    const item = l.match(/^(\s*- )(.*)$/);
    if (!item) return l;
    const value = item[2].startsWith('TZ=') ? `TZ=${tz}`
      : item[2].startsWith('MUSIC_DIR_DISPLAY=') ? `MUSIC_DIR_DISPLAY=${music}`
        : item[2].endsWith(':/music:ro') ? `${music}:/music:ro`
          : item[2].endsWith(':/data') ? `${data}:/data` : item[2];
    return item[1] + yamlItem(value);
  }).join('\n') + '\n';
}

function formError({ music, data, tz }) {
  if (pathError(music, 'Music folder')) return ['music', pathError(music, 'Music folder')];
  if (pathError(data, 'Data folder')) return ['data', pathError(data, 'Data folder')];
  if (data === music || data.startsWith(`${music}/`)) return ['data', 'Data folder: not inside the music folder, which is read-only'];
  if (!/^[A-Za-z_]+(\/[\w+-]+)*$/.test(tz)) return ['tz', 'Time zone: a name such as Europe/Paris'];
  return null;
}

function makeForm(pre) {
  const example = pre.textContent;
  const box = document.createElement('form');
  box.className = 'maker';
  box.innerHTML = `
    <label>Your music folder's location <small>File Station, right-click the folder, Properties, Location</small>
      <input name="music" value="/volume1/music" autocomplete="off" spellcheck="false"></label>
    <label>The data folder's location <small>The folder <code>wax-player-data</code> of step 1, on the volume of your <code>docker</code> folder</small>
      <input name="data" value="/volume1/docker/wax-player-data" autocomplete="off" spellcheck="false"></label>
    <label>Your time zone <small>Of this browser: change it if the NAS is elsewhere</small>
      <input name="tz" autocomplete="off" spellcheck="false"></label>
    <p class="error" role="alert"></p>
    <div class="buttons"><button class="main" type="submit">Download docker-compose.yml</button><button type="button" name="copy">Copy</button></div>`;
  box.elements.tz.value = Intl.DateTimeFormat().resolvedOptions().timeZone || 'Europe/Paris';
  pre.replaceWith(box);
  box.querySelector('.buttons').before(pre);

  const values = () => ({ music: tidy(box.elements.music.value), data: tidy(box.elements.data.value), tz: box.elements.tz.value.trim() });
  const update = () => {
    const wrong = formError(values());
    for (const n of ['music', 'data', 'tz']) box.elements[n].setAttribute('aria-invalid', String(wrong?.[0] === n));
    box.querySelector('.error').textContent = wrong ? wrong[1] : '';
    for (const b of box.querySelectorAll('button')) b.disabled = !!wrong;
    if (!wrong) pre.firstElementChild.textContent = composeFile(example, values());
  };
  box.addEventListener('input', update);
  box.addEventListener('submit', e => {
    e.preventDefault();
    const a = document.createElement('a');
    a.href = URL.createObjectURL(new Blob([pre.textContent], { type: 'application/yaml' }));
    a.download = 'docker-compose.yml';
    a.click();
    setTimeout(() => URL.revokeObjectURL(a.href), 1000);
  });
  box.elements.copy.addEventListener('click', async () => {
    const done = await navigator.clipboard.writeText(pre.textContent).then(() => true, () => false);
    if (!done) getSelection().selectAllChildren(pre);  // no clipboard here: selected, to copy by hand
    box.elements.copy.textContent = done ? 'Copied' : 'Selected: copy it';
    setTimeout(() => { box.elements.copy.textContent = 'Copy'; }, 2500);
  });
  update();
}

if (typeof document !== 'undefined') makeForm(document.querySelector('pre[data-lang="yaml"]'));
if (typeof module !== 'undefined') module.exports = { composeFile, formError, tidy };
