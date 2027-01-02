/** UPnP helpers: time formats, DIDL-Lite escaping, XML safety, SOAP faults, SSDP headers, renderer filter. */
package test_upnp

import base.*
import base.xml.etree.ElementTree as ET
import org.junit.Test
import server.*
import server.upnp.*
import server.upnp.device
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.Service
import server.upnp.device.UpnpError
import server.upnp.didl
import server.upnp.ssdp
import testing.*

class UpnpTest : TestCase() {
    @Test fun test_an_empty_header_has_no_value() {
        val text = "NOTIFY * HTTP/1.1\r\nLOCATION:\r\nNT: upnp:rootdevice  \r\nnts:ssdp:alive\r\n\r\n"
        assertEqual(listOf("location", "nt", "NTS", "usn").map { n -> ssdp._header(text, n) }, listOf("", "upnp:rootdevice", "ssdp:alive", ""))
    }

    @Test fun test_times() {
        assertEqual(device.hms(0.0), "0:00:00")
        assertEqual(device.hms(3725.9), "1:02:05")
        assertEqual(device.hms(float(-5)), "0:00:00")
        assertEqual(device.seconds("0:04:24"), 264)
        assertEqual(device.seconds("0:04:24.500"), 264.5)
        for (junk in listOf("", "NOT_IMPLEMENTED", null)) {
            assertEqual(device.seconds(junk ?: ""), 0)
        }
    }

    @Test fun test_didl_escapes_and_parses() {
        val meta = didl.didl("http://h/media/1.flac?e=2&x=<", "audio/flac", "Rock & \"Roll\" <Live>", "A&B", "Album", "http://h/art/a-800.jpg", 61.0)
        val root = ET.fromstring(meta)
        val ns = mapOf("dc" to "http://purl.org/dc/elements/1.1/", "d" to "urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/")
        assertEqual(root.find(".//dc:title", ns)!!.text, "Rock & \"Roll\" <Live>")
        val res = root.find(".//d:res", ns)!!
        assertEqual(res.text, "http://h/media/1.flac?e=2&x=<")
        assertEqual(res.get("duration"), "0:01:01.000")
    }

    @Test fun test_xml_with_a_dtd_is_refused() {
        assertRaises<UpnpError> {
            device.parseXml(b("<?xml version=\u00221.0\u0022?><!DOCTYPE x [<!ENTITY a \u0022aaaa\u0022>]><x>&a;</x>"))
        }
        assertRaisesRegex<UpnpError>("DTD") {
            device.parseXml(b("<?xml version=\u00221.0\u0022?><!ENTITY a \u0022aaaa\u0022><x>&a;</x>"))
        }
        assertEqual(device.parseXml(b("<x><y>1</y></x>")).find("y")!!.text, "1")
    }

    /** Not OSErrors nor ValueErrors: one such device ended the search for all the others. */
    @Test fun test_a_bad_answer_is_said_as_one() {
        assertRaises<UpnpError> {
            device.parseXml(b("<html><br></html"))
        }
        patch(device, "_open", sideEffect = http.client.BadStatusLine("?")) {
            assertRaises<UpnpError> {
                device.httpGet("http://10.0.0.9/desc.xml")
            }
            val dev = device.Device("http://10.0.0.9/desc.xml", "uuid:x", "X", "", "", "", mutableMapOf(device.AVT to device.Service(device.AVT, "http://10.0.0.9/c", "")))
            assertRaises<UpnpError> {
                dev.call(device.AVT, "Stop", "InstanceID" to 0)
            }
        }
    }

    fun described(control: String, event: String = "/e", base: String = "", service: String = device.AVT): MutableMap<String, Service> {
        val text = (
            "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">${if (base.isNotEmpty()) "<URLBase>$base</URLBase>" else ""}<device><UDN>uuid:x</UDN><serviceList><service>" +
            "<serviceType>$service</serviceType><controlURL>$control</controlURL><eventSubURL>$event</eventSubURL></service></serviceList></device></root>"
        )
        return patch(device, "httpGet", returnValue = text.encode()) {
            device.load("http://10.0.0.9:80/d.xml").services
        }
    }

    @Test fun test_its_commands_stay_at_its_own_address() {
        for ((control, base) in listOf("/c" to "", "http://10.0.0.9:8050/c" to "", "c" to "http://10.0.0.9:1400/x/")) {
            assertTrue(described(control, base = base)[device.AVT]!!.controlUrl.startsWith("http://10.0.0.9"))
        }
        for ((n, how) in listOf(
            { described(control = "http://10.0.0.1/c") },
            { described(control = "//127.0.0.1/c") },
            { described(control = "/c", base = "http://10.0.0.1/") },
            { described(control = "/c", event = "http://10.0.0.1/e") },
        ).withIndex()) {
            subTest(str(n)) { assertRaises<device.Elsewhere> {
                how()
            } }
        }
        assertRaises<UpnpError> {
            described("http://[bad/c")
        }
        assertEqual(described("http://10.0.0.1/c", service = "urn:x:service:Shop:1"), mapOf<Any?, Any?>(), "one we do not need is left out")
    }

    @Test fun test_an_answer_has_an_end_and_leads_nowhere() {
        val says: MutableMap<String, ByteArray> = mutableMapOf()
        val asked: MutableList<String> = sharedList()

        class Player : http.server.BaseHTTPRequestHandler() {
            override fun logMessage(format: String, vararg args: Any?) {
                // nothing
            }

            override fun doGET() {
                asked.add(path)
                rfile.read(int(headers.get("Content-Length") or { 0 }))  // closed with something unread, the answer may be lost on its way
                wfile.write(says[path]!!)
            }

            override fun doPOST() = doGET()
        }

        val server = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), { Player() })
        threading.Thread(target = { server.serveForever(0.02) }, daemon = true).start()
        addCleanup { server.serverClose() }
        addCleanup { server.shutdown() }
        val at = "http://127.0.0.1:${server.serverPort}"
        says["/long"] = b("HTTP/1.0 200 OK\r\n\r\n") + "x".repeat(device.MOST + 1).encode()
        says["/on"] = "HTTP/1.0 302 Found\r\nLocation: $at/there\r\n\r\n".encode()
        says["/there"] = b("")
        val dev = device.Device("$at/d.xml", "uuid:x", "X", "", "", "", mutableMapOf(device.AVT to device.Service(device.AVT, "$at/long", "")))
        assertRaisesRegex<UpnpError>("no end") {
            device.httpGet("$at/long")
        }
        assertRaisesRegex<UpnpError>("no end") {
            dev.call(device.AVT, "Stop")
        }
        assertRaises<urllib.error.HTTPError> {
            device.httpGet("$at/on")
        }
        dev.services[device.AVT]!!.controlUrl = "$at/on"
        assertRaises<UpnpError> {
            dev.call(device.AVT, "Stop")
        }
        assertNotIn("/there", asked)
    }

    @Test fun test_one_bad_device_does_not_hide_the_others() {
        val description = 
            b("<root xmlns=\u0022urn:schemas-upnp-org:device-1-0\u0022><device><UDN>uuid:good</UDN><friendlyName>Good</friendlyName><serviceList><service>") +
            b("<serviceType>") + device.AVT.encode() + b("</serviceType><controlURL>/c</controlURL></service></serviceList></device></root>")
        val answers = mapOf("http://10.0.0.8/d.xml" to b("<html><br></html"), "http://10.0.0.9/d.xml" to description)
        patch(
            device, "httpGet", { url: Any?, _: Any? -> answers.getValue(url as String) }) { patch(ssdp, "msearch",
            sideEffect = { answers.keys.toMutableSet() }) { patch(
            renderers, "loadSettings", sideEffect = { dictOf() }) { patchDict(
            renderers._devices, clear = true) { patchDict(
            renderers._rejected, clear = true) {
            renderers.search(sweep = false)
            assertIn("uuid:good", renderers._devices)
        } } } } }
    }

    /** An Evo that did not answer in time was taken for another brand until the next restart. */
    @Test fun test_a_streamer_that_was_starting_is_asked_again() {
        val dev = device.Device("http://10.0.0.9:8050/desc.xml", "uuid:waking", "Evo", "", "", "", mutableMapOf())
        var now = time.time()
        patchDict(
            streammagic._known, clear = true) { patchDict(
            streammagic._askAgain, clear = true) { patch(time, "time",
            { now }) {
            patch(device, "httpGet", sideEffect = TimeoutError("timed out")) { get ->
                assertFalse(streammagic.supported(dev))
                assertFalse(streammagic.supported(dev))
                assertEqual(get.callCount, 1, "not at every poll")
            }
            now += streammagic.ASK_AGAIN + 1
            patch(device, "httpGet", returnValue = b("{\u0022data\u0022: {\u0022udn\u0022: \u0022x\u0022}}")) {
                assertTrue(streammagic.supported(dev))
            }
        } } }
    }

    @Test fun test_another_brand_is_asked_once() {
        val dev = device.Device("http://10.0.0.9:8050/desc.xml", "uuid:other", "Other", "", "", "", mutableMapOf())
        val refused = urllib.error.URLError(ConnectionRefusedError())
        val notThere = urllib.error.HTTPError("http://10.0.0.9", 404, "", null, null)
        for (answer in listOf(dictOf("side_effect" to refused), dictOf("side_effect" to notThere), dictOf("return_value" to b("<html>")), dictOf("return_value" to b("[]")))) {
            subTest("answer" to 
                answer) { patchDict(
                streammagic._known, clear = true) { patch(
                device, "httpGet", sideEffect = answer["side_effect"], returnValue = if ("return_value" in answer) answer["return_value"] else NOT_GIVEN) {
                assertFalse(streammagic.supported(dev))
                assertEqual(streammagic._known, dictOf("uuid:other" to false))
            } } }
        }
    }

    @Test fun test_soap_fault() {
        val fault = b("<s:Envelope xmlns:s=\u0022http://schemas.xmlsoap.org/soap/envelope/\u0022><s:Body><s:Fault><detail>") +
                 b("<UPnPError xmlns=\u0022urn:schemas-upnp-org:control-1-0\u0022><errorCode>701</errorCode>") +
                 b("<errorDescription>Transition not available</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>")
        val e = device._soapFault("Seek", fault)
        assertEqual(Pair(str(e), e.code), Pair("Seek failed: Transition not available 701", "701"))
        assertEqual(str(device._soapFault("Play", b("<html>not xml"))), "Play failed: UPnP error")
    }

    /** Whoever calls a device catches UpnpError, and nothing else. */
    @Test fun test_a_refusal_that_breaks_off_is_still_a_refusal() {
        class Body(val error: Exception) : io.BytesIO() {
            override fun read(n: Int): ByteArray {
                throw error
            }
        }

        val dev = Device("http://127.0.0.1/", "uuid:1", "Amp", "", "", "", mutableMapOf(AVT to Service(AVT, "http://127.0.0.1/c", "")))
        for (error in listOf(ConnectionResetError("reset"), TimeoutError("timed out"), http.client.IncompleteRead(b("<s:Env")))) {
            val refused = urllib.error.HTTPError("http://127.0.0.1/c", 500, "Error", null, Body(error))
            subTest(traceback.typeName(error)) { patch(device, "_open", sideEffect = refused) {
                val e = assertRaisesRegex<UpnpError>("Play failed") {
                    dev.call(AVT, "Play", "InstanceID" to 0)
                }
                assertEqual(e.status, 500)
            } }
        }
    }

    @Test fun test_ssdp_header() {
        val msg = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nLocation:  http://10.0.0.2:8050/d.xml \r\nST: x\r\n\r\n"
        assertEqual(ssdp._header(msg, "location"), "http://10.0.0.2:8050/d.xml")
        assertEqual(ssdp._header(msg, "usn"), "")
    }

    @Test fun test_renderer_filter() {
        fun dev(manufacturer: String, services: List<String> = listOf(AVT)): Device {
            return Device("http://h/d.xml", "uuid:1", "Living Room", manufacturer, "Evo 150", "", services.associateWith { s -> Service(s, "", "") }.toMutableMap())
        }

        val saved = config.RENDERER_FILTER
        try {
            config.RENDERER_FILTER = "cambridge"
            assertTrue(renderers.matches(dev("Cambridge Audio")))
            assertFalse(renderers.matches(dev("Other Brand")))
            assertFalse(renderers.matches(dev("Cambridge Audio", services = listOf())))  // not a renderer
            config.RENDERER_FILTER = ""
            assertTrue(renderers.matches(dev("Other Brand")))
        } finally {
            config.RENDERER_FILTER = saved
        }
    }
}


/** An answer with this body: from one end of a pair to the other, nothing goes out. */
class Answers private constructor(here: socket.socket) : http.client.HTTPResponse(here) {
    constructor(body: ByteArray) : this(said(body))

    init {
        begin()
        here.close()
    }

    companion object {
        fun said(body: ByteArray): socket.socket {
            val (here, there) = socket.socketpair()
            there.sendall("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".encode() + body)
            there.close()
            return here
        }
    }
}


fun deviceWith(control: String = "http://10.0.0.9/c", scpd: String = ""): Device {
    return Device("http://10.0.0.9/desc.xml", "uuid:x", "Amp", "Maker", "One", "", mutableMapOf(AVT to Service(AVT, control, "", scpd)))
}


class DescriptionTest : TestCase() {
    val DESCRIPTION = 
        "<root xmlns=\"urn:schemas-upnp-org:device-1-0\">{base}<device><deviceType>urn:t</deviceType><UDN> uuid:9 </UDN>" +
        "<friendlyName>Amp</friendlyName><manufacturer>Maker</manufacturer><modelName>One</modelName><modelNumber>S1</modelNumber>" +
        "<roomName>Kitchen</roomName><serviceList><service><serviceType>" + AVT + ("</serviceType><controlURL>ctl</controlURL>" +
        "<eventSubURL>ev</eventSubURL><SCPDURL>scpd.xml</SCPDURL></service><service><serviceType>") + AVT + ("</serviceType>" +
        "<controlURL>second</controlURL></service></serviceList></device></root>")

    fun load(base: String = ""): Device {
        val answer = DESCRIPTION.replace("{base}", base).encode()
        return patch(device, "httpGet", { answer }) {
            device.load("http://10.0.0.9:80/up/desc.xml")
        }
    }

    @Test fun test_what_a_description_says() {
        val dev = load()
        assertEqual(listOf(dev.udn, dev.name, dev.manufacturer, dev.model, dev.modelNumber), listOf("uuid:9", "Amp", "Maker", "One", "S1"))
        assertEqual(Triple(dev.room, dev.deviceType, dev.host), Triple("Kitchen", "urn:t", "10.0.0.9"))
        val svc = dev.services[AVT]!!
        assertEqual(Pair(svc.controlUrl, svc.eventUrl), Pair("http://10.0.0.9:80/up/ctl", "http://10.0.0.9:80/up/ev"), "the first one counts")
        assertEqual(svc.scpdUrl, "http://10.0.0.9:80/up/scpd.xml")
        assertEqual(dev.toJson(), dictOf("udn" to "uuid:9", "name" to "Amp", "manufacturer" to "Maker", "model" to "One", "host" to "10.0.0.9"))
    }

    @Test fun test_a_base_of_its_own() {
        assertEqual(load("<URLBase> http://10.0.0.9:81/b/ </URLBase>").services[AVT]!!.controlUrl, "http://10.0.0.9:81/b/ctl")
        assertEqual(load("<URLBase/>").services[AVT]!!.controlUrl, "http://10.0.0.9:80/up/ctl")
    }

    @Test fun test_a_description_without_a_device() {
        patch(device, "httpGet", { b("<root/>") }) {
            assertRaisesRegex<UpnpError>("no device") {
                device.load("http://10.0.0.9/desc.xml")
            }
        }
    }

    @Test fun test_only_http_is_fetched() {
        patch(device, "_open") { fetch ->
            assertRaisesRegex<UpnpError>("unsupported URL") {
                device.httpGet("file:///etc/hosts")
            }
            assertRaisesRegex<UpnpError>("unsupported control URL") {
                deviceWith("file:///etc/hosts").call(AVT, "Stop")
            }
            assertRaisesRegex<UpnpError>("Amp has no RenderingControl service") {
                deviceWith().call(device.RC, "GetVolume")
            }
            fetch.assertNotCalled()
        }
    }

    @Test fun test_a_call_and_its_answer() {
        val answer = b("<s><b><u:GetXResponse xmlns:u=\u0022urn:x\u0022><A>1</A><B/></u:GetXResponse><Other><C>3</C></Other></b></s>")
        val (sent_, wait) = patch(device, "_open", returnValue = Answers(answer)) { fetch ->
            assertEqual(deviceWith().call(AVT, "GetX", "Name" to "a<&", "InstanceID" to 0), dictOf("A" to "1", "B" to ""))
            fetch.callArgs.args
        }
        val sent = sent_ as urllib.request.Request
        assertEqual(Triple(sent.fullUrl, sent.getMethod(), wait), Triple("http://10.0.0.9/c", "POST", device.TIMEOUT))
        assertIn(b("<Name>a&lt;&amp;</Name><InstanceID>0</InstanceID>"), sent.data)
        assertEqual(sent.getHeader("Soapaction"), "\"$AVT#GetX\"")
    }

    @Test fun test_the_actions_a_service_names() {
        val scpd = b("<scpd><actionList><action><name> Play </name></action><action><name/></action></actionList></scpd>")
        val dev = deviceWith(scpd = "http://10.0.0.9/s.xml")
        patch(device, "httpGet", { scpd }) {
            assertEqual(device.actionNames(dev, AVT), mutableSetOf("Play"))
            assertEqual(device.actionNames(dev, device.RC), mutableSetOf<String>(), "no such service")
            assertEqual(device.actionNames(deviceWith(), AVT), mutableSetOf<String>(), "no description")
        }
        for (error in listOf(UpnpError("no"), TimeoutError())) {
            subTest(traceback.typeName(error)) { patch(device, "httpGet", sideEffect = error) {
                assertEqual(device.actionNames(dev, AVT), mutableSetOf<String>())
            } }
        }
    }
}
