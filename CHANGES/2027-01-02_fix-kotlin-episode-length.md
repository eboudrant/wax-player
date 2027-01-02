# The Kotlin server gives an episode's length as Python does

## Intent
For a device that says no length, the two servers wrote an episode's length in two ways: 75 in Python, 75.0 in Kotlin. Clients read both alike, but the tools that compare the two
servers saw a difference each time.

## Design
The player keeps the track's own number beside its length when it took that from the track, and gives it on as it is. What a device says itself stays as it was.
It goes along with a queue that moves to another device.

## Verification
A test of the Kotlin server; it runs on GitHub.

## Files modified
- `server-kotlin/server/src/main/kotlin/server/player.kt`, `server-kotlin/server/src/test/kotlin/test_podcast_play.kt`
