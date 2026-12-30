// Does static/page-style.css have every style name the page uses? (tools/page_style.js)
const { words, make } = require('../../tools/page_style.js');

const inFile = new Set(words());
const notTailwinds = new Set();  // looked at already: names of our own CSS that a script puts together
let empty = null;

/** Before the page opens: every style name that comes, also in a menu that closes again, is noted. */
const watch = page => page.addInitScript(() => {
  const met = window.__classesMet = new Set(), note = el => el.classList?.forEach(c => met.add(c));
  new MutationObserver(rs => {
    for (const r of rs) {
      if (r.type === 'attributes') note(r.target);
      for (const n of r.addedNodes) if (n.nodeType === 1) { note(n); n.querySelectorAll('[class]').forEach(note); }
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

module.exports = { watch, missed };
