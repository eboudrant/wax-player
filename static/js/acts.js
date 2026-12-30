/**
 * What a button does, written on it: data-on-click="queueJump(3)" where a page would have onclick="queueJump(3)".
 * The server tells the browser to run the files of the page and nothing else (server/pagefiles.py may), so a script that is written into the page is
 * not run, whoever wrote it. These words are no script: they are read here, and can say only this:
 *   togglePlay(); Outside.typed()                 calls, one after another
 *   setVolume(this.value), showAlbum(3, 'x', [1])  with numbers, 'words', true, false, null, [lists], { names: values }
 *   this, this.value, this.checked, this.dataset.x, event, and what another call gives back: Number(this.value)
 *   event.stopPropagation(); event.preventDefault()
 * All of it is read before any of it is done. What can be called are the names that a file gave, one by one, and nothing else:
 *   Acts.add({ showAlbum, toggleLike });  Acts.of('Outside', Outside, 'add turn');
 * No name for what takes an address, a selector or HTML. Numbers and words of ours stand in the text itself; what comes from anywhere else (an id, a
 * name) goes into data-x and is taken by this.dataset.x. Only what a person does is listened to, never an event that comes by itself (error, toggle).
 */
const Acts = (() => {
  const EVENTS = ['click', 'change', 'input', 'keydown', 'submit', 'paste', 'drop', 'dragover'];
  const SELECTOR = EVENTS.map(e => `[data-on-${e}]`).join();
  const known = new Map([['Number', [null, Number]]]);  // the written name -> [what it belongs to, the function]
  const read = new Map();  // the words -> what they mean

  const TOKEN = /\s*(?:('(?:[^'\\]|\\.)*')|(-?\d+(?:\.\d+)?)(?![\w.])|([A-Za-z_$][\w$]*)|([()[\]{},.:;]))/y;
  const WORDS = { true: true, false: false, null: null, undefined: undefined };

  function tokens(text) {
    const out = [];
    TOKEN.lastIndex = 0;
    for (let end = text.trimEnd().length; TOKEN.lastIndex < end;) {
      const m = TOKEN.exec(text);
      if (!m) throw new SyntaxError(`not to be read: ${text}`);
      out.push(m[1] !== undefined ? { value: m[1].slice(1, -1).replace(/\\(.)/g, '$1') } : m[2] !== undefined ? { value: Number(m[2]) } : m[3] !== undefined ? { name: m[3] } : { sign: m[4] });
    }
    return out;
  }

  /** The words as { steps, names }: each step, as each value, is a function of (the element, the event); `names` is what it calls. */
  function parse(text) {
    const t = tokens(text), names = [];
    let i = 0;
    const is = sign => t[i]?.sign === sign;
    const wrong = () => { throw new SyntaxError(`not to be read: ${text}`); };
    const need = sign => { if (!is(sign)) wrong(); i++; };
    const word = () => t[i]?.name ? t[i++].name : wrong();
    const list = (end, one) => {
      const out = [];
      while (!is(end)) { out.push(one()); if (!is(end)) need(','); }
      i++;
      return out;
    };

    function value() {
      if (is('[')) { i++; const all = list(']', value); return (el, e) => all.map(v => v(el, e)); }
      if (is('{')) {
        i++;
        const all = list('}', () => { const name = word(); if (name === '__proto__') wrong(); need(':'); return [name, value()]; });
        return (el, e) => Object.fromEntries(all.map(([name, v]) => [name, v(el, e)]));
      }
      if (t[i] && 'value' in t[i]) { const { value: v } = t[i++]; return () => v; }
      const first = word();
      if (Object.hasOwn(WORDS, first)) return () => WORDS[first];
      const path = [];
      while (is('.')) { i++; path.push(word()); }
      if (first === 'this') return own(path);
      if (first === 'event') return path.length ? wrong() : (el, e) => e;
      const name = [first, ...path].join('.');
      names.push(name);
      need('(');
      const given = list(')', value);
      return (el, e) => { const [of, f] = known.get(name); return f.apply(of, given.map(v => v(el, e))); };
    }

    function own(path) {
      if (!path.length) return el => el;
      if (path.length === 1 && (path[0] === 'value' || path[0] === 'checked')) return el => el[path[0]];
      if (path.length === 2 && path[0] === 'dataset') return el => (Object.hasOwn(el.dataset, path[1]) ? el.dataset[path[1]] : undefined);
      return wrong();
    }

    function step() {
      if (t[i]?.name === 'event' && t[i + 1]?.sign === '.') {
        const what = t[i + 2]?.name;
        if (what !== 'stopPropagation' && what !== 'preventDefault') wrong();
        i += 3; need('('); need(')');
        return (el, e) => e[what]();
      }
      const run = value();
      return t[i - 1].sign === ')' ? run : wrong();
    }

    const steps = [];
    while (i < t.length) { steps.push(step()); if (i < t.length) need(';'); }
    return { steps, names };
  }

  /** Its steps; an error when one thing in it is not known, and then nothing of it is done. */
  function meant(text) {
    if (!read.has(text)) {
      if (read.size > 5000) read.clear();
      read.set(text, parse(text));
    }
    const { steps, names } = read.get(text);
    for (const name of names) if (!known.has(name)) throw new ReferenceError(`${name} is not one of the page's acts`);
    return steps;
  }

  function put(name, of, f) {
    if (typeof f !== 'function') throw new TypeError(`${name} is no function`);
    known.set(name, [of, f]);
  }
  function add(functions) { for (const [name, f] of Object.entries(functions)) put(name, null, f); }
  function of(name, module, names) { for (const n of names.split(' ')) put(`${name}.${n}`, module, module[n]); }

  function run(e) {
    if (!EVENTS.includes(e.type)) return;
    const el = e.currentTarget, text = el.getAttribute(`data-on-${e.type}`);
    if (text) for (const step of meant(text)) step(el, e);
  }

  // The element itself listens, as with onclick, so what stops an event and what comes first stay as they were. The same listener twice is one.
  function listen(el) { for (const e of EVENTS) if (el.hasAttribute(`data-on-${e}`)) el.addEventListener(e, run); }
  function look(node) {
    if (node.nodeType !== 1) return;
    if (node.matches(SELECTOR)) listen(node);
    if (node.firstElementChild) node.querySelectorAll(SELECTOR).forEach(listen);
  }
  /** Called when the page has it; what is drawn later is seen before anybody can press it. */
  function start(root = document.documentElement) {
    new MutationObserver(changes => { for (const c of changes) c.addedNodes.forEach(look); }).observe(root, { childList: true, subtree: true });
    look(root);
  }

  /** What is wrong with such words, "" when nothing is: for the tests, which look at each one that a page shows. */
  function wrong(text) {
    try {
      meant(text);
      return '';
    } catch (e) {
      return e.message;
    }
  }

  return { start, wrong, EVENTS, add, of, names: () => [...known.keys()] };
})();
if (typeof document !== 'undefined') Acts.start();
if (typeof module !== 'undefined' && module.exports) module.exports = Acts;
