# feat: music for the project's demo

## Intent
Three real recordings for the project's demo, with credit to their artists, on the project's page. **Prompts summary:** real music by people, free to use, credited; not in the program itself but on the GitHub page. The owner had the three files and the credits before, and agreed.

## Design
- `https://eboudrant.github.io/wax-player/demo-music/v1/` has the three files, `list.json` (title, artist, length, size, SHA-256, licence, source, what was changed) and `CREDITS.md`.
- **An address is for good.** A published file is never changed and never goes away: something new gets a folder of its own, `v2`.
- All three are CC BY 4.0 on the artist's own page of the track. They are whole, made into smaller files (AAC, 128 kbit/s), without covers and without the text stored inside them.
- They are neither in the Docker image nor in the update's package: both take only the server's code and `static/`.
- The page's host answers byte ranges and lets every origin read.
- The web demo does not play them yet.

## Changes
- `demo/demo-music/v1/`, `demo/build.py` (copies the folder as it is).

## Verification
- `tests/test_demo_music.py`: files, list and credits agree; every published file has the checksum it had; on the page only.
- Each small file has as many samples and the same loudness as its original at 44.1 kHz; no picture, and no text but the length for playing without a gap.

## Files modified
- the files above, `tests/test_demo_music.py`, `README.md`, `CLAUDE.md`
