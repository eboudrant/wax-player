# fix: what the first install on a real Synology taught

## Intent
The `install-on-synology` skill was used for the first time, on the owner's NAS (DSM 7.2.2), in DSM's pages. It worked, with three
surprises: the project file was saved empty, the music could not be read, and no player was found. Version 0.9.2.

Prompts summary:
- "nas is ready", "Yes, create it", "Done, saved".

## Design
- **Players are searched for on the house's networks**, every one of them, and not on a VPN or Docker's own networks. The
  system's preferred network was used before, which is the VPN on a NAS that has one. The address of the media for each player
  was already right.
- **The setup wizard opens the folder picker on the music folder**, not on the home folder (`/app` in the container).
- **The guide and the skill** say what DSM really does:
  - the user needs a permission of its own on the music share: through the administrators group is not enough;
  - the text of the project must be pasted, and DSM says under the editor when it has none;
  - an update needs the project stopped, as its file cannot be changed while it runs;
  - the summary shows none of the settings, so the skill shows them before, and asks once;
  - an administrator's account, a large page, Properties closed with Cancel, the time zone in Info Center.

## Changes
- `server/upnp/ssdp.py` (`lan_ips`), `server/renderers.py` (`search`), `server.py` (`lan_ip`), `static/js/setup.js`
- `skills/install-on-synology/SKILL.md`, `docs/install-synology.md`, `docs/nas-deployment.md`
- Version 0.9.2: `.claude-plugin/plugin.json`, `docker-compose.synology.yml`, `skills/install-wax-player/SKILL.md`

## Verification
- `tests/test_lan.py` (7): a NAS with a VPN and Docker networks, two networks, a cable and Wi-Fi on one network, only a VPN, the
  search on each network, a network that refuses.
- On Linux in a container with two networks, and on Docker's host network: the right addresses.
- The wizard's page test checks which folder is asked for. Setup wizard screenshots: 8 pass, no visual change.
- The player search was not tried on the NAS yet: that comes with the update to 0.9.2, which also tries the skill's update steps.

## Files modified
- The files above, `tests/test_lan.py`, `tests/screenshots/views.spec.js`
