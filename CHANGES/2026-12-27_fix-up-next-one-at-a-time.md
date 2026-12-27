# Up next: several taps in a row change the tracks that were tapped

## Intent
**Prompts summary:** correct the small faults found by reading the page's code: tracks taken out of Up next quickly, one after the other.

## Design
- The server takes a place in the queue, and each change moves the places after it. A second tap before the first answer named an old place: the track after the wanted one went, without a word.
- Now a tap is about an entry of the queue, by the lasting number that the server gives already, and one change waits for the one before. Its place is looked up in the queue as that one left it. An entry that is gone is
  left alone, and "Move down" tapped more often than there are places stops at the end.
- Shuffle, "Play next", "Add to queue" and "Clear" stand in the same row. After a failed answer the list is read again before the next change, as it may have been done all the same. A change without an answer for 20 seconds
  has failed and lets the next one go. One that waited while another device was chosen is dropped, and said.
- A track that is tapped to play waits for the changes before it, and none waits for it: it moves nobody's place, and a device that wakes up takes long.
  The server notes which track it is before the device wakes up. When another one is tapped meanwhile, only the last plays.
- The page asks the server what plays, again and again; one answer that never came stopped it until the page was shown anew. It waits ten seconds now.
- A change made on another device in the very moment between can still come first, and a browser that sends a cut request again has it done twice. That needs the entry's number in the request: a change of its own.

## Changes
- `static/js/player.js`: `_queueChange`, `_inQueueTurn`

## Verification
- Page test with a server that takes its time: three tracks taken out at once, a track moved down nine times, a lost answer, a tap right after Shuffle.

## Files modified
- `static/js/player.js`, `static/js/api.js`, `server/player.py` (`jump`), `tests/test_sleep.py`, `tests/screenshots/views.spec.js`
