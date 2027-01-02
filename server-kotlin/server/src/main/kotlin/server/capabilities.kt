package server

import base.*
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.CM
import server.upnp.device.Device
import server.upnp.device.RC
import server.upnp.device.UpnpError
import server.upnp.device.actionNames

/**
 * wax-player: what a device can do, and what of it is on now
 * Found out from the device, never assumed from its name. Three questions for each: can the model do it, is it on now, and
 * if not, why. A model can have a volume that its owner turned off in the device's own settings (a CXN100 feeding an
 * amplifier): UPnP still lists SetVolume and even tells a level, and a change is refused.
 *
 * Where the answers come from:
 *   volume     SetVolume in the device's list of actions. Cambridge devices say whether it is on (StreamMagic zone/state, read at
 *              every poll). Any other device shows it: a change refused, or two changes that moved nothing. Kept for a day,
 *              until the next start, or until "Try again".
 *   levelling  a volume that is on, and that the device tells in dB (server/levelling.py)
 *   standby    StreamMagic
 *   gapless, seek, formats  the lists of actions and of formats: what the device says, not a proof
 * Nothing here is asked with a player's lock held: `look` asks (at a poll, or in the background), the others only read. */
object capabilities {
    val REFUSED_FOR = 24 * 3600.0  // seconds a refused volume counts as off
    var LOOK_AGAIN = 600.0  // seconds before a device that did not answer is asked again
    val MISSES = 2  // volume changes in a row that moved nothing
    val FORMATS = linkedMapOf(
        "flac" to listOf("audio/flac", "audio/x-flac"),
        "mp3" to listOf("audio/mpeg", "audio/mp3", "audio/x-mp3"),
        "wav" to listOf("audio/wav", "audio/x-wav", "audio/wave"),
        "aiff" to listOf("audio/aiff", "audio/x-aiff"),
        "aac" to listOf("audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac", "audio/aacp", "audio/x-aac", "audio/mp4a-latm"),
    )

    val _lock = threading.Lock()
    var _facts: MutableMap<String, Dict> = mutableMapOf()  // udn -> {"volume", "gapless", "seek": bool or None, "formats": list or None}
    var _lookAt: MutableMap<String, Double> = mutableMapOf()  // udn -> not asked again before
    var _refused: MutableMap<String, Double> = mutableMapOf()  // udn -> until when its volume counts as off
    var _missed: MutableMap<String, Int> = mutableMapOf()

    fun _browser(dev: Device): Boolean {
        return dev.udn.startsWith("browser:")
    }

    /** Read the device's lists, once (again after a while when it did not answer). */
    fun look(dev: Device) {
        if (_browser(dev)) {
            return
        }
        _lock.hold {
            if (time.time() < _lookAt.get(dev.udn, 0.0)) {
                return
            }
            _lookAt[dev.udn] = time.time() + LOOK_AGAIN
        }
        val rc = actionNames(dev, RC); val avt = actionNames(dev, AVT)
        val formats = _formats(dev)
        val facts = dictOf(
            "volume" to (if (rc.isNotEmpty()) "SetVolume" in rc else null),
            "gapless" to (if (avt.isNotEmpty()) "SetNextAVTransportURI" in avt else null),
            "seek" to (if (avt.isNotEmpty()) "Seek" in avt else null),
            "formats" to formats,
        )
        _lock.hold {
            _facts[dev.udn] = dictOf(*_facts.get(dev.udn, dictOf()).pairs, *facts.filter { (k, v) -> v != null }.toMutableMap().pairs)
            if (avt.isNotEmpty() && (rc.isNotEmpty() || !dev.has(RC)) && (formats != null || !dev.has(CM))) {
                _lookAt[dev.udn] = float("inf")
            }
        }
    }

    /** The same in the background, for devices no player follows. */
    fun lookSoon(devices: List<Device>) {
        var due: List<Device> = listOf()
        _lock.hold {
            due = devices.filter { d -> !_browser(d) && time.time() >= _lookAt.get(d.udn, 0.0) }
        }
        for (dev in due) {
            threading.Thread(target = { look(dev) }, name = "capabilities", daemon = true).start()
        }
    }

    /** The library's formats the device says it plays; None when it does not say. */
    fun _formats(dev: Device): List<String>? {
        if (!dev.has(CM)) {
            return null
        }
        val sink: String
        try {
            sink = dev.call(CM, "GetProtocolInfo").get("Sink", "")
        } catch (e: UpnpError) {
            return null
        }
        val types = sink.split(",").map { item -> item.split(":") }.filter { p -> len(p) >= 3 }.map { p -> p[2].split(";")[0].strip().lower() }.toMutableSet()
        if (types.isEmpty()) {
            return null
        }
        return if ("*" in types || "audio/*" in types) FORMATS.keys.toMutableList() else FORMATS.filter { (f, mimes) -> mimes.any { it in types } }.map { (f, mimes) -> f }
    }

    // ── volume ────────────────────────────────────────────────

    fun volumeRefused(udn: String) {
        _lock.hold {
            _refused[udn] = time.time() + REFUSED_FOR
        }
    }

    /** Whether the device's level followed a change. One miss says nothing: it may only be slow. */
    fun volumeMoved(udn: String, moved: Boolean) {
        _lock.hold {
            _missed[udn] = if (moved) 0 else _missed.get(udn, 0) + 1
            if (moved) {
                _refused.remove(udn)
            } else if (_missed[udn]!! >= MISSES) {
                _refused[udn] = time.time() + REFUSED_FOR
            }
        }
    }

    fun tryVolumeAgain(udn: String) {
        _lock.hold {
            _refused.remove(udn)
            _missed.remove(udn)
        }
    }

    /** Why this device's volume cannot be changed from here: "none" (it has none), "off" (it says so), "refused" (it was tried).
     * "": it can be. */
    fun volumeOff(dev: Device?): String {
        if (dev == null || !dev.has(RC)) {
            return "none"
        }
        if (_browser(dev)) {
            return ""
        }
        var refused = false
        _lock.hold {
            if (_facts.get(dev.udn, dictOf())["volume"] == false) {
                return "none"
            }
            refused = time.time() < _refused.get(dev.udn, 0.0) && sonos.roomNames(dev.udn).isEmpty()  // a Sonos group: its other rooms may follow
        }
        if (streammagic.volumeOff(dev)) {
            return "off"
        }
        return if (refused) "refused" else ""
    }

    /** Why volume levelling can do nothing on this device: "volume", or "db" (it does not tell its volume in dB). "": it works. */
    fun levellingOff(dev: Device?): String {
        if (volumeOff(dev).isNotEmpty()) {
            return "volume"
        }
        return if (dev != null && (_browser(dev) || streammagic.known(dev) || renderers.tellsDb(dev.udn))) "" else "db"
    }

    /** For the page. */
    fun of(dev: Device): Dict {
        var facts: Dict = dictOf()
        _lock.hold {
            facts = LinkedHashMap(_facts.get(dev.udn, dictOf()))
        }
        return dictOf(
            "volume" to volumeOff(dev),   // "": on; else why not
            "levelling" to levellingOff(dev),
            "standby" to streammagic.known(dev),
            "gapless" to facts["gapless"],   // None: not known
            "seek" to facts["seek"],
            "formats" to facts["formats"],
        )
    }
}
