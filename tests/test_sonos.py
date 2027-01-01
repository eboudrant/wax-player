"""Sonos groups (server/sonos.py) against a pretend home (fake_sonos.py): what is listed, where the music goes, the volume of a
group, and a group that changes while it plays."""

import tempfile
import unittest
from pathlib import Path
from unittest import mock

from fake_sonos import Home
from test_player_logic import ScriptedRenderer

from server import config, database, player, renderers, sonos, streammagic
from server.upnp.device import Device, Service, UpnpError

PAGE = "a-page-of-the-house-1"


class SonosTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        for p in (
            mock.patch.object(renderers, "SETTINGS_FILE", root / "settings.json"),
            mock.patch.object(renderers, "_devices", {}),
            mock.patch.object(renderers, "_seen_at", {}),
            mock.patch.object(renderers, "_rejected", {}),
            mock.patch.object(config, "RENDERER_FILTER", ""),
            mock.patch.object(config, "PUBLIC_HOST", "127.0.0.1"),
            mock.patch.object(config, "DATA_DIR", root),
            mock.patch.object(player, "POLL_ZONES", False),
            mock.patch.object(player, "_zones", {}),
            mock.patch.object(player, "_moved_to", {}),
            mock.patch.object(player, "_action_cache", {}),
            mock.patch.object(streammagic, "supported", lambda dev: False),
            mock.patch.object(streammagic, "known", lambda dev: False),
            mock.patch.object(sonos, "MAX_AGE", 0.0),
            mock.patch.object(sonos, "_groups", {}),
            mock.patch.object(sonos, "_read_at", {}),
            mock.patch.object(sonos, "_not_before", {}),
            mock.patch.object(sonos, "_snapshot_at", {}),
        ):
            p.start()
            self.addCleanup(p.stop)
        database.connect(root / "library.db", root / "user.db")
        c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\x1fa', 'Album', 'Artist', 'A')")
        for n in (1, 2, 3):
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)"
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", (n, f"A/0{n}.flac", f"Song {n}", n))  # fmt: skip
        c.commit()
        self.home = self.make_home()

    def make_home(self, **kw):
        home = Home(**kw)
        self.addCleanup(home.close)
        return home

    def house(self):
        """A house as somebody described it: five speakers, a group of three rooms, a room with a pair."""
        self.home.add("RINCON_A1400", "One")
        self.home.add("RINCON_B1400", "Kitchen")
        self.home.add("RINCON_C1400", "Office")
        self.home.add("RINCON_D1400", "Patio")
        self.home.add("RINCON_E1400", "Patio", invisible=True).leader = "RINCON_D1400"
        self.home.join("RINCON_A1400", "RINCON_B1400", "RINCON_C1400")
        self.find()

    def find(self, home=None):
        for s in (home or self.home).speakers.values():
            renderers.add_location(s.location)

    def speaker(self, letter):
        return self.home.speakers[f"RINCON_{letter}1400"]

    def listed(self, **kw):
        return {r["name"]: r["rooms"] for r in renderers.status(**kw)["renderers"]}

    def on(self, letter):
        """The player of a page that chose this speaker."""
        return player.zone_for(PAGE, f"uuid:RINCON_{letter}1400")

    def play_on(self, letter):
        player.choose(PAGE, player.zone_for(PAGE, ""), f"uuid:RINCON_{letter}1400")
        pl = self.on(letter)
        pl.play_tracks([1, 2, 3])
        pl.poll_once()
        return pl

    # ── what is listed ────────────────────────────────────

    def test_a_group_is_one_line_named_like_sonos_does(self):
        self.house()
        self.assertEqual(self.listed(), {"One + 2": ["One", "Kitchen", "Office"], "Patio": []})

    def test_the_answer_of_versions_before_10_1(self):
        self.home.old = True
        self.house()
        self.assertEqual(set(self.listed()), {"One + 2", "Patio"})

    def test_home_theatre_speakers_and_a_bridge_are_not_listed(self):
        self.home.add("RINCON_A1400", "TV Room")
        self.home.add("RINCON_B1400", "TV Room", satellite_of="RINCON_A1400")
        self.home.add("RINCON_C1400", "BOOST", invisible=True)
        self.find()
        self.assertEqual(self.listed(), {"TV Room": []})

    def test_two_systems_in_one_house(self):
        self.house()
        other = self.make_home()
        other.add("RINCON_X1400", "Garage")
        other.add("RINCON_Y1400", "Attic")
        other.join("RINCON_X1400", "RINCON_Y1400")
        self.find(other)
        self.assertEqual(set(self.listed()), {"One + 2", "Patio", "Garage + 1"})

    def test_groups_that_cannot_be_read_leave_every_speaker_by_its_room(self):
        self.house()
        for s in self.home.speakers.values():
            s.topology_fault = True
        self.assertEqual([r["name"] for r in renderers.status()["renderers"]], ["Kitchen", "Office", "One", "Patio", "Patio"])
        asked = [s.calls.count("GetZoneGroupState") for s in self.home.speakers.values()]
        renderers.status()
        self.assertEqual([s.calls.count("GetZoneGroupState") for s in self.home.speakers.values()], asked, "not asked again at once")

    def test_a_leader_the_search_missed_is_found_through_its_group(self):
        home = mock.patch.object(sonos.ssdp, "is_at_home", lambda location: location.startswith("http://127.0.0.1:"))  # where the pretend ones are
        home.start()
        self.addCleanup(home.stop)
        self.home.add("RINCON_A1400", "One")
        self.home.add("RINCON_B1400", "Kitchen")
        self.home.join("RINCON_A1400", "RINCON_B1400")
        renderers.add_location(self.speaker("B").location)
        renderers.refresh_groups()
        self.assertEqual(set(self.listed()), {"One + 1"})

    def test_a_group_parted_is_two_lines_again(self):
        self.house()
        self.listed()
        self.speaker("C").leader = "RINCON_C1400"
        self.assertEqual(set(self.listed()), {"One + 1", "Office", "Patio"})

    def test_another_player_is_asked_nothing(self):
        dev = ScriptedRenderer(udn="uuid:amp")
        renderers._devices[dev.udn] = dev
        self.assertEqual(self.listed(), {"Scripted": []})
        pl = player.zone(dev.udn)
        pl.restore()
        pl.set_volume(30)
        self.assertIn("SetVolume", dev.calls)
        self.assertFalse({"GetZoneGroupState", "GetGroupVolume", "SnapshotGroupVolume", "SetGroupVolume"} & set(dev.calls))

    # ── playing ───────────────────────────────────────────

    def test_music_sent_to_a_room_of_a_group_plays_on_the_group(self):
        self.house()
        renderers.refresh_groups()
        pl = self.play_on("B")
        self.assertEqual(pl.state()["renderer"]["name"], "One + 2")
        self.assertTrue(pl.state()["playing"])
        self.assertIn("/media/1.flac", self.speaker("A").uri)
        self.assertIn("/media/2.flac", self.speaker("A").next_uri)
        self.assertNotIn("SetAVTransportURI", self.speaker("B").calls)

    def test_rooms_that_join_or_leave_change_the_name_only(self):
        self.house()
        pl = self.play_on("A")
        starts = self.speaker("A").calls.count("SetAVTransportURI")
        self.speaker("B").leader = "RINCON_B1400"
        pl.poll_once()
        self.assertEqual((pl.state()["renderer"]["name"], pl.state()["playing"]), ("One + 1", True))
        self.assertEqual(self.speaker("A").calls.count("SetAVTransportURI"), starts)

    def test_the_queue_follows_the_music_to_a_new_leader(self):
        self.house()
        pl = self.play_on("A")
        self.home.hand_over("RINCON_A1400", "RINCON_B1400")
        self.speaker("B").rel = 9
        pl.poll_once()
        self.assertEqual((len(pl.queue), pl.transport), (0, "NO_MEDIA_PRESENT"))
        there = self.on("A")  # a page that was on the group, and names the speaker that left it
        self.assertEqual(there.zone_udn(), "uuid:RINCON_B1400")
        there.poll_once()
        s = there.state()
        self.assertEqual((s["renderer"]["name"], s["playing"], s["track"]["id"], s["queue_length"], s["position"]), ("Kitchen + 1", True, 1, 3, 9))
        self.assertEqual(renderers.load_settings()["renderer_udn"], "uuid:RINCON_B1400")
        for action in ("SetAVTransportURI", "Play", "SetNextAVTransportURI", "Stop"):
            self.assertNotIn(action, self.speaker("B").calls, "nothing is sent again")
        self.assertNotIn("Stop", self.speaker("A").calls)
        player.choose(PAGE, there, "uuid:RINCON_D1400")  # another room, then the one that left: it is itself again
        player.choose(PAGE, self.on("D"), "uuid:RINCON_A1400")
        self.assertEqual(self.on("A").zone_udn(), "uuid:RINCON_A1400")

    def test_a_speaker_that_leaves_its_group_while_its_rooms_are_asked_for(self):
        g = sonos.Group("uuid:a", (("uuid:a", "One"), ("uuid:b", "Two")), frozenset(("uuid:a", "uuid:b")), "http://192.168.1.5/d.xml")
        with mock.patch.object(sonos, "group", side_effect=[g, None]):
            self.assertEqual(sonos.room_udns("uuid:a"), ["uuid:a", "uuid:b"])

    def test_two_looks_that_find_the_new_leader_at_once_lose_nothing(self):
        """The second has found it too, and the queue is there already."""
        self.house()
        pl = self.play_on("A")
        uri, heir = self.speaker("A").uri, renderers.get("uuid:RINCON_B1400")
        self.assertTrue(player._music_moved(pl, heir, uri))
        self.assertFalse(player._music_moved(pl, heir, uri))
        self.assertEqual((len(pl.queue), len(player.zone(heir.udn).queue)), (0, 3))

    def test_the_old_leader_can_stay_as_a_follower(self):
        self.house()
        pl = self.play_on("A")
        self.home.hand_over("RINCON_A1400", "RINCON_B1400")
        self.speaker("A").leader = "RINCON_B1400"
        pl.poll_once()
        there = self.on("A")
        there.poll_once()
        self.assertEqual((there.zone_udn(), there.state()["playing"], len(there.queue)), ("uuid:RINCON_B1400", True, 3))

    def test_a_pause_is_not_a_new_leader(self):
        self.house()
        pl = self.play_on("A")
        pl.pause()
        pl.poll_once()
        self.assertEqual((pl.transport, len(pl.queue)), ("PAUSED_PLAYBACK", 3))

    def test_a_speaker_that_joins_another_group_keeps_its_queue_waiting(self):
        self.house()
        pl = self.play_on("D")
        self.home.join("RINCON_A1400", "RINCON_D1400")
        self.speaker("E").leader = "RINCON_A1400"
        pl.poll_once()
        self.assertEqual((pl.transport, pl.external, len(pl.queue)), ("STOPPED", False, 3))
        self.assertFalse(player.anything_plays())
        self.assertEqual(self.on("D").zone_udn(), "uuid:RINCON_A1400")
        self.speaker("D").leader = self.speaker("E").leader = "RINCON_D1400"
        self.speaker("D").transport = "STOPPED"
        pl.poll_once()
        self.assertEqual(self.on("D").resume()["track"]["id"], 1)

    # ── the volume ────────────────────────────────────────

    def test_the_volume_moves_every_room_and_keeps_their_balance(self):
        self.house()
        self.speaker("A").volume, self.speaker("B").volume, self.speaker("C").volume = 10, 20, 30
        pl = self.play_on("A")
        self.assertEqual(pl.state()["volume"], 20)
        for level in (30, 0, 40):  # dragged through silence
            pl.set_volume(level)
        self.assertEqual([self.speaker(x).volume for x in "ABC"], [20, 40, 60])
        self.assertEqual(pl.state()["volume"], 40)
        self.assertNotIn("SetVolume", self.speaker("A").calls)

    def test_a_room_alone_has_its_own_volume(self):
        self.house()
        pl = self.play_on("D")
        pl.set_volume(33)
        self.assertEqual((self.speaker("D").volume, pl.state()["volume"]), (33, 33))
        self.assertNotIn("SetGroupVolume", self.speaker("D").calls)

    def test_the_lowest_limit_of_the_rooms_holds_for_the_group(self):
        self.house()
        renderers.set_max_volume("uuid:RINCON_B1400", 35)
        pl = self.play_on("A")
        self.assertEqual(pl.set_volume(80)["volume"], 35)
        self.assertEqual(pl.state()["max_volume"], 35)


def state(*groups):
    """A ZoneGroupState of (coordinator, [(uid, room, extra attributes)])."""
    out = "".join(
        f'<ZoneGroup Coordinator="{leader}">' + "".join(f'<ZoneGroupMember UUID="{u}" ZoneName="{room}" {more}/>' for u, room, more in members) + "</ZoneGroup>"
        for leader, members in groups
    )
    return f"<ZoneGroupState><ZoneGroups>{out}</ZoneGroups></ZoneGroupState>"


def speaker(uid, answers, services=(sonos.ZGT,)):
    """A speaker whose calls answer from `answers`: {action: answer or error}; `said` keeps what it was asked."""

    class Speaker(Device):
        def call(self, service_type, action, **args):
            self.said.append((action, args))
            answer = answers[action]
            if isinstance(answer, Exception):
                raise answer
            return answer

    dev = Speaker("http://192.168.1.2:1400/d.xml", f"uuid:{uid}", uid, "Sonos", "One", "", {t: Service(t, "", "") for t in services})
    dev.said = []
    return dev


class GroupsAloneTest(unittest.TestCase):
    """server/sonos.py without a home: what a speaker says is given."""

    def setUp(self):
        for name in ("_groups", "_read_at", "_not_before", "_snapshot_at"):
            p = mock.patch.object(sonos, name, {})
            p.start()
            self.addCleanup(p.stop)

    def read(self, text, *devices):
        dev = speaker("A", {"GetZoneGroupState": {"ZoneGroupState": text}})
        return dev, sonos.refresh([dev, *devices], now=True)

    def test_what_is_no_speaker_or_has_no_leader_is_left_out(self):
        groups = sonos.parse(
            '<S><ZoneGroup Coordinator="A"><ZoneGroupMember UUID="A" ZoneName="One"/><ZoneGroupMember ZoneName="No number"/>'
            '<Other UUID="Z"/></ZoneGroup><ZoneGroup Coordinator="B"><ZoneGroupMember UUID="C" ZoneName="Two"/></ZoneGroup></S>'
        )
        self.assertEqual([(g.leader, g.speakers, g.rooms) for g in groups], [("uuid:A", {"uuid:A"}, (("uuid:A", "One"),))])
        self.assertEqual(sonos.Group("uuid:x", (), frozenset(), "").name, "")

    def test_a_leader_is_fetched_from_the_home_network_only(self):
        for location, fetched in (
            ("http://192.168.1.7:1400/d.xml", True),
            ("http://8.8.8.8:1400/d.xml", False),
            ("https://192.168.1.7/d.xml", False),
            ("http://example.invalid/d.xml", False),
            ("http://[1/d.xml", False),
            ("", False),
        ):
            sonos._groups.clear()
            with self.subTest(location=location):
                _, more = self.read(state(("B", [("B", "Bath", f'Location="{location}"'), ("A", "Attic", "")])))
                self.assertEqual(more, [location] if fetched else [])

    def test_a_speaker_that_says_nothing_of_itself_is_not_asked_at_once_again(self):
        dev = speaker("A", {"GetZoneGroupState": {}})
        with mock.patch.object(sonos, "MAX_AGE", 3600.0):
            sonos.refresh([dev])
            sonos.refresh([dev])
        self.assertEqual(len(dev.said), 1)

    def test_how_long_a_speaker_that_did_not_answer_is_left_alone(self):
        for code, hold in (("501", sonos.REFUSED_HOLD), ("", sonos.SILENT_HOLD)):
            sonos._not_before.clear()
            dev = speaker("A", {"GetZoneGroupState": UpnpError("no", code)})
            with self.subTest(code=code), mock.patch.object(sonos.time, "time", lambda: 1000.0):
                sonos.refresh([dev])
                self.assertEqual(sonos._not_before["uuid:A"], 1000.0 + hold)

    def test_one_speaker_of_a_system_answers_for_all(self):
        answers = {"GetZoneGroupState": {"ZoneGroupState": state(("A", [("A", "One", ""), ("B", "Two", "")]))}}
        a, b = speaker("A", answers), speaker("B", answers)
        sonos.refresh([a, b])
        self.assertEqual((len(a.said), len(b.said)), (1, 0))
        self.assertEqual((a.name, b.name), ("One + 1", "Two"))

    def test_a_speaker_that_left_its_system_is_forgotten(self):
        self.read(state(("A", [("A", "One", ""), ("B", "Two", "")]), ("X", [("X", "Gone", "")])))
        sonos._read_at.clear()
        self.read(state(("A", [("A", "One", "")])))
        self.assertIsNone(sonos.group("uuid:B"), "it was in a group with one that is still told of")
        self.assertIsNotNone(sonos.group("uuid:X"), "another system, of which nothing new is said")

    def test_rooms_and_volume_limits_of_a_group(self):
        self.read(state(("A", [("A", "One", ""), ("B", "Two", "")]), ("C", [("C", "Bridge", 'Invisible="1"')])))
        self.assertEqual((sonos.room_names("uuid:A"), sonos.room_names("uuid:B"), sonos.room_names("uuid:x")), (["One", "Two"], [], []))
        self.assertEqual((sonos.room_udns("uuid:A"), sonos.room_udns("uuid:B")), (["uuid:A", "uuid:B"], ["uuid:B"]))
        self.assertEqual((sonos.leader("uuid:B"), sonos.follows("uuid:B"), sonos.follows("uuid:A")), ("uuid:A", True, False))
        self.assertEqual((sonos.unseen("uuid:C"), sonos.unseen("uuid:A"), sonos.unseen("uuid:x")), (True, False, False))

    def group_speaker(self, **answers):
        self.read(state(("A", [("A", "One", ""), ("B", "Two", "")])))
        return speaker("A", answers, services=(sonos.ZGT, sonos.GRC))

    def test_a_volume_that_is_not_told(self):
        for answer in (UpnpError("no"), {}, {"CurrentVolume": "loud"}):
            with self.subTest(answer=answer):
                self.assertIsNone(sonos.volume(self.group_speaker(GetGroupVolume=answer)))

    def test_the_balance_is_read_again_only_now_and_then_and_never_at_silence(self):
        dev = self.group_speaker(GetGroupVolume={"CurrentVolume": "0"}, SnapshotGroupVolume={})
        self.assertEqual(sonos.volume(dev), 0)
        self.assertEqual([a for a, _ in dev.said], ["GetGroupVolume"])
        dev = self.group_speaker(GetGroupVolume={"CurrentVolume": "30"}, SnapshotGroupVolume={})
        self.assertEqual((sonos.volume(dev), sonos.volume(dev)), (30, 30))
        self.assertEqual([a for a, _ in dev.said].count("SnapshotGroupVolume"), 1)

    def test_a_volume_out_of_range_is_kept_within(self):
        dev = self.group_speaker(SetGroupVolume={}, SnapshotGroupVolume={})
        self.assertTrue(sonos.set_volume(dev, 140))
        self.assertTrue(sonos.set_volume(dev, -3))
        self.assertEqual([a["DesiredVolume"] for n, a in dev.said if n == "SetGroupVolume"], [100, 0])

    def test_no_group_no_group_volume(self):
        alone = speaker("Z", {}, services=(sonos.ZGT, sonos.GRC))
        other = speaker("Y", {}, services=())
        for dev in (alone, other):
            self.assertIsNone(sonos.volume(dev))
            self.assertFalse(sonos.set_volume(dev, 10))
        self.assertEqual(sonos.refresh([other]), [])
        self.assertEqual(other.said, [])


if __name__ == "__main__":
    unittest.main()
