// Does static/page-style.css have every style name the page uses? (tools/page_style.js)
const { words, make } = require('../../tools/page_style.js');

const inFile = new Set(words());
const notTailwinds = new Set();  // looked at already: names of our own CSS that a script puts together
let empty = null;

/** Names on the page that Tailwind knows and the file cannot have, because no script has them as one word. */
async function missed(page, browser) {
  if (page.isClosed()) return [];
  const all = await page.evaluate(() => [...new Set([...document.querySelectorAll('[class]')].flatMap(e => [...e.classList]))]).catch(() => []);
  const unsure = all.filter(c => !c.startsWith('bi-') && !inFile.has(c) && !notTailwinds.has(c));
  if (!unsure.length) return [];
  empty ??= await make(browser, ['no-such-name']);
  const found = [];
  if (await make(browser, unsure) !== empty) for (const c of unsure) if (await make(browser, [c]) !== empty) found.push(c);
  unsure.filter(c => !found.includes(c)).forEach(c => notTailwinds.add(c));
  return found;
}

module.exports = { missed };
