// Does static/page-style.css have every style name the page uses? (tools/page_style.js)
const { words, make } = require('../../tools/page_style.js');

const inFile = new Set(words());
const notTailwinds = new Set();  // looked at already: names of our own CSS that a script puts together
let empty = null;

/** Before the page opens: every style name that comes, also in a menu that closes again, is noted, and what every button does. */
const watch = page => page.addInitScript(() => {
  const met = window.__classesMet = new Set(), acts = window.__actsMet = new Set();
  const note = el => {
    el.classList?.forEach(c => met.add(c));
    for (const { name, value } of el.attributes) if (name.startsWith('data-on-')) acts.add(value);
  };
  addEventListener('securitypolicyviolation', e => acts.add(`refused: ${e.violatedDirective} ${e.blockedURI} ${e.sample}`), true);
  new MutationObserver(rs => {
    for (const r of rs) {
      if (r.type === 'attributes') note(r.target);
      for (const n of r.addedNodes) if (n.nodeType === 1) { note(n); n.querySelectorAll('*').forEach(note); }
    }
  }).observe(document, { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] });
});

/** Those of the page's names that Tailwind knows and the file cannot have, because no script has them as one word. */
async function missed(page, browser) {
  if (page.isClosed() || page.url() === 'about:blank') return [];
  const all = await page.evaluate(() => ('tailwind' in window ? [] : [...(window.__classesMet || [])]));  // the component lab has the script
  const unsure = all.filter(c => !c.startsWith('bi-') && !inFile.has(c) && !notTailwinds.has(c));
  if (!unsure.length) return [];
  empty ??= await make(browser, ['no-such-name']);
  const known = async list => {  // cut in halves: most are none of Tailwind's
    if (!list.length || await make(browser, list) === empty) return [];
    if (list.length === 1) return list;
    const half = list.length >> 1;
    return [...await known(list.slice(0, half)), ...await known(list.slice(half))];
  };
  const found = await known(unsure);
  unsure.filter(c => !found.includes(c)).forEach(c => notTailwinds.add(c));
  return found;
}

/** What a button of the page should do and cannot (static/js/acts.js), and every script that the browser refused (server/pagefiles.py may). */
async function dead(page) {
  if (page.isClosed() || page.url() === 'about:blank') return [];
  return page.evaluate(() => [...(window.__actsMet || [])].flatMap(text => {
    const wrong = typeof Acts === 'undefined' ? 'the page has no acts.js' : Acts.wrong(text);
    return wrong ? [`${text}: ${wrong}`] : [];
  }));
}

module.exports = { watch, missed, dead };
