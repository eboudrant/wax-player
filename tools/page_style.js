#!/usr/bin/env node
/**
 * The page's style, static/page-style.css: Tailwind's CSS for the names that the page uses, made here once instead of in every browser at every visit.
 * Tailwind is its own script from static/vendor/, run in a browser; nothing is fetched. Run after a new style name in index.html or static/js/:
 *   npm run style                                                            (in the page tests' image)
 *   npm install && npx playwright install chromium && node tools/page_style.js       (without Docker)
 * It takes every word that stands in the page and its scripts, and Tailwind keeps those it knows. So a name is written whole, never put together
 * from pieces (`px-${n}`): the page tests name one they meet that was missed (tests/screenshots/page-style.js).
 */
const fs = require('node:fs'), path = require('node:path');

const STATIC = path.join(__dirname, '..', 'static'), OUT = path.join(STATIC, 'page-style.css');
const HEAD = '/* Made by tools/page_style.js (npm run style): do not edit. Tailwind CSS (MIT, vendor/tailwind-LICENSE.txt) for the names the page uses. */\n';

/** Every word of the page and its scripts, cut as a list of names in an attribute is, and as code is. */
function words() {
  const scripts = path.join(STATIC, 'js');
  const files = [path.join(STATIC, 'index.html'), ...fs.readdirSync(scripts).filter(f => f.endsWith('.js')).sort().map(f => path.join(scripts, f))];
  const found = new Set();
  for (const f of files) {
    const text = fs.readFileSync(f, 'utf8');
    for (const cut of [/[\s"'`<>=;{}]+/, /[\s"'`]+/]) for (const w of text.split(cut)) if (w && w.length < 120) found.add(w);
  }
  return [...found].sort();
}

/** Tailwind's CSS for these names, one rule a line, so that a change can be read. */
async function make(browser, names) {
  const page = await browser.newPage();
  try {
    await page.setContent('<!doctype html><html><head></head><body></body></html>');
    await page.addScriptTag({ path: path.join(STATIC, 'vendor', fs.readdirSync(path.join(STATIC, 'vendor')).find(f => /^tailwind-.*\.js$/.test(f))) });
    await page.addScriptTag({ path: path.join(STATIC, 'wax-design', 'tailwind-preset.js') });
    await page.evaluate(list => {
      window.tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };
      const all = document.createElement('div');
      all.setAttribute('class', list.join(' '));
      document.body.append(all);
    }, names);
    let css = '', same = 0;
    for (let i = 0; i < 100 && same < 5; i++) {  // it writes when it is ready, and may write again
      await page.waitForTimeout(150);
      const now = await page.evaluate(() => [...document.querySelectorAll('style')].map(s => s.textContent).find(t => t.includes('--tw-')) || '');
      same = now && now === css ? same + 1 : 0;
      css = now;
    }
    if (same < 5) throw new Error('Tailwind did not finish');
    return HEAD + css.replaceAll('}', '}\n').trimEnd() + '\n';
  } finally {
    await page.close();
  }
}

module.exports = { OUT, words, make };

if (require.main === module) {
  (async () => {
    const browser = await require('playwright').chromium.launch();
    try {
      const css = await make(browser, words());
      const changed = !fs.existsSync(OUT) || fs.readFileSync(OUT, 'utf8') !== css;
      if (changed) fs.writeFileSync(OUT, css);
      console.log(`static/page-style.css: ${changed ? 'made' : 'nothing changed'}, ${css.length} bytes`);
    } finally {
      await browser.close();
    }
  })().catch(e => { console.error(e.message); process.exitCode = 1; });
}
