"""The queue's rules as every client follows them (shared/cases/queue.json), on the server's own player with a pretend renderer: one that is told the
next track beforehand, and one that cannot be, where the server starts each track itself. The rules are the same."""

import json
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

import test_player_logic as logic

from server import config, database, player, renderers, streammagic
from server.upnp.device import UpnpError

CASES = json.loads((Path(__file__).parent.parent / "shared/cases/queue.json").read_text(encoding="utf-8"))["cases"]
LENGTH = 200  # seconds of each track
EDITS = {"add", "remove", "move", "clear", "repeat", "shuffle", "sleep"}  # right at once, not only when the player has looked at the device
STEPS = {"play", "resume", "next", "previous", "jump", "pause", "ends", "goes", "waits"}
SEEN = {"queue", "at", "playing", "position", "next", "refused"}


class Renderer(logic.ScriptedRenderer):
    """Plays what it is told, and by itself the one track it was given next."""

    next_uri = ""

    def call(self, service_type, action, **args):
        if action == "SetAVTransportURI":
            self.next_uri = ""
        elif action == "SetNextAVTransportURI":
            self.next_uri = args["NextURI"]
        elif action == "GetMediaInfo":
            return {"NextURI": self.next_uri}
        elif action == "Pause":
            self.transport = "PAUSED_PLAYBACK"
        elif action == "Seek":
            h, m, s = args["Target"].split(":")
            self.rel = int(h) * 3600 + int(m) * 60 + int(float(s))
        return super().call(service_type, action, **args)

    def track_ends(self):
        self.rel = 0
        if self.next_uri:
            self.uri, self.next_uri = self.next_uri, ""
        else:
            self.transport = "STOPPED"


class QueueCasesTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        root = Path(tmp.name)
        for where, name, value in ((config, "PUBLIC_HOST", "127.0.0.1"), (renderers, "SETTINGS_FILE", root / "settings.json"), (player, "POLL_SECONDS", 3600)):
            p = mock.patch.object(where, name, value)
            p.start()
            cls.addClassCleanup(p.stop)
        database.connect(root / "library.db", root / "user.db")
        names = sorted({t for c in CASES for s in c["steps"] for t in s.get("tracks", [])})
        cls.ids = {name: n for n, name in enumerate(names, 1)}
        cls.names = {n: name for name, n in cls.ids.items()}
        albums = {a: n for n, a in enumerate(sorted({t.rstrip("0123456789") for t in names}), 1)}
        c = database.conn()
        for a, n in albums.items():
            c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (?, ?, ?, 'Artist', ?)", (n, f"{a}\x1f{a}", a, a))
        for t, n in cls.ids.items():
            a = t.rstrip("0123456789")
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                " VALUES (?, ?, ?, 0, 0, ?, 'Artist', ?, 1, ?, ?)",
                (n, f"{a}/{t}.flac", a, t, a, LENGTH, albums[a]),
            )
        c.commit()

    def begin(self, chains: bool):
        self.dev = Renderer()
        streammagic._known[self.dev.udn] = False
        with renderers._lock:
            renderers._devices[self.dev.udn] = self.dev
        player._action_cache[self.dev.udn] = {"SetAVTransportURI", "Play"} | ({"SetNextAVTransportURI"} if chains else set())
        database.conn().execute("DELETE FROM u.listens /* every profile */")
        self.pl = player.Player(poll=False)
        self.pl.select(self.dev.udn)

    def look(self):
        """The player looks at the device, twice: what it starts at the first look, it sees play at the second."""
        for _ in (1, 2):
            self.dev.dur = LENGTH
            self.pl._poll()
            self.pl._sleep_if_due()

    def goes(self, to: float):
        self.assertEqual(self.dev.transport, "PLAYING", "nothing plays that could go on")
        self.past += to - self.dev.rel
        self.dev.rel = to
        self.look()

    def do(self, s: dict):
        pl, what = self.pl, s["do"]
        ids = [self.ids[t] for t in s.get("tracks", [])]
        if what == "play":
            pl.play_tracks(ids, s["start"])
        elif what == "add":
            pl.add(ids, s["where"])
        elif what == "remove":
            pl.remove(s["pos"])
        elif what == "move":
            pl.move(s["pos"], s["to"])
        elif what == "jump":
            pl.jump(s["pos"])
        elif what == "clear":
            pl.clear_upcoming()
        elif what == "repeat":
            pl.set_repeat(s["mode"])
        elif what == "shuffle":
            pl.set_shuffle(s["on"])
        elif what == "sleep":
            pl.set_sleep(s.get("minutes"), s.get("after", ""))
        elif what == "goes":
            self.goes(s["to"])
        elif what == "ends":
            self.goes(LENGTH - 1)
            self.dev.track_ends()
        elif what == "waits":
            self.past += s["minutes"] * 60
        else:
            {"next": pl.next, "previous": pl.previous, "pause": pl.pause, "resume": pl.resume}[what]()

    def seen(self) -> dict:
        s, nxt = self.pl.state(), self.pl._next_pos()
        queue = [self.names[e.track] for e in self.pl.queue]
        return {"queue": queue, "at": s["index"], "playing": s["playing"], "position": round(s["position"]), "next": queue[nxt] if nxt is not None else None}

    def deal(self, wanted: list | None):
        """Chance, as the case has it."""

        def shuffle(entries):
            self.dealt += 1
            self.assertIsNotNone(wanted, "something is dealt that the case does not say")
            self.assertEqual(sorted(self.names[e.track] for e in entries), sorted(wanted), "what is dealt")
            left = list(entries)
            entries[:] = [left.pop(next(i for i, e in enumerate(left) if self.names[e.track] == t)) for t in wanted]

        self.dealt = 0
        return mock.patch.object(player.random, "shuffle", shuffle)

    def follow(self, case: dict, chains: bool):
        self.begin(chains)
        for n, s in enumerate(case["steps"], 1):
            with self.subTest(case["name"], step=n, do=s["do"], chains=chains):
                wanted = dict(s.get("is", {}))
                refused, was, before = False, self.seen(), len(self.dev.calls)
                with self.deal(s.get("dealt")):
                    try:
                        self.do(s)
                    except UpnpError:
                        refused = True
                self.assertEqual(self.dealt, int("dealt" in s), "times that something was dealt")
                self.assertEqual(refused, wanted.pop("refused", False), "refused")
                if refused:
                    self.assertEqual(self.dev.calls[before:], [], "the device was told something")
                    self.assertEqual(self.seen(), was, "a refused step changed something")
                if s["do"] in EDITS:
                    now = self.seen()
                    self.assertEqual({k: now[k] for k in wanted}, wanted, "before the player looks at the device")
                    self.told_next(chains and was["playing"])
                self.look()
                now = self.seen()
                self.assertEqual({k: now[k] for k in wanted}, wanted)
                self.told_next(chains and now["playing"])

    def told_next(self, chains: bool):
        """The device was told what follows, but for the same track again."""
        if chains:
            nxt = self.pl._next_pos()
            self.assertEqual(self.dev.next_uri, self.pl._item(nxt)[0] if nxt not in (None, self.pl.index) else "", "what the device was told")

    def test_the_cases_are_what_the_server_does(self):
        real = time.time
        self.past = 0.0
        with mock.patch.object(time, "time", lambda: real() + self.past):
            for chains in (True, False):
                for case in CASES:
                    self.follow(case, chains)

    def test_the_cases_say_only_what_is_compared(self):
        for case in CASES:
            for s in case["steps"]:
                self.assertIn(s["do"], EDITS | STEPS, case["name"])
                self.assertEqual(set(s.get("is", {})) - SEEN, set(), case["name"])
        self.assertEqual(len({c["name"] for c in CASES}), len(CASES), "a name twice")

    def tearDown(self):
        with renderers._lock:
            renderers._devices.pop("uuid:scripted", None)

    def test_a_line_by_its_number_wherever_it_is_by_now(self):
        """A tap from a list that is a moment old: the queue was changed on another device meanwhile."""
        with mock.patch.object(player.random, "shuffle"):
            self.begin(chains=True)
            pl = self.pl
            pl.play_tracks([1, 2, 3, 4, 5], 0)
            shown = [e.entry for e in pl.queue]
            tracks = lambda: [e.track for e in pl.queue]  # noqa: E731
            pl.remove(1)  # elsewhere
            pl.remove(2, shown[2])
            self.assertEqual(tracks(), [1, 4, 5], "the one that was tapped, not the one in its old place")
            with self.assertRaisesRegex(UpnpError, "no longer in the queue"):
                pl.remove(2, shown[2])
            pl.move(4, 3, shown[4])
            self.assertEqual(tracks(), [1, 5, 4], "one place up")
            pl.move(3, 9, shown[3])
            self.assertEqual(tracks(), [1, 5, 4], "not past the end")
            with self.assertRaisesRegex(UpnpError, "is playing"):
                pl.remove(3, shown[0])
            with mock.patch.object(pl, "wake") as wake, self.assertRaisesRegex(UpnpError, "no longer in the queue"):
                pl.jump(1, shown[2])
            wake.assert_not_called()
            pl.jump(1, shown[3])
            self.assertEqual(pl.queue[pl.index].track, 4)
            pl.remove(1)
            self.assertEqual(tracks(), [1, 4], "without a number the place counts, as for older clients")

    def test_a_line_moved_by_its_number_never_passes_the_track_that_plays(self):
        self.begin(chains=True)
        pl = self.pl
        tracks = lambda: [e.track for e in pl.queue]  # noqa: E731
        for meanwhile, moved, by, after in (
            (lambda: pl.remove(1), 2, -1, [1, 3, 4]),  # the one above it was taken out: it is the first of what follows
            (lambda: pl.jump(1), 2, -1, [1, 2, 3, 4]),  # the one above it plays by now
            (lambda: pl.jump(2), 1, 1, [1, 2, 3, 4]),  # it has played: not again after the one that plays
        ):
            with self.subTest(moved=moved, by=by):
                pl.play_tracks([1, 2, 3, 4], 0)
                line = pl.queue[moved].entry
                meanwhile()
                plays = pl._current()
                pl.move(moved, moved + by, line)
                self.assertEqual(tracks(), after)
                self.assertIs(pl._current(), plays)
        pl.play_tracks([1, 2, 3, 4], 0)
        line = pl.queue[1].entry
        pl.jump(1)
        with self.assertRaisesRegex(UpnpError, "is playing"):
            pl.move(1, 2, line)
        self.assertEqual(tracks(), [1, 2, 3, 4], "it plays by now: nothing changes its place, and the next one stays next")
