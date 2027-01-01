"""
wax-player: player engine
The queue lives on the server, so playback continues with the phone asleep. Gapless (docs/PLAN.md, Phase 0):
each time the renderer starts a track from our queue, the following one is queued with SetNextAVTransportURI and the
renderer chains on its own. Renderers without SetNext, or that stop anyway, are advanced by the server on STOPPED.
A poll thread (GetTransportInfo + GetPositionInfo, every second) follows the renderer. Queue entries have stable ids
and media URLs carry them (?e=<entry>), so the current track maps back to the queue even when a track appears twice
and after the queue is edited. Editing what comes next re-sends SetNextAVTransportURI, so gapless follows the new order.
"""

from __future__ import annotations

import collections
import concurrent.futures
import contextlib
import hashlib
import itertools
import json
import math
import random
import re
import sqlite3
import threading
import time
import urllib.parse
from collections import deque
from dataclasses import dataclass
from pathlib import Path

from server import (
    browser,
    capabilities,
    config,
    covercolors,
    database,
    devicetest,
    episodeahead,
    episodewave,
    history,
    levelling,
    libraries,
    loudness,
    moved,
    otherserver,
    podcastmarks,
    podcastrelay,
    podcasts,
    profiles,
    renderers,
    seektime,
    sleeptimer,
    sonos,
    streammagic,
    turns,
    userdata,
    waveform,
)
from server.pausetimes import PauseTimes
from server.upnp import ssdp
from server.upnp.device import AVT, RC, Device, UpnpError, action_names, hms, seconds
from server.upnp.didl import didl

MIME = {".flac": "audio/flac", ".mp3": "audio/mpeg", ".wav": "audio/wav", ".aif": "audio/aiff", ".aiff": "audio/aiff", ".m4a": "audio/mp4"}
EXTENSIONS = {"audio/flac": ".flac", "audio/mpeg": ".mp3", "audio/wav": ".wav", "audio/aiff": ".aiff", "audio/mp4": ".m4a", "audio/aac": ".aac"}  # an episode's
UNKNOWN = "audio/mpeg"  # most are
EPISODE = "//episode/"  # and its number and kind: in a saved queue, for a path. No path begins like that, so an older server leaves it out
POLL_SECONDS = 1.0
JUMP_MOST = 600  # seconds of one jump
ACTIVE_STATES = {"play", "pause", "buffering", "connecting"}  # StreamMagic states where another source is on
REPEAT_MODES = ("off", "all", "one")
NAMED = 10.0  # seconds after our track paused in which its name in the device's own API says that it is our music
HALTED = 8.0  # seconds after a stop of ours in which a device that still says "playing" is late, not played again
STARTS_AGAIN = 5 * 60  # seconds after the end of a queue in which a guest's song starts the music again
NEXT_STAYS = 20.0  # seconds before the end of a song in which nobody's turn changes the next one
SETTLES = 3.0  # seconds after a Pause or a Play of ours in which the device's two APIs may disagree
LOOK_AGAIN = (0.0, 0.3, 0.7)  # seconds before each look at a device that refused a command, and no more looks after LOOK_SECONDS
LOOK_SECONDS = 2.0
TRY_AGAIN = 0.3  # seconds between two tries of a command that the device refuses right after the opposite one
SO_ALREADY = {"pause": ("PAUSED_PLAYBACK", "STOPPED", "NO_MEDIA_PRESENT", "pause", "stop"), "play": ("PLAYING", "play")}
END_MARGIN = history.END_MARGIN  # where a STOPPED renderer is taken as "finished the track"
PAUSE_ENDS_LISTEN = 30 * 60  # a pause longer than this closes the listen in the history (stopped)
HANDOVER_SECONDS = 15.0  # after the music of a Sonos group went quiet here: how long the speaker that took it over is looked for
BY_HAND = 3.0  # a shared queue goes to the device that plays it by its own remote after this long: a chosen one that starts its next track keeps it
VOLUME_FOLLOWS = 4.0  # seconds a device has to report a volume it was given
POLL_COUNTS = 3.0  # seconds that one look at the device counts as heard, at most
AWAY_SHORT = browser.AWAY_SHORT
GONE_SECONDS = 120.0  # a device that played and has not answered for this long no longer plays (switched off, a page closed)
LED_NEAR, LED_AGAIN, LED_MOST = 30.0, 10.0, 3  # an episode that is so far before its place is sent there again after so many seconds, so often
NOT_PLAYED_SECONDS = 6.0  # seconds a device stays stopped on a track it was just given: it cannot play it
BUSY_SECONDS = 35.0  # an episode whose turn has come waits so long for a place at the publishers: longer than one of them may take (outward.EPISODE)
MISSING_MOST = 5  # episodes in a row that could not be had: then only music is looked for
NOT_PLAYED_MOST = 3  # that many in a row, and it stays there
NOTICE_SECONDS = 12.0  # how long the page is told of a track that was passed over
GLANCE_SECONDS = 0.25  # a page that looks waits this long for a command on its way, then gets the last known state
KNOWN_FOR = 10.0  # seconds that state is good for: nobody looked since, and much may have changed
_last_entry = 0  # the highest entry id given or restored, of every queue
_entry_lock = threading.Lock()


@dataclass
class SeekHold:
    """A seek sent to the device, shown until the device reports it: its target, when it was sent, the queue entry it
    was made in, how long the device has played since, and the last poll that looked."""

    target: float
    at: float
    index: int | tuple  # in our queue; `_theirs` for another server's music
    seen: float
    was: float  # where it was before
    sent: float  # when the device was told: it may play from there long before it answers
    played: float = 0.0


@dataclass
class Sought:
    """The last seek the device took: from when it may be silent for a moment, and that is no stop (`_silent_after_a_seek`)."""

    at: float
    target: float
    started: int  # the counts of tracks started and of commands at that moment: another one since, and it is over
    told: int


@dataclass
class Entry:
    entry: int  # stable id, carried in the media URL
    track: int  # library track id
    by: str = profiles.MAIN  # the profile that put it in the queue: its listen and play are theirs (server/profiles.py)
    ear: str = ""  # of an episode: another profile that listens to it, and does not follow its podcast. Nothing of that is kept, for nobody
    kind: str = ""  # of an episode's file, once its publisher was asked (podcastrelay.kind): it is in the address a device was given
    guest: int = 0  # who added it, of those who take turns and are no profile here (server/turns.py)
    uncounted: bool = False  # a guest added it, now or once: it plays, and is nobody's listening


def _is_called(other: dict, track: dict | None) -> bool:
    """The device's own API names this very track."""
    if not track or not other["title"]:
        return False
    return all(str(other[k]).casefold() == str(track.get(k) or "").casefold() for k in ("title", "artist") if other[k] and (k == "title" or track.get(k)))


def _whose(e: Entry) -> str:
    return profiles.chosen(e.ear or e.by)


@dataclass
class Asked:
    """The episode that is on, while its publisher is asked what its file is: the device has nothing yet."""

    entry: Entry
    at: float  # where it is to begin


@dataclass
class Spot:
    """How far an episode got, for the profile it plays for: kept in server/podcasts.py now and then."""

    track: int
    who: str
    position: float
    length: float
    seen: float  # when the device said so
    kept: bool = False


@dataclass
class Place:
    """Where the music is (Player._where)."""

    at: float
    length: float  # of the track; 0: not known
    paused: bool
    entry: Entry | None  # of our queue
    elsewhere: otherserver.Music | None  # another server's music
    goes_on: list | None  # Player._goes_on


def _new_entry_id() -> int:
    global _last_entry
    with _entry_lock:
        _last_entry += 1
        return _last_entry


def _entries(track_ids: list[int]) -> list[Entry]:
    """New queue entries, put there by the request's profile."""
    return [Entry(_new_entry_id(), int(t), profiles.current()) for t in track_ids]


def _without_episodes(moved: dict) -> dict:
    """What `_hand_over` gave, with the music only. What played goes on when it is music."""
    queue, index = moved["queue"], moved["index"]
    music = [e for e in queue if not podcasts.is_one(e.track)]
    if len(music) == len(queue):
        return moved
    here = 0 <= index < len(queue) and podcasts.is_one(queue[index].track)
    before = sum(not podcasts.is_one(e.track) for e in queue[: max(0, index)])
    return {**moved, "queue": music, "index": min(before, len(music) - 1) if index >= 0 else -1, **({"mode": "", "at": 0.0} if here else {})}


def _reserve_entry_ids(used: list[int]) -> None:
    """New entries get ids above the restored ones, so no two entries ever share an id. Each device's queue is restored on
    its own, some long after the start (a browser's, when its page comes back): the ids only ever go up."""
    global _last_entry
    with _entry_lock:
        _last_entry = max([*used, _last_entry])


def _sent(entry: Entry) -> podcastrelay.File | None:
    """The file of an episode that this player was sent. Not of one that it never played: somebody else may have, in private."""
    return podcastrelay.known(entry.track) if entry.kind else None


def _track(number: int, plays: podcastrelay.File | None = None) -> dict | None:
    """What an entry of a queue is: a track of the library, or an episode (server/podcasts.py)."""
    if not podcasts.is_one(number):
        return database.get_track(number)
    episode = podcasts.as_track(number, plays)
    return episode and episode | {"waveform": episodewave.there(number)}  # it can come while the episode plays


def _resume_point(number: int, who: str) -> float:
    """Where it last stopped for this profile."""
    return podcasts.begins_at(number, who) if podcasts.is_one(number) else history.resume_point(number, who)


def _theirs(music: otherserver.Music) -> tuple:
    """Another server's track, in place of the number a track of ours has in the queue."""
    return music.base, music.track["id"]


def jump_seconds(body: dict) -> float:
    """ "seconds" of a request: a plain number, JUMP_MOST at most each way."""
    by = body.get("seconds")
    if isinstance(by, bool) or not isinstance(by, int | float) or not -JUMP_MOST <= by <= JUMP_MOST:  # NaN is in no range
        raise ValueError("seconds")
    return float(by)


def jumped(at: float, by: float, duration: float) -> float:
    """Where a jump of `by` seconds leads: never before the start, and a second before the end at most, so that one press too many is not the
    end of it. A rule of every client: shared/cases/jump.json."""
    if by < 0:
        return max(0.0, at + by)
    return max(at, min(at + by, duration - 1)) if duration > 0 else at + by


@dataclass(frozen=True)
class Window:
    """What the readings of a track say: between `lo` and `hi` (epoch seconds) it started. Never changed, only another one put in its place: one
    thread reads the device while others tell it things, and nobody may see half of two."""

    key: object
    lo: float
    hi: float
    seen: float  # when the last reading was taken

    def position(self, now: float) -> float:
        return now - (self.lo + self.hi) / 2

    def spread(self) -> float:
        return self.hi - self.lo

    def next_tick(self, after: float) -> float:
        """The first moment from `after` when the device's count ticks over, if the track started in the middle of
        the window: a reading then splits the window in two."""
        mid = (self.lo + self.hi) / 2
        return mid + math.ceil(after - mid)


class PositionClock:
    """Where the track really is, to a few hundredths of a second, from positions given in whole seconds.

    The Evo reports 0:04:24 for anything from 264.0 to 264.99 s. Each reading, taken at a known time, bounds the moment
    the track started: between `at - pos - 1` and `at - pos`. The player then times its next reading for the moment the
    device's count should tick over if the track started in the middle of that window (`next_tick`): whichever second
    it reports, half the window goes. After 6 to 8 readings the position is known to a few hundredths of a second. A
    reading outside the window (a seek, a pause, another track) starts a new one. The window also widens a little with
    time, for clocks that drift apart over a long track. The VU meters use it to move with the sound."""

    DRIFT = 0.002  # seconds of widening per second (2000 ppm: far more than any clock drifts)

    def __init__(self):
        self.reset()

    def reset(self):
        self.window: Window | None = None  # who needs two things of it takes it once

    def observe(self, key, pos: float, at: float, spread: float = 0.0) -> None:
        """A reading: position `pos` (whole seconds or not) for track `key`, taken at `at` (+/- spread)."""
        whole = float(pos).is_integer()
        lo, hi = at - pos - (1.0 if whole else 0.0) - spread, at - pos + spread
        was = self.window
        if was and key == was.key:
            grow = self.DRIFT * max(0.0, at - was.seen)
            cur_lo, cur_hi = was.lo - grow, was.hi + grow
            if lo <= cur_hi and hi >= cur_lo:  # consistent: narrow the window
                self.window = Window(key, max(cur_lo, lo), min(cur_hi, hi), at)
                return
        self.window = Window(key, lo, hi, at)

    def position(self, now: float) -> float | None:
        w = self.window
        return w.position(now) if w else None

    def spread(self) -> float | None:
        w = self.window
        return w.spread() if w else None

    def next_tick(self, after: float) -> float | None:
        w = self.window
        return w.next_tick(after) if w else None


class Player:
    def __init__(self, queue_file: Path | None = None, poll: bool = True, udn: str | None = None):
        self.lock = threading.RLock()
        self.udn = udn  # the device of this zone (None: the saved one; "": no device chosen)
        self.queue_file = queue_file  # where the queue is kept across restarts (None: not kept, e.g. in tests)
        self._saved_version = -1
        self._writing = threading.Lock()  # the queue's file
        self.device: Device | None = None
        self.queue: list[Entry] = []
        self.version = 0  # bumped on every queue change, so the UI knows when to reload the list
        self.index = -1
        self.transport = "NO_MEDIA_PRESENT"
        self.position = 0.0
        self.duration = 0.0
        self.volume: int | None = None
        self._volume_asked: tuple[int, int, float] | None = None  # (asked for, before, when): did the device follow? (capabilities.py)
        self.error = ""
        self._poll_error = ""  # the error the last failed poll set, cleared when the device answers again
        self.connected = False  # the last poll of the device answered
        self.looked = False  # its device was found and asked once, answer or not
        self._silent_since: float | None = None  # when it stopped answering
        self.standby = False  # the device says it is in standby (StreamMagic devices)
        self._going = False  # it is being sent there: that takes seconds, in which it still says that it is on
        self._powering = threading.RLock()  # one after the other: on and off. Taken before self.lock, never after
        self.external = False  # renderer playing something that is not ours (StreamMagic app, radio, ...)
        self.now: dict | None = None  # what the device says it plays when it is not ours (StreamMagic devices)
        self.times = PauseTimes()
        self.leaving = threading.Lock()  # one choice of another device at a time moves its queue (choose). Taken before any other lock
        self._looks, self._last_look = itertools.count(1), 0  # several ask the device at once: its own thread, and who pressed a button
        self._commands = 0  # what a client asks (pause, play, stop, next, a start) is numbered as it comes: the last one wins
        self._waiting: set[int] = set()  # those that wait for the device to wake up, before their music starts
        self._starts = 0  # the last one of them that starts music, if it can
        self._leaned = 0  # and the one that a Play was left to
        self._held = 0  # Pause was the last word on the commands up to this one: what has not started by now does not
        self._chosen = 0  # the last of them that chose music: an earlier one that still waits for the device does not take its place
        self._wanted = 0  # the last of them that asked for music, no pause and no stop
        self._pausing = -1  # the number of the pause that is being sent
        self._numbers = threading.Lock()
        self._sending = threading.Lock()  # one pause or play at a time is sent and judged. Taken before self.lock, never after
        self._still_since: float | None = None  # when the device was first seen not playing
        self._said = "", 0.0  # the last pause or play that the device took, and when
        self._switched_at = self._started_at = 0.0  # when we last told it to pause or play what came by UPnP, and started a track
        self._over = False  # another source is on over a paused file
        self._file_on = False  # a wax-player's file is what is heard, or was when it was paused
        self.other: otherserver.Music | None = None  # it is the music of another wax-player of the house: still external, but shown in full
        self.user_stopped = True
        self._halted_at = 0.0  # when the music was last stopped by us (_halt)
        self._anew: int | None = None  # entry id of the track after the sleep timer's last one: Play begins it, whatever was heard of it once
        self._given: deque[int] = deque(maxlen=50)  # entry ids sent with SetNextAVTransportURI: a device can keep them after they left our queue
        self._untold: int | None = None  # entry id of a track that was started and has not been seen playing yet
        self._asking: Asked | None = None
        self._unasked_at = 0.0  # when a pause ended that: the device may still be heard with the track before, until it was seen quiet
        self._missing = 0  # episodes in a row that could not be had
        self._silent_start: float | None = None  # since when the device has stopped on it
        self._unplayable: list[str] = []  # titles of the tracks in a row that it did not play
        self._notice: tuple[str, float] = ("", 0.0)  # what the page is told about them, and until when
        self.ended = False  # the queue played to its end: Play goes on with what was added since, or starts it over
        self.next_queued: int | None = None  # entry id already sent with SetNextAVTransportURI
        self.was_playing = False
        self.last_playing_position = 0.0  # where the renderer was at the last poll that saw it playing
        # play counting: time actually heard of the current entry, counted once per start
        self.listen_entry: int | None = None
        self.listened = 0.0
        self.counted = False
        self._first_listen = True  # since the server started: the device may be in the middle of one that the start cut off
        # listening history (server/history.py): the open row of the current listen
        self.listen_id: int | None = None
        self.listen_pos = 0.0  # position of that listen at the last poll that saw it playing
        self.listen_dur = 0.0
        self.listen_heard = 0.0  # seconds heard since the row was opened
        self._play_in: int | None = None  # the row in which the play was made: one track paused for long has two rows, and one play
        self._listen_saved = 0.0
        self._paused_since: float | None = None
        self._paused_at: float | None = None  # since when the device is paused, whether a listen was open or not
        self.history_cursor: int | None = None  # Back past the start of the queue: the history row played last
        self._quiet_entry: int | None = None  # the queue entry that started playing while incognito
        self._last_poll = time.time()
        self._last_word = 0.0  # what a page or a client that plays last said, when it was counted
        self._wake = threading.Event()
        self._made = time.time()
        self._ended_for_good = False  # a browser that left: its thread ends (end_browser)
        self._started = 0  # bumped on every start of a track: a poll begun before it is out of date
        self._went_quiet = True  # it did not play for a moment, while its queue was elsewhere and quiet too: what plays now was begun on the device
        self._by_hand: tuple | None = None  # since when it plays the shared queue of another one (time.monotonic), and that one's `_commands`
        self._vanished = False  # it played, and has not answered since (`_gone`)
        self._volume_told = 0  # bumped after each change of the volume: a reading from before it is dropped
        self._volume_lock = threading.Lock()  # for the volume alone, as `lock` may be busy for seconds. Nothing else is taken inside
        self._told = 0  # bumped after each command to the device (pause, play, stop): the same
        self.clock = PositionClock()  # the precise position, for the VU meters
        self._seek_hold: SeekHold | None = None  # a seek the device has not reported yet
        self._sought: Sought | None = None
        self._goes_on: list | None = None  # [when it was started, where it is to go on] for a track that does not play yet
        self._spot: Spot | None = None  # of the episode that plays
        self._spot_kept = 0.0  # when it was last kept, or the episode began; 0: it was moved since
        self._spot_since = 0.0  # what was said by hand after this is the later word (podcasts.keep_place)
        self._listened: int | None = None  # the entry of the episode that somebody has listened to: written down once
        self._outline_from: tuple[int, float] | None = None  # the entry of the episode that plays, and since when without a pause (server/episodewave.py)
        self._leads_to = 0.0  # where the track just started is to go on: until it is there, how far it got is no news
        self._led, self._led_at = 0, 0.0  # how often it was sent there, and when
        self._jumps = threading.RLock()  # one jump after the other: each counts from where the one before leads
        self.outside = False  # of a browser that is not at home (server/access.py)
        self.listens = ""  # their profile, while it is whose
        self.whose = ""  # of somebody who signed in there: nobody else is given it (server/door.py)
        self.testing = False  # a device test has it (server/devicetest.py): no command either. `calibrating` is on too
        self.calibrating = False  # a timing calibration has the device (server/calibrate.py): no polling meanwhile
        self._last_state: dict[str, dict] = {}  # each profile's, for pages that look while a command is on its way (glance)
        self.lev = levelling.Leveller(self)  # volume levelling between albums (server/levelling.py)
        self.sleep = sleeptimer.SleepTimer(self)  # server/sleeptimer.py
        self._quiet_since: float | None = None  # since when the device plays nothing (renderers.idle_sleep)
        self._slept: tuple[int, float] | None = None  # (entry, position) of our track when the device went to standby: it forgets
        self._unheard: int | None = None  # the entry, an episode, that was current when the server started, until it plays or a device has a place in it
        self._ready: int | None = None  # its entry, when a Pause held it while the device woke up: Play is for it, whatever the device has on
        self._fresh = False  # it was chosen then, and never played: from its beginning
        self._hushed = 0.0  # when: what the device plays by itself as it wakes up is paused about then
        self._lead = 0.02
        self._group: tuple[frozenset[str], float] | None = None  # the Sonos group our music last played in, and when
        self.volume_db: float | None = None  # the device's volume in dB, when it says (StreamMagic, a browser)
        # repeat (off, all: the queue starts over, one: the track again) and shuffle (the tracks after the current one in
        # a random order; _original keeps the order to go back to), kept with the queue
        self.repeat = "off"
        self.shuffle = False
        self._original: list[int] | None = None
        self.turns: list[int] | None = None  # who takes turns with their songs, in the order they joined; None: nobody does (server/turns.py)
        self.turns_of: object = None  # what they take turns in (server/jam.py): a player with an old one is behind
        self.handed = 0  # how often its queue went to another device
        self._left: set[int] = set()  # those of them who left: their number is never given again
        self._ran_out = 0.0  # time.monotonic when the queue came to its end by itself, 0.0: it did not, or something else came since
        self._silenced = 0.0  # since when Pause or Stop is the last word (time.time), 0.0: it is not. No guest of a jam starts music then
        self._modes = ("off", False)  # repeat and shuffle, as they were before that
        self._kept_at = 0.0  # when the queue was last saved before this start
        self._load_queue()
        if poll:  # tests drive _poll() themselves
            threading.Thread(target=self._loop, name="player", daemon=True).start()

    # ── queue persistence ─────────────────────────────────

    def _load_queue(self):
        """Restore the queue saved before a restart, at the same position, paused (never starts playing by itself)."""
        if not self.queue_file:
            return
        try:
            saved = json.loads(self.queue_file.read_text())
            self._kept_at = self.queue_file.stat().st_mtime
        except (OSError, ValueError):
            return
        paths = [p for p in saved.get("paths", []) if isinstance(p, str)]
        saved_entries = saved.get("entries")
        if not (isinstance(saved_entries, list) and len(saved_entries) == len(paths) and all(isinstance(e, int) for e in saved_entries)):
            saved_entries = None  # queue files from before entry ids were kept
        saved_by = saved.get("by")
        if not (isinstance(saved_by, list) and len(saved_by) == len(paths) and all(isinstance(b, str) for b in saved_by)):
            saved_by = [profiles.MAIN] * len(paths)  # queue files from before profiles: the first profile's
        ears = saved.get("ears")
        ears = ears if isinstance(ears, dict) else {}
        ids = database.track_ids_by_path([p for p in paths if not p.startswith(EPISODE)], since=self._kept_at)
        episodes = {p: int(p[len(EPISODE) :].split(".")[0]) for p in paths if re.fullmatch(re.escape(EPISODE) + r"[0-9]{12}\.\w{2,5}", p)}
        if episodes and podcasts.ready():
            there = podcasts.there(list(episodes.values()))
            ids.update({p: n for p, n in episodes.items() if n in there})
        try:
            index = int(saved.get("index", -1))
        except (TypeError, ValueError):
            index = -1
        queue, kept_entries, kept_by, new_index = [], [], [], -1
        for i, p in enumerate(paths):
            if p in ids:
                if i == index:
                    new_index = len(queue)
                queue.append(ids[p])
                kept_by.append(profiles.chosen(saved_by[i]))  # a profile deleted since: the first one
                if saved_entries:
                    kept_entries.append(saved_entries[i])
        if saved_entries:
            # same entry ids as before the restart: the renderer may still be playing one of our URLs (?e=<entry>)
            _reserve_entry_ids(kept_entries)
            self.queue = [Entry(e, t, b) for e, t, b in zip(kept_entries, queue, kept_by, strict=True)]
        else:
            self.queue = [Entry(_new_entry_id(), t, b) for t, b in zip(queue, kept_by, strict=True)]
        kinds = {n: next((k for k, ending in EXTENSIONS.items() if p.endswith(ending)), "") for p, n in episodes.items()}
        for e in self.queue:
            e.kind = kinds.get(e.track, "")
            if e.kind and isinstance(ear := ears.get(str(e.entry)), str):
                e.ear = ear
        guests = saved.get("guests")
        for e in self.queue if isinstance(guests, list) else ():
            e.uncounted = e.entry in guests
        self.index = new_index if new_index >= 0 else (min(index, len(queue) - 1) if queue and index >= 0 else -1)
        self.ended = saved.get("ended") is True
        if (e := self._current()) and podcasts.is_one(e.track):
            self._unheard = e.entry
        self.repeat = saved.get("repeat") if saved.get("repeat") in REPEAT_MODES else "off"
        self.shuffle = saved.get("shuffle") is True
        original = saved.get("original")
        self._original = [e for e in original if isinstance(e, int)] if self.shuffle and isinstance(original, list) else None
        self.sleep.restore(saved.get("sleep"))
        self.version += 1
        self._saved_version = self.version

    def _save_queue(self):
        if not self.queue_file or self.version == self._saved_version:
            return
        if self.version == 0:
            return  # nothing was ever in it: no file for each browser that looked in
        with self.lock:
            entries = list(self.queue)
            index, version = self.index, self.version
            repeat, shuffle = (self.repeat, self.shuffle) if self.turns is None else self._modes  # after a start nobody takes turns any more
            modes = {"repeat": repeat, "shuffle": shuffle, "original": self._original, "ended": self.ended, "sleep": self.sleep.saved()}
        paths = {**moved.going, **database.track_paths([e.track for e in entries])}
        paths.update({e.track: f"{EPISODE}{e.track}{EXTENSIONS[e.kind or UNKNOWN]}" for e in entries if podcasts.is_one(e.track)})
        kept = [e for e in entries if e.track in paths]
        if 0 <= index < len(entries):  # a track before it has left the library: the place moves with the tracks
            index = min(sum(e.track in paths for e in entries[:index]), len(kept) - 1)
        data = {
            "udn": browser.said(self.udn or ""),
            "index": index,
            "paths": [paths[e.track] for e in kept],
            "entries": [e.entry for e in kept],
            "by": [e.by for e in kept],
            **({"ears": ears} if (ears := {str(e.entry): e.ear for e in kept if e.ear}) else {}),
            **({"guests": guests} if (guests := [e.entry for e in kept if e.uncounted]) else {}),
            **modes,
        }
        tmp = self.queue_file.with_suffix(".tmp")
        with self._writing:  # the server's stop saves too, beside the player's own thread; the player's lock is never taken in here
            if version < self._saved_version:
                return  # a newer one was written meanwhile
            try:
                tmp.parent.mkdir(parents=True, exist_ok=True)
                tmp.write_text(json.dumps(data))
                tmp.replace(self.queue_file)
                self._saved_version = version
            except OSError as e:
                self.error = f"could not save the queue: {self._reason(e)}"

    def _reason(self, e: Exception) -> str:
        """Outside: what is wrong with a file, never where it is."""
        return (e.strerror or type(e).__name__) if self.whose and isinstance(e, OSError) else str(e)

    # ── renderer selection ────────────────────────────────

    def select(self, udn: str) -> dict:
        """Move this player to another device. The queue goes with it: what was playing goes on there from about the
        same point and the previous device stops; a paused track waits on the new device (Play resumes where it was)."""
        dev = renderers.get(udn)
        if not dev:
            raise UpnpError("renderer not found, search again")
        with self.lock:
            moved = self._hand_over() if self.device is not None and self.device.udn != udn else None
            if self.device is not dev:
                self.connected = False  # until the first poll of the new device answers
            self.device = dev
            self.error = ""
            self.next_queued = None
            if moved:
                self._take_over(moved)
        renderers.save_settings(renderer_udn=dev.udn, renderer_location=dev.location)
        self._wake.set()
        return self.state()

    def _current(self) -> Entry | None:
        return self.queue[self.index] if 0 <= self.index < len(self.queue) else None

    @contextlib.contextmanager
    def _theirs(self, pos: int, picked: bool = False):
        """(lock held) Somebody presses Play on a queue whose music is over: it ended, was stopped, or has been paused for so long that
        its listen has ended too (PAUSE_ENDS_LISTEN). From `pos` on it is theirs, all of it when it repeats. While it plays, or is
        paused for a moment, only a track they picked (`picked`: Next, Previous, a tap) changes that: `_picked`. Refused by the device:
        it stays with who had it."""
        still = self.transport not in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK") or self.external or self.standby or self._slept is not None
        long_paused = self._long_paused()
        who = profiles.chosen(profiles.current())
        entries = self.queue if self.repeat == "all" else self.queue[pos:]
        over = still or long_paused
        before = [(e, e.by, e.ear) for e in (entries if over else self._picked(pos, entries, who) if picked else []) if (e.ear or e.by) != who]
        heard = self.listen_entry
        if before and over:
            self._close_listen("stopped")
            self.listen_entry = None  # a listen of their own: what the other one heard of this track is not theirs
        if before:
            episodes = [e.track for e, _by, _ear in before if podcasts.is_one(e.track)]
            follows = podcasts.followed(episodes, who) if episodes else set()
            for e, _by, _ear in before:
                if podcasts.is_one(e.track) and e.track not in follows:
                    e.ear = who  # its file is still had through who put it here
                else:
                    e.by, e.ear = who, ""
            self.version += 1  # saved with the queue
        try:
            yield
        except UpnpError:
            if before:
                for e, by, ear in before:
                    e.by, e.ear = by, ear
                self.listen_entry = heard
                self.version += 1
            raise

    def _long_paused(self) -> bool:
        return self.transport == "PAUSED_PLAYBACK" and self._paused_at is not None and time.time() - self._paused_at > PAUSE_ENDS_LISTEN

    def _own_place(self, e: Entry) -> float | None:
        """(lock held) Whoever follows the podcast and takes over an episode from somebody who does not: their own place in it, None for all others."""
        who = profiles.chosen(profiles.current())
        return podcasts.begins_at(e.track, who) if e.ear and e.ear != who and podcasts.follows(e.track, who) else None

    def _picked(self, pos: int, entries: list[Entry], who: str) -> list[Entry]:
        """(lock held) `who` picks the track `pos` while the music goes on: what is theirs with it. All that follows (`entries`), when one
        person queued it all from what plays now. When several did, each keeps their own. While their own music plays, going back gives them that track."""
        if (self.queue[pos].ear or self.queue[pos].by) == who:
            return []
        now = self._current()
        if len({_whose(e) for e in self.queue[max(0, min(pos, self.index)) :] + entries if not e.guest}) <= 1:
            return entries
        return [self.queue[pos]] if now and (now.ear or now.by) == who and pos < self.index else []

    def _playing_ours(self) -> bool:
        return not self.external and 0 <= self.index < len(self.queue) and self.transport in ("PLAYING", "TRANSITIONING")

    def _busy(self) -> bool:
        """The device plays something: our queue, or another source."""
        return self._playing_ours() or (self.external and (self.now or {}).get("state", "play") == "play")

    def sounds(self) -> bool:
        """It is heard now, whatever the source, as last seen (never asked, no lock)."""
        now = self.now if self.external else None
        return self.connected and (now["state"] == "play" if now else self.transport in ("PLAYING", "TRANSITIONING"))

    def _hand_over(self, stop: bool = True) -> dict:
        """(lock held) Give the queue away to another device: our track stops here (another source is left alone; `stop`
        False: nothing is sent, the music has gone there by itself), what was heard stays in the history, and this player
        is left empty. Returns what goes on elsewhere."""
        pausing = self._pausing == self._commands
        self._new_command(quiet=True)  # a Play still being tried again was for this device
        ours = not self.external and 0 <= self.index < len(self.queue)
        mode = ""
        if ours and self.transport in ("PLAYING", "TRANSITIONING"):
            mode = "pause" if pausing and stop else "play"  # a pause this device has not taken yet goes along
        elif ours and self.transport == "PAUSED_PLAYBACK":
            mode = "pause"
        if stop and mode and self.device:
            try:
                self.device.call(AVT, "Stop", InstanceID=0)  # the music moves: this device goes quiet
            except UpnpError:
                pass  # unreachable: nothing to stop
        moved = {
            "queue": list(self.queue),
            "index": self.index,
            "cursor": self.history_cursor,
            "at": self.goes_on_from(),
            "mode": mode,
            "repeat": self.repeat,
            "shuffle": self.shuffle,
            "original": self._original,
            "ended": self.ended,
            "ran_out": self._ran_out,
            "quiet": self._silenced,
            "sleep": self.sleep.saved(),
            "turns": (self.turns, self._left, self._modes, self.turns_of),
        }
        if self.turns is not None:  # they go along
            self.turns, self._left, (self.repeat, self.shuffle) = None, set(), self._modes
        self.handed += 1
        self._close_listen("stopped")  # Play resumes from it
        self._leads_to, self._asking = 0.0, None
        self.listen_entry = None
        self.lev.cancel()  # a volume change waiting for the end of this album
        self.sleep.cancel()  # it goes with the music
        self._slept = self._ready = None
        self._started += 1  # a poll still in flight is out of date
        self.queue, self.index, self.history_cursor, self.ended = [], -1, None, False
        self.version += 1
        self.transport, self.position, self.duration = "NO_MEDIA_PRESENT", 0.0, 0.0
        self.external, self.now, self.was_playing, self.user_stopped, self.next_queued = False, None, False, True, None
        self._group = None
        self._went_quiet, self._by_hand = False, None
        return moved

    def _take_over(self, moved: dict):
        """(lock held) Take a queue handed over by _hand_over: it plays on from about the same point, or waits paused."""
        self._close_listen("stopped")
        self.listen_entry, self._asking, self._unasked_at = None, None, 0.0
        if not podcasts.ready():  # turned off while the queue was on its way
            moved = _without_episodes(moved)
        staying = None
        if self.turns is not None and moved.get("turns", (None,))[0] is None:  # they go on here, with what comes
            staying = [e for e in self.queue[self.index + 1 :] if e.guest]
            here = (self.turns, self._left, (moved.get("repeat", "off"), moved.get("shuffle", False)), self.turns_of)
            moved = {**moved, "queue": moved["queue"] + staying, "repeat": "off", "shuffle": False, "original": None, "turns": here}
        self.queue, self.index, self.history_cursor = moved["queue"], moved["index"], moved["cursor"]
        self.repeat, self.shuffle, self._original = moved.get("repeat", "off"), moved.get("shuffle", False), moved.get("original")
        self.ended = moved.get("ended", False)
        self._ran_out, self._silenced = moved.get("ran_out", 0.0), moved.get("quiet", 0.0)
        turns_, left, modes, self.turns_of = moved.get("turns", (None, set(), ("off", False), None))  # whose they are first: a jam looks without the lock
        self.turns, self._left, self._modes = turns_, left, modes
        if staying:
            self._in_turn()
        if moved.get("sleep"):
            self.sleep.restore(moved["sleep"])
        self._slept = self._ready = None
        self.version += 1
        self.error, self.next_queued = "", None
        try:
            if moved["mode"] == "play":
                self._play_at(self.index)
                if moved["at"] >= 5:
                    self._seek_once_playing(moved["at"])
            elif moved["mode"] == "pause":  # the track waits on this device, stopped, and Play resumes where it was
                url, meta = self._item(self.index)
                self._dev().call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
                self._started += 1
                self.transport = "STOPPED"
                self._halt()
        except UpnpError as e:
            self.error = str(e)

    def _plays_already(self, moved: dict, duration: float, position: float) -> None:
        """(lock held) A queue handed over by _hand_over, whose music is here already: nothing is sent to the device."""
        self._take_over({**moved, "mode": ""})
        self.transport, self.external, self.now, self.user_stopped = "PLAYING", False, None, False
        self.duration, self.position, self.last_playing_position = duration, position, position
        self._started += 1

    def goes_on(self, dev: browser.BrowserDevice, tab: str, report: dict) -> bool:
        """A page (or a client that plays by itself) reports what it plays, and nothing was told to it yet: the server started again, or had
        forgotten this browser after a long silence. When it is a place in this browser's own queue, at the very address it was given for
        it, it goes on as it is, and the queue with it. False: anything else, and it is told that nothing plays.

        What has gone quiet meanwhile, waiting for the server or at the end of its track, sounds again only when the server was not away for
        long: nobody expects music the next morning. Nor does it when the hour of the sleep timer has passed: then it is paused.
        A page says for hours that its track is over, also when that was the end of the music (the queue's, the sleep timer's). So the next track
        starts only when the start cut off this browser's listen of that very track: it was not over yet when the server was last there."""
        state = report.get("state")
        if not dev.untouched or not browser.counters(report) or state not in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK", "ENDED"):
            return False
        with self.lock:
            pos = self._entry_pos(str(report.get("uri") or ""))
            if pos is None:
                return False
            was, self.device, self.index = self.index, dev, pos
            quiet = bool(self.sleep.missed)
            if state in ("TRANSITIONING", "ENDED") and not quiet:
                e = self.queue[was] if 0 <= was < len(self.queue) else self.queue[pos]
                who, episode = profiles.chosen(e.by), podcasts.is_one(e.track)
                cut = podcasts.heard_at(e.track, who) if episode else history.cut_at(e.track, dev.name, who)
                quiet = time.time() - max(cut, self._kept_at) > AWAY_SHORT
                if state == "ENDED":
                    quiet = quiet or self.ended or pos != was or not cut
                    # two browsers can have one name, and the same track last: this queue was saved when the track began, at the latest
                    quiet = quiet or time.time() - self._kept_at > AWAY_SHORT + (length := (_track(e.track) or {"duration": 0})["duration"])
                    if episode and not quiet and length and not e.ear and not _incognito(who):
                        podcasts.keep_place(e.track, who, length, length, cut)
            then = self._next_pos() if state == "ENDED" and not quiet else None
            try:
                uri = self._item(pos)[0]
            except UpnpError:  # no longer in the library
                uri = ""
            if uri != report["uri"] or (state == "ENDED" and then is None) or not dev.take_word(tab, report, uri, state != "PAUSED_PLAYBACK" and not quiet):
                self.index = was
                return False
            if pos != was or self.sleep.missed:
                self.version += 1  # saved
            self._told += 1  # a poll that asked before is out of date
            self.ended, self.user_stopped, self.sleep.missed = False, False, 0.0
            self.next_queued = None  # a device made anew was not told of it
            try:
                if then is not None:
                    self._play_at(then)
                else:
                    self._queue_next()  # at once: near the end of a track, the page needs it to go on without a gap
            except UpnpError as e:
                self.error = str(e)
        self._wake.set()
        return True

    def restore(self):
        """Take this player's device (or the saved one) once discovery has found it."""
        udn = self.udn if self.udn is not None else renderers.load_settings().get("renderer_udn")
        if udn and not self.device and renderers.get(udn):
            self.device = renderers.get(udn)

    def follow(self) -> bool:
        """The device as it is known now: taken when there is none yet, and the new one when it was found or made again. False: none yet, or
        only just now."""
        if not self.device:
            self.restore()
            return False
        fresh = renderers.get(self.device.udn)
        if fresh is not None and fresh is not self.device:
            self.device = fresh  # found again at a new address (DHCP, reboot), or a browser that came back
        return True

    def _dev(self) -> Device:
        if not self.device:
            raise UpnpError("no renderer selected")
        return self.device

    # ── URLs and metadata ─────────────────────────────────

    def _base_url(self) -> str:
        if browser.is_browser(self.device):
            return ""  # the page fetches from the server it was loaded from: relative URLs
        host = config.PUBLIC_HOST or ssdp.local_ip_towards(self._dev().host)
        return f"http://{host}:{config.HTTP_PORT}"

    def _item(self, pos: int) -> tuple[str, str]:
        """(url, DIDL-Lite) for queue position pos."""
        e = self.queue[pos]
        t = _track(e.track)
        if not t:
            raise UpnpError("track no longer in the library")
        if podcasts.is_one(e.track):
            if not podcasts.ready():
                raise UpnpError("podcasts are turned off")
            kind = e.kind = podcastrelay.known_kind(e.track) or e.kind or UNKNOWN
            url = f"{self._base_url()}/media/{e.track}{EXTENSIONS[kind]}?e={e.entry}"
            art = f"{self._base_url()}/art/{t['art_hash']}-800.jpg" if t["art_hash"] else ""
            return url, didl(url, kind, t["title"], t["artist"], t["album"], art, t["duration"], item_id=str(e.track), by_time=False)
        album = database.album_head(t["album_id"])
        ext = "." + t["path"].rsplit(".", 1)[-1].lower()
        base = self._base_url()
        url = f"{base}/media/{t['id']}{ext}?e={e.entry}"
        art = f"{base}/art/{album['art_hash']}-800.jpg" if album.get("art_hash") else ""
        meta = didl(
            url,
            MIME.get(ext, "audio/*"),
            t["title"],
            t["artist"],
            album.get("title", t["album"]),
            art,
            t["duration"],
            item_id=str(t["id"]),
            by_time=ext != ".m4a",
        )
        waveform.prefetch(libraries.resolve(t["path"]), t["duration"], self.outside)  # the seek bar is ready when the track starts
        return url, meta

    def _entry_pos(self, uri: str) -> int | None:
        """The place in the queue that a media URL was made for. No other place, also not one with the same track."""
        m = re.search(r"/media/(\d+)\.\w+\?e=(\d+)", uri or "")
        track, entry = (int(m.group(1)), int(m.group(2))) if m else (0, 0)
        return next((i for i, e in enumerate(self.queue) if e.entry == entry and e.track == track), None) if m else None

    def _was_given(self, uri: str) -> bool:
        """One of our tracks that this device was given as its next, and that has left the queue since."""
        m = re.search(r"/media/\d+\.\w+\?e=(\d+)", uri or "") if self._is_our_host(uri) else None
        return bool(m) and int(m.group(1)) in self._given

    def _queue_pos(self, uri: str) -> int | None:
        """Queue position of the entry a media URL points to, or None if it is not (or no longer) in the queue."""
        m = re.search(r"/media/(\d+)\.\w+\?e=(\d+)", uri or "")
        if not m:
            return None
        track, entry = int(m.group(1)), int(m.group(2))
        queue, index = list(self.queue), self.index  # asked without the lock too: the queue may be another one a moment later
        pos = next((i for i, e in enumerate(queue) if e.entry == entry), None)
        if pos is not None and queue[pos].track == track:
            return pos
        # an entry id we do not know (queue restored from an older file): the current track if it is that track
        if 0 <= index < len(queue) and queue[index].track == track:
            return index
        return None

    # ── commands ──────────────────────────────────────────

    @contextlib.contextmanager
    def _or_as_before(self):
        """(lock held) A change of the queue made for a track that is to play now: put back when the device refuses it or does not answer."""
        queue, index, original, cursor, shuffle = list(self.queue), self.index, self._original, self.history_cursor, self.shuffle
        try:
            yield
        except UpnpError:
            self.queue, self.index, self._original, self.history_cursor, self.shuffle = queue, index, original, cursor, shuffle
            self.version += 1
            raise

    def _room_for(self, tracks: int) -> None:
        if self.whose and tracks > MOST_OUTSIDE:
            raise UpnpError(f"from outside, a queue holds {MOST_OUTSIDE} tracks at most")

    def listens_as(self, profile: str) -> None:
        """Somebody who signed in: what is in their queue is their profile's, also when the owner has just given them another one."""
        with self.lock:
            if self.listens == profile:
                return
            self.listens = profile
            if any(e.by != profile for e in self.queue):
                self._close_listen("stopped")
                self.listen_entry = None  # what the one before heard of this track stays theirs
                for e in self.queue:
                    e.by, e.ear = profile, ""
                self.version += 1

    def play_episode(self, episode: int, from_start: bool = False, at: float | None = None) -> dict:
        """An episode of a podcast that the request's profile follows (else podcasts.NotHere), from its place, or from `at`: alone in the queue."""
        address = podcasts.address(episode, mine=True)
        if at and (long := (podcasts.as_track(episode) or {}).get("duration")):
            at = min(at, max(0.0, long - podcasts.END_MARGIN))
        number = self._new_command()  # before its publisher is asked: a Pause pressed meanwhile is the later word
        try:
            podcastrelay.file(episode, address)  # no lock held: it may take seconds. What it is, and whether it is there at all
        except podcastrelay.Failed as e:
            raise UpnpError("too many episodes play at once" if e.status == 503 else "this episode cannot be had from its publisher now") from None
        return self.play_tracks([episode], at=0.0 if from_start else at, number=self._chooses(number))

    def play_tracks(self, track_ids: list[int], start: int | None = 0, shuffle: bool = False, at: float | None = None, number: int = 0) -> dict:
        """`shuffle`: switched on with it; as it was, otherwise. `start` None: from any of them when shuffled, else from the first.
        `at`, `number`: from play_episode."""
        if not track_ids:
            raise UpnpError("nothing to play")
        self._room_for(len(track_ids))
        if not number and any(map(podcasts.is_one, track_ids)):
            number = self._new_command()  # before a publisher is asked, as in play_episode
            start = max(0, min(start, len(track_ids) - 1)) if start is not None else random.randrange(len(track_ids)) if shuffle else 0
            wanted, start = start, self._to_be_had(track_ids, start, number)
            if start != wanted:
                t = _track(track_ids[wanted])
                self._notice = (f"{t['title'] if t else 'An episode'} could not be had: on to the next one", time.time() + NOTICE_SECONDS)
            self._chooses(number)
        number = number or self._chooses(self._new_command())
        self._wake_for(number)
        with self.lock, self._or_as_before():
            held = self._holds(number)
            if number < self._chosen:
                return self.state()  # other music was chosen while the device woke up
            if any(map(podcasts.is_one, track_ids)) and not podcasts.ready():
                raise UpnpError("podcasts are turned off")  # while the device woke up
            guests = [e for e in self.queue[self.index + 1 :] if e.guest] if self.turns is not None else []  # theirs stay
            if self.turns is not None and shuffle:  # in any order, but the turns go on
                start = random.randrange(len(track_ids)) if start is None else max(0, min(start, len(track_ids) - 1))
                rest = track_ids[:start] + track_ids[start + 1 :]
                random.shuffle(rest)
                track_ids, start, shuffle = [track_ids[start], *rest], 0, False
            self.queue = _entries(track_ids) + guests
            self.version += 1
            self.history_cursor = None
            self.shuffle = self.shuffle or shuffle
            if start is None:
                start = random.randrange(len(self.queue)) if shuffle else 0
            start = max(0, min(start, len(track_ids) - 1))
            if self.shuffle:  # the track asked for first, the others after it in a random order
                self._original = [e.entry for e in self.queue]
                first = self.queue.pop(start)
                random.shuffle(self.queue)
                self.queue.insert(0, first)
                start = 0
            if not held:
                return self._play_at(start, at)
            self._stand_ready(start, at)
        return self._quiet(number)

    def play_album(self, album_id: int, start: int = 0, track_id: int | None = None) -> dict:
        """Play an album from position start, or from track_id when given (e.g. a search result)."""
        album = database.get_album(album_id)
        if not album:
            raise UpnpError("album not found")
        ids = [t["id"] for t in album["tracks"]]
        if track_id is not None and track_id in ids:
            start = ids.index(track_id)
        return self.play_tracks(ids, start)

    def _play_at(self, pos: int, at: float | None = None, asked: bool = False) -> dict:
        """`at`: where an episode begins; None: at its place. `asked`: its publisher was."""
        dev = self._dev()
        if not asked and self._to_be_asked(self.queue[pos]):
            return self._ask_first(pos, at)
        url, meta = self._item(pos)
        self.lev.cancel()
        self._seek_hold = None  # another track: a seek made in the previous one is over
        album = self._album_of(pos)
        if album is not None and (album != self.lev.album_key or self.lev.carried):
            self.lev.album_starts(album)  # before Play: the album starts at its level
        elif podcasts.is_one(self.queue[pos].track):
            self.lev.nothing_to_level()
        self.times.step("sent")
        dev.call(AVT, "SetAVTransportURI", InstanceID=0, CurrentURI=url, CurrentURIMetaData=meta)
        dev.call(AVT, "Play", InstanceID=0, Speed="1")
        self.times.step("taken")
        self._said, self._started_at = ("play", time.time()), time.time()
        self._is_on(pos)
        self._untold = self.queue[pos].entry
        if podcasts.is_one(self.queue[pos].track) and (begins := self._begins_at(pos) if at is None else at):
            self._seek_once_playing(begins)
        self._wake.set()
        return self.state()

    def _is_on(self, pos: int) -> None:
        """(lock held) The entry there is what plays from now on, whatever was before."""
        # the renderer took the new track: the previous listen ends (skipped, or finished when it was at the end)
        self._close_listen("skipped")
        if pos != self.index:
            self.version += 1  # saved with the queue, and an open queue shows it
        self.index, self.position, self.duration, self.next_queued = pos, 0.0, 0.0, None
        self.transport = "TRANSITIONING"  # until a poll sees the new track: a resume seek must not hit the previous one
        self.last_playing_position = 0.0
        self.listen_entry = None  # a new start of the same entry counts again
        self._slept, self._ready, self._unheard, self.sleep.missed = None, None, None, 0.0
        self._started += 1
        self._asking, self._unasked_at = None, 0.0
        self._untold, self._silent_start, self._anew = None, None, None
        self.was_playing = False  # what played before it says nothing about this one
        self.user_stopped, self.external, self.error, self.ended = False, False, "", False
        self._leads_to = 0.0
        self._spot_kept = self._spot_since = time.time()
        self._led = 0
        self._in_turn()

    def _begins_at(self, pos: int) -> float:
        """Where an episode begins for whoever it plays for. Music: at its start."""
        e = self.queue[pos]
        return podcasts.begins_at(e.track, profiles.chosen(e.by)) if podcasts.is_one(e.track) and not e.ear else 0.0

    def _shown_at(self) -> float:
        """(lock held) The position for a page. After a start of the server a device mostly has nothing of ours: then it is where Play goes on in an
        episode, looked up anew each time. Only shown: whatever is done goes by what the device says."""
        e = self._current()
        if not e or e.entry != self._unheard or self.position or self.external or self.ended:
            return self.position
        # one that is awake and paused has it, at its beginning: Play alone goes on from there
        begins_anew = self.standby or self._slept or self.transport in ("STOPPED", "NO_MEDIA_PRESENT", "")
        return self._begins_at(self.index) if begins_anew else self.position

    def goes_on_from(self) -> float:
        """(lock held) Where the music goes on after it was taken off: where it is, or, for an episode that has not come to its place yet, there."""
        e = self._current()
        waits = e and podcasts.is_one(e.track) and self.position < self._leads_to - LED_NEAR
        return self._leads_to if waits else self.position

    def _stand_ready(self, pos: int, at: float | None = None) -> None:
        """(lock held) Chosen, but Pause was pressed before it could start: the current track, not started. Play starts it, at `at` or
        from its beginning (an episode: its place)."""
        self.lev.cancel()
        self._seek_hold = self._asking = None
        self._close_listen("stopped")
        self.version += 1
        at = self._begins_at(pos) if at is None else at
        self.index, self.position, self.duration, self.next_queued = pos, at, 0.0, None
        entry = self.queue[pos].entry
        self._unheard = None
        self._slept, self._ready, self._fresh = (entry, at), entry, not at  # as after a sleep: the device does not have it
        self._hushed = time.time()
        self.listen_entry = None
        self._started += 1  # a poll still in flight describes what was before
        self.was_playing, self.error, self.ended = False, "", False
        self._in_turn()
        self._halt()
        self._wake.set()

    def _stays(self, number: int) -> dict:
        """Play, Next or Back that woke the device, held by a Pause: all is as it was when it went to sleep."""
        with self.lock:
            self._stays_put()
        return self._quiet(number)

    def _stays_put(self) -> dict:
        """(lock held) Our music stands ready where it was."""
        if self._slept:
            self._fresh = self._fresh and self._is_ready()  # chosen while it slept, and held before
            self._ready, self._hushed = self._slept[0], time.time()
        return self.state()

    def _is_ready(self) -> bool:
        """The current track was held by a Pause while the device woke up: Play, Next and Back are for our music, not for the radio it has on."""
        slept = self._slept  # asked without the lock too
        return self._ready is not None and slept is not None and self._ready == slept[0]

    def _quiet(self, number: int) -> dict:
        """Held by a Pause: also what the device plays by itself as it wakes up (the radio it had, say). Not what was asked for since."""
        if number == self._commands and (self.external or self.transport in ("PLAYING", "TRANSITIONING")):
            with contextlib.suppress(UpnpError):
                return self._pause(number)
        return self.state()

    def _next_pos(self, sleep: bool = True) -> int | None:
        """(lock held) The queue position that plays after the current one: the next, the first again (repeat all), the
        same one (repeat one), or None at the end, which the sleep timer may have put here."""
        if not 0 <= self.index < len(self.queue):
            return None
        if sleep and self.sleep.ends_here():
            return None
        if self.repeat == "one" and not podcasts.is_one(self.queue[self.index].track):
            return self.index
        return self._after(self.index)

    def _after(self, pos: int) -> int | None:
        """(lock held) What follows that place, whatever plays; after some episodes in a row that could not be had, only music."""
        music = self._missing >= MISSING_MOST
        if (after := self._first_there(pos + 1, music)) is not None:
            return after
        return self._over_again(music)

    def _first_there(self, start: int, music: bool = False) -> int | None:
        """(lock held) The first place in the queue, from this one on, whose track is still in the library: the others are passed over.
        `music`: episodes too."""
        if start < len(self.queue) and not (music and podcasts.is_one(self.queue[start].track)) and _track(self.queue[start].track):
            return start
        for n in range(start, len(self.queue), 500):  # not one by one: a whole folder may have gone
            some = self.queue[n : n + 500]
            there = database.track_paths([e.track for e in some if not podcasts.is_one(e.track)])
            if not music and (episodes := [e.track for e in some if podcasts.is_one(e.track)]) and podcasts.ready():
                there = {*there, *podcasts.there(episodes)}
            for i, e in enumerate(some, n):
                if e.track in there:
                    return i
        return None

    def _over_again(self, music: bool = False) -> int | None:
        """(lock held) Where the queue begins again when it repeats. Episodes alone do not: after the last one it is quiet."""
        if self.repeat == "off" or not self.queue:
            return None
        if any(podcasts.is_one(e.track) for e in self.queue):
            here = self._current()
            if (self.repeat == "one" and here and podcasts.is_one(here.track)) or (first := self._first_there(0, music=True)) is None:
                return None
            if music:
                return first
        return self._first_there(0)

    # ── an episode's turn ─────────────────────────────────

    def _to_be_asked(self, e: Entry) -> bool:
        """An episode's publisher is asked what its file is, and whether it is there, only now that its turn has come. A page's own player asks by itself."""
        if not podcasts.is_one(e.track) or browser.is_browser(self.device):
            return False
        return not (podcastrelay.known_kind(e.track) and podcasts.follows(e.track, profiles.chosen(e.by)))

    def _ask_first(self, pos: int, at: float | None) -> dict:
        """(lock held) The episode there is on from now, as a track is that the device still loads: what played before it stops, and what is
        pressed is about this one. It starts when its publisher has answered, which no lock waits for."""
        try:  # also one that was last seen stopped: it may have been started since
            self._dev().call(AVT, "Stop", InstanceID=0)
        except UpnpError as e:
            if not (e.code or e.status):
                raise  # it does not answer; one that says no plays another source, which ends when the episode starts
        self.lev.cancel()
        self.lev.nothing_to_level()
        self.clock.reset()
        self._seek_hold = self._goes_on = None
        self._is_on(pos)
        e = self.queue[pos]
        self.position = self._begins_at(pos) if at is None else at
        self._asking = asked = Asked(e, self.position)
        threading.Thread(target=self._ask, args=(asked, e.track, profiles.chosen(e.by)), daemon=True).start()
        return self.state()

    def _ask(self, asked: Asked, episode: int, who: str) -> None:
        there = False
        try:
            with contextlib.suppress(podcasts.NotHere, podcastrelay.Failed, sqlite3.Error):
                if podcasts.ready() and podcasts.follows(episode, who):
                    self._look_at(episode, podcasts.address(episode, mine=False), BUSY_SECONDS, lambda: self._asking is asked)
                    there = True
        finally:
            with self.lock:
                if self._asking is asked:  # else something else was wanted meanwhile
                    self._answered(asked, there)
            self._wake.set()

    @staticmethod
    def _look_at(episode: int, address: str, seconds: float, wanted) -> None:
        """Its publisher is asked. While all places there are taken, by what was tapped just before say, it waits for one: busy is not gone."""
        until = time.monotonic() + seconds
        while True:
            try:
                podcastrelay.file(episode, address)
                return
            except podcastrelay.Failed as e:
                if e.status != 503 or time.monotonic() > until or not wanted():
                    raise
            time.sleep(0.25)

    def _answered(self, asked: Asked, there: bool) -> None:
        """(lock held)"""
        self._asking, self.transport = None, "STOPPED"
        try:
            if there:
                self._play_at(self.index, asked.at, asked=True)
            elif (nxt := self._not_had()) is not None:
                self._play_at(nxt)
            else:
                self._end_of_queue()
                self._ran_out = 0.0
                self.ended = False  # it was not heard: Play tries it again
        except UpnpError as e:
            self.error = str(e)
            self._halt()  # it stays the current one, for Play to try again

    def _not_had(self) -> int | None:
        """(lock held) The episode that is on cannot be had: what comes in its stead, and it is said."""
        self._missing += 1
        t = _track(self.queue[self.index].track)
        nxt = self._after(self.index)
        told = f"{t['title'] if t else 'An episode'} could not be had"
        if nxt is not None:
            self._notice = (f"{told}: on to the next one", time.time() + NOTICE_SECONDS)
        else:
            self.error, self._notice = told if self._missing < 2 else f"{self._missing} episodes in a row could not be had", ("", 0.0)
        return nxt

    def _unasked(self) -> bool:
        """(lock held) Pause, Stop or sleep while its publisher is asked: the episode does not start, and waits for Play at its place."""
        if not self._asking:
            return False
        self._stand_ready(self.index, self._asking.at)
        self.transport, self._unasked_at = "STOPPED", time.time()
        return True

    def _silent_after_a_seek(self, transport: str, uri: str, other: dict | None) -> bool:
        """(lock held) The device played, was just told to seek, and now says that it stopped, or that it has nothing: it opens the file anew (an episode:
        at its publisher), which takes a moment. No news: it is on its way, and the next jump counts from where this one leads. At the end of
        the track, or after a while, it is believed."""
        s = self._sought
        if not s:
            return False
        now = time.time()
        if (
            not 0 <= now - s.at < self.SILENT
            or (s.started, s.told) != (self._started, self._told)
            or self.external
            or self.user_stopped
            or not 0 <= self.index < len(self.queue)
            or self.transport not in ("PLAYING", "TRANSITIONING")  # paused: Play is to start it anew where the device has nothing
        ):
            self._sought = None
            return False
        if transport not in ("STOPPED", "NO_MEDIA_PRESENT", "TRANSITIONING") or (uri and self._queue_pos(uri) != self.index):
            return False
        if transport == "TRANSITIONING" and uri:
            return False  # it says so itself
        track = _track(self.queue[self.index].track)
        if other and other["state"] == "play" and not _is_called(other, track):
            return False  # another source is on
        length = self.duration or (track and track["duration"]) or 0
        if 0 < length <= s.target + now - s.at + END_MARGIN:
            return False  # the track is over
        if self._seek_hold:
            self._seek_hold.at = self._seek_hold.seen = now
        else:  # it had reported its new place already, and played on from there
            at = self.clock.position(now) if self.transport == "PLAYING" else None
            self._hold_seek(self.position if at is None else at, self.index, now)
        self.transport = "TRANSITIONING"
        self.last_playing_position = self.position  # not the place before a jump back from the end
        self._last_poll = now  # nobody hears it meanwhile
        return True

    def _still_the_one_before(self, transport: str, qpos: int | None) -> bool:
        """(lock held) An episode was paused before it started, and the device is seen with our track before it, which it was told to stop: no
        news, it is slow. When it plays on after a while, it is told once more. Long after, somebody started it there."""
        since = time.time() - self._unasked_at
        if not 0 <= since < SETTLES * 4:
            self._unasked_at = 0.0
            return False
        if transport not in ("PLAYING", "TRANSITIONING") or qpos is None or qpos == self.index:
            self._unasked_at = 0.0
            return False
        if since >= SETTLES:
            self._unasked_at = 0.0
            with contextlib.suppress(UpnpError):  # refused: it is shown as it is
                self._dev().call(AVT, "Pause", InstanceID=0)
        return True

    def _to_be_had(self, track_ids: list[int], start: int, number: int) -> int:
        """Where a new queue begins that is asked for from `start`, an episode: there, or at the next one that can be had. No lock is held."""
        for n in range(start, len(track_ids)):
            if not podcasts.is_one(track_ids[n]):
                return n
            if n - start >= MISSING_MOST:
                continue
            with contextlib.suppress(podcasts.NotHere, podcastrelay.Failed):
                self._look_at(track_ids[n], podcasts.address(track_ids[n], mine=True), BUSY_SECONDS / 7, lambda: number == self._commands)
                return n
            if number != self._commands:  # paused, or something else was chosen meanwhile
                return start
        raise UpnpError("this episode cannot be had from its publisher now")

    def _queue_next(self):
        """Send the following entry with SetNextAVTransportURI, again whenever the queue edit changed it. The same track
        again (repeat one, a queue of one) is not chained: the end-of-track fallback starts it again."""
        dev = self.device
        nxt = self._next_pos()
        if not dev or not dev.has(AVT) or "SetNextAVTransportURI" not in _actions(dev):
            return
        if nxt is not None and any(podcasts.is_one(self.queue[i].track) for i in (nxt, self.index)):
            nxt = None  # an episode begins at its place, and may be over before its end: started, never chained
        wanted = self.queue[nxt].entry if nxt is not None and nxt != self.index else None
        if wanted == self.next_queued:
            return
        current = self.queue[self.index].entry if 0 <= self.index < len(self.queue) else None
        if wanted is None and self.next_queued in (None, current):
            self.next_queued = None  # natural end of the queue: nothing was queued beyond it, nothing to clear
            return
        try:
            if wanted is None:  # the next entry was removed: clear it on the renderer
                dev.call(AVT, "SetNextAVTransportURI", InstanceID=0, NextURI="", NextURIMetaData="")
            else:
                url, meta = self._item(nxt)
                # some renderers (the Evo) add a next track to their own queue instead of replacing the one they have:
                # never send the one they already have next (after a restart, a second Play), or it plays twice
                if self._renderer_next(dev) != url:
                    self._given.append(wanted)
                    dev.call(AVT, "SetNextAVTransportURI", InstanceID=0, NextURI=url, NextURIMetaData=meta)
        except UpnpError as e:
            if wanted is not None:
                self.error = str(e)  # some renderers refuse an empty NextURI: harmless, the queue ends there anyway
        self.next_queued = wanted  # once per change; the STOPPED fallback still advances if the renderer refused

    @staticmethod
    def _renderer_next(dev) -> str | None:
        """The next track the renderer has (GetMediaInfo NextURI), or None when it does not say."""
        try:
            return dev.call(AVT, "GetMediaInfo", InstanceID=0).get("NextURI") or None
        except UpnpError:
            return None

    # ── repeat and shuffle ────────────────────────────────

    def set_repeat(self, mode: str) -> dict:
        if mode not in REPEAT_MODES:
            raise ValueError(f"repeat must be one of {', '.join(REPEAT_MODES)}")
        with self.lock:
            if self.turns is not None:
                raise UpnpError("everybody takes turns now: repeat is off")
            self.repeat = mode
            return self._edited()  # the next track may change (the first again, the same one)

    def set_shuffle(self, on: bool) -> dict:
        """On: the tracks after the current one in a random order (the one playing goes on). Off: the queue back in its
        order, from where it is."""
        with self.lock:
            if on == self.shuffle:
                return self.state()
            if self.turns is not None:
                raise UpnpError("everybody takes turns now: shuffle is off")
            current = self.queue[self.index].entry if 0 <= self.index < len(self.queue) else None
            if on:
                self._original = [e.entry for e in self.queue]
                rest = self.queue[self.index + 1 :]
                random.shuffle(rest)
                self.queue[self.index + 1 :] = rest
            else:
                rank = {e: i for i, e in enumerate(self._original or [])}
                self.queue.sort(key=lambda e: rank.get(e.entry, len(rank)))  # stable: tracks added since keep their order, at the end
                self._original = None
                if current is not None:
                    self.index = next(i for i, e in enumerate(self.queue) if e.entry == current)
            self.shuffle = on
            return self._edited()

    # ── queue editing ─────────────────────────────────────

    # ── taking turns (server/turns.py) ────────────────────

    def begin_turns(self, of: object = None) -> None:
        """From now on the songs that wait play in turns. Repeat and shuffle rest meanwhile; the order that is there stays the house's own."""
        with self.lock:
            if self.turns is None:
                self.turns_of, self._ran_out = of, 0.0
                self.turns, self._left, self._modes = [turns.HOUSE], set(), (self.repeat, self.shuffle)
                self.repeat, self.shuffle, self._original = "off", False, None
                self._edited()

    def end_turns(self) -> None:
        """Nobody takes turns any more. What waits stays as it stands, the house's from now on, and nobody knows who added it."""
        with self.lock:
            if self.turns is None:
                return
            for e in self.queue:
                e.guest = turns.HOUSE
            self.turns, self._left, (self.repeat, self.shuffle) = None, set(), self._modes
            self._edited()

    def _takes_part(self, guest: int) -> bool:
        return self.turns is not None and guest != turns.HOUSE and guest in self.turns and guest not in self._left

    def joins(self, guest: int) -> None:
        """`guest`: a number that nobody had before, above 0."""
        with self.lock:
            if self.turns is not None and guest not in self.turns:
                self.turns.append(guest)

    def leaves(self, guest: int) -> None:
        """Their songs that wait go. The one that plays plays to its end, and the round goes on after their place."""
        with self.lock:
            if not self._takes_part(guest):
                return
            self._left.add(guest)
            here = self.index + 1
            self.queue[here:] = [e for e in self.queue[here:] if e.guest != guest]
            self._edited()

    def takes_turns_with(self, guests: set[int]) -> None:
        """These and nobody else: for one who came or went while the queue was on its way to another device."""
        with self.lock:
            if self.turns is None:
                return
            for guest in sorted(guests):
                self.joins(guest)
            for guest in {*self.turns, *(e.guest for e in self.queue[self.index + 1 :])} - guests - self._left - {turns.HOUSE}:
                self.joins(guest)  # else it could not leave
                self.leaves(guest)

    def guest_adds(self, track_id: int, guest: int, by: str, most: int) -> int | None:
        """The entry of a song that somebody added, None when `most` of theirs wait already. `by`: the profile of whoever asked them in, which
        is not theirs and is told to none of them. It starts no music, but for one case: the queue came to its end by itself a moment ago (STARTS_AGAIN),
        in this jam, and nobody pressed Pause or Stop since."""
        if podcasts.is_one(track_id) or not database.get_track(track_id):
            raise UpnpError("this song is not in the library")
        with self.lock:
            if not self._takes_part(guest):
                raise UpnpError("they take no turns here")
            if sum(e.guest == guest for e in self.queue[self.index + 1 :]) >= most:
                return None
            e = Entry(_new_entry_id(), track_id, by, guest=guest, uncounted=True)
            self.queue.append(e)
            self._edited()
            quiet = self._silenced or self.external or self.standby or self._slept
            if self.ended and not quiet and self._ran_out and time.monotonic() - self._ran_out < STARTS_AGAIN:
                if (nxt := self._next_pos()) is not None:
                    try:
                        self._play_at(nxt)
                    except UpnpError as why:  # it waits for Play, as any other
                        self.error = str(why)
                        self._halt()
            return e.entry

    def guest_skips(self, entry: int) -> bool:
        """The song that plays, if it is still this one: the next one comes. It picks nothing: the queue stays with who it was."""
        with self.lock:
            e = self._current()
            if self.turns is None or self.external or self.transport != "PLAYING" or e is None or e.entry != entry:
                return False
            if (nxt := self._after(self.index)) is None:
                return False
            with self._numbers:
                if self._silenced:
                    return False  # Pause or Stop was pressed, and the device may not have taken it yet
                self._numbered()
            self._play_at(nxt)
            return True

    def guest_takes_back(self, entry: int, guest: int) -> bool:
        """Only their own song, and only while it waits."""
        with self.lock:
            at = next((i for i, e in enumerate(self.queue) if e.entry == entry and e.guest == guest), -1)
            if not self._takes_part(guest) or at <= self.index:
                return False
            del self.queue[at]
            self._edited()
            return True

    def _in_turn(self) -> None:
        """(lock held) The songs that wait, put in the order of the turns. Near the end of a song the next one stays: the device has it already."""
        if self.turns is None:
            return
        here = self.index + 1
        rest, before = self.queue[here:], self.queue[self.index].guest if 0 <= self.index < len(self.queue) else None
        stays = []
        if self.next_queued is not None and self.duration and self.duration - self.position < NEXT_STAYS:
            stays = [e for e in rest if e.entry == self.next_queued]
        if stays:
            rest, before = [e for e in rest if e is not stays[0]], stays[0].guest
        self.queue[here:] = stays + turns.order(rest, lambda e: e.guest, self.turns, before)

    def waiting_for(self) -> dict[int, int]:
        """How many songs of each guest wait."""
        with self.lock:
            return dict(collections.Counter(e.guest for e in self.queue[self.index + 1 :] if e.guest))

    def _past_guests(self, at: int) -> int:
        """(lock held) The music goes on with the song at `at`, further down. What guests added before it is not passed over: it waits behind it.
        Where that song stands then."""
        between = self.queue[self.index + 1 : at] if self.turns is not None else []
        wait = [e for e in between if e.guest and _track(e.track)]
        if wait:
            self.queue[self.index + 1 : at + 1] = [*(e for e in between if e not in wait), self.queue[at], *wait]
        return at - len(wait)

    def _own_step(self, at: int, to: int) -> int:
        """(lock held) Where a song of the house goes, moved from `at` to `to` while people take turns: only its place among the house's own counts."""
        own = [i for i, e in enumerate(self.queue) if i > self.index and not e.guest]
        if at not in own:
            raise UpnpError("a guest added this song: its turn decides the place")
        passed = max(1, sum(min(at, to) <= i <= max(at, to) for i in own) - 1) if to != at else 0
        k = own.index(at) + (passed if to > at else -passed)
        return own[max(0, min(len(own) - 1, k))]

    def _edited(self) -> dict:
        self._in_turn()
        self.version += 1
        if self.transport in ("PLAYING", "PAUSED_PLAYBACK", "TRANSITIONING") and not self.external:
            try:
                self._queue_next()
            except UpnpError as e:
                self.error = str(e)
        return self.state()

    def add(self, track_ids: list[int], where: str = "end") -> dict:
        """Add tracks after the current one ("next") or at the end ("end")."""
        if not track_ids:
            raise UpnpError("nothing to add")
        with self.lock:
            self._room_for(len(self.queue) + len(track_ids))
            items = _entries(track_ids)
            at = self.index + 1 if where == "next" and self.index >= 0 else len(self.queue)
            self.queue[at:at] = items
            if self._original is not None:  # shuffled: they keep that place when the order comes back
                current = self.queue[self.index].entry if where == "next" and 0 <= self.index < len(self.queue) else None
                spot = self._original.index(current) + 1 if current in self._original else len(self._original)
                self._original[spot:spot] = [e.entry for e in items]
            return self._edited()

    def _insert(self, at: int, track_id: int, after: bool) -> None:
        """(lock held) A track from the history comes into the queue, before the current one or `after` it. Shuffled: there too when the order comes back."""
        e, current = Entry(_new_entry_id(), track_id, profiles.current()), self._current()
        self.queue.insert(at, e)
        if self._original is not None:  # a new list: the old one is put back when the device refuses the track (_or_as_before)
            spot = self._original.index(current.entry) + after if current and current.entry in self._original else 0
            self._original = [*self._original[:spot], e.entry, *self._original[spot:]]
        self.version += 1

    def add_album(self, album_id: int, where: str = "end") -> dict:
        album = database.get_album(album_id)
        if not album:
            raise UpnpError("album not found")
        return self.add([t["id"] for t in album["tracks"]], where)

    def _place(self, pos: int, entry: int = 0) -> int:
        """Where the track is that a tap was about. `entry`, its lasting number (queue_view), goes before the place, which may be from a list of a moment
        ago: another track must never go in its stead. Without a number, as older clients ask, the place counts. The lock is held."""
        if not entry:
            return pos
        for at, e in enumerate(self.queue):
            if e.entry == entry:
                return at
        raise UpnpError("this track is no longer in the queue")

    def remove(self, pos: int, entry: int = 0) -> dict:
        with self.lock:
            pos = self._place(pos, entry)
            if not 0 <= pos < len(self.queue):
                raise UpnpError("no such queue entry")
            if pos == self.index:
                raise UpnpError("this track is playing; skip it instead")
            del self.queue[pos]
            if pos < self.index:
                self.index -= 1
            return self._edited()

    def move(self, pos: int, to: int, entry: int = 0) -> dict:
        """With `entry` the track goes as many places up or down as from `pos` to `to`, from where it is now, and never past the one that plays:
        it would be skipped, or heard again."""
        with self.lock:
            n = len(self.queue)
            if entry:
                at = self._place(pos, entry)
                if at == self.index:
                    raise UpnpError("this track is playing")
                first, last = (self.index + 1, n - 1) if at > self.index else (0, self.index - 1)
                pos, to = at, max(first, min(last, at + to - pos))
            if self.turns is not None and self.index < pos < n:
                to = self._own_step(pos, to)
            if not (0 <= pos < n and 0 <= to < n):
                raise UpnpError("no such queue entry")
            current = self.queue[self.index].entry if 0 <= self.index < n else None
            self.queue.insert(to, self.queue.pop(pos))
            if current is not None:
                self.index = next(i for i, e in enumerate(self.queue) if e.entry == current)
            return self._edited()

    def jump(self, pos: int, entry: int = 0) -> dict:
        number = self._new_command()  # before the lock, which may be busy: a pause pressed after this is the later command
        with self.lock:
            pos = self._place(pos, entry)
            if not 0 <= pos < len(self.queue):
                raise UpnpError("no such queue entry")
            wanted = self.queue[pos].entry  # a device takes seconds to wake up, and the queue may be changed meanwhile
            self._chooses(number)
        self._wake_for(number)
        with self._or_play(number), self.lock:
            held = self._holds(number) and number == self._commands
            if number == self._commands:
                at = next((i for i, e in enumerate(self.queue) if e.entry == wanted), None)
                if at is None:
                    raise UpnpError("this track is no longer in the queue")
                with self._or_as_before() if self.turns is not None else contextlib.nullcontext():
                    at = self._past_guests(at)
                    if not held:
                        return self._play_on(at)
                self._stand_ready(at)
        if held:
            return self._quiet(number)
        return self.state()  # a later command is the last word: another track was tapped, or a pause

    def no_episodes(self) -> None:
        """Podcasts were turned off: what plays of one ends, and none waits in the queue any more. How far it got stays kept."""
        with self.lock:
            music = [e for e in self.queue if not podcasts.is_one(e.track)]
            if len(music) == len(self.queue):
                return
            e, before = self._current(), sum(not podcasts.is_one(e.track) for e in self.queue[: max(0, self.index)])
            if e is None or not podcasts.is_one(e.track):
                self.queue, self.index = music, before if e else -1
                self._edited()
                return
            left = self._hand_over(stop=not self._slept)  # a device that sleeps is left alone
            self.turns, self._left, self._modes, self.turns_of = left["turns"]
            if music or self.turns is not None:
                self.repeat, self.shuffle, self._original = left["repeat"], left["shuffle"], left["original"]
            if music:  # it waits where the episode was
                self.queue = music
                self._stand_ready(min(before, len(music) - 1), 0.0)

    def clear_upcoming(self) -> dict:
        with self.lock:
            del self.queue[self.index + 1 :]
            return self._edited()

    def queue_view(self, own: bool = False) -> dict:
        """The queue shown. `own`: ours, whoever plays."""
        with self.lock:
            elsewhere = self.other if self.external and not own else None
        if elsewhere:
            return otherserver.queue(elsewhere)
        with self.lock:
            entries = list(self.queue)
            index, version = self.index, self.version
        tracks = database.get_tracks([e.track for e in entries])
        places: dict = {}
        if episodes := {e.track: _sent(e) for e in entries if podcasts.is_one(e.track)}:
            tracks.update(podcasts.as_tracks(episodes))
            places = podcasts.places(list(episodes))
        items, asks = [], profiles.chosen(profiles.current())  # how far somebody is in an episode is told to nobody else
        for pos, e in enumerate(entries):
            t = tracks.get(e.track)
            if t:
                own_place = (
                    places.get(e.track, {"position": 0, "played": False}) if podcasts.is_one(e.track) and not e.ear and profiles.chosen(e.by) == asks else {}
                )
                items.append(
                    {
                        "pos": pos,
                        "entry": e.entry,
                        **t,
                        **own_place,
                        **({"guest": e.guest} if e.guest else {}),
                        "by": profiles.chosen(e.by),
                        "current": pos == index,
                    }
                )
        return {"index": index, "version": version, "items": items}

    def tell_other(self, command: str, body: dict) -> dict | None:
        """A button, while the music of another wax-player plays: that server does it. None: it is for this one."""
        with self.lock:
            self.times.waited()
            elsewhere = self.other if self.external else None
            if not elsewhere or command in ("play", "volume"):  # play: our own music takes the device
                return None
        if command == "jump":
            return self.jump_by(jump_seconds(body))
        return self._tell_server(elsewhere, command, body)

    def _tell_server(self, elsewhere: otherserver.Music, command: str, body: dict) -> dict:
        self._new_command()
        self.times.step("sent on to the other server")
        sent = time.time()
        otherserver.tell(elsewhere, command, body)
        self.times.step("taken")
        with self.lock:
            self._told += 1
            if command in ("pause", "resume"):
                self._switched_at = time.time()
                self._said = "pause" if command == "pause" else "play", self._switched_at
            if command != "seek":
                self._seek_hold = None
            else:
                self._hold_seek(max(0.0, float(body.get("position", 0))), _theirs(elsewhere), sent)
        return self._refresh()

    def _device_control(self, action: str, number: int = 0) -> dict | None:
        """Another source plays (radio, Spotify...): drive the device itself when it allows it."""
        if not (self.external and streammagic.supported(self.device)):
            return None
        if action in ("pause", "play"):
            # a wax-player's file, no longer in the queue or another server's: it came by UPnP, and is driven by it
            tell, state = (self._file_teller(number), self._file_state) if self._file_on else (self._tell_other, self._other_state)
            self._command(action, tell, state, number)
        else:
            streammagic.control(self._dev(), action)
        self._told += 1
        return self._refresh()

    def _names(self, other: dict, track: dict | None) -> bool:
        """The device's own API names this very track, just paused: it is the music it got by UPnP, whatever it says of its state. Not
        for longer than NAMED: a stream can play the same song."""
        since = self._still_since  # each look writes it, and two may be under way
        if not track or since is None or time.time() - since > NAMED:
            return False
        return _is_called(other, track)

    def _file_teller(self, number: int):
        """What says a pause or a play (`_command`) to the file that is on."""

        def tell(action: str) -> bool:
            with self.lock:  # not between the two requests that start a track: a pause would be lost
                if number != self._commands or (action == "pause" and self._unasked()):
                    return False
                self._tell_file(action)
            return True

        return tell

    def _tell_file(self, action: str) -> None:
        if action == "play":
            self._tell(self._dev(), "Play", Speed="1")
        else:
            self._tell(self._dev(), "Pause")

    def _tell_other(self, action: str) -> None:
        self.times.step("sent")
        streammagic.control(self._dev(), action)
        self.times.step("taken")
        self._said = action, time.time()

    def _file_state(self) -> str:
        return self._dev().call(AVT, "GetTransportInfo", InstanceID=0).get("CurrentTransportState", "")

    def _other_state(self) -> str:
        return (streammagic.now_playing(self._dev()) or {}).get("state", "")

    def _new_command(self, quiet: bool = False) -> int:
        """`quiet`: it asks for no music, so a Pause or a Stop before it is still the last word on that."""
        with self._numbers:
            if quiet:
                return self._numbered()
            self._silenced = 0.0
            self._wanted = self._numbered()
            return self._wanted

    def _numbered(self) -> int:
        """(_numbers held)"""
        self._commands += 1
        self.times.command(self._commands)
        return self._commands

    def _chooses(self, number: int) -> int:
        """This command chooses music, and it can be played: what was asked for before is not wanted any more."""
        with self._numbers:
            if number > self._chosen:
                self._chosen = number
                self._waiting.clear()  # a Pause from here on is for this one
        return number

    def _wake_for(self, number: int, starts: bool = True) -> bool:
        """`wake`, for a command that starts music after it: a Pause pressed meanwhile holds it (`_hold`). `starts` False: it may
        only go to another place. True when it waited for the device."""
        waits = bool(self.device and (self.standby or self._going))
        if waits:
            with self._numbers:
                self._waiting.add(number)
                self._starts = number if starts else 0
        try:
            return self.wake() or waits
        except BaseException:
            self._holds(number)
            raise

    def _holds(self, number: int) -> bool:
        """The device is awake: whether a Pause pressed since holds this command."""
        with self._numbers:
            self._waiting.discard(number)
            return number <= self._held

    def _hold(self) -> int:
        """Pause or Stop: what waits for the device to wake up does not start. The number for telling the device, 0 when there is nothing
        to tell: it plays nothing yet, or something else was asked for meanwhile."""
        with self._numbers:
            self._silenced = time.time()
            self._held = last = self._commands
            if not self._waiting:
                return self._numbered()
        with self.lock:  # not while one that was not held starts its track: that one is heard, and the device is told
            if not self.sounds():
                return 0
        with self._numbers:
            return self._numbered() if self._commands == last else 0

    def _go_on(self) -> bool:
        """Play, Next or Back: what waits for the device to wake up may start again. True: the last of them starts music by itself, a
        Play has nothing to add."""
        with self._numbers:
            if self._waiting:
                self._held = 0
            if self._starts != self._commands or self._starts not in self._waiting:
                return False
            self._leaned = self._starts
            return True

    @contextlib.contextmanager
    def _or_play(self, number: int):
        """Next or a tap on a track that cannot be done after all: a Play that was left to it (`_go_on`) is done now."""
        try:
            yield
        except UpnpError:
            with self._numbers:
                left = self._leaned == number == self._commands and number > self._held
            if left:
                with contextlib.suppress(UpnpError):  # what the press itself says comes first
                    self.resume()
            raise

    def _command(self, action: str, tell, state, number: int) -> str | None:
        """Say pause or play, until the device takes it. Right after the opposite command some refuse it, still busy with that one: said
        again every TRY_AGAIN seconds while that can be (SETTLES). "" when it was taken, how the device is when it is as wanted already,
        None when a later command came: that one is the last word. self.lock is not held while it waits."""
        tries = 0
        while True:
            tries += 1
            with self._sending:
                if number != self._commands:
                    return None
                try:
                    return None if tell(action) is False else ""  # False: a later command came while it waited for the player
                except UpnpError as e:
                    if e.code or e.status:
                        self.times.refused()
                    if so := self._so_already(action, e, state, number):
                        self.times.step("taken")
                        return so
                    if number != self._commands:
                        return None
                    said, at = self._said
                    if not (e.code or e.status) or said == action or time.time() - at >= SETTLES or tries * TRY_AGAIN >= SETTLES:
                        raise
            time.sleep(TRY_AGAIN)

    def _so_already(self, action: str, refused: UpnpError, state, number: int) -> str:
        """The device refused a "pause" or a "play": no error when it is so already (its state is the answer, "" when it is not). A
        client whose page is late, or a second tap, says it twice, and some devices refuse that. A command is always sent, never left
        out because we think it is so: what we know can be old, and what the device says can be late too. So right after the opposite
        command its word is not enough. self.lock is not held: a slow device is asked up to three times."""
        said, at = self._said
        began = time.time()
        if not (refused.code or refused.status) or (said != action and began - at < SETTLES):  # without a code it did not answer
            return ""
        for wait in LOOK_AGAIN:
            time.sleep(wait)
            if number != self._commands:
                break
            try:
                now = state()
            except UpnpError:
                return ""
            if now in SO_ALREADY[action]:
                self._told += 1
                return now
            if time.time() - began > LOOK_SECONDS:
                break
        return ""

    def _tell(self, dev: Device, action: str, **args):
        """A command that changes whether the device plays. A poll that asked before it is out of date: its answer may come after."""
        before = self._switched_at
        self.times.step("sent")
        if action in ("Pause", "Play"):
            self._switched_at = time.time()  # a poll can see it before its answer is here
        try:
            dev.call(AVT, action, InstanceID=0, **args)
        except UpnpError:
            self._switched_at = before
            raise
        self.times.step("taken")
        self._told += 1
        if action in ("Pause", "Play"):
            self._switched_at = time.time()
            self._said = action.lower(), self._switched_at

    def pause(self) -> dict:
        number = self._hold()
        if self._asking:
            with self.lock:
                if self._unasked():
                    return self.state()
        return self._pause(number) if number else self.state()

    def _pause(self, number: int) -> dict:
        if (done := self._device_control("pause", number)) is not None:
            return done
        tell = self._file_teller(number)
        started = self._started
        self._pausing = number
        try:
            so = self._command("pause", tell, self._file_state, number)
            if so and self._started != started:  # the next track started by itself just then: the pause is for that one
                started = self._started
                so = self._command("pause", tell, self._file_state, number)
        finally:
            if self._pausing == number:
                self._pausing = -1
        with self.lock:
            if number == self._commands and self._unasked():  # one track was over just then, and it is an episode's turn
                return self.state()
            if so == "STOPPED" and self._started == started:  # between two tracks: the next one does not start, somebody said pause
                self._halt()
            if so == "" and number == self._commands and self.transport == "PLAYING" and not self.external and self._started == started:
                # said at once: a poll asks the device up to six things, one after the other, and a button that changes seconds late
                # is pressed again. The poll comes right after: it saves the listen, and puts this right when the device says otherwise
                at = self.clock.position(time.time())
                if at is not None:
                    self.position = max(0.0, min(at, self.duration) if self.duration else at)
                self.transport = "PAUSED_PLAYBACK"
                self.clock.reset()  # as the poll does: a Play that comes before it goes on from here, not from the old clock
                self.lev.cancel()
                self._wake.set()
                return self.state()
        return self._refresh()

    def resume(self) -> dict:
        if self._go_on():
            return self.state()  # what waits starts, as it was asked to
        if self._asking:
            return self.state()  # as soon as its publisher has answered
        number = self._new_command()
        waited = self._wake_for(number)  # then our music, not the input the device woke up on
        if self._holds(number) and waited:
            return self._stays(number)
        if not (self._slept and (waited or self._is_ready())) and (done := self._device_control("play", number)) is not None:
            return done
        with self.lock:
            if waited and self._holds(number):
                return self._stays_put()  # pressed just now: that Pause was told to the device itself
            if self._slept and 0 <= self.index < len(self.queue) and self.queue[self.index].entry == self._slept[0]:
                # it slept since: a Play alone may find no track there. Ours again, from where it was
                if self.ended:
                    return self._play_on(self._next_pos() or 0)
                e, at, fresh = self.queue[self.index], self._slept[1], self._fresh and self._is_ready()
                was, elsewhere, anew = "" if e.ear or e.uncounted else profiles.chosen(e.by), self._elsewhere(), self._begins_anew(e)
                own = self._own_place(e)
                state = self._play_on(self.index, 0.0 if fresh else None)
                if own is not None:
                    at = own
                elif not fresh and (elsewhere or not at):
                    at = 0.0 if anew or not was else _resume_point(e.track, was)
                if at and at >= 5:
                    self._seek_once_playing(at)
                return state
            anew = browser.is_browser(self.device) and not self.device.uri  # it came back and holds no track, whatever it did before
            if (anew or self.transport in ("STOPPED", "NO_MEDIA_PRESENT")) and self.queue:
                if anew:
                    self._close_listen("stopped")  # if it is still open: its page closed there, and Play goes on from it
                if self.ended:  # what was added after the end, or the queue from its start
                    return self._play_on(self._next_pos() or 0)
                pos = min(max(self.index, 0), len(self.queue) - 1)
                e = self.queue[pos]
                own = self._own_place(e)
                was, begins = (
                    "" if e.ear or e.uncounted else profiles.chosen(e.by),
                    self._begins_anew(e),
                )  # who it played for, also when another person goes on with it
                state = self._play_on(pos)
                at = own if own is not None else 0.0 if begins or not was else _resume_point(e.track, was)  # where this track last stopped, if part way
                if at:
                    self._seek_once_playing(at)
                return state
            if not self.queue and browser.is_browser(self.device):
                raise UpnpError("nothing to play")  # another device may have music of its own, a page has only our queue
            if self.transport == "PAUSED_PLAYBACK" and number == self._commands:
                if self._elsewhere():
                    e = self.queue[self.index]
                    at = 0.0 if e.uncounted else _resume_point(e.track, profiles.chosen(e.by))  # who it played for, also when another person goes on with it
                    with self._theirs(self.index):
                        return self._play_at(self.index, at)
                if (
                    self._long_paused()
                    and not self.external
                    and (own := self._own_place(self.queue[self.index]) if 0 <= self.index < len(self.queue) else None) is not None
                ):
                    with self._theirs(self.index):
                        return self._play_at(self.index, own)
                self._spot_since = time.time()  # what is heard from here on is later than what was said while it was paused

        def tell(action):
            with self.lock:
                if number != self._commands:
                    return False
                with self._theirs(max(self.index, 0)):
                    self._tell_file(action)
            return True

        if self._command("play", tell, self._file_state, number) is not None:
            with self.lock:
                if number == self._commands:  # no Stop since
                    self.user_stopped = False
        return self._refresh()

    def _begins_anew(self, e: Entry) -> bool:
        """(lock held) The music stopped before this track, by the sleep timer. An episode goes on at its place all the same."""
        return e.entry == self._anew and not podcasts.is_one(e.track)

    def _play_on(self, pos: int, at: float | None = None) -> dict:
        """(lock held) Somebody plays the queue from `pos`: it may now be theirs (`_theirs`). `at`: `_play_at`."""
        self._missing = 0
        with self._theirs(pos, picked=True):
            return self._play_at(pos, at)

    @property
    def incognito(self) -> bool:
        """The request's profile is incognito: nothing of theirs is recorded (no history, no plays, no resume point) until it is
        turned off, on any device; kept across restarts."""
        return _incognito(profiles.current())

    def private_for(self, profile: str) -> bool:
        """Private listening is on for this profile, or for whoever queued what plays."""
        return _incognito(profile) or any(_incognito(profiles.chosen(by)) for by in {e.by for e in self.queue[max(self.index, 0) :] if not e.guest})

    def set_incognito(self, on: bool) -> dict:
        """Incognito on: the profile's current listen ends where it is (what was heard before stays), and nothing more of theirs is
        recorded. The track playing when it is turned off is not recorded either; the next one is."""
        who = profiles.current()
        profiles.keep("incognito", bool(on), who)
        for pl in {self, *_zones.values()} if on else ():  # one setting for every device
            with pl.lock:
                if (playing := pl._current()) and profiles.chosen(playing.by) == who:
                    pl._close_listen("stopped")
        return self.state()

    def dev_stop(self):
        """(lock held) Stop the renderer at the end of our queue; the last track stays the current one."""
        if self.transport not in ("STOPPED", "NO_MEDIA_PRESENT"):  # it may have stopped by itself
            self._dev().call(AVT, "Stop", InstanceID=0)
            self.transport = "STOPPED"
        self._end_of_queue()
        self._close_listen("finished")
        self._started += 1  # a poll still in flight describes the leftover

    def _end_of_queue(self):
        """(lock held) The last track is over, or the last one before the sleep timer: then Play goes on with what follows."""
        self.ended, self._missing = True, 0
        self._halt()
        self._ran_out = time.monotonic()
        if self.sleep.ends_here():
            self._ran_out = 0.0
            self.sleep.reached = True
            nxt = self._next_pos(sleep=False)
            if nxt is not None:
                self._anew = self.queue[nxt].entry
                self.index, self.ended, self.position, self.duration = nxt, False, 0.0, 0.0
        self.version += 1  # saved with the queue

    def stop(self) -> dict:
        number = self._hold()
        with self.lock:
            if number != self._commands or self._unasked():  # something else was asked for since: that is the last word
                return self.state()
            self._halt()
            self._tell(self._dev(), "Stop")
            self._halt()  # from now on: the device may have taken long
        return self._refresh()

    def _halt(self) -> None:
        """(lock held) The music is to stay quiet: no next track starts by itself, also not when the device still says for a while that it plays."""
        self.user_stopped, self._halted_at = True, time.time()

    def next(self, skipped: bool = False) -> dict:
        """`skipped`: by the page itself, a track it cannot play. Nobody picked the next one: it stays with who queued it."""
        self._go_on()  # music is wanted again
        number = self._new_command()
        waited = self._wake_for(number)
        if self._holds(number) and waited:
            return self._stays(number)
        if waited and number < self._chosen:
            return self.state()  # other music was chosen while the device woke up
        if not self._is_ready() and (done := self._device_control("next")) is not None:
            return done
        with self._or_play(number), self.lock:
            if waited and self._holds(number):
                return self._stays_put()  # pressed just now: that Pause was told to the device itself
            if waited and number < self._chosen:
                return self.state()
            play = self._play_at if skipped or getattr(self.device, "error", "") else self._play_on  # a client tells the error first
            unheard = play == self._play_at and (e := self._current()) is not None and podcasts.is_one(e.track)
            self._missing = self._missing + 1 if unheard else 0
            if (after := self._after(self.index)) is not None:
                return play(after)  # or, when it repeats, the start again
            raise UpnpError("end of the queue")

    def previous(self) -> dict:
        self._go_on()  # music is wanted again
        number = self._new_command()
        waited = self._wake_for(number, starts=False)  # it may go to the start of the track only
        if self._holds(number) and waited:
            return self._stays(number)
        if waited and number < self._chosen:
            return self.state()  # other music was chosen while the device woke up
        if not self._is_ready() and (done := self._device_control("previous")) is not None:
            return done
        with self.lock:
            if waited and self._holds(number):
                return self._stays_put()  # pressed just now: that Pause was told to the device itself
            if waited and number < self._chosen:
                return self.state()
            if self.external and not self._is_ready():
                return self.state()  # another source plays and the device cannot be driven: leave it alone
            if self.position > 3 and 0 <= self.index < len(self.queue):
                return self._play_on(self.index) if self._is_ready() else self.seek(0)  # the device does not have it yet
            if (before := next((i for i in range(self.index - 1, -1, -1) if _track(self.queue[i].track)), None)) is not None:
                return self._play_on(before)
            # the start of the queue: go on into the history, one listen further back on each press
            current = self.queue[self.index].track if 0 <= self.index < len(self.queue) else None
            before = self.history_cursor or self.listen_id
            r = history.previous_playable(before, skip_track=current)
            if not r:
                if self._is_ready():
                    return self._play_on(self.index)
                return self.seek(0) if current else self.state()
            with self._or_as_before():
                self._insert(0, r["track_id"], after=False)
                self.index += 1 if self.index >= 0 else 0
                self.history_cursor = r["id"]
                return self._play_on(0)

    def play_history(self, listen_id: int, resume: bool = False) -> dict:
        """Play a track from the history now, then go on with the queue; `resume` continues where it stopped."""
        r = history.get(listen_id)
        if not r or not r["track_id"]:
            raise UpnpError("this track is no longer in the library")
        number = self._chooses(self._new_command())
        self._wake_for(number)
        with self.lock, self._or_as_before():
            held = self._holds(number)
            if number < self._chosen:
                return self.state()  # as in play_tracks
            at = self.index + 1 if 0 <= self.index < len(self.queue) else 0
            self._insert(at, r["track_id"], after=True)
            goes_on = resume and r["outcome"] == "stopped" and 10 <= r["position"] < (r["duration"] or 0) - 10
            if not held:
                state = self._play_on(at)
                if goes_on:
                    self._seek_once_playing(r["position"])
                return state
            self._stand_ready(at, r["position"] if goes_on else 0.0)
        return self._quiet(number)

    def _seek_once_playing(self, position: float):
        """Seek as soon as the renderer plays the track just started (a Seek right after Play is refused by some)."""
        if self._asking:
            self._asking.at = self.position = position
            return
        mine = self._goes_on = [self._started, position]
        self._leads_to, self._led_at = position, time.time()

        def run():
            for _ in range(40):
                time.sleep(0.25)
                if self._started != mine[0] or self.transport == "PLAYING":
                    break  # another track started meanwhile, or it plays
            with self._jumps:  # a jump until then has moved it
                started, mine[0] = mine[0], None  # over, also for a tap that is refused only later
                if self._goes_on is not mine:
                    return
                self._goes_on = None  # also when it never played: from now on a jump is a seek again
                if self._started == started and self.transport == "PLAYING":
                    with contextlib.suppress(UpnpError):
                        self._seek_to(mine[1], by_itself=True, only=started)
                        self._refresh()

        threading.Thread(target=run, name="resume-seek", daemon=True).start()

    SEEK_HOLD = 6.0  # seconds a seek's target is shown while the device still reports where it was
    SILENT = 10.0  # seconds after a seek in which a device that says it stopped is still opening the file

    def seek(self, position: float) -> dict:
        self._seek_to(position)
        return self._refresh()

    def jump_by(self, by: float) -> dict:
        """So many seconds forward, or back, from where the device is now: several quick presses add up. It starts nothing."""
        with self._jumps:
            place = self._where()
            if place.length and place.at > place.length - 3 and not place.paused:  # the next track may have begun since the last look
                self._refresh()
                place = self._where()
            to = jumped(place.at, by, place.length)
            if to == place.at:
                pass
            elif place.goes_on:
                place.goes_on[1] = self._leads_to = to  # it is to begin somewhere, once it plays: there then
            elif place.elsewhere:
                return self._tell_server(place.elsewhere, "seek", {"position": to})  # a server from before has no jump
            else:
                self._seek_to(to, place.entry)
        return self._refresh()

    def _where(self) -> Place:
        """Where the music is at this moment."""
        with self.lock:
            elsewhere = self.other if self.external else None
            ours = not self.external and 0 <= self.index < len(self.queue) and self._slept is None and not self.standby
            if self.transport not in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK") or not (elsewhere or ours):
                raise UpnpError("nothing is playing that can be moved")
            now, playing, hold, at = time.time(), self.transport == "PLAYING", self._seek_hold, self.position
            goes_on = self._goes_on if ours and self._goes_on and self._goes_on[0] == self._started else None
            if goes_on:
                at = goes_on[1]
            elif hold and hold.index == (_theirs(elsewhere) if elsewhere else self.index):  # on its way to the place of the last seek
                at = hold.target + hold.played + (now - hold.seen if playing else 0.0)
            elif playing and (precise := self.clock.position(now)) is not None:
                at = precise
            entry = None if elsewhere else self.queue[self.index]
            length = elsewhere.track["duration"] if elsewhere else self.duration
            if entry and length <= 0:  # the device has not said it yet
                track = _track(entry.track)
                length = (track and track["duration"]) or 0
            return Place(max(0.0, min(at, length) if length else at), length or 0, self.transport == "PAUSED_PLAYBACK", entry, elsewhere, goes_on)

    def _seek_to(self, position: float, entry: Entry | None = None, by_itself: bool = False, only: int | None = None) -> None:
        """`entry`, `only`: only while that one is on, or no other track was started since. `by_itself`: nobody asked for this place just now."""
        dev = self._dev()
        with self.lock:
            index, started, told = self.index, self._started, self._told  # another track may begin while the device answers
            if entry and not (0 <= index < len(self.queue) and self.queue[index] is entry) or only not in (None, started):
                return
            if self._asking:
                self._asking.at = self.position = float(position)
                return
            waits, self._goes_on = self._goes_on, None  # the last word is this one
            self._led_at = math.inf  # no look at the device sends it back to its place meanwhile
            track = self.queue[index].track if 0 <= index < len(self.queue) else None
        hinted = track is not None and not podcasts.is_one(track) and not dev.udn.startswith("browser:")
        if hinted:
            seektime.hint(track, float(position))  # the media server corrects a lost byte request (before: the device asks at once)
        sent = time.time()
        try:
            dev.call(AVT, "Seek", InstanceID=0, Unit="REL_TIME", Target=hms(position))
        except Exception:
            if hinted:
                seektime.drop_hint(track)  # no seek: the device's next request is its own
            with self.lock:
                self._goes_on = self._goes_on or waits
                self._led_at = time.time()
            raise
        with self.lock:
            self.lev.cancel()  # the album no longer ends when it was going to: timed again once the position is known
            self._hold_seek(float(position), index, sent)
            self._sought = Sought(time.time(), float(position), started, told)
            self._led_at = time.time()
            if not by_itself:
                self._leads_to = 0.0  # wanted there: this is its place

    def _hold_seek(self, target: float, index: int | tuple, sent: float) -> None:
        """(lock held) Devices take a moment to report the new place."""
        now, hold = time.time(), self._seek_hold
        was = hold.was if hold and hold.index == index else self.position
        self.clock.reset()
        self.position = target
        self._seek_hold = SeekHold(target, now, index, now, was, sent)
        self._spot_kept = 0.0  # an episode's place: the next look keeps it

    def _held_position(self, reported: float, playing: bool, qpos: int | tuple | None) -> float | None:
        """(lock held) The seek target, moved on by the time the device has played since, while the device still reports
        its old place in the track the seek was made in. Another track, or the hold run out: the device's own word."""
        hold = self._seek_hold
        if not hold:
            return None
        now = time.time()
        if qpos != hold.index or now - hold.at > self.SEEK_HOLD:
            self._seek_hold = None
            return None
        if playing:
            hold.played += now - hold.seen  # buffering after the seek (TRANSITIONING) does not move it on
        hold.seen = now
        expected = hold.target + hold.played
        there = abs(reported - expected) <= 3.0
        if there and abs(hold.target - hold.was) <= 6.0:  # the place before is near too: on the right side of it? Devices say whole seconds
            there = int(reported) >= int(hold.target) if hold.target >= hold.was else int(reported) <= int(hold.target + now - hold.sent)
        if there:
            self._seek_hold = None  # the device is there
            return None
        return expected

    def set_volume(self, volume: int) -> dict:
        dev = self._dev()
        self.lev.set_at = 0.0  # the listener's own change: the next reading is the new volume, not levelling
        volume, was = min(int(volume), _max_volume(dev)), self.volume  # the limit set for this device in Settings
        if streammagic.supported(dev):
            self._volume_or_why(dev)
            streammagic.set_volume(dev, volume)  # UPnP SetVolume on the Evo lands at half the level
            self.volume_is(volume)
        elif sonos.set_volume(dev, volume):  # a group of rooms, all of them
            self.volume_is(volume)
            with self.lock:
                self._volume_asked = None  # Sonos shares it out between the rooms
        else:
            self._volume_or_why(dev)
            volume = max(0, volume)
            try:
                dev.call(RC, "SetVolume", InstanceID=0, Channel="Master", DesiredVolume=volume)
            except UpnpError as e:
                if e.code:  # it answered, with a refusal
                    capabilities.volume_refused(dev.udn)
                    self._volume_or_why(dev)
                raise
            self.volume_is(volume)
            with self.lock:
                before = self._volume_asked[1] if self._volume_asked else was
                self._volume_asked = (volume, before, time.time()) if before is not None else None
        return self._refresh()

    def volume_is(self, volume: int) -> None:
        """The device has just been told so: true until it says what came of it. Never waits for `lock`."""
        with self._volume_lock:
            self._volume_told += 1
            self.volume = max(0, volume)
            if self.volume_db is not None:
                self.volume_db = renderers.db_at_step(self.device.udn, self.volume) if self.device else None

    @staticmethod
    def _volume_or_why(dev: Device) -> None:
        why = capabilities.volume_off(dev)
        if why:
            raise UpnpError(f"{dev.name} has no volume to change" if why == "none" else f"The volume is turned off in the settings of {dev.name}")

    def _volume_followed(self, vol: int | None) -> None:
        """(lock held) Some seconds after a change: the level moved, or it is where it was (a device whose volume is fixed says yes to
        a change and does nothing)."""
        if not self._volume_asked or vol is None or self.standby:
            return
        asked, before, at = self._volume_asked
        if vol != before:
            capabilities.volume_moved(self.device.udn, True)
        elif abs(asked - before) < 2:
            pass  # too small to tell
        elif time.time() - at < VOLUME_FOLLOWS:
            return
        else:
            capabilities.volume_moved(self.device.udn, False)
        self._volume_asked = None

    # ── sleep and wake ────────────────────────────────────

    def set_sleep(self, minutes: float | None = None, after: str = "") -> dict:
        """The sleep timer (server/sleeptimer.py): in so many minutes, or after the "track" or the "album". Neither: off."""
        self._dev()
        with self.lock:
            if self.standby and (minutes or after):
                raise UpnpError(f"{self.device.name} is asleep already")
            if minutes or after:
                self.sleep.set(minutes, after)
            else:
                self.sleep.cancel()
            return self._edited()  # what plays next may change; saved with the queue

    def go_to_sleep(self) -> dict:
        """Our music pauses, its place kept, and the device goes to its standby if it has one."""
        self._hold()  # nor one that waits for the device to wake up
        number = self._new_command(quiet=True)  # a Play that is still being tried again does not start the music after it
        dev = self._dev()
        with self.lock:
            if self._wanted > number:
                return self._wanted_awake()
            self._unasked()
            ours = 0 <= self.index < len(self.queue) and not self.external
            playing = self._playing_ours()
            if playing:
                self._tell(dev, "Pause")
        if playing:
            self._poll()  # the exact place
        has_standby = streammagic.supported(dev)
        with self._powering:
            self._going = has_standby  # who wants music from here on waits for it, and wakes it up. Set before it is looked whether somebody does
            try:
                if (state := self._lie_down(number, ours, has_standby)) is not None:
                    return state
                if has_standby:
                    streammagic.set_power(dev, False)
                with self.lock:
                    self.sleep.cancel()
                    self.version += 1
                    self.standby = self.standby or has_standby  # it has just said so: before `_going` ends, or music would find neither
                    self._told += 1
            finally:
                self._going = False
        return self._refresh()

    def _lie_down(self, number: int, ours: bool, has_standby: bool) -> dict | None:
        """(_powering held) All that is to be done before the power. Its state when it stays awake after all."""
        with self.lock:
            if self._wanted > number or (ours and not 0 <= self.index < len(self.queue)):  # the music was taken to another device meanwhile
                return self._wanted_awake()
            if ours and has_standby:
                if not self._slept:
                    stopped = self.transport in ("STOPPED", "NO_MEDIA_PRESENT")  # then the history says where, if part way
                    self._slept = (self.queue[self.index].entry, 0.0 if stopped else self.goes_on_from())
                self._close_listen("stopped")  # the history has the place too
        return None

    def _wanted_awake(self) -> dict:
        """(lock held) Somebody plays something in the moment in which it was to go to sleep, or has taken the music along: it stays awake, and the
        timer is over."""
        self.sleep.cancel()
        self.version += 1
        return self.state()

    def wake(self) -> bool:
        """A device in standby wakes up before music starts. No lock held: it takes a few seconds. True when it was asleep."""
        if not (self.device and (self.standby or self._going)):
            return False
        with self._powering:
            if not (dev := self.device):
                return False
            streammagic.set_power(dev, True)
        self._refresh()
        return True

    def _sleep_if_due(self):
        if not self.sleep.due():
            return
        try:
            self.go_to_sleep()
        except UpnpError as e:
            with self.lock:
                self.error = f"sleep timer: {e}"
                if self.sleep.reached or self.sleep.given_up():  # at the end of an album it is quiet at least
                    self.sleep.cancel()
                    self.version += 1

    def _sleep_if_idle(self):
        """A device with a standby that plays nothing, from us or any source, for its idle minutes goes to it. Its own power-down
        does not: our polls keep it awake. Paused counts as nothing; an input that is on (Aux) plays."""
        dev = self.device
        if not dev or not streammagic.known(dev):
            return
        with self.lock:
            if self.standby or not self.connected or self.calibrating or self.sleep.armed or self._busy():
                self._quiet_since = None
                return
            now = time.time()
            if self._quiet_since is None:
                self._quiet_since = now
            minutes = renderers.idle_sleep(dev.udn) if now - self._quiet_since >= 60 else 0  # the setting read once a minute is enough
            if not minutes or now - self._quiet_since < minutes * 60:
                return
            self._quiet_since = None
        try:
            self.go_to_sleep()
        except UpnpError as e:
            with self.lock:
                self.error = f"sleep when idle: {e}"

    # ── polling ───────────────────────────────────────────

    def _refresh(self) -> dict:
        try:
            self._poll()
        except UpnpError as e:
            self.error = str(e)
        return self.state()

    def _poll(self):
        dev = self.device
        if not dev:
            return
        if sonos.is_sonos(dev) and self._follows_a_group(dev):
            return
        capabilities.look(dev)  # once per device
        look = next(self._looks)
        started, told, volume_told = self._started, self._told, self._volume_told
        began = time.time()
        info = dev.call(AVT, "GetTransportInfo", InstanceID=0)
        asked, said_at = time.time(), time.monotonic()
        pos = dev.call(AVT, "GetPositionInfo", InstanceID=0)
        answered = time.time()
        uri = pos.get("TrackURI", "")
        if self._group and self._group_moved(info.get("CurrentTransportState", ""), uri):
            return
        # not one of our URLs, or ours but not playing: ask the device itself what it plays (any source), outside the lock.
        # A device switched to another input (the Evo on Aux) keeps our paused track loaded: its UPnP side says nothing.
        ours_loaded = self._queue_pos(uri) is not None and self._is_our_host(uri)
        idle = info.get("CurrentTransportState", "") not in ("PLAYING", "TRANSITIONING")
        other_asked = time.time()
        self._still_since = (self._still_since or other_asked) if idle else None
        other = streammagic.now_playing(dev) if not ours_loaded or idle else None
        loaded = info.get("CurrentTransportState", "") in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK")
        elsewhere = otherserver.follow(dev.udn, uri, self.other) if loaded and not self._is_our_host(uri) else None
        if elsewhere and idle and other is not None and other["state"] == "play" and not self._names(other, elsewhere.track):
            elsewhere = None  # paused there, and the device plays something else since
        zone = streammagic.zone(dev)
        standby = zone["standby"]
        vol = None
        if (group_volume := sonos.volume(dev)) is not None:
            vol = group_volume
        elif dev.has(RC):
            try:
                vol = int(dev.call(RC, "GetVolume", InstanceID=0, Channel="Master").get("CurrentVolume", ""))
            except (UpnpError, ValueError):
                vol = None
        volume_db = zone["volume_db"]
        if volume_db is None and dev.udn.startswith("browser:") and vol is not None:
            volume_db = 20 * math.log10(vol / 100) if vol > 0 else -120.0  # the page's gain: what the ear gets
        if volume_db is not None and zone.get("volume_percent") is not None:
            renderers.learn_volume(dev.udn, zone["volume_percent"], volume_db)  # the device's volume curve, for levelling
        with self.lock:
            if started != self._started or told != self._told:
                return  # a track was started, or the device told to do something, while we asked: this answer describes what was before
            if look < self._last_look:
                return  # another look that began later has answered already
            self._last_look = look
            if self._asking:  # it has nothing of ours yet, and says how it was left
                if standby and self._unasked():
                    self.standby = True  # sent to sleep meanwhile, by its remote or its app
                return
            if not standby and self._still_the_one_before(info.get("CurrentTransportState", ""), self._queue_pos(uri)):
                return
            if not standby and self._silent_after_a_seek(info.get("CurrentTransportState", ""), uri, other):
                return
            self.transport = info.get("CurrentTransportState", "")
            if standby:
                if not self.standby and not self._slept and not self.external and 0 <= self.index < len(self.queue):
                    self._slept = (self.queue[self.index].entry, self.goes_on_from())  # sent to sleep elsewhere: its remote, its app
                if self.sleep.armed:
                    self.sleep.cancel()
                    self.version += 1
            self.standby = standby
            self.position = seconds(pos.get("RelTime", ""))
            with self._volume_lock:
                if read := volume_told == self._volume_told:
                    self.volume, self.volume_db = vol, volume_db
            if read:
                self._volume_followed(vol)
            else:
                vol = volume_db = None  # changed while we asked: the next reading tells
            qpos = self._queue_pos(pos.get("TrackURI", ""))
            ours = qpos is not None and qpos < len(self.queue) and self._is_our_host(pos.get("TrackURI", ""))
            if ours and (self.transport == "PLAYING" or (self.position > 0 and not self._slept)):  # what one says that slept is not where it is
                self._unheard = None
            held = self._held_position(self.position, self.transport == "PLAYING", qpos if ours else _theirs(elsewhere) if elsewhere else None)
            if held is not None:
                self.position = held
            elif self._slept and self.transport not in ("PLAYING", "TRANSITIONING"):
                self.position = self._slept[1]  # the device has forgotten it: where Play goes on
            # our track loaded but paused or stopped while the device plays something else: that source is on
            over = other is not None and other["state"] == "play" and self.transport not in ("PLAYING", "TRANSITIONING")
            # we just paused or started it: one of the two APIs is late, it is no other source
            since = self._switched_at if self.transport == "PAUSED_PLAYBACK" else 0.0 if self.was_playing else max(self._switched_at, self._started_at)
            if over and (other_asked - since < SETTLES and not self._over or ours and self._names(other, _track(self.queue[qpos].track))):
                over = False
            self._over = over
            taken_over = ours and over
            if not (loaded and otherserver.is_file(uri)) or over:
                self._file_on = False  # and stays so when that source is paused: Play is for it, not for the file under it
            elif self.transport != "PAUSED_PLAYBACK":
                self._file_on = True
            if self.other and not elsewhere and self.transport in ("STOPPED", "NO_MEDIA_PRESENT"):
                self.external = False  # its music is over
            self.other = elsewhere
            if elsewhere:
                self.external, self.now = True, other
            elif other is not None and (not ours or taken_over):
                self.external = other["state"] in ACTIVE_STATES
                self.now = other if self.external else None
                if self.external:
                    self.position = other["position"]
            elif ours:
                self.external = False  # back on our track (also stopped): no other source any more
            elif self.transport in ("PLAYING", "TRANSITIONING", "PAUSED_PLAYBACK"):
                self.external = not ours and bool(pos.get("TrackURI"))
            elif other is None and not streammagic.known(dev):  # one that has the other API did not answer it just now
                self.external = False  # what it had is over
            if ours and not taken_over:
                self.now = None
            if self._ready is not None and self.external and self.sounds() and time.time() - self._hushed >= SETTLES:
                self._ready = None  # somebody put another source on since: Play is for that one
            if self.external or standby:
                self._ran_out = 0.0  # what was put on since is not to be followed by a guest's song
            follows = self.index  # which of ours plays, unless the device moved on
            removed = qpos is None and self.was_playing and self.transport in ("PLAYING", "TRANSITIONING") and self._was_given(uri)
            if (ours or removed) and qpos != self.index:
                finished = 0 <= self.index < len(self.queue) and (self.duration <= 0 or self.last_playing_position >= self.duration - END_MARGIN)
                if finished and (removed or qpos != self._next_pos()) and not self.user_stopped and self.transport != "PAUSED_PLAYBACK":
                    # the track ended and the renderer went on with a leftover of its own queue (the Evo keeps every
                    # track it was given next): our queue decides, the next of ours or, at its end, the music stops
                    nxt, self.external = self._next_pos(), False
                    try:
                        if nxt is not None:
                            self._play_at(nxt)
                        else:
                            self.dev_stop()
                    except UpnpError as e:
                        self.error = str(e)
                    return
                # a stopped renderer plays nothing to follow: at the end of its queue the Evo points at its first track
                # nor does one in standby, or just out of it, which says "paused" with the track it had before (a CXN100)
                asleep = standby or (self._slept is not None and self.transport == "PAUSED_PLAYBACK")
                if qpos is not None and self.transport not in ("STOPPED", "NO_MEDIA_PRESENT") and not asleep:
                    if finished and self.transport == "TRANSITIONING":  # one that it cannot play is passed over, as when we start it
                        self._untold, self._silent_start = self.queue[qpos].entry, None
                    self.index = qpos = self._past_guests(qpos)  # the renderer moved on by itself (gapless SetNext, its own Next button)
                    self._in_turn()
                    self.version += 1
            if ours and qpos == self.index:
                self.duration = seconds(pos.get("TrackDuration", ""))
                if self.duration <= 0 and 0 <= self.index < len(self.queue):
                    t = _track(self.queue[self.index].track)
                    self.duration = t["duration"] if t else 0  # the Evo reports 0:00:00 for WAV
            if self.transport != "TRANSITIONING" or self.now:
                self.times.seen(self.now["state"] == "play" if self.now else self.transport == "PLAYING", said_at)
            playing = self.transport == "PLAYING" and ours
            if playing and held is None:  # a held seek target is not a reading: the precise clock waits for real ones
                self.clock.observe((self.index, uri), self.position, (asked + answered) / 2, (answered - asked) / 2)
                self._lead = (asked + answered) / 2 - began  # from the start of a poll to the moment it reads the position
            elif elsewhere and self.transport == "PLAYING" and held is None:
                self.clock.observe((elsewhere.base, uri), self.position, (asked + answered) / 2, (answered - asked) / 2)
                self._lead = (asked + answered) / 2 - began
                self.lev.cancel()
            else:
                self.clock.reset()
                if self.external or self.transport != "TRANSITIONING":
                    self.lev.cancel()  # paused, stopped, another source: the album does not end when it was going to
            self._count_listening(playing)
            self._paused_at = (self._paused_at or time.time()) if self.transport == "PAUSED_PLAYBACK" else None
            if playing:
                g = sonos.group(dev.udn)
                self._group = (g.speakers, time.time()) if g and len(g.rooms) > 1 else None
                self.error, self.ended, self._slept = "", False, None
                self._untold, self._unplayable = None, []
                self._missing = 0
                if time.time() - self._halted_at > HALTED and not self.sleep.missed:  # the sleep timer's hour passed while the server was away: no more
                    self.user_stopped = False  # it plays: after a restart of the server, or by its own remote
                if time.time() - self._silenced > HALTED and self._pausing < 0:
                    self._silenced = 0.0
                self._queue_next()
            # fallback: the renderer stopped at the end of a track without chaining. Only at the end: a Stop from
            # the device itself (its remote, the StreamMagic app) mid-track must not start the next track. Nor does one put to sleep near its end.
            near_end = self.duration <= 0 or self.last_playing_position >= self.duration - END_MARGIN
            if self.transport == "STOPPED" and self.was_playing and near_end and not self.user_stopped and not self.external and not standby:
                nxt = self._next_pos()
                if nxt is not None:
                    self._start_next(nxt)
                else:
                    self._end_of_queue()
            if self.transport == "STOPPED" and self.was_playing and not near_end:
                self.user_stopped = True  # stopped on the device: stay stopped
            if began - self._started_at >= SETTLES and (standby or self.external or self.transport == "PAUSED_PLAYBACK"):  # sooner it may be from before
                self._untold = None  # somebody wanted something else since: that it stops one day says nothing of the file
            self._not_played(began)
            if playing:
                self.last_playing_position = self.position
                self._schedule_levelling()
            # between the end of a track and its stop a look may see it change over
            self.was_playing = playing or (self.was_playing and ours and self.transport == "TRANSITIONING" and self.index == follows)
            lev_album = self._album_of(self.index) if ours and not self.sleep.reached else None
            lev_position, lev_entry = self.position, self.queue[self.index].entry if lev_album else None
            at_work = self._started
            self._went_quiet = self._went_quiet or self.transport not in ("PLAYING", "TRANSITIONING")
            by_hand = self.transport == "PLAYING" and qpos is None and self._is_our_host(uri)
        if volume_db is not None and at_work == self._started:  # not for an album that began in this moment
            self.lev.observe(zone.get("volume_percent") if zone.get("volume_percent") is not None else vol, volume_db, lev_album, lev_position, lev_entry)

        if not by_hand or not _played_by_hand(self, uri, seconds(pos.get("RelTime", ""))):
            self._by_hand = None

    def _not_played(self, now: float) -> None:
        """(lock held) A track that was started, and the device stopped on it without ever playing it (a format it does not know, a damaged
        file): on to the next one, and it is said. After a few in a row it is the device, or all of the files: it stays there. A browser
        says it itself, and skips (static/js/browser-player.js)."""
        waits = 0 <= self.index < len(self.queue) and self._untold == self.queue[self.index].entry
        if (
            not waits
            or self.user_stopped
            or self.external
            or self.standby
            or self.transport not in ("STOPPED", "NO_MEDIA_PRESENT")
            or browser.is_browser(self.device)
        ):
            self._silent_start = None
            return
        if self._silent_start is None:
            self._silent_start = now
        t = _track(self.queue[self.index].track)
        nxt = self._next_pos()
        if t and 0 < t["duration"] <= END_MARGIN and now - self._silent_start >= t["duration"]:  # so short that it played between two polls
            self._untold = None
            if nxt is None:
                self._end_of_queue()
            else:
                self._start_next(nxt)
            return
        if now - self._silent_start < NOT_PLAYED_SECONDS:
            return
        self._unplayable.append(t["title"] if t else "a track")
        told = f"{self.device.name} could not play {self._unplayable[-1]}"
        if len(self._unplayable) < NOT_PLAYED_MOST and nxt is not None and nxt != self.index:
            self._notice = (f"{told}: on to the next track", now + NOTICE_SECONDS)
            self._start_next(nxt)
            return
        if len(self._unplayable) > 1:
            told = f"{self.device.name} could not play {len(self._unplayable)} tracks in a row, {self._unplayable[-1]} the last one"
        self.error, self._notice = told, ("", 0.0)
        self.user_stopped, self._untold, self._unplayable = True, None, []

    def _start_next(self, pos: int) -> None:
        try:
            self._play_at(pos)
        except UpnpError as e:
            self.error = str(e)

    def _follows_a_group(self, dev: Device) -> bool:
        """This Sonos speaker plays with a group another one leads: it says "playing", with a track that is not what is
        heard. Not asked then; its own queue waits, stopped, until it plays for itself again."""
        renderers.refresh_groups()
        if renderers.plays_for(dev.udn) == dev.udn:
            return False
        if self._group and self._group_moved("", ""):
            return True
        with self.lock:
            self._close_listen("stopped")
            self.listen_entry = None
            self.lev.cancel()
            self.clock.reset()
            self.transport, self.was_playing, self.user_stopped, self._asking = "STOPPED", False, True, None
            self.external, self.now, self.next_queued = False, None, None
        return True

    def _group_moved(self, transport: str, uri: str) -> bool:
        """Our music played on a Sonos group and this speaker no longer plays it: Sonos may have handed the group to another
        one of its speakers (this one left it), where the music goes on. Then the queue goes there too."""
        group = self._group  # another look may have found out meanwhile
        if not group:
            return False
        speakers, seen = group
        if self._is_our_host(uri) and transport in ("PLAYING", "TRANSITIONING"):
            return False
        if time.time() - seen > HANDOVER_SECONDS:
            self._group = None
            return False
        renderers.refresh_groups(now=True)
        for udn in {renderers.plays_for(u) for u in speakers} - {self.device.udn}:
            heir = renderers.get(udn)
            if not heir:
                continue
            try:
                playing = heir.call(AVT, "GetTransportInfo", InstanceID=0).get("CurrentTransportState") in ("PLAYING", "TRANSITIONING")
                there = heir.call(AVT, "GetPositionInfo", InstanceID=0).get("TrackURI", "")
            except UpnpError:
                continue
            if playing and self._is_our_host(there) and _music_moved(self, heir, there):
                return True
        return False

    def _album_of(self, pos: int) -> str | None:
        """The key of the album at this queue position (in a set, its disc's own, unless it was made one disc), for levelling."""
        if not 0 <= pos < len(self.queue):
            return None
        return database.level_key(self.queue[pos].track) or None

    def reaches(self, entry: int) -> bool:
        """Our queue plays, and this entry is the one playing or the next."""
        with self.lock:
            if not self._playing_ours():
                return False
            nxt = self._next_pos()
            return entry == self.queue[self.index].entry or (nxt is not None and entry == self.queue[nxt].entry)

    def _schedule_levelling(self):
        """(lock held) The next entry starts another album: level for it when the previous album ends, as heard (the
        precise position, the device's sound delay), so the volume changes between the two albums."""
        nxt_pos = self._next_pos()
        if not self.lev.on() or nxt_pos is None or nxt_pos == self.index:
            return
        nxt = self._album_of(nxt_pos)
        if nxt is None or nxt == self._album_of(self.index):
            return
        loudness.want(nxt)  # measured before it starts, if it was not
        now = time.time()
        w = self.clock.window
        if not w or w.spread() > 0.2 or not self.duration:
            return  # not precise yet: the next poll schedules it (or the poll that sees the new album levels it)
        delay = renderers.meter_settings(self.device.udn)["delay_ms"] / 1000
        self.lev.schedule(self.queue[nxt_pos].entry, nxt, now + (self.duration - w.position(now)) + delay)

    def _heard_since(self, now: float) -> float:
        """Seconds of music since the last look, if it plays. A page or a client that plays may have gone silent: the server
        still takes it as playing for a while (browser.STALE), but only time that it spoke for counts. More than POLL_COUNTS
        after a silence: then its position says how much of it was heard (`_count_listening`)."""
        if not browser.is_browser(self.device):
            return max(0.0, min(now - self._last_poll, POLL_COUNTS))  # a stalled poll, or the clock set back, must not count
        word, before = self.device.reported_at, self._last_word
        self._last_word = word
        return max(0.0, word - before)

    def _heard(self, seconds: float, entry) -> None:
        """Seconds of the current listen; past half the track or 4 minutes it is a play."""
        self.listened += seconds
        self.listen_heard += seconds
        if self.counted or not entry:
            return
        t = database.get_track(entry.track)
        if t and userdata.counts_as_play(self.listened, t["duration"]):
            self.counted, self._play_in = True, self.listen_id
            userdata.record_play(entry.track, self.device.name if self.device else "", profiles.chosen(entry.by), self.listen_id)
            self._listen_saved = 0.0  # save the row now, with counted set

    def _count_listening(self, playing: bool):
        """Follow the current listen: seconds heard (one play past half the track or 4 min, as before) and its row in
        the history (opened when it starts playing, saved every 30 s, closed when it ends, is skipped or stops)."""
        now = time.time()
        elapsed = self._heard_since(now)
        silent = elapsed > POLL_COUNTS
        self._last_poll = now
        entry = self.queue[self.index] if 0 <= self.index < len(self.queue) and not self.external else None
        if (entry.entry if entry else None) != self.listen_entry:
            if silent:  # it went on to this track meanwhile: up to its position is this one's, before that the end of the other
                by_itself = entry and self.listen_id is not None  # a command closes the listen first
                here = min(elapsed, self.position) if by_itself else 0.0
                rest = min(elapsed - here, max(0.0, self.listen_dur - self.listen_pos)) if by_itself else 0.0
                if rest:
                    self.listen_pos += rest
                    self._heard(rest, next((e for e in self.queue if e.entry == self.listen_entry), None))
                elapsed, silent = here, False
            self._close_listen("stopped")  # the renderer moved on by itself (finished), or another source took over
            self.listen_entry, self.listened, self.counted = (entry.entry if entry else None), 0.0, False
            self._quiet_entry = None
        if silent:  # no more than its position has moved on
            on = self.position - self.listen_pos
            if on < 0 and self.repeat == "one" and elapsed >= on + self.listen_dur - POLL_COUNTS:  # to the end, and again from the start
                on += self.listen_dur
            elapsed = min(elapsed, max(0.0, on)) if self.listen_id is not None else 0.0
        if not entry:
            return
        by = profiles.chosen(entry.by)  # a profile removed since: the first one
        episode = podcasts.is_one(entry.track)
        if _incognito(by) or entry.uncounted or self._quiet_entry == self.listen_entry:
            # a guest's song is nobody's listening. Incognito: the track playing then is never recorded, even if incognito is turned off before its end
            self._quiet_entry = self.listen_entry
            return
        if episode:
            self._follow_episode(entry, by, playing, now)  # not in the history, nor a play
            return
        if not playing:
            if self.listen_id is not None:
                if silent and elapsed:  # it played on before it paused
                    self.listen_pos = self.position
                    self._heard(elapsed, entry)
                    self._paused_since = None  # saved below
                if self._paused_since is None:  # just paused: save where, so a restart resumes from here
                    self._paused_since = now
                    history.update_listen(self.listen_id, self.listen_pos, self.listen_heard, self._play_in == self.listen_id)
                if self.transport in ("STOPPED", "NO_MEDIA_PRESENT") or now - self._paused_since > PAUSE_ENDS_LISTEN:
                    self._close_listen("stopped")
            return
        self._paused_since = None
        if self.listen_id is None and self.listen_entry != getattr(self, "_listen_missing", None):
            t = database.get_track(entry.track)
            self.listen_heard = 0.0
            self._go_on_after_a_start(entry, by, now)
            if self.listen_id is None:
                self.listen_id = history.open_listen(entry.track, self.position, self.device.name if self.device else "", by)
            if self.listen_id is None:
                self._listen_missing = self.listen_entry  # no longer in the library: do not look it up every second
            self.listen_dur = self.duration or (t["duration"] if t else 0)
            self._listen_saved = now
        self.listen_pos = self.position
        if self.duration:
            self.listen_dur = self.duration
        self._heard(elapsed, entry)
        if self.listen_id is not None and now - self._listen_saved >= history.SAVE_EVERY:
            history.update_listen(self.listen_id, self.listen_pos, self.listen_heard, self._play_in == self.listen_id)
            self._listen_saved = now

    def _follow_episode(self, entry: Entry, who: str, playing: bool, now: float) -> None:
        """(lock held) How far it got: kept every 30 s, and when it pauses, stops or leaves (`_close_listen`)."""
        if self._leads_to and self.position < self._leads_to - LED_NEAR:
            # Not at its place yet: it was slow to start, was paused at once, or refused to go there. The place stays as it is, until it
            # gets there or somebody moves it
            if playing and not self._goes_on and self._led < LED_MOST and now - self._led_at > LED_AGAIN:
                self._led += 1
                self._seek_once_playing(self._leads_to)
            return
        if entry.ear:
            if playing and not self._seek_hold:
                self._leads_to = 0.0
            return
        if not playing:
            self._outline_from = None
        elif not self._outline_from or self._outline_from[0] != entry.entry:
            self._outline_from = entry.entry, time.monotonic()
        elif time.monotonic() - self._outline_from[1] >= episodewave.WAITS:
            with contextlib.suppress(sqlite3.Error):  # the music goes on
                if self._listened != entry.entry:
                    self._listened = entry.entry
                    podcasts.heard_now(entry.track, who)
                    episodewave.saw(entry.track)
                    if not self.outside:
                        episodeahead.played(entry.track)
                if not self.outside:
                    episodewave.want(entry.track, who)
        if playing:
            if not self._seek_hold:  # the device says so itself
                self._leads_to = 0.0
            self._spot = Spot(entry.track, who, self.position, self.duration, self._said_at(now))
            if now - self._spot_kept < history.SAVE_EVERY:
                return
        elif not self._spot_since and not self._spot:  # paused since before the server started: what is said from here on is later
            self._spot_since = now
        elif self._spot and not self._spot_kept and self.transport == "PAUSED_PLAYBACK":  # moved while it is paused
            self._spot = Spot(entry.track, who, self.position, self.duration, now)
        self._keep_spot()

    def _said_at(self, now: float) -> float:
        """(lock held) When the position was the device's word, or a seek's. A page or a client that has gone silent is taken as playing for a
        while: what is said elsewhere meanwhile is later than its last word."""
        if not browser.is_browser(self.device):
            return now
        return min(now, max(self.device.reported_at, self._seek_hold.sent if self._seek_hold else 0.0) or now)

    def _keep_spot(self) -> None:
        """(lock held) Once for each look at the device."""
        spot = self._spot
        if not spot or spot.kept:
            return
        spot.kept = True
        try:
            kept = podcasts.keep_place(spot.track, spot.who, spot.position, spot.length, self._spot_since, spot.seen)
        except sqlite3.Error as e:  # a full disk: the music goes on
            print(f"  the place in an episode could not be kept: {e}")
            kept = False
        self._spot_kept = time.time()
        if kept:
            self._spot_since = min(self._spot_kept, max(self._spot_since, spot.seen))

    def _elsewhere(self) -> bool:
        """(lock held) Whoever the episode here plays for got to another place in it since it was heard here: Play goes on there."""
        e = self._current()
        if not self._spot_since or e is None or self.external or not podcasts.is_one(e.track) or e.ear or _incognito(who := profiles.chosen(e.by)):
            return False
        return podcasts.got_elsewhere(e.track, who, self._spot_since, self._slept[1] if self._slept else self.position)

    def _go_on_after_a_start(self, entry: Entry, by: str, now: float) -> None:
        """The server started again while the device played on: the same listen goes on, and makes one play at most."""
        first, self._first_listen = self._first_listen, False
        cut = history.cut_off(entry.track, self.position, self.device.name, by) if first and not self._started and self.device else None
        if not cut:
            return
        self.listened, self.counted = cut["listened"], bool(cut["counted"])
        if now - cut["ended_at"] <= PAUSE_ENDS_LISTEN:  # else a row of its own, as after any long pause
            self.listen_id, self.listen_heard = cut["id"], cut["listened"]
            self._play_in = cut["id"] if self.counted else None
            history.update_listen(self.listen_id, self.position, self.listen_heard, self.counted)  # open again: another start may follow soon

    def _close_listen(self, outcome: str):
        """Close the open history row: finished when it was at the end of the track, else `outcome`. An episode's place is kept."""
        self._keep_spot()
        self._spot = None
        if self.listen_id is None:
            return
        if self.listen_dur and self.listen_pos >= self.listen_dur - END_MARGIN:
            outcome = "finished"
        try:
            if outcome == "skipped" and self.listen_heard < history.PASS_THROUGH and not self.counted:
                history.discard(self.listen_id)  # only passed through (Back, Next pressed quickly): not a listen
            else:
                history.update_listen(self.listen_id, self.listen_pos, self.listen_heard, self._play_in == self.listen_id, outcome)
        finally:
            self.listen_id, self._paused_since = None, None

    def _is_our_host(self, uri: str) -> bool:
        if uri.startswith("/media/"):
            return True  # a browser on this server (relative URL)
        try:
            at = urllib.parse.urlparse(uri)
            if at.port != config.HTTP_PORT:
                return False
        except ValueError:
            return False
        # another wax-player of the house has the same port: its music is another source, not ours
        return at.hostname == config.PUBLIC_HOST or at.hostname in ssdp.own_ips() or at.hostname == ssdp.local_ip_towards(self._dev().host)

    def silent_from(self) -> float:
        """Since when a browser's page has not synced (now, while it does)."""
        if self.device is None:
            return self._made  # it never came
        return self._silent_since or time.time()

    def _page_left(self) -> bool:
        """This is the player of a browser whose page has been gone for long."""
        return (self.udn or "").startswith("browser:") and time.time() - self.silent_from() >= browser.FORGET

    def end(self) -> None:
        """Nothing follows this device any more (end_browser)."""
        with self.lock:
            self._close_listen("stopped")
            self._ended_for_good = True
        self._save_queue()
        self._wake.set()

    def _loop(self):
        while not self._ended_for_good:
            try:
                wait = self._next_poll()
            except Exception:  # noqa: BLE001 - nor for this
                wait = POLL_SECONDS
            self._wake.wait(timeout=wait)
            self._wake.clear()
            if self._ended_for_good:
                return
            try:
                self._step()
            except Exception as e:  # noqa: BLE001 - without this thread the device is never followed again
                with self.lock:
                    self.error = f"player error: {self._reason(e)}"

    def _step(self):
        if self._page_left():
            end_browser(self)
            return
        self._save_queue()
        if not self.follow():
            return
        if not self.calibrating:  # else the clicks play: the calibration times the device itself, and gives it back after
            self.poll_once()
            if self.connected and not self.standby and devicetest.left_volume(self.device.udn):
                devicetest.give_volume_back(self.device)  # a restart cut a device test short
            self._sleep_if_due()
            self._sleep_if_idle()

    def _does_not_answer(self, why: str) -> None:
        """(lock held)"""
        self.error = self._poll_error = why
        self.connected = False
        now = time.time()
        if self._silent_since is None:
            self._silent_since = now
        elif now - self._silent_since >= GONE_SECONDS and (self.external or self.transport in ("PLAYING", "TRANSITIONING")):
            self._gone()

    def poll_once(self):
        """One poll of the device; an unreachable device is "not connected" until it answers again."""
        with self.lock:
            self._last_state = {who: s for who, s in self._last_state.items() if time.time() - s["server_time"] < KNOWN_FOR}
            before = self._last_look
        try:
            self._poll()
            with self.lock:
                self.connected, self._silent_since, self._vanished = True, None, False
                if self.error and self.error == self._poll_error:
                    self.error = ""  # the device answers again: its "unreachable" is over, or a fault of ours (an action's own error stays)
                self._poll_error = ""
        except UpnpError as e:
            with self.lock:
                if self._last_look == before:  # else another look has got its answer since, and this one began earlier
                    self._does_not_answer(str(e))
        except Exception as e:  # noqa: BLE001 - never let the poll thread die
            with self.lock:
                self.error = self._poll_error = f"player error: {self._reason(e)}"
        self.looked = self.looked or self.device is not None

    def _gone(self):
        """(lock held) The device has not answered for GONE_SECONDS while something played: taken as stopped where it was. Left as
        it was, it would play for ever: its listen stayed open, and new versions never installed (anything_plays). Should it
        answer again, the next poll takes what it says."""
        self._close_listen("stopped")
        self.listen_entry = None
        self.lev.cancel()
        self.clock.reset()
        self.transport, self.was_playing, self.user_stopped = "STOPPED", False, True
        self.external, self.now, self.other, self._asking = False, None, None, None
        self._vanished = True

    # ── state for the UI ──────────────────────────────────

    def _has_history(self) -> bool:
        """Whether the request's profile has a history to go back into."""
        seen = self.__dict__.setdefault("_history_seen", set())
        if profiles.current() not in seen and _history_exists():
            seen.add(profiles.current())  # once true, stays true (rows are only removed by the size limit)
        return profiles.current() in seen

    def zone_udn(self) -> str:
        return self.udn if self.udn is not None else (self.device.udn if self.device else "")

    def _next_poll(self) -> float:
        """Seconds to the next poll: about POLL_SECONDS, timed to narrow the position while it is not yet precise."""
        now = time.time()
        w = self.clock.window
        if w and w.spread() > 0.02:
            return min(1.6, max(0.3, w.next_tick(now + POLL_SECONDS * 0.6) - now - self._lead))
        return POLL_SECONDS * random.uniform(0.9, 1.1)  # nosec B311 - timing, not security

    def _clock_json(self, playing: bool) -> dict | None:
        now = time.time()
        elsewhere = self.other if self.external else None
        w = self.clock.window if playing and (elsewhere or not self.external) else None
        if not w:
            return None
        pos = w.position(now)
        if duration := elsewhere.track["duration"] if elsewhere else self.duration:
            pos = min(pos, duration)
        return {"position": round(max(0.0, pos), 3), "at": now, "spread": round(w.spread(), 3)}

    def glance(self) -> dict:
        """The state for a page that only looks. A command on its way to a slow or silent device holds the lock for some seconds: the
        page gets what was known just before, not a wait. The clock says when its position was read, so it still moves. The volume is the last
        known one, as the next step up or down starts from it."""
        who = profiles.current()
        last = self._last_state.get(who)
        if self.lock.acquire(timeout=GLANCE_SECONDS if last else -1):
            try:
                self._last_state[who] = s = self.state()
            finally:
                self.lock.release()
            return s
        with self._volume_lock:
            return {**last, "volume": self.volume, "volume_db": self.volume_db, "server_time": time.time()}

    def state(self) -> dict:
        with self.lock:
            track = None
            elsewhere = self.other if self.external else None
            if elsewhere and not elsewhere.ours:
                track = {**elsewhere.track, "liked": False}
            elif elsewhere or (0 <= self.index < len(self.queue) and not self.external):
                t = _track(elsewhere.track["id"]) if elsewhere else _track(self.queue[self.index].track, _sent(self.queue[self.index]))
                if t and t.get("kind"):
                    color = covercolors.known(t["art_hash"])
                    if color is None:
                        covercolors.soon(t["art_hash"])
                    length = self.duration or t["duration"]
                    who = "" if elsewhere else profiles.chosen(self.queue[self.index].by)  # another server makes them for what it plays
                    quiet = not who or bool(self.queue[self.index].ear) or _incognito(who) or self._quiet_entry == self.queue[self.index].entry
                    track = {**t, "cover_color": color, "duration": length, "liked": podcasts.likes(t["id"])}
                    track |= {"marks_turn": podcastmarks.turn(t["id"] - podcasts.NUMBERS)} | episodewave.words(t["id"], who, length, self.outside, quiet)
                elif t:
                    album = database.album_head(t["album_id"])  # at every poll of every page: not the whole album
                    if album and album["cover_color"] is None:
                        covercolors.soon(album["art_hash"])
                    track = {
                        "id": t["id"],
                        "title": t["title"],
                        "artist": t["artist"],
                        "album": album.get("title", t["album"]),
                        "album_id": t["album_id"],
                        "disc_no": t["album_disc"],
                        "disc_name": t["disc_name"],
                        "art_hash": album.get("art_hash", ""),
                        "cover_color": album.get("cover_color"),
                        "duration": (elsewhere.track["duration"] if elsewhere else self.duration) or t["duration"],
                        "liked": bool(database.query("SELECT 1 FROM u.likes WHERE profile = wax_profile() AND kind = 'track' AND key = ?", (t["path"],))),
                    }
            dev = self.device
            now = None
            if self.external and self.now and not track:
                n = self.now
                now = {k: n[k] for k in ("title", "artist", "album", "source", "duration", "encoding", "state")}
                # a short key of the cover URL: the browser asks /api/player/art?v=<key>, a new cover gets a new key
                now["art"] = hashlib.sha1(n["art_url"].encode(), usedforsecurity=False).hexdigest()[:12] if n["art_url"] else ""
            if now:
                playing = now["state"] == "play"
            else:
                playing = self.transport in ("PLAYING", "TRANSITIONING") and (not self.external or track is not None)
            state = {
                "zone": browser.said(self.zone_udn()),  # the device this state is about (also before it is found again)
                "renderer": dev.to_json() if dev else None,
                "transport": self.transport,
                "playing": playing,
                "external": self.external and not track,
                "incognito": self.incognito,
                "profile": profiles.chosen(profiles.current()),  # who this answer is about: not who asked, when that one is gone
                "likes": userdata.likes_said(profiles.chosen(profiles.current())),
                "by": profiles.chosen(entry.by) if (entry := self._current()) and not self.external else "",  # who it counts for
                "now": now,  # the device's own playback (another source), when it tells
                "track": track,
                "position": self._shown_at(),
                "index": self.index,
                "queue_length": len(self.queue),
                "queue_version": self.version,
                "has_next": bool(now) or (not self.external and (self._first_there(self.index + 1) is not None or self._over_again() is not None)),
                "repeat": self.repeat,  # off, all, one
                "shuffle": self.shuffle,
                # Back also goes past the start of the queue, into the history
                "has_previous": bool(now) or (not self.external and (self.index > 0 or self._has_history())),
                "volume": self.volume,
                # no volume control while the device does not answer or sleeps: a change would not be heard
                # nor when its own settings keep it off, or it refused one (server/capabilities.py)
                "can_volume": not capabilities.volume_off(dev) and self.connected and not self.standby,
                "max_volume": _max_volume(dev) if dev else 100,
                "volume_db": self.volume_db,  # the device's own volume in dB, when it says (shown; the meters ignore it)
                "meters": renderers.meter_settings(dev.udn) if dev else dict(renderers.METER_DEFAULTS),
                "clock": self._clock_json(playing),  # the precise position at server time `at` (VU meters)
                "server_time": time.time(),
                "calibrating": self.calibrating,
                "levelling": self.lev.json(),
                "connected": bool(dev) and self.connected and not self.standby,
                "standby": bool(dev) and self.connected and self.standby,
                "can_sleep": streammagic.known(dev),  # it has a standby wax-player can send it to, and wake it from
                "sleep": self.sleep.json(),  # the sleep timer: {"left": seconds} or {"after": "track" | "album"}
                "error": self.error or (self._notice[0] if time.time() < self._notice[1] else ""),
            }
            # the queue is the other server's, and what is done with it
            return {**state, **elsewhere.queue} if elsewhere and track else state


def _incognito(profile: str) -> bool:
    return bool(profiles.setting("incognito", profile))


def _history_exists() -> bool:
    return bool(database.query("SELECT 1 FROM u.listens WHERE profile = wax_profile() LIMIT 1"))


def now_art_url(pl: Player) -> str:
    with pl.lock:
        return (pl.now or {}).get("art_url", "") if pl.external else ""


def _max_volume(dev: Device) -> int:
    """The device's limit; for a group of rooms, the lowest of theirs."""
    return min(renderers.max_volume(udn) for udn in sonos.room_udns(dev.udn))


_action_cache: dict[str, set[str]] = {}


def _actions(dev: Device) -> set[str]:
    """AVTransport actions (cached per device). Unknown: assume SetNext, the STOPPED fallback covers a refusal."""
    if dev.udn not in _action_cache:
        _action_cache[dev.udn] = action_names(dev, AVT) or {"SetNextAVTransportURI"}
    return _action_cache[dev.udn]


# ── zones: one player per device ──────────────────────────
# Each device has its own player (queue, what plays, the listen being recorded). How pages use them is a setting:
# A browser, a phone or a tablet is a device for itself only, in every one of them: nobody else sees it, chooses it or plays on it
# (shared/cases/own-device.json).
#   "device": each browser chooses its device and sees that device's queue. Choosing another device while music plays takes the
#            music along, unless that device is already playing.
#   "shared" (like Spotify): one current device of the house for every browser; choosing another one moves the queue there. Who plays on
#           the very phone or browser they hold has a queue of their own there, and the one for all stays as it is.
#           So does pressing Play on another device that still has a track of that queue (`_played_by_hand`), when the current one is quiet.
#   "auto": the same as "device" for the server. A page or another client that is opened then shows what plays at home, unless it plays
#           itself (static/js/rooms.js): `now_playing` is what it asks. `queue_mode` never says "auto", for the clients that do not know it.

QUEUE_MODES = ("auto", "device", "shared")
START_TAKES = 15.0  # seconds after a start in which a device that has a queue may not have been found yet
POLL_ZONES = True  # tests drive the polls themselves
_zones: dict[str, Player] = {}
_zones_lock = threading.RLock()
EACH_BROWSERS = 4  # of them, for one person who signed in from outside
QUEUES_KEPT = 10  # of each person outside, one for each browser
MOST_OUTSIDE = 20_000  # tracks in the queue of somebody who signed in there
MAX_BROWSERS = 24  # players of browsers at once: each has a thread. The longest silent one makes room for a new one
_moved_to: dict[str, str] = {}  # a Sonos speaker that left its group -> the one the music went on with, for the pages that were on it
player: Player | None = None  # tests: the player of requests that name no device (else the saved device's zone)


def queue_mode() -> str:
    """How the queues are kept: "device" or "shared"."""
    return "shared" if renderers.load_settings().get("queue_mode") == "shared" else "device"


def queue_auto() -> bool:
    """The setting is "auto"."""
    return renderers.load_settings().get("queue_mode") == "auto"


_began = time.monotonic()


def now_playing() -> dict:
    """What a client asks as it opens, answered from what the players last saw: no device is asked, so none makes it wait. A browser's
    own music is not in it: only that browser may know. "known" is false for a moment after a start, while devices are still looked for."""
    first = _plays_for(str(renderers.load_settings().get("renderer_udn") or ""))
    with _zones_lock:
        players = [pl for udn, pl in _zones.items() if udn and not udn.startswith("browser:") and renderers.plays_for(udn) == udn]
    known = time.monotonic() - _began > START_TAKES or all(pl.looked for pl in players)
    seen = [(pl, pl.device) for pl in players]
    devices = [{"udn": pl.udn, "name": dev.name, "playing": pl.sounds(), "ours": pl._playing_ours()} for pl, dev in seen if dev]
    devices.sort(key=lambda d: (d["udn"] != first, d["name"].casefold(), d["udn"]))  # the one chosen last, then by name
    return {"queue_auto": queue_auto(), "known": known, "devices": devices}


def set_queue_mode(mode: str, current: str = "") -> str:
    """`current`: the device of the page that changes it; going to "shared", it becomes the device of every page, unless it is that page itself."""
    if mode not in QUEUE_MODES:
        raise ValueError(f"queue mode must be one of {', '.join(QUEUE_MODES)}")
    dev = renderers.get(current) if current else None
    if mode == "shared" and dev and not browser.is_browser(dev):
        renderers.save_settings(queue_mode=mode, renderer_udn=dev.udn, renderer_location=dev.location)
    else:
        renderers.save_settings(queue_mode=mode)
    return mode


def _short(text: str) -> str:
    return hashlib.sha1(text.encode(), usedforsecurity=False).hexdigest()[:16]


def _queue_file(udn: str, whose: str = "") -> Path:
    """`whose`: somebody who signed in from outside. Theirs has another name, so nobody else is given it, also after a restart."""
    udn = browser.said(udn)
    return config.DATA_DIR / "queues" / (f"{_short(whose)}-{_short(udn)}.json" if whose else f"{_short(udn)}.json")


def _forget_old_queues(whose: str, but: str) -> None:
    """Each browser that person ever used leaves a queue: the last ones stay."""
    in_use = {_queue_file(but, whose), *(pl.queue_file for pl in _zones.values())}
    with contextlib.suppress(OSError):  # a disk that is away: another time
        files = sorted((config.DATA_DIR / "queues").glob(f"{_short(whose)}-*.json"), key=lambda f: f.stat().st_mtime, reverse=True)
        for f in files[QUEUES_KEPT:]:
            if f not in in_use:
                f.unlink(missing_ok=True)


def zone(udn: str, whose: str = "") -> Player:
    """The player of a device (created on first use, with the queue it had before a restart). "": no device chosen."""
    with _zones_lock:
        pl = _zones.get(udn)
        if pl is None:
            qfile = _queue_file(udn, whose) if udn else None
            pl = Player(queue_file=qfile, poll=bool(udn) and POLL_ZONES, udn=udn)
            _zones[udn] = pl
        return pl


def _syncs(udn: str) -> bool:
    dev = renderers.get(udn)
    return browser.is_browser(dev) and dev.alive


def browser_zone(udn: str, outside: bool = False, whose: str = "") -> Player | None:
    """The player of a browser, made when there is room. None: MAX_BROWSERS of them have their page open, or half of that from outside
    (server/access.py). `whose`: who signed in there; the udn is theirs alone (browser.udn_of), and they do not get all of the places."""
    gone = None
    with _zones_lock:
        if udn not in _zones:
            others = [pl for u, pl in _zones.items() if u.startswith("browser:")]
            theirs = [pl for pl in others if pl.outside]
            their_own = [pl for pl in others if pl.whose == whose]
            if full := bool(whose) and len(their_own) >= EACH_BROWSERS:
                others = their_own
            elif full := outside and len(theirs) >= MAX_BROWSERS // 2:
                others = theirs
            if full or len(others) >= MAX_BROWSERS:
                silent = [pl for pl in others if not _syncs(pl.udn)]
                if not silent:
                    return None
                gone = _zones.pop(min(silent, key=lambda pl: pl.silent_from()).udn)
        if whose and udn not in _zones:
            _forget_old_queues(whose, but=udn)
        pl = zone(udn, whose)
        pl.outside, pl.whose = outside, whose
    if gone:
        end_browser(gone)
    return pl


def end_browser(pl: Player) -> None:
    """The page of this browser has gone: its player and its thread end. The queue stays on disk, for when the page comes back."""
    with _zones_lock:
        if _zones.get(pl.udn) is pl:
            _zones.pop(pl.udn)
            browser.forget(pl.udn)
    pl.end()


def _known(udn: str) -> bool:
    return udn in _zones or renderers.get(udn) is not None or _queue_file(udn).exists()


def keep_places() -> None:
    """The server stops: how far the episodes got. A player that is busy with its device is not waited for."""
    for pl in list(_zones.values()):
        if pl.lock.acquire(timeout=GLANCE_SECONDS):
            try:
                pl._keep_spot()
                pl._save_queue()  # changed just now
            except Exception as e:  # noqa: BLE001 - the other players' places are kept all the same, and the server goes on stopping
                print(f"  the queue of a player was not saved: {type(e).__name__}")
            finally:
                pl.lock.release()


def names_changed() -> None:
    """The owner corrected an album: the pages read their queue again. Nothing is sent to a device: a renderer may add a
    next track sent twice to the one it has (_queue_next), so it shows the new names from the next track it is given."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    for pl in players:
        with pl.lock:
            pl.version += 1


def in_turns() -> list[Player]:
    """Where several people's songs take turns (server/jam.py): one player. None while its queue goes to another device, which takes as
    long as the old one needs to stop: whoever changes something then looks again later (`jam.look`)."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    return [pl for pl in players if pl.turns is not None]


def switch_podcasts(on: bool) -> dict:
    """Settings > Experimental. Off: at once, for everybody."""
    podcasts.turn_on(on)
    if not on:
        with _zones_lock:
            players = {*_zones.values(), *([player] if player else [])}
        for pl in players:
            pl.no_episodes()
        podcastrelay.end_all()
        episodewave.stop()
    return podcasts.public()


def anything_plays() -> bool:
    """A device or a browser plays our music (another source goes on without us), or the meters are being calibrated."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    return any(pl.calibrating or pl._playing_ours() for pl in players)


def queued_ids() -> set[int]:
    """The tracks in every queue. No player's lock is taken: a scan asks."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    return {e.track for pl in players for e in list(pl.queue)}


def in_use() -> bool:
    """Something plays through this server, or a device is being tested."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    return any(pl.testing or pl.calibrating or pl._playing_ours() for pl in players)


def heard_openly(number: int) -> bool:
    """This episode plays at home, and not in private."""
    with _zones_lock:
        players = {*_zones.values(), *([player] if player else [])}
    for pl in players:
        with pl.lock:
            entry = pl.queue[pl.index] if pl._playing_ours() and not pl.outside else None
        if entry and entry.track == number and not entry.ear and not _incognito(profiles.chosen(entry.by)) and pl._quiet_entry != entry.entry:
            return True
    return False


def existing_zone(udn: str) -> Player | None:
    """The player of a device, if it has one (none is made)."""
    with _zones_lock:
        return _zones.get(udn)


def set_power(udn: str, on: bool) -> None:
    """Wake a device, or put it to sleep (the music playing there pauses)."""
    dev = renderers.get(udn)
    if not dev:
        raise UpnpError("renderer not found, search again")
    if not streammagic.supported(dev):
        raise UpnpError(f"{dev.name} cannot be put to sleep from here")
    pl = existing_zone(udn)
    if pl and pl.testing:
        raise UpnpError("a device test is running: finish or stop it first")
    if not pl or not pl.device:
        streammagic.set_power(dev, on)
    elif on:
        with pl._powering:
            streammagic.set_power(dev, True)
        pl._refresh()
    else:
        pl.go_to_sleep()


def powers(devices: list[Device]) -> dict[str, str]:
    """ "on", "standby", or "" for a device that has no standby of this kind or does not say. Those no player follows are asked."""
    out, ask = {}, []
    for dev in devices:
        pl = existing_zone(dev.udn)
        if browser.is_browser(dev):
            out[dev.udn] = ""
        elif pl and pl.device and pl.connected:
            out[dev.udn] = ("standby" if pl.standby else "on") if streammagic.known(dev) else ""
        else:
            ask.append(dev)
    if ask:
        with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
            for dev, on in zip(ask, pool.map(streammagic.is_on, ask), strict=True):
                out[dev.udn] = "" if on is None else "on" if on else "standby"
    return out


def default_udn(client: str = "") -> str:
    """The device of a page that has not chosen one: the last network device chosen (in "shared" mode, the current one)."""
    udn = str(renderers.load_settings().get("renderer_udn") or "")
    if udn.startswith("browser:") and udn != browser.udn_of(client):
        return ""  # another browser: it plays for itself only. Saved by an older version, which let one be the device of all
    return _plays_for(udn)


def _plays_for(udn: str) -> str:
    """The device a page is on, when Sonos rooms were grouped or parted since it chose."""
    return renderers.plays_for(_moved_to.get(udn, udn))


class NoPlace(Exception):
    """Too many browsers from outside play already."""


def zone_for(client: str, wanted: str, outside: bool = False) -> Player:
    """The player a request is about: the device its page chose (X-Wax-Zone), if it may use it."""
    if player is not None and not wanted:
        return player
    if not wanted or (queue_mode() == "shared" and not wanted.startswith("browser:")):
        return zone(default_udn(client))
    if wanted.startswith("browser:"):
        mine = bool(client) and wanted == browser.udn_of(client)  # a browser plays only for itself
        own = browser_zone(wanted, outside) if mine else None
        if mine and outside and not own:  # said, not answered with another player: the page would stay with that one, in the living room
            raise NoPlace("too many browsers are playing: close Wax Player in one of them, or choose another device")
        return own or zone(default_udn(client))
    ok = _known(wanted)
    wanted = _plays_for(wanted)
    return zone(wanted if ok else default_udn(client))


_chosen: collections.OrderedDict[str, tuple[str, str, float]] = collections.OrderedDict()  # page -> what it chose last: from which device, to which, when
_chosen_lock = threading.Lock()  # for the lines above alone: nothing else is taken inside
CHOSEN_LATELY = 15.0  # seconds: a tap put right at once still names the device the page was on


def choose(client: str, current: Player, udn: str) -> dict:
    """A page chooses the device to play on (see the modes above); returns that device's state. Of two choices that leave the same device one comes
    after the other: two taps in a row would each move the queue from there, and the second would find none. Another room does not wait."""
    left = zone(default_udn()) if queue_mode() == "shared" else current
    got = left.leaving.acquire(timeout=20)  # a silent device does not hold the others for longer
    try:
        with _chosen_lock:
            was, to, at = _chosen.get(client, ("", "", 0.0))
        if client and was == current.zone_udn() and time.monotonic() - at < CHOSEN_LATELY and to in _zones and not current.queue:
            current = zone(to)  # the music went there a moment ago
        here, had = current.zone_udn(), bool(current.queue)
        state = _choose(client, current, udn)
        if client and had and not current.queue and (target := renderers.plays_for(udn)) != here:  # its music went along
            with _chosen_lock:
                _chosen[client] = here, target, time.monotonic()
                _chosen.move_to_end(client)
                while len(_chosen) > 50:
                    _chosen.popitem(last=False)
        return state
    finally:
        if got:
            left.leaving.release()


def _choose(client: str, current: Player, udn: str) -> dict:
    udn = renderers.plays_for(udn)
    dev = renderers.get(udn)
    if not dev or browser.is_outside(udn):
        raise UpnpError("renderer not found, search again")
    _moved_to.pop(udn, None)
    own, shared = browser.is_browser(dev), queue_mode() == "shared"
    if own and udn != browser.udn_of(client):
        raise UpnpError("a browser plays only for itself")
    target = zone(udn)
    everybodys = zone(default_udn()) if shared and not own else current
    alone = current.zone_udn().startswith("browser:")  # it plays on its own
    if target.testing or (not (shared and own) and (current.testing or everybodys.testing)):
        raise UpnpError("a device test is running: finish or stop it first")
    with target.lock:
        if target.device is not dev:
            target.device, target.connected = dev, False  # until the first poll of the device answers
    if not shared:
        transfer(current, target, everything=False)
    elif own:
        transfer(target, target, everything=False)  # only a look at it: the queue of all stays where it is
    else:  # one queue moves, never two after each other: a device that has just been told to play may not say so yet, and would lose its music
        if everybodys.device and not everybodys.looked:
            everybodys.poll_once()  # just after a start: does it play?
        with everybodys.lock:
            sounds = everybodys._playing_ours()
        if sounds or not alone or not transfer(current, target, everything=False):  # its music goes along, as in the other modes, but over none that plays
            transfer(everybodys, target, everything=True)
    if not own:
        renderers.save_settings(renderer_udn=dev.udn, renderer_location=dev.location)
    if shared and not own and alone and current._playing_ours():
        # its music stayed behind: who went back to the queue of all does not hear both, and finds it at its place
        try:
            current.pause()
        except UpnpError:  # its page is silent just now: told when it is back
            if isinstance(current.device, browser.BrowserDevice):
                current.device.be_quiet()
    target._wake.set()
    return target.state()


def play_in(pl: Player, dev: Device) -> dict:
    """This browser is the device of its own player, and nothing else changes: no queue moves, and home's choice of a device stays."""
    with pl.lock:
        if pl.device is not dev:
            pl.device, pl.connected = dev, False  # until its first poll
    pl._wake.set()
    return pl.state()


def transfer(src: Player, dst: Player, everything: bool) -> bool:
    """Move the queue from one device to another. `everything` ("shared" mode): the queue always goes, playing,
    paused or not. Otherwise only music that plays goes along, and only to a device that is not playing already."""
    if dst.device and (not dst.looked or (src is not dst and (not everything or src._playing_ours()))):
        dst.poll_once()  # is it playing, or asleep? (its player may not have polled it yet)
    if src is dst:
        return False
    with dst.lock:
        commands = dst._commands
        if not everything and dst._busy():
            return False
    if src._playing_ours():
        if dst.wake() and not dst.connected:  # the music goes there: awake first, and if it does not wake the music stays where it is
            dst.poll_once()  # asleep it did not answer
        if not dst.connected and not browser.is_browser(dst.device):
            raise UpnpError(f"{dst.device.name} does not answer: the music stays where it is")
    with src.lock:
        if not (src._playing_ours() if not everything else src.queue or (src.turns is not None and not dst.queue)):
            return False
        moved = src._hand_over()
    with dst.lock:
        newer = not everything and dst._commands != commands and dst._busy()  # somebody began something there while the music was on its way
        if not newer:
            if not moved["mode"] and moved["index"] >= 0 and dst.transport == "PAUSED_PLAYBACK" and not dst.external:
                moved["mode"] = "pause"  # it holds a track of the queue it had: Play is for this one
            dst._take_over(moved)
    if newer:
        with src.lock:
            if not src.queue:  # back to where it came from: nobody else has it
                src._take_over(moved)
        src._wake.set()
        return False
    src._wake.set()
    dst._wake.set()
    return True


def _music_moved(src: Player, heir: Device, uri: str) -> bool:
    """The music of a Sonos group goes on with another of its speakers, by itself: the queue follows, nothing is played again. False: what plays
    there is not in this queue, or not any more: another look at the same moment has moved it."""
    dst = zone(heir.udn)
    with src.lock:
        if (pos := src._queue_pos(uri)) is None:
            return False
        duration, position = src.duration, src.last_playing_position
        moved = src._hand_over(stop=False)
    with dst.lock:
        dst.device = heir
        dst._plays_already({**moved, "index": pos}, duration, position)
    _moved_to.pop(heir.udn, None)
    _moved_to[src.zone_udn()] = heir.udn
    if renderers.load_settings().get("renderer_udn") == src.zone_udn():
        renderers.save_settings(renderer_udn=heir.udn, renderer_location=heir.location)
    dst._wake.set()
    return True


def _played_by_hand(pl: Player, uri: str, position: float) -> bool:
    """One queue for all, and `pl` is not the device chosen, but plays a track of that queue: it had it from before, and somebody pressed
    Play on the device. When the chosen one does not play, the queue goes where the music is. False: nothing of the kind, or no longer."""
    if queue_mode() != "shared" or browser.is_browser(pl.device) or pl.testing or pl.calibrating:
        return False
    chosen = existing_zone(default_udn())
    if chosen is None or chosen is pl or chosen.whose or chosen.testing or chosen.calibrating:
        return False
    if not chosen.zone_udn().startswith("browser:") and not chosen.looked and time.monotonic() - _began < START_TAKES:
        return False  # just started: it may play, and has not been asked yet
    if not chosen.lock.acquire(timeout=GLANCE_SECONDS):
        return False  # it is being told something: perhaps to play
    try:
        if chosen._busy():
            if chosen.connected:
                pl._went_quiet = False  # both play: a pause of the chosen one is no wish to hear the other
            return False
        pos = chosen._entry_pos(uri)
        if pos is None or not (pl._went_quiet or chosen._vanished):
            return False
        since, commands = pl._by_hand or (0.0, -1)
        if commands != chosen._commands:  # counted from the last button for the chosen one
            pl._by_hand = since, commands = time.monotonic(), chosen._commands
        if time.monotonic() - since < BY_HAND:
            return True
        track = _track(chosen.queue[pos].track)
        moved = chosen._hand_over(stop=False)
        commands, quiet = chosen._commands, chosen.device if moved["mode"] and chosen.connected and not chosen.standby else None
        _moved_to.pop(pl.zone_udn(), None)
        try:
            renderers.save_settings(renderer_udn=pl.device.udn, renderer_location=pl.device.location)
        except OSError as e:  # a full disk: the queue is on its way all the same
            print(f"  the device chosen could not be saved: {e.strerror or e}")
    finally:
        chosen.lock.release()
    with pl.lock:
        pl._plays_already({**moved, "index": pos}, track["duration"] if track else 0, position)
    if quiet and chosen._commands == commands:
        with contextlib.suppress(UpnpError):
            quiet.call(AVT, "Stop", InstanceID=0)  # paused there: what it had is played elsewhere
    chosen._wake.set()
    pl._wake.set()
    return False


def _migrate_queue_file():
    """Before zones, one queue for the server (data/queue.json): it becomes the queue of the saved device."""
    old = config.DATA_DIR / "queue.json"
    udn = str(renderers.load_settings().get("renderer_udn") or "")
    if old.exists() and udn and not _queue_file(udn).exists():
        _queue_file(udn).parent.mkdir(parents=True, exist_ok=True)
        old.replace(_queue_file(udn))


def start() -> Player:
    """At startup: the players of devices that had a queue (browsers come back when their page syncs)."""
    global _began
    _began = time.monotonic()
    _migrate_queue_file()
    last, last_at = "", -1.0  # the device of the house whose queue changed last
    for f in sorted((config.DATA_DIR / "queues").glob("*.json")):
        try:
            udn, at = str(json.loads(f.read_text()).get("udn") or ""), f.stat().st_mtime
        except (OSError, ValueError, AttributeError):
            continue
        if udn and not udn.startswith("browser:"):
            zone(udn)
            if at > last_at:
                last, last_at = udn, at
    if str(renderers.load_settings().get("renderer_udn") or "").startswith("browser:"):
        # up to 26.39 a browser could be the device of everybody: it keeps its queue, and they are on a device of the house again. Nothing is played there
        try:
            renderers.save_settings(renderer_udn=last, renderer_location="")
        except OSError as e:  # a full disk stops no server
            print(f"  the device of everybody is not saved: {e}", flush=True)
    return get()


def get(client: str = "") -> Player:
    """The player of requests that name no device."""
    return player if player is not None else zone(default_udn(client))
