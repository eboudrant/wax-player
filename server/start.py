"""The server's start, in parts: its data, what runs by itself, and who listens.

server.py does all of it: it is a program of its own, with a port, signals and ffmpeg. Another Python program can run the server inside itself:
    start.data(own=False)          the databases, ready
    start.begin(["podcasts"])      what is to run by itself, of PARTS; all of it when nothing is named
    start.answer(line)             one request, on one end of socket.socketpair() for example: no port is opened
    start.end()                    at the end: places are kept
It sets DATA_DIR and the other settings in os.environ before it imports anything of the server. What this Python does not have (ssl, resource)
or may not do (start ffmpeg) is missing then, and the rest goes on. For https by other means see outward.lines_by, for sound and pictures media.by:
both are said before start.data. Of the page's files only static/wax-design/themes is needed."""

from __future__ import annotations

import shutil
import socket
import sqlite3
from collections.abc import Callable, Iterable

from server import (
    appearance,
    autoupdate,
    backup,
    config,
    database,
    datafolder,
    debugmcp,
    discogs,
    episodeahead,
    episodewave,
    labels,
    levelling,
    loudness,
    media,
    metadata,
    pagefiles,
    player,
    podcasts,
    renderers,
    scanner,
    setup,
    smaller,
    streamed,
    updates,
)
from server.handler import Handler, Server, last_answers


def _open(own: bool) -> None:
    try:
        database.connect()
    except sqlite3.OperationalError:
        if not own or not datafolder.refused(config.DATA_DIR, datafolder.ROOM_ANEW):
            raise
        datafolder.wait(config.DATA_DIR, opened=False)  # the disk is so full that not even what is there opens
        database.connect()


def data(own: bool = True) -> None:
    """`own`: this process is the server's, so it may wait for its folder, and start again after a restore."""
    backup.may_restart = own
    if not own and not shutil.which(config.FFMPEG):
        episodewave.can = False  # an episode would be fetched whole for its outline, and then nothing could read it
        config.WAVEFORM = config.WAVEFORM and media.given()
    if not media.kinds():  # a decoder that plays neither sound that an M4A holds
        config.AUDIO_EXTENSIONS = config.AUDIO_EXTENSIONS - {".m4a"}
        config.OTHER_AUDIO = config.OTHER_AUDIO | {".m4a"}
    config.OUTSIDE_NEVER = config.OUTSIDE_NEVER or not own  # the port for outside is a server's: never inside another program
    backup.at_start()  # a restore asked for before the restart: its files in place before anything opens them
    backup.before_new_version()  # the data as the last version left it, before this one opens it
    appearance.at_start()  # before the databases are made: is there data already?
    _open(own)
    setup.apply_saved()


def _podcasts() -> None:
    episodewave.clean()
    podcasts.start_background()


def _devices() -> None:
    renderers.keep_settings_copy()
    renderers.start()


# in this order
PARTS: dict[str, Callable[[], object]] = {
    "debug": debugmcp.start,  # only with DEBUG_MCP in the container's settings
    "backup": backup.start_background,
    "copies": streamed.tidy_up,  # what the last run left
    "page": pagefiles.start,
    "smaller": smaller.start,
    "metadata": metadata.start_background,
    "labels": labels.start_background,  # the label each album came out on first
    "discogs": discogs.start_background,  # links MusicBrainz does not have, once there is a token
    "loudness": lambda: loudness.start_background(levelling.any_enabled),  # while volume levelling is on for a device
    "scanner": scanner.start_background,
    "updates": updates.start_background,  # GitHub's latest release, once a day (never offline, or with the switch off)
    "autoupdate": autoupdate.start_background,  # and installed at night, when the owner turned that on
    "podcasts": _podcasts,  # new episodes, once an hour or so (never offline), and what somebody left is tidied up
    "devices": _devices,
    "player": player.start,
    "episodeahead": episodeahead.start_background,  # the waveform of new ones, before they are played
}


def begin(only: Iterable[str] | None = None) -> None:
    wanted = set(PARTS if only is None else only)
    if unknown := wanted - set(PARTS):
        raise ValueError(f"no part of the server: {', '.join(sorted(unknown))}")
    for name, run in PARTS.items():
        if name in wanted:
            run()


class _NoPort(Server):
    """What a connection asks of its server, for one that came by no port."""

    def __init__(self):
        super().__init__(("127.0.0.1", 0), Handler, bind_and_activate=False)
        self.socket.close()


def answer(line: socket.socket) -> None:
    """Answers what is asked on `line` and closes it, in the caller's thread: a line and a thread for each request. Who holds the other end is at home."""
    _NoPort().process_request_thread(line, ("127.0.0.1", 0))


def end() -> None:
    last_answers(1.0)
    player.keep_places()
    episodeahead.stop()
