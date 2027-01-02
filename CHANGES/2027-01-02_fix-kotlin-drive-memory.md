# The Kotlin server sends a backup to Google Drive in little memory

## Intent
Prompts summary: compare Google Drive in both servers, above all when something goes wrong, and look at what a large backup needs.

## Design
- The backup is read from its file while it goes out. Before, all of it was in memory first, and the Kotlin server took about twice its size. Python's server
  still reads it first, so the place has its mark
  "Not as Python". The length is said before, so Google is asked the same as by Python's server.
- The time limit of 300 seconds then holds for each piece that is sent and no longer for the whole upload, which helps a large backup on a slow line.
- A file without an id in Google's list ends the clean-up of old backups before anything is removed, as in Python's server.

The highest memory of the whole server during a backup with its upload, in a container with 512 MB (Linux, arm64, made-up data that cannot be packed smaller; the last one before: with 1 GB):

| Backup | Before | Now |
|---|---|---|
| 30 MB | 95 MB | 47 MB |
| 100 MB | 234 MB | 46 MB |
| 300 MB | 629 MB | 50 MB |

## Verification
- `test_gdrive.kt`: the file is read as it goes out and its length is said; one without an id, and none is removed. Both fail with the code from before.
- Both servers beside each other, each with an account at a pretend Google that reads the search words, the folder and the pages as Google does:
  a refused token, 403, 429, 500, redirects, answers cut short, endless or slow, an upload that breaks off. After each case the pretend Drive's own list of
  what was removed was looked at: never a file that should stay, and the same in both servers. 26 of 4,217 comparisons differ,
  all in the words of an error only.
- Not tested: the real Google, the program for x64, and an upload that takes longer than 300 seconds.

## Files modified
`server-kotlin/server/src/main/kotlin/server/gdrive.kt`, `server-kotlin/server/src/main/kotlin/server/backup.kt`, `server-kotlin/server/src/test/kotlin/test_gdrive.kt`
