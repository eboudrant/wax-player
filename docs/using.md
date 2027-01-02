# Using Wax Player

## Playing music

Pick a player with the speaker button at the top, or **This browser**, then press **Play** on an album or tap a track.
Choosing another player takes the music along, unless that one is already playing. With **One queue for every device** it always moves. [How the queues work](queues.md), with drawings.

The same list has the **sleep timer**: after 15 to 90 minutes, or at the end of the track or album. Cambridge players also
have a **power button** there; it needs their network standby setting on.

Tap the title in the bar to open **Now Playing**. For a tablet on a stand, bookmark `/?now`. The screen stays awake only over
https or on localhost (a browser rule).

**Settings > Devices**, per player:

- **Max volume**: Wax Player never goes louder. The player's own knob is not limited.
- **Levelling**: off at first. It moves the player's volume between albums, never within one.
- **Test this device**: finds what works on it, and [can get its model certified](players.md#certified-devices).
- **Meters**: **Timing** matches the needles to what you hear, and **Calibrate…** measures it while you tap along.
  **Sensitivity** is how far they move. The volume does not change them.

## Podcasts

Podcasts are new, and off at first: an admin turns them on for everybody in Settings > Experimental, at home. Turned off again, nothing is lost.

In **Library > Podcasts**, press **Add a podcast** and paste the link of its page or of its feed. You see what was found before anything is added. This works
at home only.

- Tap an episode to play it. It goes on where you stopped, on every player and browser. **Go on** at the top is the one you began last.
- While an episode plays, 10 seconds back and forward stand where previous and next are. Quick taps add up: three are 30 seconds.
- While an episode plays, the bookmark button in Now Playing saves the place where you are. A tap on a bookmark plays from there, gives it a color or a text, or removes it. Anyone at home who opens your profile can read the text.
- Each person follows their own podcasts. What you play while incognito keeps no place.
- The first time somebody who follows the podcast plays an episode at home, its waveform comes after a while, mostly growing from left to right (not in private listening). For that Wax Player downloads the whole episode once more, and deletes it again.
- A new episode of a podcast that somebody here listened to in the last 40 days gets its waveform before anybody plays it, while nothing else plays. The publisher counts that as a download.
- Wax Player fetches the episodes from the publisher while they play, and keeps none of them. The publisher sees your home's internet address, as with any
  podcast app.

It does not search for podcasts, download episodes or tell you about new ones: a number beside the podcast does.

## Discogs

With a [personal access token](https://www.discogs.com/settings/developers) of your Discogs account, pasted in Settings >
Services, Wax Player finds more Discogs links and offers Discogs covers in **Change cover**. The token is never in a backup.
Discogs' images are for personal use: see its [API terms](https://support.discogs.com/hc/en-us/articles/360009334593).

This application uses Discogs' API but is not affiliated with, sponsored or endorsed by Discogs. 'Discogs' is a trademark of Zink Media, LLC.

## Fixing duplicate copies

Settings > Tidy up > Duplicate albums > **Review…** lists the albums found twice, and the copy to keep (lossless, then the
higher resolution, then the most tracks). Removing a copy needs the music mounted writable (no `:ro`).

- You confirm twice: you see the files, then type the album's title.
- The files go to a `.wax-trash` folder at the top of the music folder. Only **Empty trash…** deletes them for good.
- The copy to keep is never removed, and your likes, tags and plays move to it.
- It works from your home network only.

## Renaming or moving folders

Rename or move an album's folder when you like: Wax Player recognises it by its files, and your likes, tags, plays, cover and
corrections go with it. It works for 90 days, also when you copy the album first and delete the old folder later.
Settings > Tidy up lists the latest ones. An album is not recognised when:

- its files changed too (new tags, another format): do one, let Wax Player see it, then the other;
- your library has another copy that fits as well. What you added is kept, under the old folder's name.

## Everything it does

- **Library**: a wall of covers; artists, genres, tags, folders and tracks; search across all of them.
- **Playback**: the music goes on with your phone asleep. Repeat, shuffle, a waveform to seek in, a volume limit per player.
- **Queues**: one per player, or one that follows you from player to player.
- **Now Playing**: a big cover and analog VU meters that move with the music.
- **Playlists**: each person makes their own, from tracks and albums, at home and away.
- **Podcasts**: from a link, and each person goes on where they stopped. Off until you turn them on in Settings > Experimental.
- **A jam**: friends scan a code and add songs to what plays at home, everybody in turn. Off until you turn it on in Settings > Experimental ([how](jam.md)).
- **History**: every listen, and Play resumes a track where it stopped. Likes, tags and statistics too. Incognito records nothing.
- **Profiles**: several people, one library. Each has their own likes, history, statistics and theme.
- **Album pages**: story, label, release date and missing covers, found online. Box sets are grouped as one album.
- **Edit an album**: title, artist, year, genres, cover. Your files keep their own tags.
- **Volume levelling**: albums play at about the same loudness.
- **New music**: shows up within minutes of being copied.
- **Duplicate albums**: listed, with the copy to keep.
- **Backups** every day, and **updates** from the page.
- **Away from home**, if you want it: a second port where people sign in with Google. Off until you turn it on ([how](../README.md#away-from-home)).
- **On a phone or iPad**: add it to the Home Screen and it opens like an app.

## What it does not do

- **Other formats**: Apple Lossless (also in `.m4a`), OGG and DSD files are not read. They do not show up in the library, and stay
  where they are. After a scan, Settings > Folders and scans says how many were left out, and of which kinds.
- **Playlists from `.m3u` files**: they are not read. Wax Player has playlists of its own, each person theirs.
- **The same music in several rooms**: Wax Player does not group players. Different players can play different music, but not
  the same music in step. Speakers that you grouped in the Sonos app should count as one player; I have not tried that on real ones.
- **A login at home**: there is none, so never open port 8780 to the internet ([Away from home](../README.md#away-from-home) says what to use instead). Profiles keep people's likes apart, and an
  admin's PIN protects settings, but neither keeps anybody out.
