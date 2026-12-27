# Up next: several taps in a row change the tracks that were tapped

## Intent
**Prompts summary:** correct the small faults found by reading the page's code: tracks taken out of Up next quickly, one after the other.

## Design
- The server takes a place in the queue, and each change moves the places after it. A second tap before the first answer named an old place: the track after the wanted one went, without a word.
- Now a tap is about an entry of the queue, by the lasting number that the server gives already, and one change waits for the one before. Its place is looked up in the queue as that one left it. An entry that is gone is
  left alone, and "Move down" tapped more often than there are places stops at the end.
- A change made on another device in the very moment between can still come first. That needs the entry's number in the request: a change of its own.

## Changes
- `static/js/player.js`: `_queueChange`

## Verification
- Page test with a server that takes its time: three tracks taken out at once, a track moved down nine times.

## Files modified
- `static/js/player.js`, `tests/screenshots/views.spec.js`
