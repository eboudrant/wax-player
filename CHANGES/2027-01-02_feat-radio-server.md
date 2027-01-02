# Radio stations of one's own, the server's part

## Intent
The owner: an experiment, as podcasts are, to add a radio station by its address and listen to it live. No waveform, no bookmarks, no download.

## Design
- Off until an admin turns it on. The server knows no station by itself, and nothing of a station is kept or recorded.
- Stations are the house's. Only who may change the settings adds them and sees their addresses, which are in no list, error or log.
- https only, through the way out that podcasts take. MP3 and AAC, told by what the bytes are; a file, a web page and HLS are refused with a sentence.
- For the queue a station is another source on the device: it waits as it is, nothing is counted, and Play goes on with it once the radio was stopped. Pause is stop.
- One line to a station however many rooms play it, two stations at most, five seconds in memory and nothing on disk.

## Changes
- Kotlin server only: `radio.kt`, `radiorelay.kt`, `radiosound.kt`, two kinds in `outward.kt`; `server-kotlin/shared/radio.md`.
- A new table in `user.db`, `u.radio_stations`: so the stations with their addresses are in each backup, also on Google Drive.

## Verification
- `test_radio.kt`, `test_radiorelay.kt`, `test_radiosound.kt`, compiled and run by GitHub only, with invented stations.

## Files modified
- `server-kotlin/`
