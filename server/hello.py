"""What a client asks first (GET /api/hello): whether this is wax-player, its version, and what it can do.

A client can be older or newer than the server. So the API only gets additions, and API stays 1 for as long as an old client still works.
CAN names what came later and matters to a client: one that does not find a name there hides what needs it. The answers' shapes are in
shared/api.json. "library" names library.db: under another name the numbers of albums and tracks that a client keeps are worth nothing.
"server" names this server, for what a client keeps by path or album key: it lasts longer (server/database.py)."""

import re

from server import access, config, database, jam, otherserver, podcasts, renderers, streamed

API = 1
CAN: tuple[str, ...] = (
    "events",
    "settings",
    "play_here",
    "profiles",
    "catalog",
    "files",
    "admins",
    "outbox",
    "queue_auto",
    "invitations",
    "proves",
    "signs_in",
    "playlists",
    "queue_entries",
    "typed_code",
    "one_disc",
    "jump",
    "labels",
    "library_news",
)  # events: /api/events, what plays is sent when it changes; settings: /api/settings, a list of them
# play_here: a client may be the device that plays (/api/browser/*, server/browser.py); catalog: /api/catalog, every track at once, for a client to keep
# files: /api/files/<id>, a music file with its version (server/files.py). /api/catalog says "small" for a track that has a smaller copy
# admins: a PIN keeps the settings to the admins, X-Wax-Admin (server/admins.py)
# outbox: /api/outbox, likes, tags, listens and (episode_lines) places in episodes that a client tells later, each once (server/outbox.py)
# queue_auto: the setting Queue may be "auto", and /api/playing says which devices play (server/player.py now_playing)
# invitations: a device comes in at the port for outside with an invitation and a key of its own, X-Wax-Key (server/invitation.py)
# proves: at home, such a device can tell that this is its server, /api/outside/prove (server/invitation.py)
# signs_in: a person of the list can let a device in from outside, /auth/device at that port (server/letin.py)
# playlists: /api/playlists, each profile's own, at home and outside (server/playlists.py)
# queue_entries: queue/remove, move and jump take "entry", the number of the line in /api/player/queue, and act on that one wherever it is now
# typed_code: a device without a camera takes an invitation at home by 8 digits, "code" in /api/outside/reserve (server/invitation.py)
# one_disc: a set of albums, or one album of several discs, can be one disc: "merged" and "tracks" in /api/sets/draft and /api/sets (server/albumsets.py)
# jump: /api/player/jump, so many seconds from where the device is now (server/player.py)
# labels: /api/labels, the record labels with their albums, and "labels" of an album (server/labels.py)
# library_news: "library_turn", "choices_turn", "scan" (and "labels_turn", newer than this word) in /api/player and /api/events,
#   so that nobody asks /api/status for these on a timer (server/news.py)
# podcasts: only while turned on (Settings > Experimental): /api/podcasts, and {"episode"} in /api/player/play (server/podcasts.py). Added at home only
# episode_lines: with podcasts, /api/outbox takes how far one got in an episode without the server (server/outbox.py)
# episode_likes: with podcasts, an episode can be liked: "kind": "episode" in /api/like and in a line of /api/outbox, /api/podcasts/liked (server/podcasts.py)
# jam: only while turned on (Settings > Experimental): /api/jam, at home, and "guest" in the lines of a queue (server/jam.py)
# bookmarks: with podcasts, marks in an episode: /api/podcasts/bookmark, the line "bookmark" of /api/outbox, "at" in /api/player/play (server/podcastmarks.py)
# small_stream: only while it is turned on (Settings > Wax Everywhere): /api/files/<id>.mp3?stream=1, music made smaller while it plays (server/streamed.py)
# profiles: who listens, chosen with the header X-Wax-Profile (/api/profiles, server/profiles.py)


def answer(home: bool = True) -> dict:
    """`home`: False through the port for outside, where whoever is signed in has nothing of a jam."""
    return {
        "app": "wax-player",
        "api": API,
        "version": config.VERSION,
        "can": [
            *CAN,
            *(["podcasts", "episode_lines", "episode_likes", "bookmarks", "episodes_in_lists"] if podcasts.ready() else []),
            *(["jam"] if home and jam.ready() else []),
            *(["small_stream"] if streamed.ready() else []),
        ],
        "library": database.library_id(),
        "server": database.server_id(),
    }


def met(headers, path: str = "") -> None:
    """Notes that a client other than the page was here, at home: the page then shows what only such a client can use. Not a browser that somebody
    typed the address into, not curl, and not another wax-player, whatever a client calls itself: a server says so in a header of its own
    (server/otherserver.py), and looks at itself with a "?" (server/outsidecheck.py). It opens nothing."""
    agent = headers.get("User-Agent") or ""
    if "?" in path or otherserver.FROM in headers or re.match(r"Mozilla/|curl/|Wget/|$", agent) or access.from_outside(headers) or has_met():
        return
    try:
        renderers.save_settings(client_met=True)
    except OSError as e:
        print(f"  settings: it could not be noted that a client was here ({e})")


def has_met() -> bool:
    return renderers.load_settings().get("client_met") is True
