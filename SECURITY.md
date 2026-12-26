# Reporting a security problem

Please report it privately, not in a public issue: **[report a vulnerability](https://github.com/eboudrant/wax-player/security/advisories/new)**.
The same button is in this repository's security tab. You need a GitHub account. The report is private: you and the maintainer see it.

## What helps

- What somebody could do with it, and from where: the home network, a web page opened at home, or the internet.
- The steps to see it happen.
- The version in Settings > Updates (App, and Base if it is shown), and how wax-player runs: Docker, or from the source.

Leave out passwords, tokens and anything private from your own server.

## What to expect

One person looks after wax-player, so there is no promised time for an answer. Please keep the problem private until a new version corrects it.

Only the newest version gets corrections. Settings > Updates says whether you have it.

## Not a security problem

Port 8780 has no sign-in, by design: everybody on the home network can open wax-player. Never open that port to the internet. What to
use away from home is in the [README](README.md#away-from-home).

Please do report it when a web page that somebody visits can use their wax-player, when the checks of requests from outside or the
admin's PIN can be got around, or when you are not sure.
