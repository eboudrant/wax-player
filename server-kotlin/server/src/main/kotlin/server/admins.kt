package server

import base.*

/**
 * wax-player: admins, and their PIN
 * Without a PIN nothing is kept from anyone, as before. Once an admin has set one, a change needs an admin's profile on a device where the PIN
 * was typed, once: the device is given a long random token and sends it along (the page in a cookie it cannot read, another client in X-Wax-Admin).
 *
 * `anyone` is the list of what everybody may do: play, like, choose a device, their theme, correct an album. Any other change is an admin's,
 * so a new one is guarded until it is written there. What only shows something is for everyone, but for the few in `ADMIN_READS`.
 * Who is an admin: the first profile, and those an admin made one (u.profiles.can_edit). The first may be one no longer; there always is one.
 *
 * data/admin.json (mode 0600) has the PIN and the tokens as hashes, never themselves, and whether the PIN has exactly 4 digits. It is in no
 * backup. A forgotten PIN: delete that file, on the machine wax-player runs on; it is looked at with each request, so nothing has to be
 * started again. A file that cannot be read keeps the settings closed. Too many wrong PINs mean a wait, the same for everybody at home, and
 * for everybody else: an address is easily changed.
 *
 * It keeps settings from other people of the house. Likes and history are not behind it: whoever writes requests by hand can name any profile. */
object admins {
    val HEADER = "X-Wax-Admin"
    val COOKIE_DAYS = 400  // the longest a browser keeps one
    val LINK_SECONDS = 120  // a browser may ask twice for what it keeps
    var MOST_DEVICES = 200  // tokens kept, the oldest leave first
    var FREE_TRIES = 5
    var FIRST_WAIT = 30; val LONGEST_WAIT = 3600  // seconds
    val REFUSED = "Only an admin can change this."
    val PIN_RE = re.compile("[0-9]{4,12}")

    val _ANYONE = re.compile(
        "/api/(?:" +
        """player/.+|browser/(?:select|sync|bye)|history/\d+/play|like|outbox|scan""" +
        "|playlists(?:/.+)?|podcasts/.+" +  // each profile's own (server/playlists.py, server/podcasts.py)
        """|albums/\d+/(?:tags|details|info/refresh|cover(?:/reset|/upload)?|titles(?:/find)?)|sets(?:/.+)?""" +
        "|renderers/(?:search|select|power|volume_again)|settings/theme" +
        "|order" +  // not in Python: each profile's own. /api/labels/hidden is for everybody at home, and comes back in Settings: an admin's
        "|jam/(?:start|name|code|close|away|skip|end)" +  // whoever is at home (server/jam.py)
        "|admin/(?:pin|unlock|lock)|outside/(?:reserve|prove)" +  // who has an invitation is no admin
        ")",
    )
    val ADMIN_READS = re.compile("/api/(?:fs|discogs|outside|log(?:/.*)?|backup(?:/.*)?)")

    class AdminError(message: String, status: Int = 400, wait: Int = 0) : ValueError(
            message) {
        var status = status
        var wait = wait
    }

    /** Whether everybody may ask for this change. */
    fun anyone(path: String): Boolean {
        return _ANYONE.fullmatch(path) != null
    }

    // ── what is kept ──

    val _lock = threading.RLock()  // one PIN looked at, or one change of the file, at a time
    @Volatile var _read: Pair<List<Any?>?, Dict> = Pair(null, dictOf())  // what the file looked like, and what it said
    var _wrong = mutableMapOf(false to 0, true to 0)  // tries at home, and from outside (server/access.py): neither makes the other wait
    var _until = mutableMapOf(false to 0.0, true to 0.0)
    var _links: MutableMap<String, Pair<String, Double>> = sharedMap()  // hash of the key -> (the path it opens, until when); lost with a restart

    @Volatile var changes = 0  // a PIN set or taken away, or its length learnt, since the start (server/news.py)

    fun _file(): Path {
        return config.DATA_DIR / "admin.json"
    }

    /** {} without a PIN; {"broken": True} when the file is there and says nothing that can be used. */
    fun _load(): Dict {
        val st: stat_result
        try {
            st = _file().stat()
        } catch (e: FileNotFoundError) {
            return dictOf()
        } catch (e: OSError) {
            return dictOf("broken" to true)
        }
        val seen = listOf(str(_file()), st.stIno, st.stMtimeNs, st.stSize)
        val was = _read
        if (eq(was.first, seen)) {
            return was.second
        }
        val d: Dict
        try {
            d = json.loads(_file().readText(encoding = "utf-8")) as? Dict ?: throw TypeError("no object")
            Pair(bytes.fromhex(d.str("salt")), bytes.fromhex(d.str("pin")))
            if (d["devices"] !is Map<*, *>) {
                throw TypeError("devices")
            }
        } catch (e: FileNotFoundError) {
            return dictOf()
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is KeyError && e !is TypeError) throw e
            return dictOf("broken" to true)
        }
        _read = Pair(seen, d)
        return d
    }

    fun _save(d: Dict) {
        val f = _file()
        val tmp = f.withSuffix(".tmp")
        val fd = os.open(tmp, os.O_WRONLY or os.O_CREAT or os.O_TRUNC, "600".toInt(8))
        with_(os.fdopen(fd, "w")) { out ->
            json.dump(d, out)
        }
        os.replace(tmp, f)
    }

    var CAN = true  // a Python without OpenSSL has none: no PIN can be kept or looked at there
    val NO_WAY = "a PIN cannot be used here: this Python has no OpenSSL"

    fun _hash(pin: String, salt: ByteArray): ByteArray {
        return hashlib.scrypt(pin.encode(), salt = salt, n = 1 shl 14, r = 8, p = 1)
    }

    fun _tokenHash(token: String): String {
        return hashlib.sha256(token.encode()).hexdigest()
    }

    fun _newToken(d: Dict): String {
        val token = secrets.tokenUrlsafe(32)
        d.dict("devices")[_tokenHash(token)] = long(time.time())
        for (old in d.dict("devices").keys.sortedBy { d.dict("devices").num(it) }.cut(0, -MOST_DEVICES)) {
            d.dict("devices").remove(old)
        }
        return token
    }

    // ── who may ──

    /** There is a PIN. */
    fun locked(): Boolean {
        return _load().isNotEmpty()
    }

    fun cookieName(): String {
        return "wax_admin_${s(config.HTTP_PORT)}"  // a browser sends cookies to every port of a machine
    }

    fun tokenOf(headers: email.message.Message): String {
        if (!headers[HEADER].isNullOrEmpty()) {
            return headers[HEADER]!!
        }
        return cookieOf(headers, cookieName())
    }

    /** By hand: SimpleCookie gives up on all of them for one it cannot read, and other programs of this machine have theirs here too. */
    fun cookieOf(headers: email.message.Message, wanted: String): String {
        for (part in (headers["Cookie"] ?: "").split(";")) {
            val (name, _, value) = part.partition("=")
            if (name.strip(" \t") == wanted) {  // no other blank: a browser takes "__Host-..." after one for another name, which any site of the domain can set
                return value.strip(" \t")
            }
        }
        return ""
    }

    /** The page's token: its scripts cannot read it, another site cannot have it sent. "" takes it away. */
    fun cookie(token: String): String {
        return "${cookieName()}=$token; Path=/; HttpOnly; SameSite=Strict; Max-Age=${if (token.isNotEmpty()) COOKIE_DAYS * 86400 else 0}"
    }

    /** The PIN was typed on this device. */
    fun knownDevice(headers: email.message.Message): Boolean {
        val token = tokenOf(headers)
        return CAN && token.isNotEmpty() && _tokenHash(token) in _load().dict("devices", dictOf())
    }

    /** Whether this request may change what is an admin's. */
    fun may(headers: email.message.Message): Boolean {
        return !locked() || profiles.isAdmin(profiles.current()) && knownDevice(headers)
    }

    /** `path` with a key that opens it alone, for two minutes: for a client that has a browser keep a file, which sends no token along. */
    fun link(path: String): String {
        val now = time.monotonic()
        val key = secrets.tokenUrlsafe(32)
        _lock.hold {
            for (old in _links.filter { (k, x_) -> val (_, until) = x_; until <= now }.map { (k, _) -> k }) {
                _links.remove(old)
            }
            _links[_tokenHash(key)] = Pair(path, now + LINK_SECONDS)
        }
        return "$path?key=$key"
    }

    /** Whether `key` was given for this path, a moment ago. */
    fun opens(path: String, key: String): Boolean {
        var known: Pair<String, Double>? = null
        _lock.hold {
            known = if (key.isNotEmpty()) _links[_tokenHash(key)] else null
        }
        return known != null && known.first == path && time.monotonic() < known.second
    }

    /** For the page and other clients. pin: there is one; device: it was typed on this one; may: everything can be changed from here now. */
    fun public(headers: email.message.Message, outside: Boolean): Dict {
        return state(knownDevice(headers), may(headers), outside)
    }

    /** four_digits, at home only: the PIN is known to have exactly 4, so that a client can draw a box for each. A longer one and one whose
     * length is not known yet are the same answer, and the length is said nowhere. */
    fun state(device: Boolean, may: Boolean, outside: Boolean): Dict {
        return dictOf("pin" to locked(), "device" to device, "may" to may, *(if (outside) dictOf() else dictOf("four_digits" to (_load()["four_digits"] == true))).pairs)
    }

    // ── the PIN ──

    /** What is kept, once `pin` is the right one. */
    fun _check(pin: Any?, outside: Boolean = false): Dict {
        val d = _load()
        if (truthy(d["broken"])) {
            throw AdminError("the PIN cannot be read: delete admin.json in Wax Player's data folder, then set a new one", 409)
        }
        if (d.isEmpty()) {
            throw AdminError("there is no PIN", 409)
        }
        if (!CAN) {
            throw AdminError(NO_WAY, 409)
        }
        var wait = int(_until.getValue(outside) - time.monotonic()) + 1
        if (_until.getValue(outside) != 0.0 && wait > 0) {
            throw AdminError("too many wrong PINs: try again in ${_words(wait)}", 429, wait)
        }
        if ((pin is String) && PIN_RE.fullmatch(pin) != null && hmac.compareDigest(_hash(pin, bytes.fromhex(d.str("salt"))), bytes.fromhex(d.str("pin")))) {
            _wrong[outside] = 0; _until[outside] = 0.0
            return d
        }
        _wrong[outside] = _wrong.getValue(outside) + 1
        if (_wrong.getValue(outside) < FREE_TRIES) {
            throw AdminError("this is not the PIN", 403)
        }
        wait = minOf(LONGEST_WAIT, FIRST_WAIT * (1 shl minOf(_wrong.getValue(outside) - FREE_TRIES, 10)))
        _until[outside] = time.monotonic() + wait
        throw AdminError("this is not the PIN: try again in ${_words(wait)}", 429, wait)
    }

    fun _words(seconds: Int): String {
        if (seconds < 90) {
            return "$seconds seconds"
        }
        return "${s(-(-seconds).floorDiv(60))} minutes"
    }

    /** The PIN typed on a device: its token. */
    fun unlock(pin: Any?, outside: Boolean = false): String {
        _lock.hold {
            val d = _copy(_check(pin, outside))
            val new = !eq(d["four_digits"], len(pin as String) == 4)
            d["four_digits"] = len(pin) == 4  // a PIN from before this was noted
            val token = _newToken(d)
            _save(d)
            changes += if (new) 1 else 0
            return token
        }
    }

    /** Four times the same digit, or a row up or down. Only a new PIN is asked this: one in use goes on working, and nothing says that it is easy. */
    fun _easy(pin: String): Boolean {
        return len(pin) == 4 && (len(pin.toSet()) == 1 || pin in "0123456789" || pin in "9876543210")
    }

    /** The first PIN, or another one: every other device is asked for it again. The token of the device that set it. */
    fun setPin(pin: Any?, current: Any? = null): String {
        if (pin !is String || PIN_RE.fullmatch(pin) == null) {
            throw AdminError("a PIN is 4 to 12 digits")
        }
        if (!CAN) {
            throw AdminError(NO_WAY, 409)
        }
        if (_easy(pin)) {  // before the one now is looked at: this is no try of it
            throw AdminError("That one is easy to guess. Choose another.")
        }
        if (!profiles.isAdmin(profiles.current())) {
            throw AdminError(REFUSED, 403)
        }
        _lock.hold {
            if (locked()) {
                _check(current)
            } else {
                try {
                    _outside().withoutAPin()  // the last PIN's door does not open with this one
                } catch (e: OSError) {
                    throw AdminError("no PIN was set, because Settings > Wax Everywhere could not be turned off first (${s(e)})", 500)
                }
            }
            val salt = secrets.tokenBytes(16)
            _links.clear()
            val d = dictOf("salt" to salt.hex(), "pin" to _hash(pin, salt).hex(), "four_digits" to (len(pin) == 4), "devices" to dictOf())
            val token = _newToken(d)
            _save(d)
            changes += 1
            return token
        }
    }

    /** No PIN any more: everybody can change everything, as before there was one. */
    fun removePin(current: Any?) {
        _lock.hold {
            _check(current)
            if (_outside().isSwitchedOn()) {
                throw AdminError("turn off Settings > Wax Everywhere first: without a PIN it cannot be open", 409)
            }
            _file().unlink(missingOk = true)
            changes += 1
            _links.clear()
        }
    }

    fun _outside(): signin {
        // it asks here whether there is a PIN

        return signin
    }

    /** This device is asked for the PIN again. */
    fun forget(headers: email.message.Message) {
        _lock.hold {
            if (knownDevice(headers)) {
                val d = _copy(_load())
                d.dict("devices").pop(_tokenHash(tokenOf(headers)))
                _save(d)
            }
        }
    }

    fun _copy(d: Dict): Dict {
        return dictOf(*d.pairs, "devices" to LinkedHashMap(d.dict("devices")))  // what others read meanwhile stays whole
    }
}
