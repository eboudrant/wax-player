# wax-player as a Synology package: the plan

Status: **a plan, waiting for the owner's OK.** Nothing is built. Every fact below is marked in [What is verified](#7-what-is-verified-and-what-is-not).

## In short

- One file, `wax-player-synology.spk`, on each GitHub release. In DSM: **Package Center > Manual Install**, choose the file, choose the music
  folder, done. wax-player then has its icon in DSM's menu, and Start, Stop and Uninstall in Package Center.
- The package is **a thin wrapper**, well under 1 MB. It carries a compose file for the image we already publish, and Container Manager does the rest.
- **One question at install: which shared folder has your music.** The user, the permission, the data folder and the time zone follow by themselves.
- **Updates stay as they are**: from Settings > Updates, or at night. The package itself changes about once a year, with a new Base.
- Uninstalling never touches the music, and keeps wax-player's data unless you say otherwise.
- **First a trial on the NAS**, before the real code: Synology's guide leaves eight questions open that only a NAS can answer.

What stays less than a real Package Center app: DSM shows a warning about an unknown publisher at install, and wax-player does not appear
in Package Center's search.

### Five things to decide

| | Question | My pick |
|---|---|---|
| 1 | Do the trial on your NAS first, next to the wax-player that runs there, on another port and with its own data? | Yes |
| 2 | The package's version: the app's, or the Base's? | The Base's: `2026.1.0-0001`. The app updates itself, so the app's number would be wrong in Package Center within days |
| 3 | A shared folder `wax-player`, made by the package, for the backups? | Yes. The data itself lives in the package's own folder, which File Station does not show |
| 4 | Your own NAS: move it to the package once it works? | Optional. The project you have keeps working and keeps its updates |
| 5 | A package source, so that wax-player is listed in Package Center? | Later, once the package has worked for a while |

## How it works

```
 wax-player-synology.spk
   the wizard        "Which shared folder has your music?"
   conf/resource     read permission on that folder  -> DSM
                     port 8780, for the firewall      -> DSM
                     the compose file                 -> Container Manager
                                                           |
                                            image eboudrant/wax-player:base-2026.1
                                              launcher (root in the container), updates as today
                                              server   (runs as the package's own user)
```

DSM 7 does not let a third-party package run anything as root. A package asks for what it needs in `conf/resource`, and DSM's "workers" do
it. One of them, [Docker Project](https://help.synology.com/developer-guide/resource_acquisition/docker-project.html), comes with Container
Manager: it makes a project from a compose file at install, starts and stops it with the package, and deletes it at uninstall.

## 1. What is in the file

```
wax-player-synology.spk            a plain tar
  INFO                             name, version, what it needs
  PACKAGE_ICON.PNG                 64 x 64
  PACKAGE_ICON_256.PNG
  LICENSE
  conf/privilege                   run as the package's own user
  conf/resource                    what DSM and Container Manager do for it
  scripts/                         preinst, postinst, preuninst, postuninst, preupgrade, postupgrade, start-stop-status
  WIZARD_UIFILES/                  install_uifile, upgrade_uifile, uninstall_uifile
  package.tgz                      unpacked into /var/packages/wax-player/target
    project/compose.yaml
    ports/wax-player.sc
    ui/config, ui/images/          DSM's menu entry, 16 to 256 pixels
    empty/                         an empty folder, see "The music folder"
    music, backups                 two links to empty/
```

### INFO

```ini
package="wax-player"
version="2026.1.0-0001"
displayname="wax-player"
description="Your music library, played on the network players of your home."
arch="noarch"
os_min_ver="7.2-69057"
install_dep_packages="ContainerManager>=20.10.23-1432"
maintainer="eboudrant"
maintainer_url="https://github.com/eboudrant/wax-player"
support_url="https://github.com/eboudrant/wax-player/issues"
adminprotocol="http"
adminport="8780"
checkport="yes"
dsmuidir="ui"
dsmappname="com.github.eboudrant.waxplayer"
checksum="<MD5 of package.tgz>"
```

- `os_min_ver` is DSM **7.2.1**: Synology says the Docker Project worker exists since then. The guide for the project by hand keeps 7.2.
- `noarch`: the package has no program in it. The image exists for Intel/AMD and 64-bit ARM. A NAS that cannot run it has no Container
  Manager either, and the dependency stops the install there.
- `checkport`: DSM refuses the install when something already listens on 8780, such as a wax-player installed by hand. That is what we want.

### conf/privilege

```json
{ "defaults": { "run-as": "package" }, "username": "wax-player", "groupname": "wax-player" }
```

DSM makes this user at install. Scripts run as it, and so does the server in the container.

### conf/resource

```json
{
  "data-share": {
    "shares": [
      { "name": "{{wizard_music_share}}", "permission": { "ro": ["wax-player"] } },
      { "name": "wax-player", "permission": { "rw": ["wax-player"] } }
    ]
  },
  "port-config": { "protocol-file": "ports/wax-player.sc" },
  "docker-project": {
    "projects": [
      { "name": "wax-player-package", "path": "project", "build_params": { "force_pull": true, "build": false } }
    ]
  }
}
```

- **`data-share`** gives the package's user a read permission of its own on the music folder: exactly step 1 of today's guide, and the one that
  goes wrong most often. `{{...}}` is replaced by the wizard's answer. The second folder is for the backups (decision 3).
  DSM makes a shared folder that does not exist, so the wizard offers a list, not a text field: a typing mistake would give an empty folder.
- **The project's name differs from `wax-player`** on purpose. The worker "creates or updates" the project of that name: with the same name,
  installing the package would take over a project made by hand, and uninstalling it would delete that.
- **`force_pull`**: an upgrade of the package fetches the image again even though its name, `base-2026.1`, is the same.

### Ports

Only `8780/tcp`, in `ports/wax-player.sc`, with `port_forward="no"`: wax-player has no login, so DSM's router page must not offer it.
**8781 is not needed**: it was meant for UPnP events, but the server asks the player instead and listens on no second port. Discovery uses UDP 1900,
which DSM's own media server uses too, so the package does not claim it. The guide's firewall note stays.

### DSM's menu

```json
{ ".url": { "com.github.eboudrant.waxplayer": {
    "type": "url", "title": "wax-player", "desc": "Music library and player", "icon": "images/wax-player_{0}.png",
    "protocol": "http", "port": "8780", "url": "/", "allUsers": true } } }
```

It opens `http://<the NAS address you are using>:8780`. Through QuickConnect or a reverse proxy it does not work; those have their own
section in the guide.

### The wizard

One page at install:

> **Your music**
> Shared folder: [ music ▾ ]
> wax-player only reads it. It cannot change or delete a file.

The list comes from DSM (`api_store` with `SYNO.Core.Share`, the way other third-party packages do it; not in Synology's guide). A folder
inside the shared folder is chosen afterwards in wax-player itself.

What it does **not** ask, compared with the compose file:

| | By hand | In the package |
|---|---|---|
| `PUID`, `PGID` | who made the data folder | not needed: the image runs as the owner of `/data`, which is the package's user |
| `TZ` | typed | the NAS's own time zone: `/etc/localtime` is mounted read-only, with `TZ=:/etc/localtime` |
| Data folder | made in File Station | `/var/packages/wax-player/var`, made by DSM for each package and kept when it is upgraded |
| `HTTP_PORT` | 8780 or another | 8780. A NAS that needs another port uses the project by hand |

### start-stop-status

`start` and `stop` do nothing: Container Manager does it. `status` asks Container Manager whether the container runs
(`docker_inspect`, as in Synology's example), and if that tool cannot be used, whether `http://127.0.0.1:8780/api/status` answers.

## 2. The compose file

```yaml
services:
  wax-player:
    image: eboudrant/wax-player:base-2026.1
    container_name: wax-player-package
    network_mode: host
    restart: unless-stopped
    environment:
      - TZ=:/etc/localtime
      - HTTP_PORT=8780
      - WAX_PACKAGE=synology
      - BACKUP_SHARE=/backups
    volumes:
      - /var/packages/wax-player/target/music:/music:ro
      - /var/packages/wax-player/target/backups:/backups
      - /var/packages/wax-player/var:/data
      - /etc/localtime:/etc/localtime:ro
      - wax-player-code:/code
volumes:
  wax-player-code:
```

The same image, host network, read-only music and volumes as `docker-compose.synology.yml`. A test compares the two, with the differences above
written down in it.

### The music folder

**The compose file cannot simply contain the wizard's answer.** Synology documents `{{...}}` for `conf/resource`, not for the compose file, and
the worker creates the project *before* our `postinst` script runs, so that script is too late to write it.

So the compose file always names the same path, `target/music`, a link. In the package it points to an empty folder. `postinst`
points it at `/var/packages/wax-player/shares/<the chosen folder>`, which DSM keeps up to date, and only then does DSM start the project.
Tried here with Docker Engine 24 and Compose: the container is created first, the link is changed, and the started container sees the new folder.

- The answer is kept in the package's `etc` folder. `postinst` sets the link again at each upgrade, as `target` is replaced.
- The server in the container cannot change the link: it sees `/data`, `/music`, `/backups` and `/code`, never `target`.
- If the trial shows that the worker fills in `{{...}}` in the compose file too, the links go away.

### Updates

Nothing changes in the launcher. It is root **inside the container**, which DSM's rule about root does not concern: Container Manager
runs the container, not the package. No Docker socket.

- **Update**, **Go back** and **Install new versions at night** work as today, and DSM sees none of it.
- The code stays in the volume `wax-player-code`, root's, out of the server's reach.
- **Restarting or stopping the package keeps that volume.** An upgrade of the package deletes the project and makes it again, and the guide does not
  say whether volumes go too. Either is safe: without the volume the image's code runs, and `force_pull` has just brought the image
  with the last release in it.
- So **upgrading the package also brings the latest app**, a large change included. The upgrade wizard says so.

### Small changes in wax-player itself

App code only, no new Base:

1. With `WAX_PACKAGE=synology`, Settings > Updates explains a new Base with "download the package and install it over this one", with the link,
   instead of the three Container Manager steps.
2. `BACKUP_SHARE` is the default backup folder. Not the existing `BACKUP_DIR`: for that one the image's start script also
   gives the whole folder to its user, which is wrong for a shared folder.
3. The folder's real path (`/volume1/music`, today `MUSIC_DIR_DISPLAY`) read from a small file that the package writes in `/data`.

## 3. Upgrade, uninstall, moving

**Upgrade** (a newer `.spk` over the installed one). DSM stops the package, replaces `target`, makes the project again and starts it. `var` and
`etc` stay. wax-player backs its data up before a new version opens it, as always.

**Uninstall** asks one question, with the safe answer chosen:

> ( ) Keep my likes, plays, tags and settings, for another install *(chosen)*
> ( ) Delete them too

| | Keep | Delete |
|---|---|---|
| Music | untouched | untouched |
| Permission on the music folder | stays, for a user that no longer exists | the same |
| Container, project, `/code` | removed | removed |
| Data, `var` | **kept** | removed by `postuninst` |
| Shared folder `wax-player`, with the backups | kept | kept: DSM never removes a shared folder, and the page says so |

**From a project made by hand** to the package, about ten minutes, no typing:

1. Settings > Backup > **Back up now**, and download it.
2. Container Manager: **Stop** the project. Do not delete it yet.
3. Install the package, with the same music folder.
4. In File Station, copy the backup into the `wax-player` shared folder. Settings > Backup > **Restore**.
5. A few days later, delete the old project.

Likes and plays follow, as they are kept by path inside `/music`. To go back: stop the package, start the project.

## 4. Building it

- **`packages/synology/`** holds the parts as plain files, so that they can be read and reviewed: `INFO.in`, `conf/`, `scripts/`, the wizards, `ui/`, icons.
  The PNGs are made by `tools/icon_files.py` from the one drawing, `tools/icon/icon.svg`, and committed, as in `static/icons/`.
- **`tools/make_spk.py`**, standard library only: fills in the version and the image's name from `launcher/runtime.json` and `versions.BASES`, makes
  `package.tgz` and the outer tar. Fixed dates and owners, so the same commit gives the same bytes. Synology's own toolkit (a Linux system
  with root) is not needed for a package without programs.
- **`tests/test_spk.py`**: the layout; INFO's required fields and version format; the MD5; scripts that are executable and pass `sh -n`; JSON that
  parses; icon sizes; no `..` and no stray files; the compose file against `docker-compose.synology.yml`; two builds that are equal; and
  the scripts run against a pretend `/var/packages` (install, upgrade, uninstall with both answers).
- **`ci.yml`** builds it in the Python check, so a pull request that breaks it fails.
- **`release.yml`** adds `wax-player-synology.spk` to the folder it already uploads, before the release is published (releases cannot be changed
  afterwards). The name never changes, so this link always gives the latest:
  `https://github.com/eboudrant/wax-player/releases/latest/download/wax-player-synology.spk`

DSM 7 has no package signatures for third parties. What we can offer is the HTTPS download from the release page, which shows the
file's SHA-256.

### When the package changes

| What changed | What people do |
|---|---|
| The app | nothing with the package: Settings > Updates |
| A new Base (`base-2027.1`), about once a year | install the new `.spk` over the old one |
| A fix of the Base (`base-2026.1.1`) | the same, and it can wait: the app updates without it |
| The package's own files | the same. Rare |

**The version** is the Base's name, always with three numbers, then a count that goes up with every change of the package: `2026.1.0-0001`,
`2026.1.0-0002`, `2026.1.1-0003`, `2027.1.0-0004`. Always three, since `2026.1-0002` and `2026.1.1-0003` could compare the wrong way round.
A test fails when the package's files or its Base change and the count does not.

## 5. Getting it to people

**First: the file, by hand.** Package Center > **Manual Install** > the `.spk`. DSM warns that the publisher is not verified by Synology; **Agree**
continues. No setting has to be changed first. DSM has no trusted publishers other than Synology since 7.0, so we cannot remove this warning.

**Later, perhaps: our own package source.** The user adds one address in Package Center > Settings > Package Sources, and wax-player is listed
under Community, with its updates.

- It is one JSON file (`{"packages": [...]}`) with the version, link, MD5, size and icons.
- **GitHub Pages can probably serve it.** Several projects do, one says it checked on DSM 7.4.1, with the address of the file itself
  (`.../index.json`). Another says that DSM sends a POST and that Pages refuses it, and Pages does answer a POST with 405.
  The two contradict each other, so it has to be tried.
- With one `noarch` package, nothing has to be chosen per NAS, so no server such as
  [spkrepo](https://github.com/SynoCommunity/spkrepo) is needed.
- **Worth it later, not now.** A new Base comes once a year, and Settings > Updates already announces it. For a first install, adding a source takes as
  many clicks as choosing a file.

**Not planned: Synology's own Package Center.** Its [review](https://help.synology.com/developer-guide/appendix/publication_review.html) wants a package
that installs offline, so the image (over 200 MB per processor type) would have to be in the file, and each version waits for Synology.
In SynoCommunity's repository I found no package that uses Container Manager.

## 6. Docs

- **`docs/install-synology.md`** starts with the package: download, Manual Install, the music folder, open. About 3 minutes, plus the image's download. Today's
  steps move below it as "With a project of your own", for DSM 7.2.0, another port, or a writable music folder. "A new Base" gets the package's
  way. New: uninstalling, and moving from a project.
- **The page `/install/`** comes from that text. Its form stays with the project's section.
- **`skills/install-on-synology`** offers the package first and keeps the project's steps. **`skills/install-wax-player`** and the README name both.
- **`tests/test_install_docs.py`** also checks that the guide and the skills name the same file and link, and that the guide's oldest DSM is INFO's.
- Pictures of Manual Install, the warning and the wizard, taken during the trial, without anything personal.

One limit to say in the guide: with the package the music is always read-only, so removing duplicate copies from Settings does not
work there.

## 7. What is verified, and what is not

| | Fact | Where from |
|---|---|---|
| ✔ | Third-party packages must run as their own user; privileged things go through workers | [breaking changes](https://help.synology.com/developer-guide/breaking_changes.html), [privilege](https://help.synology.com/developer-guide/privilege/privilege_config.html) |
| ✔ | The syntax of `docker-project`; needs ContainerManager 1432 (DSM 7.2.1); creates at install, deletes at uninstall, starts and stops with the package | [docker-project](https://help.synology.com/developer-guide/resource_acquisition/docker-project.html) |
| ✔ | `data-share` sets the permission on an existing folder, never deletes one, and makes `/var/packages/<name>/shares/<folder>` | [data-share](https://help.synology.com/developer-guide/resource_acquisition/data_share.html) |
| ✔ | The project is created before `postinst` runs | [timing](https://help.synology.com/developer-guide/resource_acquisition/timing.html) |
| ✔ | `var` and `etc` belong to the package's user and are kept, at uninstall too | [folders](https://help.synology.com/developer-guide/integrate_dsm/fhs.html) |
| ✔ | A published package has this shape: `noarch`, host network, `docker-project`, `data-share`, folders under `/var/packages/.../shares` | [its source](https://github.com/PBH-BTN/PeerBanHelper/tree/master/pkg/synopkg), read, not installed |
| ✔ | An `.spk` is a plain tar with a gzip `package.tgz` | opened a published one |
| ✔ | The link changed between create and start; a named volume survives `down` and not `down -v` | tried here, Engine 24.0.9, Compose 2.29 |
| ✔ | `TZ=:/etc/localtime` gives the mounted time zone in our image | tried here |
| ✔ | The server has one TCP port, 8780, and listens for discovery on UDP 1900 | read in the code |
| ~ | `{{wizard_...}}` in `data-share`, and the wizard's list of shared folders | used by other third-party packages, and the first is in [SynoCommunity's docs](https://docs.synocommunity.com/developer-guide/packaging/resource-files/) |
| ~ | Manual Install, its warning, no setting to change | another package's guide for DSM 7 |
| ~ | GitHub Pages as a package source | contradicting reports |

`~`: works for others, not documented by Synology. Open until the trial, marked ✘:

| | Question | If the answer is no |
|---|---|---|
| ✘ 1 | Does the project start with links as folders, on DSM's own Docker? | write the compose file in `preinst` |
| ✘ 2 | Is `{{...}}` filled in the compose file as well? | the links stay |
| ✘ 3 | Can the package's user, whose number is unusual, read the music from inside the container? It has a permission of its own, as the guide's user has | a blocker: the package waits |
| ✘ 4 | Is the backup folder writable for wax-player and visible to an administrator in File Station? | backups stay in `var`; downloads and Google Drive remain |
| ✘ 5 | Does an upgrade keep `wax-player-code`? What does `force_pull` do without internet? | both survivable, to be described |
| ✘ 6 | Does the project come back after the NAS restarts, once and not twice? | change `restart` |
| ✘ 7 | Can the status script use `docker_inspect`? One package reports that its permissions get lost | ask `/api/status` |
| ✘ 8 | Is `/etc/localtime` on DSM a file that can be mounted? | the time zone becomes a question in the wizard |

### Risks

- **The worker is Synology's, and little used.** One page of documentation, few public packages. A DSM update could change it. The project by hand stays
  documented and supported, and the backup moves the data across.
- **Install needs the internet**, for the image. If the download fails, DSM shows an error, and installing again is the way out. The trial
  includes one install with the network off.
- **Uninstalling Container Manager** removes its containers and volumes. The data is in the package's folder, so it survives.
- **An encrypted music folder** that is not mounted when the NAS starts: the package does not start until it is.

## 8. In which order

1. **This plan**, your OK and the five decisions.
2. **The trial**: a small package with another name (`wax-player-trial`, port 8790, its own project, data and backup folder), built by the first version of
   `tools/make_spk.py`. You install it on the NAS; the wax-player that runs there is not touched. A checklist answers the
   eight questions: install, music plays, restart the NAS, upgrade, uninstall with both answers. The answers are added here.
3. **The app's small changes** (new Base text, backup folder, the folder's real path), with the demo and the page tests.
4. **The package**: `packages/synology/`, the build script, tests, `ci.yml`, `release.yml`.
5. **The docs and skills**, once a release carries the file, so that the guide never links to nothing.
6. Later, if you want it: the package source.

Each is a pull request of its own. If question 3 fails, we stop after the trial with nothing to undo.
