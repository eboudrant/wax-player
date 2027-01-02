# Told of a new episode while it is not open: the server's half, asleep

## Intent
A client that is not open can be told of a new episode of a podcast that its profile follows. This is the server's half, and it sleeps: nothing of it is shown, and nothing is sent.

## Design
- Only in the Kotlin server. The shape: `server-kotlin/shared/episode_news.md`.
- No relay is written in the program (`tell.RELAY`), so `/api/hello` does not say `episode_news` and its requests answer as if they were not there.
- The message is sealed for one client (`seal.kt`, ChaCha20-Poly1305): who passes it on cannot read it.
- Nobody asks by the clock: one message after a round of feeds, and a pause for all when the relay does not answer.
- Who is told stands in `data/episode-news.json` (0600), in no backup, log, event or answer.

## Changes
- `seal.kt`, `tell.kt`, `outward.post`: a message goes the same strict way as everything else that leaves, and only the status of the answer is read.
- The switch and the devices of a profile have requests, and no place in the web app yet.

## Verification
- `test_tell.kt`, with the values of RFC 8439 and a made-up relay. The cases for clients: `server-kotlin/shared/cases/episode-news.json`.

## Files modified
- `server-kotlin/server/src/main/kotlin/server/` (`seal.kt`, `tell.kt`, `outward.kt`, `podcasts.kt`, `handler.kt`, `door.kt`, `hello.kt`, `start.kt`, `datafolder.kt`),
  `server-kotlin/shared/`, `server-kotlin/tools/new.txt`, `test_tell.kt`, `test_outward.kt`
