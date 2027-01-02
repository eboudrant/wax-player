# wax-player updates itself, without a task on the NAS

> **Built in 0.10.0**: how updates from the page work today. Base is the name of the image since 0.11.0 (base-2026.1, [version-names.md](version-names.md)).

Status: OK from the owner on 2026-12-18, with the three picks below. Pull requests 1 and 2 of [Getting there](#getting-there) are
built, the signing key is made (2026-12-19), and both are in 0.10.0.

The owner, about the update task of 0.9.4 ([app-update.md](history/app-update.md)): "is there not an easier way than running a script every
5min? seems hacky".

## In short

- **A small image, and the app beside it**: the Docker image brings Python, ffmpeg and a small launcher. The app's own code (0.4 MB) comes from the
  project's GitHub release, into a volume, and runs from there.
- **Nothing to set up in DSM**: no scheduled task, no script, no Docker socket. You press Update in wax-player, and wax-player
  starts again with the new code. The container itself never stops.
- **If the new version does not start**, the launcher goes back to the one before, by itself, and the page says what happened.
- **Only code signed by the project's release workflow runs.** The folder it is in cannot be written by the app.
- **About once a year** an update will still need a new image, which the page calls Base since 0.11.0 (a new Python or ffmpeg). The page says so, with the three steps in
  Container Manager.
- The task and `wax-update.sh` are **retired**. They are used one last time, to bring the first image with the launcher.

What you give up: the number in the project's file no longer says which version runs. Settings > Updates does.

### Three things to decide

| | Question | My pick |
|---|---|---|
| 1 | Sign the releases? You make a key once and put it in GitHub's secrets. Without it, a checksum only catches a damaged download, not a forged one. | Yes |
| 2 | Retire the DSM task and `wax-update.sh`? | Yes |
| 3 | Add a switch "Install new versions by itself", at night when nothing plays, off until you turn it on? | Yes, as a later pull request, once updates from the page have worked a few times |

## The usual way, and what differs here

Some servers that update themselves in Docker have an image without the app in it. At the first start its entry script downloads the
app into a volume, and from then on the app's own updater replaces that copy. `docker pull` only renews what is around it.

| | The usual way | wax-player |
|---|---|---|
| App code in the image | none, downloaded at the first start | **the version of that image**, so the first start needs no internet, offline mode works, and there is always something to go back to |
| Where downloaded code lives | in the same volume as its database | **a volume of its own**, which the app can read and not write |
| Who swaps the versions | a script that comes with the app | **the launcher, in the image**: a broken version cannot break the way back |

## The parts

```
 image eboudrant/wax-player:0.10.0               volume /code (root's, the app only reads)
   Python, ffmpeg, openssl                         state.json         what runs, what ran before, the last update
   docker-entrypoint.sh  PUID, folders             versions/0.10.1/   server.py server/ static/ release.json
   launcher.py           starts, updates, goes back versions/0.10.2/
   /app                  the code of 0.10.0        incoming/          a download being checked
   release-key.pub
                                                 volume /data (the app's: likes, plays, covers, backups)
```

### The image

- `docker-entrypoint.sh` keeps its work: PUID and PGID, the data folder's owner, a new and empty one set to its owner when that one is refused, the message about an unreadable
  music folder.
  Its last line then starts the launcher instead of the server.
- `launcher/launcher.py`, standard library only, stays running as the container's first process. It starts the server as the NAS
  user (`subprocess` with `user=`, `group=`), passes Docker's stop on to it, and waits. The server's log goes through it,
  so that it has the last lines when a version fails. It listens on no port. It costs about 15 MB
  of memory.
- `/app` holds the version the image was built from. It becomes root's: today it belongs to the image's own user (999), so a
  server that runs as that user could rewrite its own code.
- The image changes only when you change it.

### Where versions live

`/code` has one folder per version, and `state.json`, the pointer: `current`, `previous`, `image` (the image's version at the last
start), and how the last update went. The launcher alone writes there. The current version and the one before are kept, older ones are removed.

**Why not in `/data`?** Because it would not be safe. The data folder belongs to the app's user, and the owner of a folder can rename
anything in it, even a folder of root's, and put another in its place. I tried it: the app's user replaced root's code in two commands.
So code gets a volume of its own.

`VOLUME /code` in the Dockerfile makes Docker create it, so **no line has to be added to a project that already exists**. Compose keeps
such a volume when the project's file is edited and started again. Only removing the container (`down`, or deleting the project) loses
it. New installs get a volume with a name in the guide's file, which survives that too:

```yaml
    volumes:
      - wax-player-code:/code                    # updates from Settings; nothing of yours is in it
volumes:
  wax-player-code:
```

If it is lost, nothing of yours is: wax-player runs the image's version, and the page offers the update again. Because that version is
then older than the one your data was last used with, Settings > Updates says so, until the next restart, beside the new version.

### Which version starts

In this order, at each start of the container:

1. **The image's number changed** since the last start: the image's code. You changed the number in the project's file, so that is what
   you asked for, newer or older. Going back by putting the old number in the file keeps working.
2. Otherwise the **current** version of `state.json`.
3. If a file of it is missing or was changed (every file is compared with the signed list, 92 small files), or it is on trial and
   already failed twice: the **previous** version.
4. If that one is not good either, or there is none (**the very first start**): the code in the image.

`main` images always run their own code, and have no updates, as today.

### When it stays off

Self-update needs the launcher to be root in the container and the app not to be. With `--user`, or `PUID=0`, nothing separates
the code from the app: the image's code runs, and Settings > Updates explains the update by hand.

## Download and checks

Each release on GitHub gets three files:

| File | What it is |
|---|---|
| `wax-player-0.10.1.zip` | `server.py`, `server/`, `static/` of the tag. One file for Intel and ARM: it is all Python and JavaScript |
| `release.json` | version, `runtime` (see below), the zip's size and SHA-256, the SHA-256 of every file in it |
| `release.json.sig` | the signature of `release.json` |

### What proves that it is ours

Python's standard library can compute a SHA-256, but has no function to check a signature. The image has one already: the `openssl`
command, which Debian brings along (it will be named in the Dockerfile so that it stays). So the launcher calls it as the server calls ffmpeg:

```
openssl dgst -sha256 -verify release-key.pub -signature release.json.sig release.json
```

- `release.yml` signs with an RSA 3072 key kept as a GitHub secret, in an Actions environment only `main` can use. The public half is
  in the repository and in the image.
- **You make the key**, once, with two `openssl` commands the pull request will give you, and keep a copy in your password manager.
- The image accepts two public keys, so a key can be replaced: an image with both, then releases signed with the new one.
- Also turned on: GitHub's **immutable releases**, a repository setting (off today). A published release's files can then no longer be
  replaced.

A checksum alone would be simpler, but whoever can replace the zip on the release page can replace the checksum next to it.

### Making the key

Once, on your computer, in a clone of the repository. The private half goes into GitHub and your password manager, and nowhere else:

```bash
openssl genrsa -out ~/release-key.pem 3072
openssl rsa -in ~/release-key.pem -pubout -out launcher/release-key.pub
```

Then the `release` environment, which only `main` can use, with the key in it, and releases that cannot be changed once published:

```bash
gh api -X PUT repos/eboudrant/wax-player/environments/release --input - <<< '{"deployment_branch_policy": {"protected_branches": false, "custom_branch_policies": true}}'
gh api -X POST repos/eboudrant/wax-player/environments/release/deployment-branch-policies -f name=main
gh secret set RELEASE_SIGNING_KEY --env release --repo eboudrant/wax-player < ~/release-key.pem
gh api -X PUT repos/eboudrant/wax-player/immutable-releases
```

Copy `~/release-key.pem` into the password manager and delete the file. `launcher/release-key.pub` is public: it goes in a pull request.

Until that file is in the image, updates from the page are off, and the release workflow stops with a message. **To replace the key**: add
the new public half as `launcher/release-key-2.pub`, release an image, and once the NAS has it, put the new private half in the secret
and remove the old public one.

### The steps, and why a bad download never runs

1. **Fetch**, by a helper process without rights (user `nobody`), so root never talks to the network. The address is built by the launcher
   from the version: `https://github.com/eboudrant/wax-player/releases/download/v<X.Y.Z>/...`. HTTPS only, also after GitHub's redirect.
   Limits on size (256 KB for the list, 20 MB for the zip) and time.
2. **Signature** of `release.json`, before anything in it is read.
3. **The list says the version that was asked for**, newer than the one that runs. An old release served under a new number is refused.
4. **`runtime`** is one this image has.
5. **The zip** has the size and SHA-256 of the list. It is unpacked in `incoming/`: only files on the list, plain names, each with its SHA-256.
6. **A rehearsal, while the music still plays**: the new code runs once as the app's user with `--version` and an empty data folder. That
   loads every module, so a syntax error or a missing file shows here. It takes less than a second.
7. `incoming/` is written to disk and renamed to `versions/0.10.1/`. Only then can `state.json` name it.

The launcher starts only what `state.json` names. A download cut short at any point leaves a folder nobody names, emptied at the next start.

## Switching

```
 page                     app (NAS user)              launcher (root, in the container)         GitHub
 Update to 0.10.1 ----->  checks, as today  --pipe--> "update 0.10.1"
 (LAN, confirmed)                                     fetch, signature, rehearsal  <---------  release v0.10.1
                          music still plays
                          stops            <--------- stop, state.json: 0.10.1 on trial
                          0.10.1 starts    <--------- start
                          backs the data up, opens it
 reloads          <-----  "ready", answers  --------> answered: current. Ended or silent: back to 0.10.0
```

- **The request** goes through a pipe the launcher opens for the app: `update 0.10.1`, `back 0.10.0` or `ready 8780`. No file, so none of
  the traps a root process meets in a folder someone else owns. The launcher accepts three numbers, newer than the running version, or
  exactly the previous one; nothing else.
- **The answers** are in `state.json`, which the app reads: downloading, checking, starting, the result.
- **The backup is today's**: `before_new_version()` backs the data up at the new version's first start, before anything is opened.
- **The restart** is a little different from a restore's. `_restart()` runs the same code again in the same process (`os.execv`), and
  restores keep using it, pipe included. An update has to stop one version and start another, and must survive the new one failing, so the
  launcher does it.
- **On trial**: the new version says it is ready, and the launcher asks `/api/status` on 127.0.0.1 for its number.
  - It ends by itself: **back at once**, no waiting.
  - No answer in 10 minutes (the backup comes first, as today): back.
  - It answers: the page reloads. For two more minutes, if it ends, the launcher still goes back.
  - A power cut meanwhile: one more try at the next start, then back.
- **Going back** starts the previous folder again, nothing to download. The launcher does not touch your data: the old version opens it
  as the new one left it. Additions to the database have been made so that older versions can read it (tried from 0.9 back to 0.8), and the
  release test will check this from now on. The backup is there if needed.
- **A version that failed** is remembered. The notice does not offer it again; Settings does, as "Try again".
- After the trial, a crash is what it is today: the container ends, and Docker starts it again.

### What the page shows (Settings > Updates)

| When | Text |
|---|---|
| New version | **Update to 0.10.1**. "The music stops for a moment at the end. Your data is backed up first." |
| Under way | "Downloading 0.10.1, the music keeps playing", "Checking", "Starting 0.10.1" |
| Done | "Updated from 0.10.0 to 0.10.1 on Dec 20 at 21:04." and **Go back to 0.10.0** |
| Did not start | "0.10.1 did not start. Back on 0.10.0, nothing was lost." with the last lines of its log |
| Bad download | "0.10.1 could not be checked: the signature is not wax-player's. Nothing was changed." (or: cut short, no internet, no space) |
| Needs an image | "0.12.0 needs a new image" and the three steps in Container Manager |
| Old task still there | "The update task in DSM is no longer needed: you can delete it." |

**Go back** is new, for a version that starts but that you do not like: confirmed like an update, only to the version just before. It leaves
your data as it is, and links to the backup made before the update.

## When a new image is needed

`launcher/runtime.json` holds a whole number, `runtime`, 1 to begin with. It goes up when the app needs something an older image does not
have: another Python, another ffmpeg, a Debian package, a change in how the launcher and the app talk. `release.json` carries it.

- The daily check reads it in `release.json` after finding a new release, so the page says "needs a new image" **before** you press
  anything. The launcher checks again, in the signed copy.
- The same file lists the SHA-256 of `Dockerfile`, `docker-entrypoint.sh` and `launcher.py`. A test fails when one changes and the list does
  not, so each time somebody has to decide: does the number go up, or do older images still do?
- Then you change the number in Container Manager, as in the guide. The image brings its own app code, so one step does both.

**The honest cost**: today each release can bring Debian's and Python's security fixes along. With self-update an image can stay for
years, with an old ffmpeg reading your files. So Settings > Updates shows when the image's packages were installed, and suggests a new one after 12 months.

### `wax-update.sh`: retired

It could stay for the new images. I would remove it: it is the part you found hacky, it runs 288 times a day as root on the NAS for
something needed once a year, and two ways to update would both need tests and a guide. The last version stays on the 0.9.5 release.
A project that still has it is not harmed: the new app never writes the request it looks for.

## Security

**Can data become code?** What the app writes goes to `/data` (and to the music, if you allow it). The launcher never reads `/data`, and starts
code only from `/code` and `/app`, both root's. An app taken over by someone could ask for a newer signed release, or the previous one, and
nothing else. One limit stays as it is today: `data/.env` can name another ffmpeg, which then runs as the app's user, with no more rights than the app.

**Who can ask**: as today. From the home network only, never through the tunnel (`trash.through_tunnel`), JSON only, confirmed with the
version, only the latest release. Nothing is fetched by the launcher before that, and nothing at all in offline mode.

### Compared with the Docker Hub image

| | Image pulled today | Signed code (this plan) | |
|---|---|---|---|
| What proves its origin | HTTPS to Docker Hub. The NAS checks no signature, and a tag can be pushed again with other content | A signature checked against a key already on the NAS, and a release that cannot be changed | better |
| Someone gets the Docker Hub token | the next update runs their image | updates from the page are not touched; a new image is | better |
| Someone gets your GitHub account | they can release anything | they can release anything | **the same** |
| What new code may do | its start runs as root in the container | it runs as your NAS user; the root part stays the image's | better |
| What does the update | a script, root on the NAS itself | the launcher, root in the container only | better |
| Knowing what runs | the image's number | Settings > Updates; Docker only knows the image | **worse** |
| Fixes for Python, ffmpeg, Debian | possible at each release | at the next image | **worse** |
| A program that replaces its own code | no | yes, which is why the launcher and `/code` are out of its reach | **worse** |

The key is a GitHub secret, so it does not protect from someone who controls your GitHub account. Signing each release by hand on your
computer would, but every release would then wait for you at that computer. Two-factor login on GitHub does more for less.

## What changes

| Where | What |
|---|---|
| `launcher/` (new) | `launcher.py`, `runtime.json`, `release-key.pub` |
| `tools/make_release.py` (new) | makes the zip and `release.json`; the same code in `release.yml` and in the tests |
| `Dockerfile`, `docker-entrypoint.sh` | `openssl` by name, the launcher, `/app` root's, `VOLUME /code`; the entry script ends in the launcher |
| `server/updates.py`, `handler.py`, `server.py` | the pipe and `state.json` instead of `data/update/`, Go back, `runtime` in the check, "ready" once listening |
| `static/js/updates.js` | the texts above |
| `release.yml` | after the smoke test, and before the tag: make the files, sign, check them with the launcher's own code against the public key in the repository. They go on the GitHub release, still created last. A dry run does all but publish |
| `docker.yml` | also runs when `launcher/` changes. `main` images have no signed release |
| `tests/docker-smoke.sh` | looks at the server's user, not the first process's; an update, a broken version and the way back, in the real image |
| `tools/wax-update.sh` and its test | removed |
| `docs/install-synology.md` (and so `/install/`) | "Updating" becomes: press Update. Container Manager's steps stay, for a new image. The task's section goes. The `/code` volume in the example; `demo/install.js` copies lines it does not know, with a test for this one |
| `docker-compose.synology.yml`, `docs/nas-deployment.md`, both `SKILL.md`, `README.md` | the same volume (`test_install_docs.py` compares them all). The skill no longer opens Task Scheduler. The version number is still raised at each release, for new installs |
| `demo/fake-api.js`, `tests/screenshots/` | the new fields, and pictures of each state with invented versions |

**On a Mac, from a checkout**: nothing changes. No launcher, `dev`, updates with `git pull`, and a restore restarts as now.

**Other NAS** (QNAP, Unraid, TrueNAS, a Raspberry Pi) get the Update button too, as nothing in this is Synology's.

## Getting there

1. **Pull request 1**: the launcher, the image, signed releases. You make the key and turn on immutable releases before it is merged.
2. **Pull request 2**: the page, the guide, the skills; the script goes.
3. **Release 0.10.0**, tried first in Docker on the development computer. The NAS gets it the present way: the Update button with the DSM
   task, or the number in Container Manager. Then delete the task and `wax-update.sh`.
4. **Release 0.10.1**, a small one: the first update wax-player makes by itself.
5. **Pull request 3**, if you want it (its own plan now: [auto-update.md](auto-update.md)): "Install new versions by itself". Off by default. At a time you choose, only when nothing has
   played for an hour, and only a release at least three days old, so that a bad one can be noticed first. Not for a version that needs a new image.

To leave this model at any time: put a version number in the project's file, and that image's code runs.

## Tests

`tests/test_launcher.py` runs the real launcher against a pretend GitHub (a local server), with a key made for the test and tiny pretend apps:

| Case | Must happen |
|---|---|
| A good update | downloaded while the old one still answers, rehearsed, switched, previous kept, third-last removed |
| A download cut short, at each of the three files | nothing changes, the old version never stopped, `incoming/` emptied |
| A wrong checksum: the zip, one file in it, a file not on the list, `../` in a name | refused before anything is unpacked in place |
| A wrong signature: another key, `release.json` changed by one byte, no signature | refused, and the list is never read |
| A signed but older release under a new number | refused |
| A zip that is too big, or never ends; a redirect to `http://` | stopped at the limit; refused |
| A version with a missing module | stopped by the rehearsal: the music never stopped |
| A version that ends at its start; one that never answers; one that ends a minute later | back on the previous one, with the reason |
| The launcher killed at every step of an update | the next start runs a whole version |
| A file of the current version changed or missing | the previous version starts |
| The image's number changed, up or down; an empty `/code` | the image's code starts |
| A release that needs `runtime` 2 | refused, with the page's text |
| Requests such as `0.10.1; rm`, `latest`, an older version, 5000 bytes | refused, never repeated in a log |
| The app's user tries to write, rename or link in `/code` and `/app` | refused by the system (in the smoke test, in the container) |
| A restore during normal use | restarts as today, and the launcher still hears the app |

`release.yml` also starts the previous release on data the new one has opened, so "going back" is tried before each release.

The launcher takes the address of GitHub from the environment, for these tests. That opens nothing: what it fetches still has to be signed.

## Tried, and not tried

Tried for this plan on 2026-12-18, in throwaway containers on the 0.9.5 image:

| | Result |
|---|---|
| Signature check with the image's `openssl` | accepts the signed file, refuses it after a change |
| First process as root, server as another user | the server cannot write `/code` nor stop the launcher; Docker's stop takes less than a second |
| The pipe after an `os.execv` restart, as a restore does | still works |
| A root folder inside the app's data folder | **can be replaced** by the app's user: why `/code` is a volume of its own |
| `/code` without a line in the project | kept after editing the file and `up`, and after `stop` and `up`; lost after `down` |
| The rehearsal (`--version`, empty data folder) | finds a missing module, and takes less than a second |
| Size | code 0.4 MB zipped; image about 224 MB to download (amd64) |

Not tried:

- **Container Manager on a real Synology**: whether Stop, edit and "Build and start the project" keeps the `/code` volume as Compose does, and
  how it takes a named volume. If it does not keep it, the NAS's file needs the named volume, once.
- **The whole thing together**: these were the parts, one by one.
- How long the music stops. The new version first backs the data up, so it depends on the NAS.

## Not chosen

| | Why not |
|---|---|
| Keep the DSM task | what this plan replaces: a root task every 5 minutes, set up by hand, only on Synology |
| The Docker socket, for wax-player or a second container (Watchtower) | decided: never. It is root on the NAS |
| An image without the app | the first start would need GitHub, and offline installs would not work |
| The app replaces its own files, without a launcher | a broken version could not go back, and the app could write its own code |
| `git pull` in the volume | needs git in the image, and checks neither a signature nor a release |
| A signature checked in Python | possible (RSA is a few lines), but `openssl` is there, and is better tested than ours would be |
