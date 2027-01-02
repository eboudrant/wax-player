# Lyrics that lie beside the music: the server's part, an experiment

## Intent
Wax Player can show lyrics that are already beside the music: `Song.lrc` (synchronized) or `Song.txt` (plain text), with the same name as the track. Asked for by the owner as an
experiment.

## Design
- Only in the Kotlin server, off until an admin turns it on. Off: no scan looks for such files, and nothing names them. The shape: `server-kotlin/shared/lyrics.md`.
- A scan goes by the names of the files that it lists anyway. It finds new, renamed and removed files also when no track changed; a file that only says something else needs no
  scan, as it is read when somebody asks.
- The server only reads. It looks nowhere else, and writes no such file.
- The words are in no log, no backup, no search and no other answer. Guests of a jam do not get them. They are a stranger's text: text only, with limits.

## Changes
- `lyrics.kt`, the scan, the field `lyrics` of a track, `GET /api/tracks/<id>/lyrics`, `/api/settings/lyrics`. Nothing in the web app yet.

## Verification
- `test_lyrics.kt`, and the cases for clients in `server-kotlin/shared/cases/lyrics.json`. Every word in them is invented.

## Files modified
- `server-kotlin/server/src/main/kotlin/server/` (`lyrics.kt`, `scanner.kt`, `database.kt`, `player.kt`, `handler.kt`, `door.kt`, `hello.kt`), `server-kotlin/shared/`,
  `server-kotlin/tools/new.txt`, `server-kotlin/build.gradle.kts`, `test_lyrics.kt`
