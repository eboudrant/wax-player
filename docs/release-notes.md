# Release notes people read

Asked by the owner on 2026-12-19: "wouldn't it be cool if the release note was in the app and was tailor made / human readable?", and: "You can
author it (claude) when we release, I'll validate".

## Where they show

| When | Where |
|---|---|
| A new version is out | the card's **What's new**, and Settings > Updates: the notes open in the app, with its Update button |
| After an update, also one made at night | a card, once per browser: what is new since the version that browser last used, two releases at most |
| Any time | Settings > Updates > **Release notes**: this version and the one before it, then a link to the others on GitHub |
| On GitHub | on top of the release's page, with GitHub's own list of changes below |

## The text

One file per release, `server/releases/<version>.md`, with the short number (`26.46.0.md`): **one short line for each change**, asked by the owner on 2026-12-31.

```
<!-- wax-player 26.46.0 2026-12-31 -->

### Episodes in playlists

### Server log in Settings
<!-- show: Server log -->

### Bug fixes
```

- **A few words for each change**, 60 characters at most, and nothing under it: no explanation, no conditions. The tests refuse more.
- **Plain words only.** No Markdown, links or long dashes: the app shows the text as it is.
- **Only what is noticed.** Small corrections together are "Bug fixes". Tests, tools, plans and refactoring stay in `CHANGES/` and in GitHub's list.
- **`show`** is the Show me button: the name of a setting as "Find a setting" knows it (`INDEX` in `static/js/settings.js`), or a place
  (`#library`, `#stats`, `#settings`, `#now`). It is there once the version is installed.
- **`for`** says what the entry is about. Where that is not used, the entry moves to "Also": `devices` (more than one), `discogs` (a token),
  `drive` (Google Drive connected), `nas` (the Docker image), `streamer` (a network player). New words go in `USED`, `server/releasenotes.py`.
- The releases before 26.46 have a text under each title, and lists named "Also" and "Getting ready". They stay as they are.

## At each release

1. Claude writes the file in the version's pull request, from the `CHANGES/` notes since the last release.
   In the same pull request, `python3 tools/device_list.py` brings the certified devices up to date (`docs/device-certification.md`).
2. The owner reads it there, and approves the pull request.
3. `release.yml` puts it on the release's page, with the five releases before it folded underneath: a server that skipped some can tell the last two.

Without its file, a version does not pass the tests (`tests/test_releasenotes.py`), and `tools/make_release.py` refuses the release.

## How it gets there

- **This version and those before**: the files are in the app's code (`server/`), so in the signed release.
- **A newer version**: GitHub's answer to the daily check already holds the text of the latest release. Nothing more is asked, and nothing
  is sent. That text is not signed: it is cut to size, shown as plain text, and its Show me buttons are left out.
- **What is used here** is looked at on the server, with what it already knows. No AI runs in the app.
- 2026.1 and before have no such text on GitHub, and 2026.1 cannot show one: the first notice read in the app is the one after 2026.2.
