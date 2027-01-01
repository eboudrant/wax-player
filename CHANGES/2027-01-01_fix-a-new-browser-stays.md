# A browser that opens at the same moment as another keeps its player

## Intent
Prompts summary: with many browsers at once one of them lost its player now and then, and could not play until its page was loaded again.

## Design
- A browser is forgotten when nothing was heard of it for long. One that was added a moment ago and has not said anything yet counted as never heard of: when another one was added in that moment, it was
  forgotten at once. It counts from when it was added now. One that said that it closes goes, as before.

## Verification
- `tests/test_browser.py`: the two cases.

## Files modified
`server/browser.py`, `tests/test_browser.py`
