package server

import base.*
import kotlin.math.abs
import server.player.PositionClock
import server.upnp.*
import server.upnp.device.AVT
import server.upnp.device.UpnpError
import server.upnp.device.seconds
import server.upnp.didl.didl

/**
 * wax-player: timing calibration of the VU meters, per device
 * The meters follow the device's position, but a device keeps some sound before its speakers play it. To measure that
 * delay, a click track plays on the device and the listener taps along with the beat (a steady beat: taps then land
 * within a few hundredths of a second of what the ear hears, where reacting to a single sound would add about 200 ms of
 * reaction time). Each tap, on the server's clock, minus the moment the device's count passes that click, is one delay;
 * the median is the result, saved as the device's meter timing if the listener wants.
 *
 * While it runs, the device's player stops polling (Player.calibrating): the click is not "another source", no queue
 * moves on, nothing is recorded. This module times the device itself with a PositionClock. Afterwards the music comes
 * back as it was: playing from where it stopped, paused there, or nothing.
 *
 * The click file is made here (stdlib wave), once, in data/calibration/: LEAD seconds of quiet, then CLICKS clicks one
 * second apart, every fourth one higher, like a metronome. Never added to the library, never in the history. */
object calibrate {
    val RATE = 44100
    val LEAD = 4  // seconds of quiet before the first click: the position clock narrows meanwhile
    val CLICKS = 16
    val LENGTH = LEAD + CLICKS + 1  // seconds
    val SETTLE_TAPS = 4  // the first taps, while the listener finds the rhythm, are not counted
    val MIN_TAPS = 6
    val MAX_SPREAD = 0.06  // seconds (median absolute deviation): above, the taps were too irregular to trust
    val FORMAT = "1"
    val CLICK_TIMES = (0 until CLICKS).map { i -> float(LEAD + i) }

    val _lock = threading.Lock()
    val _making = threading.Lock()  // the click file: two that want it at once would write over each other
    var _runs = sharedMap<String, Run>()  // udn -> the calibration running on that device

    /** The click track, written once. */
    fun clickFile(): Path {
        val dest = config.DATA_DIR / "calibration" / "clicks-$FORMAT.wav"
        _making.hold {
            if (!dest.exists()) {
                _makeClicks(dest)
            }
        }
        return dest
    }

    fun _makeClicks(dest: Path) {
        val total = LENGTH * RATE
        val clickLen = int(0.03 * RATE)
        val frames = ByteArray(total * 4)
        val starts = CLICK_TIMES.withIndex().associate { (i, t) -> int(t * RATE) to i }.toMutableMap()
        var current: Int? = null; var phaseStart = 0
        for (n in 0 until total) {
            if (n in starts) {
                current = starts[n]!!; phaseStart = n
            }
            var v = 0.0
            if (current != null && n - phaseStart < clickLen) {
                val k = n - phaseStart
                val freq = if (current.mod(4) == 0) 1760.0 else 1320.0
                v = 0.8 * math.exp(-k / (0.004 * RATE)) * math.sin(truediv(2 * math.pi * freq * k, RATE))  // sharp onset at the beat
            }
            val s = int(maxOf(-1.0, minOf(1.0, v)) * 32767)
            struct.pack("<hh", s, s).copyInto(frames, n * 4)
        }
        dest.parent.mkdir(parents = true, existOk = true)
        val tmp = dest.withSuffix(".tmp")
        with_(wave.open(str(tmp), "wb")) { w ->
            w.setnchannels(2)
            w.setsampwidth(2)
            w.setframerate(RATE)
            w.writeframes(frames)
        }
        tmp.replace(dest)
    }

    /** Seconds between each tap and the click it goes with, for a track that started at `start` (device count 0). */
    fun delays(taps: List<Double>, start: Double): List<Double> {
        val out: MutableList<Double> = mutableListOf()
        for ((i, t) in taps.sorted().withIndex()) {
            if (i < SETTLE_TAPS) {
                continue
            }
            val pos = t - start
            val click = kotlin.math.floor(pos + 0.3)  // the click this tap goes with: up to 300 ms early, up to 700 ms late
            if (LEAD <= click && click < LEAD + CLICKS) {
                out.add(pos - click)
            }
        }
        return out
    }

    fun summary(ds: List<Double>): Dict {
        if (ds.isEmpty()) {
            return dictOf("taps" to 0, "delay_ms" to null, "spread_ms" to null, "ok" to false)
        }
        val med = statistics.median(ds)
        val mad = statistics.median(ds.map { d -> abs(d - med) })
        return dictOf(
            "taps" to len(ds),
            "delay_ms" to round(med * 1000),
            "spread_ms" to round(mad * 1000),
            "ok" to (len(ds) >= MIN_TAPS && mad <= MAX_SPREAD),
        )
    }

    /** What [_restore] takes: Python's `Run | Restore`. */
    interface Back {
        var pl: server.player.Player?
        var saved: Dict
        var state: String
        var error: String
        var ended: threading.Event
    }

    class Run(pl: server.player.Player?, saved: Dict) : Back {
        // the player module imports this one

        override var pl = pl
        var token = secrets.tokenHex(8)
        override var saved = saved
        var clock = PositionClock()
        var taps = sharedList<Double>()
        var started = time.time()
        @Volatile override var state = "starting"  // starting, playing, done, error
        @Volatile override var error = ""
        var done = threading.Event()  // asked to stop
        override var ended = threading.Event()  // the music is back

        /** When the click track started on the device's count (the middle of the clock's window). */
        fun startTime(): Double? {
            val pos = clock.position(0.0)
            return if (pos == null) null else -pos
        }

        fun result(): Dict {
            val start = startTime()
            val out = summary(if (start != null) delays(taps, start) else listOf())
            val w = clock.window
            return dictOf(
                "token" to token,
                "state" to state,
                "error" to error,
                "position" to (if (w != null) round(w.position(time.time()), 3) else null),
                "clicks" to CLICK_TIMES,
                "length" to LENGTH,
                "precision_ms" to (if (w != null) round(w.spread() * 1000) else null), *
                out.pairs,
            )
        }
    }

    /** What _restore needs of a run, for the device test (server/devicetest.py). */
    class Restore(pl: server.player.Player?, saved: Dict) : Back {
        override var pl = pl; override var saved = saved; override var state = "playing"; override var ended = threading.Event()
        override var error = ""
    }

    /** (lock held) What plays now, to give it back afterwards. */
    fun _savedState(pl: server.player.Player): Dict {
        val ours = !pl.external && 0 <= pl.index && pl.index < len(pl.queue)
        var mode = ""
        if (ours && pl.transport in listOf("PLAYING", "TRANSITIONING")) {
            mode = "play"
        } else if (ours && pl.transport == "PAUSED_PLAYBACK") {
            mode = "pause"
        }
        var at = pl.goesOnFrom()
        var pos: Double? = null
        if (mode == "play" && at == pl.position && pl.clock.position(time.time()).also { pos = it } != null) {
            at = pos!!
        }
        // the listen goes on afterwards: what was heard still counts towards one play, not a second one
        val listen = dictOf("entry" to pl.listenEntry, "listened" to pl.listened, "counted" to pl.counted)
        return dictOf("mode" to mode, "entry" to (if (ours) pl.queue[pl.index].entry else null), "at" to at, "listen" to listen)
    }

    /** Play the click track on the zone's device; the run times it in the background until finish() or the end. */
    fun start(pl: server.player.Player): Dict {
        val dev = pl._dev()
        val run: Run
        _lock.hold {  // checked and registered at once: two quick Starts make one run
            if (dev.udn in _runs && _runs[dev.udn]!!.state in listOf("starting", "playing")) {
                throw ValueError("a calibration is already running on this device")
            }
            pl.lock.hold {
                if (pl.testing) {
                    throw ValueError("a device test is running on this device")
                }
                run = Run(pl, _savedState(pl))
                pl._asking = null  // an episode whose publisher was asked: it begins when the music comes back
                pl.calibrating = true  // its poll thread leaves the device alone until the end
                pl._closeListen("stopped")  // what was heard stays in the history; Play resumes from there
                pl.listenEntry = null
                pl._started += 1
            }
            _runs[dev.udn] = run
        }
        try {
            val url = "${s(pl._baseUrl())}/calibration/clicks.wav"
            val meta = didl(url, "audio/wav", "Timing clicks", "Wax Player", "Calibration", "", LENGTH.toDouble(), itemId = "calibration")
            clickFile()
            dev.call(AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to url, "CurrentURIMetaData" to meta)
            dev.call(AVT, "Play", "InstanceID" to 0, "Speed" to "1")
        } catch (e: Exception) { if (e !is UpnpError && e !is OSError) throw e
            run.state = "error"; run.error = str(e)
            _restore(run)
            throw UpnpError("could not play the clicks: ${s(e)}")
        }
        run.state = "playing"
        threading.Thread(target = { _follow(run) }, name = "calibration", daemon = true).start()
        return run.result()
    }

    /** Time the device's position while the clicks play (as the player does), then give the music back. */
    fun _follow(run: Run) {
        val pl = run.pl!!
        val dev = pl.device!!
        try {
            while (!run.done.isSet() && time.time() - run.started < LENGTH + 8) {
                val pos: Double
                val at: Double
                val spread: Double
                val playing: Boolean
                if (browser.isBrowser(dev)) {
                    val page = dev as browser.BrowserDevice
                    pos = page.position; at = page.reportedAt; spread = 0.02
                    playing = page.transport == "PLAYING"
                } else {
                    val asked = time.time()
                    val info = dev.call(AVT, "GetTransportInfo", "InstanceID" to 0)
                    val p = dev.call(AVT, "GetPositionInfo", "InstanceID" to 0)
                    val answered = time.time()
                    pos = seconds(p["RelTime"] ?: "").toDouble(); at = (asked + answered) / 2; spread = (answered - asked) / 2
                    playing = info["CurrentTransportState"] == "PLAYING"
                }
                if (playing) {
                    run.clock.observe("clicks", pos, at, spread)
                    if (pos >= LENGTH - 0.5) {
                        break  // the end of the clicks
                    }
                } else if (run.clock.window != null && time.time() - run.started > 3) {
                    break  // stopped on the device (its remote, the app)
                }
                val w = run.clock.window
                val tick = if (w != null && w.spread() > 0.02) w.nextTick(time.time() + 0.6) else null
                val wait = if (tick != null && tick != 0.0) minOf(1.6, maxOf(0.3, tick - time.time())) else 1.0
                run.done.wait(wait)
            }
        } catch (e: UpnpError) {
            run.error = str(e)
        } finally {
            _restore(run)
        }
    }

    /** A tap, at server time `at` (the page converts its own clock). */
    fun tap(pl: server.player.Player, token: String, at: Double): Dict {
        var at = at
        val run = _runOf(pl, token)
        at = float(at)
        if (!math.isfinite(at) || abs(at - time.time()) > 60) {
            throw ValueError("a tap's time must be now, on the server's clock")
        }
        if (run.state == "playing") {
            run.taps.add(at)
        }
        return run.result()
    }

    /** Stop the clicks now (the listener is done, or left) and give the music back. */
    fun finish(pl: server.player.Player, token: String): Dict {
        val run = _runOf(pl, token)
        run.done.set()
        run.ended.wait(15)  // longer than a slow request to the device
        return run.result()
    }

    fun status(pl: server.player.Player, token: String): Dict {
        return _runOf(pl, token).result()
    }

    /** Save the measured delay as the device's meter timing. */
    fun save(pl: server.player.Player, token: String): Dict {
        val run = _runOf(pl, token)
        val res = run.result()
        if (res["delay_ms"] == null) {
            throw ValueError("no delay measured")
        }
        renderers.setMeterSettings(pl.device!!.udn, "delay_ms" to maxOf(-2000, minOf(2000, nearInt(res["delay_ms"]))))
        return res
    }

    fun _runOf(pl: server.player.Player, token: String): Run {
        val run: Run?
        _lock.hold {
            run = if (pl.device != null) _runs[pl.device!!.udn] else null
        }
        if (run == null || run.token != token) {
            throw ValueError("no such calibration")
        }
        return run
    }

    /** The clicks stop; the music comes back as it was (playing from where it was, paused there, or nothing). */
    fun _restore(run: Back) {
        val pl = run.pl!!
        val dev = pl.device
        pl.lock.hold {
            if (run.state in listOf("done")) {
                run.ended.set()
                return
            }
            try {
                try {
                    if (dev != null) {
                        dev.call(AVT, "Stop", "InstanceID" to 0)
                    }
                } catch (e: UpnpError) {
                    // nothing
                }
                val saved = run.saved
                // the queue may be a shorter one meanwhile: by its entry, and nothing when that is gone
                val index = pl.queue.withIndex().filter { (i, e) -> eq(e.entry, saved["entry"]) }.map { (i, e) -> i }.firstOrNull() ?: -1
                pl._started += 1
                pl.clock.reset()
                try {
                    if (saved["mode"] == "play" && index >= 0) {
                        pl._playAt(index)
                        val listen = saved.dict("listen")
                        if (eq(listen["entry"], pl.queue[index].entry)) {  // the same listen goes on: no second play
                            pl.listenEntry = listen.longOrNull("entry"); pl.listened = listen.num("listened"); pl.counted = listen["counted"] as Boolean
                        }
                        if (saved.num("at") >= 1) {
                            pl._seekOncePlaying(saved.num("at"))
                        }
                    } else if (saved["mode"] == "pause" && index >= 0) {
                        val (url, meta) = pl._item(index)
                        dev!!.call(AVT, "SetAVTransportURI", "InstanceID" to 0, "CurrentURI" to url, "CurrentURIMetaData" to meta)
                        pl.transport = "STOPPED"; pl.userStopped = true; pl.position = saved.num("at")
                        pl.index = index
                    } else {
                        pl.transport = "STOPPED"; pl.userStopped = true
                    }
                } catch (e: UpnpError) {
                    pl.error = str(e)
                }
            } catch (e: Throwable) { if (e is BaseException) throw e
                run.state = "error"; run.error = str(e)
                throw e
            } finally {  // whatever fails, the device takes commands again
                pl.calibrating = false
                if (run.state != "error") {
                    run.state = "done"
                }
                run.ended.set()
                pl._wake.set()
            }
        }
    }
}
