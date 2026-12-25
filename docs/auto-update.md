# Automatic updates: the plan

> **Built in 0.11.0**: how automatic updates work today. The switch is called "Install new versions at night".

Status: **built, for 0.11.0**. OK from the owner on 2026-12-19, with the three picks below and the names App and Base. It builds on [self-update.md](self-update.md): 0.10.0 can update itself, and did
so for the first time on 2026-12-19 (0.10.0 to 0.10.1 on the NAS, with the Update button, in 7 seconds).

The owner asked for three kinds of updates: "auto update, zero click, like hot fix or minor features", "user manually click to update", and
"a way to flag a build to be updated manually because large change".

## In short

- A switch in Settings > Updates, **Install new versions by itself**, off until you turn it on.
- Each release says what kind it is. The kind is signed with the release.
- Automatic installs happen at night, only when nothing plays, and never twice for a version that failed.
- A large change waits for your click, **and so does every later version until you have taken it**.
- No new image is needed: the launcher in 0.10.0 already does its part.

| Kind of release | Switch off | Switch on |
|---|---|---|
| **Normal**: a small feature, a fix | the card, you press Update | installs by itself, the night after it has been the latest for a day |
| **Urgent**: a fix that should not wait | the card | installs by itself, the next quiet night |
| **Large change**: new data format, a page that works in another way | the card | the card: "0.12.0 is a large change. Read what is new, then update." |
| **Needs a new image** | the steps in Container Manager | the same, never by itself |

## Two names: App and Base

The owner: "maybe we could version using some terminology easy to read for both image and code". Both numbers looked like versions of
wax-player, so one always seemed out of date.

| | Before | Now |
|---|---|---|
| What you use, updated with the button | Running 0.10.1 | **App 0.10.1** |
| What it runs in: Python, ffmpeg, the launcher | Docker image 0.10.0 | **Base 1** |

Base is a plain count, the `runtime` of `launcher/runtime.json` that each release already names. "0.14.0 needs Base 2" replaces "needs a new
image". The project's file keeps a full number (`eboudrant/wax-player:0.10.0`), as Docker finds the image by it: the page shows it in small print.

## How a release says its kind

`release.yml` gets one more choice, `kind`: `normal` (the default), `urgent` or `manual`. It ends up in `release.json`, which is signed:

```json
{ "version": "0.12.1", "runtime": 1, "urgent": true, "manual_since": "0.12.0", "files": { } }
```

**`manual_since` is carried along.** It names the last large change. Without it, a NAS on 0.11.0 would jump over the question: 0.12.0 is
marked manual, 0.12.1 is a small fix, and the NAS would install 0.12.1, with the large change in it. So wax-player installs by itself only
when it already runs `manual_since` or later. The release workflow copies the number from the release before, and stops if it cannot read it:
nobody has to remember it.

A release without these fields (0.10.1 and before) counts as a large change: never installed by itself.

## When it installs

All of these must be true:

1. The switch is on, new versions are asked for, and the server is not offline.
2. The release is newer, runs on this image, and is not a large change for the version that runs.
3. It has been the latest release for a day, unless it is urgent.
4. It is the hour you chose (04:00 at first, after the daily backup at 03:30), or up to two hours later.
5. Nothing has played for an hour on any device, the browser included, and no scan, backup or restore is under way.
6. This version has not failed here, and you have not gone back from it.

If something plays all night, it waits for the next one. The same steps as the button follow: your data is backed up, and the version before
comes back if the new one does not start.

**One day, not three** (the plan before said three). Releases often come several in a day, and each one starts the wait again. It is always the
latest that is installed, never one that a later release has already corrected.

## What you see

- The switch, with the hour beside it, under "Tell me about new versions".
- "0.11.1 installs by itself tonight after 04:00", with **Update now** and **Not this one**.
- In the morning, the card there is today: "wax-player 0.11.1 is running", with What's new. **Go back** stays in Settings > Updates.
- If it failed: "0.11.1 did not start. Back on 0.11.0, nothing was lost."

## Safety

- **The switch can only be changed from your home network**, as the Update button.
- **The kind is checked against the signature**, by the app, with the key and `openssl` already in the image. A changed `release.json` installs
  nothing by itself. The launcher then checks everything again, as for the button.
- **The risk you accept** by turning it on: a version nobody tried on your NAS starts while you sleep. If it starts but works badly, only you
  will notice: Go back undoes it, and it is not installed by itself again.
- **What cannot be done**: a published release cannot be marked as a large change afterwards, as releases are locked. The way out is a later
  release, and the day of waiting leaves time for it.

## Building it

1. **Pull request 1**: the names App and Base; the kinds of release (`release.yml`, `tools/make_release.py`), read and checked by `server/updates.py`; the card for a large
   change.
2. **Pull request 2**: the switch, the hour, the quiet check, the installing; the demo, the guide, the skills and the pictures.
3. **0.11.0** with both, installed with the button: the first release that says its kind counts as a large change. The next small release is the first to install by itself.

**Tests**: each of the six conditions alone stops it; a fix after a large change does not slip past; a failed version is not tried again; a
changed `release.json`; a clock that jumps (daylight saving); a restart in the middle of the night. A whole night in the real image, with the
clock moved.

## The three choices, as picked

| | Question | Picked |
|---|---|---|
| 1 | Off until you turn it on? | Yes |
| 2 | Wait a day for normal releases, none for urgent ones? | Yes |
| 3 | Is the profiles change the first one marked "large change"? It changes how likes and history are stored. | Yes |
