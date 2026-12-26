# wax-player looks where the address for outside leads

## Intent
Whoever opens wax-player to the outside should see at once whether the address leads to the right port.
**Prompts summary:** when the switch goes on, and by a button later, the server asks its own address and says plainly when home's port answers there. Only the name typed in Settings, nothing private told, and "could not be checked" where it cannot see.

## Design
- The server asks its address with a number made for this one request, and looks at **which of its two ports the number arrives at**. What the answer says does not count, since anybody may be answering.
- It asks every address of that name by https, and by http at port 80 and at home's port. It follows no redirect, uses no proxy of the machine, and sends nothing but the number and `User-Agent: wax-player`.
- It sees the way from inside the house only. Where that way ends in the house, at somebody else or nowhere, it says **could not be checked** and sends one to a phone. Also when all is right it asks for the phone once.
- A certificate that browsers do not trust is said, and does not keep it from looking where the address leads.
- All is right only when every way was looked at: with several addresses, or somebody else at home's port of that name, it says that not all could be checked.
- The line stays in the page while the server looks, so whoever types beside it goes on.
- One check at a time, nine seconds at most. An admin's, at home. The result is kept until the server stops or the address changes.
- Off like the rest: without `OUTSIDE=1` there is no such page.

## Changes
- `server/outsidecheck.py`, `POST /api/outside/check`, and `check` and `home_port` in `/api/outside`.
- Settings > Outside: a line under the switch, and **Check the address**.
- The guide says what each answer means.

## Verification
- `tests/test_outsidecheck.py`: pretend proxies that lead to each port, that say who asks or say nothing, that send elsewhere or never answer, and a certificate nobody trusts.
- A page test goes through every answer.
- Not tried: a real router and proxy.

## Files modified
`server/outsidecheck.py`, `server/handler.py`, `server/door.py`, `static/js/outside.js`, `static/js/settings.js`, `docs/listen-from-outside.md`, `CLAUDE.md`, `tests/test_outsidecheck.py`, `tests/test_admins.py`, `tests/screenshots/`
