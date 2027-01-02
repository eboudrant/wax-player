package server

import base.*
import server.upnp.device.Device

/**
 * wax-player: a jam: friends add songs to what plays at home, from their own browser (Settings > Experimental, off at first)
 * Whoever is at home starts it, for the device that plays. It has a code to scan, and each guest a name of their choice; their songs take turns
 * (server/turns.py). One jam at a time.
 *
 * - While `BUILT` is False no request and no saved setting can turn it on (`ready`, the one question).
 * - It is there only while the port for outside may be open (server/signin.py), as guests come in that way.
 * - It is in memory only and ends with the server. It also ends by `end`, after LASTS, when nothing has played for QUIET, when its queue goes to a
 *   browser, when its player is gone for LOST, and with whatever `ready` asks for, also when that is back a moment later. Names, code and passes are gone
 *   at once. The songs that wait stay, and are the house's then.
 * - The jam says who takes part, and the player follows (`look`, each LOOK seconds): while its queue goes from one device to another, nobody has it, and
 *   what is asked then arrives a moment later.
 * - The code: 32 random bytes behind the "#" of an https address, which a browser sends to nobody. Good for GOOD seconds, for as many as come; whoever is
 *   in stays in. A new one ends the old one, and so does sending a guest away, who would be back with it at once.
 * - A guest is a number that is never given again, a name, and the hash of a pass. No profile, no device, no account.
 * - Nothing here is written down or logged with a name, and what somebody is told when it does not work is one of WORDS. */
object jam {
    var BUILT = true  // all of it is there. False: nothing turns it on
    val SETTING = "jam"
    val GOOD = 15 * 60  // seconds for a code
    val LASTS = 6 * 3600
    var QUIET = 30 * 60
    val MOST_GUESTS = 10
    var MOST_WAITING = 10  // songs of one guest
    val LONGEST_NAME = 20
    val MOST_MARKS = 2  // on one letter: more of them would stand over the lines around it
    val COLORS = listOf("straw", "sky", "rose", "leaf", "lilac", "coral", "mint", "sand")  // of the guests, as profiles.COLORS; the host has none of them
    var MOST_WORDS = 5000
    val MOST_SEARCHES = 6; var MOST_OF_ONE = 3; val MOST_ADDS = 2  // a second: searches of all guests, of one, and songs that one adds or takes back
    val MOST_CHANGES = 4  // a second, by all guests: each may tell the device which song is next
    val NEW_GUESTS = truediv(1, 3)  // a second, after the first MOST_GUESTS: whoever leaves and comes again has new limits of their own
    var LOOK = 5.0  // seconds between two looks
    val LOST = 60  // seconds that a queue may take to another device
    val BLANK = "ᅟᅠ⠀ㅤﾠ"  // letters and signs that show nothing

    val WORDS = mapOf(
        "off" to Pair("A jam is not turned on here.", 404),
        "none" to Pair("There is no jam now.", 409),
        "runs" to Pair("A jam is on already.", 409),
        "browser" to Pair("Choose a player at home first: a jam is not for the music in a browser.", 409),
        "busy" to Pair("The device is being tested or timed. Try again when that is over.", 409),
        "moving" to Pair("The music is on its way to another device. Try again.", 409),
        "private" to Pair("Incognito is on: turn it off first.", 409),
        "name" to Pair("A name has 1 to 20 letters.", 400),
        "code" to Pair("This code is over. Ask for a new one.", 403),
        "full" to Pair("This jam has as many guests as it can take.", 409),
        "guest" to Pair("This guest is not in the jam.", 404),
        "asked" to Pair("This cannot be asked of a jam.", 400),
        "out" to Pair("You are not in a jam here.", 401),
        "away" to Pair("You are no longer in this jam.", 401),
        "later" to Pair("That was quick. Wait a moment.", 429),
        "many" to Pair("$MOST_WAITING of your songs are waiting. One of them has to play first.", 409),
        "song" to Pair("This song cannot be added now.", 409),
        "item" to Pair("This song does not wait any more.", 409),
        "skip" to Pair("This song cannot be skipped now.", 409),
    )

    class Refused(why: String) : Exception(
            why) {
        var words = WORDS.getValue(why).first; var status = WORDS.getValue(why).second
        var why = why
    }

    /** So many a second, and as many at once, or `burst`. */
    class Rate(most: Number, burst: Number = 0) {
        var most = most.toDouble(); var burst = if (burst.toDouble() != 0.0) burst.toDouble() else most.toDouble(); var at = time.monotonic()
        var left = this.burst; var _lock = threading.Lock()

        fun oneMore(): Boolean {
            _lock.hold {
                val now = time.monotonic()
                left = minOf(this.burst, left + (now - at) * this.most); at = now
                if (left < 1.0) {
                    return false
                }
                left -= 1.0
                return true
            }
        }
    }

    /** A random word for each song and each cover that a guest was shown: with our own numbers somebody could go through the whole library. So many
     * of them, the oldest go first; what waits in the queue is `kept`. */
    class Words {
        var _of: OrderedDict<String, Pair<String, Any?>> = OrderedDict()
        var _word: MutableMap<Pair<String, Any?>, String> = mutableMapOf()
        var _kept: Set<String> = mutableSetOf()
        var _lock = threading.Lock()

        fun word(kind: String, what: Any?): String {
            _lock.hold {
                var word = _word[Pair(kind, what)]
                if (word == null) {
                    word = secrets.tokenUrlsafe(12); _word[Pair(kind, what)] = word
                    _of[word] = Pair(kind, what)
                    while (len(_of) > MOST_WORDS) {
                        val old = _of.keys.firstOrNull { w -> w !in _kept && w != word } ?: break
                        _word.remove(_of.pop(old))
                    }
                }
                _of.moveToEnd(word)
                return word
            }
        }

        fun keep(words: Set<String>) {
            _lock.hold {
                _kept = words
            }
        }

        fun of(kind: String, word: Any?): Any? {
            _lock.hold {
                val known = if (word is String) _of.get(word) else null
                return if (known != null && known.first == kind) known.second else null
            }
        }
    }

    data class Guest(
        var number: Int,
        var name: String,
        var mark: String,  // the hash of their pass
        var color: String = COLORS[0],
        var added: Int = 0,
        var searches: Rate = { Rate(MOST_OF_ONE) }(),
        var once: String = "",  // the hash of the word that their page made up to join
        var adds: Rate = { Rate(MOST_ADDS) }(),
    )

    data class Jam(
        @Volatile var host: String,  // the name that guests see
        var by: String,  // the profile that started it: told to no guest
        var began: Double,  // time.monotonic, as all times here
        @Volatile var heard: Double,  // when music was last seen playing
        var opened: String,  // signin.opened: another one, and it is over
        var guests: MutableMap<Int, Guest>,
        var lost: Double = 0.0,  // since when no player has it, 0: one has
        var code: String = "",
        var codeEnds: Double = 0.0,
        var maySkip: Boolean = false,
        var sentAway: MutableSet<String> = mutableSetOf(),  // hashes of their passes, to tell them so and nobody else
        var words: Words = { Words() }(),  // what guests are told in place of our own numbers
        @Volatile var view: Triple<Double, Int, Dict>? = null,  // when it was made, after how many `changes`, what plays and waits (guests.py)
        @Volatile var changes: Int = 0,  // by guests: the view from before one is old, and shown only while there is no other
        var skipped: Double = -math.inf,  // when a guest last skipped
        var searches: Rate = { Rate(MOST_SEARCHES) }(),  // of all of them together
        var adds: Rate = { Rate(MOST_CHANGES) }(),  // of all of them, as `take`
        var comes: Rate = { Rate(NEW_GUESTS, MOST_GUESTS) }(),  // new guests
    )

    val _lock = threading.RLock()  // the jam itself. The player is never asked with it held: it may be busy with its device for seconds
    val _changing = threading.Lock()  // one start, end, guest who comes or is sent away, or look after the other. Taken before _lock and the player's own
    @Volatile var _jam: Jam? = null
    var _numbers = turns.HOUSE  // the last one that a guest was given, in whichever jam: above the house's

    // ── whether there can be one ──

    fun isOn(): Boolean {
        return renderers.loadSettings()[SETTING] == true
    }

    /** Why it cannot be turned on, "" when it can. */
    fun whyNot(): String {
        if (!BUILT) {
            return "This is not ready yet."
        }
        return if (signin.isOn()) "" else "Turn on Wax Everywhere first."
    }

    fun ready(): Boolean {
        return BUILT && isOn() && signin.isOn()
    }

    /** For Settings. `built`: False, and the page does not name it at all. */
    fun public(): Dict {
        val off = whyNot()
        return dictOf("on" to (isOn() && off.isEmpty()), "off" to off, "built" to BUILT)
    }

    /** For the page's look at the server, at home: "" there can be none, "can", or "runs". */
    fun forPage(): String {
        return if (!ready()) "" else if (runs()) "runs" else "can"
    }

    fun turnOn(on: Boolean): Dict {
        if (on) {
            val off = whyNot()
            if (off.isNotEmpty()) {
                throw ValueError(off)
            }
        }
        if (!on) {  // first: it ends also when that cannot be saved
            end()
        }
        renderers.saveSettings(SETTING to on)
        return public()
    }

    // ── names ──

    /** A name as it may be shown: plain letters and signs in one line, nothing that turns the text around it or stands over other lines. */
    fun cleanName(said: Any?): String {
        if (said !is String || len(said) > 200) {
            throw Refused("name")
        }
        val out = mutableListOf<String>(); var marks = 0
        for (c_ in unicodedata.normalize("NFC", said).chars_) {
            var c = c_
            val kind = unicodedata.category(c)
            if (kind[0] == 'Z' || c in "\t\n\r") {
                c = " "; marks = 0
            } else if (kind[0] == 'C' || c in BLANK) {
                continue
            } else if (kind[0] == 'M') {
                marks += 1
                if (marks > MOST_MARKS || out.isEmpty() || out.last() == " ") {
                    continue
                }
            } else {
                marks = 0
            }
            out.add(c)
        }
        val name = out.joinToString("").split().joinToString(" ")
        if (!(len(name) in 1..LONGEST_NAME)) {
            throw Refused("name")
        }
        return name
    }

    /** The one that stands for them beside a song. */
    fun letter(name: String): String {
        return (name.chars_.firstOrNull { c -> c.isalnum() } ?: name.cut(0, 1)).uppercase().cut(0, 1)
    }

    // ── starting and ending ──

    fun _hash(secret: String): String {
        return hashlib.sha256(secret.encode()).hexdigest()
    }

    /** (lock held) */
    fun _theOne(): Jam {
        if (!ready()) {
            throw Refused("off")
        }
        val j = _jam
        if (j == null || _over(j, time.monotonic())) {
            throw Refused("none")
        }
        return j
    }

    fun _opened(): String {
        return signin.opened(signin._settings())
    }

    fun _over(j: Jam, now: Double): Boolean {
        return now - j.began >= LASTS || now - j.heard >= QUIET || j.opened != _opened()
    }

    /** For what `pl` plays. `name`: what guests see, else the name of the request's profile. */
    fun start(pl: player.Player, name: Any? = ""): Dict {
        if (!ready()) {
            throw Refused("off")
        }
        if (truthy(pl.outside) || pl.device == null || browser.isBrowser(pl.device)) {
            throw Refused("browser")
        }
        val by = profiles.chosen(profiles.current())
        if (truthy(pl.incognito)) {
            throw Refused("private")
        }
        val host = if (truthy(name)) cleanName(name) else _ownName(by)
        val handed = pl.handed
        val j: Jam
        _changing.hold {
            _endIfOver()
            if (_jam != null) {
                throw Refused("runs")
            }
            _forgetOthers(null)
            val now = time.monotonic()
            j = Jam(host, by, now, now, _opened(), sharedMap())
            pl.lock.hold {
                if (truthy(pl.testing) || truthy(pl.calibrating)) {
                    throw Refused("busy")
                }
                if (pl.handed != handed) {
                    throw Refused("moving")
                }
                try {
                    pl.beginTurns(j)
                } catch (e: Throwable) { if (e is BaseException) throw e
                    pl.endTurns()
                    throw e
                }
            }
            _lock.hold {  // only now: whoever comes in finds the turns
                _newCode(j)
                _jam = j
            }
        }
        threading.Thread(target = { _watch(j) }, name = "jam", daemon = true).start()
        return state()
    }

    fun _ownName(profile: String): String {
        val name = profiles.public().firstOrNull { p -> p["id"] == profile }?.str("name") ?: ""
        try {
            return cleanName(name.cut(0, LONGEST_NAME))
        } catch (e: Refused) {
            return "Home"
        }
    }

    /** Whoever ends it, and for whatever reason. */
    fun end() {
        _changing.hold {
            _end()
        }
    }

    /** (_changing held) */
    fun _end() {
        _lock.hold {
            _jam = null
        }
        _forgetOthers(null)
    }

    fun _players(j: Jam): List<player.Player> {
        return player.inTurns().filter { pl -> pl.turnsOf === j }
    }

    /** (_changing held) No turns but those of `j`: a queue that was on its way when its jam ended comes with them. */
    fun _forgetOthers(j: Jam?) {
        for (pl in player.inTurns()) {
            if (j == null || pl.turnsOf !== j) {
                pl.endTurns()
            }
        }
    }

    /** (_changing held) */
    fun _endIfOver() {
        val over: Boolean
        _lock.hold {
            val j = _jam
            over = j != null && (!ready() || _over(j, time.monotonic()))
        }
        if (over) {
            _end()
        }
    }

    /** Until another jam has its own, or for LOST after the end: a queue may still be on its way. */
    fun _watch(j: Jam) {
        var ended = 0.0
        while (true) {
            try {
                look()
            } catch (e: Throwable) { if (e is BaseException) throw e  // the device or the disk: the next look may find them again
                print("  jam: a look failed (${traceback.typeName(e)})")
            }
            if (_jam !== j) {
                ended = if (ended != 0.0) ended else time.monotonic()
                if (_jam != null || time.monotonic() - ended >= LOST) {
                    return
                }
            }
            time.sleep(LOOK)
        }
    }

    /** Is it over? Does its music play, and does its player know who takes part? */
    fun look() {
        _changing.hold {
            _endIfOver()
            val j = _jam; val now = time.monotonic()
            _forgetOthers(j)
            if (j == null) {
                return
            }
            val players = _players(j)
            if (players.any { pl -> pl.device != null && browser.isBrowser(pl.device) }) {
                return _end()
            }
            for (pl in players) {
                pl.takesTurnsWith(j.guests.keys.toMutableSet())
            }
            j.lost = if (players.isNotEmpty()) 0.0 else if (j.lost != 0.0) j.lost else now
            if (truthy(j.lost) && now - j.lost >= LOST) {
                return _end()
            }
            if (players.any { pl -> truthy(pl.sounds()) && !truthy(pl.external) }) {
                j.heard = now
            }
        }
    }

    // ── what the host does ──

    fun _newCode(j: Jam) {
        j.code = secrets.tokenUrlsafe(32); j.codeEnds = time.monotonic() + GOOD
    }

    fun newCode(): Dict {
        _lock.hold {
            _newCode(_theOne())
        }
        return state()
    }

    /** Nobody new comes in, until there is another code. */
    fun close(): Dict {
        _lock.hold {
            _theOne().code = ""
        }
        return state()
    }

    fun rename(name: Any?): Dict {
        val name = cleanName(name)
        _lock.hold {
            _theOne().host = name
        }
        return state()
    }

    fun letSkip(on: Boolean): Dict {
        _lock.hold {
            _theOne().maySkip = on
        }
        return state()
    }

    /** Their pass, their songs that wait, and the code that they still have. */
    fun sendAway(number: Int): Dict {
        _changing.hold {
            val j: Jam
            _lock.hold {
                j = _theOne()
                val g = j.guests.remove(number)
                if (g == null) {
                    throw Refused("guest")
                }
                j.sentAway.add(g.mark)
                j.code = ""
            }
            for (pl in _players(j)) {
                pl.leaves(number)
            }
            j.changes += 1
        }
        return state()
    }

    fun runs(): Boolean {
        _lock.hold {
            val j = _jam
            return j != null && ready() && !_over(j, time.monotonic())
        }
    }

    /** For home only: the code is in it. */
    fun state(): Dict {
        var waiting: Map<Int, Int> = mapOf()
        var device: Device? = null
        val found = _jam
        for (pl in if (found != null) _players(found) else listOf()) {
            waiting = pl.waitingFor(); device = pl.device
        }
        _lock.hold {
            if (!runs()) {
                return dictOf("running" to false, "name" to _ownName(profiles.chosen(profiles.current())))
            }
            val j = _jam!!; val now = time.monotonic()
            val code = if (now < j.codeEnds) j.code else ""
            val d = device
            return dictOf(
                "running" to true,
                "name" to j.host,
                "letter" to letter(j.host),
                "by" to j.by,   // whose profile: the songs of others at home are theirs
                "address" to (if (code.isNotEmpty()) "https://${signin.host()}/jam#$code" else ""),
                "code_seconds" to (if (code.isNotEmpty()) round(j.codeEnds - now) else 0),
                "seconds" to round(LASTS - (now - j.began)),
                "may_skip" to j.maySkip,
                "player" to (if (d != null) dictOf("udn" to d.udn, "name" to d.name) else null),
                "guests" to
                    j.guests.values.map { g -> dictOf("number" to g.number, "name" to g.name, "letter" to letter(g.name), "color" to g.color, "added" to g.added, "waiting" to waiting.get(g.number, 0)) },
            )
        }
    }

    // ── who comes in (server/guests.py) ──

    fun _isCode(j: Jam, code: Any?): Boolean {
        val good = if (time.monotonic() < j.codeEnds) j.code else ""
        return code is String && len(code) < 100 && code.isascii() && good.isNotEmpty() && hmac.compareDigest(good.encode(), code.encode())
    }

    fun _whose(j: Jam, secret: Any?): Guest? {
        if (secret !is String || !(0 < len(secret) && len(secret) < 100) || !secret.isascii()) {
            return null
        }
        val mark = _hash(secret); var found: Guest? = null
        for (g in j.guests.values) {  // all of them: how long it takes says nothing
            if (hmac.compareDigest(g.mark, mark)) {
                found = g
            }
        }
        return found
    }

    /** The jam that this code or this pass is for. A stranger hears the same for a wrong code, an old one, and when there is no jam. */
    fun comesIn(code: Any?, secret: Any? = ""): Jam {
        _lock.hold {
            val j = if (runs()) _jam else null
            if (j == null || !(_whose(j, secret) != null || _isCode(j, code))) {
                throw Refused("code")
            }
            return j
        }
    }

    /** The pass and the number of somebody who comes in. With a pass that is good (`secret`) it is the same guest, under this name from now on.
     * `once`: a word that their page made up. When the answer got lost and it asks again with the same, no second guest comes in: a new pass. */
    fun join(code: Any?, name: Any?, secret: Any? = "", once: Any? = ""): Pair<String, Int> {
        var secret = secret
        val name = cleanName(name)
        val once = if ((once is String) && len(once) in 20..100 && once.isascii()) _hash(once) else ""
        comesIn(code, secret)  // a stranger with a wrong one does not wait behind the host, who may wait for a device
        var number = 0
        _changing.hold {
            val j: Jam
            _lock.hold {
                j = comesIn(code, secret)
                var g = _whose(j, secret)
                if (g != null) {
                    g.name = name; number = g.number
                } else if (once.isNotEmpty() && j.guests.values.firstOrNull { g -> g.once.isNotEmpty() && hmac.compareDigest(g.once, once) }.also { g = it } != null) {
                    val fresh = secrets.tokenUrlsafe(32); secret = fresh
                    g!!.name = name; g!!.mark = _hash(fresh); number = g!!.number
                } else {
                    if (len(j.guests) >= MOST_GUESTS) {
                        throw Refused("full")
                    }
                    if (!j.comes.oneMore()) {
                        throw Refused("later")
                    }
                    _numbers += 1
                    val fresh = secrets.tokenUrlsafe(32); number = _numbers; secret = fresh
                    val taken = j.guests.values.map { g -> g.color }.toMutableSet()
                    val color = COLORS.firstOrNull { c -> c !in taken } ?: COLORS[number.mod(len(COLORS))]
                    j.guests[number] = Guest(number, name, _hash(fresh), color, once = once)
                }
            }
            for (pl in _players(j)) {
                pl.joins(number)
            }
        }
        return Pair(secret as String, number)
    }

    /** Who has this pass, None: nobody of this jam. */
    fun guest(secret: Any?): Guest? {
        _lock.hold {
            return if (runs()) _whose(_jam!!, secret) else null
        }
    }

    /** For somebody whose pass is worth nothing: "away" for whoever was sent away from the jam that runs. Anybody else hears "out", whatever there is. */
    fun whyOut(secret: String): String {
        _lock.hold {
            return if (secret.isNotEmpty() && runs() && _hash(secret) in _jam!!.sentAway) "away" else "out"
        }
    }

    /** Their jam and its player, None while its queue is on the way to another device. */
    fun of(g: Guest): Pair<Jam, player.Player?> {
        val j: Jam
        _lock.hold {
            if (!runs() || _jam!!.guests[g.number] !== g) {
                throw Refused("out")
            }
            j = _jam!!
        }
        return Pair(j, _players(j).firstOrNull())
    }

    fun people(j: Jam): List<Guest> {
        _lock.hold {
            return j.guests.values.toMutableList()
        }
    }

    /** A guest skips, if the host allows it and the last one was a while ago: when that was and now, for `none_skipped`, else None. */
    fun oneSkips(j: Jam, each: Double): Pair<Double, Double>? {
        _lock.hold {
            val now = time.monotonic()
            if (!j.maySkip || now - j.skipped < each) {
                return null
            }
            val before = j.skipped; j.skipped = now
            return Pair(before, now)
        }
    }

    /** Nothing came of it: the next one need not wait for it. */
    fun noneSkipped(j: Jam, times: Pair<Double, Double>) {
        _lock.hold {
            if (j.skipped == times.second) {
                j.skipped = times.first
            }
        }
    }

    /** A guest who has enough. Their waiting songs go too; the code stays. */
    fun goes(g: Guest) {
        _changing.hold {
            val j: Jam
            _lock.hold {
                val found = _jam
                if (found == null || found.guests.remove(g.number) == null) {
                    return
                }
                j = found
            }
            for (pl in _players(j)) {
                pl.leaves(g.number)
            }
            j.changes += 1
        }
    }
}
