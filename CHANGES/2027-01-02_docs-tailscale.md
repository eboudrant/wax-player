# The guide says how to listen over Tailscale

## Intent
The guide for Wax Everywhere named Tailscale for who listens alone, and not how. Asked for by the owner.

## Design
- A short part near the top: what to install, what to open, that no https is needed, and never Funnel for port 8780.
- Tailscale Serve is left out: nobody has tried it.

## Verification
- The home port, asked with a Tailscale address, a `.ts.net` name and the short name, from a Tailscale address and from the NAS itself: answered each time, also once Wax Everywhere is on.
- Tried over a real Tailscale network by its address, not yet by its short name. The long name did not open there: the browser turned it into https. The rest is from Tailscale's own pages.

## Files modified
- `docs/listen-from-outside.md`, `README.md`
