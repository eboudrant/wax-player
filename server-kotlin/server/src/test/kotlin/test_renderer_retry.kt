/** The saved renderer is asked for until it answers: it can be off, or the network not up yet, when the server starts. */
package test_renderer_retry

import base.*
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device
import server.upnp.ssdp
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.Service
import server.upnp.device.UpnpError
import testing.*

val UDN = "uuid:saved"; val LOCATION = "http://127.0.0.1:8050/saved/description.xml"


fun _device(udn: String = UDN, location: String = LOCATION, services: List<String> = listOf(AVT)): Device {
    return Device(location, udn, "Amp", "Maker", "Model", "MediaRenderer", services.associateWith { s -> Service(s, "http://127.0.0.1/c", "http://127.0.0.1/e") }.toMutableMap())
}


class RendererRetryTest : TestCase() {
    var slept: Double = 0.0
    var clock: Double = 0.0
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        slept = 0.0
        clock = 1000.0
        for (p in listOf(patcher(
            renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), patcher(
            renderers, "_devices", mutableMapOf<String, Device>()), patcher(
            renderers, "_seenAt", mutableMapOf<String, Double>()), patcher(
            renderers, "_rejected", mutableMapOf<String, Double>()), patcher(config, "RENDERER_FILTER",
            ""), patcher(time, "time",
            { clock }),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        renderers.saveSettings("renderer_udn" to UDN, "renderer_location" to LOCATION)
    }

    fun sleep(seconds: Double) {
        slept += seconds
        clock += seconds
        assertLess(slept, 20000, "still looking")
    }

    @Test fun test_a_saved_device_that_does_not_answer_at_the_start_is_found_later() {
        val answers = mutableListOf(OSError("No route to host"), UpnpError("timed out"), _device())
        patch(device, "load", sideEffect = answers) { load -> patch(renderers, "search") { search ->
            renderers.addLocation(LOCATION, force = true)  // the search at the start
            assertIsNone(renderers.get(UDN))
            renderers.keepLooking(::sleep)
            assertIsNotNone(renderers.get(UDN))
            assertEqual(load.callCount, 3)
            assertEqual(slept, 2 * renderers.RETRY_SECONDS)
            search.assertNotCalled()  // its address was enough
        } }
    }

    @Test fun test_a_new_address_is_found_by_searches_further_and_further_apart() {
        val at = mutableListOf<Any?>()

        fun search(sweep: Boolean) {
            at.add(slept)
            if (len(at) == 3) {
                renderers._devices[UDN] = _device(location = "http://127.0.0.2:8050/saved/description.xml")
            }
        }

        patch(device, "load", sideEffect = OSError("unreachable")) { patch(renderers, "search", ::search) {
            renderers.keepLooking(::sleep)
        } }
        assertEqual(at, listOf(300, 900, 2100))
    }

    /** The search asks every address of the network the same question; a lamp or a printer may answer anything. */
    @Test fun test_something_else_that_answers_does_not_end_the_search() {
        val odd = mutableListOf(b("[]"), b("\u0022ok\u0022"), b("1"), b("null"), b("{\u0022data\u0022: null}"), b("{\u0022data\u0022: []}"), b("{\u0022data\u0022: {}}"), b("{\u0022data\u0022: {\u0022udn\u0022: 5}}"), b("<html>"), b("\u00ff"))
        val answers = odd.mapIndexed { n, a -> "http://10.0.0.${n + 10}/smoip/system/info" to a }.toMap().toMutableMap()
        answers["http://10.0.0.99/smoip/system/info"] = b("{\u0022data\u0022: {\u0022udn\u0022: \u0022uuid:saved\u0022}}")

        fun httpGet(url: String, timeout: Double): ByteArray {
            if (url !in answers) {
                throw OSError("nobody there")
            }
            return answers[url]!!
        }

        patch(
            device, "httpGet", ::httpGet) { patch(ssdp, "lanIps", returnValue =
            listOf("10.0.0.2")) { patch(ssdp, "msearch", returnValue = mutableSetOf<String>()) { patch(
            device, "load", sideEffect = { location: Any? -> if (".99:" in (location as String)) _device(location = location) else fail(location) }) {
            renderers.saveSettings("renderer_location" to "")
            renderers.search()
        } } } }
        assertEqual(renderers.get(UDN)!!.location, "http://10.0.0.99:8050/uuid%3Asaved/description.xml")
    }

    /** After an update from a browser as the device of everybody: found by a search, and its place is kept for the next start. */
    @Test fun test_only_its_number_is_known() {
        renderers.saveSettings("renderer_location" to "")
        val searched = mutableListOf<Any?>()

        fun search(sweep: Boolean) {
            searched.add(sweep)
            if (len(searched) == 2) {
                renderers._devices[UDN] = _device()
            }
        }

        patch(renderers, "search", ::search) { patch(device, "load") { load ->
            renderers.keepLooking(::sleep)
            load.assertNotCalled()
        } }
        assertEqual(Pair(searched, renderers.loadSettings()["renderer_location"]), Pair(listOf(true, true), LOCATION))
    }

    @Test fun test_nothing_to_look_for() {
        patch(device, "load") { load ->
            renderers._devices[UDN] = _device()
            renderers.keepLooking(::sleep)  // already found
            renderers._devices.clear()
            renderers.saveSettings("renderer_udn" to "browser:1")  // a page, not a device on the network
            renderers.keepLooking(::sleep)
            renderers.saveSettings("renderer_udn" to "")
            renderers.keepLooking(::sleep)
            load.assertNotCalled()
        }
        assertEqual(slept, 0)
    }

    @Test fun test_another_device_chosen_meanwhile_ends_it() {
        fun sleep(seconds: Double) {
            this.sleep(seconds)
            renderers._devices["uuid:other"] = _device("uuid:other", "http://127.0.0.3/d.xml")
            renderers.saveSettings("renderer_udn" to "uuid:other", "renderer_location" to "http://127.0.0.3/d.xml")
        }

        patch(device, "load", sideEffect = OSError("unreachable")) {
            renderers.keepLooking(::sleep)
        }
        assertEqual(slept, renderers.RETRY_SECONDS)
    }

    @Test fun test_a_device_that_announces_itself_after_a_failure_is_not_ignored() {
        val there = "http://192.168.1.5:8050/description.xml"
        patch(device, "load", sideEffect = listOf(OSError("unreachable"), _device())) {
            renderers._onNotify(there, "upnp:rootdevice")
            renderers._onNotify(there, "upnp:rootdevice")  // the same burst of announcements: not asked again at once
            assertIsNone(renderers.get(UDN))
            clock += 11.0
            renderers._onNotify(there, "upnp:rootdevice")
        }
        assertIsNotNone(renderers.get(UDN))
    }

    @Test fun test_only_an_address_at_home_is_asked() {
        val good = listOf("http://192.168.1.5:8050/d.xml", "http://10.0.0.7/d", "http://172.20.1.1:80/x", "http://169.254.3.4/x", "http://[fd00::5]:80/x")
        val bad = listOf("http://127.0.0.1:8780/x", "http://localhost/x", "http://[::1]/x", "http://0.0.0.0/x", "http://8.8.8.8/x", "http://player.example.com/x", "http://nas.local/x",
            "http://2130706433/x", "https://192.168.1.5/x", "file:///etc/hosts", "http://[bad/x", "http://[::ffff:127.0.0.1]/x",
            "http://224.0.0.1/x", "", "http://", "http://192.168.1.5:99999/x", "http://192.168.1.5:abc/x",
            "http://192.168.1.5:0/x", "http://x@192.168.1.9/", "http://192.168.1.5/a b", "http://192.168.1.5/\n", " http://192.168.1.5/")
        patch(device, "load", sideEffect = OSError("off")) { load ->
            for (location in good + bad) {
                renderers._onNotify(location, "upnp:rootdevice")
            }
            assertEqual(load.callArgsList.map { c -> c.args[0] }, good)
            load.resetMock()
            patch(ssdp, "lanIps", returnValue = listOf("192.168.1.2")) { patch(ssdp, "msearch", sideEffect = { (good + bad).toMutableSet() }) { patch(renderers, "streammagicLocation", returnValue = null) {
                renderers.search(sweep = false)
            } } }
            assertEqual(load.callArgsList.map { c -> c.args[0] }.toSet(), (good + LOCATION).toSet(), "the saved one is the owner's, wherever it is")
        }
    }

    @Test fun test_a_player_on_this_very_machine_is_found() {
        val mine = ssdp.localIpTowards()
        if (ipaddress.ipAddress(mine).isLoopback) {
            skipTest("this machine has no network")
        }
        patch(device, "load", returnValue = _device(location = "http://$mine:49152/d.xml")) {
            renderers._onNotify("http://$mine:49152/d.xml", "upnp:rootdevice")
        }
        assertIsNotNone(renderers.get(UDN))
    }

    @Test fun test_what_was_refused_is_not_kept_for_ever() {
        patch(device, "load", sideEffect = OSError("off")) { patch(renderers, "MOST_REJECTED", 20) {
            for (n in 0 until 60) {
                renderers._onNotify("http://192.168.1.5/$n", "upnp:rootdevice")
            }
            assertEqual(renderers._rejected.keys.toList(), (40 until 60).map { n -> "http://192.168.1.5/$n" }, "the newest ones")
            clock += 10_000
            renderers._onNotify("http://192.168.1.5/new", "upnp:rootdevice")
            assertEqual(renderers._rejected.keys.toList(), listOf("http://192.168.1.5/new"))
        } }
    }

    @Test fun test_a_player_that_sends_its_commands_elsewhere_is_said_once() {
        val there = "http://192.168.1.5/d.xml"
        val said = io.StringIO()
        patch(device, "load", sideEffect = device.Elsewhere("its description names another address for its commands")) { redirectStdout(said) {
            for (_ in 0 until 3) {
                renderers._onNotify(there, "upnp:rootdevice")
            }
        } }
        assertEqual(len(said.getvalue().splitlines()), 1)
        assertIn("another address", said.getvalue())
    }

    @Test fun test_something_that_is_not_a_renderer_is_left_alone_for_a_while() {
        patch(device, "load", returnValue = _device(services = listOf())) { load ->
            renderers.addLocation(LOCATION)
            clock += 60.0
            renderers.addLocation(LOCATION)
            assertEqual(load.callCount, 1)
        }
    }
}
