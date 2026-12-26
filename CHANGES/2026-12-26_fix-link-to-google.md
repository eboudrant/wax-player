# A link to Google's page, in the step for Google

## Intent
Settings > Outside asks for a sign-in made at Google, and left it to people to find the page.
**Prompts summary:** at the Google step, it would be nice to have a link to Google's page.

## Design
- The link leads straight to the list of sign-in clients, not to the console's first page, and the line beside it says what to press there. Google asks for a project first when there is none.
- The same line shows later, where the client is changed.
- Google is not told which address the link was pressed on (`noreferrer`): that is the home's own.

## Changes
- The line for Google says which of Google's fields it is for: there are two for addresses.
- A line in the step for Google, and the same address in the guide.

## Verification
- A page test for the link. The address answers and asks for the Google sign-in.
- Looked at in a browser, on a desktop and on a phone's size.

## Files modified
`static/js/outside.js`, `docs/listen-from-outside.md`, `tests/screenshots/views.spec.js` and its pictures
