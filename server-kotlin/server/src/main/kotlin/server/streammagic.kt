package server

import base.*
import server.upnp.*
import server.upnp.device.Device
import server.upnp.device.UpnpError
import server.upnp.device.httpGet

/**
 * wax-player: Cambridge StreamMagic local API (http://<device>/smoip/...)
 * UPnP only describes what wax-player itself sent to the renderer: for any other source (radio, Spotify Connect,
 * AirPlay, the StreamMagic app) the Evo answers NOT_IMPLEMENTED for the metadata. StreamMagic reports the device's own
 * playback for every source, so the player bar can show what the device is really doing, and its controls work there.
 * Volume goes through StreamMagic too: the Evo halves the level given to UPnP SetVolume (SetVolume 8 gives step 4,
 * which GetVolume then reports as 4), while zone/state?volume_percent=N sets exactly N.
 * Only used for devices that answer /smoip/system/info (checked once per device). */
object streammagic {
    var PORT = 80  // tests point this at a fake device
    val TIMEOUT = 2.0
    var POWER_TAKES = 12.0  // seconds a device has to wake up or go to standby
    val ACTIONS = mutableSetOf("pause", "play", "next", "previous", "stop", "toggle")

    val WORDS = dictOf("next" to "the next track", "previous" to "the previous track")  // an action, as people say it

    var _known: MutableMap<String, Boolean> = sharedMap()  // udn -> answers StreamMagic
    var _volumeOff: MutableMap<String, Boolean> = mutableMapOf()  // udn -> its own settings keep the volume off, when zone/state was last read
    var _askAgain: MutableMap<String, Double> = mutableMapOf()  // udn -> when, for a device that did not answer: it may be waking up
    val ASK_AGAIN = 60.0  // seconds: each try can take TIMEOUT, and this is looked at on every poll
    val _lock = threading.Lock()

    fun _base(dev: Device): String {
        return if (PORT == 80) "http://${s(dev.host)}" else "http://${s(dev.host)}:$PORT"
    }

    fun _get(dev: Device, path: String): Dict? {
        val data: Any?
        try {
            data = json.loads(httpGet("${_base(dev)}/smoip/$path", timeout = TIMEOUT))
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is UpnpError) throw e
            return null
        }
        @Suppress("UNCHECKED_CAST")
        return if ((data is Map<*, *>) && (data["data"] is Map<*, *>)) data["data"] as Dict else null
    }

    fun supported(dev: Device?): Boolean {
        if (dev == null) {
            return false
        }
        _lock.hold {
            if (dev.udn in _known) {
                return _known[dev.udn]!!
            }
            if (time.time() < _askAgain.get(dev.udn, 0.0)) {
                return false
            }
        }
        val ok = _answers(dev)
        _lock.hold {
            if (ok == null) {
                _askAgain[dev.udn] = time.time() + ASK_AGAIN
            } else {
                _known[dev.udn] = ok
            }
        }
        return ok == true
    }

    /** Whether the device has the StreamMagic API; None when it did not answer in time. That says nothing: an Evo asked while
     * it started was taken for another brand until the next restart (its volume at half the level, no standby, no radio). */
    fun _answers(dev: Device): Boolean? {
        val data: Any?
        try {
            data = json.loads(httpGet("${_base(dev)}/smoip/system/info", timeout = TIMEOUT))
        } catch (e: urllib.error.HTTPError) {
            return if (e.code >= 500) null else false
        } catch (e: urllib.error.URLError) {
            return if (e.reason is ConnectionRefusedError) false else null  // nothing listens there
        } catch (e: Exception) { if (e is OSError) return null; if (e !is ValueError && e !is UpnpError) throw e
            return false  // something else answers there
        }
        return (data is Map<*, *>) && (data["data"] is Map<*, *>)
    }

    /** The version of the device's software, as its maker names it; "" when it does not say. */
    fun firmware(dev: Device): String {
        val info = if (supported(dev)) _get(dev, "system/info") or { dictOf() } else dictOf()
        val versions = info["versions"]
        for (v in if (versions is List<*>) versions else listOf<Any?>()) {
            if ((v is Map<*, *>) && v["component"] == "service-pack") {
                return str(v["version"] or { "" })
            }
        }
        return ""
    }

    /** True when the device says it is in standby (powered off, still on the network). False when it does not say. */
    fun standby(dev: Device): Boolean {
        return zone(dev).flag("standby")
    }

    /** `supported`, as far as it was found out: nothing is asked, so it can be called with a lock held. */
    fun known(dev: Device?): Boolean {
        _lock.hold {
            return dev != null && _known[dev.udn] == true
        }
    }

    fun _zoneState(dev: Device): Dict? {
        val state = if (supported(dev)) _get(dev, "zone/state") else null
        if (state != null) {
            // pre-amp mode off in the device's settings (a streamer that feeds an amplifier): it then tells no volume at all
            val off = state["pre_amp_mode"] == false && !_number(state["volume_percent"])
            _lock.hold {
                _volumeOff[dev.udn] = off
            }
        }
        return state
    }

    /** Whether the volume is turned off in the device's own settings, as last read: nothing is asked. */
    fun volumeOff(dev: Device): Boolean {
        _lock.hold {
            return _volumeOff.get(dev.udn, false)
        }
    }

    fun _number(v: Any?): Boolean {
        return (v is Number) && v !is Boolean
    }

    /** On, or in standby; None when the device does not say. */
    fun isOn(dev: Device): Boolean? {
        val power = (_zoneState(dev) or { dictOf() })["power"]
        return if (power is Boolean) power else null
    }

    /** Wake the device, or send it to its network standby: it still answers there, so it can be woken. Returns once it says so. */
    fun setPower(dev: Device, on: Boolean) {
        if (!supported(dev)) {
            throw UpnpError("${s(dev.name)} cannot be put to sleep from here")
        }
        val q = urllib.parse.urlencode(dictOf("power" to (if (on) "ON" else "NETWORK")))
        val failed = "${s(dev.name)} did not ${if (on) "wake up" else "go to sleep"}"
        try {
            httpGet("${_base(dev)}/smoip/system/power?$q", timeout = TIMEOUT)
        } catch (e: OSError) {
            throw UpnpError("$failed: ${s(e)}")
        }
        val until = time.time() + POWER_TAKES
        while (isOn(dev) != on) {
            if (time.time() > until) {
                throw UpnpError(failed)
            }
            time.sleep(0.3)
        }
    }

    /** The device's zone in one request: standby, and its volume in dB (None when it does not say), which the VU
     * meters follow like an amp's. Only read: wax-player never sets the volume from here. */
    fun zone(dev: Device): Dict {
        val state = _zoneState(dev)
        if (state == null) {
            return dictOf("standby" to false, "volume_db" to null, "volume_percent" to null)
        }
        val db = state["volume_db"]; val pct = state["volume_percent"]
        return dictOf(
            "standby" to (state["power"] == false),
            "volume_db" to (if (_number(db) && float(db) >= -120 && float(db) <= 30) float(db) else null),   // not a placeholder for "unknown"
            "volume_percent" to (if (_number(pct)) nearInt(pct) else null),  // the step wax-player sets and limits (max volume)
        )
    }

    /** What the device plays right now, from any source; None when it does not say (or is not StreamMagic). */
    fun nowPlaying(dev: Device): Dict? {
        if (!supported(dev)) {
            return null
        }
        val ps = _get(dev, "zone/play_state")
        if (ps == null) {
            return null
        }
        val md = ps["metadata"] as? Map<*, *> ?: dictOf()

        fun num(v: Any?): Double {
            try {
                return float(v).let { if (it > 0.0) it else 0.0 }  // max(0.0, nan) is 0.0
            } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                return 0.0
            }
        }

        var source = str(md["name"] or { md["source"] or { "" } })
        if (truthy(md["playback_source"]) && str(md["playback_source"]) !in source) {
            source = if (source.isNotEmpty()) "$source · ${s(md["playback_source"])}" else str(md["playback_source"])
        }
        return dictOf(
            "state" to str(ps["state"] or { "" }),   // play / pause / stop / buffering / connecting ...
            "title" to str(md["title"] or { md["station"] or { "" } }),
            "artist" to str(md["artist"] or { "" }),
            "album" to str(md["album"] or { "" }),
            "art_url" to str(md["art_url"] or { "" }),
            "source" to source,
            "position" to num(ps["position"]),
            "duration" to num(md["duration"]),
            "encoding" to str(md["encoding"] or { "" }),
        )
    }

    /** pause / play / next / previous / stop on the device, whatever the source. */
    fun control(dev: Device, action: String) {
        if (action !in ACTIONS) {
            throw ValueError("unknown action $action")
        }
        if (!supported(dev)) {
            throw UpnpError("${s(dev.name)} cannot be controlled for this source")
        }
        val q = urllib.parse.urlencode(dictOf("action" to action))
        try {
            httpGet("${_base(dev)}/smoip/zone/play_control?$q", timeout = TIMEOUT)
        } catch (e: urllib.error.HTTPError) {  // it answered, and said no
            val refused = UpnpError("${s(dev.name)} refused ${s(WORDS.get(action, action))} for what it plays now")
            refused.status = e.code
            throw refused
        } catch (e: OSError) {
            throw UpnpError("${s(dev.name)} did not take $action: ${s(e)}")
        }
    }

    /** Volume 0-100, as the device and its own app show it. */
    fun setVolume(dev: Device, volume: Int) {
        val q = urllib.parse.urlencode(dictOf("volume_percent" to maxOf(0, minOf(100, int(volume)))))
        try {
            httpGet("${_base(dev)}/smoip/zone/state?$q", timeout = TIMEOUT)
        } catch (e: OSError) {
            throw UpnpError("${s(dev.name)} did not take the volume: ${s(e)}")
        }
    }
}
