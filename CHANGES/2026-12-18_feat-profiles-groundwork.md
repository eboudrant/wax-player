# feat: profiles, step 1: likes, plays, listens and queue entries know their person

## Intent
The owner wants to share the library with another person in the house without mixing listening history and likes, while
tags stay shared. The design plan (approved on 2026-12-18) splits it into five pull requests; this is the first: the
groundwork, with nothing to see. Everyone is still the first profile.

Prompts summary:
- "Profile management: share the library, don't mix listening history and likes; tags can be shared."
- Comments on the plan: the theme is each person's, devices are opt-in per person, some people only listen and tag, keep who
  added each tag. "We'll need a migration for the database?": yes, one, in this step, for everything in the plan.
- "Start step 1."

## Design
- **One migration, once** (`server/profiles.py`, `u.user_version` 2). A `u.profiles` table (id, name, colour, can edit),
  the first profile `main`; `profile` on `u.plays` and `u.listens`; `u.likes` rebuilt with the profile in its key; `added_by`
  on `u.album_tags`; `listen_id` on `u.plays` (the listen a play counted in, so moving a listen later can move its play).
  Everything there today becomes `main`'s. All in one transaction: stopped half way, the file is as it was. The later steps
  change no schema.
- **Older versions still work** on the new file: the new columns have defaults, so what 0.9 writes without naming anyone
  goes to `main`. It would show everyone's likes and listens together; back on this version, people are apart again.
- **The request's profile.** The handler reads `X-Wax-Profile` (or `?profile=`) for each request; without one, or with an id
  that is not a profile, it is `main`. SQL reads it with `wax_profile()`, a function of the connection, so the queries keep
  their shape. The page sends the header once a profile is chosen (`WaxProfile` in `api.js`, `wp.profile`, nothing sets it yet).
- **Every query names the profile.** A test reads every string of `server/` and fails on SQL over likes, plays or listens that
  does not name it. A statement meant for everyone says so: `/* every profile */` (moving data when albums merge, closing open
  listens at start, the size shown in Settings).
- **A track counts for whoever queued it.** `player.Entry.by`: set from the request that adds tracks, kept when the queue moves
  to another device, through shuffle, and in the queue file (`by`, a list beside `paths`; an old file or a deleted profile:
  `main`). The listen and the play of a track are its `by`'s; so is its resume point. The takeover rule (Play after the music
  stopped hands the rest of the queue to whoever pressed it) comes with step 2, when there can be two people.
- **Per profile:** likes, plays, listens, the history and Back into it, resume points, all stats (Library stats: liked and never
  played), the history size limit (applied to each profile: a heavy listener never pushes out another's history).
- **Shared:** tags (each keeps who added it; editing an album's tags keeps the authors of the ones that stay), and groups of
  discs: a new group is liked by each person who liked one of its discs (`inherited.liked` is now a list of profiles; `true`
  from before is `main`).

## Changes
- `server/profiles.py` (new): the table, the migration, the request's profile, `wax_profile()`.
- `server/database.py`: runs the migration after the history's; album and track queries per profile.
- `server/userdata.py`: likes and plays per profile, tag authors, data that follows merged albums keeps its person.
- `server/history.py`: listens per profile, the history, resume points and the size limit.
- `server/listenstats.py`, `server/libstats.py`: per profile.
- `server/albumsets.py`: groups take likes per person, tags with their author.
- `server/player.py`: `Entry.by`, the queue file, recording for the entry's person, the liked heart and Back per profile.
- `server/handler.py`: the request's profile from `X-Wax-Profile`.
- `static/js/api.js`: `WaxProfile`, the header when one is chosen.
- `CLAUDE.md`: profiles in the code map.

## Verification
- `ruff format`, `ruff check`, `bandit`, Python suite (446 tests): pass.
- `tests/test_profiles.py`: the migration (rows kept, runs once, stopped half way leaves the file as it was, older code still
  writes, new install), likes, plays, listens, stats and tags apart for two profiles, the size limit per profile, groups of discs,
  a track counted for whoever queued it, the queue file, the header (none, unknown, chosen), and every query naming the profile.
- On a copy of the owner's data (made with sqlite's backup, read only on the original): every row identical after the
  migration, all of it the first profile's, integrity ok; today's `main` opens the migrated file and writes new rows as the
  first profile's. The copy was deleted afterwards.
- Not tried: the live server (nothing to see in the page yet).

## Files modified
- `server/profiles.py`, `server/database.py`, `server/userdata.py`, `server/history.py`, `server/listenstats.py`,
  `server/libstats.py`, `server/albumsets.py`, `server/player.py`, `server/handler.py`, `static/js/api.js`, `CLAUDE.md`
- `tests/test_profiles.py`, `tests/test_spelling.py` (its inserts name their columns)
- `CHANGES/2026-12-18_feat-profiles-groundwork.md`
