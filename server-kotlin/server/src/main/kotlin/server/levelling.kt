package server

import base.*
import kotlin.math.abs
import server.upnp.*
import server.upnp.device.RC
import server.upnp.device.UpnpError

/**
 * wax-player: volume levelling between albums (album gain), through the device's own volume
 * Files are never changed. When an album starts, the device's volume is set to the listener's volume plus that album's
 * gain (server/loudness.py: loud albums down, quiet ones up a little), within the device's max volume. Within an album
 * (each disc of a set the owner made is one: their levels can be far apart) the volume never moves: gapless albums and continuous mixes are untouched.
 *
 * The listener's volume (`base`, dB) is what the device's volume would be without levelling: the knob, the app or the
 * WiimKnob move it, and the next album is levelled from there. Right after wax-player set the volume (SETTLE s) a reading
 * corrects the gain actually applied (the device's dB per step is only estimated where it was never seen); later readings
 * move the base.
 *
 * When an album starts: at once when wax-player starts it (before Play), at the predicted end of the previous album when
 * the device goes on by itself (gapless: the precise position clock and the device's sound delay time it), or when a
 * poll first sees it. The gain applied is kept in settings (per device), so a restart in the middle of an album does not
 * take the gain for the listener's volume. */
object levelling {
    val RETIME = 0.5  // seconds: an album's end that moved by more than this is timed again
    var SETTLE = 3.0  // seconds after wax-player set the volume: readings are its own change, not the knob
    // What a volume reading and a gain can be. A device once reported a volume of about 21 million dB (a placeholder for
    // "unknown"): taken as a reading, it became the saved gain, and every album start then set the volume to its lowest.
    val DB_RANGE = Pair(-120.0, 30.0)
    val MIN_GAIN = -24.0  // the loudest masters need about -12 dB; the boost is capped by loudness.MAX_BOOST

    fun _plausibleDb(db: Double?): Boolean {
        return db != null && db >= DB_RANGE.first && db <= DB_RANGE.second
    }

    fun _plausibleGain(gain: Double): Boolean {
        return gain in MIN_GAIN - 1.0..loudness.MAX_BOOST + 1.0
    }

    /** Off for a client outside, also when it is on for it at home: it takes its volume along, turned down already, and would be levelled twice. */
    fun enabled(udn: String): Boolean {
        return truthy(renderers.loadSettings().dict("levelling", dictOf()).get(udn, false))
    }

    fun setEnabled(udn: String, on: Boolean) {
        renderers._lock.hold {
            val allOn = LinkedHashMap(renderers.loadSettings().dict("levelling", dictOf()))
            if (on) {
                allOn[udn] = true
            } else {
                allOn.remove(udn)
            }
            renderers.saveSettings("levelling" to allOn)
        }
    }

    fun anyEnabled(): Boolean {
        return renderers.loadSettings().dict("levelling", dictOf()).values.any { truthy(it) }
    }

    fun _saved(udn: String): Dict {
        return renderers.loadSettings().dict("levelling_applied", dictOf()).dict(udn, dictOf())
    }

    fun _save(udn: String, albumKey: String, gain: Double) {
        renderers._lock.hold {
            val allApplied = LinkedHashMap(renderers.loadSettings().dict("levelling_applied", dictOf()))
            allApplied[udn] = dictOf("album_key" to albumKey, "gain" to round(gain, 2))
            renderers.saveSettings("levelling_applied" to allApplied)
        }
    }

    /** The levelling of one zone (one device). */
    class Leveller(pl: player.Player) {
        var pl: player.Player = pl
        @Volatile var albumKey: String? = null  // the album the volume is levelled for
        @Volatile var seen: Pair<Long?, String?> = Pair(null, null)  // the queue entry of the last reading, and its album
        @Volatile var gain = 0.0  // dB applied now (0: none)
        @Volatile var carried = false  // that gain is of the album this one was before (`_regrouped`): set anew when it is started again
        @Volatile var base: Double? = null  // the listener's volume, in dB
        @Volatile var setAt = 0.0
        @Volatile var status = "off"  // off, ready, measuring, unknown, no_volume
        @Volatile var timerFor: Long? = null  // the queue entry whose start a timer waits for
        @Volatile var _timer: threading.Timer? = null
        var _timerAt = 0.0  // when it fires
        var lock = threading.RLock()

        fun _udn(): String {
            return pl.device?.udn ?: ""
        }

        fun on(): Boolean {
            return pl.device != null && enabled(_udn()) && capabilities.levellingOff(pl.device).isEmpty()
        }

        // ── readings ──────────────────────────────────────────

        /** A poll's reading of the device's volume, the album it plays and its queue entry. */
        fun observe(step: Int?, db: Double?, albumKey: String?, position: Double, entry: Long? = null) {
            _regrouped(entry, albumKey)
            if (!_plausibleDb(db)) {
                return  // no reading, or not a volume (a device's placeholder)
            }
            lock.hold {
                if (!_plausibleGain(this.gain) || base != null && !_plausibleDb(base)) {
                    base = null; this.gain = 0.0  // a bad number from before: start again from this reading
                }
                if (base == null) {  // first reading: after a restart, the device's volume still holds the gain set last
                    val saved = _saved(_udn())
                    val gain: Any? = if (saved.isNotEmpty()) saved.get("gain", 0.0) else 0.0
                    if (saved.isNotEmpty() && on() && (gain is Number || gain is Boolean) && _plausibleGain(float(gain))) {
                        this.gain = float(gain)
                        if (!albumKey.isNullOrEmpty() && eq(saved["album_key"], albumKey)) {
                            this.albumKey = albumKey  // the same album plays on: nothing to change
                        }
                    }
                    base = db!! - this.gain
                } else if (time.time() - setAt < SETTLE) {
                    if (_plausibleGain(db!! - base!!)) {
                        this.gain = db - base!!  // what our change really gave (the dB per step is often estimated)
                    }
                } else {
                    base = db!! - this.gain  // the knob, the app: the listener's new volume
                }
            }
            if (on() && !albumKey.isNullOrEmpty() && albumKey != this.albumKey && position >= 0.0) {
                albumStarts(albumKey)  // an album the player did not start itself (another page, the device)
            }
        }

        /** What plays may become part of another album while it plays (discs made one, or taken apart): its volume stays, also when the
         * new album has another gain. What was timed for the next one is timed again. */
        fun _regrouped(entry: Long?, albumKey: String?) {
            lock.hold {
                val before = seen; seen = Pair(entry, albumKey)
                if (entry == null || albumKey.isNullOrEmpty() || before.first != entry || before.second in listOf(null, albumKey) || this.albumKey != before.second) {
                    return
                }
                this.albumKey = albumKey; carried = true
                cancel()
                if (on()) {
                    _save(_udn(), albumKey, gain)
                }
            }
        }

        // ── changes ───────────────────────────────────────────

        /** Set the device's volume for this album (the listener's volume + its gain). */
        fun albumStarts(albumKey: String) {
            lock.hold {
                if (!on()) {
                    this.status = "off"
                    return
                }
                if (base == null) {
                    this.status = "no_volume"  // the device's volume is not known yet: next album
                    return
                }
                var (gain, status) = loudness.albumGain(albumKey)
                this.status = status
                this.albumKey = albumKey; carried = false
                if (gain == null) {
                    gain = 0.0  // not measured yet: the listener's volume as it is
                }
                _apply(gain, albumKey)
            }
        }

        /** What starts has no loudness of its own (an episode): the listener's volume as it is. */
        fun nothingToLevel() {
            lock.hold {
                cancel()
                if (on() && abs(gain) >= 0.5) {
                    _apply(0.0, null)
                }
                albumKey = null; carried = false
            }
        }

        fun _apply(gain: Double, albumKey: String?) {
            var gain = gain
            val dev = pl.device
            val udn = _udn()
            val top = renderers.maxVolume(udn)
            gain = maxOf(MIN_GAIN, minOf(loudness.MAX_BOOST, gain))
            if (!_plausibleDb(base)) {
                status = "no_volume"
                return
            }
            val step = renderers.stepForDb(udn, base!! + gain, top)
            if (step == null) {
                status = "no_volume"
                return
            }
            try {
                if (streammagic.supported(dev)) {
                    streammagic.setVolume(dev!!, step)
                } else if (dev!!.has(RC)) {
                    dev.call(RC, "SetVolume", "InstanceID" to 0, "Channel" to "Master", "DesiredVolume" to step)
                } else {
                    status = "no_volume"
                    return
                }
            } catch (e: UpnpError) {
                pl.error = str(e)
                return
            }
            pl.volumeIs(step)
            setAt = time.time()
            val db = renderers.dbAtStep(udn, step)
            this.gain = if (db != null && _plausibleGain(db - base!!)) db - base!! else gain
            _save(udn, albumKey ?: "", this.gain)
        }

        /** Level for this album at time `at` (the end of the previous album as heard), once per queue entry. Asked at every poll:
         * an end that moved (a seek on the device itself) is timed again. */
        fun schedule(entry: Long, albumKey: String, at: Double) {
            lock.hold {
                if (!on()) {
                    return
                }
                if (timerFor == entry && (_timer == null || abs(at - _timerAt) < RETIME)) {
                    return  // done already, or waiting for that time
                }
                if (_timer != null) {
                    _timer!!.cancel()
                }
                timerFor = entry; _timerAt = at
                _timer = threading.Timer(maxOf(0.0, at - time.time()), { _atBoundary(entry, albumKey) })
                _timer!!.daemon = true
                _timer!!.start()
            }
        }

        /** The timer: the previous album ends now, as heard. Not when the music paused or stopped meanwhile, when another source
         * is on (its volume is not ours to change), or when that album is no longer what comes next: a poll times it again. */
        fun _atBoundary(entry: Long, albumKey: String) {
            val goesOn = pl.reaches(entry)
            lock.hold {
                if (timerFor != entry || _timer !== threading.currentThread()) {
                    return  // timed again, or called off, since
                }
                _timer = null
                if (!goesOn) {
                    timerFor = null
                    return
                }
            }
            albumStarts(albumKey)
        }

        fun cancel() {
            lock.hold {
                if (_timer != null) {
                    _timer!!.cancel()
                }
                _timer = null; timerFor = null
            }
        }

        /** Levelling turned off: the listener's own volume back. */
        fun turnedOff() {
            lock.hold {
                cancel()
                if (base != null && abs(gain) >= 0.5 && pl.device != null) {
                    _apply(0.0, albumKey)
                }
                gain = 0.0; albumKey = null; status = "off"
            }
        }

        fun json(): Dict {
            return dictOf("on" to on(), "gain_db" to (if (albumKey != null) round(gain, 1) else null), "status" to (if (on()) status else "off"))
        }
    }
}
