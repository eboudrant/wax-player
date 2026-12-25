# Version names: the plan

> **Built**: how versions are named today, app-2026.5 and base-2026.1 since 2026.3, and a fix of the image base-2026.1.1.

Status: **scheme A**, picked by the owner on 2026-12-19. The second number goes up with anything new, as proposed ([the choices](#two-things-to-pick)).
Built, for the next release with something new.

**Since 2026.3, the name holds its product**, the owner's change on 2026-12-19: "the version should be base-2026.1 and not 2026.1 [...] we would
have app-2026.9, base-2026.1". The numbers underneath did not change.

| | You read | Underneath |
|---|---|---|
| App | **app-2026.2**, **app-2026.2.1** | `26.2.0`, `26.2.1`: the tag, `release.json`, Docker Hub |
| Base | **base-2026.1** | a count, `runtime` 1 in `launcher/runtime.json`: what the launcher compares. On Docker Hub, and in the project's file: `base-2026.1` |

- **The two numbers have nothing to do with each other.** Base is the year and the new image of that year: the next one, made in 2027, is
  base-2027.1, whatever the app is called that day. The prefix says which is which, also when a name is copied alone.
  Settings > Updates marks Base as the latest by that count too: the one the latest release asks for, not the app's version its image was made with.
- The name is given once, in `BASES` (`server/versions.py`), when `runtime` goes up: a test asks for it. Each release carries the name of the
  Base it needs (`release.json`, signed), so that a page that does not know it yet can say it.
- **A fix of the image** has a third number, **base-2026.1.1**: something the app can do without, but a server that runs is worse off without it
  (a fault in the launcher, a security hole in ffmpeg, Python or Debian that a music file or a request can reach; not tidying). `runtime` stays,
  so every update of the app goes on. To make one: raise `fix` in `launcher/runtime.json` and the third number in `BASES`, in the same release.
  The image says which fix it has, the app's code which one is the last: the page tells, once that release of the app runs. The new name
  installs the image's packages again. Docker Hub has it under both names, so the project's file and the guide keep `base-2026.1`. Nothing watches
  for security fixes by itself.
- **The project's file says `eboudrant/wax-player:base-2026.1`** (since 2026.4). Each release moves that name to its own image, so a new install starts
  with the last app. A NAS keeps the image it has until it is told to fetch another: nothing updates behind your back. A number works too.
- Old numbers stay: "wax-player 0.11.0". Releases already on GitHub keep their titles.

What follows is the plan as it was picked, with "App 2026.1.1" and "Base 1".

The owner: "for version I'd like to have something like what Jetbrain use for IntelliJ ... with "base" or "app" in the name".

## In short

- **My pick: scheme A.** You read **App 2026.1.1** and **Base 1**. The first number is the year, the second the release of that year, the
  third a fix, as JetBrains does.
- Underneath, the number is `26.1.1`: the same without the `20`. The launcher already on the NAS refuses a year of four digits, and takes this one.
- **The first one is 2026.1** (`26.1.0`), the next release with something new. 0.11.0 installs it with no new image and nothing to do by hand.
- **It cannot be undone**: after `26.1.0`, no `0.12.0` or `1.0.0` would ever be taken as newer.

## How JetBrains does it

Two numbers for the same thing, read on their pages on 2026-12-19:

| | Example | How it is made |
|---|---|---|
| **Version**, what people say | 2026.3.2 | the year, the release of that year, the fix. The first one has no third number: 2026.3 |
| **Build**, for plugins and support | 263.9005.84, in full IU-263.9005.84 | the product (IU is IntelliJ IDEA Ultimate), the branch (263 is 2026.3), the build in that branch |

- There are about three releases a year, and the table of versions goes from .1 to .3 each year
  ([build numbers](https://plugins.jetbrains.com/docs/intellij/build-number-ranges.html)).
- The download page shows "Version: 2026.3.2" and "Build: 263.9005.84" on two lines, without the product code
  ([other versions](https://www.jetbrains.com/idea/download/other.html)).
- The year belongs to the release, not to the day of the fix: 2025.3.6.4 is still offered in December 2026.
- The meaning of the three parts is written down for TeamCity, another of their products, which numbers the same way
  ([release cycle](https://www.jetbrains.com/help/teamcity/teamcity-release-cycle.html)). Their 2016 article about the change could not be opened.

## What the NAS accepts today

Tried with the code of 0.11.0: its page, its backup before an update, and its real launcher against a pretend GitHub.

| Number | 0.11.0 says |
|---|---|
| `26.1.0` | **newer, installs it**, and goes back to 0.11.0 when asked |
| then `26.1.1`, `26.2.0`, `26.10.0`, `27.1.0` | each one newer than the one before, installed in turn |
| `2026.1.0` | refused by the launcher. The page cannot even read it: "GitHub did not answer", and it hears of no later version |
| `26.1`, `APP-26.1.0` | refused: three numbers, nothing else |
| `0.12.0`, once `26.1.0` runs | refused: not newer |

So in every scheme below:

- The number underneath has three parts of at most three digits. The tag is `v26.1.1`, as 0.11.0 looks for the files there. The **title** of a
  GitHub release is free.
- A real `2026.1.1` everywhere would need a new launcher, so Base 2, put in by hand. It is not worth that.
- JetBrains' short branch (263) is not for us: it holds nine releases a year. The tenth of 2026 would be 2610, which is more than 271, the
  first of 2027. With dots, `26.10` comes before `27.1`.

## Three schemes

The example: 2026.1 runs, 2026.1.1 (a fix) is out, and later 2026.2 needs a new image.

### A. The year for people, the short number underneath (my pick)

| Where | What you read |
|---|---|
| Settings > Updates | **App** `2026.1`, "Running since Dec 21 · build 26.1.0" |
| | **Base** `1`, "Python and ffmpeg · 0.11.0 in the project's file" |
| | **Latest release** `2026.1.1` |
| The notice | "wax-player 2026.1.1 is available", "You have 2026.1" |
| GitHub release | title **App 2026.1.1 (Base 1)**, tag `v26.1.1` |
| The project's file | `eboudrant/wax-player:26.1.1` |
| A new image | "2026.2 needs Base 2": change `0.11.0` to `26.2.0` in the project's file |

- **For**: reads as IntelliJ does. App looks like a version and Base does not, so the two cannot be mixed up again.
- **Against**: two spellings of one number. They meet in two places only, the small "build" line and the project's file.

### B. The short number everywhere

| Where | What you read |
|---|---|
| Settings > Updates | **App** `26.1.0`, **Base** `1`, **Latest release** `26.1.1` |
| The notice | "wax-player 26.1.1 is available", "You have 26.1.0" |
| GitHub release | title **App 26.1.1 (Base 1)**, tag `v26.1.1` |
| The project's file | `eboudrant/wax-player:26.1.1` |
| A new image | "26.2.0 needs Base 2" |

- **For**: one spelling, and no change in the page at all.
- **Against**: 26 does not say "year" at first sight, and a new release keeps its `.0`.

### C. JetBrains' product codes

| Where | What you read |
|---|---|
| Settings > Updates | **App** `APP-26.1.0`, **Base** `BASE-1`, **Latest release** `APP-26.1.1` |
| The notice | "wax-player APP-26.1.1 is available", "You have APP-26.1.0" |
| GitHub release | title **APP-26.1.1 (BASE-1)**, tag `v26.1.1` |
| The project's file | `eboudrant/wax-player:26.1.1` |
| A new image | "APP-26.2.0 needs BASE-2" |

- **For**: the name is in the number, also when it is copied alone into a message.
- **Against**: JetBrains keeps these codes for build numbers, not for what it announces. The page says App twice on one line. Two
  spellings here too.

**Base stays a plain count** in all three. Each release says which Base it needs as a whole number, compared as such by the launcher.
"Base 2026.1" beside "App 2026.1" would also bring back the confusion that App and Base ended.

## Choosing the next number

Only two numbers can follow the last release. After 2026.1.1:

| The release holds | Next | Rule |
|---|---|---|
| fixes only | **2026.1.2** | the third number goes up. The year stays, also in January |
| something new | **2026.2** | the second number goes up |
| something new, the first in another year | **2027.1** | the year of the day it is released (UTC), and the count starts again |

- **Who picks**: the session that prepares the release proposes the number and the kind, and you say yes, as today.
- **A large change** (`manual`) is never a fix: it always gets a new second number.
- **A tool checks it.** `tools/make_release.py` already reads the release before. It will refuse anything but the two numbers that can follow.
  Today nothing would stop `62.2.0` typed for `26.2.0`: the NAS would install it at night, and `26.3.0` would never be newer.
- The second number will go higher than JetBrains'. 0.1.0 to 0.11.0 came out in two weeks, so a busy year may end at 2027.30. The other way
  to count is the second thing to pick.

## Crossing from 0.11.0

1. The next release is `26.1.0`, or `27.1.0` if it comes out in January. If only fixes come first, they can still be `0.11.1`.
2. 0.11.0 sees it as newer. As a `normal` release, it **installs by itself** the night after it has been out for a day. The last large change it
   carries (`manual_since`) is 0.11.0, which the NAS has. If it holds a large change, it waits for your click, as any other.
3. Until then the page is still 0.11.0's, so its notice says "wax-player 26.1.0 is available". From the first start of the new version it says 2026.1.
4. **Go back to 0.11.0** works, and old numbers keep their spelling: "From 0.11.0 to 2026.1".

## What changes in the code, for A

| Where | Change |
|---|---|
| `server/versions.py`, `server/updates.py`, `static/js/updates.js` | one small function for the name (`26.1.0` is 2026.1, `0.11.0` stays); the page gets the names with the numbers |
| `tools/make_release.py` | refuses a number that cannot follow the last one |
| `.github/workflows/release.yml` | the title, and the text beside the version field |
| `demo/`, the tests, the pictures | the new names |
| `docs/history/nas-deployment.md` | the rule above, instead of "`0.9.1` for fixes only, `0.10.0` for new features" |

**What stays the same**: the launcher, the image, Base 1, `VERSION_RE`, the signed `release.json` with `manual_since`, the typed version of
`release.yml`, `server.py --version` and `/api/status`. The launcher compares the last two with `26.1.1`, so they must keep the short number.

- **The launcher's own messages** ("26.1.1 could not be downloaded") come from the image. The server replaces the number before the page shows them.
- **The places written at each release** hold the short number, `26.1.0`: `.claude-plugin/plugin.json`, both `SKILL.md`, `docs/install-synology.md`,
  `docs/history/nas-deployment.md` and `docker-compose.synology.yml`. `tests/test_install_docs.py` needs no change.
- **The plugin's version** does not have to be semver: Claude Code does not check it
  ([manifest](https://code.claude.com/docs/en/plugins/manifest-reference)). `26.1.0` is semver anyway, as no part starts with a zero.

B needs only the check, the title and the rule. C needs what A does.

## Two things to pick

| | Question | Picked |
|---|---|---|
| 1 | Which scheme? **A** App 2026.1.1, **B** App 26.1.1, **C** APP-26.1.1 | **A** |
| 2 | When does the second number go up? **With anything new**, as today's middle number, or **only with a large change**, as JetBrains' few releases a year: 2026.1.14 would then be a small feature, and 2026.2 always waits for your click | **With anything new**, the proposal, which the owner did not change: the last number then always means "fixes only" |
