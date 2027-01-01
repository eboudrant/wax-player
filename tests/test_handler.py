"""The routes of server/handler.py, on a port of 127.0.0.1: what each one passes on, and what is answered when that part says no."""

import gzip
import http.client
import io
import json
import socket
import tempfile
import threading
import unittest
from contextlib import contextmanager
from pathlib import Path
from unittest import mock

from server import (
    access,
    admins,
    albumedits,
    albumsets,
    appearance,
    art,
    autoupdate,
    backup,
    calibrate,
    capabilities,
    certified,
    config,
    covers,
    database,
    devicereport,
    devicetest,
    discogs,
    duplicates,
    episodewave,
    events,
    gdrive,
    handler,
    history,
    invitation,
    jam,
    labels,
    letin,
    levelling,
    libraries,
    listenstats,
    loudness,
    moved,
    otherserver,
    outbox,
    outsidecheck,
    pagefiles,
    player,
    playlists,
    podcastmarks,
    podcastrelay,
    podcasts,
    profiles,
    renderers,
    scanner,
    seektime,
    serverlog,
    setup,
    signin,
    smaller,
    streamed,
    testsounds,
    tracktitles,
    trash,
    updates,
    userdata,
    waveform,
)
from server.handler import Handler, Server
from server.upnp.device import UpnpError

AWAY = {"X_Forwarded_For": "8.8.8.8"}
PNG = b"\x89PNG\r\n\x1a\n" + bytes(20)


class Base(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.patch(config, "DATA_DIR", self.root)
        self.patch(config, "MUSIC_DIR", self.root)
        self.patch(renderers, "SETTINGS_FILE", self.root / "settings.json")
        self.patch(player, "POLL_ZONES", False)
        database.connect(self.root / "library.db", self.root / "user.db")
        self.said = self.patch(handler, "print", mock.Mock(), create=True)
        self.failed = self.patch(Server, "handle_error", mock.Mock())
        self.httpd = Server(("127.0.0.1", 0), Handler)
        threading.Thread(target=self.httpd.serve_forever, args=(0.05,), daemon=True).start()
        self.addCleanup(self.httpd.server_close)
        self.addCleanup(self.httpd.shutdown)

    def patch(self, what, name, *args, **kw):
        p = mock.patch.object(what, name, *args, **kw)
        made = p.start()
        self.addCleanup(p.stop)
        return made

    def ask(self, method, path, body=None, **headers):
        """(status, headers, body); a dict or list that is sent goes as JSON."""
        c = http.client.HTTPConnection(*self.httpd.server_address, timeout=10)
        self.addCleanup(c.close)
        headers = {k.replace("_", "-"): v for k, v in headers.items()}
        if method == "POST":
            headers.setdefault("Content-Type", "application/json")
        if isinstance(body, dict | list):
            body = json.dumps(body).encode()
        c.request(method, path, body, headers)
        r = c.getresponse()
        return r.status, r.headers, r.read()

    def json(self, method, path, body=None, **headers):
        status, _, said = self.ask(method, path, body, **headers)
        return status, json.loads(said)

    def log(self) -> str:
        return "\n".join(str(c.args[0]) for c in self.said.call_args_list if c.args)

    @contextmanager
    def raises(self, module, name, error):
        with mock.patch.object(module, name, side_effect=error) as f:
            yield f


class AnswersTest(Base):
    """What every answer goes through."""

    def test_the_log_says_no_key_of_a_link_and_stays_on_one_line(self):
        self.ask("GET", "/api/nothing?key=abc123&x=1")
        self.assertIn("/api/nothing?key=...&x=1", self.log())
        self.assertNotIn("abc123", self.log())

    def test_a_line_of_a_connection_without_a_request(self):
        h = object.__new__(Handler)
        h.log_message("timed out: %s", "x")
        self.assertEqual(self.log(), "  timed out: x")
        self.assertFalse(h._outside(), "no headers yet: a request that cannot be read")
        h.path = "/a\r\nb?key=s"
        h.command = "GET"
        h.log_message("%s", "one")
        self.assertIn("/ab?key=...  ->  ?", self.log())

    def test_a_file_that_cannot_be_read_is_not_found(self):
        gone = self.root / "gone"
        for name, path, patched in (
            ("_inside", "/static/x.js", mock.patch.object(Handler, "_inside", return_value=gone)),
            ("art_path", "/art/x.jpg", mock.patch.object(art, "art_path", return_value=gone)),
            ("page", "/", mock.patch.object(pagefiles, "page", side_effect=OSError("no page"))),
        ):
            with self.subTest(name), patched:
                self.assertEqual(self.json("GET", path), (404, {"error": "not found"}))

    def test_a_file_of_no_known_kind_and_one_asked_for_by_head(self):
        plain = self.root / "notes"
        plain.write_bytes(b"12345")
        with mock.patch.object(art, "art_path", return_value=plain):
            for method, body in (("GET", b"12345"), ("HEAD", b"")):
                status, h, said = self.ask(method, "/art/x")
                self.assertEqual((status, h["Content-Type"], h["Content-Length"], said), (200, "application/octet-stream", "5", body))
        with mock.patch.object(config, "STATIC_DIR", self.root):
            for method, body in (("GET", b"12345"), ("HEAD", b"")):
                status, h, said = self.ask(method, "/static/notes")
                self.assertEqual((status, h["Content-Type"], said), (200, "application/octet-stream", body))

    def test_a_page_of_the_app_is_not_a_static_file_but_the_labs_are(self):
        (self.root / "lab").mkdir()
        (self.root / "lab" / "index.html").write_text("<p>lab</p>")
        (self.root / "other.html").write_text("<p>other</p>")
        with mock.patch.object(config, "STATIC_DIR", self.root):
            for path in ("/static/lab", "/static/lab/", "/static/lab/index.html"):
                self.assertEqual(self.ask("GET", path)[::2], (200, b"<p>lab</p>"), path)
            for path in ("/static/other.html", "/static/nothing", "/static/%00", "/static/%2e%2e/%2e%2e/etc/hosts"):
                self.assertEqual(self.ask("GET", path)[0], 404, path)

    def test_a_compressed_file_is_made_again_when_the_file_changed(self):
        f = self.root / "a.js"
        f.write_text("a" * 5000)
        with mock.patch.object(config, "STATIC_DIR", self.root):
            for text in ("a" * 5000, "a" * 5000, "b" * 5000):
                f.write_text(text)
                _, h, said = self.ask("GET", "/static/a.js", Accept_Encoding="gzip")
                self.assertEqual((h["Content-Encoding"], gzip.decompress(said).decode()), ("gzip", text))

    def test_a_body_that_cannot_be_read_is_refused(self):
        for headers, body, status in (
            ({"Content_Length": "many"}, None, 400),
            ({}, b"{not json", 400),
            ({}, b"[" * 60_000, 400),
            ({}, b"[1]", 400),
            ({}, b" " * (handler.MAX_BODY_BYTES + 1), 413),
        ):
            with self.subTest(body=(body or b"")[:10], headers=headers), mock.patch.object(scanner, "request_scan") as scan:
                self.assertEqual(self.ask("POST", "/api/scan", body, **headers)[0], status)
                scan.assert_not_called()

    def test_who_hangs_up_is_no_error(self):
        for error in (BrokenPipeError(), ConnectionResetError()):
            with self.raises(database, "list_albums", error), self.assertRaises(http.client.RemoteDisconnected):
                self.ask("GET", "/api/albums")
        self.assertNotIn("error on", self.log())
        self.failed.assert_not_called()

    def test_something_unforeseen_is_said_to_the_client(self):
        for error in (RuntimeError("broken"), TimeoutError("slow"), TimeoutError(60, "the share does not answer")):
            with self.subTest(error=error), self.raises(database, "list_albums", error):
                self.assertEqual(self.json("GET", "/api/albums"), (500, {"error": f"server error: {error}"}))
        self.assertIn("error on GET /api/albums", self.log())

    def test_something_unforeseen_once_the_answer_began_cuts_it_short(self):
        def after(error):
            def route(h):
                h.send_response(200)
                h.send_header("Content-Length", "100")
                h.end_headers()
                raise error

            return route

        for error, logged in ((TimeoutError(), False), (TimeoutError(60, "share"), True), (RuntimeError("x"), True), (player.NoPlace("lost"), False)):
            self.said.reset_mock()
            with self.subTest(error=error), mock.patch.object(Handler, "_get", after(error)), self.assertRaises(http.client.IncompleteRead) as cut:
                self.ask("GET", "/api/albums")
            self.assertEqual(cut.exception.partial, b"", "no message in place of the rest")
            self.assertEqual("error on" in self.log(), logged)

    def test_an_error_that_cannot_be_said_is_let_be(self):
        with self.raises(database, "list_albums", RuntimeError("x")), self.raises(Handler, "send_json", OSError("gone")):
            with self.assertRaises(http.client.RemoteDisconnected):
                self.ask("GET", "/api/albums")
        self.failed.assert_not_called()

    def test_heads_of_the_sounds_the_server_makes(self):
        sound = self.root / "c.wav"
        sound.write_bytes(b"1234567")
        with mock.patch.object(calibrate, "click_file", return_value=sound), mock.patch.object(testsounds, "served", return_value=sound) as served:
            for path in ("/calibration/clicks.wav", "/devicetest/a.wav"):
                for method, body in (("HEAD", b""), ("GET", b"1234567")):
                    status, h, said = self.ask(method, path)
                    self.assertEqual((status, h["Content-Length"], h["Content-Type"], said), (200, "7", "audio/wav", body), path)
            served.assert_called_with("a.wav")
            served.return_value = None
            self.assertEqual(self.ask("GET", "/devicetest/../x")[0], 404)


class ReadsTest(Base):
    def test_an_album_that_is_not_here(self):
        with self.raises(albumedits, "details", KeyError(9)):
            self.assertEqual(self.ask("GET", "/api/albums/9/details")[0], 404)
        self.assertEqual(self.ask("GET", "/api/albums/9")[0], 404)

    def test_the_cover_of_another_server(self):
        with mock.patch.object(art, "art_path", return_value=None), mock.patch.object(otherserver, "cover", return_value=PNG) as cover:
            status, h, said = self.ask("GET", "/art/abc-300.jpg")
        cover.assert_called_once_with("abc-300.jpg")
        self.assertEqual((status, h["Content-Type"], said), (200, "image/jpeg", PNG))
        self.assertIn("sandbox", h["Content-Security-Policy"])

    def test_the_outline_and_levels_of_a_track_that_only_another_server_has(self):
        number = "1" + "0" * 13
        with (
            mock.patch.object(otherserver, "waveform", return_value={"points": [1]}) as outline,
            mock.patch.object(otherserver, "levels", return_value=None) as lv,
        ):
            self.assertEqual(self.json("GET", f"/api/tracks/{number}/waveform"), (200, {"points": [1]}))
            self.assertEqual(self.ask("GET", f"/api/tracks/{number}/meters")[0], 404)
        outline.assert_called_once_with(int(number))
        lv.assert_called_once_with(int(number))

    def test_the_part_of_an_episodes_outline_is_for_home(self):
        with (
            mock.patch.object(podcasts, "is_one", return_value=True),
            mock.patch.object(episodewave, "get", return_value=None) as get,
            mock.patch.object(episodewave, "part", return_value={"points": [1], "so_far": True}) as part,
        ):
            status, h, said = self.ask("GET", "/api/tracks/7/waveform?part=1")
            self.assertEqual((status, json.loads(said)["so_far"]), (200, True))
            self.assertIn("no-store", h.get_all("Cache-Control"))
            self.assertEqual(self.ask("GET", "/api/tracks/7/waveform?part=1", **AWAY)[0], 404)
            self.assertEqual(self.ask("GET", "/api/tracks/7/waveform")[0], 404, "the whole one only, unless the part is asked for")
            self.assertEqual([c.args for c in get.call_args_list], [(7, False), (7, True), (7, False)])
            self.assertEqual(part.call_count, 1)
            with mock.patch.object(episodewave, "levels", return_value={"frames": 1}) as levels:
                self.assertEqual(self.json("GET", "/api/tracks/7/meters"), (200, {"frames": 1}))
            levels.assert_called_once_with(7, mine=False)

    def test_no_outline_when_they_are_turned_off(self):
        with mock.patch.object(config, "WAVEFORM", False), mock.patch.object(database, "get_track") as track:
            self.assertEqual(self.ask("GET", "/api/tracks/1/waveform")[0], 404)
        track.assert_not_called()

    def test_what_another_server_asks_of_the_player(self):
        pl = mock.Mock(other=True, external={"title": "theirs"})
        pl.glance.side_effect = lambda: {"state": "playing"}
        pl.queue_view.return_value = {"queue": []}
        with mock.patch.object(player, "zone_for", return_value=pl):
            asked = {otherserver.FROM.replace("-", "_"): "x"}
            self.assertEqual(self.json("GET", "/api/player", **asked)[1]["external"], {"title": "theirs"})
            self.assertNotIn("external", self.json("GET", "/api/player")[1])
            self.ask("GET", "/api/player/queue", **asked)
            self.ask("GET", "/api/player/queue")
        self.assertEqual([c.kwargs for c in pl.queue_view.call_args_list], [{"own": True}, {"own": False}])

    def test_the_settings_say_auto_when_the_queue_is_left_to_the_server(self):
        from server import settingslist

        for auto, mode in ((True, "auto"), (False, "shared")):
            r = {"renderers": [], "queue_auto": auto, "queue_mode": "shared"}
            with mock.patch.object(Handler, "_renderers", return_value=r), mock.patch.object(settingslist, "answer", return_value={"a": 1}) as answer:
                self.assertEqual(self.json("GET", "/api/settings"), (200, {"a": 1}))
            self.assertEqual(answer.call_args.args, ([], mode, True, True))

    def test_the_folder_picker_says_why_not(self):
        with self.raises(libraries, "browse", libraries.FolderError("no such folder")) as browse:
            self.assertEqual(self.json("GET", "/api/fs?path=/x"), (400, {"error": "no such folder"}))
        browse.assert_called_once_with("/x")

    def test_covers_when_there_are_none_to_be_had(self):
        for error, status, said in (
            (KeyError(1), 404, {"error": "not found"}),
            (covers.CoverError("no such source"), 400, {"error": "no such source"}),
            (OSError("the source is down"), 200, {"candidates": [], "error": "the source is down"}),
            (TimeoutError(), 200, {"candidates": [], "error": "TimeoutError"}),
        ):
            with self.subTest(error=error), self.raises(covers, "candidates", error):
                self.assertEqual(self.json("GET", "/api/albums/1/covers?source=apple&q=x"), (status, said))

    def test_what_is_not_there(self):
        with self.raises(playlists, "get", KeyError("x")), self.raises(albumsets, "draft", KeyError(1)):
            self.assertEqual(self.ask("GET", "/api/playlists/x")[0], 404)
            self.assertEqual(self.ask("GET", "/api/sets/draft?albums=1,2")[0], 404)
        self.assertEqual(self.ask("GET", "/api/podcasts/x")[0], 404)

    def test_a_draft_of_a_set(self):
        with mock.patch.object(albumsets, "draft", return_value={"ok": 1}) as draft:
            self.json("GET", f"/api/sets/draft?albums=1,x,2,{',3' * 99}&alone=1")
        self.assertEqual((draft.call_args.args[0][:3], len(draft.call_args.args[0]), draft.call_args.kwargs), ([1, 2, 3], albumsets.MAX_DISCS, {"alone": True}))
        with self.raises(albumsets, "draft", albumsets.SetError("too few", 409)):
            self.assertEqual(self.json("GET", "/api/sets/draft?albums=1"), (409, {"error": "too few"}))

    def test_a_backup_is_downloaded(self):
        f = self.root / "x.zip"
        f.write_bytes(b"PKzip")
        with mock.patch.object(backup, "local_file", return_value=f) as local:
            for method, body in (("GET", b"PKzip"), ("HEAD", b"")):
                status, h, said = self.ask(method, "/api/backup/download/x%20y.zip")
                self.assertEqual((status, h["Content-Disposition"], h["Content-Length"], said), (200, 'attachment; filename="x.zip"', "5", body))
            local.assert_called_with("x y.zip")
            self.assertEqual(self.ask("GET", "/api/backup/download/x.zip", Cf_Ray="1")[0], 403)
        with self.raises(backup, "local_file", backup.BackupError("no such backup", 404)):
            self.assertEqual(self.json("GET", "/api/backup/download/no.zip"), (404, {"error": "no such backup"}))

    def test_the_days_and_the_time_zone_of_the_statistics(self):
        with (
            mock.patch.object(listenstats, "listening_stats", return_value={}) as listening,
            mock.patch.object(listenstats, "zone_of", return_value="z") as zone,
            mock.patch.object(userdata, "stats", return_value={}) as stats,
        ):
            for asked, days, minutes in (("days=7&tz=60", 7, 60), ("days=0&tz=900", None, 0), ("days=x&tz=-840", None, -840), ("tz=12345", None, 0)):
                self.json("GET", f"/api/stats/listening?{asked}&zone=Europe/Paris")
                self.assertEqual((listening.call_args.args, zone.call_args.args), ((days, "z"), ("Europe/Paris", minutes)), asked)
                self.json("GET", f"/api/stats?{asked}")
                self.assertEqual(stats.call_args.args, (days,), asked)

    def test_the_small_lists(self):
        for path, module, name in (
            ("/api/settings/podcasts", podcasts, "public"),
            ("/api/settings/small_stream", streamed, "public"),
            ("/api/settings/jam", jam, "public"),
            ("/api/library/duplicates", duplicates, "find"),
            ("/api/library/moved", moved, "listing"),
            ("/api/sets/suggestions", albumsets, "suggestions"),
            ("/api/labels", labels, "listing"),
            ("/api/update/notes", updates, "notes"),
            ("/api/history/usage", history, "usage"),
        ):
            with self.subTest(path=path), mock.patch.object(module, name, return_value={"of": name}):
                self.assertEqual(self.json("GET", path), (200, {"of": name}))
        self.assertEqual(self.ask("GET", "/api/settings/jam", **AWAY)[0], 403)
        self.assertEqual(self.ask("GET", "/api/outside", **AWAY)[0], 403)

    def test_a_test_or_a_calibration_that_is_not_there(self):
        pl = mock.Mock()
        with self.raises(devicetest, "status", ValueError("no test")) as test, self.raises(calibrate, "status", ValueError("no run")) as run:
            with mock.patch.object(player, "zone_for", return_value=pl):
                self.assertEqual(self.json("GET", "/api/devicetest?udn=u&token=t"), (404, {"error": "no test"}))
                self.assertEqual(self.json("GET", "/api/calibration?token=t"), (404, {"error": "no run"}))
        test.assert_called_once_with("u", "t")
        run.assert_called_once_with(pl, "t")


class ChangesTest(Base):
    def test_the_picture_of_a_cover_is_refused_with_its_reason(self):
        for error, status in ((covers.CoverError("not a picture"), 400), (KeyError(1), 404)):
            with self.raises(covers, "choose", error), self.raises(covers, "upload", error):
                self.assertEqual(self.ask("POST", "/api/albums/1/cover", {"url": "u"})[0], status)
                self.assertEqual(self.ask("POST", "/api/albums/1/cover/upload", PNG, Content_Type="image/png")[0], status)
        with mock.patch.object(covers, "upload") as upload, mock.patch.object(covers, "MAX_IMAGE_BYTES", 5):
            self.assertEqual(self.ask("POST", "/api/albums/1/cover/upload", b"123456", Content_Type="image/png")[0], 413)
            upload.assert_not_called()
            self.ask("POST", "/api/albums/1/cover/upload", b"", Content_Type="image/png", Content_Length="x")
            upload.assert_called_once_with(1, "image/png", b"")
        self.assertEqual(self.ask("POST", "/api/albums/1/cover/upload", b"x", Content_Type="text/plain")[0], 415)

    def test_what_says_no_is_answered_with_its_reason(self):
        for path, body, module, name, error, status, said in (
            ("/api/albums/1/details", {}, albumedits, "save", KeyError(1), 404, {"error": "not found"}),
            ("/api/albums/1/details", {}, albumedits, "save", albumedits.EditError("a year has 4 digits"), 400, {"error": "a year has 4 digits"}),
            ("/api/albums/1/titles", {}, tracktitles, "save", KeyError(1), 404, {"error": "not found"}),
            ("/api/albums/1/titles", {}, tracktitles, "save", tracktitles.TitlesError("later", "busy"), 503, {"error": "later", "why": "busy"}),
            ("/api/albums/1/titles", {}, tracktitles, "save", tracktitles.TitlesError("changed", "old"), 409, {"error": "changed", "why": "old"}),
            ("/api/albums/1/titles/find", {}, tracktitles, "find", tracktitles.TitlesError("which?"), 400, {"error": "which?", "why": ""}),
            ("/api/albums/1/tags", {"tags": []}, userdata, "set_album_tags", KeyError(1), 404, {"error": "not found"}),
            ("/api/albums/1/tags", {"tags": "jazz"}, userdata, "set_album_tags", None, 400, {"error": "tags must be a list"}),
            ("/api/like", {"kind": "track", "id": 1}, userdata, "set_like", KeyError(1), 404, {"error": "not found"}),
            ("/api/like", {"kind": "x", "id": 1}, userdata, "set_like", ValueError("kind"), 400, {"error": "kind"}),
            ("/api/history/limit", {"mb": 3}, history, "set_limit_mb", ValueError("sizes"), 400, {"error": "sizes"}),
            ("/api/libraries/add", {"path": "/x"}, libraries, "add", libraries.FolderError("no folder"), 400, {"error": "no folder"}),
            ("/api/settings/scan_check", {"minutes": 2}, scanner, "set_check_minutes", ValueError("0, 1"), 400, {"error": "0, 1"}),
            ("/api/settings/jam", {"on": True}, jam, "turn_on", ValueError("no door"), 409, {"error": "no door"}),
            ("/api/settings/theme", {}, appearance, "choose", ValueError("which theme"), 400, {"error": "which theme"}),
            ("/api/settings/queue_mode", {"mode": "x"}, player, "set_queue_mode", ValueError("auto"), 400, {"error": "auto"}),
            ("/api/outbox", {}, outbox, "take", outbox.OutboxError("another server", 409), 409, {"error": "another server"}),
            ("/api/sets/refuse", {}, albumsets, "refuse", albumsets.SetError("no place", 404), 404, {"error": "no place"}),
            ("/api/playlists/x/rename", {}, playlists, "change", KeyError("x"), 404, {"error": "not found"}),
            ("/api/playlists", {}, playlists, "create", playlists.PlaylistError("a name", 409), 409, {"error": "a name"}),
        ):
            # only the names of playlists.CHANGES and ids of its shape are routes
            path = path.replace("/x/", "/" + "0" * 32 + "/")
            with self.subTest(path=path, error=error), self.raises(module, name, error or AssertionError("not asked")):
                self.assertEqual(self.json("POST", path, body), (status, said))

    def test_new_titles_are_found_and_kept(self):
        with mock.patch.object(tracktitles, "find", return_value={"editions": []}) as find, mock.patch.object(tracktitles, "save") as save:
            self.assertEqual(self.json("POST", "/api/albums/4/titles/find", {"title": "t"}), (200, {"editions": []}))
            with mock.patch.object(database, "get_album", return_value={"id": 4}):
                self.assertEqual(self.json("POST", "/api/albums/4/titles", {"undo": True}), (200, {"id": 4}))
        find.assert_called_once_with(4, "t", "")
        save.assert_called_once_with(4, {"undo": True})

    def test_the_end_of_the_first_run(self):
        with mock.patch.object(setup, "finish", return_value={}) as finish:
            for sent, passed in ((True, True), (False, False), ("yes", None)):
                self.ask("POST", "/api/setup/finish", {"metadata_online": sent})
                self.assertEqual(finish.call_args.args, (passed,))

    def test_a_switch_takes_true_or_false(self):
        with mock.patch.object(player, "switch_podcasts") as pods, mock.patch.object(jam, "turn_on") as turn:
            for path in ("/api/settings/podcasts", "/api/settings/jam", "/api/settings/small_stream"):
                self.assertEqual(self.json("POST", path, {"on": "true"}), (400, {"error": "on: true or false"}), path)
            self.assertEqual(self.ask("POST", "/api/settings/jam", {"on": True}, **AWAY)[0], 403)
        pods.assert_not_called()
        turn.assert_not_called()

    def test_what_a_renderer_is_told(self):
        with (
            mock.patch.object(capabilities, "try_volume_again") as again,
            mock.patch.object(levelling, "set_enabled") as enabled,
            mock.patch.object(renderers, "set_max_volume") as most,
            mock.patch.object(loudness, "wake") as wake,
            mock.patch.object(player, "existing_zone") as existing,
        ):
            self.assertEqual(self.ask("POST", "/api/renderers/volume_again", {"udn": "uuid:a"})[0], 200)
            again.assert_called_once_with("uuid:a")
            self.ask("POST", "/api/renderers/levelling", {"udn": "uuid:a", "on": True})
            enabled.assert_called_once_with("uuid:a", True)
            wake.assert_called_once_with()
            existing.return_value.lev.turned_off.assert_not_called()
            self.ask("POST", "/api/renderers/levelling", {"udn": "uuid:a"})
            existing.return_value.lev.turned_off.assert_called_once_with()
            self.assertEqual(wake.call_count, 1)
            self.assertEqual(self.ask("POST", "/api/renderers/max_volume", {"udn": "uuid:a"})[0], 400, "no volume")
            most.assert_not_called()
            self.assertEqual(self.ask("POST", "/api/renderers/power", {"udn": "browser:somebody", "on": True})[0], 403)

    def test_the_steps_of_a_calibration(self):
        pl = mock.Mock(zone_udn=mock.Mock(return_value=""))
        with (
            mock.patch.object(player, "zone_for", return_value=pl),
            mock.patch.object(calibrate, "tap", return_value={"n": 1}) as tap,
            mock.patch.object(calibrate, "finish", return_value={"ms": 2}) as finish,
            mock.patch.object(calibrate, "save", return_value={"saved": True}) as save,
        ):
            self.assertEqual(self.json("POST", "/api/calibration/tap", {"token": "t", "at": "1.5"}), (200, {"n": 1}))
            self.assertEqual(self.json("POST", "/api/calibration/finish", {"token": "t"}), (200, {"ms": 2}))
            status, said = self.json("POST", "/api/calibration/save", {"token": "t"})
        self.assertEqual((status, said["saved"], "renderers" in said["renderers"]), (200, True, True))
        tap.assert_called_once_with(pl, "t", 1.5)
        finish.assert_called_once_with(pl, "t")
        save.assert_called_once_with(pl, "t")

    def test_the_device_test(self):
        with (
            mock.patch.object(devicetest, "answer", return_value={"a": 1}) as answer,
            mock.patch.object(devicetest, "stop", return_value={"s": 1}) as stop,
            mock.patch.object(devicetest, "reported") as reported,
            mock.patch.object(certified, "close_ask") as close,
            mock.patch.object(devicereport, "for_page", return_value={"r": 1}) as report,
        ):
            sent = {"udn": "uuid:a", "token": "t", "ask": "sound", "value": "yes", "firmware": "1.2"}
            self.assertEqual(self.json("POST", "/api/devicetest/answer", sent), (200, {"a": 1}))
            answer.assert_called_once_with("uuid:a", "t", "sound", "yes")
            self.assertEqual(self.json("POST", "/api/devicetest/report", sent), (200, {"r": 1}))
            report.assert_called_once_with("uuid:a", "1.2")
            self.assertIn("renderers", self.json("POST", "/api/devicetest/later", sent)[1])
            close.assert_called_once_with("uuid:a")
            self.assertIn("renderers", self.json("POST", "/api/devicetest/reported", sent)[1])
            reported.assert_called_once_with("uuid:a")
            self.assertEqual(self.json("POST", "/api/devicetest/stop", sent), (200, {"s": 1}))
            stop.assert_called_once_with("uuid:a", "t")
            self.assertEqual(self.ask("POST", "/api/devicetest/stop", sent, **AWAY)[0], 403)
            self.assertEqual(stop.call_count, 1)

    def test_what_a_player_is_told(self):
        pl = mock.Mock(testing=False, zone_udn=mock.Mock(return_value=""))
        pl.times = mock.MagicMock()
        pl.tell_other.return_value = None
        for name in ("next", "jump_by", "add_album", "remove", "move", "jump", "play_album"):
            getattr(pl, name).return_value = {"did": name}
        with mock.patch.object(player, "zone_for", return_value=pl):
            for cmd, body, method, args, kwargs in (
                ("next", {"skipped": True}, "next", (), {"skipped": True}),
                ("next", {}, "next", (), {}),
                ("jump", {"seconds": -10}, "jump_by", (-10.0,), {}),
                ("queue/add", {"album_id": "3", "where": "next"}, "add_album", (3, "next"), {}),
                ("queue/add", {"album_id": 3}, "add_album", (3, "end"), {}),
                ("queue/remove", {"pos": 2, "entry": 5}, "remove", (2, 5), {}),
                ("queue/remove", {}, "remove", (-1, 0), {}),
                ("queue/move", {"pos": 2, "to": 4}, "move", (2, 4, 0), {}),
                ("queue/jump", {"entry": 9}, "jump", (-1, 9), {}),
                ("play", {"album_id": 3, "track_id": "8", "index": 1}, "play_album", (3, 1, 8), {}),
                ("play", {"album_id": 3}, "play_album", (3, 0, None), {}),
            ):
                with self.subTest(cmd=cmd, body=body):
                    getattr(pl, method).reset_mock()
                    self.assertEqual(self.json("POST", f"/api/player/{cmd}", body), (200, {"did": method}))
                    getattr(pl, method).assert_called_once_with(*args, **kwargs)
            self.assertEqual(self.ask("POST", "/api/player/play", {"episode": 1, "at": "soon"})[0], 400)
            pl.play_episode.assert_not_called()
            for error in (playlists.NotHere("x"), podcasts.NotHere("x")):
                pl.next.side_effect = error
                self.assertEqual(self.ask("POST", "/api/player/next", {})[0], 404)

    def test_a_command_that_another_server_takes_or_that_came_from_one(self):
        pl = mock.Mock(testing=False, zone_udn=mock.Mock(return_value=""))
        pl.times = mock.MagicMock()
        pl.tell_other.return_value = {"by": "the other"}
        pl.pause.return_value = {"by": "us"}
        with mock.patch.object(player, "zone_for", return_value=pl):
            self.assertEqual(self.json("POST", "/api/player/pause", {})[1], {"by": "the other"})
            pl.pause.assert_not_called()
            asked = {otherserver.FROM.replace("-", "_"): "x"}
            self.assertEqual(self.json("POST", "/api/player/pause", {}, **asked)[1], {"by": "us"})
            self.assertEqual(pl.tell_other.call_count, 1, "never passed on again")

    def test_a_device_that_says_no_answers_with_the_state(self):
        pl = mock.Mock(testing=False, zone_udn=mock.Mock(return_value=""))
        pl.times = mock.MagicMock()
        pl.tell_other.return_value = None
        pl.state.return_value = {"state": "paused", "error": "older"}
        with mock.patch.object(player, "zone_for", return_value=pl):
            pl.pause.side_effect = UpnpError("the device is off")
            self.assertEqual(self.json("POST", "/api/player/pause", {}), (409, {"state": "paused", "error": "the device is off"}))
            pl.pause.side_effect = None
            pl.testing = True
            self.assertEqual(self.json("POST", "/api/player/pause", {})[0], 409, "a device test runs")
        with self.raises(player, "zone_for", player.NoPlace("no room")), mock.patch.object(player, "choose", side_effect=UpnpError("gone")):
            self.assertEqual(self.json("POST", "/api/renderers/select", {"udn": "uuid:a"}), (409, {"error": "gone"}))

    def test_goodbye_of_a_browser_that_is_not_one(self):
        with mock.patch.object(renderers, "get", return_value=mock.Mock()) as get:
            for client in ("x", "../..", "a-browser-of-somebody"):
                self.assertEqual(self.json("POST", "/api/browser/bye", {"client": client}), (200, {"ok": True}))
        self.assertEqual(get.call_count, 1, "only a browser's id is looked up")
        get.return_value.bye.assert_not_called()

    def test_the_admins_pin(self):
        with (
            self.raises(admins, "unlock", admins.AdminError("wrong PIN", 403, wait=5)),
        ):
            status, h, said = self.ask("POST", "/api/admin/unlock", {"pin": "0000"})
        self.assertEqual((status, h["Retry-After"], json.loads(said)), (403, "5", {"error": "wrong PIN", "wait": 5}))
        with self.raises(admins, "unlock", admins.AdminError("wrong PIN", 403)):
            self.assertIsNone(self.ask("POST", "/api/admin/unlock", {"pin": "0000"})[1]["Retry-After"])


class DoorTest(Base):
    """The port for outside, as its routes are answered here: at home, by an admin."""

    def setUp(self):
        super().setUp()
        from server import door

        self.door = door
        self.follow = self.patch(door, "follow")
        self.patch(Handler, "_door_state", return_value={"on": True})
        self.locked = self.patch(admins, "locked", return_value=True)
        self.patch(admins, "may", return_value=True)

    def post(self, what, body=None, **headers):
        return self.json("POST", f"/api/outside/{what}", body or {}, **headers)

    def test_not_from_outside_nor_without_a_pin(self):
        with mock.patch.object(signin, "switch") as switch:
            self.assertEqual(self.post("switch", {"on": True}, **AWAY)[0], 403)
            self.locked.return_value = False
            self.assertEqual(self.post("switch", {"on": True}), (409, {"error": signin.PIN_FIRST}))
            self.assertEqual(self.post("people", {})[0], 409)
            switch.assert_not_called()
            self.assertEqual(self.post("switch", {"on": False}), (200, {"on": True}), "closing it always works")
            switch.assert_called_once_with(False)

    def test_each_change_reaches_its_part_and_the_port_follows(self):
        with (
            mock.patch.object(signin, "set_client") as client,
            mock.patch.object(signin, "put_person") as put,
            mock.patch.object(signin, "remove_person") as remove,
            mock.patch.object(invitation, "leave_person") as leave,
            mock.patch.object(signin, "remove_browser") as browser_,
            mock.patch.object(letin, "end") as end,
            mock.patch.object(invitation, "remove_idle") as idle,
            mock.patch.object(invitation, "end") as taken_back,
        ):
            self.post("client", {"client_id": "i", "client_secret": "s"})
            client.assert_called_once_with("i", "s")
            self.post("people", {"address": "a@example.com", "profile": "main"})
            put.assert_called_once_with("a@example.com", "main")
            self.post("people/remove", {"address": "a@example.com"})
            remove.assert_called_once_with("a@example.com")
            leave.assert_called_once_with("a@example.com")
            self.post("browsers/remove", {"id": "b1"})
            browser_.assert_called_once_with("b1")
            end.assert_called_once_with("b1")
            browser_.side_effect = signin.SetupError("no such one")
            end.reset_mock()
            self.assertEqual(self.post("browsers/remove", {}), (400, {"error": "no such one"}))
            end.assert_called_once_with("-")
            self.post("idle/remove", {"ids": ["d"]})
            idle.assert_called_once_with(["d"])
            self.post("invite", {"take_back": ""})
            taken_back.assert_called_once_with("-")
        self.assertEqual(self.follow.call_count, 6, "after each that worked")

    def test_what_cannot_be_written_down_is_said(self):
        with self.raises(signin, "put_person", OSError("no room")):
            status, said = self.post("people", {})
        self.assertEqual(status, 500)
        self.assertIn("could not be written down", said["error"])
        self.assertIn("no room", self.log())
        self.follow.assert_not_called()

    def test_a_check_of_the_address_needs_it_on(self):
        with mock.patch.object(outsidecheck, "look") as look, mock.patch.object(signin, "is_on", return_value=False):
            self.assertEqual(self.post("check")[0], 400)
            look.assert_not_called()
        with self.raises(outsidecheck, "look", outsidecheck.Busy("one at a time")), mock.patch.object(signin, "is_on", return_value=True):
            self.assertEqual(self.post("check"), (400, {"error": "one at a time"}))

    def test_no_invitation_while_the_port_is_not_open(self):
        with mock.patch.object(invitation, "invite", return_value={"text": "t"}) as invite, mock.patch.object(signin, "is_on", return_value=True):
            with mock.patch.object(self.door, "is_open", return_value=False):
                self.assertEqual(self.post("invite", {"profile": "main"})[0], 400)
            invite.assert_not_called()
            with mock.patch.object(self.door, "is_open", return_value=True):
                status, h, _ = self.ask("POST", "/api/outside/invite", {"profile": "main"})
        self.assertEqual((status, invite.call_args.args[0]), (200, "main"))
        self.assertIn("no-store", h.get_all("Cache-Control"), "the invitation is kept by nobody")

    def test_there_is_no_other_route(self):
        self.assertEqual(self.post("anything")[0], 404)
        self.follow.assert_not_called()

    def test_a_device_at_home_is_told_why_not(self):
        with self.raises(invitation, "reserve", invitation.Refused("used")):
            status, h, said = self.ask("POST", "/api/outside/reserve", {"invitation": "i", "key": "k", "device": "d"})
        self.assertEqual((h["X-Wax-Why"], json.loads(said)["why"]), ("used", "used"))
        self.assertGreaterEqual(status, 400)


class OtherPostsTest(Base):
    def test_discogs(self):
        with (
            mock.patch.object(discogs, "set_token") as token,
            mock.patch.object(discogs, "forget_token") as forget,
            mock.patch.object(discogs, "state", return_value={}),
        ):
            self.assertEqual(self.json("POST", "/api/discogs/token", {"token": "t"}), (200, {"local": True}))
            token.assert_called_once_with("t")
            self.assertEqual(self.ask("POST", "/api/discogs/forget", {})[0], 200)
            forget.assert_called_once_with()
            self.assertEqual(self.ask("POST", "/api/discogs/other", {})[0], 404)
            self.assertEqual(self.ask("POST", "/api/discogs/token", {"token": "t"}, Cf_Ray="1")[0], 403)
            self.assertEqual(token.call_count, 1)
            token.side_effect = discogs.DiscogsError("refused", 401)
            self.assertEqual(self.json("POST", "/api/discogs/token", {}), (401, {"error": "refused"}))
            token.side_effect = ValueError("shape")
            self.assertEqual(self.json("POST", "/api/discogs/token", {}), (400, {"error": "shape"}))

    def test_sets(self):
        key = "a" * 32
        with (
            mock.patch.object(albumsets, "ungroup", return_value=[1, 2]) as ungroup,
            mock.patch.object(albumsets, "restore", return_value=5) as restore,
            mock.patch.object(albumsets, "save", return_value=6) as save,
            mock.patch.object(albumsets, "refuse") as refuse,
        ):
            self.assertEqual(self.json("POST", f"/api/sets/{key}/ungroup", {}), (200, {"albums": [1, 2], "set": key}))
            ungroup.assert_called_once_with(key)
            self.assertEqual(self.json("POST", f"/api/sets/{key}/restore", {}), (200, {"album": 5}))
            restore.assert_called_once_with(key)
            self.assertEqual(self.json("POST", f"/api/sets/{key}", {"t": 1}), (200, {"album": 6}))
            self.assertEqual(self.json("POST", "/api/sets", {}), (200, {"album": 6}))
            self.assertEqual([c.args for c in save.call_args_list], [({"t": 1}, key), ({}, "")])
            self.json("POST", "/api/sets/allow", {"place": "p"})
            refuse.assert_called_once_with("p", undo=True)
            self.assertEqual(self.ask("POST", "/api/sets/nothing", {})[0], 404)

    def test_a_jam_at_home(self):
        pl = mock.Mock(zone_udn=mock.Mock(return_value=""))
        names = ("state", "start", "rename", "new_code", "close", "end", "let_skip", "send_away")
        parts = {n: self.patch(jam, n, return_value={"did": n}) for n in names}
        self.patch(player, "zone_for", return_value=pl)
        with mock.patch.object(jam, "ready", return_value=True):
            self.assertEqual(self.json("GET", "/api/jam"), (200, {"did": "state"}))
            for what, body, part, args, answer in (
                ("start", {"name": "n"}, "start", (pl, "n"), "start"),
                ("name", {"name": "m"}, "rename", ("m",), "rename"),
                ("code", {}, "new_code", (), "new_code"),
                ("close", {}, "close", (), "close"),
                ("end", {}, "end", (), "state"),
                ("skip", {"on": False}, "let_skip", (False,), "let_skip"),
                ("away", {"guest": 3}, "send_away", (3,), "send_away"),
            ):
                self.assertEqual(self.json("POST", f"/api/jam/{what}", body), (200, {"did": answer}), what)
                parts[part].assert_called_once_with(*args)
            for what, body in (("skip", {"on": 1}), ("away", {"guest": True}), ("other", {})):
                self.assertEqual(self.json("POST", f"/api/jam/{what}", body)[1]["why"], "asked", what)
            self.assertEqual((parts["let_skip"].call_count, parts["send_away"].call_count), (1, 1))
            self.assertEqual(self.ask("POST", "/api/jam/start", {}, **AWAY)[0], 403)
            self.assertEqual(parts["start"].call_count, 1)
        with mock.patch.object(jam, "ready", return_value=False):
            self.assertEqual(self.json("POST", "/api/jam/start", {})[1]["why"], "off")
        self.assertEqual(parts["start"].call_count, 1)

    def test_podcasts(self):
        parts = {
            n: self.patch(podcasts, n, return_value={"did": n})
            for n in ("check", "look", "add", "remove", "restore", "mark", "liked", "listing", "episode", "get")
        }
        with mock.patch.object(podcasts, "ready", return_value=True):
            for path, body, part, args in (
                ("check", {}, "check", ()),
                ("look", {"link": "l"}, "look", ("l",)),
                ("add", {"found": "f"}, "add", ("f",)),
                ("3/remove", {}, "remove", (3,)),
                ("3/restore", {}, "restore", (3,)),
                ("episodes/9", {"played": True}, "mark", (9, True)),
            ):
                self.assertEqual(self.json("POST", f"/api/podcasts/{path}", body), (200, {"did": part}), path)
                parts[part].assert_called_once_with(*args)
            self.assertEqual(self.json("GET", "/api/podcasts/liked?start=5")[1], {"did": "liked"})
            parts["liked"].assert_called_once_with(5)
            self.json("GET", "/api/podcasts/3?start=x&new=1")
            parts["get"].assert_called_once_with(3, 0, True, False)
            self.assertEqual(self.json("GET", "/api/podcasts/episodes/4")[1], {"did": "episode"})
            self.assertEqual(self.json("GET", "/api/podcasts")[1], {"did": "listing"})
            self.assertEqual(self.ask("POST", "/api/podcasts/nothing", {})[0], 404)
            for error, status in ((podcasts.NotHere("x"), 404), (podcasts.PodcastError("full", 409), 409)):
                parts["check"].side_effect = parts["listing"].side_effect = error
                self.assertEqual(self.ask("POST", "/api/podcasts/check", {})[0], status)
            parts["listing"].side_effect = podcasts.NotHere("x")
            self.assertEqual(self.ask("GET", "/api/podcasts")[0], 404)
        with mock.patch.object(podcasts, "ready", return_value=False):
            self.assertEqual(self.ask("POST", "/api/podcasts/check", {})[0], 404)
            self.assertEqual(self.ask("GET", "/api/podcasts")[0], 404)
            self.assertEqual(self.ask("POST", "/api/like", {"kind": "episode", "id": 1})[0], 404)

    def test_bookmarks(self):
        with (
            mock.patch.object(podcastmarks, "take_away", return_value={"gone": 1}) as away,
            mock.patch.object(podcastmarks, "change", return_value={"c": 1}) as change,
        ):
            with mock.patch.object(podcasts, "ready", return_value=False):
                self.assertEqual(self.json("POST", "/api/podcasts/bookmark", {"id": "a", "gone": True}), (200, {"gone": 1}))
                self.assertEqual(self.ask("POST", "/api/podcasts/bookmark", {"id": "a"})[0], 404)
                change.assert_not_called()
            away.assert_called_once_with("a")
            with mock.patch.object(podcasts, "ready", return_value=True):
                self.assertEqual(self.json("POST", "/api/podcasts/bookmark", {"id": "a"}), (200, {"c": 1}))
                change.side_effect = podcasts.NotHere("x")
                self.assertEqual(self.ask("POST", "/api/podcasts/bookmark", {})[0], 404)
                change.side_effect = podcasts.PodcastError("too many", 409)
                self.assertEqual(self.json("POST", "/api/podcasts/bookmark", {}), (409, {"error": "too many"}))

    def test_profiles(self):
        with self.raises(profiles, "add", profiles.ProfileError("a name is needed", 409)):
            self.assertEqual(self.json("POST", "/api/profiles", {}), (409, {"error": "a name is needed"}))
        with mock.patch.object(profiles, "remove") as remove:
            self.assertEqual(self.ask("POST", "/api/profiles/abc/remove", {}, **AWAY)[0], 403)
            remove.assert_not_called()
            self.assertEqual(self.ask("POST", "/api/profiles/abc/remove", {})[0], 200)
            remove.assert_called_once_with("abc")
        self.assertEqual(self.ask("POST", "/api/profiles/A!", {})[0], 404)

    def test_updates(self):
        public = self.patch(Handler, "_update_state", return_value={"u": 1})
        with (
            mock.patch.object(updates, "set_switch") as switch,
            mock.patch.object(updates, "settings_opened") as opened,
            mock.patch.object(updates, "check_now") as now,
            mock.patch.object(updates, "request_update") as update,
            mock.patch.object(updates, "request_back") as back,
            mock.patch.object(autoupdate, "save") as save,
            mock.patch.object(autoupdate, "leave") as leave,
        ):
            self.json("POST", "/api/update/settings", {"check": 0})
            switch.assert_called_once_with(False)
            self.json("POST", "/api/update/check", {"opened": True})
            now.assert_not_called()
            self.json("POST", "/api/update/check", {})
            self.assertEqual((opened.call_count, now.call_count), (1, 1))
            sent = {"version": "1.2.3", "confirm": "1.2.3", "on": True, "time": "03:00"}
            self.json("POST", "/api/update", sent)
            update.assert_called_once_with("1.2.3", "1.2.3")
            self.json("POST", "/api/update/back", sent)
            back.assert_called_once_with("1.2.3", "1.2.3")
            self.json("POST", "/api/update/auto", sent)
            save.assert_called_once_with(on=True, at="03:00")
            self.json("POST", "/api/update/auto/not", sent)
            leave.assert_called_once_with("1.2.3")
            for path in ("/api/update", "/api/update/back", "/api/update/auto", "/api/update/auto/not"):
                self.assertEqual(self.ask("POST", path, sent, Cf_Ray="1")[0], 403, path)
            self.assertEqual((update.call_count, back.call_count, save.call_count, leave.call_count), (1, 1, 1, 1))
            self.assertEqual(self.ask("POST", "/api/update/other", {})[0], 404)
            update.side_effect = updates.UpdateError("not now", 409)
            self.assertEqual(self.json("POST", "/api/update", sent), (409, {"error": "not now"}))
        self.assertTrue(public.called)

    def test_backups(self):
        self.patch(Handler, "_backup_state", return_value={"b": 1})
        parts = {n: self.patch(backup, n) for n in ("save_settings", "run", "restore", "restore_drive", "local_file")}
        drive = {n: self.patch(gdrive, n) for n in ("set_client", "start_connect", "disconnect")}
        parts["restore"].return_value = parts["restore_drive"].return_value = {"restart": True}
        self.json("POST", "/api/backup/settings", {"keep": 3, "other": 1})
        parts["save_settings"].assert_called_once_with(keep=3)
        self.json("POST", "/api/backup/now", {})
        parts["run"].assert_called_once_with("now")
        for body in ({}, {"confirm": "restore"}):
            self.assertEqual(self.ask("POST", "/api/backup/restore", body)[0], 400)
        parts["restore"].assert_not_called()
        word = backup.RESTORE_WORD
        self.json("POST", "/api/backup/restore", {"confirm": word, "where": "drive", "id": "i"})
        parts["restore_drive"].assert_called_once_with("i")
        self.json("POST", "/api/backup/restore", {"confirm": f" {word} ", "name": "x.zip"})
        parts["local_file"].assert_called_once_with("x.zip")
        parts["restore"].assert_called_once_with(parts["local_file"].return_value)
        self.json("POST", "/api/backup/drive/client", {"client_id": "i", "client_secret": "s"})
        drive["set_client"].assert_called_once_with("i", "s")
        self.json("POST", "/api/backup/drive/connect", {})
        drive["start_connect"].assert_called_once_with()
        parts["save_settings"].reset_mock()
        self.json("POST", "/api/backup/drive/disconnect", {})
        drive["disconnect"].assert_called_once_with()
        parts["save_settings"].assert_called_once_with(drive_on=False)
        self.assertEqual(self.ask("POST", "/api/backup/other", {})[0], 404)
        self.assertEqual(self.ask("POST", "/api/backup/now", {}, Cf_Ray="1")[0], 403)
        self.assertEqual(parts["run"].call_count, 1)
        for error, status in (
            (backup.BackupError("busy", 409), 409),
            (gdrive.DriveError("down", 502), 502),
            (ValueError("keep"), 400),
            (TypeError("keep"), 400),
        ):
            parts["run"].side_effect = error
            self.assertEqual(self.json("POST", "/api/backup/now", {}), (status, {"error": str(error)}))

    def test_removing_duplicate_copies(self):
        parts = {n: self.patch(trash, n, return_value={"did": n}) for n in ("remove", "remove_many", "public", "plan", "summary", "plan_many", "empty")}
        ids = {"album_id": "2", "keep_id": 3, "confirm": "c"}
        self.assertEqual(self.json("POST", "/api/library/remove/plan", ids), (200, {"did": "public"}))
        parts["plan"].assert_called_once_with(2, 3)
        self.assertEqual(self.json("POST", "/api/library/remove", ids), (200, {"did": "remove"}))
        self.assertEqual(parts["remove"].call_args.args[:3], (2, 3, "c"))
        items = {"items": [{"album_id": 2, "keep_id": 3}], "confirm": "REMOVE 1"}
        self.assertEqual(self.json("POST", "/api/library/remove/batch/plan", items), (200, {"did": "summary"}))
        self.assertEqual(self.json("POST", "/api/library/remove/batch", items), (200, {"did": "remove_many"}))
        self.assertEqual(parts["remove_many"].call_args.args[:2], (items["items"], "REMOVE 1"))
        self.assertEqual(self.json("POST", "/api/library/trash/empty", {"confirm": "DELETE"}), (200, {"did": "empty"}))
        self.assertEqual(parts["empty"].call_args.args[0], "DELETE")
        for path, body in (("/api/library/remove/plan", ids), ("/api/library/remove/batch/plan", items)):
            self.assertEqual(self.ask("POST", path, body, Cf_Ray="1")[0], 403, path)
        self.assertEqual((parts["plan"].call_count, parts["plan_many"].call_count), (1, 1))
        for bad in ({"items": "x"}, {"items": [1]}, {}):
            self.assertEqual(self.ask("POST", "/api/library/remove/batch", bad)[0], 400, bad)
        self.assertEqual(parts["remove_many"].call_count, 1)
        self.assertEqual(self.json("POST", "/api/library/remove", {"album_id": "x"}), (400, {"error": "album_id and keep_id are numbers"}))
        self.assertEqual(self.ask("POST", "/api/library/other", {})[0], 404)


class MusicTest(Base):
    """The files that are sent."""

    def setUp(self):
        super().setUp()
        self.sound = self.root / "a.flac"
        self.sound.write_bytes(bytes(range(100)))
        self.track = {"id": 1, "path": "x", "duration": 10.0, "codec": "flac", "sample_rate": 44_100}
        self.patch(database, "get_track", return_value=self.track)
        self.patch(libraries, "resolve", return_value=self.sound)
        self.soon = self.patch(waveform, "soon")

    def test_a_smaller_copy_that_cannot_be_made(self):
        for error, status in ((FileNotFoundError(), 404), (TimeoutError(), 503), (OSError(28, "no room"), 500)):
            with self.subTest(error=error), mock.patch.object(smaller, "size", return_value=9), self.raises(smaller, "get", error):
                got, h, _ = self.ask("GET", "/api/files/1.flac?small=1")
                self.assertEqual((got, h["Retry-After"]), (status, "5" if status == 503 else None))
        with mock.patch.object(smaller, "size", return_value=9), mock.patch.object(smaller, "get", return_value=None):
            self.assertEqual(self.ask("GET", "/api/files/1.flac?small=1")[0], 410)

    def test_a_file_that_is_written_over_while_it_is_sent_is_cut_short(self):
        with mock.patch.object(handler, "CHUNK", 10), mock.patch.object(handler.files, "version", side_effect=["v1", "v2"]):
            with self.assertRaises(http.client.IncompleteRead) as cut:
                self.ask("GET", "/api/files/1.flac")
        self.assertEqual(cut.exception.partial, b"")

    def test_what_a_stream_says_when_there_is_none(self):
        for error, status, after in (
            (FileNotFoundError(), 404, None),
            (OSError(), 503, "5"),
            (streamed.No(), 410, None),
        ):
            with self.subTest(error=error), self.raises(streamed, "Copy", error):
                got, h, _ = self.ask("GET", "/api/files/1.flac?stream=1")
                self.assertEqual((got, h["Retry-After"], h["Content-Length"]), (status, after, "0"))
        copy = mock.Mock(version="v", of="o", size=50)
        with mock.patch.object(streamed, "Copy", return_value=copy):
            for error, status in ((streamed.No(), 410), (streamed.NotNow(), 503), (OSError(), 503)):
                with self.raises(streamed, "Reader", error):
                    self.assertEqual(self.ask("GET", "/api/files/1.flac?stream=1")[0], status)
        with mock.patch.object(libraries, "resolve", return_value=None):
            self.assertEqual(self.ask("GET", "/api/files/1.flac?stream=1")[0], 404)

    def test_a_stream_that_ends_early_closes_the_connection(self):
        reader = mock.MagicMock(job=False, at=10)
        reader.pieces.return_value = [b"x" * 10]
        with (
            mock.patch.object(streamed, "Copy", return_value=mock.Mock(version="v", of="o", size=50)),
            mock.patch.object(streamed, "Reader", return_value=reader),
        ):
            with self.assertRaises(http.client.IncompleteRead) as cut:
                self.ask("GET", "/api/files/1.flac?stream=1")
        self.assertEqual(cut.exception.partial, b"x" * 10)
        self.soon.assert_not_called()

    def test_an_episode_turned_off_meanwhile_or_that_cannot_be_had(self):
        f = mock.Mock(version="v", size=10, kind="audio/mpeg")
        reader = mock.MagicMock()
        with (
            mock.patch.object(podcasts, "is_one", return_value=True),
            mock.patch.object(podcasts, "address", return_value="a"),
            mock.patch.object(podcastrelay, "file", return_value=f),
            mock.patch.object(podcastrelay, "Reader", return_value=reader) as make,
            mock.patch.object(podcasts, "ready", return_value=False),
        ):
            self.assertEqual(self.ask("GET", "/media/5.mp3")[0], 404)
            reader.close.assert_called_once_with()
            make.side_effect = podcastrelay.Failed(503)
            got, h, _ = self.ask("GET", "/media/5.mp3")
            self.assertEqual((got, h["Retry-After"]), (503, "5"))

    def test_the_peek_that_finds_a_listener_gone(self):
        ours, theirs = socket.socketpair()
        self.addCleanup(ours.close)
        h = object.__new__(Handler)
        h.wfile, h.connection = io.BytesIO(), ours
        h._still_there()  # nothing to read: there
        theirs.sendall(b"next request")
        h._still_there()  # something to read, which stays
        self.assertEqual(ours.recv(100), b"next request")
        theirs.close()
        with self.assertRaises(ConnectionResetError):
            h._still_there()
        with mock.patch.object(handler, "select", mock.Mock(spec=[])):  # Windows
            h._still_there()

    def test_a_seek_is_corrected_only_when_the_renderers_byte_is_off(self):
        h = object.__new__(Handler)
        with mock.patch.object(config, "DEBUG_MEDIA", True), mock.patch.object(seektime, "byte_at", return_value=(40, 2.0)) as byte_at:
            for landing, want in ((None, 70), (2.5, 70), (50.0, 40)):
                with mock.patch.object(seektime, "time_of_byte", return_value=landing):
                    seektime.hint(1, 2.0)
                    self.assertEqual(h._corrected_start(self.sound, 1, 70, 10.0), want, landing)
            self.assertIn("media seek corrected: bytes 70 (50.0s) -> 40 (2.0s) for 2.0s", self.log())
            for error in (seektime.SeekError("damaged"), OSError(), ValueError()):
                byte_at.side_effect = error
                with mock.patch.object(seektime, "time_of_byte", return_value=50.0):
                    seektime.hint(1, 2.0)
                    self.assertEqual(h._corrected_start(self.sound, 1, 70, 10.0), 70, "the request as it is")

    def test_a_seek_by_time(self):
        header = {"TimeSeekRange.dlna.org": "npt=0:00:02.5-"}
        with mock.patch.object(config, "DEBUG_MEDIA", True), mock.patch.object(seektime, "byte_at", return_value=(40, 2.0)) as byte_at:
            status, h, said = self.ask("GET", "/media/1.flac", **header)
            byte_at.assert_called_once_with(self.sound, 2.5, 10.0)
            self.assertEqual((status, h["TimeSeekRange.dlna.org"], said), (200, "npt=2.000-10.000/10.000 bytes=40-99/100", bytes(range(40, 100))))
            self.assertIn("media time seek -> npt=2.000", self.log())
            self.assertIn("TimeSeekRange=npt=0:00:02.5-", self.log())
            self.track["duration"] = None
            self.assertEqual(self.ask("GET", "/media/1.flac", **header)[1]["TimeSeekRange.dlna.org"], "npt=2.000-*/* bytes=40-99/100")
            byte_at.return_value = (100, 2.0)
            self.assertEqual(self.ask("GET", "/media/1.flac", **header)[0], 416, "past the end")
            for error, words in ((OSError(5, "Input/output error"), "Input/output error"), (seektime.SeekError("damaged"), "damaged")):
                byte_at.side_effect = error
                self.assertEqual(self.ask("GET", "/media/1.flac", **header)[0], 416)
                self.assertIn(f"time seek failed (.flac): {words}", self.log())
            self.assertNotIn(str(self.root), self.log())
        with mock.patch.object(config, "DLNA_TIME_SEEK", False), mock.patch.object(seektime, "byte_at") as byte_at:
            self.assertEqual(self.ask("GET", "/media/1.flac", **header)[2], bytes(range(100)))
            byte_at.assert_not_called()

    def test_ranges(self):
        for asked, status, said in (
            ("bytes=10-19", 206, bytes(range(10, 20))),
            ("bytes=90-500", 206, bytes(range(90, 100))),
            ("bytes=-5", 206, bytes(range(95, 100))),
            ("bytes=-", 200, bytes(range(100))),
            ("pages=1", 200, bytes(range(100))),
            ("bytes=100-", 416, b""),
            ("bytes=20-10", 416, b""),
        ):
            with self.subTest(asked=asked):
                got, h, body = self.ask("GET", "/media/1.flac", Range=asked)
                self.assertEqual((got, body), (status, said))
                if status == 416:
                    self.assertEqual(h["Content-Range"], "bytes */100")

    def test_a_file_that_got_shorter_is_cut_short(self):
        class Longer(type(self.sound)):
            def stat(self, **kw):
                return mock.Mock(st_size=200)

        with mock.patch.object(libraries, "resolve", return_value=Longer(self.sound)), self.assertRaises((http.client.IncompleteRead, TimeoutError)) as cut:
            with mock.patch.object(Handler, "STANDS_STILL", 1, create=True):
                self.ask("GET", "/media/1.flac")
        self.assertIsInstance(cut.exception, http.client.IncompleteRead)


class MoreReadsTest(Base):
    def test_a_picture_of_the_library_says_what_it_is(self):
        jpg = self.root / "a.jpg"
        jpg.write_bytes(b"jpg")
        with mock.patch.object(art, "art_path", return_value=jpg), mock.patch.object(otherserver, "cover") as other:
            _, h, said = self.ask("GET", "/art/a.jpg")
        self.assertEqual((h["Content-Type"], h["Cache-Control"], said), ("image/jpeg", "public, max-age=31536000, immutable", b"jpg"))
        other.assert_not_called()

    def test_the_picture_of_a_candidate_asked_by_head(self):
        with mock.patch.object(covers, "fetch_image", return_value=("image/png", PNG)) as fetch:
            status, h, said = self.ask("HEAD", "/api/covers/image?u=https://archive.org/x")
        self.assertEqual((status, h["Content-Length"], said), (200, str(len(PNG)), b""))
        fetch.assert_called_once_with("https://archive.org/x")

    def test_the_servers_log_is_for_an_admin_at_home(self):
        with mock.patch.object(serverlog, "everything", return_value=b"line\n") as all_of, mock.patch.object(serverlog, "last", return_value={"lines": []}):
            self.assertEqual(self.json("GET", "/api/log"), (200, {"lines": []}))
            for method, body in (("GET", b"line\n"), ("HEAD", b"")):
                status, h, said = self.ask(method, "/api/log/file")
                self.assertEqual((status, h["Content-Length"], h["Cache-Control"], said), (200, "5", "no-store", body))
                self.assertIn("attachment; filename=", h["Content-Disposition"])
            all_of.reset_mock()
            for path in ("/api/log", "/api/log/file"):
                self.assertEqual(self.ask("GET", path, **AWAY)[0], 403, path)
                with mock.patch.object(admins, "may", return_value=False):
                    self.assertEqual(self.json("GET", path)[1]["admin"], True, path)
            all_of.assert_not_called()

    def test_an_episode_without_any_outline_yet(self):
        with mock.patch.object(podcasts, "is_one", return_value=True), mock.patch.object(episodewave, "get", return_value=None):
            with mock.patch.object(episodewave, "part", return_value=None):
                self.assertEqual(self.ask("GET", "/api/tracks/7/waveform?part=1")[0], 404)
            with mock.patch.object(episodewave, "get", return_value={"points": [2]}):
                self.assertEqual(self.json("GET", "/api/tracks/7/waveform"), (200, {"points": [2]}))

    def test_the_outline_of_a_track(self):
        f = self.root / "a.flac"
        with (
            mock.patch.object(config, "WAVEFORM", True),
            mock.patch.object(database, "get_track", return_value={"path": "p", "duration": 3}),
            mock.patch.object(libraries, "resolve", return_value=f),
        ):
            with mock.patch.object(waveform, "get", return_value={"points": [1]}) as get:
                self.assertEqual(self.json("GET", "/api/tracks/1/waveform"), (200, {"points": [1]}))
            get.assert_called_once_with(f, 3, False)
            with mock.patch.object(waveform, "get", return_value=None):
                self.assertEqual(self.ask("GET", "/api/tracks/1/waveform")[0], 404)

    def test_another_server_is_told_nothing_of_a_third(self):
        pl = mock.Mock(other=None)
        pl.glance.return_value = {"state": "playing"}
        with mock.patch.object(player, "zone_for", return_value=pl):
            self.assertNotIn("external", self.json("GET", "/api/player", **{otherserver.FROM.replace("-", "_"): "x"})[1])

    def test_what_the_renderers_list_says_of_each(self):
        known = mock.Mock(udn="uuid:known")
        out = {"renderers": [{"udn": "uuid:known"}, {"udn": "uuid:gone"}, {"udn": "uuid:group", "rooms": ["a"]}]}
        pl = mock.Mock()
        pl._busy.return_value = True
        with (
            mock.patch.object(renderers, "status", return_value=out),
            mock.patch.object(renderers, "get", side_effect=lambda udn: None if udn == "uuid:gone" else mock.Mock(udn=udn) if udn == "uuid:group" else known),
            mock.patch.object(player, "powers", return_value={"uuid:known": "on"}),
            mock.patch.object(player, "existing_zone", side_effect=lambda udn: pl if udn == "uuid:known" else None),
            mock.patch.object(capabilities, "look_soon"),
            mock.patch.object(capabilities, "of", return_value={"volume": ""}),
            mock.patch.object(certified, "of", return_value={"model": "m"}),
            mock.patch.object(certified, "ask", return_value=True),
            mock.patch.object(devicetest, "last", return_value=None),
        ):
            here, gone, group = self.json("GET", "/api/renderers")[1]["renderers"]
            away = self.json("GET", "/api/renderers", **AWAY)[1]["renderers"][0]
        self.assertEqual(
            (here["capabilities"], here["certified"], here["ask_test"], here["power"], here["playing"]), ({"volume": ""}, {"model": "m"}, True, "on", True)
        )
        self.assertEqual((gone["capabilities"], gone["certified"], gone["ask_test"], gone["power"], gone["playing"]), ({}, None, False, "", False))
        self.assertFalse(group["ask_test"], "a group is not tested")
        self.assertFalse(away["ask_test"], "a device is tested from home only")

    def test_the_backups_status_away_keeps_the_words_of_errors_at_home(self):
        status = {"running": True, "error": "", "drive_error": "File exists: /secret", "last_name": "x.zip"}
        with (
            mock.patch.object(backup, "status", return_value=status),
            mock.patch.object(backup, "settings", return_value={"dir": "/secret"}),
            mock.patch.object(gdrive, "state", return_value={}),
        ):
            said = self.json("GET", "/api/backup", **AWAY)[1]
        self.assertEqual(said["status"], {"running": True, "error": "", "drive_error": "it failed: see it at home"})
        self.assertNotIn("secret", json.dumps(said))


class EventsTest(Base):
    def test_what_plays_is_sent_and_home_has_its_places(self):
        pl = mock.Mock()
        pl.glance.return_value = {"state": "paused"}

        def stream(glance, write, _every):
            write(json.dumps(glance()).encode())

        with mock.patch.object(player, "zone_for", return_value=pl), mock.patch.object(events, "stream", stream):
            for headers in ({}, AWAY):
                status, h, said = self.ask("GET", "/api/events", **headers)
                self.assertEqual((status, h["Content-Type"]), (200, "text/event-stream; charset=utf-8"))
                self.assertEqual(json.loads(said)["state"], "paused")
            with mock.patch.object(events, "enter", return_value=False), mock.patch.object(events, "leave") as leave:
                self.assertEqual(self.json("GET", "/api/events"), (503, {"error": "too many clients listen already"}))
            leave.assert_not_called()
            status, _, said = self.ask("HEAD", "/api/events")
            self.assertEqual((status, said), (200, b""))

    def test_home_stops_being_told_once_outside_has_its_own_port(self):
        def stream(glance, write, _every):
            write(b"began")
            with mock.patch.object(access, "elsewhere", return_value=True):
                glance()
            write(b"more")

        with mock.patch.object(player, "zone_for"), mock.patch.object(events, "stream", stream):
            self.assertEqual(self.ask("GET", "/api/events")[::2], (200, b"began"))


class MorePlayerTest(Base):
    def setUp(self):
        super().setUp()
        self.pl = mock.Mock(testing=False, zone_udn=mock.Mock(return_value=""))
        self.pl.times = mock.MagicMock()
        self.pl.tell_other.return_value = None
        for name in ("play_episode", "add"):
            getattr(self.pl, name).return_value = {"did": name}
        self.patch(player, "zone_for", return_value=self.pl)

    def test_an_episode_from_a_place_and_tracks_added(self):
        self.assertEqual(self.json("POST", "/api/player/play", {"episode": 3, "at": 12})[1], {"did": "play_episode"})
        self.pl.play_episode.assert_called_once_with(3, False, 12)
        self.json("POST", "/api/player/play", {"episode": 4, "from_start": True})
        self.pl.play_episode.assert_called_with(4, True, None)
        with mock.patch.object(podcasts, "to_queue", return_value=([1, 2], 0, None)) as queue:
            self.assertEqual(self.json("POST", "/api/player/queue/add", {"track_ids": [1, 2]})[1], {"did": "add"})
        queue.assert_called_once_with([1, 2])
        self.pl.add.assert_called_once_with([1, 2], "end")
        with mock.patch.object(playlists, "to_play", return_value=([7], 0)) as listed:
            self.json("POST", "/api/player/queue/add", {"playlist": "p", "where": "next"})
        listed.assert_called_once_with("p", None)
        self.pl.add.assert_called_with([7], "next")

    def test_a_switch_and_levelling_without_a_player(self):
        with mock.patch.object(player, "switch_podcasts", return_value={"on": True}) as switch:
            self.assertEqual(self.json("POST", "/api/settings/podcasts", {"on": True}), (200, {"on": True}))
        switch.assert_called_once_with(True)
        with mock.patch.object(levelling, "set_enabled") as enabled, mock.patch.object(player, "existing_zone", return_value=None):
            self.assertEqual(self.ask("POST", "/api/renderers/levelling", {"udn": "uuid:a", "on": False})[0], 200)
        enabled.assert_called_once_with("uuid:a", False)


class MoreMusicTest(Base):
    def setUp(self):
        super().setUp()
        self.sound = self.root / "a.flac"
        self.sound.write_bytes(bytes(range(100)))
        self.patch(database, "get_track", return_value={"id": 1, "path": "x", "duration": 10.0, "codec": "flac", "sample_rate": 44_100})
        self.patch(libraries, "resolve", return_value=self.sound)
        self.patch(waveform, "soon")

    def test_a_smaller_copy_is_sent_whole(self):
        copy = self.root / "copy.m4a"
        copy.write_bytes(b"small" * 4)
        with mock.patch.object(smaller, "size", return_value=9), mock.patch.object(smaller, "get", return_value=copy), mock.patch.object(handler, "CHUNK", 7):
            status, h, said = self.ask("GET", "/api/files/1.flac?small=1")
        self.assertEqual((status, h["Content-Type"], said), (200, "audio/mp4", b"small" * 4))

    def test_there_is_no_stream_of_an_episode(self):
        with mock.patch.object(podcasts, "is_one", return_value=True), mock.patch.object(streamed, "Copy") as copy:
            self.assertEqual(self.ask("GET", "/api/files/5.mp3?stream=1")[0], 410)
            self.assertEqual(self.ask("GET", "/api/files/../x?stream=1")[0], 404, "no number, no file")
        copy.assert_not_called()

    def test_an_episode_is_passed_on(self):
        reader = mock.MagicMock(at=10)
        reader.pieces.return_value = [b"0123456789"]
        with (
            mock.patch.object(podcasts, "is_one", return_value=True),
            mock.patch.object(podcasts, "address", return_value="a"),
            mock.patch.object(podcasts, "ready", return_value=True),
            mock.patch.object(podcastrelay, "file", return_value=mock.Mock(version="v", size=10, kind="audio/mpeg")),
            mock.patch.object(podcastrelay, "Reader", return_value=reader),
        ):
            status, h, said = self.ask("GET", "/media/5.mp3")
        self.assertEqual((status, h["Content-Type"], h["ETag"], said), (200, "audio/mpeg", '"v"', b"0123456789"))
        reader.close.assert_not_called()

    def test_without_debugging_a_seek_is_corrected_in_silence(self):
        with (
            mock.patch.object(config, "DEBUG_MEDIA", False),
            mock.patch.object(seektime, "time_of_byte", return_value=9.0),
            mock.patch.object(seektime, "byte_at", return_value=(40, 2.0)),
        ):
            seektime.hint(1, 2.0)
            status, h, _ = self.ask("GET", "/media/1.flac", Range="bytes=70-")
            self.assertEqual((status, h["Content-Range"]), (206, "bytes 40-99/100"))
            self.assertEqual(self.ask("GET", "/media/1.flac", **{"TimeSeekRange.dlna.org": "npt=2-"})[0], 200)
            for headers, want in ((("bytes=70-90"), "bytes 70-90/100"), ("bytes=0-", "bytes 0-99/100")):
                seektime.hint(1, 2.0)
                self.assertEqual(self.ask("GET", "/media/1.flac", Range=headers)[1]["Content-Range"], want, "only a seek's own request")
        seektime.take_hint(1)
        self.assertNotIn("media ", self.log().replace("GET    /media", ""))


class LastAnswersTest(Base):
    def test_the_end_waits_for_a_post_that_is_being_answered(self):
        inside, go = threading.Event(), threading.Event()

        def slow(h):
            inside.set()
            go.wait(5)
            h.send_json({})

        with mock.patch.object(Handler, "_post", slow):
            asking = threading.Thread(target=self.ask, args=("POST", "/api/scan", {}))
            asking.start()
            self.assertTrue(inside.wait(5))
            self.assertFalse(handler.last_answers(0.05))
            go.set()
            self.assertTrue(handler.last_answers(5))
            asking.join()


class ServerTest(unittest.TestCase):
    def test_who_leaves_in_the_middle_is_not_said_and_anything_else_is_said_without_its_words(self):
        s = Server(("127.0.0.1", 0), Handler, bind_and_activate=False)
        self.addCleanup(s.server_close)
        for error, said in ((ConnectionResetError(), 0), (BrokenPipeError(), 0), (ValueError("the title of a song"), 1)):
            with mock.patch.object(handler, "print", create=True) as out:
                try:
                    raise error
                except Exception:
                    s.handle_error(None, None)
            self.assertEqual(out.call_count, said, error)
            if said:
                self.assertNotIn("song", out.call_args.args[0])
                self.assertIn("ValueError", out.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
