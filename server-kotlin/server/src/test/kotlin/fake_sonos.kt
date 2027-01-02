/** A pretend Sonos home over HTTP, for the tests: each speaker with its description (root device ZonePlayer, the renderer
 * inside it) and the services wax-player uses. Written from the community's documentation (sonos.svrooij.io, SoCo), not from a real
 * speaker. Rooms, addresses and serial numbers are invented. */
package fake_sonos

import base.*
import base.xml.sax.saxutils.escape
import base.xml.sax.saxutils.unescape
import testing.*

val SERVICES = dictOf(
    "ZoneGroupTopology" to "/ZoneGroupTopology/Control",
    "AVTransport" to "/MediaRenderer/AVTransport/Control",
    "RenderingControl" to "/MediaRenderer/RenderingControl/Control",
    "GroupRenderingControl" to "/MediaRenderer/GroupRenderingControl/Control",
)


class Fault(words: String = "") : Exception(words)


/** What one speaker answers over HTTP. */
class Handler(val speaker: Speaker) : http.server.BaseHTTPRequestHandler() {
    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    fun _send(text: String, status: Int = 200) {
        val body = text.encode()
        sendResponse(status)
        sendHeader("Content-Length", str(len(body)))
        endHeaders()
        wfile.write(body)
    }

    override fun doGET() {
        _send(if (path == "/xml/device_description.xml") speaker.description() else speaker.scpd())
    }

    override fun doPOST() {
        val body = rfile.read(int(headers["Content-Length"])).decode()
        val m = re.search("""service:(\w+):1#(\w+)"""", headers["SOAPACTION"]!!)!!
        val service = m[1]!!; val action = m[2]!!
        val args: Dict = re.findallGroups("""<(\w+)>([^<]*)</\1>""", body).associate { (k, v) -> k!! to unescape(v!!) }.toMutableMap()
        val out: Dict
        try {
            out = speaker.answer(service, action, args)
        } catch (e: Fault) {
            return _send("<Envelope><UPnPError><errorCode>${s(e)}</errorCode></UPnPError></Envelope>", 500)
        }
        val inner = out.entries.joinToString("") { (k, v) -> "<$k>${escape(str(v))}</$k>" }
        _send("<Envelope><Body><u:${action}Response xmlns:u=\"x\">$inner</u:${action}Response></Body></Envelope>")
    }
}


class Speaker(home: Home, uid: String, room: String, invisible: Boolean, satelliteOf: String) {
    var home = home; var uid = uid; var room = room; var invisible = invisible; var satelliteOf = satelliteOf
    @Volatile var leader = satelliteOf.ifEmpty { uid }
    @Volatile var transport = "STOPPED"; @Volatile var uri = ""; @Volatile var nextUri = ""; @Volatile var volume = 20; @Volatile var rel = 0
    var calls: MutableList<String> = sharedList()
    @Volatile var topologyFault = false
    var server = http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), { Handler(this) })
    var location = "http://127.0.0.1:${s(server.serverPort)}/xml/device_description.xml"
    init {
        threading.Thread(target = { server.serveForever(0.02) }, daemon = true).start()
    }

    val udn: String get() {
        return "uuid:$uid"
    }

    fun description(): String {
        fun services(names: List<String>): String {
            return names.map { n -> "<service><serviceType>urn:schemas-upnp-org:service:${s(n)}:1</serviceType><controlURL>${s(SERVICES[n])}</controlURL>" + "<eventSubURL>/e</eventSubURL><SCPDURL>/scpd.xml</SCPDURL></service>" }.joinToString("")
        }

        return "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\"><device>" +
            "<deviceType>urn:schemas-upnp-org:device:ZonePlayer:1</deviceType>" +
            "<friendlyName>127.0.0.1 - Sonos One - $uid</friendlyName><manufacturer>Sonos, Inc.</manufacturer><modelName>Sonos One</modelName>" +
            "<UDN>${s(udn)}</UDN><roomName>${s(escape(room))}</roomName><serviceList>${s(services(listOf("ZoneGroupTopology")))}</serviceList><deviceList><device>" +
            "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType><friendlyName>${s(escape(room))} - Sonos One Media Renderer</friendlyName>" +
            "<UDN>${s(udn)}_MR</UDN><serviceList>${s(services(listOf("AVTransport", "RenderingControl", "GroupRenderingControl")))}</serviceList>" +
            "</device></deviceList></device></root>"
    }

    fun scpd(): String {
        val names = listOf("SetNextAVTransportURI", "Seek", "GetVolume", "SetVolume")  // one list for all its services
        return "<scpd><actionList>${names.map { n -> "<action><name>$n</name></action>" }.joinToString("")}</actionList></scpd>"
    }

    fun answer(service: String, action: String, args: Dict): Dict {
        calls.add(action)
        val leads = leader == uid
        if (service == "ZoneGroupTopology") {
            if (topologyFault) {
                throw Fault("501")
            }
            return dictOf("ZoneGroupState" to home.topology())
        }
        if (service == "GroupRenderingControl") {
            if (!leads) {
                throw Fault("701")  // not the coordinator
            }
            return _groupVolume(action, args)
        }
        if (action == "GetVolume") {
            return dictOf("CurrentVolume" to volume)
        }
        if (action == "SetVolume") {
            volume = int(args["DesiredVolume"])
        } else if (action == "GetTransportInfo") {
            return dictOf("CurrentTransportState" to (if (leads) transport else "PLAYING"))
        } else if (action == "GetPositionInfo") {
            return dictOf("TrackURI" to uri, "RelTime" to "0:00:${f(rel, "02d")}", "TrackDuration" to "0:03:20")
        } else if (action == "GetMediaInfo") {
            return dictOf("NextURI" to nextUri)
        } else if (!leads) {
            throw Fault("800")  // not the coordinator
        } else if (action == "SetAVTransportURI") {
            uri = args.str("CurrentURI"); nextUri = ""; rel = 0
        } else if (action == "SetNextAVTransportURI") {
            nextUri = args.str("NextURI")
        } else if (action in listOf("Play", "Pause", "Stop")) {
            transport = dictOf("Play" to "PLAYING", "Pause" to "PAUSED_PLAYBACK", "Stop" to "STOPPED").str(action)
        }
        return dictOf()
    }

    fun _groupVolume(action: String, args: Dict): Dict {
        val rooms = home.speakers.values.filter { s -> s.leader == uid && !s.invisible }
        if (action == "SnapshotGroupVolume") {
            home.balance = rooms.associate { s -> s.uid to s.volume }.toMutableMap()
        } else if (action == "SetGroupVolume") {
            val average = truediv(home.balance.values.sum(), len(rooms))
            for (s in rooms) {
                s.volume = minOf(100, int(round(truediv(home.balance.getValue(s.uid) * int(args["DesiredVolume"]), average))))
            }
        } else if (action == "GetGroupVolume") {
            return dictOf("CurrentVolume" to round(truediv(rooms.sumOf { s -> s.volume }, len(rooms))))
        }
        return dictOf()
    }
}


/** One Sonos system. */
open class Home(old: Boolean = false) {
    var speakers: MutableMap<String, Speaker> = mutableMapOf()
    var old = old  // before version 10.1: no ZoneGroups element
    var balance: MutableMap<String, Int> = mutableMapOf()

    open fun add(uid: String, room: String, invisible: Boolean = false, satelliteOf: String = ""): Speaker {
        val s = Speaker(this, uid, room, invisible || satelliteOf.isNotEmpty(), satelliteOf)
        speakers[uid] = s
        return s
    }

    /** These play together, the first leads. */
    open fun join(vararg uids: String) {
        for (uid in uids) {
            speakers[uid]!!.leader = uids[0]
        }
    }

    /** The leader leaves its group: the music goes on with another. */
    open fun handOver(old: String, new: String) {
        val a = speakers[old]!!; val b = speakers[new]!!
        b.uri = a.uri; b.nextUri = a.nextUri; b.transport = a.transport; b.rel = a.rel
        for (s in speakers.values) {
            if (s.leader == old && s !== a) {
                s.leader = new
            }
        }
        a.transport = "STOPPED"; a.uri = ""; a.nextUri = ""
    }

    open fun topology(): String {
        var groups = ""
        for (lead in speakers.values.filter { s -> s.leader == s.uid }) {
            var members = ""
            for (s in speakers.values.filter { s -> s.leader == lead.uid && s.satelliteOf.isEmpty() }) {
                val satellites = 
                    speakers.values.filter { x ->
                    x.satelliteOf == s.uid }.map { x -> "<Satellite UUID=\"${s(x.uid)}\" Location=\"${s(x.location)}\" ZoneName=\"${s(escape(x.room))}\" Invisible=\"1\"/>" }.joinToString("")
                val invisible = if (s.invisible) " Invisible=\"1\"" else ""
                members += "<ZoneGroupMember UUID=\"${s(s.uid)}\" Location=\"${s(s.location)}\" ZoneName=\"${s(escape(s.room))}\"$invisible>$satellites</ZoneGroupMember>"
            }
            groups += "<ZoneGroup Coordinator=\"${s(lead.uid)}\" ID=\"${s(lead.uid)}:46\">$members</ZoneGroup>"
        }
        return "<ZoneGroupState>${if (old) groups else "<ZoneGroups>$groups</ZoneGroups><VanishedDevices/>"}</ZoneGroupState>"
    }

    open fun close() {
        for (s in speakers.values) {
            s.server.shutdown()
            s.server.serverClose()
        }
    }
}
