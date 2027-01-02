= 1 Server

# Before you start

Wax Player is a music server for your home. It plays your own music files on the network player of your hi-fi, or in the browser.

@wide network
@end

## What you need
- A server :: A machine that stays on while music plays: a NAS, a home server, a Raspberry Pi or a Mac mini.
- Your music :: FLAC, MP3, WAV, AIFF or AAC (.m4a) files in a folder that the server can read.
- Something to listen on :: A network player (UPnP/DLNA) on the same network, or a browser.

## Symbols in this guide
- [Admin] :: Only for an admin, once an admin PIN is set.
- [At home] :: Not through Wax Everywhere.
- [Large window] :: On a tablet or a computer.

# Install with Docker

For Linux, a Raspberry Pi with a 64-bit system, and most NAS. For a Synology, a Mac or Windows, see the next page. All guides are at github.com/eboudrant/wax-player.

1. Make a new, empty folder for the data of Wax Player.
2. Change the two folders and the time zone in the command.
3. Paste it in a terminal, as your own user, not as root. If Docker refuses, put “sudo” in front of it: PUID stays yours.

```
docker run -d --name wax-player \
  --network host \
  -e PUID=$(id -u) -e PGID=$(id -g) -e TZ=Europe/Paris \
  -v /path/to/music:/music:ro \
  -v /path/to/wax-player-data:/data \
  -v wax-player-code:/code \
  --restart unless-stopped \
  eboudrant/wax-player:latest
```

- --network host :: Required. Without it the server cannot find your players.
- PUID, PGID :: The user that the server runs as. That user must be able to read the music and to write in the data folder. Not 0: that is root.
- /music:ro :: The music folder, read only. Without “:ro”, duplicate copies can be moved to the trash.
- wax-player-data :: The new, empty folder, for Wax Player alone.
- wax-player-code :: Holds the installed updates. Keep this name.

> CAUTION: Never use a folder with other files as the data folder. Everything in it is given to the user of PUID, and your own files would change their owner.

> NOTE: Do not use Docker Desktop on a Mac or Windows. The server cannot find players from inside it.

## Did it work?
“docker logs wax-player” shows what the server does. Then go on with “First start”.

# Install on a Synology, Mac or Windows

## Synology NAS
You need DSM 7.2 or newer, Container Manager, and an administrator’s account. It takes about 15 minutes.
1. In File Station, open the shared folder “docker” and create two folders: wax-player and wax-player-data.
2. In Control Panel, Shared Folder, “Edit”, “Permissions”, on your own user’s row: tick Read/Write for “docker”, and Read Only for your music. Tick it even if a group already has it.
3. Open eboudrant.github.io/wax-player/install, fill in your folders and download the file docker-compose.yml.
4. In Container Manager, Project, click “Create”. Name: wax-player. Path: docker/wax-player. Upload the file, then click “Next” until “Done”.
5. Go on with “First start”, with the address of the NAS.

The same web page shows each step with more words, and what to do if something goes wrong.

## Mac, or Linux without Docker
You need Python 3.12 or newer (“python3 --version” says it), git and ffmpeg. On a Mac with Homebrew (brew.sh), in the Terminal:

```
brew install python ffmpeg
git clone https://github.com/eboudrant/wax-player.git
cd wax-player
python3 server.py --music ~/Music
```

- Debian, Ubuntu :: In place of the first line: sudo apt install python3 ffmpeg git. The Python of Debian 12 is too old.
- Local network :: Allow the Terminal to find devices on the local network when macOS asks. Else no player shows up.
- Keep it running :: The server runs as long as the window is open. To start it again: the last two lines.
- Data folder :: The folder “data” inside wax-player.

## Windows
Not known to be tested yet. The steps are in docs/install.md on GitHub. If you try it, tell the project how it went.

# First start

1. Open http://192.168.1.20:8780 in a browser, with your server’s address in place of 192.168.1.20.
2. “Where is your music?”: in Docker, /music is already there, click “Next”. Else open your folder and click “Use this folder”.
3. “Where do you listen?”: choose a player, or “Skip for now”.
4. “Album info and covers”: look them up online, or stay offline.
5. Click “Start listening”. Albums appear while the first scan reads them.

> NOTE: “Look them up online” sends album titles and artists to MusicBrainz, Wikipedia, Apple and Deezer. “Stay offline” uses only the tags and covers in your files.

@side phone
## On a phone or a tablet
Open the same address in its browser, then use “Add to Home Screen”. The page then opens like an app.

## Find your way in Settings
Every setting has a page in Settings. Type in “Find a setting”, or press <kbd>/</kbd> first.
@end

> CAUTION: There is no sign-in at home. Never open port 8780 to the internet. To listen away from home, see “Away from home”.

# Music folders

## Folders [Admin]
- Add a folder :: Settings, Folders and scans, “Browse” or “Add”. In Docker, mount the folder into the container first.
- Remove a folder :: Its albums leave the library. The files stay. Likes, tags and plays come back if you add the folder again.

## Scans
- New music :: Appears within minutes. “Look for new music” sets how often: from every minute to every hour, or off.
- Full scan :: Once an hour. To start one, click “Rescan now”.
- Sleeping disks :: Set “Look for new music” to off if the disks of your NAS should sleep.

## Files that are read
- Formats :: FLAC, MP3, WAV, AIFF, and AAC in .m4a. They are sent to the player as they are.
- Left out :: Apple Lossless, OGG and DSD. Folders and scans shows how many files were left out.

## When you move a folder
Rename or move an album’s folder when you like. The server recognizes it by its files: likes, tags, plays and cover go with it. This works for 90 days.

> NOTE: Do not change the tags and the folder at the same time. Do one, wait for the scan, then do the other.

Your music files are never changed, except when you fix a duplicate copy.

# Players

@side picker
## Choose a player [At home]
1. Click the speaker icon at the top.
2. Click a player in “Play on”, or “This browser”.

The music moves with you, unless the other player is already playing.
@end

## Which players work
- Network players :: UPnP/DLNA: most streamers, AV receivers and many amplifiers, and some speakers and TVs.
- This browser :: Plays on the phone or computer that you hold. Opened for the first time, the web app plays there.
- Not supported :: Devices that only have AirPlay, Chromecast or Bluetooth.

Gapless playback works on players that accept the next track in advance. Different players can play different music. The same music in several rooms at once is not possible.

## Standby and sleep timer
- Power icon :: Wakes the player, or puts it to sleep. Only on players that support it.
- Sleep timer :: In “Play on”: 15 to 90 minutes, or at the end of the track or the album.

## If a player does not show up
- Network :: The player and the server must be on the same network, not on a guest Wi-Fi.
- Firewall :: Allow TCP 8780 and UDP 1900 from your home network. If it still finds nothing, allow all UDP from your player’s address: on the server’s machine only, never on your router.
- Docker :: The container needs “--network host”.

# Device settings and test

Settings, Devices. Click a player to open its settings. [Admin]

- Max volume :: The volume limit in Wax Player. The knob of the device can still go higher.
- Sleep when idle :: Automatic standby, from 10 minutes to 2 hours without music.
- Volume levelling :: Volume normalization between albums, with the volume of the device. The files are not changed, and the limit still counts.
- Meter timing :: Matches the needles of the VU meters to what you hear. “Calibrate…” measures it while you tap along.
- Meter sensitivity :: How far the needles move.

## Queue
- A queue per device :: Each player has its own. This is the setting at first.
- Automatic :: The same, and a page that you open shows the player that is playing.
- One queue for every device :: The queue moves with the player that you choose.

## Test this device
The test finds out what works on your player. It takes about 4 minutes, with soft beeps and a few questions.
1. Open the player in Settings, Devices, and click “Test this device”.
2. Answer what you hear. Your music and the volume come back afterwards.
3. If you like, click “Send the report…”. You see all of it first. It is public on GitHub, with your GitHub name.

A model is certified once the project has read the report of somebody who owns it. It is no promise of the maker.

> CAUTION: If the server cannot change the volume of your player, turn the amplifier down before you start the test.

# Away from home

Two ways. Both need nothing more at home: there, go on with port 8780.

- Only you :: A private network between your devices (a VPN), such as Tailscale. Nothing is open to the internet, and you have everything, as at home.
- Others too :: Wax Everywhere. People open your own https address and sign in with Google.

## Wax Everywhere [Admin]
@wide doors
@end

- You need :: A name that leads to your home, a reverse proxy or a tunnel with a certificate, a free Google sign-in client, and an admin PIN.
- The address :: Send the name to port 8782. Never to port 8780.
- Who may come in :: The Google accounts on your list, and devices that you invited. Each one has a profile. Guests of a jam come in only while it runs.
- Close it :: Turn off “Open to the outside”. Everybody is out at once.

The step-by-step guide takes an evening: docs/listen-from-outside.md on GitHub. Settings, Wax Everywhere, leads there.

- Works outside :: The library, search, playlists, likes, tags, history, statistics, and playing in the browser.
- Only at home :: Settings, your players, and changing albums or covers.
- Less data :: “Compressed music away from home”: lossless music is streamed as MP3, 256 kbit/s.

> CAUTION: Port 8780 has no sign-in. Nothing may lead there from the internet: no port forwarding, no proxy, no tunnel. Test the address from a phone with Wi-Fi off.

# Profiles and admin PIN

Several people can share the server. Each has their own likes, history, statistics, playlists, podcasts and theme. The music, the tags and the players are everyone’s.

@side profiles
## Add a profile
1. Open Settings, Profiles.
2. Click “Add a profile”.
3. Type a name and choose a color.

## Switch
Click the letter at the top, then a name. Each browser remembers who listens there.
@end

To change the order, drag the six dots beside a profile. Or focus them and use the up and down arrow keys.

> NOTE: Anyone at home can choose any profile. Profiles keep things apart, they do not lock them. Only an admin’s asks for the PIN, if one is set.

## Admin PIN
Without a PIN, everybody can change every setting. Set one if guests use your Wi-Fi. With one, only an admin can change folders, devices, backups, updates and profiles.
1. Open Settings, Profiles, and click “Set a PIN”.
2. Type it. Each browser asks for it once.

Everybody can still play music, like, tag, make playlists, correct albums, and choose their theme.

> NOTE: Forgotten the PIN? Delete the file admin.json in the data folder of the server. Whoever can open that folder can do this. It also closes Wax Everywhere, until a new PIN is set.

# Backups

Likes, tags, playlists, plays, history, chosen covers, settings and queues are saved every day, in a zip file. It usually has a few MB, with years of use more. Your music is never in it.

## Settings, Backup [Admin]
- Time :: Every day at 03:30 at first.
- Backups to keep :: The last 30 at first: 5, 10, 30 or 90.
- Folder :: data/backups at first. Better is a folder on another disk. In Docker, mount it first.
- Back up now :: Starts a backup at once.

## Google Drive
A second place for the backups. Wax Player sees only the files it made there. It needs a free API client from Google, made once: docs/google-drive.md on GitHub has the steps.

## Restore a backup [Admin] [At home]
1. Open Settings, Backup, “Restore a backup”.
2. Choose the day.
3. Type RESTORE and confirm. Your current data is backed up first, then the server restarts.

## Never in a backup
The music files, the admin PIN, the access to Google Drive, the Discogs token, and the sign-ins of Wax Everywhere.

> NOTE: All of Wax Player’s data is in one folder, the data folder. Your music is not in it. To move the server to another machine, stop it first, then take this folder along. Keep it private: it also holds your sign-ins and access keys. Never send it to anybody.

# Updates

Wax Player looks for a new version once a day, and when you open Settings. It tells you what is new, and sends nothing about you or your music. GitHub sees the internet address of your home, as with any download.

## Update in Docker [Admin] [At home]
1. Open Settings, Updates.
2. Read what is new.
3. Click “Update now”. The signature of the new version is checked, then the server restarts.

Your data is backed up before a new version starts. If it does not start, the version before comes back automatically. The button “Go back to” and the version does it by hand.

- Install new versions at night :: Automatic updates when nothing plays. Off at first. Large changes still wait for you.
- Tell me about new versions :: Turn it off if the server should never ask GitHub.

## App and Base
Updates shows two versions: App is Wax Player itself. Base is the Docker image it runs in. About once a year, a version needs a new Base. Updates then names it and shows the steps. Your data stays.

## Update from the source
1. Stop Wax Player, and run “git pull” in its folder.
2. Start it again.

This is the main branch, a little ahead of the last release. Its signature is not checked.

## If something does not work
- Server log :: “Save the log” gives a text file of the last 7 days.
- Help :: At the end of the settings list. It opens GitHub, which is public: remove names and addresses from a log first.

# Configuration

Settings has the usual choices. The rest are environment variables: in Docker on the container, else in the file data/.env. Restart the server after a change.

- PUID, PGID :: Docker: the user and the group that the server runs as.
- TZ :: Docker: the time zone, for backups and history.
- MUSIC_DIR :: The music folder. More can be added in Settings.
- MUSIC_DIR_DISPLAY :: How folders are shown: in Docker, the path on your NAS.
- DATA_DIR :: The data folder. Not in data/.env.
- HTTP_PORT :: The port of the web app and the music: 8780.
- SCAN_INTERVAL_MIN :: Minutes between full scans: 60. 0 is only by hand.
- METADATA_ONLINE :: 0 for no look-ups online, no updates and no podcasts.
- METADATA_LANG :: The language of the album stories: en.
- UPDATE_CHECK :: 0 to never ask GitHub for new versions.
- WAVEFORM :: 0 for no waveforms.
- RENDERER_HOSTS :: Addresses of Cambridge Audio players that do not show up by themselves.
- ALLOWED_HOSTS :: Names of your own that open the web app at home over http.
- OUTSIDE :: 0 if Wax Everywhere can never be turned on.
- OUTSIDE_PORT :: The port of Wax Everywhere: 8782.

The whole list is in docs/configuration.md on GitHub.

## With an AI agent
The project has instructions for AI agents, such as Claude Code, to install the server and look after it with you: docs/ai-agents.md.

= 2 Web app

# Discover the web app

Much of the web app is hidden. Try each of these, and tick it when you have found it.

* wheel Volume by the wheel :: Turn the mouse wheel in Now Playing, or over the volume. :: Controls: Now Playing
* flick Quick volume :: On a touch screen, flick up or down on the volume. :: Controls: Now Playing
* space Play or pause :: Press the space bar in Now Playing. :: Controls: Now Playing
* details Album details :: Click the cover in Now Playing. :: Controls: Now Playing
* skip Skip 30 seconds :: Three quick taps on a skip button, in a podcast. :: Podcasts
* resume Resume a track :: In History, click the time where it stopped. :: Up next and history
* arrows Next album :: Press the left or right arrow on an album page. :: The album page
* hold Select albums :: Touch and hold a cover. :: Statistics and tidy up
* wall A wall of covers :: Click the grid icon in the library. :: Controls: library
* slash Find a setting :: Press / in Settings. :: First start
* stand Tablet as a display :: Bookmark the address with /?now at its end. :: Themes, VU meters and display
* home Like an app :: Add the page to the Home Screen of a phone. :: First start

# Controls: library

@wide library
1 Pages. Library, Stats, Settings.
2 Full screen.
3 Incognito. What you play is not recorded.
4 Output device. Click to choose another.
5 Shortcuts. Theme, text size, sleep timer, scan.
6 Browse tabs. Albums, playlists, artists and more.
7 Search. Tracks, albums, artists, folders.
8 Sort, shuffle, wall of covers.
9 Filters. Liked, and your tags.
10 Album. Click to open it. The Play icon has a menu: play now, play next, add to queue.
11 Player bar. Click the title for Now Playing.
12 Waveform. Click to seek.
13 Playback. Shuffle, previous, play, next, repeat.
14 Now Playing, and Up next.
15 Volume. The wheel works here too.
@end

> NOTE: With several profiles, a letter at the top shows who is listening. On a phone, the pages are at the bottom.

# Controls: Now Playing

@wide playing
1 Close. Back to where you were.
2 Album details. Or click the cover.
3 Output device.
4 Volume. Up to the limit in Settings.
5 Big meters. In place of the cover.
6 Full screen.
7 Up next. The queue and the history.
8 Shortcuts.
9 Cover art. Click it for the album details.
10 Title, artist, album. Click a name to go there.
11 VU meters. They follow the music.
12 Playback. Like, shuffle, previous, play, next, repeat.
13 Waveform. Click or drag to seek.
@end

## The volume
* wheel Mouse wheel :: Anywhere on the screen, step by step.
* slide Slide :: On a touch screen: to the right is louder. Slowly for fine control.
* flick Flick :: On a touch screen, up or down: up to 5 steps at once.

# Up next and history

@side upnext
## Up next
Click the queue icon in the player bar.
1. Click a track to jump to it.
2. Use the arrows to move it up or down.
3. Use the cross to remove it.
@end

- Save as a playlist :: In the menu (three dots) above the list. “Clear what comes next” is there too.
- Add music :: “Play next” plays after the current track, “Add to queue” at the end.

## Album
The tab in the middle shows the tracks of the album that is playing.

## History
Every listen, with its time. Click a track to play it again. The queue then goes on.

- Resume :: A track that was stopped shows the time. Click it to go on from there.
- Counted plays :: A play counts after half of the track, or 4 minutes.
- Keep up to :: Settings, Listening history: a size limit. The oldest entries are then deleted. Play counts are kept.

## Incognito
Click the hat at the top. What you put in the queue is then not recorded: no history, no plays.

# Finding music

## Browse the library
- Albums :: A grid of covers, or a wall of covers without text.
- Artists, Genres, Tags :: A list. Click a name to see its albums.
- Labels :: Record labels. They need the look-up online.
- Folders :: The folder structure of your files.
- Tracks :: Every track, sorted as you like. The arrow reverses the order.
- Playlists, Podcasts :: See their own pages in this guide.

## Search
Type a part of a title, an artist or a folder. You see tracks and albums.

## Sort and filter
- Sort :: Recent, artist, title, year and random.
- Shuffle :: Puts the albums in a new random order.
- Filters :: Click “Liked” or a tag. Click it again to clear it.

## With the keyboard
- <kbd>Tab</kbd> :: Into a list, to the buttons of a row, then out of the list.
- Arrow keys, in a list :: From album to album, or from row to row. <kbd>Home</kbd> and <kbd>End</kbd> go to the first and the last one.
- <kbd>Enter</kbd> or <kbd>Space</kbd> :: Opens or plays. In Now Playing, <kbd>Space</kbd> is play or pause.
- Left and right arrow :: On an album page: the previous and the next album.
- <kbd>Esc</kbd> :: Closes a menu, a window, the queue, an album, a playlist or Now Playing. Ends “Select albums”.
- <kbd>/</kbd> :: In Settings: finds a setting.
- Arrow keys, on a slider :: The volume: one step. The waveform: ten seconds.
- <kbd>Page Up</kbd> <kbd>Page Down</kbd> :: The volume: ten steps. The waveform in the player bar: one minute. In Now Playing, in an episode: the next or the previous bookmark.

# The album page

@side album
- Play :: Plays the album. Click a track to play from there.
- Play next, Add to queue :: Puts the album in the queue.
- Heart :: Likes the album. Each track has its own.
- Tags :: Type your own, for example “late night”. They are everyone’s.
- Arrows :: At the top right: the previous and the next album. Or the arrow keys.
@end

## About this album
Release date, record label and a story, from MusicBrainz and Wikipedia. “Refresh info” looks again.

## Edit an album [At home]
Your music files are not changed. Likes, tags and plays stay with the album.
- Edit :: Title, artist, year and genres.
- Change cover :: One found online, or your own picture. “Back to the cover from your files” undoes it.

With a Discogs token in Settings, Services, covers from Discogs are offered too.

## Box sets
Discs in folders of their own can become one album. See “Statistics and tidy up”.

# Playlists

Playlists are on the server, so you have them in every browser, also away from home. Each person has their own.

## Make a playlist
1. Open the Playlists tab and click “New playlist”.
2. Type a name.
3. On an album or a track, choose “Add to a playlist”.

To save the queue, open the menu of Up next and choose “Save as a playlist”.

## Change a playlist
- Reorder :: Drag the six dots at the left of a track. Or focus them and use the arrow keys.
- Remove a track :: Click the cross. The track stays in your library.
- Rename, Delete :: The buttons at the top of the playlist.
- Shuffle :: Plays the playlist in a random order.

## Restore a playlist
A deleted playlist can be restored for 30 days: open “Deleted playlists”, below your playlists.

> NOTE: A track that is no longer in the library is skipped. The playlist tells you how many there are. It works again when the file is back.

Files of the type .m3u are not read.

# Podcasts

Podcasts are an experiment, and off at first. Turn them on in Settings, Experimental. [Admin] [At home] The library then has the tab “Podcasts”, for everyone at home.

## Follow a podcast [At home]
1. Open Podcasts and click “Add a podcast”.
2. Paste the link of its page or its feed.
3. Look at what was found, then click “Add”.

## Listen
- “Go on” :: Resumes where you stopped, in every browser.
- Skip buttons :: 10 seconds back or forward. Quick taps add up: three are 30 seconds.
- New :: A number beside a podcast shows how many episodes are new.
- Like :: The heart in the list of episodes.

## Bookmarks
Click the bookmark icon in Now Playing to save the position. Click a bookmark to play from there, to add a note or a color, or to remove it.

> NOTE: Anyone at home who opens your profile can read the notes of your bookmarks.

## What the server downloads
The episodes come through your server, and none is kept. The publisher sees the internet address of your home. For the waveform, the server downloads an episode once more and deletes it again. A new episode is downloaded before anybody plays it, if somebody here listened to that podcast in the last 40 days. The publisher counts that as a download.

# A jam with friends

Friends scan a code and add songs to what plays at home. Everybody’s songs take turns. They need no account.

It is an experiment, and off at first: Settings, Experimental. [Admin] [At home] It needs Wax Everywhere, as guests come in from the internet.

@side jam
## Start a jam
1. Play something on a player at home, and open Up next.
2. Click the icon with two friends.
3. Let your friends scan the code. They type a name and tap “Join”.

The code works for 15 minutes. “Show a new code” makes another one.
@end

- Guests can :: See what plays and what comes next, search your music, and add up to 10 songs that wait.
- Guests cannot :: Listen or download on their phone, change the volume, or see your likes, history and playlists.
- Guests may skip :: Off at first.
- Remove a guest :: The cross beside the name. The code ends too.
- End the jam :: By the button, or automatically after 6 hours, or after 30 minutes without music.

Up to 10 guests. What they add counts in nobody’s history.

> CAUTION: Whoever gets the code while it works can come in, also from elsewhere. A photo of it is enough.

> NOTE: A jam is for you and your friends in private. Music in a public place needs a license there.

# Themes, VU meters and display

## Settings, Appearance
- Theme :: Wax, Blue glow, Silver hifi, Black hifi, Graphite and Pixel. Yours in every browser.
- The cover’s color in the player :: Off, slight or more.
- Text size :: Only for this browser.

The menu with the three dots at the top has the theme, the text size and the sleep timer too.

## VU meters [Large window]
Analog VU meters in Now Playing. Click the meter icon for big meters in place of the cover.
- Too early or late :: Settings, Devices, “Calibrate…”.
- No movement :: They only follow music from your library, not the radio or another app on the player.

## A tablet as a display
@side tablet
1. On the tablet, open your server’s address with /?now at its end: 192.168.1.20:8780/?now
2. Bookmark it, or add it to the Home Screen.
3. Click the full screen icon.

It opens Now Playing by itself.
@end

> NOTE: The screen only stays on over https. At home, over http, set the tablet itself to stay awake.

# Statistics and tidy up

## Stats
Choose a period: all time, 12 months, 30 days or 7 days.
- Listening :: Time heard, plays, top albums, tracks and artists, and when you listen.
- Library :: Number of albums and tracks, storage used, and audio formats.

## Settings, Tidy up [Admin] [At home]
- Discs to group :: Folders that look like one box set. Grouping changes no file, and can be undone.
- Duplicate albums :: Albums that are there twice, with the copy to keep.
- Moved folders :: Albums that were recognized in their new place.

## Group discs yourself
1. In the library, open the menu with the three dots and choose “Select albums”. On a touch screen, touch and hold a cover.
2. Click the albums in the order of the discs.
3. Click “Group”.

## Fix a duplicate
The server must be allowed to write in the music folder.
1. Click “Review…”, and look which copy is kept.
2. Click “Fix…”, confirm, then type what the window asks for. For several at once, select them and click “Fix selected”.

The other copy goes to the folder .wax-trash in your music folder. Its likes, tags and plays go to the copy that you keep.

> CAUTION: “Empty trash…” deletes the files for good, once you type DELETE. Until then you can move them back by hand.

= Help

# Troubleshooting

- Nothing starts. :: In Docker, look in the log: docker logs wax-player.
- No player shows up. :: Same network, no guest Wi-Fi. Allow TCP 8780 and UDP 1900 in the firewall. In Docker, use “--network host”. For a Cambridge Audio player, set RENDERER_HOSTS.
- No albums. :: The user of the server may not read the music folder. Give that user the permission, then “Rescan now”. On a Synology, tick it on your own user’s row, not only the group’s.
- Some albums are missing. :: Folders and scans shows how many files were left out, and of which kinds.
- “May not write in its data folder” :: Give the user of the server the permission to write there. It starts by itself after 30 seconds.
- The page does not open. :: Type the address with http:// and :8780. Is another program using the port? Set HTTP_PORT.
- The backup runs at the wrong hour. :: Set the time zone: TZ.
- The volume does not change. :: It may be turned off on the player. Use the volume of the amplifier.
- The volume does not go higher. :: Check “Max volume” in Settings, Devices.
- A setting is missing. :: It may be for an admin, or only at home.
- There are no VU meters. :: They need room: a large window, or a tall one.
- There are no podcasts. :: An admin turns them on: Settings, Experimental.
- Something else :: Settings, Updates, “Save the log”. Then ask at github.com/eboudrant/wax-player/issues. It is public.

# Specifications

- Server :: Docker for linux/amd64 and linux/arm64, or Python 3.12 or newer with ffmpeg
- Web app :: A current browser on a computer, a tablet or a phone
- Audio formats :: FLAC, MP3, WAV, AIFF and AAC (.m4a). Not Apple Lossless, OGG or DSD.
- Players :: UPnP/DLNA network players, and the browser
- Ports :: 8780: web app and music, only at home. 8782: Wax Everywhere. UDP 1900: finding players. UDP 5353: the server says where it is (BONJOUR=0 turns this off).
- Podcasts :: By the link of the podcast’s page or its feed
- License and source :: github.com/eboudrant/wax-player

## About this guide
- Edition :: {edition}
- Logo :: Drawn by @ahnyeshana
- Trademarks :: Synology, Google, Apple, Discogs, Cambridge Audio, Docker, Tailscale and other names belong to their owners. Wax Player is not affiliated with or endorsed by any of them. This application uses Discogs' API but is not affiliated with, sponsored or endorsed by Discogs. 'Discogs' is a trademark of Zink Media, LLC.
- Privacy :: The server is yours. By itself it sends nothing to the developer. The services that it asks see the internet address of your home and what was asked for.
- This website :: It has no cookies, ads or statistics of ours. Your ticks on page {ticks} stay in your browser. Cloudflare, which hosts the site, sees your internet address and may set a cookie for security.
