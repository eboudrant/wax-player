# A device that stays at home can still tell its server

## Intent
A device that never leaves home lost the proof that this is its server after 90 days, and every device lost it while the port for outside was closed.
**Prompts summary:** the proof does not depend on when the key was last used outside; whoever can get one is in the list at home and can be removed there.

## Design
- `prove` no longer looks at the last use, nor at the switch "Open to the outside". It gives no access and is not a use of the key: whoever asks shows none.
- Outside nothing changes: a key that nobody used for 90 days does not get in.
- Such a device stays in the list at home, says so, and has its button Remove, also while the set-up is not whole. Before, it was hidden there. Without a PIN that list is
  closed, so there is no proof either.
- `hello` goes on naming `proves` always. It is proved by nothing, so a client must not go by what is missing in it.
- `shared/README.md` says what a client does without a proof: the PIN of the admins, and what it gave, wait for a proof or for the person's word.

## Changes
- `server/invitation.py`: `prove`, `public` (`unused`). `static/js/outside.js`: the line of such a device; it is not counted as signed in.

## Verification
- `tests/test_invitation.py`: a proof while the port is closed, and after 91 days without any change to the file; no way in outside; no proof once it is removed or its key is deleted.
- A page test reads the line and finds its button.

## Files modified
- `server/invitation.py`, `static/js/outside.js`, `shared/README.md`, `tests/test_invitation.py`, `tests/screenshots/views.spec.js`
