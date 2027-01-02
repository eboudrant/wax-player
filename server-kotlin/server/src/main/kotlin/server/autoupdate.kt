package server

import base.*
import base.datetime.datetime
import base.datetime.timedelta
import kotlin.math.abs

/** Install new versions by itself (Settings > Updates, docs/auto-update.md). Off until the owner turns it on.
 *
 * Once a minute: is it the hour, and has nothing played for an hour? Then, once a night, GitHub is asked for the latest release, and what that
 * release says of itself is read again and its signature checked. It is installed only when it is not a large change for the version that runs,
 * has been the latest one for a day (or is urgent), and did not fail here before. The launcher does the rest, as for the Update button. */
object autoupdate {
    val DEFAULT_TIME = "04:00"  // after the daily backup (03:30)
    val WINDOW = 2 * 3600  // seconds from that time: when something plays, it waits that long, then for the next night
    var QUIET = 3600  // nothing has played for this long
    var REST = 24 * 3600  // a release has to have been the latest one for this long, unless it is urgent
    val RETRY = 1800  // GitHub did not answer: again in the same night
    val TIME_RE = re.compile("""([01]\d|2[0-3]):[0-5]\d""")

    @Volatile var _heard = time.time()  // when something last played, as far as this server knows: not before its start
    @Volatile var _night = 0.0  // the night (its start) that is over: installed, or nothing to install
    @Volatile var _again = 0.0

    fun settings(): Dict {
        val s = renderers.loadSettings()
        val at = s["auto_update_time"]
        return dictOf(
            "on" to (s["auto_update"] == true),
            "time" to (if ((at is String) && truthy(TIME_RE.fullmatch(at))) at else DEFAULT_TIME),
            "not" to updates.plain(s["auto_update_not"] as? String ?: ""),   // "Not this one"
            "last" to (if (s["auto_update_last"] is Map<*, *>) s["auto_update_last"] else dictOf()),
        )
    }

    fun save(on: Any? = null, at: Any? = null) {
        val changes = dictOf()
        if (on != null) {
            if (truthy(on) && !available()) {
                throw updates.UpdateError("this server cannot update itself, or does not ask for new versions", 409)
            }
            changes["auto_update"] = truthy(on)
        }
        if (at != null) {
            if (!truthy(TIME_RE.fullmatch(str(at)))) {
                throw updates.UpdateError("time must be HH:MM")
            }
            changes["auto_update_time"] = str(at)
        }
        renderers.saveSettings(*changes.pairs)
        _night = 0.0  // another hour is another night
    }

    /** "Not this one": the latest release waits for a click, the next one does not. */
    fun leave(version: String) {
        if (!truthy(updates.parse(version)) || version != updates.public().str("latest")) {
            throw updates.UpdateError("only the latest release can be left out", 409)
        }
        renderers.saveSettings("auto_update_not" to version)
    }

    fun available(): Boolean {
        return truthy(updates.parse(config.VERSION)) && launch.present() && launch.off().isEmpty() && updates.enabled() && updates.OWN.isEmpty()  // Not as Python: a server with versions of its own gets each by hand
    }

    // ── when ──────────────────────────────────────────────────

    /** The start of the last night's window before `now` (local time, so that the clocks may change). */
    fun window(now: Double, at: String): Double {
        val (hh, mm) = at.split(":").map { int(it) }
        val day = datetime.fromtimestamp(now)
        var start = day.replace(hour = hh, minute = mm, second = 0, microsecond = 0)
        if (start.timestamp() > now) {
            start = (day - timedelta(days = 1)).replace(hour = hh, minute = mm, second = 0, microsecond = 0)
        }
        return start.timestamp()
    }

    /** The first window that is open at `after`, or opens later. */
    fun nextWindow(after: Double, at: String): Double {
        val start = window(after, at)
        if (after < start + WINDOW) {
            return start
        }
        val (hh, mm) = at.split(":").map { int(it) }
        return (datetime.fromtimestamp(start) + timedelta(days = 1)).replace(hour = hh, minute = mm).timestamp()
    }

    /** Notes whether something plays; True when nothing has for an hour. */
    fun listen(now: Double): Boolean {
        if (player.anythingPlays()) {
            _heard = now
        }
        return now - _heard >= QUIET
    }

    /** A scan, a backup or a restore is under way. */
    fun working(): Boolean {
        return truthy(scanner.state()["running"]) || truthy(backup.status()["running"]) || backup.restoreWaits()
    }

    // ── what ──────────────────────────────────────────────────

    /** Why the latest release (`s`, updates.public()) is not installed by itself: '' when it can be. large: a large change, or a release that
     * does not say, signed, what it is; base: needs a new image; failed, left: it did not start here, or the owner went back; not: "Not this one". */
    fun whyNot(s: Dict, about: Dict?, at: Dict): String {
        if (truthy(s["needs_image"])) {
            return "base"
        }
        if (truthy(s["skipped"])) {
            return s.str("skipped")
        }
        if (eq(at["not"], s["latest"])) {
            return "not"
        }
        val since = (about ?: dictOf()).get("manual_since", "")
        if (!truthy((about ?: dictOf())["signed"]) || !truthy(since) || !truthy(s["published"]) || updates.newer(since as? String ?: "", s.str("current"))) {
            return "large"
        }
        return ""
    }

    fun readyAt(s: Dict, about: Dict): Double {
        return s.num("published") + (if (truthy(about["urgent"])) 0 else REST)
    }

    /** What the page shows: the switch, and what happens with the latest release. */
    fun public(s: Dict, about: Dict?): Dict {
        val at = settings()
        val out = dictOf("available" to available(), "on" to at["on"], "time" to at["time"], "why" to "", "next" to 0.0, "urgent" to false)
        val r = s["result"] as Dict?; val last = at["last"] as Map<*, *>
        out["last"] = !r.isNullOrEmpty() && eq(last["to"], r["to"]) && abs(r.num("at") - updates._num(last["at"])) < 1800  // the last update came by itself
        if (truthy(out["on"]) && truthy(out["available"]) && truthy(s["newer"]) && !truthy(s["step"]) && !about.isNullOrEmpty()) {
            out["why"] = whyNot(s, about, at)
            if (!truthy(out["why"])) {
                out["urgent"] = truthy(about["urgent"])
                val now = time.time()
                val start = nextWindow(maxOf(now, readyAt(s, about)), at.str("time"))
                out["next"] = if (start == _night) nextWindow(start + WINDOW + 1, at.str("time")) else start
            }
        }
        return out
    }

    /** One look, every minute. Returns what it did, for the log and the tests: '' for nothing. */
    fun tonight(now: Double): String {
        val quiet = listen(now)
        val at = settings()
        if (!truthy(at["on"]) || !available()) {
            return ""
        }
        val start = window(now, at.str("time"))
        if (now >= start + WINDOW || start == _night || now < _again || !quiet || working()) {
            return ""
        }
        if (truthy(updates.check(force = true)["error"])) {
            _again = now + RETRY
            return "GitHub did not answer"
        }
        val s = updates.public()
        if (!truthy(s["newer"])) {
            _night = start
            return "up to date"
        }
        val about = updates.about(s.str("latest"))  // read again, and its signature checked: what was kept of it is only for the page
        if (about == null) {
            _again = now + RETRY
            return "GitHub did not answer"
        }
        var why = whyNot(s, about, at)
        if (why.isEmpty() && about.int("runtime") != 0 && about.int("runtime") > launch.runtime()) {
            why = "base"
        }
        if (why.isEmpty() && now < readyAt(s, about)) {
            if (readyAt(s, about) < start + WINDOW) {
                _again = readyAt(s, about)  // later this night
                return ""
            }
            why = "a day has not passed"
        }
        if (why.isNotEmpty() || !truthy(s["can_update"])) {
            _night = start
            return "${s(s["latest"])} waits: ${why or { "another update is on its way" }}"
        }
        if (player.anythingPlays()) {  // somebody pressed Play while GitHub answered
            return ""
        }
        _night = start
        renderers.saveSettings("auto_update_last" to dictOf("to" to s["latest"], "at" to now))
        print("  installing ${s(s["latest"])} by itself", flush = true)
        updates.requestUpdate(s.str("latest"), s.str("latest"))
        return "installing ${s(s["latest"])}"
    }

    fun startBackground() {
        fun loop() {
            while (true) {
                time.sleep(60.0)
                try {
                    tonight(time.time())
                } catch (e: Throwable) { if (e is BaseException) throw e
                    print("  automatic updates: ${s(e)}", flush = true)
                }
            }
        }

        if (launch.present()) {
            threading.Thread(target = { loop() }, daemon = true, name = "auto-update").start()
        }
    }
}
