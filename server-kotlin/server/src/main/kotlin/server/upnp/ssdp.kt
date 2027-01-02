package server.upnp

import base.*
import server.*

/**
 * SSDP: active M-SEARCH and a passive NOTIFY listener (UDP sockets, standard library).
 * The Evo 150 SE ignores M-SEARCH but announces itself with NOTIFY, so both are needed (docs/PLAN.md, Phase 0).
 * Sockets are bound to a concrete LAN IP: with two interfaces on one subnet, macOS refuses multicast from 0.0.0.0.
 * Every network of the house is searched (lan_ips), not the system's preferred one: on a NAS with a VPN that one is the VPN. */
object ssdp {
    val GROUP = Pair("239.255.255.250", 1900)

    /** The local IP the OS would use to reach host (no packet is sent). */
    fun localIpTowards(host: String = "239.255.255.250"): String {
        val s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try {
            s.connect(Pair(host, 9))
            return s.getsockname().first
        } catch (e: OSError) {
            return "127.0.0.1"
        } finally {
            s.close()
        }
    }

    // ioctl requests (address, flags) and the flags read, for Linux and macOS
    val _SIOC = if (sys.platform == "darwin") Pair(0xC0206921L, 0xC0206911L) else Pair(0x8915L, 0x8913L)
    val _SIOCGIFADDR = _SIOC.first; val _SIOCGIFFLAGS = _SIOC.second
    val _UP = 0x1; val _LOOPBACK = 0x8; val _POINT_TO_POINT = 0x10
    val _VIRTUAL = listOf("docker", "br-", "veth", "virbr", "cni", "vmnet", "bridge")  // containers' and virtual machines' own networks

    /** (name, IPv4 address, flags) of the network interfaces that have one; [] where the system cannot be asked. */
    fun _interfaces(): List<Triple<String, String, Int>> {
        // fcntl: always there (base); on Windows it is not
        val out: MutableList<Triple<String, String, Int>> = mutableListOf()
        with_(socket.socket(socket.AF_INET, socket.SOCK_DGRAM)) { s ->
            for ((_, name) in socket.ifNameindex()) {
                val req = struct.pack("256s", name.encode().cut(0, 15))
                val address: String
                val flags: Int
                try {
                    address = socket.inetNtoa(fcntl.ioctl(s.fileno(), _SIOCGIFADDR, req).cut(20, 24))
                    flags = struct.unpack("H", fcntl.ioctl(s.fileno(), _SIOCGIFFLAGS, req).cut(16, 18))[0].toInt()
                } catch (e: OSError) {
                    continue  // no address, or gone meanwhile
                }
                out.add(Triple(name, address, flags))
            }
        }
        return out
    }

    /** This machine's addresses on the networks where a player can be: not a VPN (point to point), not Docker's own
     * networks. The one of the default route first. At least one address, the system's choice, when none is left. */
    fun lanIps(): List<String> {
        val preferred = localIpTowards()
        var found = 
            _interfaces().filter { (name, address, flags) ->
            flags and _UP != 0 && flags and (_LOOPBACK or _POINT_TO_POINT) == 0 && !_VIRTUAL.any { name.startsWith(it) } && ipaddress.ipAddress(address).isPrivate }.map { (name, address, flags) -> address }
        found = found.distinct().filter { a -> !ipaddress.ipAddress(a).isLinkLocal }
        val oneEach: MutableMap<String, String> = mutableMapOf()  // two interfaces on one network (a cable and Wi-Fi): searched once
        for (a in found.sortedBy { a -> a != preferred }) {
            oneEach.getOrPut(a.rpartition(".").first) { a }
        }
        return oneEach.values.toMutableList() or { mutableListOf(preferred) }
    }

    /** Every address of this machine, on any network. */
    fun ownIps(): Set<String> {
        return _interfaces().map { (_, address, _) -> address }.toMutableSet() or mutableSetOf("127.0.0.1")
    }

    /** An address that anybody may have announced: asked only when it is that of a device in a home network, in numbers, and not loopback. A player on
     * this very machine, under its address at home, is one like the others. */
    fun isAtHome(location: String): Boolean {
        if (!location.isprintable() || " " in location) {
            return false
        }
        val url: urllib.parse.SplitResult
        val ip: ipaddress.Address
        try {
            url = urllib.parse.urlsplit(location)
            ip = ipaddress.ipAddress(url.hostname ?: "")
            if (url.port == 0 || "@" in url.netloc) {  // a port that is none is a ValueError
                return false
            }
        } catch (e: ValueError) {
            return false
        }
        return url.scheme == "http" && ip.isPrivate && !(ip.isLoopback || ip.isUnspecified || ip.isMulticast || ip.isReserved)
    }

    fun _header(text: String, name: String): String {
        val m = re.search("""(?im)^$name:[ \t]*(.*?)[ \t\r]*$""", text)
        return if (m != null) m.group(1)!! else ""
    }

    /** Send M-SEARCH and return the LOCATION URLs that answered. */
    fun msearch(searchTarget: String, timeout: Double = 3.0, sourceIp: String? = null): Set<String> {
        var sourceIp = sourceIp
        sourceIp = sourceIp or { localIpTowards() }
        val msg = 
            "M-SEARCH * HTTP/1.1\r\nHOST: ${s(GROUP.first)}:${s(GROUP.second)}\r\nMAN: \"ssdp:discover\"\r\nMX: ${maxOf(1, int(timeout) - 1)}\r\nST: $searchTarget\r\n\r\n".encode(
        )
        val found: MutableSet<String> = mutableSetOf()
        val s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
        try {
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 2)
            s.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inetAton(sourceIp))
            s.bind(Pair(sourceIp, 0))
            s.settimeout(0.5)
            for (_ in 0 until 2) {  // UDP: send twice
                s.sendto(msg, GROUP)
            }
            val end = time.time() + timeout
            while (time.time() < end) {
                val data: ByteArray
                try {
                    val (data_, _addr) = s.recvfrom(8192); data = data_
                } catch (e: TimeoutError) {
                    continue
                }
                val loc = _header(data.decode(errors = "replace"), "location")
                if (loc.isNotEmpty()) {
                    found.add(loc)
                }
            }
        } catch (e: OSError) {
            // nothing
        } finally {
            s.close()
        }
        return found
    }

    /** Calls on_alive(location, nt) for every ssdp:alive NOTIFY seen on the LAN. */
    class NotifyListener(onAlive: (String, String) -> Unit, sourceIp: String? = null) : threading.Thread(name = "ssdp-notify", daemon = true) {
        var onAlive = onAlive
        var sourceIp = sourceIp
        var error = ""

        /** Listen on every network; one that refuses does not stop the others. */
        fun _join(s: socket.socket, sources: List<String>) {
            var joined = 0; var refused: OSError? = null
            for (ip in sources) {
                try {
                    s.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, socket.inetAton(GROUP.first) + socket.inetAton(ip))
                    joined += 1
                } catch (e: OSError) {
                    refused = e
                }
            }
            if (refused != null && joined == 0) {
                throw refused
            }
        }

        override fun run() {
            val sources = sourceIp.let { if (!it.isNullOrEmpty()) listOf(it) else lanIps() }
            val s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
            try {
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)  // Synology Media Server also listens on 1900
                s.bind(Pair("", GROUP.second))
                _join(s, sources)
            } catch (e: OSError) {
                error = "SSDP listener unavailable: ${s(e)}"
                print("  $error")
                s.close()
                return
            }
            while (true) {
                val data: ByteArray
                try {
                    val (data_, _addr) = s.recvfrom(8192); data = data_
                } catch (e: OSError) {
                    time.sleep(1.0)  // a broken socket must not spin a core
                    continue
                }
                val text = data.decode(errors = "replace")
                if (!text.startsWith("NOTIFY") || _header(text, "nts").lower() != "ssdp:alive") {
                    continue
                }
                val loc = _header(text, "location")
                if (loc.isNotEmpty()) {
                    try {
                        onAlive(loc, _header(text, "nt"))
                    } catch (e: Throwable) { if (e is BaseException) throw e  // keep listening whatever a callback does
                        print("  SSDP callback failed: ${s(e)}")
                    }
                }
            }
        }
    }
}
