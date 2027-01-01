"""An episode is passed on from its publisher (server/podcastrelay.py): a pretend internet, an invented podcast, a real server of ours."""

import re
import socket
import subprocess
import threading
import time
import unittest
from unittest import mock

import test_door
import test_outward
import test_signin
from test_podcastfeed import feed, item

from server import config, database, door, outward, podcastrelay, podcasts, profiles, renderers, signin

URL = "https://files.example/walk1.mp3"
SIZE = 3_000_000
SOUND = b"ID3\x04" + bytes(i * 7 % 251 for i in range(SIZE - 4))


class DecisionsTest(unittest.TestCase):
    """One rule at a time, without a publisher."""

    def setUp(self):
        for obj, name, value in ((podcastrelay, "_known", {}), (podcastrelay, "_missed", {}), (podcastrelay, "_readers", set()),
                                 (config, "METADATA_ONLINE", True)):  # fmt: skip
            p = mock.patch.object(obj, name, value)
            p.start()
            self.addCleanup(p.stop)

    def test_which_first_bytes_are_played(self):
        for head, what in (
            (b"FORM\0\0\0\0AIFF", "audio/aiff"), (b"FORM\0\0\0\0AIFC", "audio/aiff"), (b"FORM\0\0\0\x008SVX", ""), (b"RIFF\0\0\0\0AVI ", ""),
            (b"\xff\xf1\x50", "audio/aac"), (b"\xff\xfb\x90", "audio/mpeg"), (b"\xff\xfb", ""), (b"\xfe\xfb\x90", ""),
            (b"\xff\xfd\x90", ""), (b"\xff\xfb\xf0", ""), (b"\xff\xfb\x9c", ""), (b"\xff\xf1", ""),
        ):  # fmt: skip
            self.assertEqual(podcastrelay.kind(head), what, head)

    def answer(self, status=206, said="bytes 0-9/100", **headers):
        return mock.MagicMock(status=status, headers={"Content-Range": said, **headers})

    def part(self, answer, start=0, end=9, mark="", gently=False):
        with mock.patch.object(outward, "open", return_value=answer):
            return podcastrelay._part("u", start, end, mark, gently)

    def test_only_the_part_that_was_asked_for_is_taken(self):
        self.assertEqual(self.part(self.answer(ETag='"v"'))[1:], (9, 100, '"v"'))
        self.assertEqual(self.part(self.answer(ETag='W/"v"'), end=None, gently=True)[1:], (9, 100, ""))
        for answer, start, end in (
            (self.answer(200), 0, 9), (self.answer(said="bytes 1-9/100"), 0, 9), (self.answer(said="bytes 0-10/100"), 0, 9),
            (self.answer(said="bytes 5-4/100"), 5, 9), (self.answer(said="bytes 0-100/100"), 0, None), (self.answer(said="nonsense"), 0, 9),
        ):  # fmt: skip
            with self.assertRaises(outward.Refused, msg=(answer.headers, start, end)):
                self.part(answer, start, end)
            answer.close.assert_called_once_with()
        with self.assertRaises(podcastrelay.Changed):
            self.part(self.answer(200), mark='"v"')

    def test_what_is_taken_stops_at_the_end_or_at_enough(self):
        self.assertEqual(podcastrelay._take(mock.Mock(read=mock.Mock(side_effect=[b"ab", b""])), 5), b"ab")
        with mock.patch.object(podcastrelay, "FIRST", -1):
            self.assertEqual(podcastrelay._take(mock.Mock(read=mock.Mock(side_effect=[b"abcde"])), 5), b"abcde", "enough, however late")
            with self.assertRaises(outward.Refused):
                podcastrelay._take(mock.Mock(read=mock.Mock(side_effect=[b"ab"])), 5)

    def test_a_version_that_is_new_at_each_request_is_not_relied_on(self):
        def looked(before, address="u", size=100, mark='"b"'):
            answer = self.answer()
            answer.read.side_effect = [b"ID3\x04" + bytes(6)]
            with mock.patch.object(podcastrelay, "_part", return_value=(answer, 9, size, mark)):
                return podcastrelay._look(1, address, before).mark

        before = podcastrelay.File("u", "u", 100, '"a"', "audio/mpeg", "v")
        self.assertEqual(looked(before), "")
        for got in (looked(None), looked(before, address="w"), looked(before, size=101), looked(before, mark='"a"')):
            self.assertTrue(got)

    def test_what_is_known_is_asked_again_when_wanted_anew_elsewhere_or_long_ago(self):
        def found(number, address, before, gently):
            return podcastrelay.File(address, address, 1, "", "audio/mpeg", "v")

        with mock.patch.object(podcastrelay, "_look", side_effect=found) as look, mock.patch.object(podcastrelay, "KNOWN", 2):
            for args, asked in (((1, "u"), 1), ((1, "u"), 1), ((1, "u", True), 2), ((1, "w"), 3)):
                podcastrelay.file(*args)
                self.assertEqual(look.call_count, asked, args)
            with mock.patch.object(podcastrelay, "HOLDS", -1):
                podcastrelay.file(1, "w")
            self.assertEqual(look.call_count, 4)
            podcastrelay.file(2, "u")
            podcastrelay.file(3, "u")
        self.assertEqual(sorted(podcastrelay._known), [2, 3])

    def test_a_miss_holds_for_a_while_for_that_address_and_not_for_busy_or_ahead(self):
        with mock.patch.object(podcastrelay, "_look", side_effect=outward.Refused("gone")) as look:
            podcastrelay._missed[9] = "u", 404, time.monotonic() - 1
            for args in ((1, "u"), (2, "u", False, True)):
                with self.assertRaises(podcastrelay.Failed):
                    podcastrelay.file(*args)
            self.assertEqual(list(podcastrelay._missed), [1], "the old one is gone, and what nobody played is not noted")
            for address, asked in (("u", 2), ("w", 3)):
                with self.assertRaises(podcastrelay.Failed):
                    podcastrelay.file(1, address)
                self.assertEqual(look.call_count, asked)
        with mock.patch.object(config, "METADATA_ONLINE", False), self.assertRaises(podcastrelay.Failed):
            podcastrelay.file(1, "u")

    def reader(self, file, **more):
        """A reader that opened nothing yet."""
        with mock.patch.object(podcastrelay.Reader, "_open"), mock.patch.object(podcastrelay, "_mind"):
            r = podcastrelay.Reader(file, 1, 9)
        vars(r).update(more)
        return r

    def test_another_size_or_version_is_another_file(self):
        for mark, size, said, same in (('"a"', 100, '"a"', True), ('"a"', 100, '"b"', False), ("", 100, '"b"', True), ("", 101, "", False)):
            r = self.reader(podcastrelay.File("u", "u", 100, mark, "audio/mpeg", "v"))
            with mock.patch.object(podcastrelay, "_part", return_value=(mock.Mock(at="u"), 9, size, said)):
                if same:
                    r._open()
                else:
                    with self.assertRaises(podcastrelay.Changed):
                        r._open()

    def test_a_publisher_that_is_slow_is_left_only_when_little_came(self):
        for least, got in ((1000, b""), (5, b"abcdefgh")):
            answer = mock.Mock(read=mock.Mock(return_value=b"abcdefgh"))
            r = self.reader(podcastrelay.File("u", "u", 100, "", "audio/mpeg", "v"), _answer=answer, _until=100)
            with mock.patch.multiple(podcastrelay, SLOW_SECONDS=0, SLOW_BYTES=least):
                self.assertEqual(r._next(), got, least)

    def test_only_as_many_away_hold_a_place_and_only_theirs_make_room_for_them(self):
        away = [mock.Mock(outside=True, holds=True, let_go=mock.Mock(return_value=False)) for _ in range(podcastrelay.AWAY)]
        home = mock.Mock(outside=False, holds=True, let_go=mock.Mock(return_value=True))
        podcastrelay._readers.update([*away, home])
        for outside, fits in ((True, False), (False, True)):
            reader = mock.Mock(outside=outside, holds=False)
            if fits:
                podcastrelay.Reader._enter(reader)
            else:
                with self.assertRaises(outward.Refused):
                    podcastrelay.Reader._enter(reader)
            self.assertEqual(reader.holds, fits)
        self.assertFalse(podcastrelay._make_room(True))
        home.let_go.assert_not_called()
        self.assertTrue(podcastrelay._make_room(False))


class Publisher(test_outward.Internet, test_door.Doors):
    """One invented podcast with an episode, and who sends its file."""

    def setUp(self):
        super().setUp()
        self.sound, self.mark, self.cuts, self.drip = SOUND, '"one"', [], None
        self.server.answers["/walk1.mp3"] = self.publisher
        for obj, name, value in ((podcastrelay, "_known", {}), (podcastrelay, "_missed", {}), (config, "METADATA_ONLINE", True),
                                 (renderers, "SETTINGS_FILE", self.root / "settings.json")):  # fmt: skip
            p = mock.patch.object(obj, name, value)
            p.start()
            self.addCleanup(p.stop)
        p = mock.patch("builtins.print")
        p.start()
        self.addCleanup(p.stop)
        self.addCleanup(self.all_places_are_free)
        renderers.save_settings(podcasts=True)
        with mock.patch.object(podcasts, "_read", lambda address, known=None: (mock.Mock(at=address, status=200, headers={}), feed(item(1)))):
            podcasts.add(podcasts.look("https://files.example/feed")["found"])
        self.number = podcasts.get(1)["items"][0]["id"]
        self.media = f"/media/{self.number}.mp3"

    def all_places_are_free(self):
        until = time.monotonic() + 3
        while (podcastrelay._readers or outward.EPISODE.room._value < 4) and time.monotonic() < until:
            time.sleep(0.02)
        self.assertEqual((podcastrelay._readers, outward.EPISODE.room._value), (set(), 4))

    def forget(self):
        podcastrelay._known.clear()
        podcastrelay._missed.clear()

    def publisher(self, h):
        """Sends the part that is asked for. `cuts`: how many bytes of an answer it sends before it hangs up."""
        m = re.fullmatch(r"bytes=(\d+)-(\d*)", h.headers.get("Range", ""))
        if not m or h.headers.get("If-Range", self.mark) != self.mark:
            return h.say(200, self.sound, ETag=self.mark)
        start, end = int(m[1]), min(int(m[2] or SIZE), len(self.sound) - 1)
        body = self.sound[start : end + 1]
        cut = self.cuts.pop(0) if self.cuts and len(body) > podcastrelay.HEAD else len(body)
        h.say(206, body[:cut], len(body), ETag=self.mark, Content_Range=f"bytes {start}-{end}/{len(self.sound)}", Content_Type="text/html")
        h.close_connection = True

    def get(self, path=None, where=None, method="GET", **h):
        return self.ask(where or self.home, method, path or self.media, **h)

    def ranges(self):
        return [sent.get("Range") for _, _, sent in self.server.asked]


class Relay(Publisher):
    # ── what is sent ──

    def test_the_whole_and_a_part(self):
        status, headers, body = self.get()
        self.assertEqual((status, headers["Content-Length"], body == SOUND), (200, str(SIZE), True))
        self.assertEqual((headers["Content-Type"], headers["X-Content-Type-Options"]), ("audio/mpeg", "nosniff"))
        self.assertIn("sandbox", headers["Content-Security-Policy"])
        self.assertIn("OP=01", headers["contentFeatures.dlna.org"])
        for asked, first, last in (("bytes=1000-1999", 1000, 1999), ("bytes=2999990-", 2999990, SIZE - 1), ("bytes=-5", SIZE - 5, SIZE - 1)):
            status, headers, body = self.get(Range=asked)
            self.assertEqual((status, headers["Content-Range"], body), (206, f"bytes {first}-{last}/{SIZE}", SOUND[first : last + 1]))
        self.assertEqual(self.get(Range="bytes=3000000-")[0], 416)
        self.assertEqual(self.ranges(), ["bytes=0-4095", "bytes=0-2999999", "bytes=1000-1999", "bytes=2999990-2999999", "bytes=2999995-2999999"])

    def test_the_first_bytes_and_tiny_files(self):
        """Safari begins with the first two bytes."""
        heads = b"ID3\x04", b"fLaC\0\0\0\x22", b"\0\0\0\x20ftypM4A ", b"RIFF\0\0\0\0WAVEfmt ", b"\xff\xfb\x90\x64"
        for head in heads:
            for size in (12, 13, 4095, 4096, 4097, 300_000):
                self.sound = (head + SOUND[len(head) :])[:size]
                self.forget()
                for last in (0, 1, 3, 7, 10, size - 1):
                    status, headers, body = self.get(Range=f"bytes=0-{last}")
                    self.assertEqual((status, headers["Content-Range"], body), (206, f"bytes 0-{last}/{size}", self.sound[: last + 1]))
                self.assertEqual(self.get(Range="bytes=-1")[2], self.sound[-1:])
                self.assertTrue(self.get()[2] == self.sound)

    def test_who_only_asks_what_it_is(self):
        for _ in range(3):
            status, headers, body = self.get(method="HEAD")
            self.assertEqual((status, headers["Content-Length"], headers["Accept-Ranges"], body), (200, str(SIZE), "bytes", b""))
        self.assertEqual(self.ranges(), ["bytes=0-4095"], "asked once")

    def test_nothing_of_the_publisher_is_passed_on(self):
        _, headers, _ = self.get(Range="bytes=0-9")
        self.assertNotIn("one", headers["ETag"])
        self.assertNotIn("text/html", str(headers))
        self.assertNotIn("files.example", str(headers))
        self.assertEqual({s["User-Agent"] for _, _, s in self.server.asked}, {outward.USER_AGENT})
        self.assertEqual({k for _, _, s in self.server.asked for k in s}, {"Host", "User-Agent", "Accept-Encoding", "Range", "If-Range"})

    def test_a_client_that_goes_on_with_what_it_has(self):
        tag = self.get(Range="bytes=0-9", path=f"/api/files/{self.number}")[1]["ETag"]
        for h, status in (
            ({"If_None_Match": tag}, 304),
            ({"If_Match": tag}, 200),
            ({"If_Match": '"other"'}, 412),
            ({"If_Range": '"other"', "Range": "bytes=5-9"}, 200),
        ):
            self.assertEqual(self.get(path=f"/api/files/{self.number}", method="HEAD", **h)[0], status, h)

    # ── what is no episode ──

    def test_what_is_not_played(self):
        def says(*args, **kwargs):
            return lambda h: h.say(*args, **kwargs)

        page = b"<!doctype html><html>" + b" " * 100
        for name, answer, status in (
            ("a page", says(206, page, Content_Range=f"bytes 0-{len(page) - 1}/{len(page)}", Content_Type="audio/mpeg"), 502),
            ("cannot send a part", says(200, SOUND), 502),
            ("no size", says(206, SOUND[:4096], Content_Range="bytes 0-4095/*"), 502),
            ("another part", says(206, SOUND[:4096], Content_Range="bytes 10-4105/3000000"), 502),
            ("more than was asked for", says(206, SOUND[:5000], Content_Range="bytes 0-4999/3000000"), 502),
            ("past its own end", says(206, SOUND[:4096], Content_Range="bytes 0-4095/4000"), 502),
            ("too large", says(206, SOUND[:4096], Content_Range="bytes 0-4095/1000000001"), 502),
            ("gone", says(404), 404),
            ("an error", says(500), 502),
        ):
            self.forget()
            self.server.answers["/walk1.mp3"] = answer
            for method in ("HEAD", "GET"):
                got, _, body = self.get(method=method)
                self.assertEqual((got, body), (status, b""), name)

    def test_offline_nothing_is_asked(self):
        """Also with the switch on: podcasts are not there then."""
        with mock.patch.object(config, "METADATA_ONLINE", False):
            self.assertEqual(self.get()[0], 404)
        self.assertEqual(self.server.asked, [])

    def test_one_that_cannot_be_had_is_not_asked_again_at_once(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(500)
        self.assertEqual([self.get()[0] for _ in range(5)], [502] * 5)
        self.assertEqual(len(self.ranges()), 1)
        self.server.answers["/walk1.mp3"] = self.publisher
        with mock.patch.object(podcastrelay, "AGAIN", 0):
            podcastrelay._missed[self.number] = URL, 502, 0
            self.assertEqual(self.get(Range="bytes=0-9")[0], 206)

    def test_a_drip_holds_no_place(self):
        """Before anything is passed on there is one end for all of it, whether the player still waits or not."""

        def drip(h):
            first, last = h.headers["Range"][6:].split("-")
            if slow_later and last == "4095":
                return self.publisher(h)
            h.say(206, SOUND[:1], int(last) + 1, ETag=self.mark, Content_Range=f"bytes {first}-{last}/{SIZE}")
            for _ in range(100):
                time.sleep(0.05)
                h.wfile.write(b"x")

        slow_later = False
        self.server.answers["/walk1.mp3"] = drip
        for later in (False, True):
            slow_later = later
            self.forget()
            with mock.patch.multiple(podcastrelay, FIRST=0.2, LEAST=50):
                began = time.monotonic()
                self.assertEqual(self.get()[0], 502)
                self.assertLess(time.monotonic() - began, 2)
            self.all_places_are_free()

    def test_a_file_that_becomes_a_page(self):
        self.assertEqual(self.get(Range="bytes=0-9")[0], 206)
        self.sound = b"<html>" + SOUND[6:]
        self.assertEqual(self.get()[::2], (502, b""), "looked at each time, also under the same version and size")

    def test_numbers_that_are_none(self):
        for n in (self.number + 1, podcasts.NUMBERS, podcasts.NUMBERS * 2 - 1):
            for path in (f"/media/{n}.mp3", f"/api/files/{n}"):
                self.assertEqual(self.get(path)[0], 404)
        self.assertEqual(self.server.asked, [])

    def test_no_program_makes_something_of_it(self):
        with mock.patch.object(subprocess, "Popen", side_effect=AssertionError("a program was started")):
            for path, status in (
                (f"/api/files/{self.number}?small=1", 410),
                (f"/api/files/{self.number}.mp3?stream=1", 410),
                (f"/api/tracks/{self.number}/waveform", 404),
                (f"/api/tracks/{self.number}/meters", 404),
                (f"/api/tracks/{self.number}/meters", 404),
            ):
                self.assertEqual(self.get(path)[0], status, path)
            self.assertEqual(self.get(Range="bytes=0-99999")[0], 206)

    def test_kinds(self):
        for head, what in (
            (b"fLaC\0\0\0\x22", "audio/flac"), (b"\0\0\0\x20ftypM4A ", "audio/mp4"), (b"RIFF\0\0\0\0WAVEfmt ", "audio/wav"),
            (b"FORM\0\0\0\0AIFF", "audio/aiff"), (b"\xff\xfb\x90\x64", "audio/mpeg"), (b"\xff\xf3\x40\xc0", "audio/mpeg"), (b"\xff\xf1\x50\x80", "audio/aac"),
            (b"", ""), (b"\xff\xfe<\0h\0", ""), (b"\xff\xfb\xf0\x64", ""), (b"OggS\0\2", ""), (b"#EXTM3U\n", ""), (b"RIFF\0\0\0\0AVI ", ""), (b"PK\3\4", ""),
        ):  # fmt: skip
            self.assertEqual(podcastrelay.kind(head), what, head)

    # ── a publisher that hangs up, or sends another file ──

    def test_it_is_opened_again_where_it_was(self):
        self.cuts = [700_000, 1_200_000]
        self.assertEqual(self.get()[2] == SOUND, True)
        self.assertEqual(self.ranges()[1:], ["bytes=0-2999999", "bytes=700000-2999999", "bytes=1900000-2999999"])
        self.assertEqual(self.server.asked[2][2]["If-Range"], '"one"')

    def test_opening_again_has_an_end(self):
        self.cuts = [1000] * 50
        with mock.patch.object(podcastrelay.time, "sleep"):
            with self.assertRaises(Exception):  # noqa: B017 - less than was said
                self.get()
        self.assertEqual(len(self.ranges()), 1 + 1 + podcastrelay.TRIES)

    def test_a_publisher_that_hangs_up_now_and_then_all_along(self):
        with mock.patch.object(podcastrelay, "STEP", 100_000), mock.patch.object(podcastrelay.time, "sleep"):
            self.cuts = [200_000] * 14
            self.assertTrue(self.get()[2] == SOUND, "each time it had sent enough")

    def test_two_files_are_never_put_together(self):
        def other(h):
            self.sound, self.mark = b"ID3\x04" + b"x" * (SIZE - 4), '"two"'
            self.publisher(h)

        self.cuts = [700_000]
        answers = iter([self.publisher, self.publisher, other])
        self.server.answers["/walk1.mp3"] = lambda h: next(answers)(h)
        with self.assertRaises(test_door.http.client.IncompleteRead) as e:
            self.get()
        self.assertTrue(e.exception.partial == SOUND[:700_000])
        self.server.answers["/walk1.mp3"] = self.publisher
        self.assertTrue(self.get(Range="bytes=700000-700009")[2] == b"x" * 10, "asked anew: the other one")

    def test_where_it_led_is_asked_first_and_then_the_feed_s_address(self):
        led = ["/a", "/b"]
        self.server.answers |= {"/walk1.mp3": lambda h: h.say(302, Location=f"https://pod.example{led[0]}"), "/a": self.publisher, "/b": self.publisher}
        self.assertTrue(self.get()[2] == SOUND)
        self.assertEqual([p for _, p, _ in self.server.asked], ["/walk1.mp3", "/a", "/a"])
        del self.server.asked[:]
        self.server.answers["/a"] = lambda h: h.say(404)
        led.pop(0)
        self.assertTrue(self.get(Range="bytes=5-")[2] == SOUND[5:])
        self.assertEqual([p for _, p, _ in self.server.asked], ["/a", "/walk1.mp3", "/b", "/b"])

    def test_two_files_of_one_size_without_a_version(self):
        """No ETag: what was there before has to be there still, whatever the date says."""
        for date in ("Mon, 01 Jun 2026 20:00:00 GMT", None):
            for changes in (False, True):
                self.sound = SOUND
                self.forget()

                def answer(h, date=date, changes=changes):
                    first, last = h.headers["Range"][6:].split("-")
                    first, last = int(first), int(last)
                    again = first > 0
                    sound = b"ID3\x04" + b"y" * (SIZE - 4) if again and changes else SOUND
                    said = "Tue, 02 Jun 2026 20:00:00 GMT" if again and changes else date
                    body = sound[first : last + 1]
                    h.say(
                        206,
                        body[: 700_000 if not again else SIZE],
                        len(body),
                        Content_Range=f"bytes {first}-{last}/{SIZE}",
                        **({"Last_Modified": said} if date else {}),
                    )
                    h.close_connection = True

                self.server.answers["/walk1.mp3"] = answer
                if changes:
                    with self.assertRaises(test_door.http.client.IncompleteRead) as e:
                        self.get()
                    self.assertTrue(e.exception.partial == SOUND[:700_000])
                else:
                    self.assertTrue(self.get()[2] == SOUND, date)

    def test_versions_that_cannot_be_relied_on(self):
        """A date or an ETag of its own for each request, and a weak one with a publisher that knows no If-Range."""
        asked = []

        def answer(h):
            asked.append(h.headers["If-Range"])
            n, (first, last) = len(asked), map(int, h.headers["Range"][6:].split("-"))
            headers = {"date": {"Last_Modified": f"Mon, 01 Jun 2026 20:00:{n:02} GMT"}, "weak": {"ETag": 'W/"1"'}, "moving": {"ETag": f'"{n}"'}}[how]
            if h.headers["If-Range"] and how == "weak":
                return h.say(200, SOUND, **headers)
            body = SOUND[first : last + 1]
            h.say(206, body[:700_000], len(body), Content_Range=f"bytes {first}-{last}/{SIZE}", **headers)
            h.close_connection = True

        self.server.answers["/walk1.mp3"] = answer
        for way in ("date", "weak", "moving"):
            how = way
            asked.clear()
            self.forget()
            with self.subTest(way), mock.patch.object(podcastrelay.time, "sleep"):
                status, headers, body = self.get(Range="bytes=5-99")
                self.assertEqual((status, body), (206, SOUND[5:100]))
                again = self.get()
                self.assertTrue(again[2] == SOUND)
                self.assertEqual(again[1]["ETag"], headers["ETag"], "a player goes on with what it has")

    def test_parts_of_64_kb_without_a_version(self):
        def answer(h):
            first, last = map(int, h.headers["Range"][6:].split("-"))
            last = min(last, first + 65_535)
            h.say(206, SOUND[first : last + 1], Content_Range=f"bytes {first}-{last}/{SIZE}")

        self.server.answers["/walk1.mp3"] = answer
        self.assertTrue(self.get()[2] == SOUND)

    def test_where_it_led_is_no_more(self):
        led = ["https://pod.example/a", "https://files.example/b"]
        self.server.answers |= {"/walk1.mp3": lambda h: h.say(302, Location=led[0]), "/a": self.publisher, "/b": self.publisher}
        with podcastrelay.Reader(podcastrelay.file(self.number, URL), 0, SIZE - 1) as r, mock.patch.object(podcastrelay.time, "sleep"):
            self.let_go(r)
            at = r.at
            led.pop(0)
            self.names["pod.example"] = []
            self.assertTrue(b"".join(r.pieces()) == SOUND[at:])

    def test_a_publisher_that_sends_less_at_a_time(self):
        def answer(h):
            first, last = map(int, h.headers["Range"][6:].split("-"))
            last = min(last, first + 200_000 - 1)
            h.say(206, SOUND[first : last + 1], ETag=self.mark, Content_Range=f"bytes {first}-{last}/{SIZE}")

        self.server.answers["/walk1.mp3"] = answer
        self.assertTrue(self.get()[2] == SOUND)
        self.assertEqual(len(self.ranges()), 16)

    def test_more_than_it_said(self):
        def answer(h):
            first, last = map(int, h.headers["Range"][6:].split("-"))
            last = min(last, first + 99_999)
            h.wfile.write(f"HTTP/1.1 206 x\r\nETag: {self.mark}\r\nContent-Range: bytes {first}-{last}/{SIZE}\r\n\r\n".encode())
            h.wfile.write(SOUND[first : last + 1] + b"!" * 5000)
            h.close_connection = True

        self.server.answers["/walk1.mp3"] = answer
        self.assertTrue(self.get(Range="bytes=0-249999")[2] == SOUND[:250_000])

    def test_one_that_sends_next_to_nothing(self):
        def drip(h):
            if h.headers["Range"] == "bytes=0-4095":
                return self.publisher(h)
            h.say(206, SOUND[:20], SIZE, ETag=self.mark, Content_Range=f"bytes 0-{SIZE - 1}/{SIZE}")
            for _ in range(100):
                time.sleep(0.02)
                h.wfile.write(b"x")

        self.server.answers["/walk1.mp3"] = drip
        began = time.monotonic()
        with mock.patch.object(podcastrelay, "SLOW_SECONDS", 0.3), self.assertRaises(test_door.http.client.IncompleteRead):
            self.get()
        self.assertLess(time.monotonic() - began, 1.5)

    # ── pauses and places ──

    def paused(self, port=None):
        """A player that asks for all of it and takes nothing more."""
        s = socket.socket()
        s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        s.settimeout(10)
        s.connect(port or self.home)
        self.addCleanup(s.close)
        s.sendall(f"GET {self.media} HTTP/1.0\r\n\r\n".encode())
        return s, s.recv(100)

    def rest(self, s, got):
        while piece := s.recv(1 << 20):
            got += piece
        return got.split(b"\r\n\r\n", 1)[1]

    def wait_for(self, what):
        until = time.monotonic() + 5
        while not what():
            self.assertLess(time.monotonic(), until)
            time.sleep(0.01)

    def big(self):
        """More than what fits on the way to a player that takes nothing."""
        self.sound = SOUND * 8
        self.server.answers["/walk1.mp3"] = lambda h: h.say(
            206, self.sound[int(h.headers["Range"][6:].split("-")[0]) :][: 4096 if h.headers["Range"].endswith("-4095") else None],
            Content_Range="bytes {}-{}/{}".format(*h.headers["Range"][6:].split("-"), len(self.sound)), ETag=self.mark,
        )  # fmt: skip

    def test_a_long_pause_hangs_up_and_goes_on_where_it_was(self):
        self.big()
        with mock.patch.object(podcastrelay, "LET_GO", 0.2), mock.patch.object(podcastrelay, "LOOKS", 0.05):
            s, got = self.paused()
            self.wait_for(lambda: outward.EPISODE.room._value == 4)
            self.assertEqual(len(podcastrelay._readers), 1, "the player's own line stays")
            self.assertTrue(self.rest(s, got) == self.sound)
        self.assertEqual(self.ranges()[1], f"bytes=0-{len(self.sound) - 1}")
        self.assertGreater(len(self.ranges()), 2)
        self.wait_for(lambda: not podcastrelay._readers)
        self.wait_for(lambda: not podcastrelay._minds)

    def test_who_is_paused_makes_room(self):
        self.big()
        for _ in range(4):
            self.paused()
        self.wait_for(lambda: outward.EPISODE.room._value == 0)
        self.assertEqual(self.get(Range="bytes=0-9")[0], 503, "they may be about to go on")
        with mock.patch.object(podcastrelay, "WAITS", 0.0):
            self.wait_for(lambda: all(r._gives for r in list(podcastrelay._readers)))
            self.assertEqual(self.get(Range="bytes=0-9")[0], 206)

    def let_go(self, *readers):
        for r in readers:
            next(r.pieces())
            r._gives -= 100
            self.assertTrue(r.let_go(50))

    def test_where_it_led_holds_no_longer_after_a_pause(self):
        led = ["/a", "/b"]
        self.server.answers |= {"/walk1.mp3": lambda h: h.say(302, Location=f"https://pod.example{led[0]}"), "/a": self.publisher, "/b": self.publisher}
        with podcastrelay.Reader(podcastrelay.file(self.number, URL), 0, SIZE - 1) as r:
            self.let_go(r)
            at = r.at
            self.server.answers["/a"] = lambda h: h.say(403)
            led.pop(0)
            self.assertTrue(b"".join(r.pieces()) == SOUND[at:])

    def test_who_goes_on_waits_for_a_place(self):
        f = podcastrelay.file(self.number, URL)
        with podcastrelay.Reader(f, 0, SIZE - 1) as r, mock.patch.object(podcastrelay, "LOOKS", 0.01):
            self.let_go(r)
            others = [podcastrelay.Reader(f, 0, 99) for _ in range(4)]
            goes = threading.Timer(0.4, others[0].close)
            goes.start()
            at = r.at
            self.assertTrue(b"".join(r.pieces()) == SOUND[at:], "not a fault of the publisher")
            for o in others:
                o.close()
        with podcastrelay.Reader(f, 0, SIZE - 1) as r, mock.patch.multiple(podcastrelay, LOOKS=0.01, PATIENCE=0.1):
            self.let_go(r)
            others = [podcastrelay.Reader(f, 0, 99) for _ in range(4)]
            self.assertEqual(b"".join(r.pieces()), b"", "but not for ever")
            for o in others:
                o.close()

    def test_paused_ones_outside_do_not_keep_others_out(self):
        f = podcastrelay.file(self.number, URL)
        paused = [podcastrelay.Reader(f, 0, SIZE - 1, True) for _ in range(podcastrelay.AWAY)]
        with self.assertRaises(podcastrelay.Failed):
            podcastrelay.Reader(f, 0, 99, True)
        self.let_go(*paused)
        others = [podcastrelay.Reader(f, 0, 99, True) for _ in range(podcastrelay.AWAY)]
        with mock.patch.multiple(podcastrelay, LOOKS=0.01, PATIENCE=0.05):
            self.assertEqual(next(paused[0].pieces(), None), None, "nor take the place that is left for home")
        for r in paused + others:
            r.close()

    def test_a_machine_that_starts_no_more_threads(self):
        f = podcastrelay.file(self.number, URL)
        self.wait_for(lambda: not podcastrelay._minds)
        with mock.patch.object(podcastrelay.threading, "Thread", side_effect=RuntimeError("no more")), self.assertRaises(RuntimeError):
            podcastrelay.Reader(f, 0, 99)
        self.assertEqual((podcastrelay._readers, podcastrelay._minds), (set(), False))

    def test_who_leaves_ends_it(self):
        self.big()
        s, _ = self.paused()
        s.close()
        self.all_places_are_free()

    # ── outside ──

    def outside(self):
        signin._read.clear()
        self.pin()
        sam = profiles.add("Sam", None, False)
        people = [{"address": f"{w}@example.com", "profile": p, "mark": "m"} for w, p in (("kim", profiles.MAIN), ("sam", sam))]
        signin._save("google-signin.json", {**test_signin.CLIENT, "people": people})
        now = time.time()
        signin._save(
            "signed-in.json", {"sessions": {signin._hash(w): {"address": f"{w}@example.com", "mark": "m", "made": now, "used": now} for w in ("kim", "sam")}}
        )

    def test_away_from_home_only_for_who_follows_it(self):
        self.outside()
        for path in (self.media, f"/api/files/{self.number}"):
            for who, status in (("kim", 206), ("sam", 404), ("nobody", 401)):
                got = self.get(path, self.door, Range="bytes=0-9", Cookie=f"{door.SESSION}={who}")
                self.assertEqual(got[0], status, (path, who))
        self.assertEqual(self.get(Range="bytes=0-9", X_Wax_Profile=profiles.public()[1]["id"])[0], 206, "a player at home says nothing of who listens")
        self.assertEqual(self.get(f"/api/files/{self.number}", X_Wax_Profile=profiles.public()[1]["id"])[0], 404)

    def test_a_place_is_left_for_home(self):
        f = podcastrelay.file(self.number, URL)
        away = [podcastrelay.Reader(f, 0, 99, True) for _ in range(podcastrelay.AWAY)]
        with self.assertRaises(podcastrelay.Failed) as e:
            podcastrelay.Reader(f, 0, 99, True)
        self.assertEqual(e.exception.status, 503)
        away.append(podcastrelay.Reader(f, 0, 99))
        for r in away:
            r.close()

    def test_a_server_never_talks_to_itself(self):
        self.outside()
        for path in ("/", "/api/hello", self.media):
            self.assertEqual(self.get(path, self.door, User_Agent=outward.USER_AGENT, Cookie=f"{door.SESSION}=kim")[0], 403)

    def test_the_address_is_in_no_log(self):
        self.server.answers["/walk1.mp3"] = lambda h: h.say(500)
        self.get()
        self.assertNotIn("example", str(print.mock_calls))
        self.assertEqual(database.conn().in_transaction, False)
