# The picture tests of the history no longer fail now and then

## Intent
The picture of the history with incognito on failed at times on a phone's size, with nothing changed.
**Prompts summary:** a small pull request of its own for the picture test that fails now and then.

## Design
- The drawer slides in under the pointer. When it stopped, the pointer could still count as over the tab "Album", which was then lit in the picture: 100 pixels.
- The pointer goes to the corner before the picture is taken, as in the other picture tests. The same for the picture of the history without incognito, made the same way.

## Changes
- Two tests. The app and the pictures stay as they are.

## Verification
- The two pictures of the failed run differ from the right one in the word "Album" only.
- The page tests on GitHub.

## Files modified
`tests/screenshots/views.spec.js`
