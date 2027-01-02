// ─────────────────────────────────────────────────────────────────
//  SERVER MEMORY: how much the server used, over a day up to three months (server-kotlin/shared/memory.md). Settings > Updates, for an
//  admin at home. Closed at first: then only the number of now is there, which /api/log brings. The points are asked for when it is opened
//  or another range is chosen, never by the clock. A server that does not count it says nothing, and there is no chart.
//  The line above the chart says the range's highest and average, or what a point was: under the mouse or a finger, and with the arrow
//  keys a step at a time (an hour of a day, a day of a week or a month, a week of three months), which is what a screen reader hears.
// ─────────────────────────────────────────────────────────────────

const MemoryChart = (() => {
  const RANGES = { day: 3600, week: 86400, month: 86400, quarter: 7 * 86400 };  // the seconds of a step of the arrow keys
  const MB = 1048576;
  let range = 'day';
  let data = null;
  let steps = [];
  let step = -1;  // where the arrow keys are; -1: nowhere, the line says the range
  let asked = 0;

  const $ = id => document.getElementById(id);
  const mb = bytes => say('size.mb', { n: Texts.number(Math.round(bytes / MB)) });
  const at = t => {
    const d = new Date(t * 1000);
    return say('time.day_at', { day: Texts.date(d, 'day'), time: Texts.date(d, 'time') });
  };

  /** The row, still closed. `bytes`: how much it is now; undefined: this server does not count. */
  function row(bytes) {
    const box = $('updates-memory');
    if (!box) return;
    box.classList.toggle('hidden', !bytes);  // "Find a setting" leaves out what is hidden
    if (!bytes) { box.innerHTML = ''; data = null; return; }
    if (box.firstElementChild) { $('memory-now').textContent = mb(bytes); return; }  // open perhaps: it stays so
    box.innerHTML = `<details id="memory-details" class="settings-device bg-surface-low rounded-lg mt-3">
        <summary class="flex items-center gap-4 px-4 py-3">
          <i class="bi bi-memory text-xl text-primary"></i>
          <span class="flex-1 min-w-0 text-sm text-on-surface">${esc(say('updates.memory'))}</span>
          <span id="memory-now" class="text-base text-on-surface tabular-nums whitespace-nowrap">${esc(mb(bytes))}</span>
          <i class="bi bi-chevron-down settings-device-chev"></i>
        </summary>
        <div class="px-4 pb-4">
          <div id="memory-ranges" class="flex flex-wrap gap-2 mb-4">${Object.keys(RANGES).map(r => `<button class="filter-chip" data-range="${r}" data-on-click="MemoryChart.choose('${r}')">${esc(say(`updates.memory_${r}`))}</button>`).join('')}</div>
          <div id="memory-body"></div>
          <p id="memory-status" class="sr-only" role="status"></p>
        </div>
      </details>`;
  }

  /** Runs of points without a hole between them: where nothing was noted, nothing is drawn. */
  function runs(points, every) {
    const out = [];
    for (const p of points) {
      const last = out[out.length - 1];
      if (last && p[0] - last[last.length - 1][0] <= 2.5 * every) last.push(p);
      else out.push([p]);
    }
    return out;
  }

  /** The highest line of the axis, and its lines, from 0. `line`: whether the one at `high` is there: only when it is not far, or it would press the curve down. */
  function axis(points, high) {
    const highest = Math.max(...points.map(p => p[3])), line = highest >= high * 0.75;
    const most = Math.max(line ? high : 0, highest) / MB;
    const size = [10, 20, 50, 100, 200, 500, 1000, 2000, 5000].find(s => most / s <= 5) || 10000;
    const top = Math.ceil((most * 1.05) / size) * size;
    return { line, top: top * MB, ticks: Array.from({ length: top / size + 1 }, (_, i) => i * size * MB) };
  }

  /** The steps of the arrow keys, the oldest first, by this browser's clock: each from `from` to `to`, its highest point (or none), and the starts in it. */
  function stepsOf(d, size) {
    const first = new Date(d.from * 1000);
    first.setMinutes(0, 0, 0);
    if (size >= 86400) first.setHours(0);
    if (size > 86400) first.setDate(first.getDate() - ((first.getDay() + 6) % 7));  // a Monday
    const out = [];
    for (let t = first; t.getTime() / 1000 <= d.now;) {
      const next = new Date(t);
      if (size < 86400) next.setTime(t.getTime() + size * 1000);
      else next.setDate(t.getDate() + size / 86400);  // not by seconds: a day can have 23 or 25 hours
      const from = t.getTime() / 1000, to = next.getTime() / 1000;
      const its = d.points.filter(p => p[0] >= from && p[0] < to);
      out.push({ from, to, top: its.length ? its.reduce((a, b) => (b[3] > a[3] ? b : a)) : null, starts: d.starts.filter(s => s.at >= from && s.at < to) });
      t = next;
    }
    return out;
  }

  function _svg(d, top) {
    const x = t => (((t - d.from) / (d.now - d.from)) * 1000).toFixed(1);
    const y = v => (100 - (v / top) * 100).toFixed(2);
    return runs(d.points, d.every).map(run => {
      const line = run.map(p => `${x(p[0])},${y(p[2])}`);
      if (run.length === 1) line.push(`${(Number(x(run[0][0])) + 2).toFixed(1)},${y(run[0][2])}`);  // one alone is a dot
      const band = d.range === 'day' ? '' : `<polygon class="mem-band" points="${[...run.map(p => `${x(p[0])},${y(p[3])}`), ...run.map(p => `${x(p[0])},${y(p[1])}`).reverse()].join(' ')}"/>`;
      return `${band}<polyline class="mem-line" points="${line.join(' ')}"/>`;
    }).join('');
  }

  /** What a start was: an update, one after a run that did not end by itself, or a plain one. */
  const _started = s => (s.updated ? say('updates.memory_updated', { version: s.updated }) : say(s.clean === false ? 'updates.memory_killed' : 'updates.memory_restarted'));
  const _ofPoint = p => (p[1] === p[3] ? mb(p[2]) : say('updates.memory_between', { mean: mb(p[2]), low: mb(p[1]), high: mb(p[3]) }));
  const _sum = d => say('updates.memory_sum', { high: mb(d.highest), mean: mb(d.mean), low: mb(d.lowest) });
  const _left = (d, t) => Math.max(0, Math.min(100, ((t - d.from) / (d.now - d.from)) * 100));

  function _stepText(s) {
    const a = new Date(s.from * 1000);
    const when = data.range === 'day' ? say('updates.memory_hour', { from: Texts.date(a, 'time'), to: Texts.date(new Date(s.to * 1000), 'time') })
      : data.range === 'quarter' ? say('updates.memory_week_of', { day: Texts.date(a, 'day') }) : Texts.date(a, 'weekday_month');
    return [s.top ? say('updates.memory_step', { when, high: mb(s.top[3]) }) : say('updates.memory_step_none', { when }), ...s.starts.map(_started)].join(' · ');
  }

  function _labels(d) {
    const n = 5, kind = d.range === 'day' ? 'time' : 'day';
    return Array.from({ length: n }, (_, i) => {
      const part = (i + 0.5) / n;
      return `<span style="left:${part * 100}%">${esc(Texts.date(new Date((d.from + part * (d.now - d.from)) * 1000), kind))}</span>`;
    }).join('');
  }

  /** The lines where the server started, and the words of an update, but for one that would touch the next one's. */
  function _starts(d) {
    let free = 101;
    return [...d.starts].reverse().map(s => {
      const left = _left(d, s.at), words = s.updated && free - left > 24;
      if (words) free = left;
      const side = left > 76 ? 'right:4px' : 'left:4px';
      return `<div class="mem-start ${s.clean === false ? 'mem-killed' : ''}" style="left:${left}%">${words ? `<span style="${side}">${esc(_started(s))}</span>` : ''}</div>`;
    }).join('');
  }

  /** What a screen reader is told by itself: how a range was loaded. Never what the arrow keys, a finger or the mouse do. */
  const _tell = words => { if ($('memory-status')) $('memory-status').textContent = words; };

  /** The range in words: its sum, and how often the server started. */
  function _whole(d) {
    const last = d.starts[d.starts.length - 1];
    return last ? `${_sum(d)}. ${say('updates.memory_starts', { n: d.starts.length, last: _started(last) })}` : _sum(d);
  }

  function _draw() {
    const box = $('memory-body'), d = data;
    if (!box) return;
    step = -1;
    _tell(d.points.length ? _whole(d) : say('updates.memory_none'));
    if (!d.points.length) {
      steps = [];
      box.innerHTML = `<p class="text-sm text-outline">${esc(say('updates.memory_none'))}</p>`;
      return;
    }
    steps = stepsOf(d, RANGES[d.range]);
    const { line, top, ticks } = axis(d.points, d.high);
    const grid = ticks.map(v => `<div class="tl-grid" style="bottom:${(v / top) * 100}%"><span>${v === top ? esc(mb(v)) : v ? esc(Texts.number(v / MB)) : '0'}</span></div>`).join('');
    const bad = d.starts.filter(s => s.clean === false).slice(-3).reverse();
    box.innerHTML = `<p id="memory-says" class="mem-says text-sm text-on-surface tabular-nums">${esc(_sum(d))}</p>
      <div id="memory-chart" class="tl-chart mem-chart" tabindex="0" role="slider" aria-orientation="horizontal" aria-label="${esc(say('updates.memory'))}"
        aria-valuemin="1" aria-valuemax="${steps.length}" aria-valuenow="${steps.length}" aria-valuetext="${esc(_whole(d))}">
        <div aria-hidden="true">${grid}${line ? `<div class="mem-high" style="bottom:${(d.high / top) * 100}%"></div>` : ''}${_starts(d)}
          <svg viewBox="0 0 1000 100" preserveAspectRatio="none">${_svg(d, top)}</svg><div id="memory-at" class="mem-at hidden"></div></div>
      </div>
      <div class="tl-x" aria-hidden="true">${_labels(d)}</div>
      ${bad.map(s => `<p class="text-xs text-amber">${esc(say('updates.memory_killed_at', { when: at(s.at) }))}</p>`).join('')}
      <p class="text-xs text-outline mt-1">${esc([...(line ? [say('updates.memory_high', { high: mb(d.high) })] : []), say('updates.memory_holds')].join(' '))}</p>`;
    const chart = $('memory-chart');
    chart.addEventListener('pointermove', _point);
    chart.addEventListener('pointerdown', _point);
    chart.addEventListener('pointerleave', e => { if (e.pointerType !== 'touch') _show(); });  // under a finger it stays, until a tap elsewhere
    chart.addEventListener('keydown', _key);
    chart.addEventListener('blur', () => _show());
  }

  /** The line above, and the mark in the chart. Without words: the whole range. */
  function _show(words = '', t = null) {
    if (!$('memory-says')) return;
    if (!words) {
      step = -1;
      $('memory-chart').setAttribute('aria-valuenow', steps.length);
      $('memory-chart').setAttribute('aria-valuetext', _whole(data));
    }
    $('memory-says').textContent = words || _sum(data);
    $('memory-at').classList.toggle('hidden', t === null);
    if (t !== null) $('memory-at').style.left = `${_left(data, t)}%`;
  }

  /** What it was where the finger or the mouse is. */
  function _point(e) {
    const r = $('memory-chart').getBoundingClientRect(), d = data, near = (d.now - d.from) / 60;
    const t = d.from + ((e.clientX - r.left) / r.width) * (d.now - d.from);
    const p = d.points.reduce((a, b) => (Math.abs(b[0] - t) < Math.abs(a[0] - t) ? b : a));
    step = -1;
    if (Math.abs(p[0] - t) > Math.max(2.5 * d.every, near)) { _show(say('updates.memory_step_none', { when: at(Math.round(t)) }), t); return; }
    const start = d.starts.filter(s => Math.abs(s.at - p[0]) <= near).pop();
    _show([say('updates.memory_point', { when: at(p[0]), size: _ofPoint(p) }), ...(start ? [_started(start)] : [])].join(' · '), p[0]);
  }

  function _key(e) {
    const last = steps.length - 1, now = step < 0 ? last + 1 : step;
    const to = { ArrowLeft: now - 1, ArrowDown: now - 1, ArrowRight: now + 1, ArrowUp: now + 1, Home: 0, End: last }[e.key];
    if (e.key === 'Escape' && step >= 0) { e.preventDefault(); e.stopPropagation(); _show(); return; }
    if (to === undefined || e.ctrlKey || e.metaKey || e.altKey) return;
    e.preventDefault();
    e.stopPropagation();
    const s = Math.max(0, Math.min(last, to)), words = _stepText(steps[s]);
    _show(words, steps[s].top ? steps[s].top[0] : (steps[s].from + steps[s].to) / 2);
    step = s;
    $('memory-chart').setAttribute('aria-valuenow', s + 1);
    $('memory-chart').setAttribute('aria-valuetext', words);
  }

  async function _load() {
    const mine = ++asked, box = $('memory-body');
    if (!box) return;
    for (const b of $('memory-ranges').children) {
      b.classList.toggle('active', b.dataset.range === range);
      b.setAttribute('aria-pressed', b.dataset.range === range);
    }
    const again = box.contains(document.activeElement);  // "Try again", which goes: the focus must not go with it
    if (!box.firstElementChild) box.innerHTML = `<p class="text-sm text-outline">${esc(say('updates.memory_loading'))}</p>`;
    _tell(say('updates.memory_loading'));
    try {
      const got = await apiGet(`/api/log/memory?range=${range}`);
      if (mine !== asked) return;  // another range was chosen meanwhile
      data = got;
    } catch {
      if (mine !== asked || !$('memory-body')) return;
      $('memory-body').innerHTML = `<p class="text-sm text-danger">${esc(say('updates.memory_failed'))}</p>
        <button class="btn-ghost-new mt-3" data-on-click="MemoryChart.choose('${range}')">${esc(say('updates.memory_again'))}</button>`;
      _tell(say('updates.memory_failed'));
      if (again) $('memory-body').querySelector('button').focus();
      return;
    }
    if (data.bytes) $('memory-now').textContent = mb(data.bytes);
    _draw();
    if (again) ($('memory-chart') || $('memory-ranges').querySelector('.active')).focus();
  }

  function choose(r) {
    if (!(r in RANGES)) return;
    range = r;
    _load();
  }

  document.addEventListener('toggle', e => { if (e.target.id === 'memory-details' && e.target.open) _load(); }, true);

  document.addEventListener('pointerdown', e => { if ($('memory-chart') && !$('memory-chart').contains(e.target)) _show(); });

  return { row, choose, runs, axis, stepsOf };
})();

Acts.of('MemoryChart', MemoryChart, 'choose');
if (typeof module !== 'undefined') module.exports = { MemoryChart };
