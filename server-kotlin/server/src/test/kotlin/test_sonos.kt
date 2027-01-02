/** Sonos groups (server/sonos.py) against a pretend home (fake_sonos.py): what is listed, where the music goes, the volume of a
 * group, and a group that changes while it plays. */
package test_sonos

import base.*
import fake_sonos.Home
import org.junit.Test
import server.*
import server.upnp.ssdp
import server.upnp.device.Device
import server.upnp.device.Service
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*

var PAGE = "a-page-of-the-house-1"


open class SonosTest : TestCase() {
    lateinit var home: Home
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        for (p in listOf(patcher(
            renderers, "SETTINGS_FILE", root / "settings.json"), patcher(
            renderers, "_devices", sharedMap<String, Any?>()), patcher(
            renderers, "_seenAt", sharedMap<String, Any?>()), patcher(
            renderers, "_rejected", sharedMap<String, Any?>()), patcher(
            config, "RENDERER_FILTER", ""), patcher(
            config, "PUBLIC_HOST", "127.0.0.1"), patcher(
            config, "DATA_DIR", root), patcher(
            player, "POLL_ZONES", false), patcher(
            player, "_zones", sharedMap<String, Any?>()), patcher(
            player, "_movedTo", sharedMap<String, Any?>()), patcher(
            player, "_actionCache", sharedMap<String, Any?>()), patcher(
            streammagic, "supported", { dev: server.upnp.device.Device? -> false }), patcher(
            streammagic, "known", { dev: server.upnp.device.Device? -> false }), patcher(
            sonos, "MAX_AGE", 0.0), patcher(
            sonos, "_groups", sharedMap<String, Any?>()), patcher(
            sonos, "_readAt", sharedMap<String, Any?>()), patcher(
            sonos, "_notBefore", sharedMap<String, Any?>()), patcher(
            sonos, "_snapshotAt", sharedMap<String, Any?>()),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in listOf(1, 2, 3)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id)" +
                      " VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        home = makeHome()
    }

    fun makeHome(old: Boolean = false): Home {
        val home = Home(old)
        addCleanup { home.close() }
        return home
    }

    /** A house as somebody described it: five speakers, a group of three rooms, a room with a pair. */
    fun house() {
        home.add("RINCON_A1400", "One")
        home.add("RINCON_B1400", "Kitchen")
        home.add("RINCON_C1400", "Office")
        home.add("RINCON_D1400", "Patio")
        home.add("RINCON_E1400", "Patio", invisible = true).leader = "RINCON_D1400"
        home.join("RINCON_A1400", "RINCON_B1400", "RINCON_C1400")
        find()
    }

    fun find(home: Home? = null) {
        for (s in (home ?: this.home).speakers.values) {
            renderers.addLocation(s.location)
        }
    }

    fun speaker(letter: String): fake_sonos.Speaker {
        return home.speakers.getValue("RINCON_${letter}1400")
    }

    fun listed(): Map<Any?, Any?> {
        return items(renderers.status()["renderers"]).associate { r -> r["name"] to r["rooms"] }
    }

    /** The player of a page that chose this speaker. */
    fun on(letter: String): player.Player {
        return player.zoneFor(PAGE, "uuid:RINCON_${letter}1400")
    }

    fun playOn(letter: String): player.Player {
        player.choose(PAGE, player.zoneFor(PAGE, ""), "uuid:RINCON_${letter}1400")
        val pl = on(letter)
        pl.playTracks(listOf(1L, 2L, 3L))
        pl.pollOnce()
        return pl
    }

    // ── what is listed ────────────────────────────────────

    @Test fun test_a_group_is_one_line_named_like_sonos_does() {
        house()
        assertEqual(listed(), dictOf("One + 2" to mutableListOf("One", "Kitchen", "Office"), "Patio" to mutableListOf<Any?>()))
    }

    @Test fun test_the_answer_of_versions_before_10_1() {
        home.old = true
        house()
        assertEqual(listed().keys, setOf<Any?>("One + 2", "Patio"))
    }

    @Test fun test_home_theatre_speakers_and_a_bridge_are_not_listed() {
        home.add("RINCON_A1400", "TV Room")
        home.add("RINCON_B1400", "TV Room", satelliteOf = "RINCON_A1400")
        home.add("RINCON_C1400", "BOOST", invisible = true)
        find()
        assertEqual(listed(), dictOf("TV Room" to mutableListOf<Any?>()))
    }

    @Test fun test_two_systems_in_one_house() {
        house()
        val other = makeHome()
        other.add("RINCON_X1400", "Garage")
        other.add("RINCON_Y1400", "Attic")
        other.join("RINCON_X1400", "RINCON_Y1400")
        find(other)
        assertEqual(listed().keys, setOf<Any?>("One + 2", "Patio", "Garage + 1"))
    }

    @Test fun test_groups_that_cannot_be_read_leave_every_speaker_by_its_room() {
        house()
        for (s in home.speakers.values) {
            s.topologyFault = true
        }
        assertEqual(items(renderers.status()["renderers"]).map { r -> r["name"] }, listOf("Kitchen", "Office", "One", "Patio", "Patio"))
        val asked = home.speakers.values.map { s -> s.calls.count { it == "GetZoneGroupState" } }
        renderers.status()
        assertEqual(home.speakers.values.map { s -> s.calls.count { it == "GetZoneGroupState" } }, asked, "not asked again at once")
    }

    @Test fun test_a_leader_the_search_missed_is_found_through_its_group() {
        val home_ = patcher(ssdp, "isAtHome", { location: String -> location.startsWith("http://127.0.0.1:") })  // where the pretend ones are
        home_.start()
        addCleanup { home_.stop() }
        home.add("RINCON_A1400", "One")
        home.add("RINCON_B1400", "Kitchen")
        home.join("RINCON_A1400", "RINCON_B1400")
        renderers.addLocation(speaker("B").location)
        renderers.refreshGroups()
        assertEqual(listed().keys, setOf<Any?>("One + 1"))
    }

    @Test fun test_a_group_parted_is_two_lines_again() {
        house()
        listed()
        speaker("C").leader = "RINCON_C1400"
        assertEqual(listed().keys, setOf<Any?>("One + 1", "Office", "Patio"))
    }

    @Test fun test_another_player_is_asked_nothing() {
        val dev = ScriptedRenderer(udn = "uuid:amp")
        renderers._devices[dev.udn] = dev
        assertEqual(listed(), dictOf("Scripted" to mutableListOf<Any?>()))
        val pl = player.zone(dev.udn)
        pl.restore()
        pl.setVolume(30)
        assertIn("SetVolume", dev.calls)
        assertFalse(setOf("GetZoneGroupState", "GetGroupVolume", "SnapshotGroupVolume", "SetGroupVolume").intersect(dev.calls.toSet()))
    }

    // ── playing ───────────────────────────────────────────

    @Test fun test_music_sent_to_a_room_of_a_group_plays_on_the_group() {
        house()
        renderers.refreshGroups()
        val pl = playOn("B")
        assertEqual(pl.state()["renderer"]["name"], "One + 2")
        assertTrue(pl.state()["playing"])
        assertIn("/media/1.flac", speaker("A").uri)
        assertIn("/media/2.flac", speaker("A").nextUri)
        assertNotIn("SetAVTransportURI", speaker("B").calls)
    }

    @Test fun test_rooms_that_join_or_leave_change_the_name_only() {
        house()
        val pl = playOn("A")
        val starts = speaker("A").calls.count { it == "SetAVTransportURI" }
        speaker("B").leader = "RINCON_B1400"
        pl.pollOnce()
        assertEqual(Pair(pl.state()["renderer"]["name"], pl.state()["playing"]), Pair("One + 1", true))
        assertEqual(speaker("A").calls.count { it == "SetAVTransportURI" }, starts)
    }

    @Test fun test_the_queue_follows_the_music_to_a_new_leader() {
        house()
        val pl = playOn("A")
        home.handOver("RINCON_A1400", "RINCON_B1400")
        speaker("B").rel = 9
        pl.pollOnce()
        assertEqual(Pair(len(pl.queue), pl.transport), Pair(0, "NO_MEDIA_PRESENT"))
        val there = on("A")  // a page that was on the group, and names the speaker that left it
        assertEqual(there.zoneUdn(), "uuid:RINCON_B1400")
        there.pollOnce()
        val s = there.state()
        assertEqual(listOf(s["renderer"]["name"], s["playing"], s["track"]["id"], s["queue_length"], s["position"]), listOf("Kitchen + 1", true, 1, 3, 9))
        assertEqual(renderers.loadSettings()["renderer_udn"], "uuid:RINCON_B1400")
        for (action in listOf("SetAVTransportURI", "Play", "SetNextAVTransportURI", "Stop")) {
            assertNotIn(action, speaker("B").calls, "nothing is sent again")
        }
        assertNotIn("Stop", speaker("A").calls)
        player.choose(PAGE, there, "uuid:RINCON_D1400")  // another room, then the one that left: it is itself again
        player.choose(PAGE, on("D"), "uuid:RINCON_A1400")
        assertEqual(on("A").zoneUdn(), "uuid:RINCON_A1400")
    }

    @Test fun test_the_old_leader_can_stay_as_a_follower() {
        house()
        val pl = playOn("A")
        home.handOver("RINCON_A1400", "RINCON_B1400")
        speaker("A").leader = "RINCON_B1400"
        pl.pollOnce()
        val there = on("A")
        there.pollOnce()
        assertEqual(Triple(there.zoneUdn(), there.state()["playing"], len(there.queue)), Triple("uuid:RINCON_B1400", true, 3))
    }

    @Test fun test_a_pause_is_not_a_new_leader() {
        house()
        val pl = playOn("A")
        pl.pause()
        pl.pollOnce()
        assertEqual(Pair(pl.transport, len(pl.queue)), Pair("PAUSED_PLAYBACK", 3))
    }

    @Test fun test_a_speaker_that_joins_another_group_keeps_its_queue_waiting() {
        house()
        val pl = playOn("D")
        home.join("RINCON_A1400", "RINCON_D1400")
        speaker("E").leader = "RINCON_A1400"
        pl.pollOnce()
        assertEqual(Triple(pl.transport, pl.external, len(pl.queue)), Triple("STOPPED", false, 3))
        assertFalse(player.anythingPlays())
        assertEqual(on("D").zoneUdn(), "uuid:RINCON_A1400")
        speaker("E").leader = "RINCON_D1400"; speaker("D").leader = speaker("E").leader
        speaker("D").transport = "STOPPED"
        pl.pollOnce()
        assertEqual(on("D").resume()["track"]["id"], 1)
    }

    // ── the volume ────────────────────────────────────────

    @Test fun test_the_volume_moves_every_room_and_keeps_their_balance() {
        house()
        speaker("A").volume = 10; speaker("B").volume = 20; speaker("C").volume = 30
        val pl = playOn("A")
        assertEqual(pl.state()["volume"], 20)
        for (level in listOf(30, 0, 40)) {  // dragged through silence
            pl.setVolume(level)
        }
        assertEqual("ABC".map { x -> speaker(x.toString()).volume }, listOf(20, 40, 60))
        assertEqual(pl.state()["volume"], 40)
        assertNotIn("SetVolume", speaker("A").calls)
    }

    @Test fun test_a_room_alone_has_its_own_volume() {
        house()
        val pl = playOn("D")
        pl.setVolume(33)
        assertEqual(Pair(speaker("D").volume, pl.state()["volume"]), Pair(33, 33))
        assertNotIn("SetGroupVolume", speaker("D").calls)
    }

    @Test fun test_the_lowest_limit_of_the_rooms_holds_for_the_group() {
        house()
        renderers.setMaxVolume("uuid:RINCON_B1400", 35)
        val pl = playOn("A")
        assertEqual(pl.setVolume(80)["volume"], 35)
        assertEqual(pl.state()["max_volume"], 35)
    }
}


/** What a speaker that stands for one says of an action: an answer, or an error. */
typealias Said = Map<String, Any?>


/** A ZoneGroupState of (coordinator, [(uid, room, extra attributes)]). */
fun state(vararg groups: Pair<String, List<Triple<String, String, String>>>): String {
    val out = groups.joinToString("") { (leader, members) ->
        "<ZoneGroup Coordinator=\"$leader\">" + members.joinToString("") { (u, room, more) -> "<ZoneGroupMember UUID=\"$u\" ZoneName=\"$room\" $more/>" } + "</ZoneGroup>"
    }
    return "<ZoneGroupState><ZoneGroups>$out</ZoneGroups></ZoneGroupState>"
}


/** A speaker whose calls answer from `answers`: {action: answer or error}; `said` keeps what it was asked. */
fun speaker(uid: String, answers: Said, services: List<String> = listOf(sonos.ZGT)): Speaker {
    return Speaker(uid, answers, services)
}


class Speaker(uid: String, val answers: Said, services: List<String>) :
    Device("http://192.168.1.2:1400/d.xml", "uuid:$uid", uid, "Sonos", "One", "", services.associate { t -> t to Service(t, "", "") }.toMutableMap()) {
    val said = mutableListOf<Pair<String, Map<String, Any?>>>()

    override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
        said.add(Pair(action, args.toMap()))
        val answer = answers.getValue(action)
        if (answer is Exception) {
            throw answer
        }
        return (answer as Map<String, String>).toMutableMap()
    }
}


/** server/sonos.py without a home: what a speaker says is given. */
class GroupsAloneTest : TestCase() {
    override fun setUp() {
        for (name in listOf("_groups", "_read_at", "_not_before", "_snapshot_at")) {
            val p = patcher(sonos, camel(name), sharedMap<String, Any?>())
            p.start()
            addCleanup { p.stop() }
        }
    }

    fun read(text: String, vararg devices: Device): Pair<Speaker, List<String>> {
        val dev = speaker("A", mapOf("GetZoneGroupState" to mapOf("ZoneGroupState" to text)))
        return Pair(dev, sonos.refresh(listOf(dev, *devices), now = true))
    }

    @Test fun test_what_is_no_speaker_or_has_no_leader_is_left_out() {
        val groups = sonos.parse(
            "<S><ZoneGroup Coordinator=\"A\"><ZoneGroupMember UUID=\"A\" ZoneName=\"One\"/><ZoneGroupMember ZoneName=\"No number\"/>" +
            "<Other UUID=\"Z\"/></ZoneGroup><ZoneGroup Coordinator=\"B\"><ZoneGroupMember UUID=\"C\" ZoneName=\"Two\"/></ZoneGroup></S>",
        )
        assertEqual(groups.map { g -> Triple(g.leader, g.speakers, g.rooms) }, listOf(Triple("uuid:A", setOf("uuid:A"), listOf(Pair("uuid:A", "One")))))
        assertEqual(sonos.Group("uuid:x", listOf(), setOf(), "").name, "")
    }

    @Test fun test_a_leader_is_fetched_from_the_home_network_only() {
        for ((location, fetched) in listOf(
            Pair("http://192.168.1.7:1400/d.xml", true),
            Pair("http://8.8.8.8:1400/d.xml", false),
            Pair("https://192.168.1.7/d.xml", false),
            Pair("http://example.invalid/d.xml", false),
            Pair("http://[1/d.xml", false),
            Pair("", false),
        )) {
            sonos._groups.clear()
            subTest("location" to location) {
                val (_, more) = read(state(Pair("B", listOf(Triple("B", "Bath", "Location=\"$location\""), Triple("A", "Attic", "")))))
                assertEqual(more, if (fetched) listOf(location) else listOf<Any?>())
            }
        }
    }

    @Test fun test_a_speaker_that_says_nothing_of_itself_is_not_asked_at_once_again() {
        val dev = speaker("A", mapOf("GetZoneGroupState" to mapOf<String, String>()))
        patch(sonos, "MAX_AGE", 3600.0) {
            sonos.refresh(listOf(dev))
            sonos.refresh(listOf(dev))
        }
        assertEqual(len(dev.said), 1)
    }

    @Test fun test_how_long_a_speaker_that_did_not_answer_is_left_alone() {
        for ((code, hold) in listOf(Pair("501", sonos.REFUSED_HOLD), Pair("", sonos.SILENT_HOLD))) {
            sonos._notBefore.clear()
            val dev = speaker("A", mapOf("GetZoneGroupState" to UpnpError("no", code)))
            subTest("code" to code) { patch(time, "time", { 1000.0 }) {
                sonos.refresh(listOf(dev))
                assertEqual(sonos._notBefore.getValue("uuid:A"), 1000.0 + hold)
            } }
        }
    }

    @Test fun test_one_speaker_of_a_system_answers_for_all() {
        val answers = mapOf("GetZoneGroupState" to mapOf("ZoneGroupState" to state(Pair("A", listOf(Triple("A", "One", ""), Triple("B", "Two", ""))))))
        val a = speaker("A", answers); val b = speaker("B", answers)
        sonos.refresh(listOf(a, b))
        assertEqual(Pair(len(a.said), len(b.said)), Pair(1, 0))
        assertEqual(Pair(a.name, b.name), Pair("One + 1", "Two"))
    }

    @Test fun test_a_speaker_that_left_its_system_is_forgotten() {
        read(state(Pair("A", listOf(Triple("A", "One", ""), Triple("B", "Two", ""))), Pair("X", listOf(Triple("X", "Gone", "")))))
        sonos._readAt.clear()
        read(state(Pair("A", listOf(Triple("A", "One", "")))))
        assertIsNone(sonos.group("uuid:B"), "it was in a group with one that is still told of")
        assertIsNotNone(sonos.group("uuid:X"), "another system, of which nothing new is said")
    }

    @Test fun test_rooms_and_volume_limits_of_a_group() {
        read(state(Pair("A", listOf(Triple("A", "One", ""), Triple("B", "Two", ""))), Pair("C", listOf(Triple("C", "Bridge", "Invisible=\"1\"")))))
        assertEqual(Triple(sonos.roomNames("uuid:A"), sonos.roomNames("uuid:B"), sonos.roomNames("uuid:x")), Triple(listOf("One", "Two"), listOf<Any?>(), listOf<Any?>()))
        assertEqual(Pair(sonos.roomUdns("uuid:A"), sonos.roomUdns("uuid:B")), Pair(listOf("uuid:A", "uuid:B"), listOf("uuid:B")))
        assertEqual(Triple(sonos.leader("uuid:B"), sonos.follows("uuid:B"), sonos.follows("uuid:A")), Triple("uuid:A", true, false))
        assertEqual(Triple(sonos.unseen("uuid:C"), sonos.unseen("uuid:A"), sonos.unseen("uuid:x")), Triple(true, false, false))
    }

    fun groupSpeaker(vararg answers: Pair<String, Any?>): Speaker {
        read(state(Pair("A", listOf(Triple("A", "One", ""), Triple("B", "Two", "")))))
        return speaker("A", mapOf(*answers), services = listOf(sonos.ZGT, sonos.GRC))
    }

    @Test fun test_a_volume_that_is_not_told() {
        for (answer in listOf(UpnpError("no"), mapOf<String, String>(), mapOf("CurrentVolume" to "loud"))) {
            subTest("answer" to repr(answer)) {
                assertIsNone(sonos.volume(groupSpeaker("GetGroupVolume" to answer)))
            }
        }
    }

    @Test fun test_the_balance_is_read_again_only_now_and_then_and_never_at_silence() {
        var dev = groupSpeaker("GetGroupVolume" to mapOf("CurrentVolume" to "0"), "SnapshotGroupVolume" to mapOf<String, String>())
        assertEqual(sonos.volume(dev), 0)
        assertEqual(dev.said.map { (a, _) -> a }, listOf("GetGroupVolume"))
        dev = groupSpeaker("GetGroupVolume" to mapOf("CurrentVolume" to "30"), "SnapshotGroupVolume" to mapOf<String, String>())
        assertEqual(Pair(sonos.volume(dev), sonos.volume(dev)), Pair(30, 30))
        assertEqual(dev.said.count { (a, _) -> a == "SnapshotGroupVolume" }, 1)
    }

    @Test fun test_a_volume_out_of_range_is_kept_within() {
        val dev = groupSpeaker("SetGroupVolume" to mapOf<String, String>(), "SnapshotGroupVolume" to mapOf<String, String>())
        assertTrue(sonos.setVolume(dev, 140))
        assertTrue(sonos.setVolume(dev, -3))
        assertEqual(dev.said.filter { (n, _) -> n == "SetGroupVolume" }.map { (_, a) -> a["DesiredVolume"] }, listOf(100, 0))
    }

    @Test fun test_no_group_no_group_volume() {
        val alone = speaker("Z", mapOf(), services = listOf(sonos.ZGT, sonos.GRC))
        val other = speaker("Y", mapOf(), services = listOf())
        for (dev in listOf(alone, other)) {
            assertIsNone(sonos.volume(dev))
            assertFalse(sonos.setVolume(dev, 10))
        }
        assertEqual(sonos.refresh(listOf(other)), listOf<Any?>())
        assertEqual(other.said, listOf<Any?>())
    }
}
