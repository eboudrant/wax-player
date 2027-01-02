package server

import base.*

/**
 * wax-player: a device that a person of the list lets in, for the port for outside (server/door.py)
 * The device opens /auth/device in a browser. There the person signs in as always (server/signin.py), and is asked "Let this device in?". One press, and
 * the device gets a code, which it changes for a place of its own in the list (server/invitation.py), with a key that it made itself.
 *
 * - what the device asks with: `ask`, the hash of a proof that it keeps, and the name it calls itself. Both wait in a cookie of the browser. They are
 *   what anybody may have put in a link, so they only choose what the question says.
 * - who is asked: whoever is signed in in this browser. Who was not, signs in for this question alone: the browser gets a cookie that is good for the
 *   question and nothing else, not even for the next one, for ASKING seconds, and stays signed out.
 * - the press counts once, from the question itself: a word that is only in that page, for this browser, this person, this `ask` and this name.
 * - the code: one use, GOOD seconds, only for who has the proof. It goes to the one way back there is, WAY_BACK, which no request can change; beside it
 *   the name of this server (`from`): a device that began with another name sends nothing. Somebody between the two would get in without it.
 * - all of it is only in memory, as hashes, and ends with the opening of the door it was made in, and when everything is removed at home (`end`).
 * The shapes are in shared/cases/sign-in.json. */
object letin {
    val SCHEME = "io.github.eboudrant.wax-player"  // the standard's form of such a name: one that its owner holds, turned round (RFC 8252, 7.1)
    val WAY_BACK = "$SCHEME:/in"
    val ASKING = 600  // seconds from the question to the press, with the sign-in at Google in between
    val GOOD = 120  // seconds for a code
    val KEPT = 900  // seconds that a code is known after it was made: "used" and "old" are said so long
    var MOST = 100  // of each kind at once; the oldest leaves. Only who is on the list makes any
    val MOST_EACH = 10  // for one person: nobody pushes out what is somebody else's

    val _lock = threading.RLock()
    val _people: base.OrderedDict<String, Dict> = collections.OrderedDict()  // hash of a browser's cookie -> who signed in there for the question
    val _questions: base.OrderedDict<String, Dict> = collections.OrderedDict()  // the browser -> the question that is open there
    val _codes: base.OrderedDict<String, Dict> = collections.OrderedDict()  // hash of a code -> what it is for

    fun _put(kept: base.OrderedDict<String, Dict>, k: String, v: Dict, seconds: Int) {
        val now = time.monotonic()
        for (old in kept.filter { (x, d) -> d.num("until") <= now }.map { (x, d) -> x }) {
            kept.remove(old)
        }
        kept.remove(k)
        val theirs = kept.filter { (x, d) -> eq(d["address"], v["address"]) }.map { (x, d) -> x }
        for (old in theirs.cut(0, maxOf(0, len(theirs) - MOST_EACH + 1))) {
            kept.remove(old)
        }
        while (len(kept) >= MOST) {
            kept.popitem(last = false)
        }
        kept[k] = dictOf(*v.pairs, "until" to now + seconds, "opened" to signin.opened(signin._settings()))
    }

    /** What is there and still counts, for this opening of the door. */
    fun _get(kept: base.OrderedDict<String, Dict>, k: String): Dict? {
        val d = kept[k]
        return if (!d.isNullOrEmpty() && d.num("until") > time.monotonic() && signin.isOn() && d["opened"] == signin.opened(signin._settings())) d else null
    }

    // ── the question ──

    /** The cookie for what a device asks with, or "" when it is no question. */
    fun asked(ask: Any?, device: Any?): String {
        if (ask !is String || re.fullmatch("[0-9a-f]{64}", ask) == null) {
            return ""
        }
        return ask + "." + base64.urlsafeB64encode(invitation.deviceName(device).encode()).decode().rstrip("=")
    }

    /** (ask, the device's name) out of that cookie. */
    fun read(cookie: String): Pair<String, String>? {
        val (ask, _, name) = cookie.cut(0, 400).partition(".")
        suppress<ValueError> {
            val device = base64.b64decode(name + "=".repeat((-len(name)).mod(4)), altchars = b("-_"), validate = true).decode()
            if (cookie.isNotEmpty() && asked(ask, device) == cookie) {
                return Pair(ask, device)
            }
        }
        return null
    }

    /** Somebody signed in only to answer this question: the cookie by which their browser is known, for that alone. `session`: who was signed in there
     * already, for `end`. */
    fun signedInForIt(person: Dict, ask: String, session: Dict? = null): String {
        val token = secrets.tokenUrlsafe(32)
        _lock.hold {
            _put(
                _people,
                signin._hash(token),
                dictOf("address" to person.str("address"), "mark" to person.str("mark"), "ask" to ask, "browser" to (session ?: dictOf()).get("session", "")),
                ASKING,
            )
        }
        return token
    }

    /** Who is asked: {"by": the browser, "browser": its session or "", "address", "mark", "profile"}. `ask`: about this question, "": about whatever
     * is open there. Who signed in for the question goes before who was signed in already: they chose another account. */
    fun who(token: String, session: Dict?, ask: String = ""): Dict? {
        var by = if (token.isNotEmpty()) signin._hash(token) else ""; var d: Dict? = null
        _lock.hold {
            if (by.isNotEmpty()) {
                d = _get(_people, by)
                d = if (!d.isNullOrEmpty() && ask in listOf("", d!!["ask"])) d else null
            }
        }
        if (d.isNullOrEmpty() && !session.isNullOrEmpty() && truthy(session["address"])) {
            by = session.str("session"); d = dictOf("address" to session["address"], "mark" to session["mark"], "browser" to session["session"])
        }
        val person = if (!d.isNullOrEmpty()) signin.still(d!!.str("address"), d!!.str("mark")) else null
        return if (!person.isNullOrEmpty()) dictOf("by" to by, "browser" to d!!.str("browser"), *listOf("address", "mark", "profile").associateWith { k -> person.getValue(k) }.toMutableMap().pairs) else null
    }

    /** The word for the page's two buttons. One question at a time in a browser. */
    fun question(person: Dict, ask: String, device: String): String {
        val word = secrets.tokenUrlsafe(32)
        _lock.hold {
            _put(
                _questions,
                person.str("by"),
                dictOf("word" to signin._hash(word), "ask" to ask, "device" to device, *listOf("address", "mark", "browser").associateWith { k -> person.getValue(k) }.toMutableMap().pairs),
                ASKING,
            )
        }
        return word
    }

    /** The press: the whole way back, or "" when it was not to the question that is open in this browser. That one is over then, either way. */
    fun answer(person: Dict, word: String, yes: Boolean): String {
        _lock.hold {
            val q = _get(_questions, person.str("by"))
            if (q.isNullOrEmpty() || !secrets.compareDigest(q.str("word"), signin._hash(word)) || !eq(Pair(q["address"], q["mark"]), Pair(person.str("address"), person.str("mark")))) {
                return ""
            }
            _questions.pop(person.str("by"))
            if (!yes) {
                return _wayBack("no" to "1")
            }
            val code = secrets.tokenUrlsafe(32)
            _put(
                _codes,
                signin._hash(code),
                dictOf(*listOf("ask", "device", "address", "mark", "browser").associateWith { k -> q.getValue(k) }.toMutableMap().pairs, "good" to time.monotonic() + GOOD, "used" to false),
                KEPT,
            )
            return _wayBack("code" to code)
        }
    }

    fun _wayBack(vararg says: Pair<String, Any?>): String {
        return "${s(WAY_BACK)}?${urllib.parse.urlencode(dictOf(*says, "from" to signin.host()))}"
    }

    /** The question was answered: the browser that signed in for it is nobody's again. */
    fun leave(token: String) {
        _lock.hold {
            _people.remove(signin._hash(token))
        }
    }

    /** Somebody at home removed everything, or this browser (as `signin.public` names it): what is under way ends too,
     * also what was pressed there with another account. */
    fun end(browser: String = "") {
        _lock.hold {
            for (kept in listOf(_people, _questions, _codes)) {
                for (k in kept.filter { (k, d) -> browser.isEmpty() || d.str("browser").startsWith(browser) }.map { (k, d) -> k }) {
                    kept.remove(k)
                }
            }
        }
    }

    // ── the device ──

    /** The device that comes with a code, its proof and its own new key is in: the answer of `invitation.redeem`, also when it asks the same again. */
    fun redeem(code: Any?, proof: Any?, key: Any?): Dict {
        if (!listOf(code, proof, key).all { v -> invitation.isSecret(v) } || len(mutableSetOf(code, proof, key)) < 3) {
            throw invitation.Refused("unclear")
        }
        val given = signin._hash(code as String); val k = signin._hash(key as String)
        _lock.hold {
            if (!signin.isOn()) {
                throw invitation.Refused("trouble")
            }
            val there = invitation.cameWith(given, k)
            if (!there.isNullOrEmpty()) {  // its answer got lost, maybe with a restart since
                return there
            }
            val d = _get(_codes, given)
            if (d.isNullOrEmpty()) {
                throw invitation.Refused("unknown")
            }
            if (!secrets.compareDigest(d.str("ask"), hashlib.sha256((proof as String).encode()).hexdigest())) {
                _codes.pop(given)  // somebody else has it: it is worth nothing to anybody now
                throw invitation.Refused("unknown")
            }
            if (truthy(d["used"])) {
                throw invitation.Refused("used")
            }
            if (time.monotonic() >= d.num("good")) {
                throw invitation.Refused("old")
            }
            val said = invitation.letIn(d.str("address"), d.str("mark"), d.str("device"), key, given)
            d["used"] = true
            return said
        }
    }
}
