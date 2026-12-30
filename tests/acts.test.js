// What a button does, written on it as words and read without eval (static/js/acts.js).
const test = require('node:test'), assert = require('node:assert/strict'), fs = require('node:fs'), path = require('node:path');

/** An element with these words, and a press of it. */
function pressed(words, el = {}, type = 'click') {
  const Acts = fresh(), log = [];
  const f = name => (...a) => { log.push([name, ...a]); return `from ${name}`; };
  Acts.add({ go: f('go'), other: f('other'), Box: { open: f('Box.open'), inner: { deep: f('deep') }, word: 'x' } });
  const event = { type, stopPropagation: () => log.push(['stopped']), preventDefault: () => log.push(['prevented']) };
  const one = { attributes: [{ name: `data-on-${type}` }], getAttribute: name => (name === `data-on-${type}` ? words : null), matches: () => true, nodeType: 1,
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
  const { log, one, event } = pressed("Box.open(this, event, this.value, this.checked, this.dataset.id, this.dataset.none, Number('5'), go(), other)");
  assert.deepEqual(log[0], ['go']);
  assert.deepEqual(log[1].slice(1, 9), [one, event, 'typed', true, '7', undefined, 5, 'from go']);
  assert.equal(typeof log[1][9], 'function');
  assert.deepEqual(pressed('Box.inner.deep()').log, [['deep']]);
});

test('nothing else can be said', () => {
  const Acts = fresh();
  Acts.add({ go() {}, Box: { open() {} } });
  for (const words of ['go(', 'go)', 'go', 'go() other()', 'go()()', 'go().x', 'x = 1', 'go(1 + 1)', 'a => a', '`x`', '"x"', 'go(1 2)', 'this.click()', 'this.innerHTML', 'go(this.innerHTML)',
    'go(this.parentElement)', 'go(this.ownerDocument.defaultView)', 'go(event.target)', 'event.view()', 'event.stopPropagation', "go('x)", 'go(/x/)', 'go[0]()', 'new Go()', 'go(...[1])', 'if(go())go()'])
    assert.match(Acts.wrong(words), /not to be read/, words);
  for (const words of ['alert(1)', 'eval("1")'.replaceAll('"', "'"), 'document.write()', 'window.go()', 'go.constructor()', 'go.call(1)', 'go.bind()', 'Box.constructor()', 'Box.open.constructor()',
    'constructor()', '__proto__()', 'Box.__proto__.valueOf()', 'Box.none()', 'toString()', 'Box()', 'go(alert)', 'Number.constructor()'])
    assert.match(Acts.wrong(words), /is not one of the page's acts/, words);
  assert.equal(Acts.wrong("go(); Box.open('x')"), '');
  assert.throws(() => pressed('go(); alert(1)'), /alert is not one/);
});

test('no page and no script of ours has a script in an attribute', () => {
  const root = path.join(__dirname, '../static'), files = ['index.html', ...fs.readdirSync(path.join(root, 'js')).map(f => `js/${f}`)];
  const { EVENTS } = fresh();
  let seen = 0;
  for (const f of files) {
    if (f === 'js/acts.js') continue;
    const text = fs.readFileSync(path.join(root, f), 'utf8');
    assert.doesNotMatch(text, /[\s"'`}]on[a-z]+=\\?["']/, `${f}: data-on-click="…", as static/js/acts.js says`);
    assert.doesNotMatch(text, /javascript:|<script(?![^>]*\ssrc=)/, f);
    for (const [, event] of text.matchAll(/data-on-([a-z]+)=/g)) { assert.ok(EVENTS.includes(event), `${f}: ${event} is not listened to`); seen++; }
  }
  assert.ok(seen > 250);
  for (const page of ['index.html', 'lab/components.html', 'lab/volume.html']) {
    const ours = [...fs.readFileSync(path.join(root, page), 'utf8').matchAll(/<script src="[^"]*\/js\/([a-z-]+)\.js"/g)].map(m => m[1]);
    assert.equal(ours[0], 'acts', `${page}: the other files name what can be called there`);
  }
});
