// ─────────────────────────────────────────────────────────────────
//  TEXTS: what the page says, by key, so that it can be said in another language. The words are in static/texts/<language>.js.
//    say('sleep.timer')                  a text
//    say('sleep.minutes', { n: 15 })     with values: {n} in the text. A text with forms ({ one, other }) takes the one that fits `n`
//  A whole sentence is one text, never glued from pieces: another language has another order. What comes back is plain text: in HTML
//  it goes through esc(), its values too. A text that a language does not have yet is said in English.
//    sayHtml(key, values, { hour: v => `<b>${v}</b>` })   the same as HTML: text and values are made safe here, then our own code puts an element round a value
//  What index.html says itself has its key in data-say (an aria-label, and a title with the same words: data-say-label; else data-say-title, data-say-placeholder), and its English words, which a test compares.
//  Numbers and dates: Texts.number, Texts.percent, Texts.date (each way to write one is made once: a new one goes in DATES).
//  `?texts=long` in the address shows a made-up language: what stays plain English there is not in the texts yet, what is cut off has too little room.
// ─────────────────────────────────────────────────────────────────
const Texts = (() => {
  const LONG = 'en-XA';  // the made-up one: the usual name for it
  // How a date or a time of day is written, by name: for Texts.date
  const DATES = {
    day: { day: 'numeric', month: 'short' },
    day_month: { day: 'numeric', month: 'long' },
    day_month_year: { day: 'numeric', month: 'long', year: 'numeric' },
    day_year: { day: 'numeric', month: 'short', year: 'numeric' },
    day_long: { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' },
    weekday_day: { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' },
    weekday_month: { weekday: 'long', day: 'numeric', month: 'long' },
    weekday: { weekday: 'short' },
    month: { month: 'short' },
    month_year: { month: 'short', year: 'numeric' },
    month_long: { month: 'long', year: 'numeric' },
    hour: { hour: 'numeric' },
    time: { hour: '2-digit', minute: '2-digit' },
  };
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

  const rulesOf = lang => {
    if (!rules[lang]) {
      const at = localeOf(lang);
      const short = least => new Intl.NumberFormat(at, { useGrouping: false, minimumFractionDigits: least, maximumFractionDigits: 1 });
      rules[lang] = {
        at, plural: new Intl.PluralRules(lang), number: new Intl.NumberFormat(at), percent: new Intl.NumberFormat(at, { style: 'percent' }), short: [short(0), short(1)], dates: {},
      };
    }
    return rules[lang];
  };

  /** The browser's own kind of that language ("en-GB" for "en"), so that dates look as people there write them. */
  function localeOf(lang) {
    const kinds = typeof navigator === 'undefined' ? [] : navigator.languages || [];
    return kinds.find(k => k.split('-')[0] === lang) || lang;
  }
  const spoken = () => (language === LONG ? 'en' : language);

  /** The form for `n`, by the rules of the language: English has two, others one or up to six. */
  function formOf(text, n, lang) {
    if (typeof text !== 'object') return text;
    return text[rulesOf(lang).plural.select(Number(n))] ?? text.other;
  }

  /** The text cut at its values: [[words], [words, the value's name], ...]. */
  function cut(key, values) {
    const own = words[language]?.[key], lang = own === undefined ? 'en' : language;
    let text = formOf(own ?? words.en?.[key], values.n, lang);
    if (text === undefined) return [[key]];  // tests/texts.test.js finds it before anybody reads it
    if (language === LONG) text = longer(text);
    if (!text.includes('{')) return [[text]];
    return text.split(/(\{\w+\})/).map(part => {
      const name = part.startsWith('{') ? part.slice(1, -1) : '', value = name ? values[name] : undefined;
      return value === undefined ? [part] : [typeof value === 'number' ? rulesOf(lang).number.format(value) : String(value), name];
    });
  }

  const say = (key, values = {}) => cut(key, values).map(([words]) => words).join('');
  const sayHtml = (key, values = {}, round = {}) => cut(key, values).map(([words, name]) => (round[name] || String)(esc(words))).join('');

  /** What index.html says itself, in the language: its own words are English. */
  function still(root = document) {
    for (const el of root.querySelectorAll('[data-say]')) el.textContent = say(el.dataset.say);
    for (const el of root.querySelectorAll('[data-say-label]')) {
      el.setAttribute('aria-label', say(el.dataset.sayLabel));
      if (el.title) el.title = say(el.dataset.sayLabel);  // the same words, when the pointer rests on it
    }
    for (const el of root.querySelectorAll('[data-say-title]')) el.title = say(el.dataset.sayTitle);  // other words than the spoken ones
    for (const el of root.querySelectorAll('[data-say-placeholder]')) el.placeholder = say(el.dataset.sayPlaceholder);
  }

  function use(name) {
    language = name;
    if (typeof document !== 'undefined') document.documentElement.lang = name;  // a screen reader takes its voice from it
  }

  return {
    LONG, add, say, sayHtml, use, still, language: () => language,
    number: n => rulesOf(spoken()).number.format(n),
    /** 0.123 -> "12%" */
    percent: share => rulesOf(spoken()).percent.format(share),
    /** For a number before a unit: 1.5 -> "1.5", 1000 -> "1000"; 2 -> "2", or "2.0" with `least` 1. */
    short: (n, least = 0) => rulesOf(spoken()).short[least].format(n),
    /** `kind`: one of DATES. 'day' -> "Jan 5" */
    date(d, kind) {
      const { at, dates } = rulesOf(spoken());
      return (dates[kind] ||= new Intl.DateTimeFormat(at, DATES[kind])).format(d);
    },
  };
})();

const { say, sayHtml } = Texts;
if (typeof location !== 'undefined' && new URLSearchParams(location.search).get('texts') === 'long') {
  Texts.use(Texts.LONG);
  document.addEventListener('DOMContentLoaded', () => Texts.still());
}

if (typeof module !== 'undefined') module.exports = { Texts };
