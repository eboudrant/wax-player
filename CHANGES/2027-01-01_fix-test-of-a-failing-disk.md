# A test that failed now and then

## Intent
`test_a_disk_that_fails_while_it_is_handed_on` failed about once in eight runs, for no fault of the program: it held up the checks of a release.

## Design
The pretend disk failed for whoever opened the file first. That is mostly the thread that hands the file on to ffmpeg, as meant, but sometimes the one that
looks what kind of file it is. Now it fails for the first of the two only.

## Verification
24 runs, one after the other.

## Files modified
- `tests/test_episodewave.py`
