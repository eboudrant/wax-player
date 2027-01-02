package server

import base.*
import base.concurrent.futures.ThreadPoolExecutor
import kotlin.math.abs
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.MEDIA_RENDERER
import server.upnp.device.UpnpError
import server.upnp.device.httpGet
import server.upnp.device.load
import server.upnp.ssdp

/**
 * wax-player: renderer registry
 * Finds MediaRenderers on the LAN three ways, because devices differ:
 *   1. SSDP M-SEARCH (most renderers, e.g. a Cambridge CXN100)
 *   2. SSDP NOTIFY listener (the Evo 150 SE does not answer M-SEARCH but announces itself)
 *   3. StreamMagic probe: GET http://<ip>/smoip/system/info on the local /24, for Cambridge devices that stay quiet
 * Only devices matching RENDERER_FILTER are listed (default empty: every MediaRenderer; e.g. "cambridge").
 * The selected renderer is remembered in data/settings.json. */
object renderers {
    var SETTINGS_FILE = config.DATA_DIR / "settings.json"

    val _lock = threading.RLock()
    var _devices: MutableMap<String, Device> = sharedMap()  // udn -> device
    var _seenAt: MutableMap<String, Double> = sharedMap()  // udn -> last time seen
    var MOST_REJECTED = 500  // anybody at home can announce a new address each second
    var _rejected: MutableMap<String, Double> = sharedMap()  // location -> not asked again before this time (see the two delays below)
    var _state: Dict = sharedMap("searching" to false, "last_search" to 0.0, "listener_error" to "")

    val NOT_MATCHING_HOLD = 600.0  // seconds: it answered, and is not a renderer for us
    val UNREACHABLE_HOLD = 10.0  // it did not answer: short, as a device that is waking up announces itself again
    val RETRY_SECONDS = 15.0  // the saved device is asked for this often until it answers
    val RETRY_SEARCH = 300.0; val RETRY_SEARCH_MAX = 3600.0  // and the whole network searched, less and less often (a new address)

    // ── settings ──────────────────────────────────────────────

    var _known: Dict = sharedMap("file" to null, "text" to "")  // the settings last read or written, and whose: what a damaged file is put right with

    /** (settings, their text). ValueError when the file is damaged. */
    fun _read(file: Path): Pair<Dict, String> {
        val text = file.readText()
        val s = json.loads(text)
        if (s !is MutableMap<*, *>) {
            throw ValueError("not a JSON object")
        }
        @Suppress("UNCHECKED_CAST")
        return Pair(s as Dict, text)
    }

    fun _copyFile(): Path {
        return SETTINGS_FILE.withName("${s(SETTINGS_FILE.name)}.bak")
    }

    /** The settings as they last were: from memory, else the copy beside the file. None: neither is there. */
    fun _lastGood(): Dict? {
        if (_known["file"] == SETTINGS_FILE) {
            @Suppress("UNCHECKED_CAST")
            return json.loads(_known.str("text")) as Dict
        }
        try {
            return _read(_copyFile()).first
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return null
        }
    }

    /** All of it or nothing, also when the power goes. */
    fun _write(file: Path, text: String) {
        _writtenBeside(file, text).replace(file)
    }

    fun _writtenBeside(file: Path, text: String): Path {
        val tmp = file.withName("${file.name}.tmp")
        with_(open(tmp, "w")) { f ->
            f.write(text)
            f.flush()
            os.fsync(f.fileno())
        }
        return tmp
    }

    fun _keepCopy(text: String) {
        try {
            _write(_copyFile(), text)
        } catch (e: OSError) {
            print("  no copy of the settings could be kept: ${s(e)}", flush = true)
        }
    }

    @Volatile var _later = 0.0

    /** (lock held) The file is damaged: set aside, never written over, and the last good settings take its place. When the disk does not take
     * them, it is tried again in a minute: this is asked many times a second. */
    fun _putRight(error: ValueError): Dict {
        val good = _lastGood()
        if (good != null && time.monotonic() < _later) {
            return good
        }
        val aside = SETTINGS_FILE.withName("${s(SETTINGS_FILE.name)}.damaged-${time.strftime("%Y%m%d-%H%M%S")}")
        val then = if (good != null) "the last good settings are back" else "no copy to go back to"
        try {
            // written before the damaged one goes: a full disk would leave no file at all, which means no settings
            val new = if (good != null) _writtenBeside(SETTINGS_FILE, json.dumps(good, indent = 2)) else null
            if (new != null) {
                shutil.copyfile(SETTINGS_FILE, aside)
                new.replace(SETTINGS_FILE)  // at once: there is a file at every moment
            } else {
                SETTINGS_FILE.replace(aside)
            }
            print("  ${s(SETTINGS_FILE.name)} is damaged (${s(error)}): kept as ${aside.name}, $then", flush = true)
        } catch (e: OSError) {
            _later = time.monotonic() + 60
            suppress<OSError> {
                aside.unlink(missingOk = true)
            }
            print("  ${s(SETTINGS_FILE.name)} is damaged (${s(error)}) and could not be put right yet: ${s(e)}", flush = true)
        }
        return good or { dictOf() }
    }

    /** The settings; {} only when there is no file. OSError when it cannot be read and nothing is known of it. */
    fun _load(): Dict {
        _lock.hold {
            val s: Dict
            val text: String
            try {
                val (s_, text_) = _read(SETTINGS_FILE); s = s_; text = text_
            } catch (e: FileNotFoundError) {
                return dictOf()
            } catch (e: OSError) {
                val good = _lastGood()
                if (good == null) {
                    throw e
                }
                return good
            } catch (e: ValueError) {
                return _putRight(e)
            }
            _known.putAll(dictOf("file" to SETTINGS_FILE, "text" to text))
            return s
        }
    }

    fun loadSettings(): Dict {
        try {
            return _load()
        } catch (e: OSError) {
            print("  ${s(SETTINGS_FILE.name)} cannot be read: ${s(e)}", flush = true)
            return dictOf()
        }
    }

    @Volatile var saves = 0  // how often, since the start (server/news.py)

    /** OSError when the settings on the disk cannot be read and are not known: a save would lose them. */
    fun saveSettings(vararg changes: Pair<String, Any?>): Dict {
        _lock.hold {
            _later = 0.0  // a damaged file is set aside first
            val s = _load()
            if (_later != 0.0) {
                throw OSError("${s(SETTINGS_FILE.name)} is damaged and could not be put right yet: nothing is written over it")
            }
            s.putAll(changes)
            val text = json.dumps(s, indent = 2)
            _write(SETTINGS_FILE, text)
            _known.putAll(dictOf("file" to SETTINGS_FILE, "text" to text))
            saves += 1
            _keepCopy(text)
            return s
        }
    }

    /** At start: a copy beside the file, for settings saved before there was one, or changed by hand. */
    fun keepSettingsCopy() {
        if (loadSettings().isNotEmpty() && _known["file"] == SETTINGS_FILE) {
            _keepCopy(_known.str("text"))
        }
    }

    /** A client as it knows itself: outside it is a device of its own (browser.udn_of), with the settings that it has at home (not levelling). */
    fun said(udn: String): String {
        return if (udn.startsWith("browser:")) udn.partition("@").first else udn
    }

    /** Highest volume wax-player sets on this device (100: no limit). Other controls (the knob, the app) are free. */
    fun maxVolume(udn: String): Int {
        val v = loadSettings().dict("max_volume", dictOf()).get(said(udn), 100)
        return if ((v is Int || v is Boolean) && int(v) in 1..100) int(v) else 100
    }

    fun setMaxVolume(udn: String, value: Int): Int {
        var value = value
        value = int(value)
        if (!(value in 1..100)) {
            throw ValueError("max volume must be between 1 and 100")
        }
        _lock.hold {
            val limits = LinkedHashMap(loadSettings().dict("max_volume", dictOf()))
            if (value == 100) {
                limits.remove(udn)
            } else {
                limits[udn] = value
            }
            saveSettings("max_volume" to limits)
        }
        return value
    }

    // Sleep when idle: a device with a standby (StreamMagic) goes to it after so many minutes without sound from wax-player or any
    // other source. Its own power-down does not do it while it is asked what it plays: wax-player asks every second (server/player.py).
    val IDLE_SLEEP = listOf(0, 10, 20, 30, 60, 120)  // minutes; 0: never
    val IDLE_SLEEP_DEFAULT = 20

    fun idleSleep(udn: String): Int {
        val v = loadSettings().dict("idle_sleep", dictOf()).get(said(udn), IDLE_SLEEP_DEFAULT)
        return if (IDLE_SLEEP.any { eq(it, v) }) int(v) else IDLE_SLEEP_DEFAULT
    }

    fun setIdleSleep(udn: String, minutes: Any?): Int {
        if (IDLE_SLEEP.none { eq(it, minutes) } || (minutes is Boolean)) {
            throw ValueError("minutes must be one of ${", ".join(IDLE_SLEEP.map { str(it) })}")
        }
        _lock.hold {
            val chosen = LinkedHashMap(loadSettings().dict("idle_sleep", dictOf()))
            chosen[udn] = minutes
            saveSettings("idle_sleep" to chosen)
        }
        return int(minutes)
    }

    // The meters show the music's own level, never the device's volume (static/js/meter-scale.js): what is kept per device
    // is when the sound leaves it (delay_ms), the amplifier's rated power per channel (power_w, the blue face's watts scale)
    // and how far the needles go (sensitivity, in percent: to match the device's own meters by eye).
    // The faces' look follows the app's theme (appearance.py).
    val METER_DEFAULTS = dictOf("delay_ms" to 0, "power_w" to 150, "sensitivity" to 100)
    val METER_SENSITIVITY = listOf(50, 130)  // percent, lowest and highest
    val METER_KEYS = listOf("delay_ms", "theme", "power_w", "sensitivity", "curve")  // saved per device; "follow_volume", of older versions, is dropped
    // The volume curve (StreamMagic tells the step and its dB) serves volume levelling (levelling.py, step_for_db).
    // Above the volumes seen, a volume curve flattens (the Evo: about 2 dB a step near 12%, 0.7 above 16%): beyond them the
    // dB per step is never taken steeper than this, so a few low readings cannot put full scale far too high.
    val UPPER_DB_PER_STEP = 0.7

    /** Volumes seen on a device (StreamMagic tells the step and its dB): {step: dB}. */
    fun _curve(udn: String): MutableMap<Int, Double> {
        val raw = loadSettings().dict("meters", dictOf()).dict(udn, dictOf()).get("curve", listOf<Any?>())
        val out: MutableMap<Int, Double> = mutableMapOf()
        for (item in if (raw is List<*>) raw else listOf<Any?>()) {
            if ((item is List<*>) && len(item) == 2 && item.all { v -> v is Number || v is Boolean }) {
                out[int(item[0])] = float(item[1])
            }
        }
        return out
    }

    /** Note a volume step and its dB as the device reports it (saved only when new): volume levelling works out from
     * these the step for a gain. */
    fun learnVolume(udn: String, step: Int, db: Double) {
        if (!(step in 1..100) || !(-100 < db && db <= 20.0)) {
            return  // muted or at its lowest: says nothing about the curve
        }
        _lock.hold {
            val curve = _curve(udn)
            if (eq(curve[step], round(db, 1))) {
                return
            }
            curve[step] = round(db, 1)
            val allMeters = LinkedHashMap(loadSettings().dict("meters", dictOf()))
            allMeters[udn] = dictOf(*allMeters.dict(udn, dictOf()).pairs, "curve" to curve.entries.sortedBy { it.key }.map { (k, v) -> mutableListOf<Any?>(k, v) }.toMutableList())
            saveSettings("meters" to allMeters)
        }
    }

    /** Whether this device ever told its volume in dB. */
    fun tellsDb(udn: String): Boolean {
        return _curve(udn).isNotEmpty()
    }

    /** The device's volume in dB at a volume step. A browser's is its gain; another device's comes from the steps seen
     * (between two of them a straight line; above them a flattening curve, UPPER_DB_PER_STEP at most; below them a
     * steeper one). None: no step seen yet. */
    fun dbAtStep(udn: String, step: Int): Double? {
        if (udn.startsWith("browser:")) {
            return if (step > 0) round(20 * math.log10(truediv(step, 100)), 1) else -120.0
        }
        val curve = _curve(udn)
        if (curve.isEmpty()) {
            return null
        }
        if (step in curve) {
            return curve[step]
        }
        val steps = curve.keys.sorted()
        val lower = steps.filter { s -> s < step }
        val upper = steps.filter { s -> s > step }
        val db: Double
        if (lower.isNotEmpty() && upper.isNotEmpty()) {  // between two steps seen: a straight line
            val a = lower.last(); val b = upper[0]
            db = curve.getValue(a) + truediv((curve.getValue(b) - curve.getValue(a)) * (step - a), b - a)
        } else if (lower.isNotEmpty()) {  // above every step seen: the slope of the last two, at most UPPER_DB_PER_STEP
            var slope = UPPER_DB_PER_STEP
            if (len(lower) >= 2 && lower.last() != lower[lower.size - 2]) {
                slope = maxOf(0.2, minOf(UPPER_DB_PER_STEP, truediv(curve.getValue(lower.last()) - curve.getValue(lower[lower.size - 2]), lower.last() - lower[lower.size - 2])))
            }
            db = curve.getValue(lower.last()) + slope * (step - lower.last())
        } else {  // below every step seen: curves are steeper down there
            var slope = 1.5
            if (len(upper) >= 2 && upper[1] != upper[0]) {
                slope = maxOf(0.2, truediv(curve.getValue(upper[1]) - curve.getValue(upper[0]), upper[1] - upper[0]))
            }
            db = curve.getValue(upper[0]) - slope * (upper[0] - step)
        }
        return round(minOf(db, 20.0), 1)
    }

    /** The volume step (1..top) closest to `db` (volume levelling sets it); None when the device's dB are unknown. */
    fun stepForDb(udn: String, db: Double, top: Int = 100): Int? {
        var best: Pair<Double, Int>? = null
        for (step in 1 until maxOf(1, top) + 1) {
            val at = dbAtStep(udn, step)
            if (at == null) {
                return null
            }
            if (best == null || abs(at - db) < best.first) {
                best = Pair(abs(at - db), step)
            }
        }
        return if (best != null) best.second else null
    }

    /** VU meters of the Now Playing screen, per device: when the sound leaves the device (delay_ms, set by ear or by the
     * calibration), the amplifier's rated power (power_w, the blue face's watts) and how far the needles go (sensitivity). */
    fun meterSettings(udn: String): Dict {
        val saved = loadSettings().dict("meters", dictOf()).dict(said(udn), dictOf())
        val out = METER_DEFAULTS.toMutableMap()
        if ((saved["delay_ms"] is Int || saved["delay_ms"] is Boolean) && int(saved["delay_ms"]) in -2000..2000) {
            out["delay_ms"] = saved["delay_ms"]
        }
        if ((saved["power_w"] is Int || saved["power_w"] is Boolean) && int(saved["power_w"]) in 1..5000) {
            out["power_w"] = saved["power_w"]
        }
        val (low, high) = METER_SENSITIVITY
        if ((saved["sensitivity"] is Int || saved["sensitivity"] is Boolean) && int(saved["sensitivity"]) in low..high) {
            out["sensitivity"] = saved["sensitivity"]
        }
        return out
    }

    fun setMeterSettings(udn: String, vararg changes: Pair<String, Any?>): Dict {
        val clean = dictOf()
        val given = changes.toMap()
        var v: Int
        if ("delay_ms" in given) {
            v = nearInt(given["delay_ms"])
            if (!(v in -2000..2000)) {
                throw ValueError("delay must be between -2000 and 2000 ms")
            }
            clean["delay_ms"] = v
        }
        if ("power_w" in given) {
            v = nearInt(given["power_w"])
            if (!(v in 1..5000)) {
                throw ValueError("power must be between 1 and 5000 W")
            }
            clean["power_w"] = v
        }
        if ("sensitivity" in given) {
            v = nearInt(given["sensitivity"])
            val (low, high) = METER_SENSITIVITY
            if (!(v in low..high)) {
                throw ValueError("sensitivity must be between ${s(low)} and ${s(high)} %")
            }
            clean["sensitivity"] = v
        }
        _lock.hold {
            val allMeters = LinkedHashMap(loadSettings().dict("meters", dictOf()))
            // "theme": the look these meters had before themes were global, kept for appearance.theme()
            val kept = allMeters.dict(udn, dictOf()).filter { (k, v) -> k in METER_KEYS }.toMutableMap()
            allMeters[udn] = dictOf(*kept.pairs, *clean.pairs)
            saveSettings("meters" to allMeters)
        }
        return meterSettings(udn)
    }

    /** Take "follow_volume" (the needles following the volume, in older versions) out of the saved meter settings: the meters
     * no longer read the volume. Run at start; returns how many devices had it. */
    fun forgetOldMeterSettings(): Int {
        _lock.hold {
            val allMeters = loadSettings().get("meters", dictOf())
            if (allMeters !is Map<*, *>) {
                return 0
            }
            val old = allMeters.entries.filter { (udn, m) -> (m is Map<*, *>) && "follow_volume" in m }.map { (udn, m) -> udn as String }
            if (old.isNotEmpty()) {
                saveSettings("meters" to allMeters.entries.associate { (udn, m) -> udn as String to (if (udn in old) (m as Map<*, *>).filter { (k, v) -> k != "follow_volume" }.toMutableMap() else m) }.toMutableMap())
            }
            return len(old)
        }
    }

    // ── registry ──────────────────────────────────────────────

    fun matches(dev: Device): Boolean {
        if (!dev.has(AVT)) {
            return false
        }
        val f = config.RENDERER_FILTER.strip().lower()
        return f.isEmpty() || f in "${s(dev.manufacturer)} ${s(dev.model)} ${s(dev.name)}".lower()
    }

    fun _reject(location: String, hold: Double) {
        val now = time.time()
        _lock.hold {
            for (old in _rejected.entries.filter { (_, until) -> until <= now }.map { (at, _) -> at }) {
                _rejected.remove(old)
            }
            _rejected.remove(location)
            while (len(_rejected) >= MOST_REJECTED) {
                _rejected.remove(_rejected.keys.first())
            }
            _rejected[location] = now + hold
        }
    }

    /** Load a description URL and register it if it is a matching renderer. */
    fun addLocation(location: String, force: Boolean = false): Device? {
        _lock.hold {
            for (dev in _devices.values) {
                if (dev.location == location) {
                    _seenAt[dev.udn] = time.time()
                    return dev
                }
            }
            if (!force && time.time() < _rejected.get(location, 0.0)) {
                return null
            }
        }
        val dev: Device
        try {
            dev = load(location)
        } catch (e: Exception) { if (e !is UpnpError && e !is OSError && e !is ValueError) throw e
            _reject(location, UNREACHABLE_HOLD)
            if (force || e is device.Elsewhere) {
                print("  renderer at $location not usable: ${s(e)}")
            }
            return null
        }
        if (!matches(dev)) {
            _reject(location, NOT_MATCHING_HOLD)
            return null
        }
        if (sonos.isSonos(dev) && dev.room.isNotEmpty()) {
            dev.name = dev.room  // its own name is an address and a serial number
        }
        _lock.hold {
            _devices[dev.udn] = dev
            _seenAt[dev.udn] = time.time()
        }
        print("  renderer found: ${s(dev.name)} (${s(dev.manufacturer)} ${s(dev.model)}) at ${s(dev.host)}")
        return dev
    }

    fun get(udn: String): Device? {
        _lock.hold {
            return _devices[udn]
        }
    }

    fun allDevices(): List<Device> {
        _lock.hold {
            return _devices.values.sortedBy { d -> d.name.lower() }
        }
    }

    /** Which Sonos speakers play together (server/sonos.py); nothing without one. Not under the lock: it asks a speaker. */
    fun refreshGroups(now: Boolean = false) {
        for (location in sonos.refresh(allDevices(), now)) {
            addLocation(location)
        }
    }

    /** The device that plays for this one: itself, or the leader of its Sonos group. */
    fun playsFor(udn: String): String {
        val lead = sonos.leader(udn)
        return if (lead == udn || get(lead) != null) lead else udn
    }

    /** Devices for a page. `selected`: the device that page plays on; `own`: that browser's own device. A browser is
     * listed only on its own page ("This browser"), in every mode. */
    fun status(selected: String? = null, own: String = "", queueMode: String = "device", queueAuto: Boolean = false): Dict {
        var selected = selected
        refreshGroups()
        if (selected == null) {
            selected = loadSettings().str("renderer_udn", "")
        }
        selected = playsFor(selected)

        fun listed(d: Device): Boolean {
            if (playsFor(d.udn) != d.udn || sonos.unseen(d.udn)) {
                return false  // it plays with its group, which has a line
            }
            return !d.udn.startsWith("browser:") || d.udn == own
        }

        _lock.hold {
            return dictOf(
                "renderers" to   // a group of rooms: their names  // server/levelling.py
                    allDevices().filter { d -> listed(d) }.map { d -> dictOf(*d.toJson().pairs, "rooms" to sonos.roomNames(d.udn), "selected" to (d.udn == selected), "last_seen" to (_seenAt[d.udn] ?: 0), "max_volume" to maxVolume(d.udn), "idle_sleep" to idleSleep(d.udn), "meters" to meterSettings(d.udn), "levelling" to truthy(loadSettings().dict("levelling", dictOf())[d.udn])) }.toMutableList(),
                "selected" to selected,
                "queue_mode" to queueMode,
                "queue_auto" to queueAuto,
                "searching" to _state["searching"],
                "last_search" to _state["last_search"],
                "filter" to config.RENDERER_FILTER,
                "listener_error" to _state["listener_error"],
            )
        }
    }

    // ── discovery ─────────────────────────────────────────────

    /** Cambridge StreamMagic API -> UPnP description URL, or None if ip is not a StreamMagic device. */
    fun streammagicLocation(ip: String, timeout: Double = 0.8): String? {
        val answer: Any?
        try {
            answer = json.loads(httpGet("http://$ip/smoip/system/info", timeout = timeout))
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is UpnpError) throw e
            return null
        }
        val info = if (answer is Map<*, *>) answer["data"] else null
        val udn = if (info is Map<*, *>) info["udn"] else null
        if (udn !is String || udn.isEmpty()) {  // every address is asked: something else may answer anything
            return null
        }
        return "http://$ip:8050/${urllib.parse.quote(udn)}/description.xml"
    }

    fun streammagicSweep(localIp: String): Set<String> {
        val net: ipaddress.Network
        try {
            net = ipaddress.ipNetwork("$localIp/24", strict = false)
        } catch (e: ValueError) {
            return mutableSetOf()
        }
        if (!net.isPrivate) {
            return mutableSetOf()
        }
        val hosts = net.hosts().filter { h -> str(h) != localIp }.map { h -> str(h) }.toList()
        return with_(ThreadPoolExecutor(maxWorkers = 64)) { pool ->
            pool.map({ ip: String -> streammagicLocation(ip) }, hosts).filterNotNull().filter { loc -> loc.isNotEmpty() }.toMutableSet()
        }!!
    }

    /** One discovery round (blocking): M-SEARCH, saved renderer, configured IPs, StreamMagic sweep. */
    fun search(sweep: Boolean = true) {
        _lock.hold {
            if (_state.flag("searching")) {
                return
            }
            _state["searching"] = true
        }
        try {
            val localIps = ssdp.lanIps()
            val locations: MutableSet<String> = mutableSetOf()
            with_(ThreadPoolExecutor(maxWorkers = len(localIps))) { pool ->
                locations.addAll(pool.map({ ip: String -> ssdp.msearch(MEDIA_RENDERER, timeout = 3.0, sourceIp = ip) }, localIps).flatten())
            }
            locations.retainAll { loc -> ssdp.isAtHome(loc) }
            val saved = loadSettings().strOrNull("renderer_location")
            if (!saved.isNullOrEmpty()) {
                locations.add(saved)
            }
            var loc: String?
            for (ip in config.RENDERER_HOSTS.split(",").map { h -> h.strip() }.filter { it.isNotEmpty() }) {
                loc = streammagicLocation(ip, timeout = 3.0)
                if (!loc.isNullOrEmpty()) {
                    locations.add(loc)
                }
            }
            if (sweep) {
                for (ip in localIps) {
                    locations.addAll(streammagicSweep(ip))
                }
            }
            with_(ThreadPoolExecutor(maxWorkers = 8)) { pool ->
                pool.map({ loc: String -> addLocation(loc, force = true) }, locations).toMutableList()
            }
        } finally {
            _lock.hold {
                _state["searching"] = false
                _state["last_search"] = time.time()
            }
        }
    }

    fun requestSearch(sweep: Boolean = true) {
        threading.Thread(target = { search(sweep = sweep) }, name = "renderer-search", daemon = true).start()
    }

    fun _onNotify(location: String, nt: String) {
        if (("MediaRenderer" in nt || nt == "upnp:rootdevice" || "AVTransport" in nt) && ssdp.isAtHome(location)) {
            addLocation(location)
        }
    }

    /** The description URL of the device chosen last, while it has not been found since the start: "" when only its number is known
     * (server/player.py start). None: there is none, or it is here. */
    fun _savedMissing(): String? {
        val s = loadSettings()
        val udn = str(s["renderer_udn"] or { "" })
        return if (udn.isEmpty() || udn.startsWith("browser:") || get(udn) != null) null else str(s["renderer_location"] or { "" })
    }

    /** The device chosen last is here and its place was not known: from the next start on it is asked there. */
    fun _keepLocation() {
        val s = loadSettings()
        val dev = get(str(s["renderer_udn"] or { "" }))
        if (dev != null && !dev.udn.startsWith("browser:") && !truthy(s["renderer_location"])) {
            try {
                saveSettings("renderer_location" to dev.location)
            } catch (e: OSError) {
                print("  the place of ${s(dev.name)} is not kept: ${s(e)}", flush = true)
            }
        }
    }

    /** Ask for the saved device until it answers (blocking). One search at the start is not enough: after a reboot the
     * server can be up before the network is, and the device can be off or asleep at that moment. */
    fun keepLooking(sleep: (Double) -> Unit = { time.sleep(it) }) {
        var waited = 0.0; var searchEvery = RETRY_SEARCH
        while (true) {
            val location = _savedMissing()
            if (!(location != null)) break
            sleep(RETRY_SECONDS)
            waited += RETRY_SECONDS
            if ((if (location.isNotEmpty()) addLocation(location) else null) == null && waited >= searchEvery) {
                val (waited_, searchEvery_) = Pair(0.0, minOf(searchEvery * 2, RETRY_SEARCH_MAX)); waited = waited_; searchEvery = searchEvery_
                search(sweep = true)
            }
        }
        _keepLocation()
    }

    /** Start the NOTIFY listener, then in the background a first search, and more until the saved device is found. */
    fun start() {
        forgetOldMeterSettings()
        val listener = ssdp.NotifyListener(::_onNotify)
        listener.start()

        fun first() {
            time.sleep(0.5)
            _state["listener_error"] = listener.error
            search(sweep = true)
            keepLooking()
        }

        threading.Thread(target = { first() }, name = "renderer-first-search", daemon = true).start()
    }
}
