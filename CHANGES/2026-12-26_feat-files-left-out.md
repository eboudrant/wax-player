# The music files a scan left out

## Intent
wax-player reads FLAC, MP3, WAV and AIFF, and passed over other music without a word: people wondered where their albums were.
**Prompts summary:** after a scan, say how many music files were left out, and of which kinds.

## Design
- A line under "Last scan" in Settings > Folders and scans: "212 music files were left out: 200 M4A, 12 OGG." Of more than four kinds the first three are named, then the number of other files.
- The same on the empty library, with the formats that are read: somebody with only such files would not look in Settings.
- Plain text, no colour: nothing is broken. Nothing shows when there are none, and covers, logs and playlists do not count.
- The server counts while it walks the folders, so nothing more is read. Looks between two scans do not count again.

## Changes
- `scan.changes.left_out` in the server's answers: files by kind. Only there when there are some; nothing else changed.
- An empty library said "Scan failed" for any remark of a scan that ended well, such as one damaged file. Now only for one that failed; a remark stands on a line of its own.
- "1 album" and "1 file" instead of "1 albums" and "1 files", in the top bar and in "Last scan".

## Verification
- `tests/test_new_music.py`; page tests for the line, its forms and the empty library.
- Two servers with invented files, one of them with nothing that can be read: on a phone's size and a desktop's, Black hifi and Silver hifi.

## Files modified
`server/config.py`, `server/scanner.py`, `static/index.html`, `static/js/settings.js`, `static/js/init.js`, `tests/test_new_music.py`, `tests/screenshots/views.spec.js`
