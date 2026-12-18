# feat: the library opens newest first, and a sort menu you can read in every theme

## Intent
Two small changes to the library, asked for as a quick one: the default sort is the most recently added first, and the sort
pop-up has enough contrast in every theme (WCAG AA).

Prompts summary:
- "Default sort is recent": albums and the track list, when nothing was chosen yet; a choice already saved stays.
- "Contrast of the sort pop-up": text, the selected item, hover and focus, icons, in every theme, computed from the tokens;
  fix with wax-design tokens only.

## Design
- **Recent by default, only where nothing was chosen.** The albums read `wp.sort`, the track list `wp.trackSort` and
  `wp.trackDesc`; when nothing is saved they start on Recent (albums) and Date added, newest first (tracks). A saved choice is
  read as before. Artists and genres keep their own sorts (Name, Most albums): there is no date to sort them by.
- **The API agrees.** `/api/tracks` with no `sort` gives the newest first; with a `sort`, it is ascending unless `desc=1`, as the
  page sends it. `database.list_tracks` keeps its defaults (callers in the code pass their sort). The demo's fake API and the
  screenshot mock do the same.
- **Why the pop-up was hard to read.** The sort menu is a native `<select>` with a transparent background and light text. The page
  never said it is dark (`color-scheme`), so Chrome and Firefox drew the list on a light background with the select's light text
  on it: about 1.7:1 in every theme. The tokens already had `--wx-color-scheme`, unused.
- **The fix.** The select takes the theme's colour scheme, and its options the new menu tokens (`--wx-menu-bg`, `-ink`, `-hover`,
  `-selected`, `-border`, at the top of `styles.css`, defaulting to the roles). Where the browser lets the page draw the list
  (`appearance: base-select`, Chrome and Edge today), the list is a small menu of the theme: its surface, the chosen item and its
  check mark in the primary colour, a lighter row under the pointer or the keys, and a ring for keyboard focus. Safari (Mac,
  iPhone) keeps its own system menu, which follows the system's contrast. The closed select also gets a visible focus ring
  (it had none: `focus:ring-0`).

### Contrast, computed from the tokens (WCAG 2 relative luminance)
| What | Colours | Warm | Ember | Blue glow | Needs |
|---|---|---|---|---|---|
| Before: an item on the light list | on-surface-v on white | 1.71 | 1.89 | 1.80 | 4.5 |
| Item | menu-ink (on-surface) on menu-bg (surface-high) | 11.14 | 12.59 | 14.51 | 4.5 |
| Chosen item | menu-selected (primary) on menu-bg | 10.97 | 7.36 | 10.26 | 4.5 |
| Item under the pointer or the keys | on-surface on menu-hover (surface-top) | 9.53 | 10.95 | 11.73 | 4.5 |
| Chosen item under the pointer | primary on surface-top | 9.38 | 6.40 | 8.29 | 4.5 |
| Check mark (icon) | primary on menu-bg | 10.97 | 7.36 | 10.26 | 3 |
| Focus ring in the list | primary on menu-bg / surface-top | 10.97 / 9.38 | 7.36 / 6.40 | 10.26 / 8.29 | 3 |
| Sort label, closed | on-surface-v on bg | 10.88 | 9.93 | 11.31 | 4.5 |
| Sort icon, focus ring on the label | primary on bg | 14.20 | 8.95 | 11.76 | 3 |
| Chevron (Tailwind forms plugin's grey) | on bg | 3.84 | 3.89 | 4.21 | 3 |

The list's border (outline-v) is low (1.4 to 1.8:1) but decorative: the list stands out by its surface and shadow and every item
is readable, which is what WCAG 1.4.11 asks.

## Changes
- `static/js/library.js`, `static/js/browse.js`: Recent and Date added (newest first) when nothing is saved.
- `server/handler.py`: `/api/tracks` with no sort, newest first.
- `demo/fake-api.js`, `tests/screenshots/fixtures.js`: the same default; the mock sorts by Year and Date added too.
- `static/styles.css`: menu tokens; the sort select's colour scheme, options, focus ring, and the base-select menu.
- Tests: `tests/test_userdata.py` (the API default), `tests/demo.test.js` (the fake API's), `tests/screenshots/views.spec.js`
  (the default and a saved choice; the open menu in each theme).

## Verification
- `ruff format`, `ruff check`, Python suite, node tests: pass.
- Screenshot tests updated: the library and its themes now open newest first; three new pictures of the open menu
  (`sort-menu-warm.png`, `sort-menu-blue-glow.png`, `sort-menu-ember.png`), looked at.
- In the demo in Chrome: a fresh visit shows Recent; the menu opens in the theme's colours, the chosen item marked.
- Not tried: Firefox and Safari by hand (Firefox gets the option colours and the dark scheme; Safari draws its own menu).

## Files modified
- `static/js/library.js`, `static/js/browse.js`, `static/styles.css`, `server/handler.py`, `demo/fake-api.js`
- `tests/screenshots/fixtures.js`, `tests/screenshots/views.spec.js`, `tests/screenshots/*/` (pictures), `tests/test_userdata.py`,
  `tests/demo.test.js`
- `CHANGES/2026-12-18_feat-sort-recent.md`
