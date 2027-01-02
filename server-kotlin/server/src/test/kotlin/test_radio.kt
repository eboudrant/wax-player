/** Not in Python. The radio stations of the house (server/radio.kt). All stations are invented. */
package test_radio

import base.*
import org.junit.Test
import server.*
import server.upnp.device.UpnpError
import test_player_logic.ScriptedRenderer
import testing.*


open class Stations : TestCase() {
    var sends: MutableMap<String, radiorelay.Found> = mutableMapOf()
    var asked = 0

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        for (p in listOf(patcher(config, "DATA_DIR", root), patcher(renderers, "SETTINGS_FILE", root / "settings.json"), patcher(config, "METADATA_ONLINE", true))) {
            p.start()
            addCleanup { p.stop() }
        }
        database.connect(root / "library.db", root / "user.db")
        addCleanup {
            database.conn().close()
            database._conn = null
        }
        val own = radio._ask
        radio._ask = { address -> asked += 1; sends[address] ?: throw radiorelay.Failed("nothing") }
        addCleanup { radio._ask = own }
        radio._tried.clear(); radio._found.clear()
        sends["https://radio.example/live.aac"] = radiorelay.Found("https://radio.example/live.aac", "Radio Example", radiosound.Sound("audio/aac", 0, 192))
        sends["https://radio.example/key?token=abc"] = radiorelay.Found("https://radio.example/key?token=abc", "", radiosound.Sound("audio/mpeg", 0, 128))
        radio.turnOn(true)
    }

    fun refused(status: Int, block: () -> Any?) {
        assertEqual(assertRaises<radio.RadioError> { block() }.status, status)
    }

    fun added(address: String = "https://radio.example/live.aac", name: String = "Radio Example"): Long {
        radio.add(radio.look(address)["found"], name)
        return database.query("SELECT id FROM u.radio_stations WHERE address = ?", address)[0].long("id")
    }

}


class StationsTest : Stations() {
    @Test fun test_looked_at_added_renamed_removed() {
        val found = radio.look("  https://radio.example/live.aac ")
        assertEqual(listOf(found["name"], found["codec"], found.int("kbps"), found["away"], found["known"]), listOf("Radio Example", "aac", 192, true, false))
        assertNotIn("address", found)
        val all = radio.add(found["found"], "  Example\n at night ").list<Dict>("stations")
        assertEqual(all.map { s -> listOf(s["name"], s["address"]) }, listOf(listOf("Example at night", "https://radio.example/live.aac")))
        refused(410) { radio.add(found["found"], "Twice") }  // the word is used up
        val id = all[0].long("id")
        assertEqual(radio.edit(id, "Radio Example").list<Dict>("stations")[0]["name"], "Radio Example")
        assertRaises<KeyError> { radio.edit(id + 1, "Nobody") }
        assertEqual(radio.remove(id)["stations"], listOf<Any?>())
        assertEqual(radio.remove(id)["stations"], listOf<Any?>())  // no error
    }

    @Test fun test_edited_it_has_another_address_and_keeps_its_image() {
        val id = added()
        sends["https://radio.example/new.mp3"] = radiorelay.Found("https://radio.example/new.mp3", "", radiosound.Sound("audio/mpeg", 0, 320))
        database.lock().hold { database.conn().execute("UPDATE u.radio_stations SET art_hash = 'abc' WHERE id = ?", id); database.conn().commit() }
        val now = radio.edit(id, "Radio Example", radio.look("https://radio.example/new.mp3")["found"]).list<Dict>("stations")[0]
        assertEqual(listOf(now.long("id"), now["address"], now["codec"], now.int("kbps"), now["art_hash"]), listOf(id, "https://radio.example/new.mp3", "mp3", 320, "abc"))
        assertEqual(radio.edit(id, "Radio Example", image = false).list<Dict>("stations")[0]["art_hash"], "")
        added("https://radio.example/key?token=abc", "Another")
        refused(409) { radio.edit(id, "Radio Example", radio.look("https://radio.example/key?token=abc")["found"]) }
        refused(410) { radio.edit(id, "Radio Example", "never said") }
        assertRaises<covers.CoverError> { radio.image(id, "image/gif", b("GIF89a")) }
        assertRaises<KeyError> { radio.image(id + 9, "image/png", b("")) }
    }

    @Test fun test_the_address_is_told_to_whoever_may_change_it_only() {
        added(); added("https://radio.example/key?token=abc", "With a key")
        val plain = radio.listing().list<Dict>("stations")
        assertTrue(plain.all { s -> "address" !in s })
        assertEqual(plain.map { s -> listOf(s["name"], s["away"]) }, listOf(listOf("Radio Example", true), listOf("With a key", false)))
        assertEqual(radio.listing(all = true).list<Dict>("stations").map { s -> s["address"] }, listOf("https://radio.example/live.aac", "https://radio.example/key?token=abc"))
    }

    @Test fun test_what_cannot_be_added() {
        added()
        refused(409) { radio.add(radio.look("https://radio.example/live.aac")["found"], "Again") }
        assertEqual(radio.look("https://radio.example/live.aac")["known"], true)
        refused(502) { radio.look("https://radio.example/silent") }
        refused(400) { radio.look("") }
        refused(400) { radio.look(null) }
        refused(410) { radio.add("never said", "Made up") }
        refused(410) { radio.add(null, "Made up") }
        val word = radio.look("https://radio.example/key?token=abc")["found"]
        for (bad in listOf("", "   ", null, 5, "x".repeat(101))) {
            refused(400) { radio.add(word, bad) }
        }
        radio.add(word, "Good")  // the word was not to blame
    }

    @Test fun test_ten_tries_a_minute() {
        for (n in 0 until radio.TRIES) radio.look("https://radio.example/live.aac")
        refused(429) { radio.look("https://radio.example/live.aac") }
        assertEqual(asked, radio.TRIES)
    }

    @Test fun test_off_there_is_nothing_of_it_and_on_again_all_is_there() {
        val id = added()
        val word = radio.look("https://radio.example/key?token=abc")["found"]
        assertEqual(radio.station(id)["name"], "Radio Example")
        assertIn("radio", hello.answer().list<String>("can"))
        radio.turnOn(false)
        assertNotIn("radio", hello.answer().list<String>("can"))
        for (block in listOf<() -> Any?>({ radio.station(id) }, { radio.look("https://radio.example/live.aac") }, { radio.add(word, "x") }, { radio.edit(id, "x") }, { radio.remove(id) })) {
            assertRaises<KeyError> { block() }
        }
        radio.turnOn(true)
        assertEqual(radio.station(id)["name"], "Radio Example")
        refused(410) { radio.add(word, "x") }  // what waited went with it
    }

    @Test fun test_its_numbers_are_nobody_elses() {
        assertFalse(radio.isOne(1)); assertTrue(radio.isOne(radio.NUMBERS + 1)); assertFalse(radio.isOne(podcasts.NUMBERS))
        assertFalse(podcasts.isOne(radio.NUMBERS + 1))
    }
}


/** A scripted device that plays a station: the queue waits beside it. */
class PlayedTest : Stations() {
    lateinit var dev: ScriptedRenderer
    lateinit var pl: player.Player
    var on = 0L

    override fun setUp() {
        super.setUp()
        dev = ScriptedRenderer()
        streammagic._known[dev.udn] = false
        for (p in listOf(patcher(config, "PUBLIC_HOST", "127.0.0.1"), patcher(player, "POLL_SECONDS", 3600.0), patcher(player, "_zones", sharedMap<String, player.Player>()))) {
            p.start()
            addCleanup { p.stop() }
        }
        player._actionCache[dev.udn] = mutableSetOf("SetAVTransportURI", "Play", "SetNextAVTransportURI")
        val c = database.conn()
        c.execute("INSERT INTO albums (id, key, title, artist, folder) VALUES (1, 'A\u001fa', 'Album', 'Artist', 'A')")
        for (n in listOf(1, 2)) {
            c.execute("INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id) VALUES (?, ?, 'A', 0, 0, ?, 'Artist', 'Album', ?, 200, 1)", n, "A/0$n.flac", "Song $n", n)
        }
        c.commit()
        pl = player.Player(poll = false, udn = dev.udn)
        pl.device = dev
        player._zones[dev.udn] = pl
        on = added()
    }

    fun poll(transport: String? = null): Dict {
        if (transport != null) dev.transport = transport
        pl._poll()
        return pl.state()
    }

    /** The start was long ago: what the device says counts. */
    fun settled() {
        pl.lock.hold { pl._startedAt -= 60; pl._switchedAt -= 60 }
    }

    @Test fun test_it_plays_and_the_queue_waits() {
        pl.playTracks(listOf(1L, 2L))
        dev.rel = 50; dev.dur = 200
        poll("PLAYING")
        val s = pl.playStation(on)
        assertTrue(dev.uri.endsWith("/media/${radio.NUMBERS + on}.aac"), dev.uri)
        assertEqual(listOf(s["playing"], s["external"], s["track"], s.dict("now")["title"], s.dict("now")["source"], s["has_next"], s["has_previous"]), listOf(true, true, null, "Radio Example", "Radio", false, false))
        assertEqual(s.dict("station")["name"], "Radio Example")
        assertEqual(s.int("queue_length"), 2)
        settled()
        dev.rel = 900; dev.dur = 0
        val later = poll("PLAYING")
        assertEqual(listOf(later["playing"], later.dict("station")["name"], later.num("position")), listOf(true, "Radio Example", 0.0))
        assertTrue(player.playsStation(on)); assertTrue(player.anythingPlays())
        dev.calls.clear()
        pl.next(); pl.previous()
        assertNotIn("SetAVTransportURI", dev.calls)  // it knows neither
    }

    @Test fun test_pause_is_stop_and_play_goes_on_with_the_queue() {
        pl.playTracks(listOf(1L, 2L))
        dev.rel = 50; dev.dur = 200
        poll("PLAYING")
        pl.playStation(on)
        settled(); poll("PLAYING")
        val s = pl.pause()
        assertIn("Stop", dev.calls); assertNotIn("Pause", dev.calls)
        assertEqual(listOf(s["playing"], s["external"], "station" in s, s.dict("track").int("id")), listOf(false, false, false, 1))
        assertFalse(player.playsStation(on))
        pl.resume()
        assertTrue("/media/1.flac" in dev.uri, dev.uri)
    }

    @Test fun test_stopped_on_the_device_it_is_over_and_nothing_begins_by_itself() {
        pl.playTracks(listOf(1L, 2L))
        poll("PLAYING")
        pl.playStation(on)
        settled(); poll("PLAYING")
        dev.calls.clear()
        val s = poll("STOPPED")
        assertEqual(listOf(s["playing"], "station" in s, s.int("index")), listOf(false, false, 0))
        poll("STOPPED")
        assertNotIn("SetAVTransportURI", dev.calls); assertNotIn("Play", dev.calls)
    }

    @Test fun test_an_album_ends_it_and_a_refusal_leaves_what_was() {
        pl.playStation(on)
        val s = pl.playAlbum(1)
        assertEqual(listOf("station" in s, s["external"]), listOf(false, false))
        assertFalse(player.playsStation(on))
        val real = dev.call
        dev.call = { type, action, args -> if (action == "SetAVTransportURI") throw UpnpError("no") else real(type, action, args) }
        assertRaises<UpnpError> { pl.playStation(on) }
        assertFalse(player.playsStation(on))
        assertRaises<KeyError> { pl.playStation(on + 7) }
    }

    @Test fun test_taken_away_or_turned_off_it_stops() {
        pl.playStation(on)
        player.stopStation(on)
        assertEqual(dev.transport, "STOPPED")
        pl.playStation(on)
        player.switchRadio(false)
        assertEqual(dev.transport, "STOPPED")
        assertFalse(player.playsStation(on))
        assertRaises<KeyError> { pl.playStation(on) }
    }
}
