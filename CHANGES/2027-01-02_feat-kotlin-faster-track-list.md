# The Kotlin server's list of all tracks, as fast as Python's

## Intent
With a large library the list of all tracks, sorted by title, took several times as long as in Python.

## Design
- **The order is kept** between two pages (`trackorder.kt`), until something is committed to the library's file, for which SQLite has a number
  (`connection.dataVersion()`). The first page sorts no more than it needs; who goes on gets more each time.
- **Each key is asked for once** when a list is sorted (`base/sorted.kt`), as in Python. Kotlin's own functions ask at every comparison. They have the same names, so no
  line of the server changes for it.
- `base` keeps what a function of one text answered to SQLite, in one array of 4 MB at most, and `lru_cache` moves no entries of its map any more.

## Changes
Only the Kotlin server, which no release has. The answers are the same.

## Verification
- New tests: `test_track_order.kt`, `SortedTest.kt`, more in `CollectionsTest.kt`, `StatementsTest.kt` and `NativeTest.kt`.
- The speed of this version is measured before it is merged.

## Files modified
- `server-kotlin/server/src/main/kotlin/server/trackorder.kt`, `database.kt`, `server-kotlin/base/` and their tests, `server-kotlin/README.md`
