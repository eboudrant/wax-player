/** Certified models: the list that ships (server/devices.json), what the page gets (server/certified.py), and the tool that brings the list
 * from the reports' repository (tools/device_list.py). */
package test_certified

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device.Device
import test_devicereport.tested
import testing.*

fun device(maker: String = "Fernhill Audio", model: String = "Stream 2", udn: String = "uuid:1", name: String = "Den"): Device {
    return Device(location = "", udn = udn, name = name, manufacturer = maker, model = model, deviceType = "")
}


/** A model as devices.json has it (tools/device_reports.py's `model`, of one report, without the reports). */
fun listed(): Dict {
    val last = devicereport.make(tested())
    return dictOf(
        "key" to "fernhill-audio/stream-2", "maker" to last["maker"], "model" to last["model"], "status" to "certified", "people" to 1,
        "firmware" to mutableListOf(last["firmware"]), "not_ok" to dictOf(),
    )
}


class ListTest : TestCase() {
    @Test fun test_the_list_that_ships_is_good() {
        assertEqual(certified.problems(json.loads(certified.LIST.readText())), listOf<Any?>())
    }

    @Test fun test_a_bad_list_is_said() {
        val good = listed()
        assertEqual(certified.problems(dictOf("devices" to mutableListOf(good))), listOf<Any?>())
        assertEqual(certified.problems(dictOf("devices" to mutableListOf(dictOf(*good.pairs, "key" to "fernhill-audio/stream-2/17")))), listOf<Any?>(), "split by model number")
        for (change in listOf(
            dictOf("key" to "x/y"),
            dictOf("key" to "fernhill-audio/stream-20"),
            dictOf("status" to "gold"),
            dictOf("people" to 0),
            dictOf("model" to "<b>"),
            dictOf("not_ok" to dictOf("flac" to "x")),
            dictOf("more" to 1),
        )) {
            subTest("change" to change) {
                assertTrue(certified.problems(dictOf("devices" to mutableListOf(dictOf(*good.pairs, *change.pairs)))))
            }
        }
        assertTrue(certified.problems(dictOf("devices" to mutableListOf(good, good))))
        assertTrue(certified.problems(listOf<Any?>()))
    }
}


class PageTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val models = mapOf<Any?, Dict>("fernhill-audio/stream-2" to listed())
        for (p in listOf(patcher(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), patcher(certified, "_models", Cached0<Map<Any?, Dict>>(1) { models }))) {
            p.start()
            addCleanup { p.stop() }
        }
    }

    @Test fun test_a_model_however_it_is_written() {
        val got = certified.of(device("FERNHILL AUDIO", "Stream-2 (Den)"))!!
        assertEqual(Triple(got["status"], got["people"], got["url"]), Triple("certified", 1, "https://github.com/eboudrant/wax-player-certified"))
        assertIsNone(certified.of(device(model = "Stream 3")))
        assertIsNone(certified.of(device(udn = "browser:1")))
    }

    @Test fun test_the_offer_once_and_only_where_it_makes_sense() {
        val other = device(model = "Stream 3", udn = "uuid:2")
        assertFalse(certified.ask(device()), "certified already")
        assertFalse(certified.ask(device(model = "Stream 3", udn = "browser:1")))
        assertTrue(certified.ask(other))
        patch(devicetest, "last", returnValue = dictOf("verdict" to "pass")) {
            assertFalse(certified.ask(other), "tested here")
        }
        certified.closeAsk(other.udn)
        certified.closeAsk(other.udn)
        assertFalse(certified.ask(other))
        assertEqual(renderers.loadSettings()["devicetest_closed"], listOf("uuid:2"))
    }
}


/** What the tests and tools/device_list.py refuse in a list. */
class ListProblemsTest : TestCase() {
    fun problems(vararg change: Pair<String, Any?>): List<String> {
        return certified.problems(dictOf("devices" to mutableListOf(dictOf(*listed().pairs, *change))))
    }

    @Test fun test_what_is_no_list_at_all() {
        for (bad in listOf(null, listOf<Any?>(), dictOf(), dictOf("devices" to dictOf()))) {
            assertEqual(certified.problems(bad), listOf("not {\"devices\": [...]}"), bad)
        }
    }

    @Test fun test_each_fault_of_a_device_is_named() {
        assertEqual(problems(), listOf<Any?>())
        assertTrue(certified.problems(dictOf("devices" to mutableListOf("x")))[0].startsWith("not the fields of a device"))
        assertTrue(certified.problems(dictOf("devices" to mutableListOf(dictOf(*listed().pairs, "extra" to 1))))[0].startsWith("not the fields of a device"))
        val key = listed()["key"]
        assertEqual(problems("maker" to 5), listOf("${s(key)}: not plain words"))
        assertEqual(problems("firmware" to listOf("<b>")), listOf("${s(key)}: not plain words"))
        assertEqual(problems("key" to "other/thing"), listOf("other/thing: not the key of Fernhill Audio Stream 2"))
        assertEqual(problems("status" to "great"), listOf("${s(key)}: status or people"))
        assertEqual(problems("people" to 0), listOf("${s(key)}: status or people"))
        assertEqual(problems("people" to "3"), listOf("${s(key)}: status or people"))
        assertEqual(problems("not_ok" to dictOf("no such step" to "nope")), listOf("${s(key)}: steps"))
        assertEqual(certified.problems(dictOf("devices" to mutableListOf(listed(), listed()))), listOf("${s(key)}: twice"))
    }
}


class ListFileTest : TestCase() {
    @Test fun test_a_list_that_cannot_be_read_certifies_nothing() {
        certified._models.cacheClear()
        addCleanup { certified._models.cacheClear() }
        val out = io.StringIO()
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val bad = Path(tmp) / "devices.json"
            bad.writeText("{\"devices\": [{}]}")
            patch(certified, "LIST", bad) { redirectStdout(out) {
                assertEqual(certified._models(), dictOf())
                assertIsNone(certified.of(device()))
            } }
        }
        assertIn("could not be read", out.getvalue())
    }
}
