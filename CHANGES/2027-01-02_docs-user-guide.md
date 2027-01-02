# A user guide for the server and the web app

## Intent
Prompts summary: a manual for the server and the web app, both in one, old school, like the one that comes with electronic equipment, with the hidden functions to discover.

## Design
- One text, `manual/guide.md`, and a few diagrams made by code: two of the network, and the library and Now Playing with a number at each control. No other artwork; the covers in them are empty squares. `manual/make.py` makes one HTML file, a web reader, and a PDF from it. `--site` writes one version for a website.
- 32 pages in A5, in two chapters: the server, then the web app, which begins with twelve hidden functions to find and tick off. Then troubleshooting, specifications, and an index that makes itself.
- It tells only what the released server has. What an experiment still lacks there, such as lyrics, comes with the version that has it.
- No page and no PDF in git, and nothing of it in an image or a release's zip.

## Verification
- `tests/test_manual.py`: every word in quotation marks is in the web app, every variable in `docs/configuration.md`, every drawing is shown, the pages make a booklet.
- The text read against 27.7.0, its mistakes corrected. Each page looked at.
- Not tested: each step on a running server, a screen reader, the PDF on paper.

## Files modified
- `manual/`, `tests/test_manual.py` (new), `.gitignore`, `.dockerignore`, `CLAUDE.md`
