<p align="center"><img src="static/logo.svg" width="120" alt=""></p>

# Wax Player: your own music, on your own server

**Wax Player is a self-hosted music server.** Do you own your music as FLAC or MP3 files? Install Wax Player at home, on a NAS or a computer that stays on, and
your whole collection becomes a wall of covers on your phone, tablet or computer. One tap plays it on your hi-fi, in the browser or, soon, on your phone
with the iOS and Android apps.

- **Your music.** It plays the files you own: FLAC, MP3, WAV and AIFF. It comes with no music, and it is not a streaming service.
- **Your server.** It runs in your home. There is no account to make, no subscription, and your music files are not uploaded to anybody.
- **Your hi-fi.** The music goes straight to your network player, as it is, without being converted.

**[Try the demo](https://eboudrant.github.io/wax-player/)** in your browser: the real pages with about 400 well-known albums, without sound.

<p align="center">
  <img src="tests/screenshots/desktop/album.png" width="820" alt="An album's page on a computer">
</p>
<p align="center">
  <img src="tests/screenshots/mobile/library.png" width="200" alt="The library on a phone">
  <img src="tests/screenshots/mobile/now-playing.png" width="200" alt="The Now Playing screen">
  <img src="tests/screenshots/mobile/history.png" width="200" alt="History">
  <img src="tests/screenshots/mobile/settings.png" width="200" alt="Settings">
</p>

<sub>The albums and covers in the pictures are invented.</sub>

## How you use it

| | |
|---|---|
| **In a browser** | The server has its own web page, for phones, tablets and computers: nothing else to install |
| **iPhone and iPad app** | Coming soon. Already running a server? [Get early access](https://forms.gle/TEHNQKTDuxRNKZ3B8) |
| **Android app** | Coming soon. Already running a server? [Get early access](https://forms.gle/TEHNQKTDuxRNKZ3B8) |

Until the apps are here, add the web page to your phone's Home Screen: it then opens like an app.

## What you need

1. **Your music as files**, in a folder: FLAC, MP3, WAV or AIFF.
2. **A machine that stays on** while music plays: a NAS, a home server, a Raspberry Pi, a Mac mini.
3. **Something to play on**: a network player that says **UPnP** or **DLNA** in its specifications, on the same home network. Most streamers, AV
   receivers and many amplifiers do. No such player? The browser plays too. [Which players work](docs/players.md)

## Install it

- **On a Synology NAS**: [the step-by-step guide](https://eboudrant.github.io/wax-player/install/), with pictures. About 15 minutes.
- **On another NAS, Linux, a Raspberry Pi, a Mac or Windows**: [the install guide](docs/install.md).
- **With an AI agent**: it can do the setup with you, and asks before it changes anything. [How to start](docs/ai-agents.md)

Then open the address of your server in a browser. A short wizard asks where your music is and what to play it on, and your albums appear.

## What it does

- **Browse** by album, artist, genre, folder or your own tags, and search all of it.
- **Play** albums without a gap between tracks, when your player can do that. The music goes on when your phone sleeps.
- **Look** at big covers and moving VU meters while it plays, in the theme you like.
- **Playlists, likes and history**, and Play goes on where you stopped.
- **For the whole home**: one library, and a profile for each person.
- **Album stories and missing covers**, found online if you want. Then album titles and artists are sent to the services that have them.
- **Looks after itself**: new music shows up by itself, your likes and playlists are backed up every day, and in Docker new versions install from the page.

Wax Player never changes your music files. If you have an album twice, it can remove the copy you don't want, but only when you ask, and it goes to a
trash folder first.

**Good to know before you start:** it does not read AAC, Apple Lossless, OGG or DSD files, and it does not play the same music in several rooms in step.
[Everything it does](docs/using.md#everything-it-does), and [what it does not do](docs/using.md#what-it-does-not-do)

## Away from home

At home there is no login, so **never open Wax Player's port 8780 to the internet**. Two ways to listen elsewhere:

- **Only you:** Tailscale or a VPN, with nothing open.
- **Others too, or any browser:** Wax Everywhere, a second door where people sign in with Google and only those on your list get in. It is off until you
  turn it on. It is new, and tried in one way so far: [read the guide first](docs/listen-from-outside.md).

## Guides

| To | Read |
|---|---|
| Install it | [Synology](https://eboudrant.github.io/wax-player/install/), [everything else](docs/install.md), [with an AI agent](docs/ai-agents.md) |
| Know if your player works, and test it | [Players](docs/players.md) |
| Use it from day to day | [Using Wax Player](docs/using.md) |
| Keep it up to date, and your data safe | [Updates and backups](docs/updates-and-backups.md), [Backups to Google Drive](docs/google-drive.md) |
| Listen away from home | [Wax Everywhere](docs/listen-from-outside.md) |
| Change what the page does not offer | [Configuration](docs/configuration.md) |
| See how it is made, or change it | [Development](docs/development.md), [all technical pages](docs/README.md) |

## Help

Something does not work, or you have a question? [Open an issue](https://github.com/eboudrant/wax-player/issues/new/choose): there is
a short form for a fault, for a player, and for a question. Issues are public, so leave out names, addresses and anything private.
An answer may take a few days: one person makes Wax Player.

**A security problem** is reported privately, not in an issue: [SECURITY.md](SECURITY.md) says how.

## License

Wax Player is free and open source, under the [MIT](LICENSE) license.

The icon, and the letters of the title, were drawn by [@ahnyeshana](https://www.instagram.com/ahnyeshana/).
