package server

import base.*
import base.datetime.datetime
import base.datetime.timezone
import kotlin.math.abs
import server.upnp.*
import server.upnp.device.UpnpError
import server.upnp.didl

/**
 * wax-player: HTTP handler (http.server, like More'Wax)
 *
 * GET  /                      web UI
 * GET  /static/...            UI files
 * GET  /art/<hash>-<size>.jpg cover art, content-addressed, cached forever
 * GET  /api/albums            album list for the cover wall
 * GET  /api/albums/<id>       album with its tracks
 * GET  /api/hello             what a client asks first: is this wax-player, its version, and what it can do (server/hello.py)
 * GET  /api/status            library counts and scan progress
 * GET  /api/search?q=...&tag=&liked=1  tracks matching every word (title, artist, album), best first (an artist's own when q is their name)
 * GET  /api/tracks?sort=&desc=1&q=&offset=&limit=  all tracks, sorted (title, artist, album, year, duration, added, plays, played, quality)
 * GET  /api/libraries         music folders with track counts
 * POST /api/libraries/add     {"path": "/Volumes/other"}, then rescans; /remove {"name": ...} stops scanning a folder
 * GET  /api/fs?path=...       sub-folders of a folder, for the folder picker
 * GET  /api/setup             first-run wizard state (needed while the library is empty and setup was never finished)
 * POST /api/setup/finish      {"metadata_online": bool}: ends the wizard and starts the scan
 * GET  /api/catalog           the tracks of every album at once, for a client to keep; not sent again to who has it (If-None-Match)
 * GET  /api/tags              tags in use with album counts
 * GET  /api/labels            the record labels, each with its albums (server/labels.py)
 * GET, POST /api/labels/hidden  {"id", "hidden"}: those that are left out of it (server/labels.kt). GET, POST /api/order  {"tabs"?, "tags"?}: the order a
 *                             profile gave them (server/orders.kt). Not in Python
 * POST /api/albums/<id>/tags  {"tags": [...]} replaces the album's tags
 * GET  /api/albums/<id>/covers?source=files|musicbrainz|apple|deezer|discogs&q=  cover candidates; /api/covers/image?u= thumbnail proxy
 * POST /api/albums/<id>/cover {"url"|"digest", "source"} sets the cover; /cover/reset goes back to the files' art
 * POST /api/albums/<id>/cover/upload  a picture of the owner's (the body, Content-Type image/jpeg, image/png or image/webp)
 * GET  /api/albums/<id>/details  what the edit form shows: per field the value, the files' and MusicBrainz's (?names=1 asks for its names)
 * POST /api/albums/<id>/details  {"title", "artist", "year", "genre"}: corrects the album, null goes back to the files (server/albumedits.py)
 * POST /api/albums/<id>/titles/find  {"title"?, "artist"?}: the album's editions at MusicBrainz with their track titles (server/tracktitles.py)
 * POST /api/albums/<id>/titles  {"edition", "tracks": [ids]}: keeps these titles; {"files": true or [ids]}: the files' own; {"undo": true}
 * POST /api/like              {"kind": "album"|"track"|"episode", "id": n, "liked": true|false}
 * POST /api/outbox            {"server", "now", "before", "lines": [...]}: what a client tells later, each line once (server/outbox.py)
 * POST /api/albums/<id>/info/refresh  look the album up again on MusicBrainz / Wikipedia (blocking, a few seconds)
 * GET  /api/liked/tracks      liked tracks, most recent first
 * GET  /api/playlists, /api/playlists/<id>; POST /api/playlists, /api/playlists/<id>/<change>  this profile's playlists (server/playlists.py)
 * GET  /api/podcasts, /api/podcasts/<id>?start=&new=1, /api/podcasts/episodes/<number>, /api/podcasts/liked?start=, /api/podcasts/bookmarks?start=
 * POST /api/podcasts/look {"link"}, /add {"found"}, /check, /<id>/remove, /<id>/restore, /episodes/<number> {"played"}
 * POST /api/podcasts/bookmark {"id", "episode", "position", "color", "comment"}, or {"id", "gone": true}: a mark in an episode (server/podcastmarks.py)
 *                             the podcasts this profile follows (server/podcasts.py)
 * GET  /api/stats?days=n      listening statistics (all time without days)
 * GET  /api/stats/listening?days=n&zone=name&tz=minutes  history statistics: over time, when, what, skips
 * GET  /api/stats/library     library statistics: size, formats, quality, decades, genres, folders
 * POST /api/scan              start a rescan
 * GET  /api/tracks/<id>/waveform  outline of a track for the waveform seek bar (see server/waveform.py)
 * GET  /api/tracks/<id>/meters    sound levels per channel for the VU meters of the Now Playing screen (server/meters.py)
 * GET  /media/<id>.<ext>      audio file for renderers: Range, DLNA headers (also HEAD)
 * GET  /api/files/<id>.<ext>  the same file for a client that plays or keeps it: its version (ETag), If-Match, If-Range (also HEAD; server/files.py);
 *      ?small=1 a smaller copy for a client to keep (server/smaller.py), 503 while it is being made
 *      ?stream=1 made smaller while it plays (server/streamed.py): 410 there is none, 503 not now
 * GET  /api/renderers         renderers found on the LAN, and the one this page plays on
 * POST /api/renderers/search  search again (SSDP + StreamMagic probe)
 * POST /api/renderers/select  {"udn": ...}: play on that device (the music goes along, see server/player.py zones)
 * GET, POST /api/settings/jam  {"on": true|false}: an experiment, a jam with friends (server/jam.py): {"on", "off": why it cannot be}
 * GET  /api/jam               the jam at home, with the code for guests (home only); POST /api/jam/start {"name"?}, /name {"name"}, /code (a new one), /close
 *                             (nobody new comes in), /away {"guest"}, /skip {"on"}, /end
 * GET, POST /api/settings/podcasts  {"on": true|false}: an experiment, podcasts for everybody here (server/podcasts.py); off: /api/podcasts is not there
 * GET, POST /api/settings/small_stream  {"on": true|false}: music made smaller while it plays away from home (server/streamed.py)
 * POST /api/settings/scan_check  {"minutes": 0|1|5|15|60}: how often new music is looked for between scans (0: off)
 * GET  /api/playing           which devices play now, from what is known already: no device is asked (server/player.py now_playing)
 * POST /api/settings/queue_mode  {"mode": "auto"|"device"|"shared"}: a queue per device or one for all (like Spotify); auto: a queue per
 *                           device, and who opens the app is shown what plays at home
 * POST /api/settings/theme  {"theme"?: "black-hifi"|"blue-glow"|..., "meters"?: "dark"|"light", "cover_colors"?: "off"|"slight"|"more"}: the app's
 *                           theme, for every page, the look of its meters when it has two, and how much of the cover's colour what plays
 *                           takes (server/appearance.py)
 * POST /api/browser/select    {"client", "tab", "name"}: play in this browser (server/browser.py)
 * POST /api/browser/sync      {"client", "tab", "name", "kind", "report": {...}}: what the page plays -> what it should play. With `load` and `seek`
 *                             (the last answer's `load` and `seek.seq`) in the report, its music goes on when the server started again.
 *                             `compressed`, from outside: a lossless track can be had as /api/files/<id>.mp3?stream=1
 * POST /api/browser/bye       {"client", "tab"}: the playing page is closing
 * POST /api/renderers/max_volume  {"udn": ..., "max_volume": 1-100}: wax-player never sets that device louder (100: no limit)
 * GET  /devicetest/<file>        a sound of the device test (server/testsounds.py)
 * GET  /api/devicetest?udn=&token=   a device test's progress; POST /api/devicetest/start {udn, step?: one check again}, /answer {udn, token, ask, value},
 *      /stop {udn, token}: LAN only (server/devicetest.py)
 * POST /api/devicetest/report {udn, firmware?}: what a report would say, and GitHub's form filled in with it (server/devicereport.py);
 *      nothing is sent from here. /reported {udn}: the page opened that form.
 *      /later {udn}: no more offer of the test in the device picker
 * GET  /calibration/clicks.wav   the click track of the timing calibration (server/calibrate.py)
 * GET  /api/calibration?token=   a calibration's progress; POST /api/calibration/start, /tap {token, at}, /finish, /save
 * GET  /api/backup             backup settings, status and the local backups; GET /api/backup/download/<name> (LAN only); POST /api/backup/link {name}:
 *      that address for a browser that is no admin's, good for two minutes
 * POST /api/backup/settings {local_on, dir, keep, time, include_library, drive_on, drive_keep}; /now;
 *      /restore {name, confirm: "RESTORE", where: local|drive, id}; /drive/client {client_id, client_secret};
 *      /drive/connect (a code for google.com/device); /drive/disconnect (LAN only)
 * GET  /api/discogs           whether a Discogs token is set, the account, the search for links (server/discogs.py);
 *      POST /api/discogs/token {"token"}, /api/discogs/forget (LAN only)
 * GET  /api/outside           the port for outside: its name, who may come in, the browsers that are signed in (server/signin.py; home only,
 *      and without an admin PIN no more than {on, pin, forbidden, why});
 *      POST /api/outside/address {host}, /client {client_id, client_secret}, /switch {on}, /people {address, profile}, /people/remove {address},
 *      /browsers/remove {id} or {all: true} (devices too), /check (where that name leads: server/outsidecheck.py);
 *      /idle/remove {ids} (browsers and devices, those of them that were not used for 30 days),
 *      /invite {profile} (an invitation for a device, its text told once: server/invitation.py), /invite {take_back},
 *      /device {id, profile} or {id, name} or {id, remove: true} or {remove_all: true}
 * POST /api/outside/reserve {invitation, key, device}: anybody's who has an invitation: a device takes it at home, by hashes, to come in outside later;
 *      with {code}, the digits that a person typed, `invitation` is the hash of a secret of its own, and wrong ones are counted
 * POST /api/outside/prove {device, random, at}: a device that came in outside asks at home whether this is its server: {proof}
 * GET  /api/update            the running and the latest version, the update under way, the last one (server/updates.py)
 * GET  /api/log                what the server said, its newest lines; GET /api/log/file: seven days of it as text (server/serverlog.py; an admin, LAN only)
 * GET  /api/log/memory         not in Python: how much memory the server uses, ?range=day|week|month|quarter (server/memory.kt; an admin, LAN only)
 * GET  /api/update/notes      the release notes people read, newest first (server/releasenotes.py)
 * POST /api/update/settings {"check": bool}; /check (now, or {"opened": true}: if the last one is 10 minutes old);
 *      /api/update and /api/update/back {"version", "confirm": the version} (LAN only)
 * POST /api/update/auto {"on"?, "time"?} and /api/update/auto/not {"version"}: new versions installed by themselves (server/autoupdate.py, LAN only)
 * GET  /api/library/duplicates   duplicate albums (server/duplicates.py); GET /api/library/trash: writable, trash size
 * GET  /api/library/moved        albums recognised in another folder, the latest first (server/moved.py)
 * POST /api/library/remove/plan and /remove {album_id, keep_id, confirm}; /remove/batch/plan and /remove/batch
 *      {items: [{album_id, keep_id}], confirm: "REMOVE <n>"}; /trash/empty {confirm: "DELETE"} (server/trash.py)
 * POST /api/renderers/volume_again {"udn": ...}: a device that refused a volume change is tried again (server/capabilities.py)
 * POST /api/renderers/power      {"udn": ..., "on": bool}: wake a device, or put it to sleep (StreamMagic devices; its music pauses)
 * POST /api/renderers/idle_sleep {"udn": ..., "minutes": 0|10|20|30|60|120}: a device with a standby goes to it when idle
 * POST /api/renderers/levelling  {"udn": ..., "on": bool}: volume levelling between albums (server/levelling.py)
 * POST /api/renderers/meters  {"udn": ..., "delay_ms"?, "power_w"?, "sensitivity"?}: VU meters per device
 * Every request is about the profile its page chose (header X-Wax-Profile, or ?profile=): its likes, history, plays and
 * stats; without one, or with one that does not exist, the first profile (server/profiles.py).
 * GET  /api/profiles          who there is and who this request is about; POST {"name", "color"?} makes one, POST /api/profiles/<id>
 *      {"name"?, "color"?, "admin"?} changes it, POST /api/profiles/<id>/remove takes away one that has no like, listen or playlist (LAN only);
 *      POST /api/profiles/order {"ids": all of them} gives their order
 * Once an admin set a PIN, changes are an admin's but for those `anyone` lists (server/admins.py): 403 with "admin": true for the others.
 * POST /api/admin/unlock {"pin"}: remembers this device; /lock forgets it; /pin {"pin", "current"?} sets or changes it, "" removes it. The
 *      page is given its token as a cookie; another client says {"token": true}, has it in the answer and sends it as X-Wax-Admin
 *      "admin" in the answers: {"pin", "device", "may"}, at home "four_digits" too (`admins.state`). A new PIN that is easy to guess: 400
 * Player requests are about the device the page chose: headers X-Wax-Client (the browser's id) and X-Wax-Zone (the
 * device), or ?client=&zone= (images). Without them: the last network device chosen.
 * GET  /api/player            playback state for the UI (with "now": what the device plays from another source)
 * GET  /api/events            the same state, sent each time it changes over a connection that stays open (server/events.py), ?every= seconds at most
 * GET  /api/player/art        cover of that other source, fetched by the server
 * POST /api/player/play       {"album_id": n, "index": i} or {"track_ids": [...], "index": i} or {"episode": number, "from_start": true or "at": seconds}
 *                             (episodes may stand among track_ids: one that this profile does not follow, or that is gone, is left out,
 *                             and "missing" in the answer counts them)
 *                             or {"playlist": id, "item"?: from this line on, "shuffle"?: true}: a playlist of one's own (server/playlists.py)
 * POST /api/player/<cmd>      pause, resume, stop, next, previous; seek {"position": s}; volume {"volume": v};
 *                            jump {"seconds": s}: from where the device is now, back when it is below 0; several quick ones add up;
 *                             sleep {"minutes": n} or {"after": "track"|"album"}, {} for off (server/sleeptimer.py)
 * GET  /api/player/queue      queue entries with track and album info
 * GET  /api/history?before=<id>&limit=n  listening history, newest first (each listen: times, position, outcome)
 * POST /api/history/<id>/play {"resume": bool} plays that track now, then the queue goes on
 * GET  /api/history/usage     size of the history; POST /api/history/limit {"mb": 0|10|25|50|100|250} caps it (0: none)
 * POST /api/player/queue/<op> add {"album_id"|"track_ids"|"playlist", "where": "next"|"end"}, remove {"pos"}, move {"pos", "to"},
 *                             jump {"pos"}, clear (drops what comes after the current track). With "entry", a line's number, it is about that
 *                             one, wherever it is by now */
object handler {
    init {
        mimetypes.addType("font/woff2", ".woff2")  // the page's fonts and icons (static/vendor/): not every system knows it
    }
    init {
        mimetypes.addType("application/manifest+json", ".webmanifest")  // the Home Screen app's manifest (static/)
    }

    val AUDIO_MIME = mapOf(".flac" to "audio/flac", ".mp3" to "audio/mpeg", ".wav" to "audio/wav", ".aif" to "audio/aiff", ".aiff" to "audio/aiff", ".m4a" to "audio/mp4")
    val _NPT = re.compile("""npt\s*=\s*([\d:.]+)\s*-\s*([\d:.]*)""", re.IGNORECASE)

    /** DLNA normal play time: '926.5' or '0:15:26.500' -> seconds. */
    fun _nptSeconds(text: String): Double {
        var seconds = 0.0
        for (part in text.split(":")) {
            seconds = seconds * 60 + float(part)
        }
        return seconds
    }

    var CHUNK = 256 * 1024
    val MAX_BODY_BYTES = 64 * 1024
    val MAX_QUEUE_BYTES = 1024 * 1024  // tracks to play, each by its number: some 150,000
    var MAX_ART_BYTES = 5 * 1024 * 1024
    val _artCache = sharedMap<String, Pair<String, ByteArray>>()
    var STANDS_STILL = 600  // seconds for a part of an answer to be taken from outside: a line that went dead there does not stay for good
    var _filesOutside = access.Share(32)  // music sent there at once
    var _eventsOutside = access.Share(events.MOST.floorDiv(2))
    val GZIP_FROM = 1400  // bytes: below, the answer is one packet anyway
    val _TEXT = listOf("text/", "application/javascript", "application/json", "application/manifest+json", "image/svg+xml")
    @Volatile var _packed: MutableMap<String, Pair<String, ByteArray>> = sharedMap()  // a static file -> its ETag and itself, compressed

    class BadBody(message: String, var status: Int = 400) : ValueError(message)

    /** The lines of a request as they come, kept for a look at them. */
    class _AsSent(rfile: IO, first: ByteArray) : IO {
        var _rfile = rfile; var lines = mutableListOf(first)

        override fun readline(limit: Int): ByteArray {
            val line = _rfile.readline(limit)
            lines.add(line)
            return line
        }

        /** Each ends as the others do, and holds no other sign for an end: some programs take that for one, and some do not. */
        fun areGood(): Boolean {
            val ends = lines.map { line -> if (line.endsWith(b("\r\n"))) "\r\n" else line.cut(-1).decode("latin-1") }.toSet()
            return ends in listOf(setOf("\r\n"), setOf("\n")) && !lines.any { line -> b("\r") in line.removesuffix(b("\r\n")) }
        }
    }

    open class Server(serverAddress: Pair<String, Int>, requestHandlerClass: () -> http.server.BaseHTTPRequestHandler, bindAndActivate: Boolean = true) :
        http.server.ThreadingHTTPServer(serverAddress, requestHandlerClass, bindAndActivate) {
        // connections that may wait to be taken: a page fetches each cover over its own, several pages and clients at once. Python's own number
        // is 5: on Linux the next ones were let in a second late or more, elsewhere refused
        override val requestQueueSize get() = 128
        override val daemonThreads get() = true

        /** What nobody foresaw: its kind and where it happened. Who left in the middle is none of it. */
        override fun handleError(request: socket.socket?, clientAddress: Pair<String, Int>) {
            val error = sys.exception()
            if (error !is ConnectionError) {
                print("  an error: ${serverlog.what(error!!)}")
            }
        }
    }

    val _asked = threading.Condition()
    var _answering = 0  // POSTs that are being answered

    /** At the end: who asked for something is answered first. "Go back" is what ends the server, before its own answer is out. */
    fun lastAnswers(seconds: Double): Boolean {
        _asked.hold {
            return _asked.waitFor({ _answering == 0 }, seconds)
        }
    }

    /** `missing`: episodes that were left out; None: only music was asked for, whose answer stays as it is. */
    fun _withMissing(state: Dict, missing: Int?): Dict {
        return if (missing == null) state else dictOf(*state.pairs, "missing" to missing)
    }

    open class Handler : http.server.BaseHTTPRequestHandler() {
        override val serverVersion get() = "wax-player"
        open val atDoor get() = false  // the port for outside has its own (server/door.py)
        override val timeout: Number? get() = 60  // seconds for each part of a request to arrive; none for the answer at home (send_response): a paused player reads on later

        /** False: answered already. A request whose lines are broken is refused here, at both ports, before anything goes by its headers. */
        override fun parseRequest(): Boolean {
            val rest = rfile; val sent = _AsSent(rfile, rawRequestline); rfile = sent
            try {
                val words = rawRequestline.decode("iso-8859-1").split()  // as Python does it
                if (words.isNotEmpty() && len(words) != 3) {  // two: no version, from before there were headers
                    return _refuseLines()
                }
                if (!super.parseRequest()) {
                    return false
                }
                if (requestVersion == "HTTP/0.9" || !sent.areGood() || access.broken(headers)) {
                    return _refuseLines()
                }
                return true
            } finally {
                rfile = rest
            }
        }

        open fun _refuseLines(): Boolean {
            closeConnection = true
            noHeaders()  // nothing goes by them any more
            requestVersion = "HTTP/1.0"; requestline = ""  // said in the log without what they sent
            // `command` is "" here already where Python has none yet
            sendError(400, "The lines of this request are broken")
            return false
        }

        override fun logMessage(format: String, vararg args: Any?) {
            val status = if (args.size > 1) args[1] else "?"
            if (!hasattr("path")) {  // a connection that never sent a request
                print("  ${format % args.toList()}")
                return
            }
            val ts = datetime.now(timezone.utc).strftime("%H:%M:%S")
            print("  $ts  ${f(command, "6s")} ${_saidPath()}  ->  ${s(status)}")
        }

        /** What went wrong, in the log. */
        open fun _tell(e: Throwable) {
            print("  error on $command ${_saidPath()}: ${_saidError(e)}")
        }

        /** For the log. Not its own words, which may repeat what was sent. */
        open fun _saidError(e: Throwable): String {
            return serverlog.what(e)
        }

        /** The path for the log: on one line, and without the key of a link (server/admins.py). */
        open fun _saidPath(): String {
            return re.sub("([?&]key=)[^&]*", """\1...""", path.replace("\n", "").replace("\r", ""))
        }

        // ── responses ─────────────────────────────────────────────

        var _began = false  // an answer's first line is out
        var _statusSent = 0

        override fun sendResponse(code: Int, message: String?) {
            _began = true; _statusSent = code
            connection.settimeout(if (_outside()) STANDS_STILL else null)
            super.sendResponse(code, message)
            sendHeader("X-Content-Type-Options", "nosniff")
        }

        open fun _takesGzip(): Boolean {
            return "gzip" in headers.get("Accept-Encoding", "").lower()
        }

        /** The client has the answer of this name already, and was told so. */
        open fun _hasIt(etag: String): Boolean {
            if (etag.isEmpty() || etag !in headers.get("If-None-Match", "")) {
                return false
            }
            sendResponse(304)
            sendHeader("ETag", etag)
            sendHeader("Vary", "Accept-Encoding")
            sendHeader("Cache-Control", "no-cache")
            endHeaders()
            return true
        }

        /** A client asks for it after each time that it reads the library. Mostly nothing in it has changed: then nothing is read for it (server/catalog.kt). */
        open fun _sendCatalog() {
            if (_hasIt(catalog.kept()?.etag ?: "")) {
                return
            }
            val made = catalog.get()
            if (_hasIt(made.etag)) {
                return
            }
            val packed = made.size >= GZIP_FROM && _takesGzip()
            sendResponse(200)
            sendHeader("Content-Type", "application/json; charset=utf-8")
            if (packed) {
                sendHeader("Content-Encoding", "gzip")
            }
            sendHeader("Vary", "Accept-Encoding")
            sendHeader("Content-Length", str(if (packed) len(made.packed) else made.size))
            sendHeader("ETag", made.etag)
            sendHeader("Cache-Control", "no-cache")
            endHeaders()
            if (command == "HEAD") {
                return
            }
            if (packed) {
                wfile.write(made.packed)
            } else {
                gzip.unpacked(made.packed) { wfile.write(it) }
            }
        }

        /** `tagged`: a large answer that seldom changes. Who has it already (If-None-Match) is told so, and not sent it again. */
        open fun sendJson(data: Any?, status: Int = 200, tagged: Boolean = false, headers: Map<String, String>? = null): Any? {
            var body = json.dumpb(data, ensureAscii = false)
            val etag = if (tagged) "W/\"${hashlib.sha256(body).hexdigest().cut(0, 32)}\"" else ""
            if (_hasIt(etag)) {
                return null
            }
            val packed = len(body) >= GZIP_FROM && _takesGzip()
            if (packed) {  // the album list: 500 KB, 85 compressed
                body = gzip.compress(body, 5, mtime = 0)
            }
            sendResponse(status)
            sendHeader("Content-Type", "application/json; charset=utf-8")
            if (packed) {
                sendHeader("Content-Encoding", "gzip")
            }
            sendHeader("Vary", "Accept-Encoding")
            sendHeader("Content-Length", str(len(body)))
            if (etag.isNotEmpty()) {
                sendHeader("ETag", etag)
            }
            sendHeader("Cache-Control", "no-cache")
            for ((name, value) in (headers or { mapOf() })) {
                sendHeader(name, value)
            }
            endHeaders()
            if (command != "HEAD") {
                wfile.write(body)
            }
            return null
        }

        open fun sendFile(path: Path, cache: String = "no-cache"): Any? {
            val data = try {
                path.readBytes()
            } catch (e: OSError) {
                return _404()
            }
            val (mime, _) = mimetypes.guessType(str(path))
            sendResponse(200)
            sendHeader("Content-Type", mime or { "application/octet-stream" })
            sendHeader("Content-Length", str(len(data)))
            sendHeader("Cache-Control", cache)
            endHeaders()
            if (command != "HEAD") {
                wfile.write(data)
            }
            return null
        }

        /** A file of the page: compressed, and not sent again while it is the one the browser has. `no-cache`: the browser asks
         * every time, so a new version is seen at once. Kept for a year: static/vendor/, whose names say their version, and a file asked for by
         * what is in it (server/pagefiles.py). */
        open fun _sendStatic(path: Path): Any? {
            val data = try {
                path.readBytes()  // once: what it is called, whether it is kept and what is sent are of the same bytes
            } catch (e: OSError) {
                return _404()
            }
            val now = pagefiles.content(data)
            val kept = (config.STATIC_DIR / "vendor").resolve() in path.resolve().parents || _query("v") == now
            val mime = mimetypes.guessType(str(path)).first or { "application/octet-stream" }
            return _sendBytes(str(path), data, now, mime, if (kept) "public, max-age=31536000, immutable" else "no-cache")
        }

        /** The page itself: asked for at every visit, and not sent again while nothing in it changed, its files neither. */
        open fun _sendPage(): Any? {
            val data = try {
                pagefiles.page().encode()
            } catch (e: OSError) {
                return _404()
            }
            return _sendBytes("", data, pagefiles.content(data), "text/html", "no-cache", pagefiles.may())
        }

        /** `now`: what is in `data` (pagefiles.content). `name`: under which it is kept compressed. */
        open fun _sendBytes(name: String, data: ByteArray, now: String, mime: String, cache: String, more: Map<String, String>? = null): Any? {
            var data = data
            val etag = "W/\"$now\""
            if (etag in headers.get("If-None-Match", "")) {
                sendResponse(304)
                sendHeader("ETag", etag)
                sendHeader("Cache-Control", cache)
                for ((name, value) in (more or { mapOf() })) {
                    sendHeader(name, value)
                }
                endHeaders()
                return null
            }
            val packed = len(data) >= GZIP_FROM && mime.startsWith(_TEXT) && _takesGzip()
            if (packed) {
                var ready = _packed[name]
                if (ready == null || ready.first != etag) {
                    ready = Pair(etag, gzip.compress(data, 6, mtime = 0)); _packed[name] = ready
                }
                data = ready.second
            }
            sendResponse(200)
            sendHeader("Content-Type", mime)
            if (packed) {
                sendHeader("Content-Encoding", "gzip")
            }
            sendHeader("Vary", "Accept-Encoding")
            sendHeader("Content-Length", str(len(data)))
            sendHeader("ETag", etag)
            sendHeader("Cache-Control", cache)
            for ((name, value) in (more or { mapOf() })) {
                sendHeader(name, value)
            }
            endHeaders()
            if (command != "HEAD") {
                wfile.write(data)
            }
            return null
        }

        /** The request's body, {} without one. One that cannot be read is refused: taken as empty, a body cut short emptied an
         * album's tags. */
        open fun readJson(): Dict {
            val n = try {
                nearLong(headers["Content-Length"] or { "0" })
            } catch (e: ValueError) {
                throw BadBody("a bad Content-Length")
            }
            if (n <= 0) {
                return dictOf()
            }
            val p = path.split("?")[0]
            val many = p in listOf("/api/player/play", "/api/player/queue/add") || (p.startsWith(listOf("/api/playlists", "/api/sets")) && !atDoor)
            val limit = if (many) MAX_QUEUE_BYTES else MAX_BODY_BYTES
            if (n > limit) {
                throw BadBody("the request is too big", 413)
            }
            val data = try {
                json.loads(rfile.read(int(n)))
            } catch (e: Exception) { if (e !is ValueError && e !is RuntimeError) throw e
                throw BadBody("the request is not JSON")
            }
            if (data !is Map<*, *>) {
                throw BadBody("the request is not a JSON object")
            }
            return data as Dict
        }

        open fun _outside(): Boolean {
            val headers = if (hasattr("headers")) headers else null  // none yet: a request that cannot be read
            return headers != null && access.fromOutside(headers)
        }

        open fun _onlyAtHome(what: String = "the music folders") {
            sendJson(dictOf("error" to "$what can only be changed from the local network"), 403)
        }

        /** Not in Python. How much memory the server uses (server/memory.kt): for an admin (ADMIN_READS), at home. */
        open fun _memory(): Any? {
            if (_outside()) {
                return sendJson(dictOf("error" to "this can only be read from the local network"), 403)
            }
            if (!memory._running) {
                return sendJson(dictOf("error" to "not found"), 404)
            }
            val told = memory.told(_query("range").ifEmpty { "day" }) ?: return sendJson(dictOf("error" to "range is ${memory.RANGES.keys.joinToString(", ")}"), 400)
            return sendJson(told)
        }

        /** What the server said (server/serverlog.py): for an admin (ADMIN_READS), at home. */
        open fun _serverLog(p: String): Any? {
            if (_outside()) {
                return sendJson(dictOf("error" to "the log can only be read from the local network"), 403)
            }
            if (p == "/api/log") {
                return sendJson(dictOf(*serverlog.last().pairs, *(if (debugmcp.on()) dictOf("debug" to debugmcp.KEY_FILE, "debug_update" to config.DEBUG_MCP_UPDATE) else dictOf()).pairs, *(if (memory._running) dictOf("memory" to memory.now()) else dictOf()).pairs))
            }
            val data = serverlog.everything()
            sendResponse(200)
            sendHeader("Content-Type", "text/plain; charset=utf-8")
            sendHeader("Content-Disposition", "attachment; filename=\"wax-player-log-${time.strftime("%Y-%m-%d-%H%M")}.txt\"")
            sendHeader("Content-Length", str(len(data)))
            sendHeader("Cache-Control", "no-store")
            endHeaders()
            if (command != "HEAD") {
                wfile.write(data)
            }
            return null
        }

        /** An AI agent looks for a fault (server/debugmcp.py). Who may not even know of it got the answer of any address that is not there. */
        open fun _debug(no: Int): Any? {
            if (no != 0) {
                return sendJson(dictOf("error" to "no"), no, headers = if (no == 401) mapOf("WWW-Authenticate" to "Bearer") else null)
            }
            if (command != "POST") {
                return sendJson(dictOf("error" to "ask with POST"), 405, headers = mapOf("Allow" to "POST"))
            }
            val size = headers["Content-Length"] or { "" }
            if (headers.getContentType() != "application/json") {
                return sendJson(dictOf("error" to "send JSON"), 415)
            }
            if (re.fullmatch("[0-9]{1,9}", size) == null || int(size) > debugmcp.MOST) {
                return sendJson(dictOf("error" to "the request is too big, or does not say how big it is"), 413)
            }
            val (status, said) = debugmcp.answer(rfile.read(int(size)), debugmcp.mayUpdate(headers))
            if (said == null) {
                sendResponse(status)
                sendHeader("Content-Length", "0")
                return endHeaders()
            }
            return sendJson(said, status)
        }

        open fun _onlyAnAdmin() {
            sendJson(dictOf("error" to admins.REFUSED, "admin" to true), 403)
        }

        open fun _404() {
            sendJson(dictOf("error" to "not found"), 404)
        }

        /** Resolve untrusted (a URL path tail) inside base, or None if it escapes or does not exist. */
        open fun _inside(base: Path, untrusted: String): Path? {
            val p = try {
                (base / urllib.parse.unquote(untrusted)).resolve()
            } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
                return null
            }
            return if (p.isFile() && p.isRelativeTo(base.resolve())) p else null
        }

        open fun pathOnly(): String {
            return urllib.parse.urlparse(path).path.rstrip("/") or { "/" }
        }

        // ── routing ───────────────────────────────────────────────

        override fun doHEAD() {
            val p = pathOnly()
            if (p.startsWith("/media/")) {
                return _safely { _media(p) }
            }
            if (p == "/calibration/clicks.wav") {
                return _safely { _sendAudio(calibrate.clickFile()) }
            }
            if (p.startsWith("/devicetest/")) {
                return _safely { _testSound(p) }
            }
            return doGET()
        }

        override fun doGET() {
            if (!atDoor) {
                outsidecheck.seen(path, "home")
            }
            if (pathOnly() == "/mcp") {
                val no = debugmcp.refused(headers, clientAddress.first, atDoor)
                if (no != 404) {
                    _debug(no)
                    return
                }
            }
            _safely(::_get)
        }

        override fun doPOST() {
            _asked.hold {
                _answering += 1
            }
            try {
                _doPost()
            } finally {
                _asked.hold {
                    _answering -= 1
                    _asked.notifyAll()
                }
            }
        }

        open fun _doPost(): Any? {
            if (pathOnly() == "/mcp") {
                val no = debugmcp.refused(headers, clientAddress.first, atDoor)
                if (no != 404) {
                    return _debug(no)
                }
            }
            val m = re.fullmatch("""/api/albums/(\d+)/cover/upload""", pathOnly())
            if (m != null && headers.get("Content-Type", "").lower().startsWith("image/")) {  // no "simple" cross-site post either
                return _safely { _coverUpload(long(m.group(1))) }
            }
            val station = re.fullmatch("/api/radio/([0-9]{1,9})/image", pathOnly())  // not in Python
            if (station != null && headers.get("Content-Type", "").lower().startsWith("image/")) {
                return _safely { _stationImage(long(station.group(1))) }
            }
            // Only JSON posts: a page on another site can send a "simple" cross-site POST (text/plain, forms) to this
            // LAN server, but not one with an application/json body without a CORS preflight, which is never allowed here.
            if (!headers.get("Content-Type", "").lower().startsWith("application/json")) {
                return sendJson(dictOf("error" to "send JSON (Content-Type: application/json)"), 415)
            }
            _safely(::_post)
            return null
        }

        /** Answer 500 with a message instead of dropping the connection when a route raises. The route answers as the
         * profile the page chose. */
        open fun _safely(route: () -> Any?) {
            access.cameFrom(headers, clientAddress.first)
            if (!atDoor && access.elsewhere(headers)) {
                sendJson(dictOf("error" to "from outside, open Wax Player by the address made for that"), 403)
                return
            }
            if (!atDoor && !access.knownHost(headers)) {  // there, only whoever signed in gets this far
                sendJson(dictOf("error" to "Wax Player does not know this address: open it by its IP address, or add the name to ALLOWED_HOSTS"), 421)
                return
            }
            try {
                profiles.use(_profile()) {
                    route()
                }
            } catch (e: BrokenPipeError) {
                // nothing
            } catch (e: ConnectionResetError) {
                // nothing
            } catch (e: OverflowError) {  // a number that no row can have
                if (!_began) {
                    _404()
                }
            } catch (e: player.NoPlace) {
                if (_began) {  // it lost its place while it listened
                    return
                }
                sendJson(dictOf("error" to str(e)), 503, headers = mapOf("Retry-After" to "30"))
            } catch (e: Throwable) { if (e is BaseException) throw e  // one bad request must not look like a dead server
                if (_began && e is TimeoutError && e.errno == null) {
                    return  // nobody took it for STANDS_STILL: gone
                }
                _tell(e)
                if (_began) {  // part of the answer is out (a share that went away while a track was sent): a message now would be
                    return  // played as music. Cut short, as a lost connection
                }
                try {
                    sendJson(dictOf("error" to "server error: ${s(e)}"), 500)
                } catch (e: OSError) {
                    // nothing
                }
            }
        }

        open fun _get(): Any? {
            val p = pathOnly()
            if (p in listOf("/", "/index.html")) {
                return _sendPage()
            }
            if (admins.ADMIN_READS.fullmatch(p) != null && !admins.may(headers) && !admins.opens(p, _query("key"))) {
                return _onlyAnAdmin()
            }
            var f: Path?
            if (p.startsWith("/static/")) {
                var rel = p.cut(len("/static/"))
                if (rel.endsWith("/") || rel == "lab") {  // a folder (the component lab): its index page
                    rel = rel.rstrip("/") + "/index.html"
                }
                f = _inside(config.STATIC_DIR, rel)
                if (f != null && f.suffix.lower() == ".html" && (config.STATIC_DIR / "lab").resolve() !in f.resolve().parents) {
                    return _404()  // a page goes out as a page, with the header that says what may run in it; the lab is for home only
                }
                return if (f != null) _sendStatic(f) else _404()
            }
            if (p.startsWith("/art/")) {
                f = art.artPath(p.cut(len("/art/")))
                val data = if (f == null) otherserver.cover(p.cut(len("/art/"))) else null
                if (data != null && data.isNotEmpty()) {
                    return _sendPicture("image/jpeg", data, "public, max-age=31536000, immutable")
                }
                return if (f != null) sendFile(f, cache = "public, max-age=31536000, immutable") else _404()
            }
            if (p == "/api/albums") {
                val arriving = scanner.arrivingAlbumIds()  // still being copied: marked in the library
                return sendJson(database.listAlbums().map { a -> a.with("arriving" to (a.long("id") in arriving)) })
            }
            var m = re.fullmatch("""/api/albums/(\d+)""", p)
            if (m != null) {
                var album = database.getAlbum(long(m.group(1)))
                val inSet = if (album.isNullOrEmpty()) database.setOfDisc(long(m.group(1))) else null
                if (inSet != null && inSet != 0L) {
                    album = database.getAlbum(inSet)  // grouped since: its set
                }
                if (!album.isNullOrEmpty()) {
                    album["arriving"] = album.long("id") in scanner.arrivingAlbumIds()
                    if (album["cover_color"] == null) {
                        covercolors.soon(album.str("art_hash"))
                    }
                    album["set_hint"] = albumsets.suggestionFor(album.long("id"))  // it looks like one disc of a set
                }
                return if (!album.isNullOrEmpty()) sendJson(album) else _404()
            }
            m = re.fullmatch("""/api/albums/(\d+)/details""", p)
            if (m != null) {
                try {
                    return sendJson(albumedits.details(long(m.group(1)), names = _query("names") == "1"))
                } catch (e: KeyError) {
                    return _404()
                }
            }
            m = re.fullmatch("""/api/tracks/(\d{13,18})/(waveform|meters)""", p)
            if (m != null) {  // a track that only another server has
                val data = if (m.group(2) == "meters") otherserver.levels(long(m.group(1))) else otherserver.waveform(long(m.group(1)))
                return if (!data.isNullOrEmpty()) sendJson(data) else _404()
            }
            m = re.fullmatch("""/api/tracks/(\d{1,12})/lyrics""", p)
            if (m != null) {  // not in Python. For who asked alone: nothing on the way keeps it
                val data = lyrics.get(long(m.group(1)))
                return if (!data.isNullOrEmpty()) sendJson(data, headers = mapOf("Cache-Control" to "private, no-store")) else _404()
            }
            m = re.fullmatch("""/api/tracks/(\d+)/waveform""", p)
            if (m != null && podcasts.isOne(long(m.group(1)))) {  // what is here: only an episode that plays gets one
                val number = long(m.group(1)); val mine = _outside()
                var data = episodewave.get(number, mine)
                if (data.isNullOrEmpty() && _query("part") == "1" && !mine) {
                    data = episodewave.part(number, profiles.current())
                    if (!data.isNullOrEmpty()) {
                        return sendJson(data, headers = mapOf("Cache-Control" to "no-store"))
                    }
                }
                return if (!data.isNullOrEmpty()) sendJson(data) else _404()
            }
            if (m != null) {
                val track = if (config.WAVEFORM) database.getTrack(long(m.group(1))) else null
                f = if (!track.isNullOrEmpty()) libraries.resolve(track.str("path")) else null
                val data = if (f != null) waveform.get(f, track!!.num("duration"), _outside()) else null
                return if (!data.isNullOrEmpty()) sendJson(data) else _404()
            }
            m = re.fullmatch("""/api/tracks/(\d+)/meters""", p)
            if (m != null && podcasts.isOne(long(m.group(1)))) {  // as its outline: what is here
                val data = episodewave.levels(long(m.group(1)), mine = _outside())
                return if (!data.isNullOrEmpty()) sendJson(data) else _404()
            }
            if (m != null) {
                val track = database.getTrack(long(m.group(1)))
                f = if (!track.isNullOrEmpty()) libraries.resolve(track.str("path")) else null
                val data = if (f != null) meters.get(f, track!!.num("duration"), _outside()) else null
                return if (!data.isNullOrEmpty()) sendJson(data) else _404()
            }
            if (p == "/api/renderers") {
                return sendJson(_renderers())
            }
            if (p == "/api/playing") {
                return sendJson(player.nowPlaying())
            }
            if (p == "/api/settings") {
                val r = _renderers()
                val mode = if (truthy(r["queue_auto"])) "auto" else r.str("queue_mode")
                return sendJson(settingslist.answer(r.list("renderers"), mode, !access.fromOutside(headers), admins.may(headers)))
            }
            if (p == "/api/player") {
                val pl = _zone()
                var state = pl.glance()
                if (!headers[otherserver.FROM].isNullOrEmpty() && pl.other != null) {  // another server asks what is ours: not what a third one plays
                    state = dictOf(*state.pairs, "external" to pl.external)
                }
                return sendJson(state or news.now())
            }
            if (p == "/api/events") {
                return _events()
            }
            if (p == "/api/player/art") {
                return _deviceArt()
            }
            if (p == "/api/player/queue") {
                return sendJson(_zone().queueView(own = !headers[otherserver.FROM].isNullOrEmpty()))
            }
            if (p == "/api/setup") {
                val s = setup.state()
                return sendJson(dictOf(*s.pairs, "needed" to (if (truthy(s["needed"])) admins.may(headers) else s["needed"])))  // who may not finish it has the page
            }
            if (p == "/api/history") {
                val qs = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query)
                val before = qs.get("before", listOf(""))[0]
                val limit = qs.get("limit", listOf("50"))[0]
                return sendJson(history.page(if (before.isdigit()) long(before) else null, if (limit.isdigit()) limit.toIntOrNull() ?: Int.MAX_VALUE else 50))
            }
            if (p == "/api/history/usage") {
                return sendJson(history.usage())
            }
            if (p == "/api/libraries") {
                return sendJson(dictOf("folders" to libraries.status(), "scan" to scanner.state()))
            }
            if (p == "/api/fs") {
                if (access.fromOutside(headers)) {
                    return _onlyAtHome()
                }
                val path = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query).get("path", listOf(""))[0]
                try {
                    return sendJson(libraries.browse(path or { str(libraries.roots()[0].path) }))
                } catch (e: libraries.FolderError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
            }
            if (p == "/api/tags") {
                return sendJson(userdata.allTags())
            }
            if (p == "/api/labels") {
                return sendJson(labels.listing())
            }
            if (p == "/api/labels/hidden") {  // not in Python
                return sendJson(labels.hidden())
            }
            if (p == "/api/order") {  // not in Python
                return sendJson(orders.public())
            }
            m = re.fullmatch("""/api/albums/(\d+)/covers""", p)
            if (m != null) {
                val qs = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query)
                val found = try {
                    covers.candidates(long(m.group(1)), qs.get("source", listOf("files"))[0], qs.get("q", listOf(""))[0])
                } catch (e: KeyError) {
                    return _404()
                } catch (e: covers.CoverError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                } catch (e: Throwable) { if (e is BaseException) throw e  // a source being down is not a server error
                    return sendJson(dictOf("candidates" to mutableListOf<Any?>(), "error" to (str(e) or { e::class.simpleName!! })))
                }
                return sendJson(dictOf("candidates" to found))
            }
            if (p == "/api/covers/image") {
                return _coverImage()
            }
            if (p == "/api/liked/tracks") {
                return sendJson(userdata.likedTracks())
            }
            if (p == "/api/playlists") {
                val track = _query("track")
                return sendJson(playlists.listing(_query("deleted") == "1", if (re.fullmatch("[0-9]{1,12}", track) != null) long(track) else null), tagged = true)
            }
            if (p.startsWith("/api/playlists/")) {
                try {
                    return sendJson(playlists.get(p.removePrefix("/api/playlists/")), tagged = true)
                } catch (e: KeyError) {
                    return _404()
                }
            }
            if (p == "/api/podcasts" || p.startsWith("/api/podcasts/")) {
                return _podcastsGet(p)
            }
            if (p == "/api/library/duplicates") {
                return sendJson(duplicates.find())
            }
            if (p == "/api/library/moved") {
                return sendJson(moved.listing())
            }
            if (p == "/api/sets/suggestions") {
                return sendJson(albumsets.suggestions())
            }
            if (p == "/api/sets/draft") {
                val ids = _query("albums").split(",").filter { x -> re.fullmatch("[0-9]{1,12}", x) != null }.map { x -> long(x) }
                try {
                    return sendJson(albumsets.draft(ids.cut(0, albumsets.MAX_DISCS), alone = _query("alone") == "1"))
                } catch (e: KeyError) {
                    return _404()
                } catch (e: albumsets.SetError) {
                    return sendJson(dictOf("error" to str(e)), e.status)
                }
            }
            if (p == "/api/library/trash") {
                return sendJson(dictOf(*trash.status().pairs, "local" to !trash.throughTunnel(headers)))
            }
            if (p == "/api/outside") {
                return if (_outside()) _onlyAtHome("who comes in from outside") else sendJson(_doorState())
            }
            if (p == "/api/discogs") {
                return sendJson(_discogsState())
            }
            if (p == "/api/update") {
                return sendJson(_updateState())
            }
            if (p == "/api/update/notes") {
                return sendJson(updates.notes())
            }
            if (p in listOf("/api/log", "/api/log/file")) {
                return _serverLog(p)
            }
            if (p == "/api/log/memory") {
                return _memory()
            }
            if (p == "/api/backup") {
                return sendJson(_backupState())
            }
            if (p.startsWith("/api/backup/download/")) {
                if (trash.throughTunnel(headers)) {  // your listening history: only on the local network
                    return sendJson(dictOf("error" to "backups can only be downloaded from the local network"), 403)
                }
                f = try {
                    backup.localFile(urllib.parse.unquote(p.cut(len("/api/backup/download/"))))
                } catch (e: backup.BackupError) {
                    return sendJson(dictOf("error" to str(e)), e.status)
                }
                val data = f.readBytes()
                sendResponse(200)
                sendHeader("Content-Type", "application/zip")
                sendHeader("Content-Disposition", "attachment; filename=\"${f.name}\"")
                sendHeader("Content-Length", str(len(data)))
                endHeaders()
                if (command != "HEAD") {
                    wfile.write(data)
                }
                return null
            }
            if (p == "/api/stats/library") {
                return sendJson(libstats.libraryStats())
            }
            if (p == "/api/stats/listening") {
                val q = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query)
                val days = q.get("days", listOf(""))[0]; val tz = q.get("tz", listOf("0"))[0]
                val tzMinutes = if (re.fullmatch("""-?\d{1,4}""", tz) != null && abs(int(tz)) <= 14 * 60) int(tz) else 0
                return sendJson(
                    listenstats.listeningStats(if (days.isdigit() && (days.toIntOrNull() ?: Int.MAX_VALUE) > 0) days.toIntOrNull() ?: Int.MAX_VALUE else null, listenstats.zoneOf(q.get("zone", listOf(""))[0], tzMinutes)),
                )
            }
            if (p == "/api/stats") {
                val days = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query).get("days", listOf(""))[0]
                return sendJson(userdata.stats(if (days.isdigit() && (days.toIntOrNull() ?: Int.MAX_VALUE) > 0) days.toIntOrNull() ?: Int.MAX_VALUE else null))
            }
            if (p == "/api/search") {
                val qs = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query)
                val q = qs.get("q", listOf(""))[0]
                return sendJson(dictOf("query" to q, "tracks" to database.searchTracks(q, tag = qs.get("tag", listOf(""))[0], liked = qs["liked"] == listOf("1"))))
            }
            if (p == "/api/tracks") {
                val qs = urllib.parse.parseQs(urllib.parse.urlparse(this.path).query)
                fun arg(k: String, d: String = "") = qs.get(k, listOf(d))[0]
                fun num(k: String, d: Int) = if (arg(k).isdigit()) arg(k).toIntOrNull() ?: Int.MAX_VALUE else d
                // no sort asked for: the newest first; with a sort, ascending unless desc=1 (as the page sends it)
                val desc = arg("desc", if ("sort" in qs) "0" else "1") == "1"
                return sendJson(database.listTracks(arg("sort", "added"), desc, arg("q"), num("offset", 0), num("limit", 200)))
            }
            if (p == "/api/profiles") {
                return sendJson(dictOf(*profiles.answer().pairs, "admin" to admins.public(headers, _outside())))
            }
            if (p == "/api/catalog") {
                return _sendCatalog()
            }
            if (p == "/api/settings/podcasts") {
                return sendJson(podcasts.public())
            }
            if (p == "/api/settings/lyrics") {  // not in Python
                return sendJson(lyrics.public())
            }
            if (p == "/api/settings/radio") {  // not in Python
                return sendJson(radio.public())
            }
            if (p == "/api/radio") {  // not in Python
                return if (radio.ready()) sendJson(radio.listing(all = !_outside() && admins.may(headers))) else _404()
            }
            if (p == "/api/settings/jam") {
                return if (_outside()) _onlyAtHome("a jam") else sendJson(jam.public())
            }
            if (p == "/api/jam") {
                return _jam(p, null)
            }
            if (p == "/api/settings/small_stream") {
                return sendJson(streamed.public())
            }
            if (p == "/api/hello") {
                hello.met(headers, this.path)
                return sendJson(hello.answer(!_outside()))
            }
            if (p == "/api/status") {
                return sendJson(_status())
            }
            if (p.startsWith("/media/")) {
                return _shared { _media(p) }
            }
            if (p.startsWith("/api/files/")) {
                val asked = urllib.parse.urlparse(this.path).query.split("&")
                return _shared { if ("stream=1" in asked) _stream(p) else _file(p, "small=1" in asked) }
            }
            if (p == "/calibration/clicks.wav") {
                return _sendAudio(calibrate.clickFile())
            }
            if (p.startsWith("/devicetest/")) {
                return _testSound(p)
            }
            if (p == "/api/devicetest") {
                try {
                    return sendJson(devicetest.status(_query("udn"), _query("token")))
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 404)
                }
            }
            if (p == "/api/calibration") {
                try {
                    return sendJson(calibrate.status(_zone(), _query("token")))
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 404)
                }
            }
            return _404()
        }

        open fun _status(): Dict {
            return dictOf(
                *database.counts().pairs,
                "scan" to scanner.state(),
                "regrouped" to news.regrouped(),  // albums regrouped (a scan, box sets found in the background), or covers that are others now
                "album_info" to metadata.state(),
                "covers" to covers.autoState(),
                "labels" to labels.state(),  // how many albums are done, while the labels are looked for
                "box_sets" to boxsets.state(),
                "music_dir" to str(config.MUSIC_DIR),
                "version" to config.VERSION,
                "library" to database.libraryId(),  // a client sees here that the library is another one (server/hello.py)
                "profiles" to profiles.public(),  // open pages hear of a new one, or a new name, here
                "profile" to profiles.chosen(profiles.current()),  // who this answer is about
                "admin" to admins.public(headers, _outside()),  // whether there is a PIN, and what may be changed from here
                "theme" to appearance.theme(),  // the profile's theme (static/wax-design/theme.js applies it)
                "meters" to appearance.meters(),  // the look of its meters, when it has two (static/js/meter-faces.js)
                *(if (_outside()) dictOf() else dictOf("jam" to jam.forPage())).pairs,  // home only: whether there can be one, and whether one runs
                "radio" to radio.ready(),  // not in Python: the same
                "podcasts" to podcasts.ready(),  // turned on in Settings > Experimental: the page shows its tab
                "cover_colors" to appearance.coverColors(),  // how much of the cover's colour the player takes (static/js/cover-colors.js)
            )
        }

        open fun _post(): Any? {
            val p = pathOnly()
            val body = try {
                readJson()
            } catch (e: BadBody) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
            if (!atDoor && access.elsewhere(headers)) {  // while it was on its way, outside got a port of its own
                return sendJson(dictOf("error" to "from outside, open Wax Player by the address made for that"), 403)
            }
            if (!admins.anyone(p) && !admins.may(headers)) {
                return _onlyAnAdmin()
            }
            if (browser.isOutside(body["udn"])) {  // somebody's outside: nobody chooses, tests or sets it by name, also not with one queue for all
                return sendJson(dictOf("error" to "renderer not found, search again"), 404)
            }
            if (p.startsWith("/api/admin/")) {
                return _adminPost(p, body)
            }
            if (p.startsWith("/api/library/")) {
                return _libraryFiles(p, body)
            }
            if (p.startsWith("/api/backup/")) {
                return _backupPost(p, body)
            }
            if (p in listOf("/api/outside/reserve", "/api/outside/prove")) {
                return _ofADevice(p, body)
            }
            if (p.startsWith("/api/outside/")) {
                return _doorPost(p, body)
            }
            if (p.startsWith("/api/discogs/")) {
                return _discogsPost(p, body)
            }
            if (p == "/api/update" || p.startsWith("/api/update/")) {
                return _updatePost(p, body)
            }
            if (p == "/api/sets" || p.startsWith("/api/sets/")) {
                return _setsPost(p, body)
            }
            if (p == "/api/profiles" || p.startsWith("/api/profiles/")) {
                return _profilesPost(p, body)
            }
            if (p == "/api/playlists" || p.startsWith("/api/playlists/")) {
                return _playlistsPost(p, body)
            }
            if (p.startsWith("/api/podcasts/")) {
                return _podcastsPost(p, body)
            }
            if (p == "/api/scan") {
                covers.requestRetry()  // a re-sync asked by the owner also looks again for missing covers
                boxsets.requestRetry()  // and for box sets
                scanner.requestScan()
                return sendJson(dictOf("ok" to true, "scan" to scanner.state()), 202)
            }
            var m = re.fullmatch("""/api/albums/(\d+)/info/refresh""", p)
            if (m != null) {
                if (metadata.enrich(long(m.group(1))).isNullOrEmpty()) {
                    return _404()
                }
                discogs.refresh(long(m.group(1)))
                return sendJson(database.getAlbum(long(m.group(1))))
            }
            m = re.fullmatch("""/api/albums/(\d+)/cover(/reset)?""", p)
            if (m != null) {
                val albumId = long(m.group(1))
                try {
                    if (!m.group(2).isNullOrEmpty()) {
                        covers.reset(albumId)
                    } else {
                        covers.choose(albumId, url = str(body.get("url", "")), digest = str(body.get("digest", "")), source = str(body.get("source", "")))
                    }
                } catch (e: KeyError) {
                    return _404()
                } catch (e: covers.CoverError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
                return sendJson(database.getAlbum(albumId))
            }
            m = re.fullmatch("""/api/albums/(\d+)/details""", p)
            if (m != null) {
                val looking = try {
                    albumedits.save(long(m.group(1)), body)
                } catch (e: KeyError) {
                    return _404()
                } catch (e: albumedits.EditError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
                return sendJson(dictOf(*database.getAlbum(long(m.group(1)))!!.pairs, "looking_up" to looking))
            }
            m = re.fullmatch("""/api/albums/(\d+)/titles(/find)?""", p)
            if (m != null) {
                val albumId = long(m.group(1))
                try {
                    if (!m.group(2).isNullOrEmpty()) {
                        return sendJson(tracktitles.find(albumId, body.get("title", ""), body.get("artist", "")))
                    }
                    tracktitles.save(albumId, body)
                } catch (e: KeyError) {
                    return _404()
                } catch (e: tracktitles.TitlesError) {
                    return sendJson(dictOf("error" to str(e), "why" to e.why), if (e.why in listOf("busy", "offline", "off")) 503 else if (e.why == "old") 409 else 400)
                }
                return sendJson(database.getAlbum(albumId))
            }
            m = re.fullmatch("""/api/albums/(\d+)/tags""", p)
            if (m != null) {
                try {
                    val tags = body["tags"]
                    if (tags !is List<*>) {
                        throw ValueError("tags must be a list")
                    }
                    userdata.setAlbumTags(long(m.group(1)), tags.map { t -> str(t) })
                } catch (e: KeyError) {
                    return _404()
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
                return sendJson(database.getAlbum(long(m.group(1))))
            }
            if (p == "/api/like") {
                if (body["kind"] == "episode" && !podcasts.ready()) {
                    return _noPodcasts()
                }
                val liked = try {
                    userdata.setLike(str(body["kind"]), long(body.get("id", 0)), truthy(body["liked"]))
                } catch (e: KeyError) {
                    return _404()
                } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                    return sendJson(dictOf("error" to str(e)), 400)
                }
                return sendJson(dictOf("kind" to body["kind"], "id" to body["id"], "liked" to liked))
            }
            if (p == "/api/outbox") {
                return _outbox(body)
            }
            if (p == "/api/history/limit") {
                if (_outside()) {  // a smaller one takes listens away for good
                    return _onlyAtHome("the size of the history")
                }
                try {
                    return sendJson(history.setLimitMb(nearInt(body.get("mb", 0))))
                } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                    return sendJson(dictOf("error" to str(e)), 400)
                }
            }
            if (p == "/api/setup/finish") {
                val online = body["metadata_online"]
                return sendJson(setup.finish(online as? Boolean))
            }
            if (p in listOf("/api/libraries/add", "/api/libraries/remove")) {
                if (access.fromOutside(headers)) {
                    return _onlyAtHome()
                }
                try {
                    if (p.endsWith("/add")) {
                        libraries.add(str(body.get("path", "")))
                    } else {
                        libraries.remove(str(body.get("name", "")))
                    }
                } catch (e: libraries.FolderError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
                scanner.requestScan()
                return sendJson(dictOf("folders" to libraries.status(), "scan" to scanner.state()))
            }
            if (p == "/api/renderers/search") {
                renderers.requestSearch()
                return sendJson(_renderers(), 202)
            }
            if (p == "/api/settings/scan_check") {
                try {
                    scanner.setCheckMinutes(nearInt(body.get("minutes", -1)))
                } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                    return sendJson(dictOf("error" to str(e)), 400)
                }
                return sendJson(dictOf("scan" to scanner.state()))
            }
            if (p == "/api/settings/podcasts" && tell.there() && "on" !in body && body["news"] is Boolean) {  // not in Python
                tell.turnOn(body.flag("news"))
                return sendJson(podcasts.public())
            }
            if (p == "/api/settings/podcasts") {
                if (body["on"] !is Boolean) {
                    return sendJson(dictOf("error" to "on: true or false"), 400)
                }
                return sendJson(player.switchPodcasts(body.flag("on")))
            }
            if (p == "/api/settings/lyrics") {  // not in Python
                if (body["on"] !is Boolean) {
                    return sendJson(dictOf("error" to "on: true or false"), 400)
                }
                return sendJson(lyrics.turnOn(body.flag("on")))
            }
            if (p == "/api/settings/radio") {  // not in Python
                if (body["on"] !is Boolean) {
                    return sendJson(dictOf("error" to "on: true or false"), 400)
                }
                return sendJson(player.switchRadio(body.flag("on")))
            }
            if (p.startsWith("/api/radio/")) {  // not in Python
                return _radio(p, body)
            }
            if (p.startsWith("/api/jam/")) {
                return _jam(p, body)
            }
            if (p == "/api/settings/jam") {
                if (_outside()) {
                    return _onlyAtHome("a jam")
                }
                if (body["on"] !is Boolean) {
                    return sendJson(dictOf("error" to "on: true or false"), 400)
                }
                try {
                    return sendJson(jam.turnOn(body.flag("on")))
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 409)
                }
            }
            if (p == "/api/settings/small_stream") {
                if (body["on"] !is Boolean) {
                    return sendJson(dictOf("error" to "on: true or false"), 400)
                }
                streamed.turnOn(body.flag("on"))
                return sendJson(streamed.public())
            }
            if (p == "/api/order") {  // not in Python
                try {
                    return sendJson(orders.choose(body))
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
            }
            if (p == "/api/labels/hidden") {  // not in Python
                val id = body["id"]; val hide = body["hidden"]
                if (id !is String || hide !is Boolean) {
                    return sendJson(dictOf("error" to "id: a label of /api/labels, hidden: true or false"), 400)
                }
                return if (labels.hide(id, hide)) sendJson(labels.hidden()) else _404()
            }
            if (p == "/api/settings/theme") {
                try {
                    return sendJson(appearance.choose(body))
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
            }
            if (p == "/api/settings/queue_mode") {
                try {
                    player.setQueueMode(str(body.get("mode", "")), _zone().zoneUdn())
                    return sendJson(dictOf("queue_mode" to player.queueMode(), "queue_auto" to player.queueAuto()))
                } catch (e: ValueError) {
                    return sendJson(dictOf("error" to str(e)), 400)
                }
            }
            try {
                var udn = ""
                if (p == "/api/renderers/select") {
                    udn = str(body.get("udn", ""))
                    val now = if (udn.startsWith("browser:")) _zone() else _zoneOrNone()
                    return sendJson(player.choose(_client(), now, udn))
                }
                if (p == "/api/browser/bye") {
                    val client = str(body.get("client", ""))
                    val known = browser.CLIENT_RE.fullmatch(client) != null && _maySayBye(client)
                    val dev = if (known) renderers.get(browser.udnOf(client, _person())) else null
                    if (dev is browser.BrowserDevice) {
                        dev.bye(str(body.get("tab", "")))
                    }
                    return sendJson(dictOf("ok" to true))
                }
                if (p in listOf("/api/browser/sync", "/api/browser/select")) {
                    return sendJson(_browser(p.endsWith("/select"), body))
                }
                if (p in listOf("/api/renderers/max_volume", "/api/renderers/power", "/api/renderers/idle_sleep", "/api/renderers/levelling", "/api/renderers/meters")) {
                    udn = str(body.getValue("udn"))
                    if (udn.startsWith("browser:") && udn != browser.udnOf(_client() or { "-" })) {
                        return sendJson(dictOf("error" to "a browser's settings are its own"), 403)
                    }
                }
                if (p == "/api/renderers/max_volume") {
                    if (_outside()) {
                        return _onlyAtHome("a device's highest volume")
                    }
                    renderers.setMaxVolume(str(body.getValue("udn")), nearInt(body.getValue("max_volume")))
                    return sendJson(_renderers())
                }
                if (p == "/api/renderers/volume_again") {
                    capabilities.tryVolumeAgain(str(body.getValue("udn")))
                    return sendJson(_renderers())
                }
                if (p == "/api/renderers/power") {
                    player.setPower(str(body.getValue("udn")), truthy(body.getValue("on")))
                    return sendJson(_renderers())
                }
                m = re.fullmatch("/api/devicetest/(start|answer|stop|report|reported|later)", p)
                if (m != null) {
                    return _deviceTest(m.group(1)!!, body)
                }
                if (p == "/api/calibration/start") {
                    return sendJson(calibrate.start(_zone()))
                }
                m = re.fullmatch("/api/calibration/(tap|finish|save)", p)
                if (m != null) {
                    val pl = _zone(); val token = str(body.get("token", ""))
                    if (m.group(1) == "tap") {
                        return sendJson(calibrate.tap(pl, token, float(body.getValue("at"))))
                    }
                    if (m.group(1) == "finish") {
                        return sendJson(calibrate.finish(pl, token))
                    }
                    return sendJson(dictOf(*calibrate.save(pl, token).pairs, "renderers" to _renderers()))
                }
                if (p == "/api/renderers/idle_sleep") {
                    renderers.setIdleSleep(str(body.getValue("udn")), body.getValue("minutes"))
                    return sendJson(_renderers())
                }
                if (p == "/api/renderers/levelling") {
                    val on = truthy(body["on"])
                    levelling.setEnabled(udn, on)
                    val pl = player.existingZone(udn)
                    if (pl != null && !on) {
                        pl.lev.turnedOff()  // the listener's own volume back
                    }
                    if (on) {
                        loudness.wake()  // measure the library in the background
                    }
                    return sendJson(_renderers())
                }
                if (p == "/api/renderers/meters") {
                    val changes = listOf("delay_ms", "power_w", "sensitivity").filter { k -> k in body }.associateWith { k -> body[k] }
                    renderers.setMeterSettings(udn, *changes.pairs)
                    return sendJson(_renderers())
                }
                m = re.fullmatch("""/api/history/(\d+)/play""", p)
                if (m != null) {
                    return sendJson(_zone().playHistory(long(m.group(1)), truthy(body["resume"])))
                }
                if (p == "/api/player/play" && "station" in body && _outside()) {  // not in Python
                    return sendJson(dictOf("error" to "radio plays at home only"), 403)
                }
                if (p.startsWith("/api/player/")) {
                    val pl = _zone(); val command = p.cut(len("/api/player/"))
                    var told: Dict? = null
                    pl.times.client(command) {
                        // asked by another server for its pages: about our own music only, never passed on
                        told = if (pl.testing || !headers[otherserver.FROM].isNullOrEmpty()) null else pl.tellOther(command, body)
                        try {
                            told = if (told == null) _playerCommand(pl, command, body) else told
                        } catch (e: playlists.NotHere) {
                            return _404()
                        } catch (e: podcasts.NotHere) {
                            return _404()
                        } catch (e: radio.NotHere) {
                            return _404()
                        } catch (e: playlists.PlaylistError) {
                            throw UpnpError(str(e))
                        }
                    }
                    return sendJson(told)  // outside: a client that hung up does not make it "not done"
                }
            } catch (e: UpnpError) {
                val state = try {
                    _zone().state()
                } catch (e: player.NoPlace) {  // the reason alone: a state without a device would be taken for this browser's
                    dictOf()
                }
                return sendJson(dictOf(*state.pairs, "error" to str(e)), 409)  // after the state, which has an "error" of its own
            } catch (e: Exception) { if (e !is TypeError && e !is ValueError && e !is KeyError) throw e
                return sendJson(dictOf("error" to "bad request: ${s(e)}"), 400)
            }
            return _404()
        }

        // ── the device a request is about (server/player.py zones) ──

        open fun _query(key: String): String {
            return urllib.parse.parseQs(urllib.parse.urlparse(path).query).get(key, listOf(""))[0]
        }

        open fun _outbox(body: Dict): Any? {
            try {
                return sendJson(outbox.take(body, _onlyFor()))
            } catch (e: outbox.OutboxError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
        }

        open fun _doorState(): Dict {
            // server/door.py: it is made of this module

            val first = dictOf("on" to signin.isSwitchedOn(), "pin" to admins.locked(), "forbidden" to config.OUTSIDE_NEVER, "why" to signin.whyOff())
            if (!first.flag("pin")) {  // everybody at home may read this then: nobody's address, and nothing of Google's
                return first
            }
            val inside = dictOf(*signin.public().pairs, *invitation.public().pairs)
            invitation.markIdle(inside.list<Dict>("browsers") + inside.list<Dict>("devices"))
            return dictOf(
                *inside.pairs,
                *first.pairs,
                "open" to door.isOpen(),
                "port" to config.OUTSIDE_PORT,
                "home_port" to config.HTTP_PORT,
                "check" to _doorCheck(),
                "client" to hello.hasMet(),
            )
        }

        /** Where the address was seen to lead, for as long as it is this one and the port is open. */
        open fun _doorCheck(): Dict? {
            val found = outsidecheck.last.toMutableMap()
            return if (signin.isOn() && found["host"] == signin.host()) found else null
        }

        /** A device takes its invitation at home, by hashes, to redeem it outside later; or it asks whether this is its server (server/invitation.py). */
        open fun _ofADevice(p: String, body: Dict): Any? {
            if (_outside()) {
                return sendJson(dictOf("error" to "from outside, a device comes in by the address made for that"), 403)
            }
            var said: Dict
            var status: Int
            var more: Map<String, String>
            try {
                if (p.endsWith("/prove")) {
                    said = invitation.prove(body["device"], body["random"], body["at"], connection.getsockname(), clientAddress.first)
                } else {
                    val (given, k, name) = Triple(body["invitation"], body["key"], body["device"])
                    said = if ("code" in body) invitation.takeTyped(body["code"], given, k, name) else invitation.reserve(given, k, name)
                }
                status = 200; more = mapOf()
            } catch (e: invitation.Refused) {
                said = dictOf("error" to e.words, "why" to e.why, *e.more.pairs); status = e.status; more = mapOf("X-Wax-Why" to e.why)
            }
            return sendJson(said, status, headers = more)
        }

        /** The port for outside and who comes in there (server/signin.py): an admin's, at home only. */
        open fun _doorPost(p: String, body: Dict): Any? {
            if (_outside()) {
                return _onlyAtHome("who comes in from outside")
            }
            if (!admins.locked() && (p != "/api/outside/switch" || body["on"] == true)) {  // closing it always works
                return sendJson(dictOf("error" to signin.PIN_FIRST), 409)
            }
            try {
                if (p == "/api/outside/address") {
                    signin.setAddress(body["host"], but = { name -> access.ownDoor && access.openedBy(headers, name) })
                } else if (p == "/api/outside/client") {
                    signin.setClient(body["client_id"], body["client_secret"])
                } else if (p == "/api/outside/switch") {
                    val name = if (body["on"] == true) access.leftOut(headers, signin.host()) else ""
                    if (name.isNotEmpty()) {  // else this page is shut out by its own switch
                        if (name == signin.host()) {
                            throw signin.SetupError(
                                "$name still leads to the port for home: send it to port ${config.OUTSIDE_PORT}, and open this page by the server's IP address",
                            )
                        }
                        throw signin.SetupError(
                            "this page will not open by $name any more: add that name to ALLOWED_HOSTS, or open the page by the server's IP address",
                        )
                    }
                    signin.switch(body["on"] == true)
                } else if (p == "/api/outside/check") {
                    if (!signin.isOn()) {
                        throw signin.SetupError("turn it on first: then this server can see where the address leads")
                    }
                    outsidecheck.look(signin.host())
                } else if (p == "/api/outside/people") {
                    signin.putPerson(body["address"], body["profile"])
                } else if (p == "/api/outside/people/remove") {
                    signin.removePerson(body["address"])
                    invitation.leavePerson(body["address"])  // not when they are on the list still: "signed out" would not be true
                } else if (p == "/api/outside/browsers/remove" && body["all"] == true) {
                    try {  // in this order: whoever is signed in can let a device in until the last moment
                        signin.removeBrowsers()
                    } finally {
                        letin.end()
                        invitation.removeAll()
                    }
                } else if (p == "/api/outside/browsers/remove") {
                    try {
                        signin.removeBrowser(body["id"])
                    } finally {
                        letin.end(str(body["id"] or { "-" }))
                    }
                } else if (p == "/api/outside/idle/remove") {
                    invitation.removeIdle(body["ids"])
                } else if (p == "/api/outside/invite" && "take_back" in body) {
                    invitation.end(str(body["take_back"]) or { "-" })
                } else if (p == "/api/outside/invite") {
                    if (signin.isOn() && !door.isOpen()) {
                        throw signin.SetupError("the port for outside is not open: a device could not come in")
                    }
                    return sendJson(invitation.invite(body["profile"], headers), headers = mapOf("Cache-Control" to "no-store"))
                } else if (p == "/api/outside/device") {
                    if (body["remove_all"] == true) {
                        letin.end()
                        invitation.removeAll()
                    } else if (body["remove"] == true) {
                        invitation.remove(body["id"])
                    } else {
                        invitation.change(body["id"], body["profile"], body["name"], body["seen"] == true)
                    }
                } else {
                    return _404()
                }
            } catch (e: signin.SetupError) {
                return sendJson(dictOf("error" to str(e)), 400)
            } catch (e: outsidecheck.Busy) {
                return sendJson(dictOf("error" to str(e)), 400)
            } catch (e: OSError) {
                print("  outside: it could not be written down (${s(e)})")
                return sendJson(dictOf("error" to "it could not be written down: is the disk full, or the data folder away?"), 500)
            }
            door.follow()
            return sendJson(_doorState())
        }

        open fun _discogsState(): Dict {
            return dictOf(*discogs.state().pairs, "local" to !trash.throughTunnel(headers))
        }

        /** The Discogs token (server/discogs.py), from the LAN only. */
        open fun _discogsPost(p: String, body: Dict): Any? {
            if (trash.throughTunnel(headers)) {
                return sendJson(dictOf("error" to "the Discogs token can only be changed from the local network"), 403)
            }
            try {
                if (p == "/api/discogs/token") {
                    discogs.setToken(str(body.get("token", "")))
                    return sendJson(_discogsState())
                }
                if (p == "/api/discogs/forget") {
                    discogs.forgetToken()
                    return sendJson(_discogsState())
                }
            } catch (e: discogs.DiscogsError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            } catch (e: ValueError) {
                return sendJson(dictOf("error" to str(e)), 400)
            }
            return _404()
        }

        /** Albums the owner groups into one (server/albumsets.py). Nothing on disk changes: the owner's data only. */
        open fun _setsPost(p: String, body: Dict): Any? {
            val albumId: Any?
            try {
                if (p in listOf("/api/sets/refuse", "/api/sets/allow")) {
                    albumsets.refuse(str(body.get("place", "")), undo = p.endsWith("/allow"))
                    return sendJson(dictOf("ok" to true))
                }
                val m = re.fullmatch("/api/sets(?:/([0-9a-f]{32})(/ungroup|/restore)?)?", p)
                if (m == null) {
                    return _404()
                }
                if (m.group(2) == "/ungroup") {
                    return sendJson(dictOf("albums" to albumsets.ungroup(m.group(1)!!), "set" to m.group(1)))
                }
                albumId = if (!m.group(2).isNullOrEmpty()) albumsets.restore(m.group(1)!!) else albumsets.save(body, m.group(1) or { "" })
            } catch (e: albumsets.SetError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
            return sendJson(dictOf("album" to albumId))
        }

        open fun _playlistsPost(p: String, body: Dict): Any? {
            val m = re.fullmatch("/api/playlists(?:/(${playlists.ID_RE.pattern})/(${"|".join(playlists.CHANGES)}))?", p)
            if (m == null) {
                return _404()
            }
            try {
                return sendJson(if (!m.group(1).isNullOrEmpty()) playlists.change(m.group(1)!!, m.group(2)!!, body) else playlists.create(body))
            } catch (e: KeyError) {
                return _404()
            } catch (e: playlists.PlaylistError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
        }

        /** What whoever is at home does with a jam (server/jam.py). The code for guests is in the answers: never outside. */
        open fun _jam(p: String, body: Dict?): Any? {
            if (_outside()) {
                return _onlyAtHome("a jam")
            }
            try {
                if (!jam.ready()) {
                    throw jam.Refused("off")
                }
                val what = p.removePrefix("/api/jam").removePrefix("/")
                if (body == null) {
                    return sendJson(jam.state())
                }
                if (what == "start") {
                    return sendJson(jam.start(_zone(), body["name"] or { "" }))
                }
                if (what == "name") {
                    return sendJson(jam.rename(body["name"]))
                }
                if (what == "code") {
                    return sendJson(jam.newCode())
                }
                if (what == "close") {
                    return sendJson(jam.close())
                }
                if (what == "end") {
                    jam.end()
                    return sendJson(jam.state())
                }
                if (what == "skip" && body["on"] is Boolean) {
                    return sendJson(jam.letSkip(body.flag("on")))
                }
                if (what == "away" && body["guest"] is Number && body["guest"] !is Double) {
                    return sendJson(jam.sendAway(nearInt(body["guest"])))
                }
                throw jam.Refused("asked")
            } catch (e: jam.Refused) {
                return sendJson(dictOf("error" to e.words, "why" to e.why), e.status)
            }
        }

        open fun _noPodcasts(): Any? {
            return sendJson(dictOf("error" to "Podcasts are turned off (Settings > Experimental)"), 404)
        }

        open fun _podcastsGet(p: String): Any? {
            if (p == "/api/podcasts/tell" && tell.ready() && _asks() == null) {  // not in Python
                return try {
                    sendJson(tell.public())
                } catch (e: OSError) {
                    sendJson(dictOf("error" to "this server cannot tell right now: try again"), 503)
                }
            }
            val m = re.fullmatch("/api/podcasts(?:/(?:(liked|bookmarks)|(episodes/)?([0-9]{1,15})))?", p)
            if (m == null) {
                return _404()
            }
            if (!podcasts.ready()) {
                return _noPodcasts()
            }
            val asked = _query("start")
            val start = if (re.fullmatch("[0-9]{1,6}", asked) != null) int(asked) else 0
            try {
                val (list, one, n) = m.groups()
                if (list == "bookmarks") {
                    return sendJson(podcastmarks.all(start), tagged = true)
                }
                if (!list.isNullOrEmpty()) {
                    return sendJson(podcasts.liked(start), tagged = true)
                }
                if (n.isNullOrEmpty()) {
                    return sendJson(podcasts.listing(), tagged = true)
                }
                if (!one.isNullOrEmpty()) {
                    return sendJson(podcasts.episode(long(n)), tagged = true)
                }
                return sendJson(podcasts.get(long(n), start, _query("new") == "1", atDoor), tagged = true)
            } catch (e: podcasts.NotHere) {
                return _404()
            }
        }

        /** Not in Python. The device that asks for itself, at the port for outside ("": nobody that may); null: at home, where it is for the request's profile. */
        open fun _asks(): String? {
            return if (access.fromOutside(headers)) "" else null
        }

        /** Not in Python. Where a client can be told of a new episode while it is not open (server/tell.kt). */
        open fun _tell(p: String, body: Dict): Any? {
            if (!tell.ready()) {
                return _noPodcasts()
            }
            val asks = _asks()
            if (asks == "" || asks != null && p != "/api/podcasts/tell") {
                return sendJson(dictOf("error" to "this is only possible at home"), 403)
            }
            try {
                return sendJson(if (p == "/api/podcasts/tell") tell.say(body, asks) else tell.end())
            } catch (e: podcasts.PodcastError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            } catch (e: OSError) {
                return sendJson(dictOf("error" to "this server cannot tell right now: try again"), 503)
            }
        }

        /** Not in Python. Stations are added and changed at home, by an admin where there is a PIN (server/radio.kt). */
        open fun _radio(p: String, body: Dict): Any? {
            val m = re.fullmatch("/api/radio/(?:(look|add)|([0-9]{1,9})/(edit|remove))", p)
            if (m == null || !radio.ready()) {
                return _404()
            }
            if (_outside()) {
                return _onlyAtHome("a radio station")
            }
            val (what, n, change) = m.groups()
            try {
                return sendJson(
                    if (what == "look") radio.look(body["link"])
                    else if (what == "add") radio.add(body["found"], body["name"])
                    else if (change == "edit") radio.edit(long(n), body["name"], body["found"], body["image"])
                    else radio.remove(long(n)).also { player.stopStation(long(n)) },
                )
            } catch (e: radio.NotHere) {
                return _404()
            } catch (e: radio.RadioError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
        }

        open fun _podcastsPost(p: String, body: Dict): Any? {
            if (tell.there() && p in listOf("/api/podcasts/tell", "/api/podcasts/tell/end")) {
                return _tell(p, body)
            }
            if (p == "/api/podcasts/bookmark") {
                return _bookmark(body)
            }
            val m = re.fullmatch("/api/podcasts/(?:(look|add|check)|([0-9]{1,15})/(remove|restore)|episodes/([0-9]{1,15}))", p)
            if (m == null) {
                return _404()
            }
            if (!podcasts.ready()) {
                return _noPodcasts()
            }
            val (what, n, change, episode) = m.groups()
            try {
                if (what == "check") {
                    return sendJson(podcasts.check())
                }
                if (!what.isNullOrEmpty()) {
                    return sendJson(if (what == "look") podcasts.look(body["link"]) else podcasts.add(body["found"]))
                }
                if (!change.isNullOrEmpty()) {
                    return sendJson(if (change == "remove") podcasts.remove(long(n)) else podcasts.restore(long(n)))
                }
                return sendJson(podcasts.mark(long(episode), body["played"]))
            } catch (e: podcasts.NotHere) {
                return _404()
            } catch (e: podcasts.PodcastError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
        }

        open fun _bookmark(body: Dict): Any? {
            try {
                if (body["gone"] == true) {  // always works, also when podcasts are switched off
                    return sendJson(podcastmarks.takeAway(body["id"]))
                }
                if (!podcasts.ready()) {
                    return _noPodcasts()
                }
                return sendJson(podcastmarks.change(body))
            } catch (e: podcasts.NotHere) {
                return _404()
            } catch (e: podcasts.PodcastError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
        }

        /** The people who listen (server/profiles.py): one more, their order, another name or colour, one made by mistake taken away. */
        open fun _profilesPost(p: String, body: Dict): Any? {
            var made: String? = null
            try {
                val m = re.fullmatch("/api/profiles(?:/([a-z0-9]{1,64})(/remove)?)?", p)
                if (m == null) {
                    return _404()
                }
                if (m.group(1) == "order" && m.group(2).isNullOrEmpty()) {  // no id: those are "main" and hexadecimal
                    profiles.order(body["ids"])
                } else if (m.group(1).isNullOrEmpty()) {
                    made = profiles.add(body["name"], body["color"], body.get("admin", false))
                } else if (m.group(2).isNullOrEmpty()) {
                    profiles.change(m.group(1)!!, body)
                } else if (access.fromOutside(headers)) {
                    return _onlyAtHome()
                } else {
                    profiles.remove(m.group(1)!!)
                }
            } catch (e: profiles.ProfileError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
            return sendJson(dictOf(*profiles.answer().pairs, "admin" to admins.public(headers, _outside()), *(if (!made.isNullOrEmpty()) dictOf("made" to made) else dictOf()).pairs))
        }

        /** The admins' PIN (server/admins.py): typed on this device, forgotten here, set, changed or removed. */
        open fun _adminPost(p: String, body: Dict): Any? {
            var token = ""
            try {
                if (p == "/api/admin/unlock") {
                    token = admins.unlock(body["pin"], _outside())
                } else if (p == "/api/admin/lock") {
                    admins.forget(headers)
                } else if (access.fromOutside(headers)) {
                    return sendJson(dictOf("error" to "the PIN can only be changed from the local network"), 403)
                } else if (body["pin"] == "") {
                    admins.removePin(body["current"])
                } else {
                    token = admins.setPin(body["pin"], body["current"])
                }
            } catch (e: admins.AdminError) {
                return sendJson(dictOf("error" to str(e), "wait" to e.wait), e.status, headers = if (e.wait != 0) mapOf("Retry-After" to str(e.wait)) else null)
            }
            val may = !admins.locked() || (token.isNotEmpty() && profiles.isAdmin(profiles.current()))
            val state = admins.state(token.isNotEmpty(), may, _outside())
            if (truthy(body["token"])) {
                return sendJson(dictOf("admin" to state, "token" to token))
            }
            return sendJson(dictOf("admin" to state), headers = mapOf("Set-Cookie" to admins.cookie(token)))
        }

        open fun _backupState(): Dict {
            val atHome = !_outside()
            val (drive, driveError) = if (atHome) backup.listDrive() else Pair(listOf<Any?>(), "")
            val settings = backup.settings(); var status = backup.status()
            if (!atHome) {  // no folder, also not in an error's words
                settings["dir"] = ""
                status = status.filter { (k, _) -> k != "last_name" }.mapValues { (k, v) -> if (truthy(v) && k.endsWith("error")) "it failed: see it at home" else v }.toMutableMap()
            }
            return dictOf(
                "settings" to settings,
                "folder" to (if (atHome) str(backup.localDir()) else ""),
                "status" to status,
                "backups" to (if (atHome) backup.listLocal() else listOf<Any?>()),
                "drive" to dictOf(*gdrive.state(atHome).pairs, "backups" to drive, "error" to driveError),
                "keep_choices" to backup.KEEP_CHOICES.toMutableList(),
                "local" to atHome,
            )
        }

        open fun _updateState(): Dict {
            val s = updates.public()
            return dictOf(
                *s.pairs,
                "auto" to autoupdate.public(s, updates.latestAbout()),
                "local" to !trash.throughTunnel(headers),
                *(if (debugmcp.brought(s.dictOrNull("result"))) dictOf("by_debug" to true) else dictOf()).pairs,
            )
        }

        /** New versions (server/updates.py): the switch, Check now; an update and going back are LAN only. */
        open fun _updatePost(p: String, body: Dict): Any? {
            try {
                if (p == "/api/update/settings") {
                    updates.setSwitch(truthy(body["check"]))
                    return sendJson(_updateState())
                }
                if (p == "/api/update/check") {
                    if (truthy(body["opened"])) {
                        updates.settingsOpened()
                    } else {
                        updates.checkNow()
                    }
                    return sendJson(_updateState())
                }
                if (p in listOf("/api/update", "/api/update/back", "/api/update/auto", "/api/update/auto/not")) {
                    if (trash.throughTunnel(headers)) {
                        return sendJson(dictOf("error" to "updates can only be asked for from the local network"), 403)
                    }
                    if (p == "/api/update/auto") {
                        autoupdate.save(on = body["on"], at = body["time"])
                        return sendJson(_updateState())
                    }
                    if (p == "/api/update/auto/not") {
                        autoupdate.leave(str(body.get("version", "")))
                        return sendJson(_updateState())
                    }
                    val ask = if (p == "/api/update") updates::requestUpdate else updates::requestBack
                    ask(str(body.get("version", "")), str(body.get("confirm", "")))
                    return sendJson(_updateState())
                }
            } catch (e: updates.UpdateError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            }
            return _404()
        }

        /** Backups (server/backup.py): settings, now, restore; from the LAN only (they write folders, read the history). */
        open fun _backupPost(p: String, body: Dict): Any? {
            if (trash.throughTunnel(headers)) {
                return sendJson(dictOf("error" to "backups can only be changed from the local network"), 403)
            }
            try {
                if (p == "/api/backup/settings") {
                    val keys = listOf("local_on", "dir", "keep", "time", "include_library", "drive_on", "drive_keep")
                    backup.saveSettings(*keys.filter { k -> k in body }.associateWith { k -> body[k] }.pairs)
                    return sendJson(_backupState())
                }
                if (p == "/api/backup/now") {
                    backup.run("now")
                    return sendJson(_backupState())
                }
                if (p == "/api/backup/link") {
                    val name = backup.localFile(str(body.get("name", ""))).name
                    return sendJson(dictOf("link" to admins.link("/api/backup/download/${urllib.parse.quote(name)}")))
                }
                if (p == "/api/backup/restore") {
                    if (str(body.get("confirm", "")).strip() != backup.RESTORE_WORD) {
                        return sendJson(dictOf("error" to "type ${backup.RESTORE_WORD} to restore"), 400)
                    }
                    if (body["where"] == "drive") {
                        return sendJson(backup.restoreDrive(str(body.get("id", ""))))
                    }
                    return sendJson(backup.restore(backup.localFile(str(body.get("name", "")))))
                }
                if (p == "/api/backup/drive/client") {
                    gdrive.setClient(str(body.get("client_id", "")), str(body.get("client_secret", "")))
                    return sendJson(_backupState())
                }
                if (p == "/api/backup/drive/connect") {
                    gdrive.startConnect()
                    return sendJson(_backupState())
                }
                if (p == "/api/backup/drive/disconnect") {
                    gdrive.disconnect()
                    backup.saveSettings("drive_on" to false)
                    return sendJson(_backupState())
                }
            } catch (e: backup.BackupError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            } catch (e: gdrive.DriveError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                return sendJson(dictOf("error" to str(e)), 400)
            }
            return _404()
        }

        /** Removing duplicate copies (server/trash.py): moved to a trash folder, emptied on its own; LAN only. */
        open fun _libraryFiles(p: String, body: Dict): Any? {
            try {
                if (p in listOf("/api/library/remove/plan", "/api/library/remove")) {
                    val albumId = nearLong(body.get("album_id", 0)); val keepId = nearLong(body.get("keep_id", 0))
                    if (p.endsWith("/plan")) {
                        if (trash.throughTunnel(headers)) {
                            throw trash.RemoveError("files can only be removed from the local network", 403)
                        }
                        return sendJson(trash.public(trash.plan(albumId, keepId)))
                    }
                    return sendJson(trash.remove(albumId, keepId, str(body.get("confirm", "")), headers))
                }
                if (p in listOf("/api/library/remove/batch/plan", "/api/library/remove/batch")) {
                    val items = body["items"]
                    if (items !is List<*> || !items.all { i -> i is Map<*, *> }) {
                        throw trash.RemoveError("items: a list of {album_id, keep_id}", 400)
                    }
                    if (p.endsWith("/plan")) {
                        if (trash.throughTunnel(headers)) {
                            throw trash.RemoveError("files can only be removed from the local network", 403)
                        }
                        return sendJson(trash.summary(trash.planMany(items as List<Dict>)))
                    }
                    return sendJson(trash.removeMany(items as List<Dict>, str(body.get("confirm", "")), headers))
                }
                if (p == "/api/library/trash/empty") {
                    return sendJson(trash.empty(str(body.get("confirm", "")), headers))
                }
            } catch (e: trash.RemoveError) {
                return sendJson(dictOf("error" to str(e)), e.status)
            } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                return sendJson(dictOf("error" to "album_id and keep_id are numbers"), 400)
            }
            return _404()
        }

        open fun _profile(): String {
            return profiles.chosen((headers["X-Wax-Profile"] or { _query("profile") }).cut(0, 64))
        }

        open fun _client(): String {
            val client = headers["X-Wax-Client"] or { _query("client") }
            return if (browser.CLIENT_RE.fullmatch(client or { "" }) != null) client else ""
        }

        /** Who signed in; "" at home, where nobody does. */
        open fun _person(): String {
            return ""
        }

        /** The one profile that may be written for; "" at home: any. */
        open fun _onlyFor(): String {
            return ""
        }

        open fun _maySayBye(client: String): Boolean {
            return true
        }

        /** The player of this browser. None: there is no room for it. */
        open fun _place(client: String): player.Player? {
            return player.browserZone(browser.udnOf(client), _outside())
        }

        open fun _playHere(client: String, dev: browser.BrowserDevice): Dict {
            return player.choose(client, _zone(), dev.udn)
        }

        open fun _zone(): player.Player {
            return player.zoneFor(_client(), (headers["X-Wax-Zone"] or { _query("zone") }).cut(0, 200), _outside())
        }

        /** What plays, sent until the client hangs up (server/events.py). */
        open fun _events(): Any? {
            val outside = _outside()
            if (outside && !_eventsOutside.enter()) {
                return sendJson(dictOf("error" to "too many clients listen already"), 503)
            }
            try {
                _listen()
            } finally {
                if (outside) {
                    _eventsOutside.leave()
                }
            }
            return null
        }

        /** As _zone, but a browser without a place gets the player without a device: it can still see the devices and choose one. */
        open fun _zoneOrNone(): player.Player {
            try {
                return _zone()
            } catch (e: player.NoPlace) {
                return player.zone("")
            }
        }

        open fun _listen(): Any? {
            _zone()  // one without a place is told so, before the answer begins
            if (!events.enter()) {
                return sendJson(dictOf("error" to "too many clients listen already"), 503)
            }
            try {
                sendResponse(200)
                sendHeader("Content-Type", "text/event-stream; charset=utf-8")
                sendHeader("Cache-Control", "no-store")
                sendHeader("X-Accel-Buffering", "no")  // a proxy in front must not keep them
                endHeaders()
                if (command == "HEAD") {
                    return null
                }
                closeConnection = true
                connection.settimeout(20)  // a client that left without a word: its thread does not wait for it
                // the device is looked up each time: another may be chosen meanwhile
                events.stream(::_glance, { wfile.write(it) }, events.seconds(_query("every")).toDouble())
            } catch (e: OSError) {
                // gone
            } finally {
                events.leave()
            }
            return null
        }

        open fun _glance(): Dict {
            if (!atDoor && access.elsewhere(headers)) {  // since it began, outside has a port of its own
                throw player.NoPlace("closed")
            }
            return _zone().glance() or news.now()
        }

        open fun _renderers(): Dict {
            val client = _client()
            val own = if (client.isNotEmpty()) browser.udnOf(client) else ""
            val out = renderers.status(_zoneOrNone().zoneUdn(), own, player.queueMode(), player.queueAuto())
            val devices = out.list<Dict>("renderers").mapNotNull { r -> renderers.get(r.str("udn")) }.associateBy { d -> d.udn }
            val powers = player.powers(devices.values.toMutableList())
            capabilities.lookSoon(devices.values.toMutableList())
            val atHome = !access.fromOutside(headers) && admins.may(headers)  // a device is tested from there only, by an admin
            for (r in out.list<Dict>("renderers")) {
                val dev = devices[r.str("udn")]
                r["capabilities"] = if (dev != null) capabilities.of(dev) else dictOf()
                r["tested"] = devicetest.last(r.str("udn"))  // what a test here found
                r["certified"] = if (dev != null) certified.of(dev) else null  // its model (server/certified.py)
                r["ask_test"] = dev != null && !truthy(r["rooms"]) && atHome && certified.ask(dev)
                r["power"] = powers.get(r.str("udn"), "")
                val pl = player.existingZone(r.str("udn"))
                r["playing"] = pl != null && pl._busy()  // something would stop: the page asks before it puts the device to sleep
            }
            return out
        }

        /** Playing in this browser: the page's sync (what it plays, what it should play), or choosing it as the device. */
        open fun _browser(select: Boolean, body: Dict): Dict {
            val report = if (body["report"] is Map<*, *>) body.dict("report") else dictOf()
            val client = str(body.get("client", ""))
            if (browser.CLIENT_RE.fullmatch(client) == null) {
                throw ValueError("bad browser id")
            }
            val pl = _place(client)
            if (pl == null) {  // its player follows it (and gets back its queue after a restart)
                val full = "too many browsers are playing: close Wax Player in one of them, or choose another device"
                throw if (_outside()) player.NoPlace(full) else UpnpError(full)
            }
            val dev = browser.register(client, str(body.get("name", "")), str(body.get("kind", "")), _person())
            val tab = str(body.get("tab", "")).cut(0, 64)
            if (!select) {
                pl.goesOn(dev, tab, report)
            }
            val desired = dev.sync(tab, report, claim = select)
            if (select) {
                return _playHere(client, dev)
            }
            pl.follow()  // its device from now on, not at the player's next step: a Play may come right after this answer
            if (_outside() && streamed.ready()) {  // the page may ask for its lossless tracks compressed
                desired["compressed"] = true
            }
            return desired
        }

        open fun _testSound(p: String): Any? {
            val f = testsounds.served(p.cut(len("/devicetest/")))
            return if (f != null) _sendAudio(f) else _404()
        }

        open fun _deviceTest(cmd: String, body: Dict): Any? {
            if (access.fromOutside(headers)) {
                return sendJson(dictOf("error" to "a device can only be tested from the local network"), 403)
            }
            val udn = str(body.getValue("udn")); val token = str(body.get("token", ""))
            try {
                if (cmd == "start") {
                    return sendJson(devicetest.start(udn, str(body.get("step", ""))))
                }
                if (cmd == "answer") {
                    return sendJson(devicetest.answer(udn, token, str(body.getValue("ask")), str(body.getValue("value"))))
                }
                if (cmd == "report") {
                    return sendJson(devicereport.forPage(udn, str(body.get("firmware", ""))))
                }
                if (cmd == "later") {  // the picker's offer, closed for good for this device
                    certified.closeAsk(udn)
                    return sendJson(_renderers())
                }
                if (cmd == "reported") {
                    devicetest.reported(udn)
                    return sendJson(_renderers())
                }
                return sendJson(devicetest.stop(udn, token))
            } catch (e: UpnpError) {
                return sendJson(dictOf("error" to str(e)), 409)
            }
        }

        open fun _fromPlaylist(body: Dict, item: Any? = null): Pair<List<Long>, Int> {
            return playlists.toPlay(str(body["playlist"]), item)
        }

        open fun _playerCommand(pl: player.Player, cmd: String, body: Dict): Dict {
            if (pl.testing) {
                throw UpnpError("a device test is running: finish or stop it first")
            }
            if (cmd == "play" && "episode" in body) {
                val at = body["at"]
                if (at != null && !podcastmarks.isPlace(at)) {
                    throw ValueError("at")
                }
                return pl.playEpisode(body["episode"], body["from_start"] == true, if (at == null) null else float(at))
            }
            if (cmd == "play" && "station" in body) {  // not in Python
                return pl.playStation(nearLong(body["station"]))
            }
            if (cmd == "play") {
                val index = nearInt(body.get("index", 0))
                if ("playlist" in body) {
                    val item = body["item"]
                    val (ids, start) = _fromPlaylist(body, item)
                    return pl.playTracks(ids, if (item == null) null else start, body["shuffle"] == true)
                }
                if ("album_id" in body) {
                    val trackId = if ("track_id" in body) nearLong(body["track_id"]) else null
                    return pl.playAlbum(long(body["album_id"]), index, trackId)
                }
                val (ids, at, missing) = podcasts.toQueue(if ("track_ids" in body) iterated(body["track_ids"]) else listOf(), index)
                return _withMissing(pl.playTracks(ids, at), missing)
            }
            val simple = mapOf("pause" to { pl.pause() }, "resume" to { pl.resume() }, "stop" to { pl.stop() }, "next" to { pl.next() }, "previous" to { pl.previous() })
            if (cmd == "next" && truthy(body["skipped"])) {
                return pl.next(skipped = true)
            }
            if (cmd in simple) {
                return simple.getValue(cmd)()
            }
            if (cmd == "repeat") {
                return pl.setRepeat(str(body.get("mode", "")))
            }
            if (cmd == "shuffle") {
                return pl.setShuffle(truthy(body["on"]))
            }
            if (cmd == "incognito") {
                return pl.setIncognito(truthy(body["on"]))
            }
            if (cmd == "sleep") {
                return pl.setSleep(if (truthy(body["minutes"])) float(body["minutes"]) else null, str(body["after"] or { "" }))
            }
            if (cmd == "seek") {
                return pl.seek(float(body.get("position", 0)))
            }
            if (cmd == "jump") {
                return pl.jumpBy(player.jumpSeconds(body))
            }
            if (cmd == "volume") {
                return pl.setVolume(nearInt(body.get("volume", 0)))
            }
            if (cmd == "queue/add") {
                val where = if (body["where"] == "next") "next" else "end"
                if ("playlist" in body) {
                    return pl.add(_fromPlaylist(body).first, where)
                }
                if ("album_id" in body) {
                    return pl.addAlbum(long(body["album_id"]), where)
                }
                val (ids, _, missing) = podcasts.toQueue(if ("track_ids" in body) iterated(body["track_ids"]) else listOf())
                return _withMissing(pl.add(ids, where), missing)
            }
            if (cmd == "queue/remove") {
                return pl.remove(nearInt(body.get("pos", -1)), nearLong(body["entry"] or { 0 }))
            }
            if (cmd == "queue/move") {
                return pl.move(nearInt(body.getValue("pos")), nearInt(body.getValue("to")), nearLong(body["entry"] or { 0 }))
            }
            if (cmd == "queue/jump") {
                return pl.jump(nearInt(body.get("pos", -1)), nearLong(body["entry"] or { 0 }))
            }
            if (cmd == "queue/clear") {
                return pl.clearUpcoming()
            }
            throw ValueError("unknown command $cmd")
        }

        /** Cover of what the device plays from another source: fetched by the server, so the browser only ever talks
         * to wax-player (the URL comes from the device: a radio logo, a Spotify cover, or our own art). */
        open fun _deviceArt(): Any? {
            val url = player.nowArtUrl(_zone())
            var cached = _artCache.get(url)
            if (cached == null) {
                var ctype = ""
                var data = b("")
                try {
                    if (ssdp.isAtHome(url)) {
                        val (said, came) = device.picture(url, MAX_ART_BYTES)
                        ctype = said; data = came
                    } else if (!config.METADATA_ONLINE) {
                        return _404()
                    } else {
                        val (status, said, came) = outward.fetch(url, outward.COVER)
                        ctype = if (status == 200) said.get("Content-Type", "") else ""; data = came
                    }
                } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is http.client.HTTPException && e !is outward.Refused) throw e
                    return _404()
                }
                val kind = covers.pictureType(data).first
                if (!ctype.startsWith("image/") || kind.isEmpty() || len(data) > MAX_ART_BYTES) {
                    return _404()
                }
                cached = Pair(kind, data)
                _artCache.clear()  // only the current cover is kept
                _artCache[url] = cached
            }
            return _sendPicture(cached.first, cached.second, "private, max-age=3600")
        }

        /** A picture that came from elsewhere. */
        open fun _sendPicture(ctype: String, data: ByteArray, cache: String) {
            sendResponse(200)
            sendHeader("Content-Type", ctype)
            sendHeader("Content-Length", str(len(data)))
            sendHeader("Cache-Control", cache)
            sendHeader("Content-Security-Policy", "default-src 'none'; sandbox")
            endHeaders()
            if (command != "HEAD") {
                wfile.write(data)
            }
        }

        /** A picture of the owner's as the album's cover: the image is the body of the request. */
        open fun _coverUpload(albumId: Long): Any? {
            val n = try {
                nearLong(headers.get("Content-Length", "0"))
            } catch (e: Exception) { if (e !is TypeError && e !is ValueError) throw e
                0
            }
            if (n > covers.MAX_IMAGE_BYTES) {
                return sendJson(dictOf("error" to "the picture is too big: 15 MB at most"), 413)
            }
            try {
                covers.upload(albumId, headers.get("Content-Type", ""), if (n > 0) rfile.read(int(n)) else b(""))
            } catch (e: KeyError) {
                return _404()
            } catch (e: covers.CoverError) {
                return sendJson(dictOf("error" to str(e)), 400)
            }
            return sendJson(database.getAlbum(albumId))
        }

        /** Not in Python. A picture for a radio station, the body of the request: as all changes of stations, at home and an admin's. */
        open fun _stationImage(id: Long): Any? {
            if (!radio.ready()) {
                return _404()
            }
            if (_outside()) {
                return _onlyAtHome("a radio station")
            }
            if (!admins.may(headers)) {
                return _onlyAnAdmin()
            }
            val n = headers.get("Content-Length", "0").toLongOrNull() ?: 0
            if (n > covers.MAX_IMAGE_BYTES) {
                return sendJson(dictOf("error" to "the picture is too big: 15 MB at most"), 413)
            }
            try {
                return sendJson(radio.image(id, headers.get("Content-Type", ""), if (n > 0) rfile.read(int(n)) else b("")))
            } catch (e: radio.NotHere) {
                return _404()
            } catch (e: covers.CoverError) {
                return sendJson(dictOf("error" to str(e)), 400)
            }
        }

        /** A candidate cover thumbnail, fetched by the server from a known image host (the browser only talks to us). */
        open fun _coverImage(): Any? {
            val url = urllib.parse.parseQs(urllib.parse.urlparse(path).query).get("u", listOf(""))[0]
            val (ctype, data) = try {
                covers.fetchImage(url)
            } catch (e: covers.CoverError) {
                return _404()
            }
            sendResponse(200)
            sendHeader("Content-Type", ctype)
            sendHeader("Content-Length", str(len(data)))
            sendHeader("Cache-Control", "private, max-age=86400")
            sendHeader("Content-Security-Policy", "default-src 'none'; sandbox")
            endHeaders()
            if (command != "HEAD") {
                wfile.write(data)
            }
            return null
        }

        // ── media ─────────────────────────────────────────────────

        /** A music file, when not too many are on their way out of the house already. */
        open fun _shared(send: () -> Any?): Any? {
            if (!_outside()) {
                return send()
            }
            if (!_filesOutside.enter()) {
                return _empty(503)
            }
            try {
                return send()
            } finally {
                _filesOutside.leave()
            }
        }

        open fun _media(p: String): Any? {
            val began = time.monotonic()
            try {
                return _music(p)
            } finally {
                if (!atDoor) {
                    debugmcp.note(p.cut(7).partition(".").first, headers.get("Range", ""), _statusSent, time.monotonic() - began, clientAddress.first)
                }
            }
        }

        open fun _music(p: String): Any? {
            val m = re.fullmatch("""/media/([0-9]{1,18})(\.\w+)?""", p)
            if (m != null && podcasts.isOne(long(m.group(1)))) {
                return _episode(long(m.group(1)), mine = atDoor)
            }
            if (m != null && radio.isOne(long(m.group(1)))) {  // not in Python
                return _station(long(m.group(1)) - radio.NUMBERS)
            }
            val track = if (m != null) database.getTrack(long(m.group(1))) else null
            val f = if (!track.isNullOrEmpty()) libraries.resolve(track.str("path")) else null
            if (f == null) {
                return _404()
            }
            return _sendAudio(f, float(track!!["duration"] or { 0 }), trackId = long(track["id"]))
        }

        /** Not in Python. A radio station, passed on as long as it plays: at home, and only while a player was told to play it. No length, as it has no end. */
        open fun _station(id: Long): Any? {
            if (_outside() || !player.playsStation(id)) {
                return _404()
            }
            val listener: radiorelay.Listener
            val kind: String
            try {
                val on = radio.station(id)
                kind = on.str("kind")
                if (command == "HEAD") {
                    _stationHead(kind)
                    return null
                }
                listener = radiorelay.listen(id, on.str("address"), kind, on.int("kbps"))
            } catch (e: radio.NotHere) {
                return _404()
            } catch (e: radiorelay.Failed) {
                return _empty(503)
            }
            with_(listener) {
                var began = false
                while (player.playsStation(id)) {  // looked at anew also while the station is silent
                    val piece = listener.soon() ?: continue
                    if (piece.isEmpty()) {
                        break
                    }
                    if (!began) {
                        began = true
                        _stationHead(kind)
                    }
                    wfile.write(piece)
                }
                if (!began) {
                    return _empty(502)  // it never came: nothing was said yet
                }
            }
            return null
        }

        open fun _stationHead(kind: String) {
            closeConnection = true  // its end is the end of the line
            sendResponse(200)
            sendHeader("Content-Type", kind)
            sendHeader("Cache-Control", "no-store")
            sendHeader("Connection", "close")
            sendHeader("Accept-Ranges", "none")
            sendHeader("Content-Security-Policy", "default-src 'none'; sandbox")
            sendHeader("transferMode.dlna.org", "Streaming")
            endHeaders()
        }

        /** An episode of a podcast, passed on from its publisher (server/podcastrelay.py). No program ever makes something of it. */
        open fun _episode(number: Long, mine: Boolean): Any? {
            lateinit var f: podcastrelay.File
            var tag = ""; var status = 0; var start = 0L; var end = 0L
            var reader: podcastrelay.Reader? = null
            try {
                val address = podcasts.address(number, mine)
                for (anew in listOf(false, true)) {
                    f = podcastrelay.file(number, address, anew)
                    tag = "\"${f.version}\""
                    val wanted = headers["If-Match"]
                    val (status_, start_, end_) = _part(tag, f.size, wanted == null || files.names(wanted, tag)); status = status_; start = start_; end = end_
                    if (status !in listOf(200, 206) || command == "HEAD") {
                        return _episodeHead(f, tag, status, start, end)
                    }
                    try {
                        reader = podcastrelay.Reader(f, start, end, _outside())
                        if (!podcasts.ready()) {  // turned off meanwhile: end_all may not have seen this one
                            reader.close()
                            throw podcasts.NotHere()
                        }
                        break
                    } catch (e: podcastrelay.Changed) {
                        continue
                    }
                }
                if (reader == null) {
                    return _empty(502)
                }
            } catch (e: podcasts.NotHere) {
                return _404()
            } catch (e: podcastrelay.Failed) {
                return _empty(e.status)
            }
            with_(reader) {
                _episodeHead(f, tag, status, start, end)
                for (piece in reader.pieces()) {
                    wfile.write(piece)
                }
            }
            if (reader.at <= end) {
                closeConnection = true  // cut short, as a lost connection: the client asks for the rest
            }
            return null
        }

        open fun _episodeHead(f: podcastrelay.File, tag: String, status: Int, start: Long, end: Long) {
            sendResponse(status)
            sendHeader("ETag", tag)
            sendHeader("Cache-Control", "private, no-store")
            sendHeader("Accept-Ranges", "bytes")
            if (status != 304) {
                sendHeader("Content-Length", str(if (status in listOf(200, 206)) end - start + 1 else 0))
            }
            if (status == 206) {
                sendHeader("Content-Range", "bytes $start-$end/${f.size}")
            } else if (status == 416) {
                sendHeader("Content-Range", "bytes */${f.size}")
            }
            if (status in listOf(200, 206)) {
                sendHeader("Content-Type", f.kind)
                sendHeader("Content-Security-Policy", "default-src 'none'; sandbox")
                sendHeader("contentFeatures.dlna.org", didl.dlnaFeatures(byTime = false))
                sendHeader("transferMode.dlna.org", "Streaming")
            }
            endHeaders()
        }

        open fun _empty(status: Int) {
            sendResponse(status)
            sendHeader("Content-Length", "0")
            if (status == 503) {
                sendHeader("Retry-After", "5")
            }
            endHeaders()
        }

        /** What is answered to a request for a file of this version: the status, the first and the last byte. `same`: its If-Match names it. */
        open fun _part(tag: String, size: Long, same: Boolean): Triple<Int, Long, Long> {
            if (!same) {
                return Triple(412, 0, size - 1)
            }
            if (files.has(headers.get("If-None-Match", ""), tag)) {
                return Triple(304, 0, size - 1)
            }
            if (headers.get("If-Range", tag).strip() == tag) {
                val found = try {
                    files.part(headers.get("Range", ""), size)
                } catch (e: ValueError) {
                    return Triple(416, 0, size - 1)
                }
                if (found != null) {
                    return Triple(206, found.first, found.second)
                }
            }
            return Triple(200, 0, size - 1)
        }

        /** Asked while there is nothing to send. ConnectionError: they hung up, or are not signed in any more. */
        open fun _stillThere() {
            wfile.write(b(""))  // which looks whether they are (server/door.py)
            if (sys.platform == "win32") {  // Windows: it shows with the next bytes
                return
            }
            val look = select.poll()
            look.register(connection, select.POLLIN)
            if (look.poll(0).isNotEmpty() && connection.recv(1, socket.MSG_PEEK).isEmpty()) {
                throw ConnectionResetError("they hung up")
            }
        }

        /** A track made smaller while it plays (server/streamed.py). Its size is known before, so it is answered as a file. Kept by nobody on the way. */
        open fun _stream(p: String): Any? {
            val asked = re.fullmatch("""/api/files/([0-9]{1,18})(?:\.\w+)?""", p)
            if (asked != null && podcasts.isOne(long(asked.group(1)))) {
                return _empty(410)
            }

            fun said(status: Int, length: Long = 0, vararg more: Pair<String, String>) {
                sendResponse(status)
                sendHeader("Cache-Control", "private, no-store")
                if (status != 304) {
                    sendHeader("Content-Length", str(length))
                }
                for ((name, value) in more) {
                    sendHeader(name.replace("_", "-"), value)
                }
                endHeaders()
            }

            val m = re.fullmatch("""/api/files/([0-9]{1,18})(\.\w+)?""", p)
            val track = if (m != null) database.getTrack(long(m.group(1))) else null
            val f = if (!track.isNullOrEmpty()) libraries.resolve(track.str("path")) else null
            if (f == null) {
                return said(404)
            }
            val copy = try {
                streamed.Copy(track!!, f)
            } catch (e: FileNotFoundError) {
                return said(404)
            } catch (e: OSError) {
                return said(503, more = arrayOf("Retry_After" to "5"))
            } catch (e: streamed.No) {
                return said(410)
            }
            val tag = "\"${copy.version}\""; val wanted = headers["If-Match"]
            val (status, start, end) = _part(tag, copy.size, wanted == null || files.names(wanted, tag) || files.names(wanted, "\"${copy.of}\""))
            val about = mutableMapOf("ETag" to tag, "Accept_Ranges" to "bytes")
            if (status == 416) {
                about["Content_Range"] = "bytes */${copy.size}"
            }
            if (status !in listOf(200, 206)) {
                return said(status, more = about.toList().toTypedArray())
            }
            about["Content_Type"] = streamformat.KIND
            if (status == 206) {
                about["Content_Range"] = "bytes $start-$end/${copy.size}"
            }
            if (command == "HEAD") {  // nothing is made for it
                return said(status, end - start + 1, *about.toList().toTypedArray())
            }
            val reader = try {
                streamed.Reader(copy, _person(), _outside(), start, end)
            } catch (e: streamed.No) {
                return said(410)
            } catch (e: Exception) { if (e !is streamed.NotNow && e !is OSError) throw e
                return said(503, more = arrayOf("Retry_After" to "5"))
            }
            with_(reader) {
                if (reader.job != null) {
                    waveform.soon(f, track.num("duration"), _outside())  // whoever plays it asks for its outline too
                }
                said(status, end - start + 1, *about.toList().toTypedArray())
                for (piece in reader.pieces(::_stillThere)) {
                    wfile.write(piece)
                }
            }
            if (reader.at <= end) {
                closeConnection = true  // cut short, as a lost connection: the client asks for the rest
            }
            return null
        }

        /** A music file for a client, never two versions of it in one answer (server/files.py), or the smaller copy of it. */
        open fun _file(p: String, small: Boolean = false): Any? {
            val m = re.fullmatch("""/api/files/([0-9]{1,18})(\.\w+)?""", p)
            if (m != null && podcasts.isOne(long(m.group(1)))) {  // there is no smaller copy of one: 410, as for a track without
                return if (small) _empty(410) else _episode(long(m.group(1)), mine = true)
            }
            val track = if (m != null) database.getTrack(long(m.group(1))) else null
            var f = if (!track.isNullOrEmpty()) libraries.resolve(track.str("path")) else null
            if (f == null) {
                return _404()
            }
            var wanted = headers["If-Match"]
            var of = ""  // the file's own version, when a copy of it is sent
            val fh = try {
                if (small) {
                    val now = f.stat()
                    of = files.version(now.stSize, now.stMtime)
                    if (smaller.size(track!!.strOrNull("codec"), track.numOrNull("duration"), now.stSize) == 0L) {
                        return _empty(410)  // there is no copy: the client then asks for the file as it is. 404: the file is not there now
                    }
                    if (wanted != null && !files.names(wanted, "\"$of\"")) {
                        return _empty(412)  // before anything is made
                    }
                    if (command != "HEAD") {
                        waveform.soon(f, track.num("duration"), _outside())  // of the file itself, while its copy is made
                    }
                    f = smaller.get(f, of, track.intOrNull("sample_rate"), _outside(), _person())
                    if (f == null) {
                        return _empty(410)
                    }
                    wanted = null
                }
                f.open("rb")
            } catch (e: FileNotFoundError) {  // it went just now
                return _404()
            } catch (e: TimeoutError) {
                return _empty(503)
            } catch (e: OSError) {  // no room for a copy, or a disk that does not answer
                return _empty(500)
            }
            with_(fh) {
                val now = os.fstat(fh.fileno())  // of the file that is sent, also when another one takes its place meanwhile
                val size = now.stSize; val version = files.version(now.stSize, now.stMtime)
                val tag = "\"${if (of.isNotEmpty()) smaller.tag(of, size) else version}\""
                val (status, start, end) = _part(tag, size, wanted == null || files.names(wanted, tag))
                val sent = status in listOf(200, 206)
                var length = if (sent) end - start + 1 else 0L
                if (sent && of.isEmpty() && command != "HEAD") {
                    waveform.soon(f, track!!.num("duration"), _outside())  // whoever plays or keeps it asks for its outline too
                }
                sendResponse(status)
                sendHeader("ETag", tag)
                sendHeader("Cache-Control", "private, no-cache")
                sendHeader("Accept-Ranges", "bytes")
                if (status != 304) {
                    sendHeader("Content-Length", str(length))
                }
                if (status == 206) {
                    sendHeader("Content-Range", "bytes $start-$end/$size")
                } else if (status == 416) {
                    sendHeader("Content-Range", "bytes */$size")
                }
                if (sent) {
                    sendHeader("Content-Type", if (of.isNotEmpty()) "audio/mp4" else AUDIO_MIME.get(f.suffix.lower(), "application/octet-stream"))
                }
                endHeaders()
                if (command == "HEAD" || length == 0L) {
                    return null
                }
                fh.seek(start)
                while (length > 0) {
                    val chunk = fh.read(int(minOf(CHUNK.toLong(), length)))
                    val then = os.fstat(fh.fileno())  // written over while it is sent: what comes now is of another file
                    if (chunk.isEmpty() || (of.isEmpty() && files.version(then.stSize, then.stMtime) != version)) {  // a copy is never written over
                        closeConnection = true  // cut short, as a lost connection
                        return null
                    }
                    wfile.write(chunk)
                    length -= len(chunk)
                }
            }
            return null
        }

        /** A renderer's byte request just after a seek wax-player sent: from the frame of the time asked for when the
         * renderer's own pick lands elsewhere (server/seektime.py). Else the request as it is. Only for an open-ended GET
         * (bytes=N-): what a renderer sends to play from a seek; a HEAD, a bounded or a tail range is something else. */
        open fun _correctedStart(f: Path, trackId: Long, start: Long, duration: Double): Long {
            val target = if (trackId != 0L && start > 0) seektime.takeHint(trackId) else null
            if (target == null) {
                return start
            }
            val landing: Double?; val exact: Long; val at: Double
            try {
                landing = seektime.timeOfByte(f, start)
                if (landing == null || abs(landing - target) <= seektime.TOLERANCE_SECONDS) {
                    return start
                }
                val (exact_, at_) = seektime.byteAt(f, target, duration); exact = exact_; at = at_
            } catch (e: Exception) { if (e !is seektime.SeekError && e !is OSError && e !is ValueError) throw e
                return start
            }
            if (config.DEBUG_MEDIA) {
                print("  media seek corrected: bytes $start (${f(landing, ".1f")}s) -> $exact (${f(at, ".1f")}s) for ${f(target, ".1f")}s", flush = true)
            }
            return exact
        }

        /** An audio file for a renderer or a page: Range, DLNA headers (a time seek too), HEAD. */
        open fun _sendAudio(f: Path, duration: Double = 0.0, trackId: Long = 0) {
            val size = f.stat().stSize
            var start = 0L; var end = size - 1
            var partial = false
            var timeSeek = ""
            if (config.DEBUG_MEDIA) {
                print(
                    "  media $command $path Range=${headers.get("Range", "-")}" +
                    " TimeSeekRange=${headers.get("TimeSeekRange.dlna.org", "-")}" +
                    " features=${headers.get("getcontentFeatures.dlna.org", "-")} agent=${headers.get("User-Agent", "-").cut(0, 60)}",
                    flush = true,
                )
            }
            val tm = if (config.DLNA_TIME_SEEK) _NPT.search(headers.get("TimeSeekRange.dlna.org", "")) else null
            if (tm != null) {  // a seek by time: the file's own bytes from the frame that holds that time (server/seektime.py)
                val at: Double
                try {
                    val (start_, at_) = seektime.byteAt(f, _nptSeconds(tm.group(1)!!), duration); start = start_; at = at_
                } catch (e: Exception) { if (e !is seektime.SeekError && e !is ValueError && e !is OSError) throw e
                    print("  time seek failed (${f.suffix}): ${s(if (e is OSError) e.strerror else e)}")  // not what plays
                    sendResponse(416)
                    endHeaders()
                    return
                }
                if (start >= size) {
                    sendResponse(416)
                    endHeaders()
                    return
                }
                val total = if (duration != 0.0) f(duration, ".3f") else "*"
                timeSeek = "npt=${f(at, ".3f")}-$total/$total bytes=$start-$end/$size"
                if (config.DEBUG_MEDIA) {
                    print("  media time seek -> $timeSeek", flush = true)
                }
            }
            val rng = if (tm != null) "" else headers.get("Range", "")
            val rm = re.fullmatch("""bytes=(\d*)-(\d*)""", rng.strip())
            if (rm != null && (!rm.group(1).isNullOrEmpty() || !rm.group(2).isNullOrEmpty())) {
                val (first, last) = rm.groups().map { it!!.toLongOrNull() ?: Long.MAX_VALUE }  // "", or more digits than a Long has
                if (!rm.group(1).isNullOrEmpty()) {
                    start = first
                    end = if (!rm.group(2).isNullOrEmpty()) minOf(last, size - 1) else size - 1
                } else {  // suffix range: last N bytes
                    start = maxOf(0, size - last)
                }
                if (start > end || start >= size) {
                    sendResponse(416)
                    sendHeader("Content-Range", "bytes */$size")
                    endHeaders()
                    return
                }
                partial = true
                if (command == "GET" && !rm.group(1).isNullOrEmpty() && rm.group(2).isNullOrEmpty()) {
                    start = _correctedStart(f, trackId, start, duration)
                }
            }
            val length = end - start + 1
            sendResponse(if (partial) 206 else 200)
            sendHeader("Content-Type", AUDIO_MIME.get(f.suffix.lower(), "application/octet-stream"))
            sendHeader("Content-Length", str(length))
            sendHeader("Accept-Ranges", "bytes")
            if (partial) {
                sendHeader("Content-Range", "bytes $start-$end/$size")
            }
            if (timeSeek.isNotEmpty()) {
                sendHeader("TimeSeekRange.dlna.org", timeSeek)
            }
            sendHeader("contentFeatures.dlna.org", didl.dlnaFeatures(byTime = f.suffix.lower() != ".m4a"))
            sendHeader("transferMode.dlna.org", "Streaming")
            endHeaders()
            if (command == "HEAD") {
                return
            }
            try {
                with_(f.open("rb")) { fh ->
                    fh.seek(start)
                    var remaining = length
                    while (remaining > 0) {
                        val chunk = fh.read(int(minOf(CHUNK.toLong(), remaining)))
                        if (chunk.isEmpty()) {
                            break
                        }
                        wfile.write(chunk)
                        remaining -= len(chunk)
                    }
                }
            } catch (e: Exception) { if (e !is BrokenPipeError && e !is ConnectionResetError) throw e
                // renderers drop connections when they seek or skip
            }
        }
    }
}
