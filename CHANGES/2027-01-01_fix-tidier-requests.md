# Tidier requests

## Intent
Prompts summary: five corrections from a review of how requests come in and how the services on the internet are asked.

## Design
- Requests with broken header lines are refused with 400, at both ports, before anything is looked up. Lines may end with CRLF or with LF, all in the same way, as an old
  player may send them. A request without a version is refused too.
- One way to ask the services that the server knows by name (`server/fetching.py`): https at each step, a limit to the size of each answer, and one kind of error for all that can go wrong.
  With a token along, no redirect is followed.
  A backup that comes back from Google Drive has the size that the Drive's list says, and is written to the disk as it comes, no longer held in memory.
- An answer of another Wax Player that cannot be read counts as none, and the device is followed as before.
- Each change of files has one answer, and a line without its numbers is a 400.

## Changes
- `Handler.parse_request`, `access.broken`, `server/fetching.py`; `covers`, `metadata`, `discogs`, `gdrive`, `signin` and `updates` ask by it.

## Verification
- `tests/test_door.py`, `tests/test_requests.py`: broken lines at both ports by a plain socket, and what players ask as before.
- `tests/test_fetching.py`: where an answer leads, sizes, answers cut off. Each service was asked once for real: MusicBrainz, the Cover Art Archive, iTunes, Deezer, Wikidata,
  Wikipedia and GitHub answer as before. Discogs and Google Drive were tried against pretend ones only.
- `tests/test_gdrive.py`: a backup of 9 MB comes back whole.
- `tests/test_otherserver.py`: three answers that cannot be read.

## Files modified
`server/fetching.py`, `server/handler.py`, `server/door.py`, `server/access.py`, `server/covers.py`, `server/metadata.py`, `server/discogs.py`, `server/gdrive.py`, `server/signin.py`,
`server/updates.py`, `server/otherserver.py`, `server/tracktitles.py`, `server/trash.py`, `CLAUDE.md`, `tests/`
