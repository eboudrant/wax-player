# Settings rework: a plan

> **Built** (2026-12-18). Settings has one more category since then, Updates, in a group of its own.

The owner finds the Settings page "too packed, hard to find items". Today it is one long page: about 3,350 px tall on a desktop and
4,500 px on a phone (fake data, two devices, five backups), eight sections one after the other, with everyday controls (the theme, a
device's volume limit) between rare and risky ones (restoring a backup, emptying the trash). This plan gives each setting a place you
can find in two taps or by typing its name. Only the layout and the navigation change: every control, endpoint and confirmation stays.

## What is on the page today

| Section (order on the page) | Controls | Endpoints | Use |
|---|---|---|---|
| Music folders | the folders (path, tracks, Remove) | `GET /api/libraries`, `POST /api/libraries/remove` | rare |
| Add a folder | path field, Browse, Add, Docker hint | `POST /api/libraries/add` | rare |
| Appearance | Theme, Text size (this browser) | `POST /api/settings/theme` | often |
| Devices | Queue (per device or shared); per device: Max volume, meter Timing, Calibrate..., Follow the volume, full scale, Rated power (blue meters), Volume levelling | `GET /api/renderers`, `POST /api/settings/queue_mode`, `/api/renderers/max_volume`, `/meters`, `/levelling`, `/api/calibration/*` | often (volume, levelling); rare (meters, calibration) |
| Listening history | size, Keep up to (a lower limit removes the oldest listens) | `GET /api/history/usage`, `POST /api/history/limit` | rare, deletes data |
| Discogs | token status, Change token, Remove, token field | `GET /api/discogs`, `POST /api/discogs/token`, `/forget` | rare, a secret |
| Backup | Local folder (every day, time, keep, library cache, folder), Google Drive (API client, connect code, every day, keep, disconnect), Back up now, the backups (Download, Restore) | `GET /api/backup`, `POST /api/backup/settings`, `/now`, `/restore`, `/drive/*` | rare; Restore is risky |
| Library | Rescan now, last scan, Look for new music, arriving folders, re-sync progress, Discs to group (Review...), Duplicate albums (Review...), removal help, Trash (Empty trash...) | `POST /api/scan`, `/api/settings/scan_check`, `GET /api/sets/suggestions`, `/api/library/duplicates`, `/api/library/trash`, `POST /api/library/trash/empty` | rescan sometimes; the trash is risky |
| Footer | the version | `GET /api/status` | to check an update |

Problems: the order does not follow how often things are used (folders first, devices fourth); one device card holds three kinds of
settings on three lines; the five backups with their Restore buttons are the biggest block of the page; the trash sits under "Library"
next to Rescan; nothing tells you a section needs a look (a duplicate error) until you scroll to it.

## The new structure

Settings opens on a short list of seven categories in three groups, each row with an icon, a name and a one-line summary of its
current state, so the list itself answers most questions ("which theme?", "when was the last backup?"):

- **Listening**
  - **Devices**: "2 devices · a queue per device"
  - **Appearance**: "Warm · default text"
- **Library**
  - **Folders and scans**: "2 folders · 14,044 tracks · last scan today"
  - **Tidy up**: "1 error, 2 warnings · 1 set to group", with a badge when something needs a look
- **Your data**
  - **Listening history**: "18,240 listens · no limit"
  - **Backup**: "every day at 03:30 · last Nov 30", a warning when the last one failed
  - **Services**: "Discogs: connected as example_listener" (online services used with an account of yours; Discogs for now)

The version stays as a line under the list. Each category opens its own page:

| Page | What it holds, in order |
|---|---|
| Devices | Queue mode, then one line per device: its name and a summary ("Max volume 50 · levelling on · meters 40 ms later"). A tap opens it: Max volume, Volume levelling, then its meters (Timing, Calibrate..., Follow the volume, full scale, Rated power). Which devices are open is kept in this browser |
| Appearance | Theme, Text size |
| Folders and scans | the folders, Add a folder (Browse), then Scans: Rescan now and the last scan, Look for new music, the re-sync progress |
| Tidy up | Discs to group (Review...), Duplicate albums (Review...), then the trash, set apart |
| Listening history | size, Keep up to |
| Backup | Back up now and the last backup, Local folder, Google Drive, then Restore, set apart |
| Services | Discogs: token status, Change token, Remove (room for other services later) |

### Rare and risky items, set apart

- What cannot be undone sits at the end of its page, in a "Careful" box (a thin danger outline, a danger label, the same two-step
  confirmations as today): **Empty trash...** (Tidy up) and **Restore** with the list of backups (Backup). The backups list shows the
  last three, with "Show all 5" for the rest.
- Rare settings are folded, not hidden: a device's settings under its line, Google Drive's API client.
- Tokens (Discogs, the Google API client) stay on their own pages, LAN only, never shown back, as today.

### Find a setting

A "Find a setting" box sits above the list. Typing filters the list into the matching settings, each with its page
("Max volume · Devices"), and also looks at words people may use for it: "volume, loud, limit", "VU, needles, timing", "zip, restore",
"token, covers", "NAS, disks, sleep", "font, dark, colours", "version, update". A tap (or Enter for the first) opens the page and
scrolls to the setting, which glows for a moment. Esc clears the box; "/" puts the cursor in it on a desktop.

### On a phone and on a desktop

- **Phone (narrower than 768 px)**: Settings shows the search box and the list. A tap opens the category as a page of its own, with
  "‹ Settings" at the top to go back; the browser's Back does the same.
- **Desktop and iPad landscape**: the list stays on the left (about 260 px, sticky) and the open category fills the right. Opening
  Settings shows Devices.
- Each page has its own address: `#settings/devices`, `#settings/appearance`, `#settings/folders`, `#settings/tidy`,
  `#settings/history`, `#settings/backup`, `#settings/services`. Plain `#settings` is the list (phone) or Devices (desktop). A link
  can point at a page, and Back from a Review dialog lands on the same page.

### Look

The More'Wax look and the wax-design tokens, nothing new in colour: rows are today's `bg-surface-low` rounded rows, the selected
category is `bg-surface-high` with a primary bar, the badge uses `warning` or `danger`, the Careful box `danger` at a low alpha. No
raw colour (`tests/test_design_tokens.py`). New pieces go in the showcase (`static/lab/components.html`): the category list row, the
search box with results, the Careful box.

## How it is built

- `static/index.html`: the Settings view becomes a list (`#settings-nav`, the search box) and seven panels
  (`data-settings-page="devices"`...). Every element id the code fills today is kept, so `renderSettings`, `backup.js`, `discogs.js`,
  `albumsets.js` and `calibrate.js` keep working as they are.
- `static/js/settings.js`: `SettingsNav` shows a page from the hash, writes each row's summary from what the page already loads, and
  keeps the search index (one entry per setting: name, page, element, words). `router.js` passes `#settings/<page>` to it.
- `demo/fake-api.js` and `tests/screenshots/fixtures.js`: no new endpoint, so only if a summary needs a field that is missing.
- Screenshot tests: the list and each page, on a phone and a desktop, the search, the badge; the old `settings.png` is replaced.

## Decisions (owner, 2026-12-18)

1. Seven categories as above, and on a desktop the list on the left with the page on the right: approved ("OK, build it").
2. Each device is one line that opens with a tap, because a device holds many settings.
3. The search box is part of the build.
4. The Discogs category is called Services (`#settings/services`), with Discogs as a section of it.

The demo (a PR artifact) is plain HTML and CSS: GitHub runs no script in an artifact, so its search shows four examples instead of
reading what is typed. The app's box searches as you type.
