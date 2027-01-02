// What the page says, by key (static/js/texts.js, static/texts/): run with `node --test tests/texts.test.js` (CI: JavaScript job).
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const STATIC = path.join(__dirname, '../static');
const read = name => fs.readFileSync(path.join(STATIC, name), 'utf8');
const LANGUAGES = fs.readdirSync(path.join(STATIC, 'texts')).map(f => path.basename(f, '.js'));
const SCRIPTS = fs.readdirSync(path.join(STATIC, 'js')).filter(f => f !== 'texts.js').map(f => [f, read(`js/${f}`)]);

/** A page with the texts, in the language that is asked for; `seen`: each add() of a language's file. */
function page(language = 'en') {
  const esc = s => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
  const box = { esc, document: { documentElement: {} }, location: { search: '' }, URLSearchParams, Intl, seen: {} };
  vm.createContext(box);
  vm.runInContext(`${read('js/texts.js')};Object.assign(globalThis, { Texts, say, sayHtml });`, box);
  const { add } = box.Texts;
  box.Texts.add = (name, texts) => { box.seen[name] = texts; add(name, texts); };
  for (const name of LANGUAGES) vm.runInContext(read(`texts/${name}.js`), box);
  box.Texts.use(language);
  return box;
}

const all = page().seen;
const formsOf = text => (typeof text === 'object' ? { ...text } : { other: text });
const valuesIn = text => [...new Set(Object.values(formsOf(text)).flatMap(t => t.match(/\{\w+\}/g) || []))].sort();

test('each file adds its own language', () => assert.deepEqual(Object.keys(all).sort(), [...LANGUAGES].sort()));

for (const name of LANGUAGES) test(`${name}: every text, the same values, every form of its plurals`, () => {
  assert.deepEqual(Object.keys(all[name]).sort(), Object.keys(all.en).sort());
  const forms = new Intl.PluralRules(name).resolvedOptions().pluralCategories.sort();
  for (const [key, text] of Object.entries(all[name])) {
    assert.deepEqual(valuesIn(text), valuesIn(all.en[key]), key);
    assert.equal(typeof text, typeof all.en[key], key);
    if (typeof text === 'object') assert.deepEqual(Object.keys(text).sort(), forms, key);
    for (const t of Object.values(formsOf(text))) assert.ok(t.trim() && t === t.trim() && !/[<|]|>(?! )/.test(t), `${key}: no spaces around it, no HTML ("Settings > Profiles" is none), no | (a chart's tooltip is cut there)`);
  }
});

test('each key that a script says is there, and each text is said', () => {
  const keys = Object.keys(all.en), used = new Set();
  for (const [file, code] of SCRIPTS) {
    for (const [, key] of code.matchAll(/'([a-z_]+\.[a-z_0-9]+)'/g)) if (key in all.en) used.add(key);  // also one that waits in a list
    for (const [, given] of code.matchAll(/\bsay(?:Html)?\(([^)]*)/g)) {
      for (const [, key] of given.matchAll(/'([a-z_]+\.[a-z_0-9]+)'/g)) assert.ok(key in all.en, `${file}: ${key}`);
      for (const [, start] of given.matchAll(/`([a-z_]+\.[a-z_]*)\$\{/g)) {  // a key with a part that the page knows: each text that begins so
        const fits = keys.filter(k => k.startsWith(start));
        assert.ok(fits.length, `${file}: ${start}...`);
        fits.forEach(k => used.add(k));
      }
    }
  }
  for (const [, key] of read('index.html').matchAll(/\bdata-say(?:-label|-title|-placeholder)?="([^"]*)"/g)) used.add(key);
  assert.deepEqual(keys.filter(k => !used.has(k)), []);
});

test('index.html says in English what the English texts say', () => {
  const html = read('index.html'), plain = s => s.replace(/&amp;/g, '&').replace(/\s+/g, ' ').trim();
  const said = [...html.matchAll(/<(\w+)\b[^>]*\bdata-say="([^"]*)"[^>]*>([^<]*)<\/\1>/g)];
  assert.equal(said.length, [...html.matchAll(/\bdata-say="/g)].length, 'only on an element with nothing but words in it');
  for (const [, , key, words] of said) assert.equal(plain(words), all.en[key], key);
  for (const [tag] of html.matchAll(/<[^>]*\bdata-say-label="[^>]*>/g)) {
    const [, key] = /data-say-label="([^"]*)"/.exec(tag);
    assert.equal(plain(/aria-label="([^"]*)"/.exec(tag)?.[1] || ''), all.en[key], key);
    const title = /\btitle="([^"]*)"/.exec(tag);
    if (title && !/data-say-title=/.test(tag)) assert.equal(plain(title[1]), all.en[key], `${key}: the title says the same`);
  }
  for (const name of ['title', 'placeholder']) for (const [tag, key] of html.matchAll(new RegExp(`<[^>]*\\bdata-say-${name}="([^"]*)"[^>]*>`, 'g'))) {
    assert.equal(plain(new RegExp(`\\s${name}="([^"]*)"`).exec(tag)?.[1] || ''), all.en[key], key);
  }
});

// A translation may come from somebody from outside, and its file runs in everybody's browser: so it can hold words, and nothing else
function onlyWords(code, name) {
  const TEXT = String.raw`'(?:[^'\\\n\r]|\\['\\])*'`, SPACE = String.raw`(?:\s|//[^\n\r\u2028\u2029]*[\n\r])*`;
  const forms = `\\{\\s*(?:(?:zero|one|two|few|many|other): ${TEXT}(?:,\\s*|\\s*(?=\\})))+\\}`;
  let at = 0;
  const take = pattern => {
    const found = new RegExp(pattern, 'y');
    found.lastIndex = at;
    const ok = found.test(code);
    if (ok) at = found.lastIndex;
    return ok;
  };
  take(SPACE);
  if (!take(`Texts\\.add\\('${name}', \\{`)) return false;
  for (take(SPACE); take(`'[a-z_]+\\.[a-z_0-9]+': (?:${TEXT}|${forms}),`); take(SPACE));
  return take('\\}\\);\\s*') && at === code.length;
}

for (const name of LANGUAGES) test(`${name}: its file holds words and nothing else`, () => assert.ok(onlyWords(read(`texts/${name}.js`), name)));

test('a language file with anything but words is refused', () => {
  const file = inside => `// a note\nTexts.add('fr', {\n  ${inside}\n});\n`;
  for (const fine of ["'a.b': 'Aujourd\\'hui, {n} // pas une note',", "'a.b': { one: '{n} piste', many: 'x', other: '{n} pistes' },  // note", '// alert(1)', "'a.b': '` ${x}',"]) assert.ok(onlyWords(file(fine), 'fr'), fine);
  for (const bad of ["'a.b': alert(1),", "'a.b': `x`,", "'a.b': 'x' + alert(1),", "['a.b']: 'x',", "'a.b'() {},", "...x,", "'a.b': { other: alert(1) },", "'a.b': { get other() { return 1; } },",
    "'a.b': '\\x3c',", "'a.b': 'x', }); alert(1); Texts.add('fr', {", "'a.b': 'x\n',", '/* */ x', '// note\u2028alert(1),']) assert.ok(!onlyWords(file(bad), 'fr'), bad);
  assert.ok(!onlyWords(`${file("'a.b': 'x',")}alert(1);`, 'fr') && !onlyWords(`alert(1);${file("'a.b': 'x',")}`, 'fr') && !onlyWords(file("'a.b': 'x',"), 'es'));
});

test('values, numbers, plurals', () => {
  const box = page(), { Texts, say } = box;
  Texts.add('en', { a: '{n} of {name}', b: { one: '{n} track', other: '{n} tracks' }, c: 'Only English' });
  Texts.add('fr', { b: { one: '{n} piste', many: '{n} de pistes', other: '{n} pistes' } });
  assert.equal(say('a', { n: 1234, name: '$& {n}' }), '1,234 of $& {n}');  // a name is never read as a text
  assert.deepEqual([0, 1, 2].map(n => say('b', { n })), ['0 tracks', '1 track', '2 tracks']);
  Texts.use('fr');
  assert.deepEqual([0, 1, 2].map(n => say('b', { n })), ['0 piste', '1 piste', '2 pistes']);
  assert.equal(Texts.date(new Date(2026, 0, 5), 'day_long'), 'lundi 5 janvier 2026');
  assert.equal(say('c'), 'Only English');
  assert.equal(say('no.such'), 'no.such');
  Texts.add('en', { d: 'Most at {hour} <b>' });
  assert.equal(box.sayHtml('d', { hour: '9 & "x"' }, { hour: v => `<i>${v}</i>` }), 'Most at <i>9 &amp; &quot;x&quot;</i> &lt;b&gt;');
});

test('the rules of a language are made once, not for each text', () => {
  const box = page();
  let made = 0;
  const counted = Kind => class extends Kind { constructor(...a) { super(...a); made++; } };
  box.Intl = { PluralRules: counted(Intl.PluralRules), NumberFormat: counted(Intl.NumberFormat), DateTimeFormat: counted(Intl.DateTimeFormat) };
  const day = new Date(2026, 0, 5);
  for (const kind of ['day', 'hour']) box.Texts.date(day, kind);
  box.say('sleep.in_minutes_long', { n: 1 });
  const first = made;
  for (let n = 0; n < 1000; n++) [box.say('sleep.in_minutes_long', { n }), box.Texts.short(n / 7, n % 2), box.Texts.percent(n / 1000), box.Texts.number(n), box.Texts.date(day, n % 2 ? 'day' : 'hour')];
  assert.ok(first > 0 && made === first, `${first}, then ${made}`);
});

test('the made-up language: longer, its values whole, and the page says which language it is', () => {
  const box = page('en-XA');
  assert.equal(box.document.documentElement.lang, 'en-XA');
  for (const [key, text] of Object.entries(all.en)) {
    const long = box.say(key, { n: 15 });
    for (const t of Object.values(formsOf(text))) assert.ok(long.length > t.length || typeof text === 'object', key);
    assert.match(long, /^\[.*\]$/, key);
    assert.deepEqual(valuesIn(long), valuesIn(text).filter(v => v !== '{n}'), key);
  }
});

// ── the sleep timer: the first part of the page whose words are texts ──

/** What it shows for a state, in HTML, in the line of a device and in the menu. */
function sleep(state, language) {
  const box = page(language), drawn = { dataset: {}, classList: { toggle() {} } }, moon = { classList: { toggle() {} } };
  Object.assign(box, {
    playerState: state, BrowserPlayer: { udn: 'browser:x' }, isEpisode: t => !!t?.episode, Acts: { of() {} }, AppModal: { getInstance: () => true },
  });
  Object.assign(box.document, { getElementById: () => drawn, querySelector: () => null, querySelectorAll: () => [moon] });
  vm.runInContext(`${read('js/sleep.js')};globalThis.Sleep = Sleep;`, box);
  box.Sleep.update(state);
  box.Sleep.fold(true);
  const text = drawn.innerHTML.replace(/<[^>]*>/g, '|').replace(/\s*\|[\s|]*/g, '|');
  return { html: drawn.innerHTML, text, moon: moon.title, menu: box.Sleep.choices().map(c => c.name), button: box.Sleep.button({ power: 'on', udn: 'a', name: 'Den "2"' }) };
}

const DEN = { renderer: { udn: 'a', name: 'Den <2>' }, queue_length: 3, can_sleep: true };

test('the sleep timer says what it did before', () => {
  const s = sleep({ ...DEN, sleep: { after: '', left: 1680 } });
  assert.equal(s.text, '|Sleep timer|in 28 min|Den &lt;2&gt; goes to sleep in 28 min|15 min|30 min|45 min|60 min|90 min|This track|This album|Turn off|');
  assert.equal(s.moon, 'Sleep timer: in 28 min');
  assert.deepEqual([...s.menu], ['In 15 minutes', 'In 30 minutes', 'In 45 minutes', 'In 60 minutes', 'In 90 minutes', 'After this track', 'After this album', 'Turn off']);
  assert.match(s.button, /aria-label="Put to sleep: Den &quot;2&quot;"/);
  assert.match(sleep(DEN).text, /\|Off\|Den &lt;2&gt; goes to sleep after:\|/);
  assert.match(sleep({ ...DEN, can_sleep: false, sleep: { after: 'album' } }).text, /\|The music on Den &lt;2&gt; pauses after this album\|/);
  assert.match(sleep({ ...DEN, renderer: { udn: 'browser:x', name: 'B' }, track: { episode: 1 }, sleep: { after: 'track' } }).text, /\|The music pauses after this episode\|.*\|This episode\|Turn off\|$/);
  assert.equal(sleep({ ...DEN, sleep: { after: '', left: 60 } }).moon, 'Sleep timer: in a minute');
});

test('no plain English is left in the sleep timer', () => {
  const s = sleep({ ...DEN, renderer: { udn: 'a', name: '0' }, sleep: { after: '', left: 1680 } }, 'en-XA');
  for (const said of [...s.text.split('|').filter(Boolean), s.moon, ...s.menu]) assert.match(said, /^\[.*\]$/);
});
