package server

import base.*
import kotlin.math.abs

/**
 * wax-player: signing in with Google, for the port for outside (server/door.py)
 * Home never needs it. Nothing here depends on what a visitor's headers say: the way back is built from the name the owner typed.
 *
 * - begin: the visitor goes to Google with three values made from one secret, which only a cookie of their browser holds. So the way back is worth
 *   something in that browser alone, and nothing is kept here for whoever starts and never comes back.
 * - finish: Google's code is changed for an identity, straight from Google over TLS, which is what makes it trustworthy without checking its
 *   signature (OpenID Connect Core 3.1.3.7). It counts when it was made for this client and this visit, and Google calls the address verified.
 * - the list: only whoever is on it comes in, each address with its one profile. No list, or one that cannot be read: nobody. The account's own number is
 *   noted at the first sign-in, and has to be the same from then on: an address can change hands. The mark is made then too: who left the list
 *   and is put there again has another one, so what they were signed in with before stays worth nothing.
 * - a session: a long random key in a cookie; here only its hash. It ends after DAYS without use, at once when it or its person is removed.
 *
 * data/google-signin.json (0600): {"on", "by", "why", "opened", "host", "client_id", "client_secret", "people": [{"address", "profile", "number", "mark"}]}
 * data/signed-in.json (0600): {"sessions": {hash: {"address", "mark", "browser", "made", "used"}}, "known": {hash: {"address", "used"}}}.
 * Neither is in a backup, neither goes to a page. `known`: browsers that somebody of the list signed in with before. That opens nothing, but their
 * tries are counted apart, so strangers who try without end do not keep them out. */
object signin {
    // Google's addresses; tests put a pretend Google in their place
    val CONSENT = "https://accounts.google.com/o/oauth2/v2/auth"
    var TOKEN = "https://oauth2.googleapis.com/token"
    val ISSUERS = listOf("https://accounts.google.com", "accounts.google.com")

    val DAYS = 90  // without use
    val START_SECONDS = 600  // to sign in at Google
    val CLOCK_OFF = 300  // seconds that this machine's clock may be wrong
    val USED_EVERY = 3600  // seconds between two notes of the last use
    val MOST_KNOWN = 100; var MOST_SESSIONS = MOST_KNOWN  // for each address, the one used longest ago leaves first
    val MOST_ANSWER = 64 * 1024
    val BY = mutableMapOf(true to "on", false to "off")  // how the switch was left in a version where it alone opens the port. An older one that turned it did not write this
    var MOST_PEOPLE = 50
    val SHOWN = 16  // characters of a session's hash, by which the settings page names it
    val MAIL = re.compile("""[^\s@<>\"',;:()\[\]\\]{1,64}@[a-z0-9](?:[a-z0-9.-]{0,250}[a-z0-9])?\.[a-z]{2,24}""")
    val NAME = re.compile("""(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,60}[a-z0-9]""")
    val TRIES = 30; val TRIES_SECONDS = 60  // codes taken to Google, for all strangers together: an address is easily changed. And for each known browser
    val GOOGLE_SAYS = listOf("invalid_client", "invalid_grant", "invalid_request", "redirect_uri_mismatch", "unauthorized_client")  // for the log

    val _lock = threading.RLock()  // one change of the files at a time
    val _read: MutableMap<String, Pair<List<Any?>, Dict>> = sharedMap()  // file name -> what it looked like, and what it said
    var _asking = access.Share(4); val _askingKnown = access.Share(4)  // at once
    val _tried: MutableMap<String, deque<Double>> = sharedMap()  // known browser ("": strangers) -> when
    val _ended: MutableSet<String> = sharedSet()  // sessions that were signed out here, also when that could not be written down
    val _noted: MutableMap<String, Double> = sharedMap()  // session -> when its use was last noted, or could not be

    /** `why`: a word the sign-in page has a sentence for (door.PAGES). `address`: who Google says they are, to be shown to them alone. */
    class SignInError(why: String, address: String = "") : Exception(
            why) {
        var why = why; var address = address
    }

    class Unreadable(words: String = "") : OSError(words)

    // ── what is kept ──

    /** {} when there is none, or when it cannot be read: then nobody is on the list, and nobody is signed in. `to_change`: what cannot be read is
     * not taken for empty, or it would be written over. */
    fun _load(name: String, toChange: Boolean = false): Dict {
        val f: Path = config.DATA_DIR / name
        val seen: List<Any?>
        val d: Any?
        try {
            val st = f.stat()
            seen = listOf(str(f), st.stIno, st.stMtimeNs, st.stSize)
            val was = _read[name]
            if (was != null && eq(was.first, seen)) {
                return was.second
            }
            d = json.loads(f.readText(encoding = "utf-8"))
            if (d !is Map<*, *>) {
                throw ValueError("no object")
            }
        } catch (e: FileNotFoundError) {
            return dictOf()
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            if (toChange && ((e is OSError) || name != "signed-in.json")) {  // one that makes no sense: everybody signs in again
                throw Unreadable("$name cannot be read (${traceback.typeName(e)})")
            }
            return dictOf()
        }
        _read[name] = Pair(seen, d as Dict)
        return d
    }

    fun _save(name: String, d: Dict) {
        val f: Path = config.DATA_DIR / name
        val tmp = f.withSuffix(".tmp")
        tmp.unlink(missingOk = true)  // one that was left would keep who may read it
        val fd = os.open(tmp, os.O_WRONLY or os.O_CREAT or os.O_EXCL, "600".toInt(8))
        with_(os.fdopen(fd, "w")) { out ->
            json.dump(d, out)
            out.flush()
            os.fsync(out.fileno())
        }
        os.replace(tmp, f)
        _read.remove(name)
    }

    fun _settings(toChange: Boolean = false): Dict {
        return _load("google-signin.json", toChange)
    }

    fun _sessions(toChange: Boolean = false, what: String = "sessions"): MutableMap<String, Dict> {
        val found = _load("signed-in.json", toChange)[what]
        return if (found is Map<*, *>) found.filter { (k, v) -> (v is Map<*, *>) && (v["address"] is String) }.map { (k, v) -> k as String to v as Dict }.toMap(linkedMapOf()) else linkedMapOf()
    }

    fun _note(sessions: Map<String, Dict>, known: Map<String, Dict>? = null) {
        _save("signed-in.json", dictOf("sessions" to sessions, "known" to (if (known == null) _sessions(true, "known") else known)))
    }

    /** `d`: of this reading of the list, and its very entries. */
    fun _people(d: Dict? = null): List<Dict> {
        val found = (d ?: _settings())["people"]
        val fits = { p: Any? -> (p is Map<*, *>) && listOf("address", "profile").all { k -> (p[k] is String) && truthy(p[k]) } }
        return if (found is List<*>) found.filter { p -> fits(p) }.map { it as Dict } else listOf()
    }

    /** The name that leads here from outside, as the owner typed it. */
    fun host(): String {
        return str(_settings()["host"] or { "" }).strip().lower()
    }

    /** Another one each time the door is opened anew or gets another name: what was given out before that is over, also when nobody could note it. */
    fun opened(d: Dict): String {
        return "${s(d["opened"] or { "" })} ${s(d["host"] or { "" })}"
    }

    /** The port for outside may be open: an admin turned it on, there is an admin PIN, and the project's file does not forbid it. Otherwise nobody
     * is signed in there, whatever they were a moment ago. `d`: the settings, when they were read already. */
    fun isOn(d: Dict? = null): Boolean {
        return isSwitchedOn(d) && configured(d) && admins.locked() && admins.CAN && !config.OUTSIDE_NEVER
    }

    /** The switch, as it was left. One that an older version saved says nothing before `carry_over` looked at it. */
    fun isSwitchedOn(d: Dict? = null): Boolean {
        var d = d
        d = if (d == null) _settings() else d
        return d["on"] == true && d["by"] == BY[true]
    }

    /** The port has to be closed. A data folder that is away for a moment is none of that: nobody is signed in then, and it may come back. */
    fun isOver(): Boolean {
        try {
            return "on" in _settings(true) && !isOn()
        } catch (e: Unreadable) {
            return true
        }
    }

    /** Why it went off by itself: "pin" (there was none), "update" (the switch was left on in a server that was closed, or had no PIN), or "". */
    fun whyOff(): String {
        val d = _settings()
        if (d["on"] == true && !admins.locked()) {
            return "pin"
        }
        var why: Any? = null
        return if (d["on"] != true && d["why"].also { why = it } in listOf("pin", "update")) why as String else ""
    }

    /** Once, before the port is first opened. Until 26.22 it needed OUTSIDE=1 as well: a switch that was left on when that line was taken away
     * does not open it now, and neither does one without a PIN. */
    fun carryOver() {
        _lock.hold {
            val d = _settings(true)
            if (d["on"] == true && !eq(d["by"], BY[true])) {
                if (config.OUTSIDE_ASKED && admins.locked()) {
                    _save("google-signin.json", dictOf(*d.pairs, "by" to BY[true]))
                } else {
                    _turnOff(d, "update")
                }
            }
        }
    }

    /** There is no PIN: the switch goes off, and the next PIN does not turn it on again. Only what says "on" is written. */
    fun withoutAPin() {
        _lock.hold {
            val d = _settings(true)
            if (d["on"] == true && !admins.locked()) {
                _turnOff(d, "pin")
            }
        }
    }

    fun _turnOff(d: Dict, why: String) {
        _save("google-signin.json", dictOf(*d.pairs, "on" to false, "by" to BY[false], "why" to why))
    }

    /** The switch was used, whichever way it is now. Home's port refuses who comes from outside from then on: closed is closed for everybody.
     * Settings that cannot be read say nothing about it, so it stays closed then too. */
    fun wasOn(): Boolean {
        try {
            return "on" in _settings(true)
        } catch (e: Unreadable) {
            return true
        }
    }

    fun configured(d: Dict? = null): Boolean {
        var d = d
        d = if (d == null) _settings() else d
        return listOf("host", "client_id", "client_secret").all { k -> (d[k] is String) && truthy(d[k]) }
    }

    /** Whoever is on the list by this address, with a profile that is there: never another one in its place. Twice on the list: it is not said as whom,
     * so nobody. */
    fun _person(address: String): Dict? {
        return _oneOf(_people(), address)
    }

    fun _oneOf(people: List<Dict>, address: String): Dict? {
        val there = if (address.isascii()) people.filter { p -> p.str("address").lower() == address.lower() } else listOf()  // lower() makes an ASCII letter of a few others
        return if (len(there) == 1 && profiles.exists(there[0].str("profile"))) there[0] else null
    }

    /** The person with this address, when they are on the list as they were: whoever left it and is there again has another mark. */
    fun still(address: String, mark: String): Dict? {
        val person = _person(address)
        return if (!person.isNullOrEmpty() && mark.isNotEmpty() && person["mark"] == mark) person else null
    }

    /** The same, whatever their profile is. Unreadable: it cannot be told now. */
    fun isOnList(address: String, mark: String): Boolean {
        val d = _settings(true)
        if ("on" !in d) {
            throw Unreadable("google-signin.json is away")
        }
        return _people().any { p -> p.str("address").lower() == address.lower() && p["mark"] == mark }
    }

    /** An address as the log has it. */
    fun hidden(address: String): String {
        val (name, _, at) = address.partition("@")
        return re.sub("""[^\w.@*-]""", "", "${s(name.cut(0, 1))}***@${s(at)}").cut(0, 80)
    }

    // ── to Google and back ──

    fun _madeFrom(secret: String, what: String): String {
        return base64.urlsafeB64encode(hashlib.sha256("$what:$secret".encode()).digest()).decode().rstrip("=")
    }

    fun _wayBack(): String {
        return "https://${host()}/auth/callback"
    }

    /** (where the browser goes, the secret for its cookie). */
    fun begin(): Pair<String, String> {
        if (!isOn()) {
            throw SignInError("not_ready")
        }
        val secret = secrets.tokenUrlsafe(32)
        val asked = dictOf(
            "client_id" to _settings().getValue("client_id"),
            "redirect_uri" to _wayBack(),
            "response_type" to "code",
            "scope" to "openid email",
            "state" to _madeFrom(secret, "state"),
            "nonce" to _madeFrom(secret, "nonce"),
            "code_challenge" to base64.urlsafeB64encode(hashlib.sha256(_madeFrom(secret, "verifier").encode()).digest()).decode().rstrip("="),
            "code_challenge_method" to "S256",
            "prompt" to "select_account",
        )
        return Pair("$CONSENT?${urllib.parse.urlencode(asked)}", secret)
    }

    /** Google's answer, in the browser that asked: a session's key, and the one by which the browser is known from now on
     * (`known`: the one it has). SignInError when it is worth nothing, or the person is not on the list. */
    fun finish(state: String, code: String, error: String, secret: String, browser: String, known: String = ""): Pair<String, String> {
        var known = known
        val (known_, who) = _whoCame(state, code, error, secret, known); known = known_
        val key: String
        try {
            val (key_, known__) = _comeIn(who, browser.cut(0, 60), known.ifEmpty { secrets.tokenUrlsafe(32) }); key = key_; known = known__
        } catch (e: OSError) {
            print("  sign-in: it could not be written down (${s(e)})")
            throw SignInError("trouble")
        }
        print("  sign-in: ${hidden(who.str("address"))} came in (${browser.cut(0, 60)})")
        return Pair(key, known)
    }

    /** The same, but this browser stays signed out: only who it is, {"address", "mark", ...}, for server/letin.py. */
    fun finishForAQuestion(state: String, code: String, error: String, secret: String, known: String = ""): Dict {
        val who = _whoCame(state, code, error, secret, known).second
        try {
            _lock.hold {
                return _listed(who)
            }
        } catch (e: OSError) {
            print("  sign-in: it could not be written down (${s(e)})")
            throw SignInError("trouble")
        }
    }

    /** (`known`, or "" when it is none of ours; who Google says it is). */
    fun _whoCame(state: String, code: String, error: String, secret: String, known: String): Pair<String, Dict> {
        var known = known
        if (!isOn()) {
            throw SignInError("not_ready")
        }
        if (secret.isEmpty() || !hmac.compareDigest(state.encode(), _madeFrom(secret, "state").encode())) {
            throw SignInError("again")
        }
        if (error.isNotEmpty() || code.isEmpty()) {
            throw SignInError("stopped")
        }
        known = if (_hash(known) in _sessions(what = "known")) known else ""
        return Pair(known, _identity(code.cut(0, 2048), secret, if (known.isNotEmpty()) _hash(known) else ""))
    }

    /** The person of the list that Google's answer is about. At their first time the account's number is noted, and their mark made. */
    fun _listed(who: Dict): Dict {
        val d = _settings(true)
        var person = _oneOf(_people(d), who.str("address")); val there = person
        if (person.isNullOrEmpty() || person["number"] !in listOf(null, "", who.getValue("number"))) {
            print("  sign-in: ${hidden(who.str("address"))} is not on the list")
            throw SignInError("not_listed", who.str("address"))
        }
        if (!truthy(person["number"]) || !truthy(person["mark"])) {
            person = dictOf(*person.pairs, "number" to who.getValue("number"), "mark" to secrets.tokenHex(8))
            _save("google-signin.json", dictOf(*d.pairs, "people" to d.list<Any?>("people").map { p -> if (p === there) person else p }.toMutableList()))  // all of one reading
        }
        return person
    }

    fun _comeIn(who: Dict, browser: String, known: String): Pair<String, String> {
        var key = ""
        _lock.hold {  // nobody leaves the list between the look at it and the session
            val person = _listed(who)
            key = secrets.tokenUrlsafe(32); val now = long(time.time())
            val kept = _alive(_sessions(true), now.toDouble())
            val theirs = kept.filter { (k, s) -> eq(s["address"], person["address"]) }.map { (k, s) -> k }.sortedBy { k -> kept.getValue(k).num("used") }
            for (old in theirs.cut(0, maxOf(0, len(theirs) - MOST_SESSIONS + 1))) {
                kept.remove(old)
            }
            kept[_hash(key)] = dictOf("address" to person["address"], "mark" to person["mark"], "browser" to browser, "made" to now, "used" to now)
            val byAge = _sessions(true, "known").entries.sortedByDescending { b -> _number(b.value["used"]) }
            val browsers = linkedMapOf(_hash(known) to dictOf("address" to person["address"], "used" to now)).apply { putAll(byAge.cut(0, MOST_KNOWN - 1).filter { (k, b) -> k != _hash(known) }.associate { (k, b) -> k to b }) }
            _note(kept, browsers)
        }
        return Pair(key, known)
    }

    fun _number(v: Any?): Double {
        return if (v is Number) v.toDouble() else if (v == true) 1.0 else 0.0
    }

    // ── what the owner sets, at home (Handler._door_post) ──

    val PIN_FIRST = "set an admin PIN first: Settings > Profiles"

    class SetupError(words: String = "") : ValueError(words)

    /** The name that leads here from outside, as typed in a browser there. `but`: whether this page itself was opened by it. */
    fun setAddress(name: Any?, but: (String) -> Any? = { _ -> false }) {
        val name = re.sub("^https://", "", str(name or { "" }).strip().lower()).rstrip("/")
        if (len(name) > 253 || NAME.fullmatch(name) == null || name.endsWith(access.LOCAL_NAMES)) {
            throw SetupError("the address is what you type in a browser outside, like https://music.example.com: no number, no port")
        }
        if (name == access.hostName(config.PUBLIC_HOST)) {
            throw SetupError("your players fetch their music by this name (PUBLIC_HOST), so it has to lead home: use another one for outside")
        }
        if (truthy(but(name))) {
            throw SetupError("you opened this page by that name, and it would shut you out: open it by the server's IP address, or use another name for outside")
        }
        _lock.hold {
            val d = _settings(true)
            _save("google-signin.json", dictOf(*d.pairs, "host" to name, "opened" to (if (d["host"] == name) d["opened"] else secrets.tokenHex(8))))
        }
    }

    /** The client made at Google. An empty secret keeps the one there is, for the same client. */
    fun setClient(clientId: Any?, secret: Any?) {
        val (clientId_, secret_) = Pair(str(clientId or { "" }).strip(), str(secret or { "" }).strip()); val clientId = clientId_; var secret = secret_
        if (re.fullmatch("""[\w.-]{1,200}\.apps\.googleusercontent\.com""", clientId) == null) {
            throw SetupError("the client ID ends with .apps.googleusercontent.com")
        }
        _lock.hold {
            val d = _settings(true)
            secret = secret.ifEmpty { (if (eq(d["client_id"], clientId)) d.str("client_secret", "") else "") }
            if (re.fullmatch("""[\x21-\x7e]{1,200}""", secret) == null) {
                throw SetupError("paste the client's secret as well")
            }
            _save("google-signin.json", dictOf(*d.pairs, "client_id" to clientId, "client_secret" to secret))
        }
    }

    fun switch(on: Boolean) {
        _lock.hold {
            val d = _settings(true)
            if (!on && "on" !in d) {
                if (access.ownDoor) {
                    throw Unreadable("google-signin.json is away")  // it was on: "off" would not be kept
                }
                return  // it never was: home's port stays as it is (was_on)
            }
            if (on && config.OUTSIDE_NEVER) {
                throw SetupError("OUTSIDE in the project's file forbids it: take that line away first")
            }
            if (on && !admins.locked()) {
                throw SetupError(PIN_FIRST)
            }
            if (on && !(configured() && _people().isNotEmpty())) {
                throw SetupError("first the address, Google, and who may come in")
            }
            val anew = if (on && !(d["on"] == true && eq(d["by"], BY[true]))) dictOf("opened" to secrets.tokenHex(8)) else dictOf()
            _save("google-signin.json", dictOf(*d.filter { (k, v) -> k != "why" }.pairs, "on" to on, "by" to BY[on], *anew.pairs))
        }
    }

    /** Somebody more on the list, or another profile for who is there: theirs from the next thing they do. */
    fun putPerson(address: Any?, profile: Any?) {
        val address = str(address or { "" }).strip().lower()
        if (MAIL.fullmatch(address) == null) {
            throw SetupError("type the address of a Google account")
        }
        if (profile !is String || !profiles.exists(profile)) {
            throw SetupError("choose a profile")
        }
        _lock.hold {
            val d = _settings(true); var people = _people()
            val there = people.firstOrNull { p -> p.str("address").lower() == address }
            people = people.filter { p -> p === there || p.str("address").lower() != address }  // twice, in a file changed by hand
            if (there.isNullOrEmpty() && len(people) >= MOST_PEOPLE) {
                throw SetupError("there is room for $MOST_PEOPLE people")
            }
            val changed = if (!there.isNullOrEmpty()) people.map { p -> if (p === there) dictOf(*p.pairs, "profile" to profile) else p } else (people + listOf(dictOf("address" to address, "profile" to profile)))
            _save("google-signin.json", dictOf(*d.pairs, "people" to changed))
        }
    }

    /** Off the list, and out of every browser. */
    fun removePerson(address: Any?) {
        val address = str(address or { "" }).strip().lower()
        _lock.hold {
            _save("google-signin.json", dictOf(*_settings(true).pairs, "people" to _people().filter { p -> p.str("address").lower() != address }))
            val (sessions, known) = listOf("sessions", "known").map { what -> _sessions(true, what).filter { (k, v) -> v.str("address").lower() != address }.toMutableMap() }
            _note(sessions, known)
        }
    }

    /** `shown`: as `public` names it. */
    fun removeBrowser(shown: Any?) {
        _lock.hold {
            for (k in _sessions().keys.filter { k -> k.cut(0, SHOWN) == shown }) {
                leave(k)
            }
        }
    }

    /** Everybody out from now on. OSError: only until the next start, as it could not be written down. */
    fun removeBrowsers() {
        _lock.hold {
            _ended.addAll(_sessions().keys)
            _ended.addAll(_sessions(true).keys)
            _note(linkedMapOf())
        }
    }

    /** For the settings page: never the secret or a key. */
    fun public(): Dict {
        val d = _settings(); val now = time.time()
        val browsers = _alive(_sessions(), now).mapNotNull { (k, s) -> val p = _person(s.str("address")); if ((!p.isNullOrEmpty() && truthy(s["mark"]) && s["mark"] == p["mark"])) Pair(k, s) else null }
        return dictOf(
            "on" to isSwitchedOn(),
            "host" to host(),
            "client_id" to str(d["client_id"] or { "" }),
            "has_secret" to truthy(d["client_secret"]),
            "way_back" to (if (host().isNotEmpty()) _wayBack() else ""),
            "people" to _people().map { p -> dictOf("address" to p["address"], "profile" to p["profile"], "came" to truthy(p["number"])) },
            "browsers" to
                browsers.sortedBy { b -> -b.second.num("used") }.map { (k, s) -> dictOf("id" to k.cut(0, SHOWN), "address" to s["address"], "browser" to s.get("browser", ""), "made" to s.get("made", 0), "used" to s["used"]) },
        )
    }

    /** Who Google says it is: {"address", "number"}. `known`: the browser's hash, "" for a stranger's. */
    fun _identity(code: String, secret: String, known: String): Dict {
        val asking = if (known.isNotEmpty()) _askingKnown else _asking
        if (!asking.enter()) {
            throw SignInError("busy")
        }
        val said: Dict
        try {
            val now = time.monotonic()
            _lock.hold {
                val tried = _tried.getOrPut(known) { deque(maxlen = TRIES) }
                if (len(tried) == TRIES && now - tried[0] < TRIES_SECONDS) {
                    throw SignInError("busy")
                }
                tried.append(now)
            }
            said = _exchange(code, secret)
        } finally {
            asking.leave()
        }
        val right: Boolean
        val address: Any?
        val number: Any?
        val verified: Any?
        try {
            val part = said.str("id_token").split(".")[1]
            val claims = json.loads(base64.urlsafeB64decode(part + "=".repeat((-len(part)).mod(4)))) as? Dict ?: throw TypeError("claims are no object")
            right = 
                claims.getValue("iss") in ISSUERS &&
                eq(claims.getValue("aud"), _settings()["client_id"]) &&
                eq(claims.get("azp", claims.getValue("aud")), claims.getValue("aud")) &&
                float(claims.getValue("exp")) > time.time() - CLOCK_OFF &&
                hmac.compareDigest(str(claims.getValue("nonce")).encode(), _madeFrom(secret, "nonce").encode())
            address = claims["email"]; number = claims.getValue("sub"); verified = claims["email_verified"]
        } catch (e: Exception) { if (e !is KeyError && e !is IndexError && e !is TypeError && e !is ValueError && e !is AttributeError) throw e
            throw SignInError("again")
        }
        if (!right || number !is String || number.isEmpty()) {
            throw SignInError("again")
        }
        if (verified != true || address !is String || "@" !in address) {
            throw SignInError("not_verified")
        }
        return dictOf("address" to address, "number" to number)
    }

    fun _exchange(code: String, secret: String): Dict {
        val d = _settings()
        val form = dictOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "client_id" to d.getValue("client_id"),
            "client_secret" to d.getValue("client_secret"),
            "redirect_uri" to _wayBack(),
            "code_verifier" to _madeFrom(secret, "verifier"),
        )
        val req = urllib.request.Request(TOKEN, data = urllib.parse.urlencode(form).encode(), headers = dictOf("User-Agent" to "wax-player", "Accept" to "application/json"))
        val said = try {
            fetching.parsed(fetching.ask(req, timeout = 15.0, most = MOST_ANSWER.toLong(), follow = false).third)  // the client's secret goes to one address only
        } catch (e: urllib.error.HTTPError) {
            var word = ""
            var found: Any? = word
            try {
                found = (fetching.parsed(e.body) as? Map<*, *> ?: throw AttributeError("no 'get'"))["error"]
            } catch (x: Exception) { if (x !is ValueError && x !is AttributeError) throw x }
            word = if (found in GOOGLE_SAYS) found as String else ""  // nothing from elsewhere goes into the log as it is
            print("  sign-in: Google said no (${s(e.code)}${if (word.isNotEmpty()) " " + word else ""})")
            if (word in listOf("invalid_client", "unauthorized_client", "redirect_uri_mismatch")) {
                throw SignInError("trouble")  // the owner's to put right: the client's secret, or what Google was told about it
            }
            throw SignInError(if (e.code >= 500 || e.code == 429) "no_google" else "again")  // a code that was used, or another client's
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            print("  sign-in: Google could not be reached (${traceback.typeName(e)})")
            throw SignInError("no_google")
        }
        return if (said is Map<*, *>) said as Dict else dictOf()
    }

    // ── sessions ──

    fun _hash(key: String): String {
        return hashlib.sha256(key.encode()).hexdigest()
    }

    /** Not one from long before, nor from long after: written by a clock that was wrong. */
    fun _alive(sessions: Map<String, Dict>, now: Double): MutableMap<String, Dict> {
        return sessions.filter { (k, s) -> k !in _ended && (s["used"] is Number) && abs(now - s.num("used")) < DAYS * 86400 }.toMutableMap()
    }

    /** Who is signed in with this key: {"session", "address", "profile"}, or None. */
    fun byKey(key: String): Dict? {
        return if (key.isNotEmpty()) bySession(_hash(key)) else null
    }

    fun bySession(session: String): Dict? {
        val s = if (isOn()) _alive(_sessions(), time.time())[session] else null
        val person = if (!s.isNullOrEmpty()) _person(s.str("address")) else null
        if (person.isNullOrEmpty() || !truthy(s!!["mark"]) || s["mark"] != person["mark"]) {  // off the list, or on it again since: they sign in anew
            return null
        }
        return dictOf("session" to session, "address" to person["address"], "mark" to person["mark"], "profile" to person["profile"])
    }

    /** Notes that this session is in use, now and then. When it cannot be written down (a full disk), they stay in all the same. */
    fun used(session: String) {
        val now = long(time.time())
        if (now - (_sessions()[session] ?: dictOf()).num("used", now.toDouble()) < USED_EVERY || now - _noted.get(session, 0.0) < truediv(USED_EVERY, 12)) {
            return
        }
        _lock.hold {
            _noted[session] = now.toDouble()
            try {
                val kept = _alive(_sessions(true), now.toDouble())
                if (session in kept) {
                    _note(LinkedHashMap(kept).apply { put(session, dictOf(*kept.getValue(session).pairs, "used" to now)) })
                }
            } catch (e: OSError) {
                print("  sign-in: the last use could not be written down (${s(e)})")
            }
        }
    }

    /** Signed out from now on. OSError: only until the next start, as it could not be written down. */
    fun leave(session: String) {
        _lock.hold {
            _ended.add(session)
            val kept = _sessions(true)
            if (!kept.remove(session).isNullOrEmpty()) {
                _note(kept)
            }
        }
    }

    /** 'Safari on iPhone', from what the browser says: to be recognised in a list, nothing more. */
    fun browserName(agent: String): String {
        val app = listOf(
                Pair("Edg", "Edge"), Pair("Firefox/", "Firefox"), Pair("FxiOS/", "Firefox"), Pair("Chrome/", "Chrome"), Pair("CriOS/", "Chrome"), Pair("Safari/", "Safari")).filter { (part, n) ->
                part in agent }.map { (part, n) -> n }.firstOrNull() ?:
            "A browser"
        val places = listOf(Pair("iPhone", "iPhone"), Pair("iPad", "iPad"), Pair("Android", "Android"), Pair("Mac OS X", "Mac"), Pair("Windows", "Windows"), Pair("Linux", "Linux"))
        val place = places.filter { (part, n) -> part in agent }.map { (part, n) -> n }.firstOrNull() ?: ""
        return if (place.isNotEmpty()) "$app on $place" else app
    }
}
