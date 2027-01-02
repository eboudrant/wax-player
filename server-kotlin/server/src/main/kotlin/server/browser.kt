package server

import base.*
import server.renderers.said
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.MEDIA_RENDERER
import server.upnp.device.RC
import server.upnp.device.Service
import server.upnp.device.UpnpError
import server.upnp.device.hms
import server.upnp.device.seconds

/**
 * wax-player: playing in a web browser
 * A browser is one more renderer: BrowserDevice answers the AVTransport and RenderingControl calls of the player engine
 * (server/player.py) from what the browser reports, so the queue, gapless, the history, the statistics and incognito
 * work as they do on a network player. The page plays with <audio> elements and syncs about once a second
 * (POST /api/browser/sync): it sends what it plays and gets back what it should play.
 *
 * The device is the reference. A command (play, pause, seek, a new track) bumps `cmd`; a report from a page that has not
 * applied the latest command yet is ignored, so a report in flight never undoes a command. A report about the next URL
 * means the page moved on by itself at the end of a track (gapless): it becomes the current one.
 *
 * A client that plays on the phone or tablet it runs on is the same kind of device: it follows the same rules (shared/cases/play-here.json), says what it is
 * (`kind`), and plays with its own player.
 *
 * When the server started again, or made this device anew after a long silence, it has told it nothing yet. A page that plays or is paused then
 * says so, with the numbers it holds (`load`, `seek`), and is taken by its word when that is a place in its own queue (Player.goes_on): its music
 * is not cut. Without these numbers, or with anything else, it is told that nothing plays.
 *
 * A page that was away for two minutes or more and is opened again gets its track back, paused: nobody asked for music. One that played on by itself
 * while it could not reach the server goes on (`_plays_on`).
 *
 * One device per browser (an id kept in its localStorage). Among the tabs of that browser, the one that selected it
 * plays; another tab takes over only when that one has stopped syncing (closed). Media URLs are relative: the page
 * fetches them from the same server it was loaded from, at home or through a tunnel.
 * Files are sent as they are (from outside, lossless ones may be sent compressed: server/streamed.py). Chrome, Firefox and Edge do not
 * play AIFF: the page reads those samples itself (static/js/pcm-player.js, Web Audio). A track the browser still cannot play is skipped, with a message. */
object browser {
    val STALE = 120.0  // seconds without a sync: the page is gone. Long: a hidden tab syncs as little as once a minute
    // (Chrome slows down timers of background tabs); a page that closes says so at once (POST /api/browser/bye)
    val AWAY_SHORT = 600.0  // seconds without the server after which a browser that has gone quiet does not start to sound again by itself
    var FORGET = 3600.0  // a browser that has not synced for an hour leaves the registry
    val COUNT_MOST = 1_000_000_000  // of the numbers a page says back: far from where a client's own numbers end
    val STATES = mutableSetOf("PLAYING", "PAUSED_PLAYBACK", "STOPPED", "TRANSITIONING")
    val KINDS = mapOf("phone" to Pair("Phone", "on that phone"), "tablet" to Pair("Tablet", "on that tablet"))  // what a client plays on; else a browser
    val BROWSER = Pair("Web browser", "in that browser")
    val SAID = listOf("state", "volume", "cmd", "load", "position", "error")  // of a page's last report
    val CLIENT_RE = re.compile("[A-Za-z0-9_-]{8,64}")

    val _lock = threading.Lock()

    /** `whose`: somebody who signed in from outside. There it is a device of its own, beside the one that the same client may be at home: neither takes the
     * other's music or queue, and no request may name it (is_outside): a client's id has no @. */
    fun udnOf(client: String, whose: String = ""): String {
        return "browser:$client" + (if (whose.isNotEmpty()) "@${hashlib.sha256(whose.encode()).hexdigest().cut(0, 16)}" else "")
    }

    fun isOutside(udn: Any?): Boolean {
        return (udn is String) && !eq(udn, said(udn))
    }

    fun isBrowser(dev: Device?): Boolean {
        return dev is BrowserDevice
    }

    class BrowserDevice(client: String, name: String, whose: String = "") : Device(
            "browser:$client", udnOf(client, whose), name, "Web browser", "", MEDIA_RENDERER, listOf(AVT, RC).associate { t -> t to Service(t, "", "") }.toMutableMap()) {
        var client = client
        var where = BROWSER.second
        @Volatile var tab = ""  // the tab that plays
        @Volatile var seen = 0.0  // last sync from that tab, 0: it said that it closes
        @Volatile var heard = 0.0  // its last report, or the last Play it was given since: from here on it is silent
        @Volatile var closed = false  // it said that it closes, and reported nothing since
        @Volatile var cmd = 0  // bumped on every command
        @Volatile var uri = ""
        @Volatile var load = 0  // bumped when a track is set: the same URL set again starts over
        @Volatile var nextUri = ""
        @Volatile var want = "STOPPED"  // what the page should do: PLAYING, PAUSED_PLAYBACK or STOPPED
        @Volatile var transport = "NO_MEDIA_PRESENT"  // what it does, as last reported (or as a command left it)
        @Volatile var position = 0.0
        @Volatile var reportedAt = 0.0
        @Volatile var duration = 0.0
        @Volatile var seekSeq = 0; @Volatile var seekTo = 0.0
        @Volatile var volume: Int? = null  // the page's own level until a command sets one
        @Volatile var last: Dict = dictOf()  // what its page said last, as it was (server/debugmcp.py)
        var _warned = false

        override fun toJson(): Dict {
            return dictOf(*super.toJson().pairs, "udn" to said(udn), "browser" to true)
        }

        val alive: Boolean get() {
            return time.time() - seen < STALE
        }

        /** Nobody told this device anything yet. */
        val untouched: Boolean get() {
            return !(cmd != 0 || load != 0 || uri.isNotEmpty() || nextUri.isNotEmpty())
        }

        /** (from Player.goes_on, which holds its own lock: never the other way round) This page goes on with `uri`, as it reports. One that
         * came before it and plays nothing makes room. False: it was told something meanwhile, and that counts. */
        fun takeWord(tab: String, report: Dict, uri: String, playing: Boolean): Boolean {
            _lock.hold {
                if (!untouched) {
                    return false
                }
                this.tab = tab; seen = time.time(); this.uri = uri
                heard = seen
                val (cmd_, load_, seekSeq_) = counters(report)!!; cmd = cmd_; load = load_; seekSeq = seekSeq_
                seekTo = maxOf(0.0, _num(report["position"])); position = seekTo
                duration = maxOf(0.0, _num(report["duration"]))
                volume = if (report["volume"] == null) null else maxOf(0L, minOf(100L, _int(report["volume"]))).toInt()  // its own, not that of a silent tab
                if (playing) {
                    want = "PLAYING"; transport = str(report.getValue("state"))
                } else {
                    transport = "PAUSED_PLAYBACK"; want = transport
                    if (report.getValue("state") != "PAUSED_PLAYBACK") {
                        cmd += 1  // it is told to be quiet: what it reports until then is from before
                    }
                }
                return true
            }
        }

        // ── the player engine's side (UPnP actions) ───────────

        override fun call(serviceType: String, action: String, vararg args: Pair<String, Any?>): MutableMap<String, String> {
            val given = args.toMap()
            _lock.hold {
                if (!alive) {
                    if (!_warned) {  // once per silence: the server log tells when a page stopped syncing
                        _warned = true
                        val why = if (seen == 0.0) "its page closed" else "no sync for ${f(time.time() - seen, ".0f")} s"
                        print("  ${s(name)}: $why (it was ${transport.lower()}): taken as closed")
                    }
                    throw UpnpError("${s(name)} is not answering: is Wax Player still open ${s(where)}?")
                }
                if (action == "SetAVTransportURI") {
                    uri = str(given.getOrDefault("CurrentURI", "")); nextUri = ""
                    load += 1
                    want = "STOPPED"; transport = "STOPPED"; position = 0.0; duration = 0.0; error = ""
                    seekTo = 0.0  // a jump in the track before that the page has not heard of yet is none in this one
                } else if (action == "SetNextAVTransportURI") {
                    nextUri = str(given.getOrDefault("NextURI", ""))
                } else if (action == "Play") {
                    if (transport != "PLAYING") {
                        transport = "TRANSITIONING"  // until the page says it plays
                    }
                    want = "PLAYING"; heard = time.time()
                } else if (action == "Pause") {
                    transport = "PAUSED_PLAYBACK"; want = transport
                } else if (action == "Stop") {
                    transport = "STOPPED"; want = transport
                    position = 0.0
                } else if (action == "Seek") {
                    seekSeq += 1
                    position = seconds(str(given.getOrDefault("Target", ""))); seekTo = position
                } else if (action == "SetVolume") {
                    volume = maxOf(0, minOf(100, int(given.getOrDefault("DesiredVolume", 0))))
                } else if (action == "GetTransportInfo") {
                    return mutableMapOf("CurrentTransportState" to transport)
                } else if (action == "GetPositionInfo") {
                    return mutableMapOf("TrackURI" to uri, "RelTime" to hms(position), "TrackDuration" to hms(duration))
                } else if (action == "GetVolume") {
                    return mutableMapOf("CurrentVolume" to (if (volume == null) "" else str(volume)))
                } else {
                    throw UpnpError("$action is not supported ${s(where)}")
                }
                if (action != "SetNextAVTransportURI") {
                    cmd += 1
                }
                return mutableMapOf()
            }
        }

        /** Paused, also while its page is silent: it is told so when it is back. */
        fun beQuiet() {
            _lock.hold {
                transport = "PAUSED_PLAYBACK"; want = transport
                cmd += 1
            }
        }

        // ── the page's side ───────────────────────────────────

        /** A report from a page; returns what it should do. Pages of other tabs get {"active": False}. */
        fun sync(tab: String, report: Dict, claim: Boolean = false): Dict {
            val now = time.time()
            _lock.hold {
                if (claim || this.tab.isEmpty() || this.tab == tab || now - seen >= STALE) {
                    this.tab = tab
                }
                if (this.tab != tab) {
                    return dictOf("active" to false)
                }
                val away = if (heard != 0.0) now - heard else 0.0
                last = SAID.filter { k -> report[k].let { v -> v is String || v is Number || v is Boolean } }.associateWith { k -> report[k].let { v -> if (v is String) v.cut(0, 200) else v } }.toMutableMap()
                seen = now
                _warned = false
                val paused = !claim && away >= STALE && want == "PLAYING" && !_playsOn(report, away)
                if (!claim && _int(report["cmd"]) >= cmd && !(paused && report["state"] == "STOPPED")) {
                    _take(report)
                }
                if (paused) {  // opened again after a while: nobody asked for music. The place stays, Play goes on from there
                    transport = "PAUSED_PLAYBACK"; want = transport
                    cmd += 1
                }
                if (!claim) {
                    heard = now; closed = false
                } else if (away >= STALE && want == "PLAYING") {  // chosen as the device: its next report says whether it plays. Until then it is
                    transport = "PAUSED_PLAYBACK"  // not taken for busy, else the music of the device before would not come here
                }
                return dictOf(
                    "active" to true,
                    "cmd" to cmd,
                    "uri" to uri,
                    "load" to load,
                    "position" to position,   // where to start when the page was reloaded mid-track
                    "next_uri" to nextUri,
                    "want" to want,
                    "seek" to dictOf("seq" to seekSeq, "to" to seekTo),
                    "volume" to volume,
                )
            }
        }

        /** This page played on by itself while it could not reach the server (`away`: for how long), or its track ended meanwhile. */
        fun _playsOn(report: Dict, away: Double): Boolean {
            val uri = str(report["uri"] or { "" }); val state = report["state"]
            if (state == "PLAYING") {  // it sounds: also when it said goodbye (it was somewhere else meanwhile), or was told something it has not heard yet
                return uri.isNotEmpty()
            }
            if (closed || uri !in listOf(this.uri, nextUri)) {
                return false
            }
            return state == "TRANSITIONING" && away <= AWAY_SHORT || state == "ENDED" && _int(report["cmd"]) >= cmd
        }

        /** The page that plays is closing (or reloading: it syncs again at once). */
        fun bye(tab: String) {
            _lock.hold {
                if (tab == this.tab) {
                    seen = 0.0; closed = true
                }
            }
        }

        fun _take(report: Dict) {
            val uri = str(report["uri"] or { "" })
            if (uri.isNotEmpty() && uri == nextUri && uri != this.uri) {
                this.uri = uri; nextUri = ""  // moved on by itself at the end of the track (gapless)
            } else if (uri != this.uri) {
                return  // about a track it was told to leave
            }
            var state = str(report["state"] or { "" })
            if (state == "ENDED") {  // the last track of the queue ended: stopped at the end, as a renderer reports it
                want = "STOPPED"; state = "STOPPED"
            }
            if (state in STATES) {
                transport = state
            }
            position = maxOf(0.0, _num(report["position"]))
            reportedAt = time.time()  // when the page was there (timing calibration, server/calibrate.py)
            duration = maxOf(0.0, _num(report["duration"]))
            if (volume == null && report["volume"] != null) {
                volume = maxOf(0L, minOf(100L, _int(report["volume"]))).toInt()
            }
            error = str(report["error"] or { "" }).cut(0, 200)
        }
    }

    /** `cmd`, `load` and `seek` as a page holds them, or None when one is missing or is no such number. */
    fun counters(report: Dict): Triple<Int, Int, Int>? {
        val held = listOf("cmd", "load", "seek").map { k -> report[k] }.toList()
        return if (held.zip(listOf(1, 1, 0)).all { (n, least) -> (n is Int || n is Long) && long(n) in least..COUNT_MOST }) Triple(int(held[0]), int(held[1]), int(held[2])) else null
    }

    fun _num(v: Any?): Double {
        val f: Double
        try {
            f = float(v)
        } catch (e: Exception) { if (e !is TypeError && e !is ValueError && e !is OverflowError) throw e
            return 0.0
        }
        return if (f == f && f != Double.POSITIVE_INFINITY && f != Double.NEGATIVE_INFINITY) f else 0.0
    }

    fun _int(v: Any?): Long {
        return _num(v).toLong()  // Python's int has no end: one too large for a Long stays the largest, which compares alike
    }

    fun _cleanName(name: String?): String {
        var name = name
        name = re.sub("""\s+""", " ", str(name ?: "").encode("utf-8", "ignore").decode()).strip().cut(0, 60)
        return name.ifEmpty { "Web browser" }
    }

    /** Its player has ended (player.end_browser): the browser is made again when its page syncs. */
    fun forget(udn: String) {
        renderers._lock.hold {
            if (renderers._devices[udn] is BrowserDevice) {
                renderers._devices.remove(udn)
                renderers._seenAt.remove(udn)
            }
        }
    }

    /** The device of this browser, created on its first sync (also after a restart, so the saved choice comes back). */
    fun register(client: String?, name: String?, kind: String = "", whose: String = ""): BrowserDevice {
        if (client == null || CLIENT_RE.fullmatch(client) == null) {
            throw ValueError("bad browser id")
        }
        val udn = udnOf(client, whose)
        var dev = renderers.get(udn)
        if (dev !is BrowserDevice) {
            dev = BrowserDevice(client, _cleanName(name), whose)
            streammagic._known[udn] = false  // never probed as a Cambridge device
            _forgetOld(keep = udn)
            renderers._lock.hold {
                renderers._devices[udn] = dev
                renderers._seenAt[udn] = time.time()
            }
        }
        dev.name = _cleanName(name)
        val (model_, where_) = KINDS[kind] ?: BROWSER; dev.model = model_; dev.where = where_
        return dev
    }

    fun _forgetOld(keep: String) {
        val now = time.time()
        renderers._lock.hold {
            for ((udn, d) in renderers._devices.toList()) {
                if (d !is BrowserDevice || udn == keep) {
                    continue
                }
                val heard = if (d.seen != 0.0) d.seen else if (d.closed) 0.0 else renderers._seenAt.get(udn, 0.0)  // one that has said nothing yet: since it was added
                if (now - heard > FORGET) {
                    renderers._devices.remove(udn)
                    renderers._seenAt.remove(udn)
                }
            }
        }
    }
}
