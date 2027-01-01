# The player: two things at the same moment

## Intent
Prompts summary: the server was read through for what goes wrong when two things happen in the same moment. These are the player's.

## Design
- Where a track is at this moment is kept as one value that never changes and is put in place of the one before. A seek, a pause or the end of a calibration in the moment in which it was read could end the
  thread that follows a device: it was not followed any more until the next start. An error about when to look again does not end that thread either.
- Stop, and going to sleep, look once more whether something else was asked for since, as Pause did: an album chosen in that moment goes on playing.
- A device that is being sent to sleep is woken again for music that is chosen in those seconds; its other buttons do not wait for the power. A Pause or a Stop in that moment does not keep it awake.
- Two choices of a device in a row: the second takes along what the first did, and never what somebody else plays there.
- A track that is to go on at its place does not hand that place to an album chosen just then.
- Two devices chosen one right after the other: the music goes to the second, also when it has just left for the first. Of two choices that leave the same device one is done after the other; another room does not wait.
- Of two looks at a device at once, the one that began earlier and ends later is dropped: the page does not jump back a track.
- A Sonos group that hands over its music, seen by two looks at once: the queue goes along once, and is not lost.
- Music that is on its way to another device does not take the place of an album that somebody began there meanwhile: it goes on where it was.
- A look at a device that fails after a later one went well no longer says "not connected".
- What another request may take away meanwhile (the sleep timer, the group of a speaker, the queue) is read once.

## Verification
- `tests/test_player_logic.py`, `tests/test_zones.py`, `tests/test_sonos.py`: each of these moments made to happen; they fail on the code as it was.

## Files modified
`server/player.py`, `server/calibrate.py`, `server/sleeptimer.py`, `tests/test_player_logic.py`
