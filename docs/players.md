# Which players work

Your player should work if it is a **UPnP / DLNA** network player: most streamers, AV receivers and many amplifiers are, and some speakers
and TVs. Look for one of those words in its specifications. AirPlay-only, Chromecast-only and Bluetooth speakers do not
work. **The browser** you use can play too.

Two models were really tried so far, both mine: the **Cambridge Audio Evo 150 SE** and **CXN100**. The
[device test](#certified-devices) tells you about yours in 4 minutes.

- Your files are sent as they are, never converted.
- No gap between tracks when the player accepts the next one in advance (both of mine do).
- Covers and track names show on the player's own screen.

**Cambridge Audio** players (StreamMagic) do more: power on and off, sleep after 20 minutes with nothing playing, exact
volume, volume levelling between albums, and what the radio, Spotify or their own app plays shows in Wax Player.

## If your player does not show up

- The player and Wax Player must be on the same home network, not a guest Wi-Fi.
- A firewall on the machine that runs Wax Player must allow TCP `8780` and UDP `1900` from your home network. Still nothing? A player answers
  to a port that changes each time: allow all UDP from that player's address, on this machine only, never on your router.
- In Docker, `--network host` (or `network_mode: host`) is needed.
- A Cambridge Audio player that still does not show: set `RENDERER_HOSTS` to its address ([Configuration](configuration.md)).

Still nothing? [Ask](../README.md#help).

## Certified devices

A model is certified once somebody who owns it ran Wax Player's device test and I read the report. It means "it works for them", not a
promise from the maker. The list is at [wax-player-certified](https://github.com/eboudrant/wax-player-certified), and those models have a mark in
the app. It starts with my own two players, and yours is welcome:

1. In **Settings > Devices**, open your player and press **Test this device**. It takes about 4 minutes: soft beeps, and questions about what
   you hear. Your music and volume come back afterwards.
2. Press **Send the report…**. You see all of it first: the model, the firmware and the results, never your device's name or your music.
3. GitHub opens with the report filled in, and you press Create. This needs a GitHub account, and the report is public.

A report that says something does not work helps as much. [How it works](device-certification.md).
