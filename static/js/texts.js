// ─────────────────────────────────────────────────────────────────
//  TEXTS: what the page says, by key, so that it can be said in another language. The words are in static/texts/<language>.js.
//    say('sleep.timer')                  a text
//    say('sleep.minutes', { n: 15 })     with values: {n} in the text. A text with forms ({ one, other }) takes the one that fits `n`
//  A whole sentence is one text, never glued from pieces: another language has another order. What comes back is plain text: in HTML
//  it goes through esc(), its values too. A text that a language does not have yet is said in English.
//  `?texts=long` in the address shows a made-up language: what stays plain English there is not in the texts yet, what is cut off has too little room.
// ─────────────────────────────────────────────────────────────────
const Texts = (() => {
  const LONG = 'en-XA';  // the made-up one: the usual name for it
  const words = {};  // language: { key: a text, or its forms }
  const rules = {};  // language: its plurals and its numbers, made once: a list says a text for each of its lines
  let language = 'en';

  const add = (name, texts) => { words[name] = { ...words[name], ...texts }; };

  /** "Sleep timer" -> "[Šļééþ ţîɱéŕ one]": with accents and about a third longer; a {value} stays as it is. */
  function longer(text) {
    const accents = { a: 'å', c: 'ç', e: 'é', g: 'ĝ', i: 'î', n: 'ñ', o: 'ö', r: 'ŕ', s: 'š', t: 'ţ', u: 'û', y: 'ý', A: 'Å', E: 'É', I: 'Î', O: 'Ö', S: 'Š', T: 'Ţ', U: 'Û' };
    const plain = text.replace(/\{\w+\}/g, '');
    const more = ' one two three four five six seven eight nine ten'.repeat(1 + Math.floor(plain.length / 100)).slice(0, Math.max(4, Math.ceil(plain.length / 3)));
    return `[${text.replace(/\{\w+\}|[a-zA-Z]/g, c => accents[c] || c)}${more}]`;
  }

  const rulesOf = lang => (rules[lang] ||= { plural: new Intl.PluralRules(lang), number: new Intl.NumberFormat(lang) });

  /** The form for `n`, by the rules of the language: English has two, others one or up to six. */
  function formOf(text, n, lang) {
    if (typeof text !== 'object') return text;
    return text[rulesOf(lang).plural.select(Number(n))] ?? text.other;
  }

  function say(key, values = {}) {
    const own = words[language]?.[key], lang = own === undefined ? 'en' : language;
    let text = formOf(own ?? words.en?.[key], values.n, lang);
    if (text === undefined) return key;  // tests/texts.test.js finds it before anybody reads it
    if (language === LONG) text = longer(text);
    return text.replace(/\{(\w+)\}/g, (as, name) => {
      const value = values[name];
      return value === undefined ? as : typeof value === 'number' ? rulesOf(lang).number.format(value) : String(value);
    });
  }

  function use(name) {
    language = name;
    if (typeof document !== 'undefined') document.documentElement.lang = name;  // a screen reader takes its voice from it
  }

  return { LONG, add, say, use, language: () => language };
})();

const { say } = Texts;
if (typeof location !== 'undefined' && new URLSearchParams(location.search).get('texts') === 'long') Texts.use(Texts.LONG);

if (typeof module !== 'undefined') module.exports = { Texts };
