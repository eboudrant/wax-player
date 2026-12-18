# feat: Settings in categories, with a box to find a setting

## Intent
The owner finds the Settings page "too packed, hard to find items": one long page of eight sections (about 3,350 px on a desktop,
4,500 px on a phone, with fake data) where everyday controls sit between rare and risky ones.

Prompts summary:
- "Rework it so each setting is easy to find": survey the page, propose a structure with a plan and an interactive demo as PR
  artifacts, wait for the owner's OK, then build it in the same PR. Only the layout and the navigation change.
- "OK, build it". "Make devices expandable because it's a lot of settings under a device, also add search in settings."
- "Rename Discogs category to Services". "Remove examples" (the example searches in the demo).
- "The demo doesn't seem interactive?": GitHub runs no script in a PR artifact, so the demo was rebuilt in plain HTML and CSS.

## Design
See `docs/settings-rework.md`.
- Settings opens on seven categories in three groups (Listening: Devices, Appearance; Library: Folders and scans, Tidy up; Your
  data: Listening history, Backup, Services, with Discogs as its first section), each with a one-line summary of its state; Tidy up, Backup and Services show a badge
  when something needs a look (a duplicate error, a failed backup, a refused token).
- Each category is a page with its own address, `#settings/<page>`. On a phone: the list, then a page with "‹ Settings" (Back works).
  On a desktop: the list beside the page, sticky, the page shown marked; plain `#settings` shows Devices there.
- "Find a setting": an index of every setting with other words for it ("loud", "needles", "zip", "token"...); Enter or a tap opens
  the page, opens the device when it is a device's setting, scrolls to it, and it glows for a moment. "/" puts the cursor in the box.
- Each device is one line ("Max volume 50 · levelling on · meters 40 ms later"); a tap opens it. Which are open is kept in this browser.
- What cannot be undone is in a "Careful" box at the end of its page: the trash (shown only when it holds files) and the backups to
  restore (the last three, then "Show all"). "Back up now" moved to the top of Backup.
- Every control, endpoint, confirmation and element id stays as it was. Moving between pages loads nothing again.

## Changes
- `static/index.html`: the Settings view as a list (`#settings-nav`, `#settings-find`, `#settings-results`) and seven
  `[data-settings-page]` sections.
- `static/js/settings.js`: `SettingsNav` (pages, summaries, Tidy up's state, the search and its index, the jump and glow, "/");
  device cards as `<details>` with a summary line (`deviceToggled` keeps them open); summaries from each render.
- `static/js/router.js`: `#settings/<page>` goes to `SettingsNav.show`; Settings loads once when it is entered.
- `static/js/backup.js`: Back up now first; the backups list in the Careful box, three then `showAllBackups`; the summary.
- `static/js/discogs.js`, `static/js/albumsets.js`: their summaries.
- `static/styles.css`: `.settings-*` (tokens only); `static/lab/components.html`: the list, the search, a device, the Careful box.
- `tests/screenshots/views.spec.js`: each test opens its page; the list and its summaries, a device opened and kept open,
  the search and the jump, the phone's Back, three backups then all; new and updated PNGs.
- `docs/settings-rework.md` (the plan and the owner's decisions), `CLAUDE.md` (code map), `README.md` and
  `skills/install-wax-player/SKILL.md` (Settings > Services).

## Verification
- In a browser on the demo site (fake API), desktop and phone: the list, every page, the search and the jump, a device opened.
- `python -m unittest discover -s tests`, `ruff`, `node --test tests/*.test.js`, Screenshot Tests in Docker (see the PR).
- Not tried on the live server.

## Files modified
- `static/index.html`, `static/js/settings.js`, `static/js/router.js`, `static/js/backup.js`, `static/js/discogs.js`,
  `static/js/albumsets.js`, `static/styles.css`, `static/lab/components.html`, `tests/screenshots/views.spec.js`,
  `tests/screenshots/{desktop,mobile}/*.png`, `docs/settings-rework.md`, `CLAUDE.md`, `README.md`, `skills/install-wax-player/SKILL.md`, `CHANGES/2026-12-18_feat-settings-rework.md`
