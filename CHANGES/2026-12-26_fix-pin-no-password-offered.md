# A PIN is no password

## Intent
Setting the admin PIN, the browser offered to make up a password for it.
**Prompts summary:** the PIN's field suggests a password, for a PIN.

## Design
- Browsers do that in password fields, also with `autocomplete` off. The PIN's field is a plain one now, whose digits show as dots by the page's own style.
- A browser without that style keeps the password field: better an offer too many than a PIN that everybody can read.
- The fields for secrets of other services stay password fields: a browser may keep what stands in a plain field, to bring a page back.

## Changes
- The PIN's field, for setting, changing and typing it. Password managers are asked to leave it alone.

## Verification
- A page test: the field is a plain one and shows dots.
- Set in a browser on an invented library: dots, and only 4 to 12 digits are taken, as before.

## Files modified
`static/js/admins.js`, `static/styles.css`, `tests/screenshots/views.spec.js`
