"""New versions installed by themselves (server/autoupdate.py): each condition alone stops it. The clock, GitHub's answers and the launcher
are pretended; the kinds of release and their signatures are in test_updates.py and test_launcher.py."""

import contextlib
import io
import os
import tempfile
import threading
import time
import unittest
from datetime import datetime
from pathlib import Path
from unittest import mock

from server import autoupdate, backup, config, launch, player, renderers, scanner, updates

DAY = 86400


def at(text: str) -> float:
    return datetime.fromisoformat(text).timestamp()


class AutoUpdateTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.night = at("2026-12-20 04:05")
        self.error = ""
        self.about = {"runtime": 1, "signed": True, "urgent": False, "manual_since": "0.11.0"}
        self.s = {
            "current": "0.11.0", "latest": "0.11.1", "newer": True, "needs_image": False, "skipped": "", "published": self.night - 2 * DAY,
            "can_update": True, "step": None, "result": None,
        }  # fmt: skip
        self.plays = False
        self.scanning = False
        self.asked = []
        self.checks = 0

        def check(force=False):
            self.checks += 1
            return {"error": self.error}

        for p in (
            mock.patch.object(config, "DATA_DIR", Path(tmp.name)),
            mock.patch.object(config, "VERSION", "0.11.0"),
            mock.patch.object(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"),
            mock.patch.object(launch, "present", lambda: True),
            mock.patch.object(launch, "off", lambda: ""),
            mock.patch.object(launch, "runtime", lambda: 1),
            mock.patch.object(updates, "enabled", lambda: True),
            mock.patch.object(updates, "check", check),
            mock.patch.object(updates, "public", lambda: dict(self.s)),
            mock.patch.object(updates, "about", lambda v: self.about),
            mock.patch.object(updates, "request_update", lambda v, c: self.asked.append((v, c))),
            mock.patch.object(player, "anything_plays", lambda: self.plays),
            mock.patch.object(scanner, "state", lambda: {"running": self.scanning}),
            mock.patch.object(backup, "status", lambda: {"running": False}),
            mock.patch.object(autoupdate, "_heard", self.night - DAY),
            mock.patch.object(autoupdate, "_night", 0.0),
            mock.patch.object(autoupdate, "_again", 0.0),
        ):
            p.start()
            self.addCleanup(p.stop)
        renderers.save_settings(auto_update=True)

    def look(self, now=None) -> str:
        return autoupdate.tonight(self.night if now is None else now)

    def assert_waits(self, reason: str, now=None):
        said = self.look(now)
        self.assertIn(reason, said)
        self.assertEqual(self.asked, [], said)

    # ── it installs ──

    def test_a_small_release_at_night_once(self):
        self.assertEqual(self.look(), "installing 0.11.1")
        self.assertEqual(self.asked, [("0.11.1", "0.11.1")])
        self.assertEqual(autoupdate.settings()["last"]["to"], "0.11.1")
        self.assertEqual(self.look(self.night + 60), "")  # asked once a night, whatever came of it
        self.assertEqual((len(self.asked), self.checks), (1, 1))

    def test_an_urgent_release_does_not_wait_a_day(self):
        self.s["published"] = self.night - 3600
        self.assert_waits("a day has not passed")
        autoupdate._night = 0.0
        self.about["urgent"] = True
        self.assertEqual(self.look(), "installing 0.11.1")

    def test_a_day_that_passes_during_the_night(self):
        self.s["published"] = self.night - DAY + 600
        self.assert_waits("")
        self.assertEqual(self.look(self.night + 60), "")
        self.assertEqual(self.look(self.night + 660), "installing 0.11.1")

    # ── each of these alone stops it ──

    def test_off_until_it_is_turned_on(self):
        for value in (False, None, "yes", 1):
            renderers.save_settings(auto_update=value)
            self.assert_waits("")
        self.assertEqual(self.checks, 0, "nothing is asked of GitHub")

    def test_no_launcher_no_check_or_no_release(self):
        for what in (
            mock.patch.object(launch, "present", lambda: False),
            mock.patch.object(launch, "off", lambda: "root"),
            mock.patch.object(updates, "enabled", lambda: False),
            mock.patch.object(config, "VERSION", "main-1a2b3c4"),
        ):
            with what:
                self.assert_waits("")
                with self.assertRaises(updates.UpdateError):
                    autoupdate.save(on=True)
        self.assertEqual(self.checks, 0)

    def test_not_outside_its_hours(self):
        for t in ("2026-12-20 03:59", "2026-12-20 06:00", "2026-12-20 14:00", "2026-12-20 23:59"):
            self.assert_waits("", at(t))
        autoupdate.save(at="23:30")  # past midnight
        self.assertEqual(self.look(at("2026-12-21 01:15")), "installing 0.11.1")

    def test_music_puts_it_off_for_an_hour_then_for_the_next_night(self):
        self.plays = True
        self.assert_waits("")
        self.plays = False
        self.assert_waits("", self.night + 3000)
        self.assertEqual(self.checks, 0)
        self.assertEqual(self.look(self.night + 3700), "installing 0.11.1")

    def test_a_server_that_just_started_has_not_heard_for_an_hour(self):
        with mock.patch.object(autoupdate, "_heard", self.night - 60):
            self.assert_waits("")

    def test_music_started_while_github_answers(self):
        answers = iter([False, True])
        with mock.patch.object(player, "anything_plays", lambda: next(answers)):
            self.assert_waits("")

    def test_not_during_a_scan(self):
        self.scanning = True
        self.assert_waits("")
        self.scanning = False
        self.assertEqual(self.look(self.night + 60), "installing 0.11.1")

    def test_a_large_change_waits_and_so_does_the_small_fix_after_it(self):
        self.s["latest"] = "0.12.0"
        self.about["manual_since"] = "0.12.0"
        self.assert_waits("large")
        autoupdate._night = 0.0
        self.s["latest"] = "0.12.1"  # urgent or not
        self.about["urgent"] = True
        self.assert_waits("large")
        autoupdate._night = 0.0
        self.s["current"] = "0.12.0"  # taken with the button: from now on the small ones come
        self.assertEqual(self.look(), "installing 0.12.1")

    def test_a_release_that_is_not_signed_or_does_not_say(self):
        for change in ({"signed": False}, {"manual_since": ""}):
            autoupdate._night = 0.0
            with mock.patch.dict(self.about, change):
                self.assert_waits("large")
        autoupdate._night = 0.0
        with mock.patch.dict(self.s, {"published": 0.0}):
            self.assert_waits("large")

    def test_a_new_base_a_version_that_failed_one_left_or_left_out(self):
        for change, why in (({"needs_image": True}, "base"), ({"skipped": "failed"}, "failed"), ({"skipped": "left"}, "left")):
            autoupdate._night = 0.0
            with mock.patch.dict(self.s, change):
                self.assert_waits(why)
        autoupdate._night = 0.0
        with mock.patch.dict(self.about, {"runtime": 2}):  # what was kept of it was older
            self.assert_waits("base")
        autoupdate._night = 0.0
        autoupdate.leave("0.11.1")
        self.assert_waits("not")
        autoupdate._night = 0.0
        self.s["latest"] = "0.11.2"  # the next one comes
        self.assertEqual(self.look(), "installing 0.11.2")

    def test_up_to_date_or_another_update_on_its_way(self):
        with mock.patch.dict(self.s, {"newer": False}):
            self.assert_waits("up to date")
        autoupdate._night = 0.0
        with mock.patch.dict(self.s, {"can_update": False}):
            self.assert_waits("on its way")

    def test_github_does_not_answer_again_in_half_an_hour(self):
        self.error = "timed out"
        self.assert_waits("GitHub")
        self.assert_waits("", self.night + 600)
        self.assertEqual(self.checks, 1)
        self.error = ""
        self.assertEqual(self.look(self.night + 1900), "installing 0.11.1")

    # ── settings, and what the page shows ──

    def test_settings(self):
        autoupdate.save(on=True, at="02:15")
        self.assertEqual((autoupdate.settings()["on"], autoupdate.settings()["time"]), (True, "02:15"))
        for bad in ("2:15", "24:00", "soon", ""):
            with self.assertRaises(updates.UpdateError):
                autoupdate.save(at=bad)
        autoupdate.save(on=False)
        self.assertEqual((autoupdate.settings()["on"], autoupdate.settings()["time"]), (False, "02:15"))
        with self.assertRaises(updates.UpdateError):
            autoupdate.leave("0.11.0")

    def test_the_night_it_is_planned_for(self):
        def planned(now, **about):
            with mock.patch.object(time, "time", lambda: at(now)):
                p = autoupdate.public(dict(self.s), {**self.about, **about})
                return p["why"], datetime.fromtimestamp(p["next"]).isoformat(" ", "minutes") if p["next"] else ""

        self.s["published"] = at("2026-12-19 18:00")
        self.assertEqual(planned("2026-12-19 20:00"), ("", "2026-12-21 04:00"))  # a day, then the next night
        self.assertEqual(planned("2026-12-19 20:00", urgent=True), ("", "2026-12-20 04:00"))
        self.assertEqual(planned("2026-12-22 20:00"), ("", "2026-12-23 04:00"))
        self.assertEqual(planned("2026-12-22 20:00", manual_since="0.11.1"), ("large", ""))
        self.assertEqual(self.look(at("2026-12-22 05:00")), "installing 0.11.1")
        self.assertEqual(planned("2026-12-22 05:01"), ("", "2026-12-23 04:00"))  # this night is over

    @unittest.skipUnless(hasattr(time, "tzset"), "needs tzset")
    def test_the_night_the_clocks_change(self):
        with mock.patch.dict(os.environ, {"TZ": "Europe/Paris"}):
            time.tzset()
            try:
                for day, after in (("2027-03-28", 1.5), ("2027-10-31", 1.5)):  # 02:00 is 03:00, and 03:00 is 02:00
                    start = at(f"{day} 04:00")
                    self.assertEqual(autoupdate.window(start + after * 3600, "04:00"), start)
                    self.assertEqual(autoupdate.next_window(start - 12 * 3600, "04:00"), start)
            finally:
                os.environ.pop("TZ", None)
                time.tzset()

    def test_an_empty_restore_folder_is_no_restore(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(config, "DATA_DIR", Path(tmp)):
            pending = Path(tmp) / backup.PENDING
            pending.mkdir()
            self.assertFalse(autoupdate.working())
            (pending / "manifest.json").write_text("{}")
            self.assertTrue(autoupdate.working())


class AutoUpdateMoreTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        p = mock.patch.object(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json")
        p.start()
        self.addCleanup(p.stop)

    def test_a_kept_hour_that_is_no_hour_is_the_usual_one(self):
        for bad in ("25:00", 4, None):
            renderers.save_settings(auto_update_time=bad, auto_update_last="x")
            self.assertEqual(autoupdate.settings(), {"on": False, "time": autoupdate.DEFAULT_TIME, "not": "", "last": {}})

    def test_only_the_latest_release_can_be_left_out(self):
        with mock.patch.object(updates, "public", return_value={"latest": "0.11.1"}):
            for bad in ("0.11.0", "nonsense"):
                with self.assertRaises(updates.UpdateError) as e:
                    autoupdate.leave(bad)
                self.assertEqual(e.exception.status, 409)
            self.assertEqual(autoupdate.settings()["not"], "")
            autoupdate.leave("0.11.1")
        self.assertEqual(autoupdate.settings()["not"], "0.11.1")

    def test_a_release_is_large_when_it_does_not_say_otherwise(self):
        s = {"needs_image": False, "skipped": "", "latest": "0.12.0", "published": 100.0, "current": "0.11.0"}
        about = {"signed": True, "manual_since": "0.11.0"}
        now = {"not": ""}
        self.assertEqual(autoupdate.why_not(s, about, now), "")
        self.assertEqual(autoupdate.why_not({**s, "needs_image": True}, about, now), "base")
        self.assertEqual(autoupdate.why_not({**s, "skipped": "failed"}, about, now), "failed")
        self.assertEqual(autoupdate.why_not(s, about, {"not": "0.12.0"}), "not")
        for change in (None, {"signed": False, "manual_since": "0.11.0"}, {"signed": True, "manual_since": ""}):
            self.assertEqual(autoupdate.why_not(s, change, now), "large", change)
        self.assertEqual(autoupdate.why_not({**s, "published": 0}, about, now), "large")

    def test_the_thread_looks_each_minute_and_a_bad_night_does_not_end_it(self):
        class Stop(BaseException):
            pass

        rounds, looks, out = [], [], io.StringIO()

        def sleep(s):
            rounds.append(s)
            if len(rounds) > 2:
                raise Stop

        def tonight(now):
            looks.append(now)
            raise ValueError("boom")

        with mock.patch.object(launch, "present", return_value=True), mock.patch.object(threading, "Thread") as thread:
            autoupdate.start_background()
        loop = thread.call_args.kwargs["target"]
        with mock.patch.object(autoupdate.time, "sleep", sleep), mock.patch.object(autoupdate, "tonight", tonight), contextlib.redirect_stdout(out):
            with self.assertRaises(Stop):
                loop()
        self.assertEqual((rounds, len(looks)), ([60, 60, 60], 2))
        self.assertIn("automatic updates: boom", out.getvalue())

    def test_no_thread_without_a_launcher(self):
        with mock.patch.object(launch, "present", return_value=False), mock.patch.object(threading, "Thread") as thread:
            autoupdate.start_background()
        thread.assert_not_called()


class GitHubSilentTest(AutoUpdateTest):
    """GitHub answers the question for the latest release, and not what that release says of itself."""

    def test_what_the_release_says_of_itself_cannot_be_read(self):
        self.about = None
        self.assertEqual(self.look(), "GitHub did not answer")
        self.assertEqual((self.asked, autoupdate._again), ([], self.night + autoupdate.RETRY))

    def test_a_release_that_needs_a_newer_base_waits(self):
        self.about["runtime"] = 2
        self.assert_waits("base")

    def test_somebody_presses_play_while_github_answers(self):
        answers = iter([False, True])
        with mock.patch.object(player, "anything_plays", lambda: next(answers)):
            self.assertEqual(self.look(), "")
        self.assertEqual((self.asked, autoupdate._night), ([], 0.0))


for name in [n for n in vars(AutoUpdateTest) if n.startswith("test_")]:
    setattr(GitHubSilentTest, name, None)


if __name__ == "__main__":
    unittest.main()
