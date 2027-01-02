package server

import base.*
import kotlin.math.abs
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.Device
import server.upnp.device.RC
import server.upnp.device.UpnpError
import server.upnp.device.hms
import server.upnp.device.seconds
import server.upnp.didl.didl

/**
 * wax-player: the device test (Settings > Devices)
 * Plays soft sounds on a device and checks what it does with them: the formats, pause, seek, the next track without a gap, the volume, its
 * screen, standby. What a server can see (the state and the position the device reports) is checked here; what only an ear or an eye can
 * tell is asked in the page, as a count of beeps where it can be: that cannot be answered without listening.
 *
 * A run is a thread: it plays, asks, waits for the answer. The page follows it with status(), about once a second; a page that is gone
 * for GONE seconds ends the test. Meanwhile the device's player does not poll it (Player.calibrating) and takes no command
 * (Player.testing). At the end the music comes back as it was (as after a timing calibration, server/calibrate.py), and the volume, which
 * is only ever lowered; its level is kept in settings.json until then, for a server that restarts in the middle.
 *
 * One check can be done again on its own (start(udn, step)): its answer takes the place of the one in the last whole test, as long as the
 * device and wax-player still run the versions of that test. "next" and "gapless" are one check.
 *
 * Each step ends as: ok, failed, gap (the next track plays, after a gap), off (turned off in the device's settings), no (the device has
 * none), skipped (the person's choice), untested (it could not be tried). The verdict:
 *   pass      everything REQUIRED is ok, and nothing the device says it does fails
 *   limits    it plays, but something of these does not work
 *   problems  no FLAC or no MP3, or it does not stop when told */
object devicetest {
    val TEST = 1  // the version of the test: goes up when its steps change
    val STEPS = listOf("flac", "mp3", "wav", "aiff", "hires", "pause", "seek", "next", "gapless", "stop", "volume", "screen", "standby")
    val REQUIRED = listOf("flac", "mp3", "wav", "pause", "seek", "next", "stop")
    val VALUES = listOf("ok", "failed", "gap", "off", "no", "skipped", "untested")
    val MIME = mapOf(".flac" to "audio/flac", ".mp3" to "audio/mpeg", ".wav" to "audio/wav", ".aiff" to "audio/aiff")
    var TICK = 0.5  // seconds between two looks at the device
    var STARTS = 10.0  // seconds a device has to start playing, stop, pause, or move to a place
    val GONE = 60.0  // seconds without the page
    var LEFT = 5.0  // seconds without it, and a new test may take the place of this one: the page was reloaded or closed
    var PAUSED = 3.0  // seconds it stays paused
    var ASLEEP = 3.0  // seconds a device stays in standby
    val SHOWN = 12.0  // seconds of a long tone the page draws, where only its beginning matters

    val _lock = threading.Lock()
    val _runs = sharedMap<String, Run>()  // udn -> its last run

    /** The person stopped the test, or their page is gone. */
    class Stopped(words: String = "") : Exception(words)

    class Run(pl: server.player.Player?, dev: Device?, saved: Dict, only: String = "", before: Dict? = null) {
        var pl = pl; var dev = dev; var saved = saved
        var token = secrets.tokenHex(8)
        @Volatile var state = "running"  // running, done, stopped, error
        @Volatile var error = ""
        var only = only  // the one check to do again, on top of the results of `before`
        @Volatile var step = only.ifEmpty { STEPS[0] }
        var results = sharedMap<String, String>()
        init {
            if (!before.isNullOrEmpty()) {
                for ((s, r) in before["steps"] as Map<*, *>) if (s !in _with(only)) results[s as String] = r as String
            }
        }
        @Volatile var ask: Dict? = null  // {"id", "kind"}: what the page asks now
        @Volatile var answer: String? = null
        var answered = threading.Event()
        @Volatile var tone: Dict? = null  // what the page draws while it plays: see follow()
        @Volatile var began: Double? = null  // when it began to play (time.monotonic), from the positions the device gives
        @Volatile var held: Double? = null  // where it is paused
        @Volatile var seen = time.time()
        @Volatile var stopAsked = false
        var wholeSeconds = before.isNullOrEmpty() || before["counts"] != "fractions"  // the device counts in whole seconds only
        var volumeBefore: Int? = null
        @Volatile var verdict = ""
        var ended = threading.Event()

        fun json(): Dict {
            return dictOf(
                "sound" to _sound(),
                "token" to token,
                "state" to state,
                "error" to error,
                "step" to step,
                "only" to only,
                "steps" to STEPS.toMutableList(),
                "results" to results.toMutableMap(),
                "ask" to ask,
                "verdict" to verdict,
            )
        }

        // ── what the page draws of the sound ──────────────────

        /** `f` is about to play: the page draws `length` seconds of it, with a mark at `cut`. */
        fun follow(kind: String, f: Path, length: Double, cut: Number? = null) {
            tone = dictOf("kind" to kind, "uri" to _url(f), "length" to length, "cut" to cut)
            held = null; began = held
        }

        fun _see(state: String, at: Double, uri: String) {
            val tone = this.tone
            if (tone.isNullOrEmpty() || uri != tone["uri"]) {
                return
            }
            if (state == "PAUSED_PLAYBACK") {
                held = at; this.began = null
            } else if (state == "PLAYING" && at > 0.0) {
                val began = time.monotonic() - at  // a position in whole seconds is up to one second behind: the earliest is the closest
                this.began = if (this.began == null) began else minOf(this.began!!, began)
                held = null
            }
        }

        fun _sound(): Dict? {
            val tone = this.tone; val began = this.began; val held = this.held
            if (tone.isNullOrEmpty() || began == null && held == null) {
                return null
            }
            val at = if (began == null) held!! else maxOf(time.monotonic() - began, 0.0)
            if (tone["kind"] == "beeps") {
                return dictOf("kind" to "beeps", "over" to (at > tone.num("length") + 0.5))  // never how long: that would tell how many
            }
            return dictOf("kind" to tone["kind"], "at" to round(minOf(at, tone.num("length")), 2), "cut" to tone["cut"], "length" to tone["length"], "paused" to (held != null))
        }

        // ── the device ────────────────────────────────────────

        fun _alive() {
            if (stopAsked || time.time() - seen > GONE) {
                throw Stopped()
            }
        }

        fun _wait(secs: Double? = null) {
            _alive()
            time.sleep(if (secs == null) TICK else secs)
        }

        fun _url(f: Path): String {
            return "${s(pl!!._baseUrl())}/devicetest/${s(f.name)}"
        }

        fun _meta(f: Path, length: Double): String {
            // a device keeps a picture by its address: another icon has another one
            var art = "${s(pl!!._baseUrl())}/static/icons/icon-512.png"
            suppress<OSError> {  // no picture is no reason to end the test
                art += "?v=${hashlib.sha256((config.STATIC_DIR / "icons" / "icon-512.png").readBytes()).hexdigest().cut(0, 12)}"
            }
            return didl(_url(f), MIME.getValue(f.suffix), "Device test", "Wax Player", "Soft beeps", art, length, itemId = f.stem)
        }

        fun play(f: Path, length: Double) {
            dev!!.call(AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to _url(f), "CurrentURIMetaData" to _meta(f, length))
            dev!!.call(AVT, "Play", "InstanceID" to 0, "Speed" to "1")
        }

        /** (transport state, position, URI). */
        fun look(): Triple<String, Double, String> {
            val state = dev!!.call(AVT, "GetTransportInfo", "InstanceID" to 0)["CurrentTransportState"] ?: ""
            val pos = dev!!.call(AVT, "GetPositionInfo", "InstanceID" to 0)
            val at = seconds(pos["RelTime"] ?: "").toDouble()
            if (!(at.isFinite() && at == kotlin.math.floor(at))) {  // not at.is_integer()
                wholeSeconds = false
            }
            _see(state, at, pos["TrackURI"] ?: "")
            return Triple(state, at, pos["TrackURI"] ?: "")
        }

        /** Look until `there(state, position, uri)`; False after `secs`. */
        fun until(there: (String, Double, String) -> Boolean, secs: Double? = null): Boolean {
            val end = time.time() + (if (secs == null) STARTS else secs)
            while (time.time() < end) {
                val (state, at, uri) = look()
                if (there(state, at, uri)) {
                    return true
                }
                _wait()
            }
            return false
        }

        fun quiet(): Boolean {
            dev!!.call(AVT, "Stop", "InstanceID" to 0)
            return until({ state, at, uri -> state in listOf("STOPPED", "NO_MEDIA_PRESENT") })
        }

        // ── the person ────────────────────────────────────────

        fun question(kind: String): String {
            answer = null
            answered.clear()
            ask = dictOf("id" to secrets.tokenHex(4), "kind" to kind)
            try {
                while (!answered.wait(TICK)) {
                    _alive()
                }
                _alive()
            } finally {
                ask = null
            }
            return answer ?: ""
        }

        // ── the steps ─────────────────────────────────────────

        /** Beeps to count. A second try after a wrong count: an ear can be distracted. */
        fun format(fmt: String): String {
            var count = 0
            for (_ in 0 until 2) {
                count = random.choice(testsounds.BEEPS.filter { n -> n != count })
                val f: Path
                try {
                    f = testsounds.beeps(fmt, count)
                } catch (e: testsounds.SoundError) {
                    print("  device test: ${s(e)}", flush = true)
                    return "untested"
                }
                follow("beeps", f, testsounds.beepsLength(count))
                val moves: Boolean
                try {
                    play(f, testsounds.beepsLength(count))
                    moves = until({ state, at, uri -> state == "PLAYING" && at > 0 })
                } catch (e: UpnpError) {
                    return "failed"  // refused
                }
                val said = question(if (results[fmt] == "again") "again" else "beeps")
                if (said == str(count) && moves) {
                    return "ok"
                }
                results[fmt] = "again"
            }
            return "failed"
        }

        fun pause(): String {
            var out: String?
            while (true) {
                out = _pauseOnce()
                if (!(out == null)) break
                quiet()
            }
            return out
        }

        /** None: the person wants to hear it again. */
        fun _pauseOnce(): String? {
            follow("pause", testsounds.seekTone(), SHOWN)
            play(testsounds.seekTone(), testsounds.SEEK_LENGTH)
            if (!until({ state, at, uri -> state == "PLAYING" && at >= 3 })) {  // long enough to know the tone, and to read what comes
                return "failed"
            }
            dev!!.call(AVT, "Pause", "InstanceID" to 0)
            if (!until({ state, at, uri -> state == "PAUSED_PLAYBACK" })) {
                return "failed"
            }
            val (_, held, _) = look()
            tone = dictOf(*(tone ?: dictOf()).pairs, "cut" to held)
            _wait(PAUSED)
            val (state, still, _) = look()
            if (state != "PAUSED_PLAYBACK" || abs(still - held) > 1) {
                return "failed"
            }
            dev!!.call(AVT, "Play", "InstanceID" to 0, "Speed" to "1")
            if (!until({ state, at, uri -> state == "PLAYING" && at in (held - 1)..(held + STARTS) })) {
                return "failed"
            }
            _wait(4 * TICK)  // heard again, then asked
            val said = question("paused")
            return if (said == "replay") null else if (said == "yes") "ok" else "failed"
        }

        /** In the tone that plays since pause(): low, and high from SEEK_TO. */
        fun seek(): String {
            val to = testsounds.SEEK_TO + 2  // the pitch changed there: one heard low is a seek that landed too early
            follow("jump", testsounds.seekTone(), testsounds.SEEK_LENGTH, to)
            val (state, at, uri) = look()
            // this check alone: the music may play. Or the last answer took long: the tone is about to get high by itself
            if (state != "PLAYING" || uri != _url(testsounds.seekTone()) || at > testsounds.SEEK_TO - 10) {
                play(testsounds.seekTone(), testsounds.SEEK_LENGTH)
                if (!until({ state, at, uri -> state == "PLAYING" && at >= 1 })) {
                    return "failed"
                }
            }
            dev!!.call(AVT, "Seek", "InstanceID" to 0, "Unit" to "REL_TIME", "Target" to hms(to.toDouble()))
            if (!until({ state, at, uri -> state == "PLAYING" && at in (to - 1).toDouble()..(to + STARTS) })) {
                return "failed"
            }
            return if (question("pitch") == "high") "ok" else "failed"
        }

        /** (the next track, without a gap). What to listen for is said first, and it plays when the person is ready; again if they like. */
        fun next(): Pair<String, String> {
            question("ready")
            var out: Pair<String, String>?
            while (true) {
                out = _nextOnce()
                if (!(out == null)) break
                quiet()
            }
            return out
        }

        /** None: the person wants to hear it again. A device without SetNextAVTransportURI is given it when the first one stops. */
        fun _nextOnce(): Pair<String, String>? {
            val (first, second) = testsounds.steady()
            val rest = testsounds.STEADY - testsounds.CUT
            val url = _url(second)
            follow("gap", first, testsounds.STEADY, testsounds.CUT)
            play(first, testsounds.CUT)
            if (!until({ state, at, uri -> state == "PLAYING" && at > 0 })) {
                return Pair("failed", "untested")
            }
            var hasNext = capabilities.of(dev!!)["gapless"] != false
            var gapless = "no"
            if (hasNext) {
                try {
                    dev!!.call(AVT, "SetNextAVTransportURI", "InstanceID" to 0, "NextURI" to _url(second), "NextURIMetaData" to _meta(second, rest))
                } catch (e: UpnpError) {
                    hasNext = false
                    gapless = "failed"
                }
            }

            fun over(state: String, at: Double, uri: String): Boolean {
                return uri == url || state in listOf("STOPPED", "NO_MEDIA_PRESENT")
            }

            if (!until(::over, testsounds.CUT + STARTS)) {
                return Pair("failed", "untested")
            }
            val (state, _, uri) = look()
            if (uri != url || state in listOf("STOPPED", "NO_MEDIA_PRESENT")) {  // it does not go on by itself: the player does it, as with the music
                play(second, rest)
                val ok = until({ state, at, uri -> state == "PLAYING" && uri == url })
                return Pair(if (ok) "ok" else "failed", if (hasNext) "failed" else gapless)
            }
            _wait(4 * TICK)  // a little of the second one: the question comes once there was something to hear
            val said = question("steady")
            if (said == "replay") {
                return null
            }
            return if (said in listOf("steady", "gap")) Pair("ok", mapOf("steady" to "ok", "gap" to "gap").getValue(said)) else Pair("failed", "failed")
        }

        fun volume(): String {
            val why = capabilities.volumeOff(dev)
            if (why.isNotEmpty()) {
                return if (why == "none") "no" else "off"
            }
            val level = _level()
            if (level == null) {
                return "untested"
            }
            if (level < 4) {
                return "untested"  // nothing to lower
            }
            volumeBefore = level
            val settings = renderers.loadSettings()
            @Suppress("UNCHECKED_CAST") val lowered = if ("devicetest_volume" in settings) settings["devicetest_volume"] as Dict else dictOf()
            renderers.saveSettings("devicetest_volume" to dictOf(*lowered.pairs, dev!!.udn to level))
            follow("quieter", testsounds.seekTone(), SHOWN)
            play(testsounds.seekTone(), testsounds.SEEK_LENGTH)
            if (!until({ state, at, uri -> state == "PLAYING" && at >= 3 })) {  // long enough to know how loud it was
                return "untested"
            }
            val lower = level - maxOf(2, round(level * 0.3).toInt())
            _setVolume(dev!!, lower)
            val tone = this.tone; val began = this.began
            if (!tone.isNullOrEmpty() && began != null) {
                this.tone = dictOf(*tone.pairs, "cut" to round(time.monotonic() - began, 2))
            }
            var moved = false
            for (_ in 0 until 8) {
                _wait()
                if (_level() == lower) {
                    moved = true
                    break
                }
            }
            val heard = question("quieter")
            volumeBack()
            return if (moved && heard == "yes") "ok" else "failed"
        }

        fun _level(): Int? {
            val zone = streammagic.zone(dev!!)
            if (zone["volume_percent"] != null) {
                return zone.intOrNull("volume_percent")
            }
            try {
                return nearInt(dev!!.call(RC, "GetVolume", "InstanceID" to 0, "Channel" to "Master")["CurrentVolume"] ?: "")
            } catch (e: Exception) { if (e !is UpnpError && e !is ValueError) throw e
                return null
            }
        }

        fun volumeBack() {
            if (volumeBefore != null && giveVolumeBack(dev!!)) {
                volumeBefore = null
            }
        }

        fun screen(): String {
            val f = testsounds.seekTone()
            play(f, testsounds.SEEK_LENGTH)
            val said = question("screen")
            return mapOf("yes" to "ok", "no" to "failed")[said] ?: "no"  // else: it has no screen
        }

        fun standby(): String {
            if (!streammagic.supported(dev)) {
                return "no"
            }
            if (question("standby") != "yes") {
                return "skipped"
            }
            quiet()  // this check alone: the music may play
            try {
                streammagic.setPower(dev!!, false)
                _wait(ASLEEP)
            } finally {
                streammagic.setPower(dev!!, true)  // also when the test was stopped meanwhile
            }
            return "ok"
        }

        fun _step(name: String, does: () -> String) {
            step = name
            var out: String
            try {
                out = does()
            } catch (e: UpnpError) {
                print("  device test: $name: ${s(e)}", flush = true)
                out = "failed"
            }
            tone = null
            results[name] = out
        }

        fun stops(): String {
            if (only.isNotEmpty()) {  // nothing of ours plays yet
                play(testsounds.seekTone(), testsounds.SEEK_LENGTH)
                if (!until({ state, at, uri -> state == "PLAYING" && at >= 1 })) {
                    return "failed"
                }
            }
            return if (quiet()) "ok" else "failed"
        }

        fun steps() {
            val checks = linkedMapOf<String, (() -> String)?>(*
                testsounds.FORMATS.keys.map { fmt -> fmt to { format(fmt) } }.toTypedArray(),
                "pause" to ::pause,
                "seek" to ::seek,
                "next" to null,   // two results
                "volume" to ::volume,
                "screen" to ::screen,
                "stop" to ::stops,
                "standby" to ::standby,
            )
            for ((name, does) in checks) {
                if (only.isNotEmpty() && name !in _with(only)) {
                    continue
                }
                if (does != null) {
                    _step(name, does)
                } else {
                    _nextStep()
                }
            }
        }

        fun _nextStep() {
            step = "next"
            try {
                val (resultsnext_, resultsgapless_) = next(); results["next"] = resultsnext_; results["gapless"] = resultsgapless_
            } catch (e: UpnpError) {
                print("  device test: next: ${s(e)}", flush = true)
                results["next"] = "failed"; results["gapless"] = "untested"
            }
            tone = null
        }

        fun go() {
            var end = "done"
            try {
                steps()
                verdict = verdict(results, capabilities.of(dev!!))
                save(this)
            } catch (e: Stopped) {
                end = "stopped"
            } catch (e: Throwable) { if (e is BaseException) throw e
                print("  device test: ${repr(e)}", flush = true)
                end = "error"; error = str(e)
            } finally {
                _giveBack()
                state = end
                ended.set()
            }
        }

        fun _giveBack() {
            try {
                volumeBack()
            } catch (e: Throwable) { if (e is BaseException) throw e
                print("  device test: the volume: ${s(e)}", flush = true)
            }
            val back = calibrate.Restore(pl, saved)
            try {
                calibrate._restore(back)
            } finally {
                pl!!.testing = false; pl!!.calibrating = false
                pl!!._wake.set()
            }
        }
    }

    /** The results one check gives. */
    fun _with(step: String): List<String> {
        return if (step in listOf("next", "gapless")) listOf("next", "gapless") else listOf(step)
    }

    fun _setVolume(dev: Device, level: Int) {
        if (streammagic.supported(dev)) {
            streammagic.setVolume(dev, level)
        } else {
            dev.call(RC, "SetVolume", "InstanceID" to 0, "Channel" to "Master", "DesiredVolume" to level)
        }
    }

    /** A test that a restart cut short left this device at a lower volume. */
    fun leftVolume(udn: String): Boolean {
        val kept = renderers.loadSettings()["devicetest_volume"]
        return (kept is Map<*, *>) && udn in kept
    }

    fun giveVolumeBack(dev: Device): Boolean {
        @Suppress("UNCHECKED_CAST") val kept = LinkedHashMap((renderers.loadSettings()["devicetest_volume"] or { dictOf() }) as Dict)
        val level = kept.remove(dev.udn)
        if ((level is Int || level is Long) && long(level) in 0..100) {
            try {
                _setVolume(dev, int(level))
            } catch (e: UpnpError) {
                print("  the volume of ${s(dev.name)} before the test could not be put back: ${s(e)}", flush = true)
                return false  // kept: tried again when it answers
            }
        }
        renderers.saveSettings("devicetest_volume" to kept)
        return true
    }

    fun verdict(results: Map<*, *>, can: Dict): String {
        if (results.get("stop") == "failed" || "ok" !in listOf(results.get("flac"), results.get("mp3")) || "failed" in listOf(results.get("flac"), results.get("mp3"))) {
            return "problems"
        }
        if (REQUIRED.any { step -> results.get(step) != "ok" }) {
            return "limits"
        }
        val says = ((can["formats"] or { listOf<Any?>() }) as Iterable<*>).toSet()
        val broken = results.filter { (s, r) -> r == "failed" && (s !in listOf("aiff", "hires", "screen") || s in says || s == "hires" && "flac" in says) }.map { (s, r) -> s }
        return if (broken.isNotEmpty()) "limits" else "pass"
    }

    // ── what was found, kept for the page and for the report ──

    fun save(run: Run) {
        val dev = run.dev!!
        @Suppress("UNCHECKED_CAST") val kept = LinkedHashMap((renderers.loadSettings()["device_tests"] or { dictOf() }) as Dict)
        kept[dev.udn] = dictOf(
            "test" to TEST,
            "at" to long(time.time()),
            "app" to config.VERSION,
            "maker" to dev.manufacturer,
            "model" to dev.model,
            "number" to dev.modelNumber,
            "firmware" to streammagic.firmware(dev),
            "verdict" to run.verdict,
            "steps" to STEPS.associate { s -> s to (run.results[s] ?: "untested") }.toMutableMap(),
            "formats" to (capabilities.of(dev)["formats"] or { listOf<Any?>() }),
            "counts" to (if (run.wholeSeconds) "seconds" else "fractions"),
        )
        renderers.saveSettings("device_tests" to kept)
    }

    fun last(udn: String): Dict? {
        val kept = renderers.loadSettings()["device_tests"]
        val found = if (kept is Map<*, *>) kept[udn] else null
        @Suppress("UNCHECKED_CAST") return if (found is Map<*, *>) found as Dict else null
    }

    /** The page opened the form on GitHub with this test's report. Whether it was sent there is not known here. */
    fun reported(udn: String) {
        @Suppress("UNCHECKED_CAST") val kept = LinkedHashMap((renderers.loadSettings()["device_tests"] or { dictOf() }) as Dict)
        if (kept[udn] is Map<*, *>) {
            @Suppress("UNCHECKED_CAST")
            kept[udn] = dictOf(*(kept[udn] as Dict).pairs, "reported" to long(time.time()))
            renderers.saveSettings("device_tests" to kept)
        }
    }

    // ── for the page ──────────────────────────────────────────

    /** The last whole test, for one check done again. UpnpError when it is about something else by now. */
    fun _toRedo(dev: Device, step: String): Dict {
        val before = last(dev.udn)
        if (step !in STEPS || before.isNullOrEmpty() || !eq(before["test"], TEST)) {
            throw UpnpError("do the whole test first")
        }
        val firmware = streammagic.firmware(dev)
        if (before["app"] != config.VERSION || firmware.isNotEmpty() && firmware != before["firmware"]) {  // one report is about one version
            val updated = if (before["app"] == config.VERSION) dev.name else "Wax Player"
            throw UpnpError("${s(updated)} was updated since that test: test everything again")
        }
        return before
    }

    /** End a test whose page was reloaded or closed. One that a page still follows goes on. */
    fun _endLeft(udn: String) {
        val old: Run?
        _lock.hold {
            old = _runs[udn]
        }
        if (old != null && !old.ended.isSet() && (old.stopAsked || time.time() - old.seen > LEFT)) {
            old.stopAsked = true
            old.answered.set()
            old.ended.wait(20)  // the music and the volume are given back first
        }
    }

    /** The whole test, or one check of it again. */
    fun start(udn: String, step: String = ""): Dict {
        // it imports this module

        val dev = renderers.get(udn)
        if (dev == null || udn.startsWith("browser:")) {
            throw UpnpError("device not found, search again")
        }
        if (sonos.roomNames(udn).isNotEmpty()) {  // every room would beep, and the result would be about none of them
            throw UpnpError("${s(dev.name)} is a group of rooms: play in one room only to test it")
        }
        _endLeft(udn)
        val pl = player.zone(udn)
        pl.lock.hold {
            if (pl.device !== dev) {
                pl.device = dev; pl.connected = false
            }
            if (pl.calibrating) {
                throw UpnpError("${s(dev.name)} is being tested or calibrated from another page: finish that first")
            }
        }
        capabilities.look(dev)
        pl.pollOnce()
        val before = if (step.isNotEmpty() && pl.connected && !pl.standby) _toRedo(dev, step) else null
        val run: Run
        pl.lock.hold {
            if (pl.calibrating) {
                throw UpnpError("${s(dev.name)} is being tested or calibrated from another page: finish that first")
            }
            if (pl.standby) {
                throw UpnpError("${s(dev.name)} is asleep: wake it first")
            }
            if (!pl.connected) {
                throw UpnpError("${s(dev.name)} does not answer")
            }
            if (pl.external && pl._busy()) {
                throw UpnpError("${s(dev.name)} plays from another source: stop it first, it could not be given back")
            }
            run = Run(pl, dev, calibrate._savedState(pl), step, before)
            pl._asking = null  // as in calibrate.start
            pl.testing = true; pl.calibrating = pl.testing
            pl.lev.cancel()
            pl._closeListen("stopped")
            pl.listenEntry = null
            pl._started += 1
        }
        _lock.hold {
            _runs[udn] = run
        }
        threading.Thread(target = { run.go() }, name = "device-test", daemon = true).start()
        return run.json()
    }

    fun _runOf(udn: String, token: String): Run {
        val run: Run?
        _lock.hold {
            run = _runs[udn]
        }
        if (run == null || !secrets.compareDigest(run.token.encode(), token.encode())) {
            throw ValueError("no such test")
        }
        return run
    }

    fun status(udn: String, token: String): Dict {
        val run = _runOf(udn, token)
        run.seen = time.time()
        return run.json()
    }

    fun answer(udn: String, token: String, ask: String, value: String): Dict {
        val run = _runOf(udn, token)
        run.seen = time.time()
        val asked = run.ask
        if (!asked.isNullOrEmpty() && asked["id"] == ask) {  // else an answer to a question that is over
            run.answer = value.cut(0, 20)
            run.answered.set()
        }
        return run.json()
    }

    fun stop(udn: String, token: String): Dict {
        val run = _runOf(udn, token)
        run.stopAsked = true
        run.answered.set()
        run.ended.wait(20)  // longer than a slow request to the device
        return run.json()
    }
}
