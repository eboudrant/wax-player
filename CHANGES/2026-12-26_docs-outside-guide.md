# The guide for listening from outside

## Intent
How to set up the sign-in with Google, for somebody who is no programmer.
**Prompts summary:** the sixth step of the plan: the guide, with the check with a phone, and how to close it again.

## Design
- One page, in the order one does it: take the old way away, turn the second port on, Google, who may come in, the proxy, then a check with a phone off the Wi-Fi.
- Four ways for the proxy: Synology's own, Caddy, nginx, Cloudflare Tunnel.
- It says what is never to be shown to anybody, how to close it for now and for good, and what each message means.
- **It is linked from nowhere** and says at its top that it is not ready to use: nothing of it was tried with Google, a real proxy or a phone away from home. A test keeps it so.
  With the link, two lines of the README change too: a name of one's own over https then needs `ALLOWED_HOSTS` as well.

## Changes
- `docs/listen-from-outside.md`, `docs/PLAN.md` (the way in is port 8782 now), `CLAUDE.md`.

## Verification
- `tests/test_outside_guide.py`: ports, buttons, messages and file names in the guide are those of the app.
- What it says of Google, Synology, Caddy, nginx and Cloudflare comes from their own pages, read on 26 December 2026. Not tried.
- Somebody else then read it against the code and those pages. Corrected most of all: how to see that port 8780 is closed, what else a NAS opens with port 443, and the table of what can go wrong.

## Files modified
- `docs/listen-from-outside.md`, `docs/PLAN.md`, `CLAUDE.md`, `tests/test_outside_guide.py`
