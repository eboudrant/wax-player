package server

import base.*
import server.handler.BadBody
import server.handler.Handler
import server.handler.MAX_BODY_BYTES
import server.handler.MAX_QUEUE_BYTES
import server.handler.Server

/**
 * wax-player: a second port, for outside only (OUTSIDE_PORT)
 * Off, until an admin turns it on (Settings > Wax Everywhere), and only with an admin PIN. Whoever signs in (server/signin.py) finds the music, their
 * own likes, history and statistics, and plays in their own browser. No settings, no way into files or folders, no device of the house: that is
 * home's. A track is named by its path inside the library, as everywhere.
 *
 * Port 8780 is home's, without a sign-in, and is never forwarded. This one asks everybody who they are, from home too: which door somebody came
 * through is known for sure.
 *
 * One check comes before everything else (`parse_request`): before a route is looked for, and whatever the method. What it does not name it
 * refuses, so a function that is added to wax-player later is closed here until somebody writes it down:
 * - OPEN: what answers without a sign-in, also the question of a device that asks to be let in (server/letin.py);
 * - INSIDE: what answers whoever is signed in;
 * - GUEST: what answers a guest of a jam (server/guests.py), while there can be one, and GUESTS_PAGE what is there before they are in. Under /jam only
 *   their pass is looked at, and nowhere else is it: it opens nothing of INSIDE, and a sign-in or a device's key is nothing there.
 * While this port is wanted, port 8780 refuses what shows that it comes from outside (server/access.py own_door, Handler._safely). */
object door {
    var OPEN: List<Pair<String, re.Pattern>> = listOf(  // (method, the whole path)
        Pair("GET", re.compile("/auth|/auth/(?:google|callback|device)|/api/hello")),
        Pair("POST", re.compile("/auth/(?:join|device)")),
    )
    // What there is for who signed in. A place of the page that asks for something else here shows it not (static/js/api.js OUTSIDE)
    var INSIDE: List<Pair<String, re.Pattern>> = listOf(
        Pair("GET", re.compile("""/|/index\.html|/auth/me|/art/[\w.-]+""")),
        Pair(
            "GET",
            re.compile("""/static/(?!(?i:lab)(?:/|$))[\w-][\w.-]*(?:/[\w-][\w.-]*)*"""),
        ),  // the page's files by their plain names; the component lab is for home only
        Pair("GET", re.compile("/api/order|/api/labels/hidden|/api/decades")),  // not in Python: of their own profile (server/orders.kt, decades.kt), and everybody's (server/labels.kt)
        Pair("GET", re.compile("/api/(?:hello|status|setup|profiles|albums|tracks|catalog|search|tags|labels|liked/tracks|history|stats(?:/library|/listening)?)")),
        Pair("GET", re.compile("""/api/albums/\d{1,12}|/api/tracks/\d{1,12}/(?:waveform|meters)""")),
        Pair("GET", re.compile("/api/(?:playing|renderers|events|player|player/queue)")),
        Pair("GET", re.compile("""/(?:media|api/files)/\d{1,12}(?:\.\w+)?""")),
        Pair("POST", re.compile("""/auth/out|/api/(?:like|outbox|browser/(?:sync|select|bye))|/api/albums/\d{1,12}/tags|/api/history/\d{1,12}/play""")),
        Pair("POST", re.compile("/api/player/(?:play|pause|resume|stop|next|previous|seek|jump|volume|repeat|shuffle|sleep)")),
        Pair("POST", re.compile("/api/player/queue/(?:add|remove|move|jump|clear)")),
        Pair("GET", re.compile("/api/playlists(?:/${playlists.ID_RE.pattern})?")),  // of their own profile, as every way to one (playlists._mine)
        Pair("POST", re.compile("/api/playlists(?:/${playlists.ID_RE.pattern}/(?:add|remove|put_back|move|rename|delete|restore|purge))?")),
        Pair(
            "GET",
            re.compile("""/api/podcasts(?:/(?:liked|bookmarks|(?:episodes/)?\d{1,15}))?"""),
        ),  // those this person follows. `look`, `add` and `check` make the server fetch: home only
        Pair("POST", re.compile("""/api/podcasts/(?:\d{1,15}/(?:remove|restore)|episodes/\d{1,15}|bookmark)""")),
    )

    val GUESTS_PAGE: List<Pair<String, re.Pattern>> = listOf(  // the same whether a jam runs or not
        Pair("GET", re.compile("""/jam|/jam/(?:page\.js|page\.css|font/(?:michroma|barlow-(?:400|600|700))\.woff2)""")),
        Pair("POST", re.compile("/jam/(?:look|join)")),
    )
    val GUEST: List<Pair<String, re.Pattern>> = listOf(
        Pair("GET", re.compile("""/jam/(?:now|search|cover/[\w-]{16})""")),
        Pair("POST", re.compile("/jam/(?:add|take|skip|leave)")),
    )
    val FONTS = mapOf(
        "michroma" to "michroma-v21-400-latin",
        "barlow-400" to "barlow-v13-400-latin",
        "barlow-600" to "barlow-v13-600-latin",
        "barlow-700" to "barlow-v13-700-latin",
    )
    // what a visitor may say here in a header of ours. Not who listens, that they are an admin, or that they are another server of the house
    val THEIRS = listOf("x-wax-client", "x-wax-zone")
    val KEY = "X-Wax-Key"  // of a device that came in with an invitation (server/invitation.py). Never answered with another address to go to

    // __Host-: the browser takes such a cookie only over https, from this very name, and no other name of the same domain can set it
    val START = "__Host-wax_start"; val SESSION = "__Host-wax_session"; val KNOWN = "__Host-wax_known"; val REFUSED = "__Host-wax_refused"
    val ASKED = "__Host-wax_asked"; val ASKER = "__Host-wax_asker"  // a device that asks to be let in, and who signed in to answer that (server/letin.py)
    val PASS = "__Host-wax_jam"  // of a guest
    val FOR_DEVICE = "device."  // before the question and the secret in START: this sign-in is for that one alone
    val KNOWN_DAYS = 400  // as long as a browser keeps a cookie
    // A browser that was here goes to this name by https only, also when somebody types it without: from the first visit on, nobody on the way can answer in
    // our place. It holds for every port of the name and outlasts the switch, so for half a year only, and for no other name of the domain.
    val ONLY_HTTPS = "max-age=${180 * 86400}"
    // What the sign-in page says: the title, the words (<who> is the refused address), a note over the button, the button ("": none)
    val ASK = listOf("Sign in to listen", "Only people on the list of this server get in. Google tells it only your e-mail address.")
    val GOOGLE = "Sign in with Google"
    val ASK_IN_A_JAM = "Only people on the list of this server get in, and guests of a jam while it runs. Google tells it only your e-mail address."
    val PAGES = mapOf(
        "" to (ASK + listOf("", GOOGLE)),
        "out" to (ASK + listOf("You are signed out here. Sign in again to go on.", GOOGLE)),
        "again" to (ASK + listOf("The sign-in was not finished. Begin again.", GOOGLE)),
        "stopped" to (ASK + listOf("The sign-in was not finished. Begin again.", GOOGLE)),
        "not_listed" to listOf(
            "This account is not on the list",
            "You are signed in at Google as <who>. Ask the person whose music this is to add this e-mail address.",
            "",
            "Use another account",
        ),
        "not_verified" to listOf("Google has not confirmed this address", "Confirm it in your Google account, then sign in again.", "", "Use another account"),
        "no_google" to listOf(
            "Google does not answer",
            "The sign-in needs Google. Try again in a few minutes. Who is signed in already can go on listening.",
            "",
            "Try again",
        ),
        "busy" to listOf("Too many tries", "Wait a few minutes, then try again.", "", ""),
        "not_ready" to listOf("Closed at the moment", "Nobody can sign in here now. Ask the person whose music this is.", "", ""),
        "trouble" to listOf("The sign-in does not work now", "Something has to be put right at home. Tell the person whose music this is.", "", "Try again"),
    )
    // The question of a device that asks to be let in
    val QUESTION = listOf(
        "Let this device in?",
        "It calls itself <device>, and hears music as <who>, with the account <address>. Only if you have just begun this on the device yourself.",
    )
    val ASKS = "A device asks to be let in. Sign in first, then you are asked."
    val OVER = listOf("This is over", "It took too long, or was answered already. Begin again on the device.", "", "")
    val FULL = listOf("There is no room for one more", "You have let in ${invitation.MOST_SIGNED} devices. One of them has to be removed first, at home.", "", "")
    val PAGE_MAY = "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"  // the sign-in page
    val QUESTION_MAY = PAGE_MAY.replace("form-action 'none'", "form-action 'self' ${letin.SCHEME}:")  // the press leads on to the device
    // Our pages, whole. Cloudflare writes "[email protected]" where an address stands, and adds a script that puts it back, which PAGE_MAY keeps out.
    // no-transform forbids that and any other change; <!--email_off--> round an address is Cloudflare's own word for it
    val AS_IT_IS = "no-store, no-transform"
    val NOBODY = dictOf("pin" to true, "device" to false, "may" to false)  // there is nothing for an admin here
    val GUESTS_COLORS = (listOf("surface", "surface-top", "danger", "on-primary", "on-person") + jam.COLORS.map { c -> "person-$c" })
    val JAM_FILES = mapOf("/jam" to Pair("page.html", "text/html"), "/jam/page.js" to Pair("page.js", "text/javascript"), "/jam/page.css" to Pair("page.css", "text/css"))
    // its own script by the whole address: no other file of ours runs there, as whoever is signed in on that phone has the same origin
    val JAM_MAY =
        "default-src 'none'; script-src {script}; style-src {style}; img-src 'self'; font-src 'self'; connect-src 'self';" +
        " base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
    var LOOK_AGAIN = 2.0  // seconds: somebody who is removed hears music no longer than this and what their browser has already

    var REST = 1.0  // seconds for what a stranger sends along with a request that is refused
    var COMING = 20.0  // seconds for a request to arrive whole and be known as somebody's: it is a stranger's until then
    var MOST_COMING = 40  // of those at once
    val NOT_KEPT = "signed out, but this server could not write it down"
    val MOST_OPEN = 200  // connections at once, all of them. Home has its own, and what the system has left
    val MOST_EACH = 120  // answers at once for one person: a page asks for each cover by itself
    val MOST_HEADERS = 32 * 1024  // bytes of one request, before its body, its first line too
    var MOST_LINES = 60  // in the log, a minute, about people who are not signed in
    val MOST_FILES = 8  // of those that are music
    var MOST_HEAVY = 12  // of those that read a lot of the library, being made or waiting for their turn
    val HEAVY = re.compile(
        """/api/(?:albums(?:/\d+)?|tracks|catalog|search|tags|labels|liked/tracks|history|stats(?:/\w+)?|player/queue|playlists(?:/[\w-]+)?|podcasts(?:/.+)?)""",
    )  // what is read; a change of a playlist: _playlists_post
    var HEAVY_WAIT = 20.0  // seconds for such a turn
    val GUESTS = "guests of the jam"  // one person, all of them, in every count here. No address has a space
    val BUSY = "too much at once: wait a moment"
    val DRAWN = re.compile("""/api/tracks/\d+/(?:waveform|meters)""")
    val MOST_DRAWN = 8  // of those, for one person: they are made one at a time for all of outside
    val MOST_GUESTS = 20  // answers at once for all guests together, so the house always has room
    val MOST_GUESTS_HEAVY = 2  // of those that search
    val MOST_FROM_GUEST = 1024  // bytes
    val MOST_LISTENING = 6  // of those that say what plays (/api/events)

    @Volatile var _server: DoorServer? = null
    val _following = threading.Lock()
    var LOOK = 2.0  // seconds between two looks whether it may still be open
    var LONGEST = 60.0  // seconds at most between two tries to open one that stopped by itself
    @Volatile var _looker: Any? = null  // who looks after the port that was opened last, also while it waits for its next try. null: nobody, it is closed

    /** What is read before anybody is known has an end: Python alone would keep some megabytes for each. */
    class _Headers(var rfile: IO, first: ByteArray = ByteArray(0)) : IO {  // first: the request's own line, read already
        var left = maxOf(0, MOST_HEADERS - len(first))

        override fun readline(limit: Int): ByteArray {
            val line = rfile.readline(if (limit >= 0) minOf(limit, left + 1) else left + 1)
            left -= len(line)
            if (left < 0) {
                throw http.client.LineTooLong("the headers")
            }
            return line
        }
    }

    /** Lines in the log of one kind: so many a minute, then how many more there were. */
    class _Lines(more: String) {
        var more = more
        var minute = 0L; var n = 0; var _lock = threading.Lock()

        fun oneMore(): Boolean {
            _lock.hold {
                val now = math.floor(time.monotonic() / 60)
                if (now != minute) {
                    if (n > MOST_LINES) {
                        print("  outside: ${n - MOST_LINES} more $more")
                    }
                    minute = now; n = 0
                }
                n += 1
                return n <= MOST_LINES
            }
        }
    }

    var _strangers = _Lines("requests of people who are not signed in")
    var _guests = _Lines("requests of guests")
    var _errors = _Lines("errors")
    val _joining = access.Share(4)  // devices that come with an invitation, at once

    fun _plain(text: String): String {
        return re.sub("""[^\x21-\x7e]""", "", text)
    }

    /** The colours of the sign-in page, and nothing else of the design (its names and comments would say whose page this is): Black hifi, and Silver
     * hifi where the system is set to light. */
    fun _colors(also: List<String> = listOf()): String {
        val design = config.STATIC_DIR / "wax-design"

        fun of(theme: String): String {
            val said = re.findallGroups("""(--wx-[\w-]+):\s*([^;]+);""", (design / "tokens.css").readText(encoding = "utf-8")).associate { (k, v) -> k to v }.toMutableMap()
            said += re.findallGroups("""(--wx-[\w-]+):\s*([^;]+);""", (design / "themes" / "$theme.css").readText(encoding = "utf-8").partition("}").first).map { (k, v) -> k to v }
            val out = mutableListOf<String>()
            for (role in listOf("bg", "surface-high", "on-surface", "on-surface-v", "outline", "primary") + also) {
                var value = said.getValue("--wx-$role")
                while (value.startsWith("var(")) {
                    value = said.getValue(value.cut(4, -1))
                }
                out.add("--$role: $value;")
            }
            return " ".join(out)
        }

        return "html { color-scheme: dark; ${of("black-hifi")} }\n@media (prefers-color-scheme: light) { html { color-scheme: light; ${of("silver-hifi")} } }"
    }

    fun _named(asked: List<Pair<String, re.Pattern>>, method: String, path: String): Boolean {
        return asked.any { (m, pattern) -> method == m && pattern.fullmatch(path) != null }
    }

    /** How many at once, for each person. */
    class Each(most: Int) {
        var most = most; var _now = Counter<String>(); var _lock = threading.Lock()

        fun enter(who: String, most: Int = 0): Boolean {
            _lock.hold {
                if (_now[who] >= (if (most != 0) most else this.most)) {
                    return false
                }
                _now[who] = _now[who] + 1
                return true
            }
        }

        fun leave(who: String) {
            _lock.hold {
                _now[who] = _now[who] - 1
                if (_now[who] <= 0) {
                    _now.remove(who)
                }
            }
        }
    }

    var _answers = Each(MOST_EACH); var _files = Each(MOST_FILES); var _listening = Each(MOST_LISTENING); var _heavy = Each(MOST_HEAVY); var _drawing = Each(MOST_DRAWN)
    val _reading = threading.Semaphore(1)  // one heavy answer at a time for all of outside: they and home read the library through one door

    /** How many connections: never so many that the system has none left for home. */
    fun room(): Int {
        val there = try {
            // not on Windows

            resource.getrlimit(resource.RLIMIT_NOFILE).first
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return MOST_OPEN
        }
        return if (there == resource.RLIM_INFINITY) MOST_OPEN else maxOf(8, int(minOf(MOST_OPEN.toLong(), there.floorDiv(4))))  // a connection may hold a file as well
    }

    /** Strangers can reach it: so many connections at once and no more, and one that does not say soon who it is, is cut. */
    class DoorServer(serverAddress: Pair<String, Int>, requestHandlerClass: () -> http.server.BaseHTTPRequestHandler, bindAndActivate: Boolean = true) :
        Server(serverAddress, requestHandlerClass, bindAndActivate) {
        var _lock = threading.Lock()
        var _guests: MutableSet<socket.socket> = mutableSetOf()  // connections of a jam's guests: they end as a stranger's, but take no stranger's place
        var _open: MutableMap<socket.socket, Double?> = mutableMapOf()  // connection -> until when a stranger's may stay; None: somebody's
        var most = room()
        var each = minOf(MOST_EACH, most.floorDiv(2))  // nobody fills it for all the others
        @Volatile var serves = true  // until its thread ends, for whatever reason

        override fun serveForever(pollInterval: Number) {
            try {
                super.serveForever(pollInterval)
            } finally {
                serves = false
            }
        }

        override fun processRequest(request: socket.socket, clientAddress: Pair<String, Int>) {
            val full: Boolean
            _lock.hold {
                val strangers = _open.count { (r, until) -> until != null && r !in _guests }
                full = len(_open) >= most || strangers >= minOf(MOST_COMING, most.floorDiv(2))
                if (!full) {
                    _open[request] = time.monotonic() + COMING
                }
            }
            if (full) {
                return shutdownRequest(request)
            }
            return super.processRequest(request, clientAddress)
        }

        fun known(request: socket.socket) {
            _lock.hold {
                if (request in _open) {
                    _open[request] = null
                }
            }
        }

        fun guest(request: socket.socket) {
            _lock.hold {
                if (request in _open) {
                    _guests.add(request)
                }
            }
        }

        override fun shutdownRequest(request: socket.socket) {
            _lock.hold {
                _open.remove(request)
                _guests.remove(request)
            }
            super.shutdownRequest(request)
        }

        /** What nobody foresaw: its kind and where it happened. Not who asked, nor the error's own words, which may repeat what was sent. */
        override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {
            val error = sys.exception()
            if (error !is OSError && _errors.oneMore()) {  // somebody who left is no line in the log
                print("  outside: an error, ${serverlog.what(error!!)}")
            }
        }

        /** Twice a second (serve_forever). */
        override fun serviceActions() {
            val now = time.monotonic()
            _lock.hold {
                val late = _open.filter { (_, until) -> until != null && until < now }.keys.toList()
                for (r in late) {
                    suppress<OSError> {
                        r.shutdown(socket.SHUT_RDWR)  // what waits for it wakes up, and ends it
                    }
                }
            }
        }
    }

    fun _still(who: Dict): Dict? {
        if ("device" !in who) {
            return signin.bySession(who.str("session"))
        }
        try {
            return invitation.bySession(who.str("session"))
        } catch (e: invitation.Refused) {
            return null
        }
    }

    /** What is written goes out for as long as they are signed in: a long answer ends, as a lost line does, once they are not. */
    class _WhileSignedIn(out: IO, who: Dict) : IO {  // Python's __getattr__ is written out below. Never `by out`: a method that IO gets one day would go around `write`
        var _out = out; var _who = who; var _next = time.monotonic() + LOOK_AGAIN

        override val closed get() = _out.closed
        override fun flush() = _out.flush()
        override fun fileno() = _out.fileno()
        override fun close() = _out.close()

        override fun write(b: ByteArray): Int {
            if (time.monotonic() >= _next) {
                if (!eq(_still(_who), _who)) {
                    throw ConnectionResetError("signed out, or another profile")
                }
                _next = time.monotonic() + LOOK_AGAIN
            }
            return _out.write(b)
        }
    }

    class DoorHandler : Handler() {
        var _cookies: Map<String, String> = mapOf()
        override val atDoor get() = true
        var _who: Dict? = null
        var _guest: jam.Guest? = null  // of a jam, looked at under /jam only. Never _who: much here takes that for somebody signed in
        var _device = false  // it said who it is with a key of its own, not with a cookie
        var _underJam = false  // this request is a guest's, or of somebody who wants to be one
        var _pass = ""
        var _renew = ""  // the session's key, when its cookie gets new days with this answer
        var _reads = false  // it holds one of the turns of _reading
        var _counted = ""  // the person this answer is counted for
        var _kept = false  // this answer says who may keep it
        var _referrer = "no-referrer"
        override val sysVersion get() = ""  // strangers are not told which Python answers

        /** False: answered already. The one check that nothing comes before. */
        override fun parseRequest(): Boolean {
            val rest = rfile; rfile = _Headers(rfile, rawRequestline)
            try {
                if (!super.parseRequest()) {
                    return false
                }
            } finally {
                rfile = rest
            }
            closeConnection = true
            val key = headers[KEY]
            for (name in headers.keys().filter { n -> n.lower().startsWith("x-wax-") }.map { n -> n.lower() }.toSet() - THEIRS.toSet()) {
                headers.remove(name)
            }
            outsidecheck.seen(if (command == "GET") path else "", "outside")
            headers["X-Forwarded-For"] = "outside"  // wherever it is asked, this is not home, also when a proxy says nothing
            try {
                _cookies = listOf(START, SESSION, KNOWN, REFUSED, ASKED, ASKER).associateWith { name -> admins.cookieOf(headers, name) }
                val jams = _isJams(pathOnly()) && jam.ready()
                val secret = if (jams) admins.cookieOf(headers, PASS) else ""
                headers.remove("Cookie")  // an admin's, for one: worth nothing here
                if (jams) {
                    return _forGuests(secret)
                }
                if (key == null || pathOnly() == "/auth/join") {  // there a device is a stranger still, whatever it sends along
                    _who = signin.byKey(_cookies.getValue(SESSION))
                } else if (!_knownDevice(key)) {
                    return false
                }
                if (headers["User-Agent"] == outward.USER_AGENT) {  // a feed led this server to itself
                    _takeBody()
                    sendJson(dictOf("error" to "a podcast is not here"), 403)
                } else if (!_fromThisPage()) {
                    _takeBody()
                    sendJson(dictOf("error" to "this did not come from Wax Player's own page"), 403)
                } else if (_letIn(pathOnly())) {
                    if (_who != null) {
                        if (!_answers.enter(_person(), (server as? DoorServer)?.each ?: MOST_EACH)) {
                            _takeBody()
                            _later()
                            return false
                        }
                        _counted = _person()
                        if (headers["Content-Length"].isNullOrEmpty()) {  // what they send along has its time too: `read_json`
                            _stay()
                        }
                        if (!pathOnly().startsWith("/auth")) {  // there they may be signing out
                            wfile = _WhileSignedIn(wfile, _who!!)
                        }
                        if (_device) {
                            invitation.used(_who!!.str("session"), key!!)
                        } else {
                            signin.used(_who!!.str("session"))
                        }
                        if (!_device && pathOnly() in listOf("/", "/auth/me")) {  // answers that nothing keeps
                            _renew = _cookies.getValue(SESSION)
                        }
                    }
                    return true
                } else {
                    _refuse()
                }
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e  // they left, or an address that is none
                // nothing
            }
            return false
        }

        fun _isJams(path: String): Boolean {
            return path == "/jam" || path.startsWith("/jam/")
        }

        /** `parse_request` for what is under /jam. Nobody is signed in here, whatever else they sent along. */
        fun _forGuests(secret: String): Boolean {
            val method = if (command == "HEAD") "GET" else command; val path = pathOnly()
            _cookies = _cookies.mapValues { "" }
            _underJam = true; _pass = secret; _guest = jam.guest(secret)
            if (!_fromThisPage()) {
                _takeBody()
                sendJson(dictOf("error" to "this did not come from Wax Player's own page"), 403)
            } else if (_guest == null) {
                if (_named(GUESTS_PAGE, method, path)) {
                    return true
                }
                _takeBody()
                _notSo(jam.Refused(jam.whyOut(secret)))
            } else if (!_answers.enter(GUESTS, MOST_GUESTS)) {
                _takeBody()
                _later()
            } else {
                _counted = GUESTS
                (server as? DoorServer)?.guest(connection)
                if (_named(GUESTS_PAGE, method, path) || _named(GUEST, method, path)) {
                    return true
                }
                _takeBody()
                _notSo(jam.Refused("asked"))
            }
            return false
        }

        fun _notSo(e: jam.Refused) {
            sendJson(dictOf("error" to e.words, "why" to e.why), e.status)
        }

        /** What a guest asks, and who wants to be one. What goes wrong is told in our words, never in an error's own. */
        fun _jam() {
            try {
                _jamsAnswer(pathOnly())
            } catch (e: jam.Refused) {
                _notSo(e)
            } catch (e: OSError) {
                // they left
            } catch (e: Throwable) { if (e is BaseException) throw e  // one bad request must not look like a dead server
                if (_errors.oneMore()) {
                    print("  outside: an error, ${serverlog.what(e)}")
                }
                if (!_began) {
                    suppress<OSError> {
                        sendJson(dictOf("error" to "That did not work."), 500)
                    }
                }
            }
        }

        fun _jamsAnswer(p: String): Any? {
            if (command == "POST") {
                return _fromGuest(p, _smallJson())
            }
            if (p in JAM_FILES) {
                return _jamsFile(p)
            }
            if (p.startsWith("/jam/font/")) {
                val name = FONTS.getValue(p.removePrefix("/jam/font/").removeSuffix(".woff2"))
                return sendFile(config.STATIC_DIR / "vendor" / "fonts" / "$name.woff2", cache = "public, max-age=604800")
            }
            if (p == "/jam/now") {
                return sendJson(guests.now(_guest!!))
            }
            if (p == "/jam/search") {
                val j = guests.maySearch(_guest!!)
                profiles.use("") {
                    return _inTurn { sendJson(guests.search(j, _query("q"))) }
                }
            }
            val f = guests.cover(_guest!!, p.removePrefix("/jam/cover/"))
            return if (f != null) sendFile(f, cache = "private, max-age=21600") else _notSo(jam.Refused("song"))
        }

        fun _smallJson(): Dict {
            val size = headers["Content-Length"] or { "" }
            if (re.fullmatch("""[1-9]\d{0,3}""", size) == null || int(size) > MOST_FROM_GUEST || headers.getContentType() != "application/json") {
                _takeBody()
                throw jam.Refused("asked")
            }
            val body = try {
                json.loads(rfile.read(int(size)))
            } catch (e: Exception) { if (e !is ValueError && e !is RuntimeError) throw e
                null
            }
            if (body !is Map<*, *>) {
                throw jam.Refused("asked")
            }
            return body as Dict
        }

        fun _fromGuest(p: String, body: Dict): Any? {
            if (p in listOf("/jam/look", "/jam/join")) {
                if (!_joining.enter()) {
                    throw jam.Refused("later")
                }
                val secret = try {
                    if (p == "/jam/look") {
                        return sendJson(guests.look(body["code"]))
                    }
                    jam.join(body["code"], body["name"], _pass, body["once"]).first
                } finally {
                    _joining.leave()
                }
                if (_guest == null && _guests.oneMore()) {
                    print("  outside: somebody joined the jam")
                }
                return sendJson(dictOf("ok" to true), headers = mapOf("Set-Cookie" to _cookie(PASS, secret, jam.LASTS)))
            }
            if (p == "/jam/leave") {
                jam.goes(_guest!!)
                return sendJson(dictOf("ok" to true), headers = mapOf("Set-Cookie" to _cookie(PASS, "", 0)))
            }
            if (p == "/jam/add") {
                return sendJson(guests.add(_guest!!, body["song"]))
            }
            return sendJson((if (p == "/jam/take") guests::take else guests::skip)(_guest!!, body["item"]))
        }

        fun _jamsFile(p: String) {
            val (name, ctype) = JAM_FILES.getValue(p)
            val text = (config.STATIC_DIR / "guest" / name).readText(encoding = "utf-8")
            val body = if (p == "/jam/page.css") text.replace("/*colors*/", _colors(also = GUESTS_COLORS)).encode() else text.encode()
            sendResponse(200)
            sendHeader("Content-Type", "$ctype; charset=utf-8")
            if (p == "/jam") {
                val home = _home() or { "'self'" }
                val whole = if (_home().isNotEmpty()) home + "/jam/page" else home
                val (script, style) = if (_home().isNotEmpty()) Pair("$whole.js", "$whole.css") else Pair(home, home)
                sendHeader("Content-Security-Policy", JAM_MAY.replace("{script}", script).replace("{style}", style))
                sendHeader("Strict-Transport-Security", ONLY_HTTPS)
            }
            sendHeader("X-Content-Type-Options", "nosniff")
            sendHeader("Cache-Control", AS_IT_IS)
            sendHeader("Content-Length", str(len(body)))
            endHeaders()
            if (command != "HEAD") {
                wfile.write(body)
            }
        }

        /** False: answered. Only the key counts then, no cookie beside it. */
        fun _knownDevice(key: String): Boolean {
            _device = true
            _cookies = _cookies.mapValues { "" }
            try {
                _who = invitation.byKey(key)
            } catch (e: invitation.Refused) {
                _takeBody()
                if (command != "POST" || pathOnly() != "/auth/out" || !_givenUp(key)) {
                    _sayNo(e)
                }
                return false
            }
            return true
        }

        /** The one thing for a device that is not let in: signing out, before it was in or once more. True: answered. */
        fun _givenUp(key: String): Boolean {
            var gone = false
            try {
                if (!invitation.giveUp(key)) {
                    return false
                }
                gone = true
            } catch (e: invitation.Refused) {
                _sayNo(e)
            } catch (e: OSError) {
                print("  outside: a device that signed out could not be taken off the list, it cannot be written down (${s(e)})")
                sendJson(dictOf("error" to NOT_KEPT), 500)
            }
            if (gone) {
                sendJson(dictOf("ok" to true))
            }
            return true
        }

        fun _sayNo(e: invitation.Refused) {
            val said = dictOf("error" to e.words, "why" to e.why, *(if (e.why == "signed_out") dictOf("sign_in" to true) else dictOf()).pairs)
            if ("reason" in e.more) {
                said["reason"] = e.more["reason"]
            }
            sendJson(said, e.status, headers = mapOf("X-Wax-Why" to e.why))
        }

        fun _stay() {
            (server as? DoorServer)?.known(connection)
        }

        override fun readJson(): Dict {
            val body = try {
                super.readJson()
            } catch (e: BadBody) {
                if (e.status == 413) {  // they hear why: unread, it would cut the answer off
                    _takeBody(MAX_QUEUE_BYTES)
                }
                throw e
            }
            _stay()
            return body
        }

        fun _letIn(path: String): Boolean {
            val method = if (command == "HEAD") "GET" else command
            if (_device) {  // nothing of the sign-in pages: they lead on to other addresses
                return _signedIn() && (_inside(method, path) || tell.there() && method == "POST" && path == "/api/podcasts/tell")  // the second is not in Python
            }
            return _named(OPEN, method, path) || (_signedIn() && _inside(method, path))
        }

        /** INSIDE, and what is not in Python: the words of a song, while they are turned on. */
        fun _inside(method: String, path: String): Boolean {
            return _named(INSIDE, method, path) || method == "GET" && lyrics.ready() && re.fullmatch("""/api/tracks/\d{1,12}/lyrics""", path) != null
        }

        fun _signedIn(): Boolean {
            return _who != null
        }

        /** Another website can have a browser send something here, but not hide where it comes from. An app says nothing of the kind. */
        fun _fromThisPage(): Boolean {
            if (command in listOf("GET", "HEAD")) {
                return true
            }
            val origin = headers["Origin"]
            return headers.get("Sec-Fetch-Site", "same-origin") in listOf("same-origin", "none") && origin in listOf(null, "https://${signin.host()}")
        }

        fun _refuse() {
            _takeBody()
            if (_who != null) {
                sendJson(dictOf("error" to "this is only there at home"), 403)
            } else if (command == "GET" && pathOnly() == "/") {
                _go("${_home()}/auth/")
            } else {
                sendJson(dictOf("error" to "sign in first", "sign_in" to true), 401)
            }
        }

        /** What was sent along, unread, would cut our answer off. A small one only, and not for long. */
        fun _takeBody(most: Int = MAX_BODY_BYTES) {
            val size = headers["Content-Length"] or { "" }
            if (size.isdecimal() && int(size.cut(0, 9)) in 1..most) {
                var left = size.toLongOrNull() ?: Long.MAX_VALUE; val until = time.monotonic() + (if (_who != null) 5.0 else REST)
                suppress<TimeoutError> {  // they get their answer all the same
                    while (left > 0) {
                        val wait = until - time.monotonic()
                        if (wait <= 0) {
                            break
                        }
                        connection.settimeout(wait)
                        val part = rfile.read1(int(minOf(left, 8192L)))
                        if (part.isEmpty()) {
                            break
                        }
                        left -= len(part)
                    }
                }
                connection.settimeout(5)
            }
        }

        // ── signing in and out ──

        override fun doGET() {
            if (_underJam) {
                return _jam()
            }
            if (pathOnly().startsWith("/auth")) _auth() else super.doGET()
        }

        override fun doPOST() {
            if (_underJam) {
                return _jam()
            }
            if (pathOnly().startsWith("/auth")) _auth() else super.doPOST()
        }

        override fun handleOneRequest() {
            try {
                super.handleOneRequest()
            } finally {
                if (_counted.isNotEmpty()) {
                    _answers.leave(_counted)
                    _counted = ""
                }
            }
        }

        fun _auth(): Any? {
            try {
                val p = pathOnly()
                if (p == "/auth/google") {
                    return _start()
                }
                if (p == "/auth/callback") {
                    return _backFromGoogle()
                }
                if (p == "/auth/join") {
                    return _join()
                }
                if (p == "/auth/device") {
                    return if (command == "POST") _pressed() else _question()
                }
                if (p == "/auth/me") {
                    val more = if (_device) dictOf("device" to invitation.nameOf(_who!!)) else dictOf()
                    return sendJson(dictOf("address" to _who!!["address"], "profile" to _who!!["profile"], *more.pairs))
                }
                if (p == "/auth/out") {
                    _takeBody()
                    val gone = if (_device) mapOf() else mapOf("Set-Cookie" to _cookie(SESSION, "", 0))
                    if (_cookies.getValue(ASKER).isNotEmpty()) {  // nor does who signed in for a question stay behind
                        letin.leave(_cookies.getValue(ASKER))
                    }
                    try {
                        if (_device) invitation.leave(_who!!.str("session")) else signin.leave(_who!!.str("session"))
                    } catch (e: OSError) {
                        print("  sign-in: signing out could not be written down (${s(e)})")
                        return sendJson(dictOf("error" to NOT_KEPT), 500, headers = gone)
                    }
                    return sendJson(dictOf("ok" to true), headers = gone)
                }
                if (_who != null && _query("why").isEmpty()) {  // signed in already: they came by plain http, where that does not show
                    return _go("/")
                }
                return _signInPage()
            } catch (e: OSError) {
                return null  // they left
            } catch (e: Throwable) { if (e is BaseException) throw e  // a file edited by hand, say: they are told, and the log says which
                _tell(e)
                if (_began) {
                    return null
                }
                return if (_device || pathOnly() == "/auth/join") _sayNo(invitation.Refused("trouble")) else _go("/auth/?why=trouble")
            }
        }

        /** A device with an invitation, or with the code that a person's press gave it (server/letin.py). It is a stranger until it is in: what it
         * sends is small, and few are asked at once. */
        fun _join(): Any? {
            try {
                val size = headers["Content-Length"] or { "" }
                if (re.fullmatch("""[1-9]\d{0,3}""", size) == null || int(size) > invitation.MOST_BODY || headers.getContentType() != "application/json") {
                    _takeBody()
                    throw invitation.Refused("unclear")
                }
                val body = try {
                    json.loads(rfile.read(int(size)))
                } catch (e: Exception) { if (e !is ValueError && e !is RuntimeError) throw e
                    null
                }
                if (body !is Map<*, *>) {
                    throw invitation.Refused("unclear")
                }
                if (!_joining.enter()) {
                    throw invitation.Refused("later")
                }
                try {
                    if ("code" in body) {
                        return sendJson(letin.redeem(if ("secret" !in body) body["code"] else null, body["proof"], body["key"]))
                    }
                    return sendJson(invitation.redeem(body["secret"], body["key"], body["device"]))
                } finally {
                    _joining.leave()
                }
            } catch (e: invitation.Refused) {
                return _sayNo(e)
            }
        }

        /** A device asks to be let in. What it asks with goes into a cookie, out of the address line; whoever is not signed in does that first. */
        fun _question(): Any? {
            if (_query("ask").isNotEmpty()) {
                val asked = letin.asked(_query("ask"), _query("device"))
                letin.leave(_cookies.getValue(ASKER))  // who signed in for the question before is not who answers this one
                return _go("/auth/device", _cookie(ASKED, asked, if (asked.isNotEmpty()) letin.ASKING else 0), _cookie(ASKER, "", 0))
            }
            val asked = letin.read(_cookies.getValue(ASKED))
            if (asked == null) {
                return _wordsPage(OVER)
            }
            val person = letin.who(_cookies.getValue(ASKER), _who, asked.first)
            if (person.isNullOrEmpty()) {
                return _signInPage(forDevice = true)
            }
            try {
                if (invitation.hasMany(person.str("address"), person.str("mark"))) {
                    return _wordsPage(FULL)
                }
            } catch (e: OSError) {  // the list of devices cannot be read
                return _wordsPage(PAGES.getValue("trouble"), forDevice = true)
            }
            val (title, words) = QUESTION
            val name = profiles.public().firstOrNull { p -> p["id"] == person["profile"] }?.str("name") ?: ""
            val form =
                "<form method=\"post\" action=\"/auth/device\"><input type=\"hidden\" name=\"word\" value=\"${letin.question(person, asked.first, asked.second)}\">" +
                "<button name=\"answer\" value=\"yes\">Let it in</button><button name=\"answer\" value=\"no\">No</button></form>"
            val why = _query("why")  // of the press, or of another account that could not be used
            val note = if (why == "press") "That did not count. Look once more, then press." else if (why in PAGES && why.isNotEmpty()) PAGES.getValue(why)[2] or { "${PAGES.getValue(why)[0]}." } else ""
            _referrer = "same-origin"  // with no-referrer the browser would not say where the press comes from
            return _wordsPage(
                listOf(title, words, note, "Use another account"), form, forDevice = true,
                names = mapOf("device" to "\u201c${asked.second}\u201d", "who" to name, "address" to person.str("address")),
            )
        }

        /** Only from the question itself: another page cannot have its word, nor say that it is this one. */
        fun _pressed(): Any? {
            val size = headers["Content-Length"] or { "" }; var said = mapOf<String, String>()
            if (re.fullmatch("""[1-9]\d{0,2}""", size) != null && headers.getContentType() == "application/x-www-form-urlencoded") {
                said = urllib.parse.parseQsl(rfile.read(int(size)).decode("latin-1")).toMap()
            } else {
                _takeBody()
            }
            val here = headers["Origin"] == "https://${signin.host()}" || headers["Sec-Fetch-Site"] == "same-origin"
            val person = letin.who(_cookies.getValue(ASKER), _who)
            val to = if (!person.isNullOrEmpty() && here && said["answer"] in listOf("yes", "no")) letin.answer(person, said.get("word", ""), said["answer"] == "yes") else ""
            if (to.isEmpty()) {
                return _go("/auth/device?why=press")
            }
            letin.leave(_cookies.getValue(ASKER))
            return _go(to, _cookie(ASKED, "", 0), _cookie(ASKER, "", 0))
        }

        fun _start(): Any? {
            val forDevice = _query("for") == "device"
            val asked = if (forDevice) letin.read(_cookies.getValue(ASKED)) else null
            if (forDevice && asked == null) {
                return _go("/auth/device")  // where it says that this is over
            }
            val (to, secret) = try {
                signin.begin()
            } catch (e: signin.SignInError) {
                return _go("/auth/${if (forDevice) "device" else ""}?why=${e.why}")
            }
            return _go(to, _cookie(START, (if (asked != null) "$FOR_DEVICE${asked.first}." else "") + secret, signin.START_SECONDS))
        }

        /** Always on to another address: this one holds a code, and stays in no history. */
        fun _backFromGoogle(): Any? {
            val done = mutableListOf(_cookie(START, "", 0))
            val forDevice = _cookies.getValue(START).startsWith(FOR_DEVICE); val secret = _cookies.getValue(START).rpartition(".").third
            val (key, known) = try {
                if (forDevice) {  // only to answer a question: this browser is signed in no more than before
                    val asked = letin.read(_cookies.getValue(ASKED))
                    if (asked == null) {
                        return _go("/auth/device", *done.toTypedArray())
                    }
                    if (_cookies.getValue(START) != "$FOR_DEVICE${asked.first}.$secret") {  // another device asked meanwhile: they did not sign in for that one
                        return _go("/auth/device?why=again", *done.toTypedArray())
                    }
                    val person = signin.finishForAQuestion(_query("state"), _query("code"), _query("error"), secret, _cookies.getValue(KNOWN))
                    return _go("/auth/device", *done.toTypedArray(), _cookie(ASKER, letin.signedInForIt(person, asked.first, _who), letin.ASKING))
                }
                val browser = signin.browserName(headers.get("User-Agent", ""))
                signin.finish(_query("state"), _query("code"), _query("error"), secret, browser, _cookies.getValue(KNOWN))
            } catch (e: signin.SignInError) {
                if (e.address.isNotEmpty()) {  // shown once, to this browser only: never in the address line
                    done.add(_cookie(REFUSED, base64.urlsafeB64encode(e.address.cut(0, 254).encode()).decode().rstrip("="), 60))
                }
                return _go("/auth/${if (forDevice) "device" else ""}?why=${e.why}", *done.toTypedArray())
            }
            if (_who != null) {  // signed in already: the session before this one is not left lying about
                suppress<OSError> {
                    signin.leave(_who!!.str("session"))
                }
            }
            return _go("/", *done.toTypedArray(), _cookie(SESSION, key, signin.DAYS * 86400), _cookie(KNOWN, known, KNOWN_DAYS * 86400))
        }

        /** The whole address: whoever came by plain http goes on with https, where the sign-in holds. Without a name, the one they came by. */
        fun _home(): String {
            val name = signin.host()
            return if (name.isNotEmpty()) "https://$name" else ""
        }

        fun _go(to: String, vararg cookies: String) {
            sendResponse(303)
            sendHeader("Location", to)
            sendHeader("Strict-Transport-Security", ONLY_HTTPS)
            for (c in cookies) {
                sendHeader("Set-Cookie", c)
            }
            sendHeader("Cache-Control", "no-store")
            sendHeader("Content-Length", "0")
            endHeaders()
        }

        fun _signInPage(forDevice: Boolean = false): Any? {
            val why = _query("why")
            var (title, words, note, button) = PAGES.get(why, PAGES.getValue(""))
            if (title == ASK[0] && jam.ready()) {
                words = ASK_IN_A_JAM
            }
            var who = ""
            if (_cookies.getValue(REFUSED).isNotEmpty() && why == "not_listed") {
                suppress<ValueError> {
                    who = base64.urlsafeB64decode(_cookies.getValue(REFUSED) + "=".repeat((-len(_cookies.getValue(REFUSED))).mod(4))).decode()
                }
            }
            return _wordsPage(listOf(title, words, note or { (if (forDevice && title == ASK[0]) ASKS else "") }, button), forDevice = forDevice, names = mapOf("who" to who))
        }

        /** One of ours. `names`: what is put into the words. It is somebody else's text, an address or what a device calls itself. */
        fun _wordsPage(says: List<String>, form: String = "", forDevice: Boolean = false, names: Map<String, String> = mapOf()) {
            val (title, words, note, button) = says
            val shown = { m: re.Match -> if (!names[m[1]].isNullOrEmpty()) "<b><!--email_off-->${html.escape(names.getValue(m[1]!!))}<!--/email_off--></b>" else "somebody else" }
            val page = re.sub("""<!--.*?-->\n?|/\*.*?\*/\n?""", "", (config.STATIC_DIR / "sign-in.html").readText(encoding = "utf-8"), flags = re.S)
            val parts = mapOf(
                "colors" to _colors(),
                "title" to html.escape(title),
                "words" to re.sub("&lt;(who|device|address)&gt;", shown, html.escape(words)),
                "note" to (if (note.isNotEmpty()) "<p class=\"note\" role=\"status\">${html.escape(note)}</p>" else ""),
                "button" to html.escape(button),
                "form" to form,
                "to" to html.escape("${_home()}/auth/google${if (forDevice) "?for=device" else ""}"),
                "kind" to (if (form.isNotEmpty()) "question" else if (button == GOOGLE) "google" else if (button.isNotEmpty()) "plain" else "none"),
            )
            val body = re.sub("""\{\{(\w+)\}\}""", { m: re.Match -> parts.getValue(m[1]!!) }, page).encode()  // in one go: nothing that is put in is looked at again
            sendResponse(200)
            sendHeader("Content-Type", "text/html; charset=utf-8")
            sendHeader("Content-Security-Policy", if (form.isNotEmpty()) QUESTION_MAY else PAGE_MAY)
            sendHeader("Strict-Transport-Security", ONLY_HTTPS)
            if (_cookies.getValue(REFUSED).isNotEmpty()) {
                sendHeader("Set-Cookie", _cookie(REFUSED, "", 0))
            }
            sendHeader("Cache-Control", AS_IT_IS)
            sendHeader("Content-Length", str(len(body)))
            endHeaders()
            if (command != "HEAD") {
                wfile.write(body)
            }
        }

        /** Lax, not Strict: it has to come along when Google sends the browser back. What changes something looks at where it comes from. */
        fun _cookie(name: String, value: String, seconds: Int): String {
            return "$name=$value; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=$seconds"
        }

        // ── what every answer here says and hides ──

        override fun sendHeader(keyword: String, value: String) {
            var value = value
            if (keyword.lower() == "cache-control") {
                value = value.replace("public", "private")  // a proxy or a network in between keeps nothing for somebody else
                if ("private" !in value && "no-store" !in value) {
                    value = "private, $value"
                }
                _kept = true
            } else if (keyword.lower() == "vary") {
                value = "$value, Cookie, $KEY"
            }
            super.sendHeader(keyword, value)
        }

        override fun endHeaders() {
            _read()
            if (!_kept) {
                sendHeader("Cache-Control", "private")
            }
            _kept = false
            sendHeader("X-Frame-Options", "DENY")
            sendHeader("Referrer-Policy", _referrer)
            _referrer = "no-referrer"
            sendHeader("X-Robots-Tag", "noindex")
            if (_renew.isNotEmpty()) {
                sendHeader("Set-Cookie", _cookie(SESSION, _renew, signin.DAYS * 86400))
                _renew = ""
            }
            super.endHeaders()
        }

        /** Whoever signed in, whatever the request says. */
        override fun _profile(): String {
            return if (_who != null) _who!!.str("profile") else ""  // nobody's: what is asked of it is empty
        }

        override fun _outside(): Boolean {
            return true
        }

        // ── what somebody who signed in finds here: the music, what is theirs, and their own browser to play it in ──

        override fun _asks(): String? {
            return if (_device && _who != null) s(_who!!["device"]) else ""
        }

        override fun _person(): String {
            if (_guest != null) {
                return GUESTS
            }
            if (_who != null && _device) {
                return "device ${s(_who!!["device"])}"  // no address has a space
            }
            return if (_who != null) str(_who!!["address"]).lower() else ""
        }

        override fun _onlyFor(): String {
            return _profile()
        }

        override fun _get(): Any? {
            val p = pathOnly()
            if (p == "/api/hello" && _who == null) {  // a device asks it before it says its secret. No more than that for a stranger
                return sendJson(dictOf("app" to "wax-player", "api" to hello.API))
            }
            if (p in listOf("/", "/index.html")) {
                return _page()
            }
            if (p == "/api/setup") {
                return sendJson(dictOf("needed" to false))
            }
            if (p == "/api/profiles") {
                return sendJson(dictOf(*profiles.answer().pairs, "profiles" to _ownProfile(), "admin" to NOBODY))
            }
            if (p == "/api/playing") {
                return sendJson(dictOf("queue_auto" to false, "known" to true, "devices" to mutableListOf<Any?>()))
            }
            if (HEAVY.fullmatch(p) != null) {
                return _inTurn { super._get() }
            }
            if (DRAWN.fullmatch(p) == null) {
                return super._get()
            }
            val who = _person()
            if (!_drawing.enter(who)) {
                return _later()
            }
            try {
                return super._get()
            } finally {
                _drawing.leave(who)
            }
        }

        /** A name that is not known here is looked for in the whole library. */
        override fun _outbox(body: Dict): Any? {
            return _inTurn { super._outbox(body) }
        }

        /** A change may write every line of one anew. */
        override fun _playlistsPost(p: String, body: Dict): Any? {
            return _inTurn { super._playlistsPost(p, body) }
        }

        /** Only the reading goes in turn, not what the player does with it. */
        override fun _fromPlaylist(body: Dict, item: Any?): Pair<List<Long>, Int> {
            val who = _person()
            if (!_heavy.enter(who)) {
                throw playlists.PlaylistError(BUSY)
            }
            try {
                _reads = _reading.acquire(timeout = HEAVY_WAIT)
                if (!_reads) {
                    throw playlists.PlaylistError(BUSY)
                }
                return playlists.toPlay(str(body["playlist"]), item, player.MOST_OUTSIDE)
            } finally {
                _read()
                _heavy.leave(who)
            }
        }

        fun _inTurn(answer: () -> Any?): Any? {
            val who = _person()
            if (!_heavy.enter(who, if (_guest != null) MOST_GUESTS_HEAVY else 0)) {
                return _later()
            }
            try {
                _reads = _reading.acquire(timeout = HEAVY_WAIT)
                return if (_reads) answer() else _later()
            } finally {
                _read()
                _heavy.leave(who)
            }
        }

        /** The answer is made: how long it takes to get there keeps nobody waiting. */
        fun _read() {
            if (_reads) {
                _reads = false
                _reading.release()
            }
        }

        fun _later(): Any? {
            return sendJson(dictOf("error" to BUSY), 503, headers = mapOf("Retry-After" to "2"))
        }

        /** The page, told that it is outside and for whom, so that it shows what there is here (static/js/api.js OUTSIDE). */
        fun _page() {
            val mark = hashlib.sha256(_person().encode()).hexdigest().cut(0, 12)
            val text = pagefiles.page()
            var body = text.replaceFirst("<html ", "<html data-outside=\"$mark\" ").encode()
            val packed = _takesGzip()
            body = if (packed) gzip.compress(body, 6, mtime = 0) else body
            sendResponse(200)
            sendHeader("Content-Type", "text/html; charset=utf-8")
            if (packed) {
                sendHeader("Content-Encoding", "gzip")
            }
            sendHeader("Vary", "Accept-Encoding")
            sendHeader("Strict-Transport-Security", ONLY_HTTPS)
            for ((name, value) in pagefiles.may(outside = true)) {
                sendHeader(name, value)
            }
            sendHeader("Cache-Control", AS_IT_IS)
            sendHeader("Content-Length", str(len(body)))
            endHeaders()
            if (command != "HEAD") {
                wfile.write(body)
            }
        }

        fun _ownProfile(): List<Dict> {
            return profiles.public().filter { p -> p.str("id") == _profile() }.map { p -> dictOf(*p.pairs, "admin" to false, "place" to 0) }
        }

        override fun _status(): Dict {
            val s = super._status()
            val scan = dictOf(*s.dict("scan").pairs, "error" to "", "arriving" to dictOf(*s.dict("scan").dict("arriving").pairs, "folders" to 0))
            return dictOf(*s.pairs, "scan" to scan, "music_dir" to "", "profiles" to _ownProfile(), "admin" to NOBODY)
        }

        override fun sendJson(data: Any?, status: Int, tagged: Boolean, headers: Map<String, String>?): Any? {
            var data = data
            if (data is Map<*, *>) {
                data = data as Map<String, Any?>
                if (status == 500 && data["error"] != NOT_KEPT) {
                    data = dictOf("error" to "server error")  // its own words may name a folder
                } else if ("path" in data) {  // an album: where it is on the disk, and what could be done with it
                    data = dictOf(*data.pairs, "path" to "", "paths" to mutableListOf<Any?>(), "set_hint" to null)
                } else if ("folders" in data) {  // the library's statistics
                    data = dictOf(*data.pairs, "folders" to mutableListOf<Any?>())
                } else if ("next_before" in data) {  // the history: what it played on may be a device at home
                    data = dictOf(*data.pairs, "items" to data.list<Dict>("items").map { i -> dictOf(*i.pairs, "renderer" to "") })
                }
            }
            return super.sendJson(data, status, tagged, headers)
        }

        override fun _place(client: String): player.Player? {
            val pl = player.browserZone(browser.udnOf(client, _person()), true, _person())
            if (pl != null) {
                pl.listensAs(_profile())
            }
            return pl
        }

        override fun _maySayBye(client: String): Boolean {
            val pl = player.existingZone(browser.udnOf(client, _person()))
            return pl != null && pl.whose == _person()
        }

        /** Their own browser's, whichever they name: no device of the house is played from here, or heard of. */
        override fun _zone(): player.Player {
            val client = _client()
            if (client.isEmpty()) {
                throw player.NoPlace("which browser is this? (X-Wax-Client)")
            }
            val pl = _place(client)
            if (pl == null) {
                throw player.NoPlace("too many of your browsers are playing: close Wax Player in one of them")
            }
            return pl
        }

        override fun _playHere(client: String, dev: browser.BrowserDevice): Dict {
            return player.playIn(_place(client)!!, dev)
        }

        override fun _renderers(): Dict {
            val own = _zone().zoneUdn()
            val there = renderers.status(own, own, "device", false)
            val keep = dictOf("selected" to renderers.said(there.str("selected")), "queue_mode" to there["queue_mode"], "queue_auto" to there["queue_auto"])
            val mine = there.list<Dict>("renderers").filter { r -> r["udn"] == renderers.said(own) }.mapNotNull { r ->
                renderers.get(own)?.let { dev ->
                    dictOf(*r.pairs, "capabilities" to capabilities.of(dev), "tested" to null, "certified" to null, "ask_test" to false, "power" to "")
                }
            }
            return dictOf(*keep.pairs, "renderers" to mine, "searching" to false, "last_search" to 0, "filter" to "", "listener_error" to "")
        }

        override fun _shared(send: () -> Any?): Any? {
            val who = _person()
            if (!_files.enter(who)) {
                return _empty(503)
            }
            try {
                return super._shared(send)
            } finally {
                _files.leave(who)
            }
        }

        override fun _events(): Any? {
            val who = _person()
            if (!_listening.enter(who)) {
                return sendJson(dictOf("error" to "too many clients listen already"), 503)
            }
            try {
                return super._events()
            } finally {
                _listening.leave(who)
            }
        }

        override fun _correctedStart(f: Path, trackId: Long, start: Long, duration: Double): Long {
            return start  // that is for a device at home, which may be playing the same track
        }

        override fun _tell(e: Throwable) {
            if (_errors.oneMore()) {
                super._tell(e)
            }
        }

        override fun _saidError(e: Throwable): String {
            return serverlog.what(e)
        }

        /** For the log: without what comes after the path, which may be somebody's key. */
        override fun _saidPath(): String {
            val path = _plain((if (hasattr("path")) path else "").partition("?").first).cut(0, 200)
            return re.sub("(/api/playlists/|/jam/cover/)[^/]*", """\1...""", path)  // nor which playlist or cover
        }

        /** A line of ours for whatever came, never their own words as they are. */
        override fun logMessage(format: String, vararg args: Any?) {
            if (_guest != null) {
                if ((_saidPath() == "/jam/now" && str(args[1]) == "200") || !_guests.oneMore()) {  // each asks it every few seconds
                    return
                }
            } else if (_who == null && !_strangers.oneMore()) {
                return
            }
            print(
                "  ${time.strftime("%H:%M:%S", time.gmtime())}  outside ${f(_plain(command or { "?" }).cut(0, 10), "6s")} ${_saidPath()}  ->  ${_plain(str(args[1])).cut(0, 3)}",
            )
        }

        override fun logError(format: String, vararg args: Any?) {
            // it repeats what was sent; the answer to it has its line
        }
    }

    fun isOpen(): Boolean {
        val server = _server
        return server != null && server.serves
    }

    /** With the server, before anybody is answered. */
    fun start() {
        try {
            signin.carryOver()
        } catch (e: OSError) {
            print("  outside: closed, the switch could not be looked at (${s(e)})")
        }
        follow()
    }

    /** Opens or closes the port, as the owner has it now (Settings > Wax Everywhere). A port that is taken is said, and home goes on without it. */
    fun follow() {
        _following.hold {
            try {
                signin.withoutAPin()
            } catch (e: OSError) {
                print("  outside: closed, but the switch could not be written down (${s(e)})")
            }
            invitation.tidy()
            val wanted = signin.isOn()
            // Also closed, or when it cannot be opened: outside comes this way or not at all. For as long as the server runs, also when the data is away
            access.ownDoor = access.ownDoor || signin.wasOn()
            access.ownName = signin.host() or { access.ownName }
            if (access.ownDoor && access.ownName.isNotEmpty() && access.ownName == access.hostName(config.PUBLIC_HOST)) {
                print("  PUBLIC_HOST is the name for outside, ${access.ownName}: the players at home get no music by it. Give one of them another name")
            }
            if (wanted && !isOpen()) {  // also one that stopped by itself and waits for its next try: at once
                if (_server != null) {
                    _shut()
                }
                _open()
            } else if (signin.isOver()) {
                _close()  // also the invitations of a port that could not be opened
            }
        }
    }

    /**
     * While it is open: the PIN's file may be deleted by hand. Nobody is signed in from that moment (signin.is_on); this closes the port. And a port
     * that stopped by itself is closed at once and opened anew, else outside stays away until the server starts again: after a pause, longer each time.
     */
    fun _look(me: Any) {
        var opened = time.monotonic(); var pause = LOOK; var due: Double? = null; var said = false  // due: when to try again. null: it is open, as far as we know
        while (true) {
            time.sleep(LOOK)
            if (_looker !== me) {
                return
            }
            if (signin.isOver()) {
                follow()
                continue
            }
            if (due == null && isOpen()) {
                if (said) {
                    print("  outside: the port is open again")
                    said = false
                }
                continue
            }
            _following.hold {
                if (_looker !== me) {
                    return  // closed meanwhile, by the switch or with the server, or opened by it
                }
                val now = time.monotonic()
                if (due == null) {  // it has just stopped
                    _shut()
                    if (!said) {
                        print("  outside: the port stopped by itself, and is opened again in a moment")
                        said = true
                    }
                    pause = if (now - opened > LONGEST) LOOK else minOf(LONGEST, 2 * pause)
                    due = now + pause
                }
                if (now < due!! || !signin.isOn()) {
                    return@hold
                }
                if (_serve(quiet = true)) {
                    opened = now; due = null
                } else {
                    pause = minOf(LONGEST, 2 * pause)
                    due = now + pause
                }
            }
        }
    }

    /** (_following held) The port, and who answers there. */
    fun _serve(quiet: Boolean = false): Boolean {
        if (config.OUTSIDE_PORT == config.HTTP_PORT) {
            print("  the port for outside has to be another one than home's (OUTSIDE_PORT)")
            return false
        }
        var made: DoorServer? = null
        try {
            val server = DoorServer(Pair("0.0.0.0", config.OUTSIDE_PORT), ::DoorHandler)
            made = server
            threading.Thread(target = { server.serveForever() }, name = "door", daemon = true).start()
        } catch (e: Throwable) {  // taken, or no thread: then nothing answers there, and nothing would end a wait for it (shutdown)
            made?.serverClose()  // whatever it was: else a port is open that `_server` does not know of
            if (e !is OSError && e !is NoThread) throw e
            if (!quiet) {
                print("  the port for outside, ${config.OUTSIDE_PORT}, cannot be opened: ${s((e as? OSError)?.strerror or { e })}")
            }
            return false
        }
        _server = made
        return true
    }

    /** (_following held) */
    fun _open() {
        if (!_serve()) {
            return  // if one is at it already, it goes on trying
        }
        val me = Any()
        _looker = me
        try {
            threading.Thread(target = { _look(me) }, name = "door-look", daemon = true).start()
        } catch (e: NoThread) {  // nobody would see that the PIN is gone: then it is not open either
            _close()
            print("  the port for outside cannot be opened: ${s(e)}")
        }
    }

    /** (_following held) Nobody is answered there any more, and no invitation waits. One whose thread has ended already does not keep us. */
    fun _shut() {
        val server = _server; _server = null
        invitation.end()
        if (server != null) {
            if (server.serves) {
                server.shutdown()  // waits for its thread
            }
            server.serverClose()
        }
    }

    /** (_following held) For good, until `follow` opens it. */
    fun _close() {
        _looker = null
        _shut()
    }

    /** With the server: what is still being answered at home's port keeps to `own_door`. */
    fun stop() {
        _following.hold {
            if (_server != null || _looker != null) {
                _close()
            }
        }
    }
}
