# Reporting a security problem

Please report it privately, not in a public issue: open the [Security tab](https://github.com/eboudrant/wax-player/security) and press
**Report a vulnerability**. You need a GitHub account. Only you and the maintainer see the report.

## What helps

- What somebody could do with it, and from where: the home network, a web page opened at home, or the internet.
- The steps to see it happen.
- The version, App and Base, in Settings > Updates, and how wax-player runs: Docker, or from the source.

Leave out passwords, tokens and anything private from your own server.

## What to expect

One person looks after wax-player, so there is no promised time for an answer. Please keep the problem private until a new version corrects it.

Only the newest version gets corrections. Settings > Updates says whether you have it.

## Not a security problem

Port 8780 has no sign-in, by design: everybody on the home network can open wax-player. Never open that port to the internet. What to
use away from home is in the [README](README.md#away-from-home).
