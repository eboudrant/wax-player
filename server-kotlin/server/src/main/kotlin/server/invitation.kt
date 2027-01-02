package server

import base.*
import kotlin.math.abs

/**
 * wax-player: devices that are let in by an invitation, for the port for outside (server/door.py)
 * An admin makes an invitation at home, for one profile; the page shows it as a square code. A device that scans it redeems it once, at the
 * address for outside, with a key that it made itself. From then on that key is who it is: no account, and never an admin's.
 *
 * - the text of the code: "wax-player://invite/1/<name for outside>/<secret>/<address at home, or ->/<lasting name, or ->", always the same parts, nothing
 *   escaped, and never an https address. Versions before wrote "wax-player 1 <the same with spaces>", which clients read as well. The cases are in
 *   shared/cases/invitation.json.
 * - an invitation is only in memory, as a hash: one at a time, good once, for GOOD seconds. It ends with the port, with the name for outside and with
 *   its profile (`end`), and at a restart.
 * - the name for outside often leads nowhere at home. There a device takes the invitation at home's port, with hashes only, as that port speaks plain
 *   http (`reserve`): from then on its key alone can redeem it, outside, for RESERVED seconds. Until then it opens nothing. It outlives a restart, and
 *   ends with the switch, the PIN, the name for outside and its profile (`tidy`), or when the device signs out before it was in (`give_up`).
 * - for a device without a camera the page shows a second code beside it, 8 digits to type, for the same invitation and at home only (`take_typed`). The
 *   device makes the secret itself then, and sends its hash: the invitation's own is told to nobody. TRIES wrong ones, from whomever, end that code, not
 *   the square one. It is in memory only, told once, and in no answer of `public`.
 * - a device's key: 32 random bytes of its own, sent with every request as X-Wax-Key. Here only its hash. It ends after signin.DAYS without use, and at
 *   once when it is removed.
 * - at home a device asks for a proof that this is the server it knows, before it uses what it finds there (`prove`). Both have the key, so no more is
 *   needed than a value made of it, which is noted when the key comes: only outside, by https.
 * - a device that a person of the list let in (server/letin.py) is kept here too, with that person and their mark (server/signin.py). It listens as the
 *   profile they have now, and is out once they are off the list. In a part of its own, which versions before do not read: they cannot tell whose it is.
 * - "signed_out" is said only when this is sure: the device then forgets its key. A file that cannot be read, or a clock that is wrong, is "trouble".
 *
 * data/devices.json (0600), in no backup, and nothing of a key goes to a page:
 * {"devices": {hash of the key: {"id", "name", "profile", "made", "used", "late", "shared": for `prove`, once the key was here}},
 *  "signed": {hash of the key: {"id", "name", "address", "mark", "made", "used", "late", "shared", "code": the hash of what it came with,
 *   "new": until an admin has seen it}},
 *  "waiting": {hash of the key: {"id", "name", "profile", "made", "invitation": the hash of its secret, "opened", "ends"}}}
 * A file of its own: a version from before that is gone back to writes signed-in.json without what it does not know. */
object invitation {
    val FILE = "devices.json"
    val GOOD = 15 * 60  // seconds for an invitation
    val RESERVED = 30 * 86400  // seconds for a device that took it at home
    val DIGITS = 8  // of the code that is typed
    val TRIES = 5  // wrong ones for one invitation, whoever sends them: an address is changed easily
    var IDLE = 30 * 86400  // seconds without use outside, after which the settings offer to remove who is in
    var MOST_DEVICES = 50
    var MOST_WAITING = 10
    var MOST_SIGNED = 10  // that one person let in
    val MOST_BODY = 2048
    val MOST_PROOFS = 10  // a minute, for each address that asks
    val NAME_LENGTH = 40
    val LATE = 7 * 86400  // a key that was not used for signin.DAYS is deleted so much later, if the clock still says so
    val AT_HOME = listOf(".local", ".localdomain", ".lan", ".home", ".home.arpa", ".internal")  // names that only a home gives out

    val WHY = linkedMapOf(  // what a device is told, and with which status. The sentences are for people
        "unclear" to Pair(400, "this is not an invitation"),
        "old" to Pair(410, "this invitation is too old: ask for a new one"),
        "used" to Pair(410, "this invitation was used already: ask for a new one"),
        "unknown" to Pair(410, "this invitation is not good any more: ask for a new one"),
        "wrong_code" to Pair(403, "this is not the code: look at it again"),
        "code_over" to Pair(410, "too many wrong codes: make a new invitation"),
        "not_open" to Pair(410, "there is no invitation open: make one first"),
        "full" to Pair(409, "there is no room for one more device: remove one first"),
        "no_proof" to Pair(404, "there is no proof for this"),
        "later" to Pair(429, "too much at once: wait a moment"),
        "trouble" to Pair(503, "this server cannot tell right now: try again"),
        "signed_out" to Pair(401, "this device is signed out"),
    )

    val _lock = threading.RLock()  // one change at a time
    // the invitation there is: {"id", "hash", "profile", "opened", "until", "ends", "device", "code", "wrong": its tries, each the code and both hashes}
    @Volatile var _open: Dict? = null
    @Volatile var _last: Pair<String, String> = Pair("", "")  // the typed code of the invitation before, and why it is good no more: only who types exactly that is told
    val _over: deque<Pair<String, String>> = deque(maxlen = 50)  // (hash, why) of those before
    val _ended: MutableSet<String> = sharedSet()  // keys that were removed, also when that could not be written down
    val _noted: MutableMap<String, Double> = sharedMap()
    val _asked: MutableMap<String, deque<Double>> = mutableMapOf()  // address: when it asked for a proof, the last minute

    /** `why`: a word of WHY. `more`: what else the answer says. */
    class Refused(why: String, vararg more: Pair<String, Any?>) : Exception(
            why) {
        var why = why; var more = dictOf(*more)
        var status = WHY.getValue(why).first; var words = WHY.getValue(why).second
    }

    // ── the text of the code ──

    /** 32 bytes as base64url without padding, written in the one way there is. */
    fun isSecret(v: Any?): Boolean {
        if (v !is String || re.fullmatch("[A-Za-z0-9_-]{43}", v) == null) {
            return false
        }
        try {
            return base64.urlsafeB64encode(base64.urlsafeB64decode(v + "=")).decode().rstrip("=") == v
        } catch (e: Exception) { if (e !is ValueError && e !is binascii.Error) throw e
            return false
        }
    }

    /** Where the admin's page was opened, when that is an address of a home that a device can use as well; else "". */
    fun homeAddress(headers: email.message.Message): String {
        val host = (headers["Host"] ?: "").strip().lower()
        val m = re.fullmatch("""([a-z0-9.-]{1,253})(?::(\d{1,5}))?""", host)
        if (m == null || !(0 < int(m[2] ?: 80) && int(m[2] ?: 80) < 65536)) {
            return ""
        }
        val name = m[1]!!; val port = int(m[2] ?: 80)
        val ip: ipaddress.IPv4Address
        try {
            ip = ipaddress.IPv4Address(name)
        } catch (e: ValueError) {
            return if (signin.NAME.fullmatch(name) != null && name.endsWith(AT_HOME)) "$name:$port" else ""
        }
        val home = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16").any { n -> ip in ipaddress.ipNetwork(n) }
        return if (home) "${s(ip)}:$port" else ""
    }

    fun text(name: String, secret: String, home: String = "", server: String = ""): String {
        return "wax-player://invite/" + "/".join((listOf("1", name, secret) + (if (home.isNotEmpty() && server.isNotEmpty()) listOf(home, server) else listOf("-", "-"))))
    }

    // ── what is kept ──

    /** OSError: it cannot be read, or the data folder is away. That is not the same as nobody. */
    fun _devices(): MutableMap<String, Dict> {
        return _kept("devices", "used", "profile")
    }

    /** Those that a person let in, also of somebody who is off the list since (`_as_now`). OSError as above. */
    fun _signed(): MutableMap<String, Dict> {
        return _kept("signed", "used", "address", "mark")
    }

    /** Those that took their invitation at home and were not in yet, over or not (`_over_for`). OSError as above. */
    fun _waiting(): MutableMap<String, Dict> {
        return _kept("waiting", "ends", "profile", "invitation", "opened")
    }

    fun _kept(what: String, when_: String, vararg more: String): MutableMap<String, Dict> {
        val found = signin._load(FILE, true)[what]
        if (found == null && !config.DATA_DIR.isDir()) {
            throw signin.Unreadable("the data folder is away")
        }
        if (found != null && found !is Map<*, *>) {
            throw signin.Unreadable("its list is no list of devices")
        }
        val fits = { d: Any? -> (d is Map<*, *>) && (listOf("id", "name") + more).all { k -> d[k] is String } && (d[when_] is Number) }
        return ((found as Map<*, *>?) ?: mapOf<Any?, Any?>()).entries.filter { (_, d) -> fits(d) }.associate { (k, d) -> k as String to d as Dict }.toMutableMap()
    }

    /** Whole, without those that were removed when that could not be written down. What is not named stays as it is. */
    fun _save(devices: Map<String, Dict>? = null, waiting: Map<String, Dict>? = null, signed: Map<String, Dict>? = null) {
        val kept = dictOf(
            "devices" to (if (devices == null) _devices() else devices), "waiting" to (if (waiting == null) _waiting() else waiting),
            "signed" to (if (signed == null) _signed() else signed),
        )
        signin._save(FILE, dictOf(*kept.map { (what, listed) -> what to (listed as Map<*, *>).filter { (k, _) -> k !in _ended } }.toTypedArray()))
    }

    /** One device that is in, anew; None: it is there no more. */
    fun _note(k: String, d: Dict?) {
        _lock.hold {
            val anew = { kept: Map<String, Dict> -> kept.filter { (x, _) -> x != k || !d.isNullOrEmpty() }.mapValues { (x, v) -> if (x == k) d!! else v } }
            _save(anew(_devices()), signed = anew(_signed()))
        }
    }

    /** A device with the profile it listens as. One that a person let in: theirs, or None when they are not on the list as they were then. */
    fun _asNow(d: Dict): Dict? {
        if ("mark" !in d) {
            return if (profiles.exists(d.str("profile"))) d else null
        }
        val person = signin.still(d.str("address"), d.str("mark"))
        return if (!person.isNullOrEmpty()) dictOf(*d.pairs, "profile" to person["profile"]) else null
    }

    fun _many(devices: Map<String, Dict>): Boolean {
        return devices.values.count { _alive(it) } >= MOST_DEVICES
    }

    fun _manyWait(waiting: Map<String, Dict>): Boolean {
        return waiting.count { (k, w) -> k !in _ended && _overFor(w).isEmpty() } >= MOST_WAITING
    }

    /** What a device calls itself, for the list: one line, without what cannot be seen or turns the writing direction. */
    fun deviceName(v: Any?): String {
        var v = v
        v = if (v is String) v.chars_.joinToString("") { c -> if (unicodedata.category(c)[0] != 'C') c else " " } else ""
        return " ".join(v.split()).cut(0, NAME_LENGTH).strip().ifEmpty { "A device" }
    }

    // ── an invitation ──

    /** A new one, which ends the one before: {"text", "code", "id", "ends", "good": seconds}. The text and the code to type are told this once. */
    fun invite(profile: Any?, headers: email.message.Message): Dict {
        if (!signin.isOn()) {
            throw signin.SetupError(if (admins.locked()) "turn on \"Open to the outside\" first: an invitation needs it" else signin.PIN_FIRST)
        }
        if (profile !is String || !profiles.exists(profile)) {
            throw signin.SetupError("choose a profile")
        }
        _lock.hold {
            if (_many(_devices())) {
                throw signin.SetupError("there is room for $MOST_DEVICES devices: remove one first")
            }
            if (_manyWait(_waiting())) {
                throw signin.SetupError("$MOST_WAITING devices wait for their first time outside: remove one first")
            }
            end()
            val secret = secrets.tokenUrlsafe(32); val code = f(secrets.randbelow(int(pow(10, DIGITS))), "0$DIGITS")
            _last = Pair("", "")
            _open = dictOf(
                "id" to secrets.tokenHex(8), "hash" to signin._hash(secret), "profile" to profile, "opened" to signin.opened(signin._settings(true)),
                "until" to time.monotonic() + GOOD, "ends" to long(time.time() + GOOD), "code" to code, "wrong" to mutableListOf<Triple<String, String, String>>(),
            )
            val told = dictOf("text" to text(signin.host(), secret, homeAddress(headers), database.serverId()), "code" to code)
            return dictOf(*told.pairs, "id" to _open!!["id"], "ends" to _open!!["ends"], "good" to GOOD)
        }
    }

    /** The invitation there is, or only this one, is good no more. A device that took it stays. */
    fun end(which: String = "") {
        _lock.hold {
            if (!_open.isNullOrEmpty() && which in listOf("", _open!!["id"])) {
                _close(_state(_open!!))
            }
        }
    }

    /** Under the lock: the invitation there is, is no more. `why`: "" when it was good until now. */
    fun _close(why: String) {
        _over.append(Pair(_open!!.str("hash"), why.ifEmpty { "unknown" }))
        _last = Pair(_open!!.str("code"), why)
        _open = null
    }

    fun _state(o: Dict): String {
        return if (truthy(o["device"])) "used" else if (time.monotonic() >= o.num("until")) "old" else ""
    }

    /** An invitation by its hash: why it is good no more, or ""; what it is for; and the only key that can still redeem it, when a device took it at home. */
    fun _find(given: String, waiting: Map<String, Dict>): Triple<String, Dict, String> {
        for ((k, w) in waiting) {
            if (secrets.compareDigest(w.str("invitation"), given) && k !in _ended) {
                return Triple(_overFor(w), w, k)
            }
        }
        if (!_open.isNullOrEmpty() && secrets.compareDigest(_open!!.str("hash"), given)) {
            return Triple(_state(_open!!), _open!!, "")
        }
        return Triple(_over.asReversed().firstOrNull { (h, _) -> secrets.compareDigest(h, given) }?.second ?: "unknown", dictOf(), "")
    }

    /** The device that comes with an invitation and its own new key is in: {"server", "profile", "device"}. The very same request again has the
     * same answer, for a device whose answer got lost. Refused, else. */
    fun redeem(secret: Any?, key: Any?, name: Any?): Dict {
        if (!isSecret(secret) || !isSecret(key) || eq(secret, key)) {
            throw Refused("unclear")
        }
        val given = signin._hash(secret as String); val k = signin._hash(key as String)
        _lock.hold {
            if (!signin.isOn()) {
                throw Refused("trouble")
            }
            var ours: Dict = dictOf()
            var only = ""
            var d: Dict = dictOf()
            try {
                val devices = _devices(); val waiting = _waiting()
                val (why_, ours_, only_) = _find(given, waiting); var why = why_; ours = ours_; only = only_
                if (only.isNotEmpty() && k != only) {
                    why = why.ifEmpty { "used" }
                }
                if (k in _signed()) {
                    throw Refused("unclear")
                }
                if (k in devices || k in _ended || k in waiting && k != only) {
                    if (why == "" || k !in devices || k in _ended || !_alive(devices.getValue(k))) {  // a key is made new for each invitation
                        throw Refused(why.ifEmpty { "unclear" })
                    }
                    return _in(devices.getValue(k))
                }
                if (why.isNotEmpty()) {
                    throw Refused(why)
                }
                if (!_stillFor(ours)) {
                    throw Refused("unknown")
                }
                if (_many(devices)) {
                    throw Refused("later")
                }
                val now = long(time.time())
                val who = if (only.isNotEmpty()) Pair(ours.getValue("id"), ours.getValue("name")) else Pair(secrets.tokenHex(8), deviceName(name))  // an admin may have named it meanwhile
                d = dictOf("id" to who.first, "name" to who.second, "profile" to ours.getValue("profile"), "made" to now, "used" to now, "shared" to shared(key))
                _save(LinkedHashMap(devices).apply { put(k, d) }, waiting.filter { (x, _) -> x != k })
            } catch (e: OSError) {
                print("  outside: a device could not be let in, its key cannot be written down (${s(e)})")
                throw Refused("trouble")
            }
            if (only.isEmpty()) {
                ours["device"] = d["id"]
            }
            print("  outside: a device came in with an invitation")
            return _in(d)
        }
    }

    /** The answer once more, for a device that is in with this code and this key (both as hashes). */
    fun cameWith(code: String, k: String): Dict? {
        try {
            val d = _signed()[k]
            return if (!d.isNullOrEmpty() && d["code"] == code && k !in _ended && _alive(d)) _asNow(d)?.let { _in(it) } else null
        } catch (e: OSError) {
            throw Refused("trouble")
        }
    }

    /** The device that this person of the list let in (server/letin.py) is in, with the answer of `redeem`. `code`: what it came with, as a hash. */
    fun letIn(address: String, mark: String, name: String, key: String, code: String): Dict {
        val k = signin._hash(key)
        _lock.hold {
            var said: Dict = dictOf()
            try {
                var signed = _signed()
                if (k in signed || k in _devices() || k in _waiting() || k in _ended) {  // a key is made new each time
                    throw Refused("unclear")
                }
                var d = dictOf("id" to secrets.tokenHex(8), "name" to deviceName(name), "address" to address, "mark" to mark, "made" to long(time.time()))
                d = dictOf(*d.pairs, "used" to d["made"], "shared" to shared(key), "code" to code, "new" to true)
                val now = _asNow(d)
                if (now.isNullOrEmpty()) {
                    throw Refused("unknown")
                }
                if (hasMany(address, mark)) {
                    throw Refused("full")
                }
                signed = signed.filter { (_, s) -> signin.isOnList(s.str("address"), s.str("mark")) }.toMutableMap()  // what a full disk left of others goes
                said = _in(now)  // before it is written down: nothing can go wrong after that
                _save(signed = LinkedHashMap(signed).apply { put(k, d) })  // also those that look too old: the clock may be wrong (`_late`)
            } catch (e: OSError) {
                print("  outside: a device could not be let in, its key cannot be written down (${s(e)})")
                throw Refused("trouble")
            }
            print("  outside: ${signin.hidden(address)} let a device in")
            return said
        }
    }

    /** Whether this person has let in as many devices as they may. OSError: it cannot be told. */
    fun hasMany(address: String, mark: String): Boolean {
        return _signed().count { (k, d) -> d["address"] == address && d["mark"] == mark && k !in _ended && _alive(d) } >= MOST_SIGNED
    }

    /** At home, where the name for outside may lead nowhere: the invitation is this key's alone from now on, until it is redeemed outside:
     * {"ends", "profile"}. Both come as hashes, as `signin._hash` makes them: this port speaks plain http. The same again has the same answer. */
    fun reserve(given: Any?, k: Any?, name: Any?): Dict {
        _taking(given, k) {
            val devices = _devices(); val waiting = _waiting()
            val given = given as String; val k = k as String
            val (why, ours, only) = _find(given, waiting)
            if (why.isNotEmpty() || only !in listOf("", k)) {
                throw Refused(why.ifEmpty { "used" })
            }
            if (only.isNotEmpty()) {
                return _reserved(ours)
            }
            if (k in devices || k in waiting || k in _signed() || k in _ended) {
                throw Refused("unclear")
            }
            return _reserved(_take(ours, given, k, name))
        }
    }

    /** At home, by the code that a person typed: as `reserve`, but `given` is the hash of a secret that the device made itself. The answer tells what
     * it would have read in the square code: {"ends", "profile", "host": the name for outside, "server": the lasting name}. */
    fun takeTyped(code: Any?, given: Any?, k: Any?, name: Any?): Dict {
        var code = code
        code = if (code is String) re.sub("""\s""", "", code) else ""
        if (re.fullmatch("[0-9]{$DIGITS}", code as String) == null) {
            throw Refused("unclear")
        }
        _taking(given, k) {
            val given = given as String; val k = k as String
            val waiting = _waiting()
            val told = dictOf("host" to signin.host(), "server" to database.serverId())
            val w = waiting[k]
            if (!w.isNullOrEmpty() && secrets.compareDigest(w.str("invitation"), given) && k !in _ended && _overFor(w).isEmpty()) {
                return dictOf(*_reserved(w).pairs, *told.pairs)  // its answer got lost. No try
            }
            val known = (_devices().keys + waiting.keys + _signed().keys + _ended + waiting.values.map { w -> w.str("invitation") } + _over.map { (h, _) -> h }).toMutableSet()
            if (!_open.isNullOrEmpty()) {
                known.add(_open!!.str("hash"))
            }
            if (given in known || k in known) {
                throw Refused("unclear")
            }
            val ours = _typed(code as String, given, k)
            return dictOf(*_reserved(_take(ours, given, k, name)).pairs, *told.pairs)
        }
    }

    /** Under the lock: the open invitation, when this is its code. A wrong one counts, but not the very same request again: its
     * answer may have got lost. When none is open, no code opens anything: only who has typed
     * exactly the one of the last invitation is told what became of it. */
    fun _typed(code: String, given: String, k: String): Dict {
        if (!_open.isNullOrEmpty() && _state(_open!!).isEmpty()) {
            val wrong = _open!!.list<Triple<String, String, String>>("wrong")
            if (len(wrong) < TRIES && secrets.compareDigest(_open!!.str("code"), code)) {
                return _open!!
            }
            if (len(wrong) < TRIES && Triple(code, given, k) !in wrong) {
                wrong.add(Triple(code, given, k))
            }
            val left = TRIES - len(wrong)
            throw if (left != 0) Refused("wrong_code", "left" to left) else Refused("code_over")
        }
        val (last, why) = if (!_open.isNullOrEmpty()) Pair(_open!!.str("code"), _state(_open!!)) else _last
        throw Refused(if (why.isNotEmpty() && secrets.compareDigest(last, code)) why else "not_open")
    }

    /** Under the lock, with two hashes, while the port for outside is on. What cannot be written down is "trouble", and changes nothing. */
    inline fun <T> _taking(given: Any?, k: Any?, block: () -> T): T {
        if (!listOf(given, k).all { h -> (h is String) && re.fullmatch("[0-9a-f]{64}", h) != null } || eq(given, k)) {
            throw Refused("unclear")
        }
        _lock.hold {
            if (!signin.isOn()) {
                throw Refused("trouble")
            }
            try {
                return block()
            } catch (e: OSError) {
                print("  outside: a device could not take its invitation at home, it cannot be written down (${s(e)})")
                throw Refused("trouble")
            }
        }
    }

    /** Under the lock: the open invitation is this key's alone, with this secret. */
    fun _take(ours: Dict, given: String, k: String, name: Any?): Dict {
        val devices = _devices(); val waiting = _waiting()
        if (!_stillFor(ours)) {
            throw Refused("unknown")
        }
        if (_many(devices) || _manyWait(waiting)) {
            throw Refused("later")
        }
        val now = long(time.time())
        val w = dictOf(
            "id" to secrets.tokenHex(8), "name" to deviceName(name), "profile" to ours["profile"], "made" to now, "invitation" to given, "opened" to ours["opened"],
            "ends" to now + RESERVED,
        )
        _save(devices, LinkedHashMap(waiting).apply { put(k, w) })
        ours["device"] = w["id"]
        print("  outside: a device took its invitation at home")
        return w
    }

    fun _reserved(w: Dict): Dict {
        return dictOf("ends" to w["ends"], "profile" to _whose(w))
    }

    /** For the same opening of the same door, and a profile that is there. OSError: that cannot be told now. */
    fun _stillFor(o: Dict): Boolean {
        val settings = signin._settings(true)
        if ("on" !in settings) {  // it was a moment ago: the data folder is away
            throw signin.Unreadable("google-signin.json is away")
        }
        return profiles.exists(o.str("profile")) && signin.opened(settings) == o.str("opened")
    }

    /** Why a device that took its invitation at home cannot come in with it any more, or "". */
    fun _overFor(w: Dict): String {
        return if (time.time() >= w.num("ends")) "old" else if (_stillFor(w)) "" else "unknown"
    }

    /** After each change of what is outside (door.follow): takes out of the file who took an invitation at home and can never come in with it, as the
     * switch or the PIN is off, or the name or the profile is another. Not for their age: a clock may be wrong. Nor when something cannot be read. */
    fun tidy() {
        try {
            _lock.hold {
                val settings = signin._settings(true)
                if ("on" !in settings) {  // it never was, or the data folder is away
                    return
                }
                val on = signin.isOn(settings); val mark = signin.opened(settings)
                val gone = _waiting().filter { (k, w) -> !on || k in _ended || w["opened"] != mark || !profiles.exists(w.str("profile")) }.map { (k, _) -> k }
                if (gone.isNotEmpty()) {
                    leave(*gone.toTypedArray())
                }
            }
        } catch (e: OSError) {
            print("  outside: an invitation that a device took at home could not be ended in its file (${s(e)})")
        }
    }

    fun _in(d: Dict): Dict {
        return dictOf("server" to database.serverId(), "profile" to _whose(d), "device" to d["id"])
    }

    fun _whose(d: Dict): Dict? {
        return profiles.public().firstOrNull { p -> eq(p["id"], d["profile"]) }?.let { p -> listOf("id", "name", "color").associateWith { k -> p.getValue(k) }.toMutableMap() }
    }

    // ── a device that is in ──

    /** Both ways, as signin has it: a clock that was ahead for a moment locks nobody out once it is right again. */
    fun _alive(d: Dict): Boolean {
        return abs(time.time() - d.num("used")) < signin.DAYS * 86400
    }

    /** Who this is, as signin.by_key says it. Refused: "signed_out" or "trouble"; `reason` beside it only for who shows a key that we know: its profile is
     * gone, and the device needs a new invitation ("invite_again"), or its person another profile, and the key is good again then ("profile_gone"). */
    fun byKey(key: String): Dict {
        return if (isSecret(key)) bySession(signin._hash(key)) else _refuse("signed_out")
    }

    fun _refuse(why: String): Nothing {
        throw Refused(why)
    }

    fun bySession(k: String): Dict {
        if (!signin.isOn()) {  // it is about to close, or its files are away
            throw Refused("trouble")
        }
        val d: Dict?
        val early: Boolean
        val unsure: Boolean
        try {
            val w = _waiting()[k]  // before the devices: while it comes in it goes from here to there
            d = _devices()[k] ?: _signed()[k]
            early = d.isNullOrEmpty() && !w.isNullOrEmpty() && k !in _ended && _overFor(w) != "unknown"
            unsure = !d.isNullOrEmpty() && "mark" in d && signin.isOnList(d.str("address"), d.str("mark"))
        } catch (e: OSError) {
            throw Refused("trouble")
        }
        if (early) {  // its invitation is not redeemed yet, or its days are over, if the clock is right: no reason to forget the key
            throw Refused("trouble")
        }
        if (d.isNullOrEmpty() || k in _ended) {
            throw Refused("signed_out")
        }
        val now = _asNow(d)
        if (now.isNullOrEmpty()) {
            val why = if (unsure) "trouble" else "signed_out"  // unsure: the person is there, but without a profile for now
            // Not in Python: the way out, beside the answer as it always was, for a key that was good until its profile went. Not for a person who is off the list
            val reason = if (!_alive(d)) null else if (unsure) "profile_gone" else if ("mark" !in d) "invite_again" else null
            throw if (reason != null) Refused(why, "reason" to reason) else Refused(why)
        }
        if (!_alive(d)) {
            throw Refused(if (_late(k, d)) "signed_out" else "trouble")
        }
        return dictOf("session" to k, "address" to d.get("address", ""), "device" to d.getValue("id"), "profile" to now.getValue("profile"))
    }

    /** Whether a key that was not used for so long is deleted now. Not at once: a clock that jumps far ahead would sign everybody out for good. */
    fun _late(k: String, d: Dict): Boolean {
        val now = time.time()
        if (now < d.num("used")) {
            return false
        }
        val late = d["late"]
        if ((late is Number) && 0 <= now - late.toDouble() && now - late.toDouble() < LATE) {
            return false
        }
        try {
            _lock.hold {
                val there = _devices()[k] ?: _signed()[k]
                if (there.isNullOrEmpty()) {
                    return true
                }
                if ((late is Number) && now - late.toDouble() >= LATE) {
                    _note(k, null)
                    return true
                }
                _note(k, dictOf(*there.pairs, "late" to long(now)))
            }
        } catch (e: OSError) {
            // nothing
        }
        return false
    }

    /** Notes that this key is in use, now and then; and what `prove` needs of it, once: it came in with a version that did not know that. */
    fun used(k: String, key: String = "") {
        val now = long(time.time())
        try {
            val d = _devices()[k] ?: _signed()[k]
            val new = if (!d.isNullOrEmpty() && key.isNotEmpty() && d["shared"] != shared(key)) dictOf("shared" to shared(key)) else dictOf()
            // both ways: a time that a wrong clock noted is written anew
            if (d.isNullOrEmpty() || abs(now - d.num("used")) < signin.USED_EVERY && "late" !in d && new.isEmpty() || abs(now - _noted.get(k, 0.0)) < truediv(signin.USED_EVERY, 12)) {
                return
            }
            _lock.hold {
                _noted[k] = now.toDouble()
                val there = _devices()[k] ?: _signed()[k]
                if (!there.isNullOrEmpty() && k !in _ended) {
                    _note(k, dictOf(*there.filter { (x, _) -> x != "late" }.pairs, "used" to now, *new.pairs))
                }
            }
        } catch (e: OSError) {
            print("  outside: a device's last use could not be written down (${s(e)})")
        }
    }

    // ── the proof at home ──

    /** What the server keeps of a key for `prove`. Not its hash, which goes over plain http when an invitation is taken at home. */
    fun shared(key: String): String {
        return _mac(key.encode(), "wax-player home 1")
    }

    fun _mac(key: ByteArray, text: String): String {
        return hmac.new(key, text.encode(), { hashlib.sha256(it) }).hexdigest()
    }

    /** To a device that found a server at home: that this is the one it knows. `at` is the number address and port that it is connected to, `own`
     * where that connection arrived, as the system says. They differ when somebody passes the question on, or something is in between (a proxy,
     * Docker's bridge): no answer then, and the same "no" whatever is the reason. What it does not tell: whether somebody took this very address over
     * and passes on what is said, or reads along. Only https could. A device that never leaves home has it too, and also while the port for outside is
     * closed: it lets nobody in, and is no use of the key, as whoever asks shows none. `public` lists everyone who can get one,
     * to be removed there; without a PIN that list is closed, so there is no proof either. */
    fun prove(device: Any?, random: Any?, at: Any?, own: Any?, who: String): Dict {
        if (!_mayAsk(who)) {
            throw Refused("later")
        }
        val said = listOf(device, random, at).all { v -> v is String } && isSecret(random)
        if (!said || own !is Pair<*, *> || at != "${s(own.first)}:${s(own.second)}" || homeAddress(email.message.Message().also { it["Host"] = at as String }) != at || !admins.locked()) {
            throw Refused("no_proof")
        }
        try {
            val d = (_devices().entries.toList() + _signed().entries).firstOrNull { (k, d) -> eq(d["id"], device) && k !in _ended }?.value
            if (!d.isNullOrEmpty() && _isKnown(d) && re.fullmatch("[0-9a-f]{64}", str(d["shared"])) != null) {
                return dictOf("proof" to _mac(bytes.fromhex(d.str("shared")), "\n".join(listOf("wax-player prove 1", random, at, database.serverId()))))
            }
        } catch (e: Exception) { if (e !is OSError && e !is sqlite3.Error) throw e
            // nothing
        }
        throw Refused("no_proof")
    }

    /** On the list, whatever became of its profile: the proof lets nobody in, and a device without one would ask its person each time whether this is
     * their home. One that a person let in, for as long as they are on the list as they were. */
    fun _isKnown(d: Dict): Boolean {
        return "mark" !in d || signin.isOnList(d.str("address"), d.str("mark"))
    }

    fun _mayAsk(who: String): Boolean {
        val now = time.monotonic()
        _lock.hold {
            for (other in _asked.filter { (a, times) -> now - times.last() >= 60 }.map { (a, times) -> a }) {
                _asked.remove(other)
            }
            val times = _asked.getOrPut(who) { deque(maxlen = MOST_PROOFS) }
            if (len(times) == MOST_PROOFS && now - times[0] < 60) {
                return false
            }
            times.append(now)
            return true
        }
    }

    fun nameOf(who: Dict): String {
        try {
            return (_devices()[who.str("session")] ?: _signed()[who.str("session")] ?: dictOf()).str("name", "")
        } catch (e: OSError) {
            return ""
        }
    }

    /** Out from now on. OSError: only until the next start, as it could not be written down. */
    fun leave(vararg keys: String) {
        _lock.hold {
            _ended.addAll(keys)
            val devices = _devices(); val waiting = _waiting(); val signed = _signed()
            for (w in keys.filter { k -> k in waiting }.map { k -> waiting.getValue(k) }) {  // nor is its invitation anybody else's
                if (!_open.isNullOrEmpty() && _open!!["device"] == w["id"]) {
                    _close("used")
                }
                if (Pair(w.str("invitation"), "unknown") !in _over) {  // asked again, as it could not be written down
                    _over.append(Pair(w.str("invitation"), "unknown"))
                }
            }
            if (keys.any { k -> k in devices || k in waiting || k in signed }) {
                val (d, w, s) = listOf(devices, waiting, signed).map { kept -> kept.filter { (k, _) -> k !in keys } }
                _save(d, w, s)
            }
        }
    }

    /** The device signs out, and `by_key` does not let it in: it took its invitation at home and was not in yet, or it signed out before and that
     * could not be written down. False: there is nothing to sign out. OSError as `leave`; Refused: it cannot be told now. */
    fun giveUp(key: String): Boolean {
        if (!isSecret(key)) {
            return false
        }
        val k = signin._hash(key)
        _lock.hold {
            try {
                val wasIn = k in _devices() || k in _signed()
                if (!signin.isOn() || !(if (wasIn) k in _ended else k in _waiting())) {
                    return false
                }
            } catch (e: OSError) {
                throw Refused("trouble")
            }
            leave(k)
            return true
        }
    }

    /** Everything that a person let in, when they are taken off the list. They are out before that already: `_as_now`. */
    fun leavePerson(address: Any?) {
        var address = address
        address = str(address or { "" }).strip().lower()
        _lock.hold {
            val gone = _signed().filter { (_, d) -> d.str("address").lower() == address }.map { (k, _) -> k }
            if (gone.isNotEmpty()) {
                leave(*gone.toTypedArray())
            }
        }
    }

    fun remove(which: Any?) {
        _lock.hold {
            leave(*(_devices().entries.toList() + _waiting().entries + _signed().entries).filter { (_, d) -> eq(d["id"], which) }.map { (k, _) -> k }.toTypedArray())
        }
    }

    fun removeAll() {
        _lock.hold {
            end()
            leave(*(_devices().keys.toList() + _waiting().keys + _signed().keys).toTypedArray())
        }
    }

    /** Another profile, another name in the list, or (`seen`) no longer marked as new there. */
    fun change(which: Any?, profile: Any? = null, name: Any? = null, seen: Boolean = false) {
        if (profile != null && (profile !is String || !profiles.exists(profile))) {
            throw signin.SetupError("choose a profile")
        }
        val new = dictOf(*(if (profile != null) dictOf("profile" to profile) else dictOf()).pairs, *(if (name != null) dictOf("name" to deviceName(name)) else dictOf()).pairs)
        _lock.hold {
            val lists = listOf(_devices(), _waiting(), _signed())
            if (!lists.flatMap { kept -> kept.values.map { d -> eq(d["id"], which) } }.any { it }) {
                throw signin.SetupError("this device is not in the list any more")
            }
            if ("profile" in new && lists[2].values.any { d -> eq(d["id"], which) }) {
                throw signin.SetupError("this device listens as the person who let it in: change the person's profile")
            }
            val anew = { d: Dict -> dictOf(*d.pairs, *new.pairs).filter { (k, _) -> k != "new" || !seen }.toMutableMap() }
            val (d, w, s) = lists.map { kept -> kept.mapValues { (_, d) -> if (eq(d["id"], which)) anew(d) else d } }
            _save(d, w, s)
        }
    }

    /** Not over, or it cannot be told now, as google-signin.json is away: that hides nobody from the list, least of all those that are in. */
    fun _mayWait(w: Dict): Boolean {
        try {
            return _overFor(w).isEmpty()
        } catch (e: OSError) {
            return true
        }
    }

    /** For the settings page: never a key, a hash or the text. `waits`: until when a device that was not in yet can come, else 0. `person`: who let
     * it in, for those only. `unused`: too long not used outside, it does not get in there any more; `prove` still answers it, so it can be removed here. */
    fun public(): Dict {
        var waiting = listOf<Pair<String, Dict>>()
        suppress<OSError> {
            waiting = _waiting().filter { (k, w) -> k !in _ended && _mayWait(w) }.map { (k, w) -> Pair(k, w) }  // before the devices, as in by_session
        }
        var devices: MutableList<Dict>
        try {
            devices = _devices().filter { (k, d) -> k !in _ended }.map { (k, d) -> d }.toMutableList()
            devices += _signed().mapNotNull { (k, d) -> val now = if (k !in _ended) _asNow(d) else null; if (!now.isNullOrEmpty()) dictOf(*now.pairs, "person" to d["address"]) else null }
        } catch (e: OSError) {
            devices = mutableListOf()
        }
        devices += waiting.map { (_, w) -> dictOf(*w.pairs, "used" to w.getValue("made"), "waits" to w.getValue("ends")) }
        var invitation: Dict? = null
        _lock.hold {
            val open_ = _open
            val o = if (!open_.isNullOrEmpty() && _state(open_) != "old") open_ else null
            invitation = if (!o.isNullOrEmpty())
                dictOf("id" to o["id"], "profile" to o["profile"], "ends" to o["ends"], "device" to o.get("device", ""), "code_over" to (len(o.list<Any?>("wrong")) >= TRIES)) else null
        }
        val shown =
            devices.map { d ->
                dictOf(
                    *listOf("id", "name", "profile", "used").associateWith { x -> d.getValue(x) }.toMutableMap().pairs,
                    "made" to d.get("made", 0),
                    "waits" to d.get("waits", 0),
                    "unused" to (!truthy(d["waits"]) && !_alive(d)),
                    *(if ("person" in d) dictOf("person" to d["person"], "new" to (d["new"] == true && _alive(d))) else dictOf()).pairs,
                )
            }
        return dictOf("devices" to shown.sortedBy { d -> -d.num("used") }.toMutableList(), "invitation" to invitation)
    }

    /** Which of the browsers and devices, as `public` lists them, were not used outside for IDLE: "idle". Use at home is not known: nothing says there
     * who it is. Not one that waits, that has its own end; and none at all while the clock is behind what was noted already. */
    fun markIdle(lines: List<Dict>) {
        val now = time.time()
        val behind = lines.any { x -> x.num("used") > now + 60 }
        for (x in lines) {
            x["idle"] = !behind && !truthy(x["waits"]) && now - x.num("used") >= IDLE
        }
    }

    /** Of those that an admin saw and said yes to (`which`: their ids), the ones that are idle still. OSError as `leave`. */
    fun removeIdle(which: Any?) {
        if (which !is List<*> || !which.all { w -> w is String }) {
            throw signin.SetupError("which ones?")
        }
        _lock.hold { signin._lock.hold {  // nobody notes a use in between
            val browsers = signin.public().list<Dict>("browsers"); val devices = public().list<Dict>("devices")
            markIdle(browsers + devices)
            val gone = devices.filter { x -> x.flag("idle") && x["id"] in which }.map { x -> x["id"] }.toMutableSet()
            val ends = mutableListOf<() -> Unit>({ leave(*(_devices().entries.toList() + _signed().entries).filter { (_, d) -> d["id"] in gone }.map { (k, _) -> k }.toTypedArray()) })
            ends += browsers.filter { b -> b.flag("idle") && b["id"] in which }.map { b -> val id = b["id"]; { signin.removeBrowser(id) } }
            var trouble: OSError? = null
            for (endIt in ends) {  // one that cannot be written down keeps none of the others in
                try {
                    endIt()
                } catch (e: OSError) {
                    trouble = trouble ?: e
                }
            }
            if (trouble != null) {
                throw trouble!!
            }
        } }
    }

    /** For the tests: as after a start. */
    fun forget() {
        _open = null; _last = Pair("", "")
        _over.clear()
        _ended.clear()
        _noted.clear()
        _asked.clear()
    }
}
