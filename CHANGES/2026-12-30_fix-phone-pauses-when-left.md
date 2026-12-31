# Back to the queue of all, the phone falls silent

## Intent
Prompts summary: a try of the change before ("a phone, tablet or browser is a device for itself only") with a client. With one queue for every device, somebody who played on their own phone
and went back to a device at home that plays heard both, and the Pause button was for the device at home only.

## Design
- The music of the phone pauses there, and keeps its queue and its place.
- With a queue for each device nothing changes: there two devices may play, each with its own.

## Changes
- `server/player.py` (`choose`).

## Verification
- `shared/cases/own-device.json`: two cases say it now. They failed before.

## Files modified
- `server/player.py`, `shared/cases/own-device.json`
