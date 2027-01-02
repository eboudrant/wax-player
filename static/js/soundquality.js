// ─────────────────────────────────────────────────────────────────
//  WHAT FILE PLAYS, between the two times of Now Playing: how good it is, in its color, and its format ("Hi-res FLAC 24/96"). A tap explains it.
//  It says what the file is, never what the device makes of it. Only where the server says that the device gets the file as it is (`as_it_is`
//  in the player's state): an older server does not, and then nothing of it is there. What is not known is not half said: nothing either.
//  Rules of every client: shared/cases/sound-quality.json.
// ─────────────────────────────────────────────────────────────────

const SoundQuality = (() => {
  const LOSSY = { mp3: 'MP3', aac: 'AAC', opus: 'Opus', vorbis: 'Ogg Vorbis' };
  const LOSSLESS = { flac: 'FLAC', alac: 'ALAC' };
  const GRADES = { hires: ['Hi-res', 'more than a CD'], cd: ['CD quality', 'nothing lost'], compressed: ['Compressed', 'MP3, AAC'] };
  const FADES = 180;  // ms

  const $ = id => document.getElementById(id);

  /** { grade: 'hires' | 'cd' | 'compressed', format: 'FLAC 24/96' } of a track as the server describes it; null: not known. */
  function of(t) {
    const codec = String(t?.codec || '').toLowerCase(), rate = Number(t?.sample_rate) || 0, bits = Number(t?.bits) || 0;
    if (!rate) return null;
    const khz = String(Math.round(rate / 10) / 100);
    if (Object.hasOwn(LOSSY, codec)) return { grade: 'compressed', format: `${LOSSY[codec]} ${khz}` };
    const name = (Object.hasOwn(LOSSLESS, codec) && LOSSLESS[codec]) || (/^pcm_[sfu]\d+le$/.test(codec) ? 'WAV' : /^pcm_[sfu]\d+be$/.test(codec) ? 'AIFF' : '');
    if (!name || !bits) return null;
    return { grade: bits > 16 || rate > 48000 ? 'hires' : 'cd', format: `${name} ${bits}/${khz}` };
  }

  let shown = '';   // what stands there, or is about to
  let now = null;   // { grade, format, device, here }
  let fades = 0;

  const words = q => `<span class="npf-grade" data-grade="${q.grade}">${GRADES[q.grade][0]}</span>${q.format ? `<span class="npf-format">${esc(q.format)}</span>` : ''}`;

  /** At every state of the player. */
  function onState(s) {
    const q = s?.as_it_is === true && s.track && !s.external ? of(s.track) : null, r = s?.renderer;
    now = q && { ...q, device: r?.name || '', here: !!r && r.udn === BrowserPlayer.udn };
    // an episode's format stands under its title already
    const html = q ? words(isEpisode(s.track) ? { grade: q.grade } : q) : '';
    if (AppModal.top() === 'quality-info') now ? _explain() : AppModal.hide('quality-info');  // another track, or another device
    const el = $('npf-quality'), before = shown;
    if (now) el.setAttribute('aria-label', `${GRADES[now.grade][0]}, ${now.format}: about the sound`);
    if (html === shown) return;
    shown = html;
    clearTimeout(fades);
    const put = () => {
      el.innerHTML = shown && `<span>${shown}</span>`;
      el.hidden = !shown;
      el.classList.remove('fades');
    };
    if (!before || !motionOk() || !NowPlaying.isOpen()) return put();
    el.classList.add('fades');
    fades = setTimeout(put, FADES);
  }

  function about() {
    if (!now) return;
    _explain();
    AppModal.show('quality-info');
  }

  function _explain() {
    $('quality-head').innerHTML = words(now);
    $('quality-device').textContent = now.here ? 'This browser gets your file as it is.' : now.device ? `${now.device} gets your file as it is.` : '';
    $('quality-colors').innerHTML = Object.entries(GRADES).map(([id, [name, says]]) => `
      <li><span class="quality-dot" data-grade="${id}" aria-hidden="true"></span><span class="flex-1">${name}</span><span class="text-sm text-on-surface-v">${says}</span></li>`).join('');
  }

  return { of, onState, about };
})();

Acts.of('SoundQuality', SoundQuality, 'about');
