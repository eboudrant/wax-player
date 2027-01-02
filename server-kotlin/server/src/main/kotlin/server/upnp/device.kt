package server.upnp

import base.*
import base.xml.etree.ElementTree as ET
import base.xml.sax.saxutils.escape
import server.*

/**
 * UPnP devices: description parsing and SOAP actions (urllib + ElementTree).
 * Responses come from devices on the LAN; documents declaring a DTD or entities are refused before parsing. */
object device {
    val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
    val RC = "urn:schemas-upnp-org:service:RenderingControl:1"
    val CM = "urn:schemas-upnp-org:service:ConnectionManager:1"
    val MEDIA_RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:1"
    val TIMEOUT = 5
    val MOST = 1_000_000  // bytes of an answer: a description or a state is some thousand

    open class UpnpError(message: String, code: String = "") : Exception(
            message) {
        var code = code
        var status = 0  // the HTTP status of its answer, when that was an error: 0 when it did not answer
    }

    /** Its description sends the commands for it to another address. */
    class Elsewhere(message: String) : UpnpError(message)

    class _Stays : urllib.request.HTTPRedirectHandler() {
        override fun redirectRequest(
            req: urllib.request.Request, fp: http.client.HTTPResponse, code: Int, msg: String, headers: http.client.HTTPMessage, newurl: String,
        ): urllib.request.Request? {
            return null  // a device answers for itself
        }
    }

    val _opener = urllib.request.buildOpener(
        urllib.request.ProxyHandler(emptyMap()), _Stays(),
    )  // one for all: making it costs some milliseconds, and a player is asked each second

    fun _open(req: Any, timeout: Double): http.client.HTTPResponse {
        return _opener.open(req, timeout = timeout)
    }

    fun _read(answer: http.client.HTTPResponse): ByteArray {
        val data = answer.read(MOST + 1)
        if (len(data) > MOST) {
            throw UpnpError("its answer has no end")
        }
        return data
    }

    fun _local(tag: String): String {
        return tag.rsplit("}", 1).last()
    }

    fun parseXml(data: ByteArray): ET.Element {
        val head = data.cut(0, 2048).decode("latin-1").lower()
        if ("<!doctype" in head || "<!entity" in head) {
            throw UpnpError("refusing XML with a DTD")
        }
        try {
            return ET.fromstring(data)
        } catch (e: ET.ParseError) {  // not a ValueError: one device's bad answer must not end a search of all of them
            throw UpnpError("not an XML document: ${s(e)}")
        }
    }

    fun httpGet(url: String, timeout: Double = TIMEOUT.toDouble()): ByteArray {
        if (urllib.parse.urlparse(url).scheme !in listOf("http", "https")) {
            throw UpnpError("unsupported URL: $url")
        }
        try {
            return with_(_open(url, timeout)) { r ->
                _read(r)
            }!!
        } catch (e: Exception) { if (e !is http.client.HTTPException) throw e  // not an OSError: something that is not HTTP answered, or stopped half way
            throw UpnpError("no proper answer from $url: ${traceback.typeName(e)}")
        }
    }

    /** A cover that lies on a device at home: (what it says that it is, its bytes, at most one more than `most`). */
    fun picture(url: String, most: Int): Pair<String, ByteArray> {
        return with_(_open(urllib.request.Request(url, headers = mapOf("User-Agent" to "wax-player")), TIMEOUT.toDouble())) { r ->
            Pair(r.headers.get("Content-Type", ""), r.read(most + 1))
        }!!
    }

    data class Service(
        var serviceType: String,
        var controlUrl: String,
        var eventUrl: String,
        var scpdUrl: String = "",
    )

    open class Device(
        var location: String,
        var udn: String,
        var name: String,
        var manufacturer: String,
        var model: String,
        var deviceType: String,
        var services: MutableMap<String, Service> = mutableMapOf(),
        var room: String = "",  // the room, for a device that says it apart from its name (Sonos)
        var modelNumber: String = "",
    ) {
        @Volatile var error = ""  // what a client that plays says went wrong; Python asks any device for it

        // what a dataclass gives: equal by what is in them
        override fun equals(other: Any?): Boolean = other is Device && other::class == this::class && location == other.location && udn == other.udn &&
            name == other.name && manufacturer == other.manufacturer && model == other.model && deviceType == other.deviceType && services == other.services &&
            room == other.room && modelNumber == other.modelNumber

        override fun hashCode(): Int = udn.hashCode()

        open val host: String get() {
            return urllib.parse.urlparse(location).hostname ?: ""
        }

        open fun has(serviceType: String): Boolean {
            return serviceType in services
        }

        open fun toJson(): Dict {
            return dictOf("udn" to udn, "name" to name, "manufacturer" to manufacturer, "model" to model, "host" to host)
        }

        // ── SOAP ──────────────────────────────────────────────

        open fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
            val svc = services[serviceType]
            if (svc == null) {
                throw UpnpError("${s(name)} has no ${serviceType.split(":").let { it[it.size - 2] }} service")
            }
            val body = (
                "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                "<s:Body><u:$action xmlns:u=\"$serviceType\">" + args.map { (k, v) -> "<${s(k)}>${s(escape(str(v)))}</${s(k)}>" }.joinToString(
                "") +
                "</u:$action></s:Body></s:Envelope>").encode(
            )
            if (urllib.parse.urlparse(svc.controlUrl).scheme != "http") {
                throw UpnpError("unsupported control URL: ${s(svc.controlUrl)}")
            }
            val req = urllib.request.Request(
                svc.controlUrl, data =
                body, method =
                "POST", headers =
                dictOf("Content-Type" to "text/xml; charset=\"utf-8\"", "SOAPACTION" to "\"$serviceType#$action\""),
            )
            val data: ByteArray
            try {
                data = with_(_open(req, TIMEOUT.toDouble())) { r ->
                    _read(r)
                }!!
            } catch (e: urllib.error.HTTPError) {
                var why: ByteArray
                try {
                    why = with_(e) { e.read(MOST) }!!
                } catch (e: Exception) { if (e !is OSError && e !is http.client.HTTPException) throw e  // it broke off: refused all the same
                    why = b("")
                }
                val fault = _soapFault(action, why)
                fault.status = e.code
                throw fault
            } catch (e: Exception) { if (e !is OSError && e !is http.client.HTTPException) throw e
                throw UpnpError("${s(name)} unreachable: ${s(e)}")
            }
            val out: MutableMap<String, String> = mutableMapOf()
            for (el in parseXml(data).iter()) {
                if (_local(el.tag) == "${action}Response") {
                    for (child in el) {
                        out[_local(child.tag)] = child.text ?: ""
                    }
                }
            }
            return out
        }
    }

    fun _soapFault(action: String, data: ByteArray): UpnpError {
        var desc = ""; var code = desc
        try {
            for (el in parseXml(data).iter()) {
                if (_local(el.tag) == "errorCode") {
                    code = el.text ?: ""
                } else if (_local(el.tag) == "errorDescription") {
                    desc = el.text ?: ""
                }
            }
        } catch (e: UpnpError) {
            // nothing
        }
        return UpnpError("$action failed: ${s(desc or { "UPnP error" })} ${s(code)}".strip(), code)
    }

    fun _host(url: String): String {
        try {
            return urllib.parse.urlsplit(url).hostname ?: ""
        } catch (e: ValueError) {
            throw UpnpError("no address")
        }
    }

    /** Fetch and parse a device description. Raises UpnpError or OSError. What it names for its commands has to be at its own address: else whoever
     * announces a player could send ours anywhere. */
    fun load(location: String): Device {
        val root = parseXml(httpGet(location))
        var base = location
        for (el in root) {
            if (_local(el.tag) == "URLBase" && truthy(el.text)) {
                base = el.text!!.strip()
            }
        }
        val devEl = root.iter().firstOrNull { el -> _local(el.tag) == "device" }
        if (devEl == null) {
            throw UpnpError("no device in description")
        }

        fun text(el: ET.Element, name: String): String {
            val child = el.firstOrNull { c -> _local(c.tag) == name }
            return if (child != null) (child.text ?: "").strip() else ""
        }

        val services: MutableMap<String, Service> = mutableMapOf()
        for (svc in root.iter()) {
            if (_local(svc.tag) != "service") {
                continue
            }
            val st = text(svc, "serviceType")
            val found: Service
            try {
                found = listOf("controlURL", "eventSubURL", "SCPDURL").map { where -> urllib.parse.urljoin(base, text(svc, where)) }.let { (a, b, c) -> Service(st, a, b, c) }
            } catch (e: ValueError) {
                throw UpnpError("its description names no address")
            }
            if (listOf(found.controlUrl, found.eventUrl, found.scpdUrl).any { url -> _host(url) != _host(location) }) {
                if (st in listOf(AVT, RC, CM)) {
                    throw Elsewhere("its description names another address for its commands")
                }
                continue  // not one we need
            }
            services.getOrPut(st) { found }
        }
        return Device(location = 
            location, udn =
            text(devEl, "UDN"), name =
            text(devEl, "friendlyName"), manufacturer =
            text(devEl, "manufacturer"), model =
            text(devEl, "modelName"), deviceType =
            text(devEl, "deviceType"), services =
            services, room =
            text(devEl, "roomName"), modelNumber =
            text(devEl, "modelNumber"),
        )
    }

    /** Action names from a service description (SCPD); empty if it cannot be read. */
    fun actionNames(dev: Device, serviceType: String): Set<String> {
        val svc = dev.services[serviceType]
        if (svc == null || svc.scpdUrl.isEmpty()) {
            return mutableSetOf()
        }
        val root: ET.Element
        try {
            root = parseXml(httpGet(svc.scpdUrl))
        } catch (e: Exception) { if (e !is UpnpError && e !is OSError) throw e
            return mutableSetOf()
        }
        return root.iter().filter { el -> _local(el.tag) == "name" && truthy(el.text) }.map { el -> (el.text ?: "").strip() }.toMutableSet()
    }

    fun hms(seconds: Double): String {
        val seconds = maxOf(0L, nearLong(seconds))
        return "${s(seconds.floorDiv(3600))}:${f(seconds.mod(3600).floorDiv(60), "02d")}:${f(seconds.mod(60), "02d")}"
    }

    /** '0:04:24' or '0:04:24.500' -> seconds; anything else -> 0. */
    fun seconds(value: String): Double {
        val parts: List<Double>
        try {
            parts = value.split(":").map { p -> float(p) }
        } catch (e: ValueError) {
            return 0.0
        }
        var total = 0.0
        for (p in parts) {
            total = total * 60 + p
        }
        return total
    }
}
