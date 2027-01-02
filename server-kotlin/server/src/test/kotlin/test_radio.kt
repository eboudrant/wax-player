/** Not in Python. The radio stations of the house (server/radio.kt). All stations are invented. */
package test_radio

import base.*
import org.junit.Test
import server.*
import testing.*


class StationsTest : TestCase() {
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

    @Test fun test_looked_at_added_renamed_removed() {
        val found = radio.look("  https://radio.example/live.aac ")
        assertEqual(listOf(found["name"], found["codec"], found.int("kbps"), found["away"], found["known"]), listOf("Radio Example", "aac", 192, true, false))
        assertNotIn("address", found)
        val all = radio.add(found["found"], "  Example\n at night ").list<Dict>("stations")
        assertEqual(all.map { s -> listOf(s["name"], s["address"]) }, listOf(listOf("Example at night", "https://radio.example/live.aac")))
        refused(410) { radio.add(found["found"], "Twice") }  // the word is used up
        val id = all[0].long("id")
        assertEqual(radio.rename(id, "Radio Example").list<Dict>("stations")[0]["name"], "Radio Example")
        assertRaises<KeyError> { radio.rename(id + 1, "Nobody") }
        assertEqual(radio.remove(id)["stations"], listOf<Any?>())
        assertEqual(radio.remove(id)["stations"], listOf<Any?>())  // no error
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
        for (block in listOf<() -> Any?>({ radio.station(id) }, { radio.look("https://radio.example/live.aac") }, { radio.add(word, "x") }, { radio.rename(id, "x") }, { radio.remove(id) })) {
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
