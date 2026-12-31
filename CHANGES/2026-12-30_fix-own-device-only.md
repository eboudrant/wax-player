# A phone, tablet or browser is a device for itself only

## Intent
Prompts summary: devices that run Wax Player themselves "should only be visible from locally, from the player". With "One queue for every device", music could be started on a phone
that somebody else holds.

## Design
- With a queue per device, and "Automatic", it was so already. Now it is in every setting: nobody else is shown a phone, tablet or browser, chooses it, or plays on it by naming it.
- With one queue for every device, the device of all is one at home. Who plays on the phone in their hand has a queue of their own there, and the one for all stays as it is.
  Going back to a device at home, the music that plays goes along, unless that device plays already: as in the other settings.
- When a phone had been the device of all before this version, everybody is on a device at home again after the update: the one whose queue changed last. Nothing starts by itself,
  and the phone keeps its queue.
- Coming back from the phone, one queue moves, never two after each other: the one for all when it plays, else the music of the phone. A device that does not wake up costs nobody a queue.
- The settings of a phone, tablet or browser (highest volume, power, sleep) are changed only from itself, as its levelling and meters already were.
- After the update the server looks for the last device at home until it is there, also when only its number is known.
- Nothing is new in the API. A client goes by the `zone` of the answers, as before.

## Changes
- `server/player.py` (`default_udn`, `zone_for`, `choose`, `set_queue_mode`, `start`), `server/renderers.py` (the list), `server/browser.py`, `server/handler.py` (settings of a device).
- The help of the setting says it.
- The rule for every client: `shared/cases/own-device.json`.

## Verification
- `tests/test_own_device.py`: two pretend clients and two pretend devices go through the cases in every setting. With one queue for every device they failed before.
- The tests of a queue that a device takes back use two devices at home now.

## Files modified
- `server/player.py`, `server/renderers.py`, `server/browser.py`, `server/handler.py`, `server/settingslist.json`, `static/js/settings.js`
- `shared/cases/own-device.json`, `shared/README.md`, `tests/`
