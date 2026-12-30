# feat: the page's style is a ready file

**Date:** 2026-12-30
**Type:** feat

## Intent
Prompts summary: the page opens slowly on slower machines. Measured: each browser made Tailwind's CSS itself at every visit, with a script of 419 KB.
The owner said yes to making it once instead.

## Design
- `tools/page_style.js` runs the same Tailwind script (3.4.17, from `static/vendor/`) once, in the page tests' browser, and writes
  `static/page-style.css`: 32 KB, 7 KB compressed, one rule a line. Nothing new is downloaded or installed.
- It hands over every word that stands in the page and its scripts; Tailwind keeps those it knows. The file stands where the script put its
  own, right after `styles.css`, so what wins over what is as before.
- A name put together from pieces cannot be found this way. The page tests note every name that comes on the pages they open and tell of one that is missing.
- Another page test makes the file anew and compares: it fails while the file is old, and the new one comes with its results.
- Everybody gets the file, a checkout too. `STYLE_SCRIPT=1` at the start brings the script back, for whoever works on the page.
- The component lab keeps the script: its pages have names of their own.
- Gone: `tailwind-watch.js` and the list `waxLaterClasses`, which kept that script quiet.

## Changes
- `tools/page_style.js`, `static/page-style.css`, `npm run style`
- `static/index.html`, `server/pagefiles.py`, `server/config.py`

## Verification
- All page tests with their pictures unchanged
- `tests/test_page_files.py`: the file by default, the script when asked for

## Files modified
- `static/index.html`, `static/page-style.css`, `static/wax-design/tailwind-watch.js` (removed), `static/wax-design/README.md`
- `server/config.py`, `server/pagefiles.py`, `tools/page_style.js`, `package.json`, `.github/workflows/ci.yml`
- `tests/test_page_files.py`, `tests/screenshots/page-style.js`, `tests/screenshots/page-style.spec.js`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/run.sh`
- `CLAUDE.md`, `docs/development.md`, `docs/design-system.md`, `docs/PLAN.md`, `.claude/agents/server-web.md`
