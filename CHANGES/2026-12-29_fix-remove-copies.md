# fix: removing a copy that is made of links, and the cover that was chosen for it

## Intent
Prompts summary: look over the server for real faults, first where one would cost data.

## Design
- When the files of one copy were links to those of the other, Settings > Tidy up moved the files behind the links: the only real ones, also those of the copy to keep. Now a copy with a link in it is not removed, nor one that the copy to keep leads to; the page says why. The file itself is asked whether it is the same, as one place can be spelled in several ways. Copies made of real files are removed as before, also hard links: the other one stays.
- A cover that somebody chose for the copy that goes now wins over one that wax-player found by itself for the copy that stays. It was forgotten, and so was its picture in later backups. When both were chosen, the one of the copy that stays is kept, as before. A folder that was renamed had this rule already; it is in one place now. It counts for the same album only, not for a single that joins another album.
- Not looked for: links in a third album that lead to the files that go. They are in the trash until it is emptied.

## Changes
- `server/trash.py`: `plan`; `server/userdata.py`: `move_album_keys`; `server/moved.py`: the rule was here

## Verification
- `tests/test_trash.py`: links both ways, to another album, a folder that is a link, a music folder that is one; covers chosen for one and for both

## Files modified
- the files above
