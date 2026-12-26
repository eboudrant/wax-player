# Google's JSON file fills in the sign-in

## Intent
Google offers a file with the client ID and the secret in it. Settings > Outside asked to copy the two by hand.
**Prompts summary:** Google proposes to download a JSON, it would be nice to load it from a file or the clipboard. The plan was shown first and approved.

## Design
- **A file or its text.** The file is chosen, or dropped on this page of the settings; there a file is never opened by the browser, which would show the secret. Its text can be pasted into either field: a button that reads the clipboard would not work at home, where the page is plain http.
- **The page reads it.** Only the ID and the secret are sent, with Save, as when they are typed. The server and what it stores are the same as before.
- **The file is checked.** It lists the addresses that Google leads back to, so the page says when the line of this server is not among them. It also says when the sign-in is of another type, when the file has no secret, and when it is another file.
- **The secret is in the file:** the page asks to delete it from the downloads.

## Changes
- A button and a line in the step for Google, a sentence in the guide.

## Verification
- A page test with invented files: chosen, pasted and dropped, the wrong ones too.
- Looked at in a browser, on a desktop and on a phone's size.

## Files modified
`static/js/outside.js`, `static/index.html`, `docs/listen-from-outside.md`, `tests/screenshots/views.spec.js` and its pictures
