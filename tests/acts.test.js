// What a button does, written on it as words and read without eval (static/js/acts.js).
const test = require('node:test'), assert = require('node:assert/strict'), fs = require('node:fs'), path = require('node:path');

/** An element with these words, and a press of it. */
function pressed(words, el = {}, type = 'click') {
  const Acts = fresh(), log = [];
  const f = name => (...a) => { log.push([name, ...a]); return `from ${name}`; };
  Acts.add({ go: f('go'), other: f('other') });
  Acts.of('Box', { open: f('Box.open'), shut: f('Box.shut') }, 'open shut');
  const event = { type, stopPropagation: () => log.push(['stopped']), preventDefault: () => log.push(['prevented']) };
  const one = { hasAttribute: name => name === `data-on-${type}`, getAttribute: name => (name === `data-on-${type}` ? words : null), matches: () => true, nodeType: 1,
    addEventListener: (_, run) => { one.run = run; }, dataset: { id: '7' }, value: 'typed', checked: true, ...el };
  globalThis.MutationObserver = class { observe() {} };
  Acts.start(one);
  event.currentTarget = one;
  one.run(event);
  return { log, one, event };
}
function fresh() {
  delete require.cache[require.resolve('../static/js/acts.js')];
  return require('../static/js/acts.js');
}

test('calls with plain values, one after another', () => {
  assert.deepEqual(pressed("go(); other(3, -1.5, 'it\\'s', true, false, null, undefined, [1, [2]], { a: 1, b: { c: 'd' } })").log,
    [['go'], ['other', 3, -1.5, "it's", true, false, null, undefined, [1, [2]], { a: 1, b: { c: 'd' } }]]);
  assert.deepEqual(pressed('event.stopPropagation();event.preventDefault(); go(1);').log, [['stopped'], ['prevented'], ['go', 1]]);
});

test('the element, the event, and what another call gives', () => {
  const { log, one, event } = pressed("Box.open(this, event, this.value, this.checked, this.dataset.id, this.dataset.none, Number('5'), go())");
  assert.deepEqual(log[0], ['go']);
  assert.deepEqual(log[1].slice(1, 9), [one, event, 'typed', true, '7', undefined, 5, 'from go']);
  assert.deepEqual(pressed('Box.shut()').log, [['Box.shut']]);
});

test('an element listens to what a person does, and to nothing else that is written on it', () => {
  const Acts = fresh(), heard = {}, done = [];
  Acts.add({ go: x => done.push(x) });
  const words = Object.fromEntries(['click', 'error', 'toggle', 'load', 'focus', 'animationstart'].map(e => [`data-on-${e}`, `go('${e}')`]));
  const el = { nodeType: 1, matches: () => true, hasAttribute: n => n in words, getAttribute: n => words[n] ?? null,
    addEventListener: (type, f) => { heard[type] = f; } };
  globalThis.MutationObserver = class { observe() {} };
  Acts.start(el);
  assert.deepEqual(Object.keys(heard), ['click']);
  heard.click({ type: 'error', currentTarget: el });
  heard.click({ type: 'click', currentTarget: el });
  assert.deepEqual(done, ['click']);
});

test('nothing else can be said', () => {
  const Acts = fresh();
  Acts.add({ go() {} });
  Acts.of('Box', { open() {}, inside() {} }, 'open');
  assert.throws(() => Acts.of('Box', {}, 'gone'), /no function/);
  assert.throws(() => Acts.of('Box', { text: 'x' }, 'text'), /no function/);
  for (const words of ['go(', 'go)', 'go', 'go() other()', 'go()()', 'go().x', 'x = 1', 'go(1 + 1)', 'a => a', '`x`', '"x"', 'go(1 2)', 'this.click()', 'this.innerHTML', 'go(this.innerHTML)',
    'go(this.parentElement)', 'go(this.ownerDocument.defaultView)', 'go(event.target)', 'event.view()', 'event.stopPropagation', "go('x)", 'go(/x/)', 'go[0]()', 'new Go()', 'go(...[1])', 'if(go())go()', 'go(go)', 'go({ __proto__: 1 })', 'go({ a: { __proto__: null } })', 'go({ \'a\': 1 })', 'go({ "a": 1 })'])
    assert.match(Acts.wrong(words), /not to be read/, words);
  for (const words of ['alert(1)', 'eval("1")'.replaceAll('"', "'"), 'document.write()', 'window.go()', 'go.constructor()', 'go.call(1)', 'go.bind()', 'Box.constructor()', 'Box.open.constructor()',
    'constructor()', '__proto__()', 'Box.__proto__.valueOf()', 'Box.none()', 'toString()', 'Box()', 'Box.inside()', 'go(alert())', 'Number.constructor()', 'go.prototype.constructor()', 'hasOwnProperty()', 'get()', '__proto__.get()'])
    assert.match(Acts.wrong(words), /is not one of the page's acts/, words);
  assert.equal(Acts.wrong("go(); Box.open('x')"), '');
  for (const words of ['go(); alert(1)', 'go(); go(', 'event.preventDefault(); go(alert())']) {
    let done = 0;
    const one = { hasAttribute: name => name === 'data-on-click', getAttribute: () => words, matches: () => true, nodeType: 1, addEventListener: (_, run) => { one.run = run; } };
    Acts.add({ go: () => done++ });
    Acts.start(one);
    assert.throws(() => one.run({ type: 'click', currentTarget: one, preventDefault: () => done++ }), Error, words);
    assert.equal(done, 0, `${words}: nothing of it is done`);
  }
});

// ── the page's own ──

const root = path.join(__dirname, '../static');
const FILES = ['index.html', ...fs.readdirSync(path.join(root, 'js')).filter(f => f !== 'acts.js').map(f => `js/${f}`)];
const source = f => fs.readFileSync(path.join(root, f), 'utf8');

/** From `at` to the sign that ends it, with what stands in ${...} given apart: [the words with 1 in each place, what stood there]. */
function until(text, at, end) {
  let words = '';
  const put = [];
  for (let i = at; i < text.length; i++) {
    if (text[i] === end) return [words, put];
    if (text[i] === '\\') { words += text[i] + text[++i]; continue; }
    if (text[i] !== '$' || text[i + 1] !== '{') { words += text[i]; continue; }
    const from = i + 2;
    i = from;
    for (let depth = 1, quoted = false; depth; i++) {
      if (i >= text.length) throw new Error('no end');
      if (text[i] === "'") quoted = !quoted;
      else if (!quoted) depth += { '{': 1, '}': -1 }[text[i]] || 0;
    }
    i--;
    put.push(text.slice(from, i));
    words += '1';
  }
  throw new Error(`no end: ${text.slice(at, at + 80)}`);
}

/** Every such words of a file: in an attribute, or a string that is nothing but a call, handed on to where the button is drawn. */
function wordsOf(f) {
  const text = source(f), out = [];
  for (const m of text.matchAll(/data-on-[a-z]+="/g)) out.push(until(text, m.index + m[0].length, '"'));
  if (f.endsWith('.js')) for (const m of text.matchAll(/(?<=(?:[(,:?=[>|&+]|return)\s*)(['"`])(?=[A-Za-z_][\w.]*\()/g)) {
    try {
      const [words, put] = until(text, m.index + 1, m[1]);
      if (/^[\w.]+\(.*\)$/.test(words) && !words.includes('\n') && !/^(url|blur|perspective|steps|rgba?|var|calc|min|max|translate[XY3d]*|scale|rotate|matchMedia|repeat|linear-gradient)\(/.test(words)) out.push([words, put]);
    } catch { /* no string */ }
  }
  if (f.endsWith('.js')) for (const one of out) one[0] = one[0].replace(/\\(.)/g, '$1');  // it stands in a string there
  return out.filter(([words]) => words !== '1');  // handed on: found where it is written
}

test('no page and no script of ours has a script in an attribute', () => {
  const { EVENTS } = fresh();
  for (const f of FILES) {
    const text = source(f);
    assert.doesNotMatch(text, /[\s"'`}]on[a-z]+=\\?["']/, `${f}: data-on-click="...", as static/js/acts.js says`);
    assert.doesNotMatch(text, /data-on-[a-z]+='|setAttribute\(['"`]data-on-/, `${f}: in double quotes, on the element: the next test reads it so`);
    assert.doesNotMatch(text, /javascript:|<script(?![^>]*\ssrc=)/, f);
    for (const [, event] of text.matchAll(/data-on-([a-z]+)=/g)) assert.ok(EVENTS.includes(event), `${f}: ${event} is not listened to`);
  }
  for (const page of ['index.html', 'lab/components.html', 'lab/themes.html', 'lab/volume.html']) {
    const ours = [...source(page).matchAll(/<script src="[^"]*\/js\/([a-z-]+)\.js"/g)].map(m => m[1]);
    assert.equal(ours[0], 'acts', `${page}: the other files name what can be called there`);
  }
});

test('every button of the page says what can be read, and every name is given and used', () => {
  const Acts = fresh(), used = new Set(['Number']);
  for (const f of FILES) for (const m of f.endsWith('.js') ? source(f).matchAll(/^Acts\.(add|of)\(([^;]*)\);$/gm) : []) {
    if (m[1] === 'add') Acts.add(Object.fromEntries(m[2].match(/\w+/g).map(n => [n, () => {}])));
    else {
      const [, name, names] = m[2].match(/^'(\w+)', \w+,\s*'([\w ]+)'$/);
      Acts.of(name, Object.fromEntries(names.split(' ').map(n => [n, () => {}])), names);
    }
  }
  let seen = 0;
  for (const f of FILES) for (const [words, put] of wordsOf(f)) {
    seen++;
    assert.equal(Acts.wrong(words), '', `${f}: ${words}`);
    for (const p of put) assert.doesNotMatch(p, /esc\(|JSON/, `${f}: ${words}: what comes from anywhere else goes into data-x, taken by this.dataset.x`);
    for (const [, name] of words.replace(/'[^']*'/g, "''").matchAll(/([A-Za-z_][\w.]*)\(/g)) used.add(name);
  }
  assert.ok(seen > 280, `${seen}`);
  assert.deepEqual(Acts.names().filter(n => !used.has(n)), [], 'given, but no button uses it');
});
