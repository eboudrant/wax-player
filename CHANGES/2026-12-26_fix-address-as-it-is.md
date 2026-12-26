# The address that was refused is shown as it is

## Intent
Whoever signs in from outside with an account that is not on the list is told so, with the address they used. Through a Cloudflare Tunnel the page said
"[email protected]" in its place.
**Prompts summary:** seen with an account that is not on the list. To be corrected in the server, so that nobody has to look for a switch at Cloudflare.

## Design
Cloudflare hides addresses in pages from programs that collect them, and adds a script that shows them again. Our sign-in page lets no script run. Its
documentation names two ways to leave a page as it is, and we use both:
- `Cache-Control: no-transform` on the two pages that the port for outside sends. It also forbids any other change to them on the way.
- `<!--email_off-->` round the address, for a proxy that does not go by the header.

The rest of the app gets addresses as JSON, which Cloudflare leaves alone. The app's page is compressed by wax-player itself, so it stays small; the
sign-in page goes out a few KB larger than Cloudflare would have made it.

## Changes
- `server/door.py`: `AS_IT_IS`, for the sign-in page and the app's page outside.

## Verification
- `tests/test_signin.py` and `tests/test_outside.py` read the header of both pages and the address. All the Python tests pass.
- Not tried through Cloudflare yet: that needs a server with this change that is reached that way.

## Files modified
- `server/door.py`, `tests/test_signin.py`, `tests/test_outside.py`
