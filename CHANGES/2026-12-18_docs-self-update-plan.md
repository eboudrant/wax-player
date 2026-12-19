# docs: a plan for wax-player updating itself, as Roon does in Docker

## Intent
The update task of 0.9.4 works, but has to be set up in DSM and runs as root every 5 minutes. The owner wants the way Roon does it.
This is the design plan only: no code before the owner's OK.

Prompts summary:
- "is there not an easier way than running a script every 5min? seems hacky"
- "roon was different and auto update"
- A plan for the same model: the image holds the runtime and a launcher, each release's code is downloaded into a volume and run from
  there. No Docker socket, ever.

## Design
`docs/self-update.md`. In short:
- A small launcher, root in the container, starts the server as the NAS user. It fetches a release from GitHub when the page asks, checks
  its signature (`openssl`, already in the image), rehearses it, switches, and goes back if the new version ends or does not answer.
- The code lives in a volume of its own, `/code`, that the app cannot write. Not in `/data`: a root folder there can be replaced by the
  app's user.
- The image keeps the app code of its version: for the first start, offline installs, and as the last way back.
- A `runtime` number says when a release needs a new image. `tools/wax-update.sh` and the DSM task are retired.

## Changes
- `docs/self-update.md` (new): the plan, with the comparison with today's Docker Hub image, the tests, and three questions for the owner.

## Verification
- Documentation only. The facts the plan relies on were tried in throwaway containers on the 0.9.5 image: the signature check, the
  two users, the pipe across `os.execv`, the replaced folder, what Compose keeps of `/code`, the rehearsal. The plan lists what was not
  tried, first of all Container Manager on a real Synology.
- `python -m unittest tests.test_install_docs`.

## Files modified
- `docs/self-update.md` (new), `CHANGES/2026-12-18_docs-self-update-plan.md` (new)
