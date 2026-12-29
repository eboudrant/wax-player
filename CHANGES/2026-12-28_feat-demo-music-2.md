# feat: twelve more recordings for the project's demo

## Intent
Prompts summary: the owner wants more music in the project's demo, from the same three albums, and said yes to these twelve.

## Design
- `https://eboudrant.github.io/wax-player/demo-music/v2/` has twelve files, and a `list.json` and credits of all fifteen. The first three stay where they are: in the list they say `"in": "v1"`, the folder of a file that is not beside it. `file` is
  always a plain name.
- Nothing in `v1/` changes: a published file stays as it is under its address.
- All of them are CC BY 4.0, looked at on each artist's page. The files are made smaller (AAC, 128 kbit/s), nothing is cut.
- 18.6 MB more in the repository. They are on the page only, in no image and no release.

## Changes
- `demo/demo-music/v2/`; `README.md` links to the credits of all of them.

## Verification
- `tests/test_demo_music.py`: files, list and credits agree in both folders; the later list says the same of the first three; every published file has the checksum it had.

## Files modified
- the files above, `CLAUDE.md`
