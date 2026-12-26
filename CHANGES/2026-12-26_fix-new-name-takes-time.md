# A new name is not called wrong

## Intent
A name made a few minutes ago worked from outside, while "Check the address" said that the server does not find it, and asked about the spelling.
**Prompts summary:** what is "check the address"? It is on error even if it seems to work.

## Design
- A router and a computer remember for a while that a name was not there. The server at home then cannot find it, though everybody else can. The page now says so first, and asks to check again later.

## Changes
- One sentence in Settings > Outside, and its line in the guide.

## Verification
- The page test of that sentence.

## Files modified
`static/js/outside.js`, `docs/listen-from-outside.md`, `tests/screenshots/views.spec.js`
