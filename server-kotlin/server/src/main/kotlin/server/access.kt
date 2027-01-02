package server

import base.*
import base.urllib.parse.urlsplit

/**
 * wax-player: who a request comes from
 * There is no login: wax-player answers its home network, and what comes through a tunnel or a proxy the owner set up.
 * - known_host: the name in the address bar. A page of another site can make its own name lead to this machine, and would then be
 *   taken for wax-player's page. So a name counts only when nobody outside can own it, when the owner gave it (ALLOWED_HOSTS,
 *   PUBLIC_HOST), or when the page came by https: wax-player itself has no certificate, so a proxy of the owner's answered. Browsers
 *   say so with Sec-Fetch-Site, which they send only then and which a page cannot set. Not once outside has a port of its own.
 * - from_outside: from another network, straight or through a tunnel or a proxy. Refused there: anything that touches files, backups, updates,
 *   and what cannot be undone. Music, live events, players of browsers and work for
 *   ffmpeg have a share there, so that home always has its own. */
object access {
    val LOCAL_NAMES = listOf(".local", ".localhost", ".localdomain", ".lan", ".home", ".home.arpa", ".internal", ".ts.net")
    @Volatile var ownDoor = false  // outside has a port of its own now (server/door.py): the other one is for home alone
    @Volatile var ownName = ""  // the name that leads to that port
    val HOME = listOf(  // the addresses a home gives out itself, a VPN such as Tailscale among them; every other one is elsewhere
        "127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fe80::/10", "fc00::/7").map { n -> ipaddress.ipNetwork(n) }
    val CLOUDFLARE_HEADERS = listOf("Cf-Connecting-Ip", "Cf-Ray", "Cf-Visitor", "Cf-Ipcountry")

    /** 'Nas.local:8780' -> 'nas.local'; '[::1]:8780' -> '::1'. */
    fun hostName(host: String): String {
        var host = host
        host = host.strip().lower()
        if (host.startsWith("[")) {
            return host.cut(1).partition("]").first
        }
        return (if (host.count(":") > 1) host else host.partition(":").first).rstrip(".")
    }

    fun _isAddress(name: String): Boolean {
        try {
            ipaddress.ipAddress(name)
        } catch (e: ValueError) {
            return false
        }
        return true
    }

    fun _elsewhere(address: String): Boolean {
        var ip = ipaddress.ipAddress(address)
        ip = ip.ipv4Mapped ?: ip  // "::ffff:192.168.1.5"
        return !HOME.any { n -> ip.version == n.version && ip in n }
    }

    /** The connection's own address, written where a proxy would write it: `from_outside` then knows it too, wherever it is asked.
     * Only one from elsewhere: the others are home, or a proxy's. */
    fun cameFrom(headers: email.message.Message, address: String) {
        if (_isAddress(address) && _elsewhere(address)) {
            headers["X-Forwarded-For"] = address  // one more, next to those that are there
        }
    }

    /** How many requests from outside may do something long at once. */
    class Share(most: Int) {
        var most = most; var now = 0; var _lock = threading.Lock()

        fun enter(): Boolean {
            _lock.hold {
                if (now >= most) {
                    return false
                }
                now += 1
                return true
            }
        }

        fun leave() {
            _lock.hold {
                now -= 1
            }
        }
    }

    fun knownHost(headers: email.message.Message): Boolean {
        if (ownDoor) {
            return _names(headers).all { name -> _leadsHome(name) }
        }
        val name = hostName(headers["Host"] or { "" })
        if (name.isEmpty() || "." !in name || _isAddress(name) || name.endsWith(LOCAL_NAMES)) {
            return true  // no Host: not a browser
        }
        return !headers["Sec-Fetch-Site"].isNullOrEmpty() || _given(name)
    }

    fun _given(name: String): Boolean {
        return name in (config.ALLOWED_HOSTS.split(",") + listOf(config.PUBLIC_HOST)).filter { h -> h.strip().isNotEmpty() }.map { h -> hostName(h) }.toMutableSet()
    }

    /** Once outside has a port of its own. An IPv4 address of the internet is the house as seen from there: a port that was opened once. */
    fun _leadsHome(name: String): Boolean {
        if (_isAddress(name) && "." in name) {
            return !_elsewhere(name) || _given(name)
        }
        return "." !in name || name.endsWith(LOCAL_NAMES) || _given(name)
    }

    /** The name this page was opened by, when home's port will not answer to it any more once `outside` leads to a port of its own. */
    fun leftOut(headers: email.message.Message, outside: String): String {
        return if (openedBy(headers, outside)) outside else _names(headers).firstOrNull { name -> !_leadsHome(name) } ?: ""
    }

    /** Whether the page was opened by this name. A proxy may write another one as the Host: the browser says it too. */
    fun openedBy(headers: email.message.Message, name: String): Boolean {
        val found = _names(headers)
        for (h in listOf("Origin", "Referer")) {
            suppress<ValueError> {  // no address at all
                found.add(hostName(urlsplit(headers[h] or { "" }).netloc))
            }
        }
        return name.isNotEmpty() && name in found
    }

    /** They ended early or cannot be read: what a proxy wrote below that line is lost. */
    fun broken(headers: email.message.Message): Boolean {
        return headers.defects.isNotEmpty() || truthy(headers.getPayload())
    }

    /** Home's port, asked by somebody whom the port for outside is made for. */
    fun elsewhere(headers: email.message.Message): Boolean {
        if (!ownDoor) {
            return false
        }
        if (fromOutside(headers)) {
            return true
        }
        return openedBy(headers, ownName)
    }

    /** What proxies say, in these headers and in `Forwarded` under that word. */
    fun _told(headers: email.message.Message, what: String, vararg others: String): MutableList<String> {
        val found = others.flatMap { h -> (headers.getAll(h) or { listOf() }).flatMap { v -> v.split(",") } }.toMutableList()
        for (v in headers.getAll("Forwarded") or { listOf() }) {
            for (part in v.replace(",", ";").split(";")) {
                val (key, _, value) = part.strip().partition("=")
                if (key.lower() == what) {
                    found.add(value.strip("\""))
                }
            }
        }
        return found.filter { a -> a.strip().isNotEmpty() }.map { a -> hostName(a) }.toMutableList()
    }

    /** The names it was asked by, here and at the proxies in front. */
    fun _names(headers: email.message.Message): MutableList<String> {
        return _told(headers, "host", "Host", "X-Forwarded-Host")
    }

    fun _forwardedFor(headers: email.message.Message): MutableList<String> {
        return _told(headers, "for", "X-Forwarded-For", "X-Real-Ip")
    }

    /** Through Cloudflare, or through another proxy for someone on another network. */
    fun fromOutside(headers: email.message.Message): Boolean {
        if (CLOUDFLARE_HEADERS.any { h -> !headers[h].isNullOrEmpty() } || broken(headers)) {
            return true
        }
        return _forwardedFor(headers).any { a -> !_isAddress(a) || _elsewhere(a) }
    }
}
