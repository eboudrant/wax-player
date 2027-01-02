package server

import base.*
import server.handler.Handler
import server.handler.Server
import server.handler.lastAnswers

/** The server's start, in parts: its data, what runs by itself, and who listens.
 *
 * server.py does all of it: it is a program of its own, with a port, signals and ffmpeg. Another Python program can run the server inside itself:
 *     start.data(own=False)          the databases, ready
 *     start.begin(["podcasts"])      what is to run by itself, of PARTS; all of it when nothing is named
 *     start.answer(line)             one request, on one end of socket.socketpair() for example: no port is opened
 *     start.end()                    at the end: places are kept
 * It sets DATA_DIR and the other settings in os.environ before it imports anything of the server. What this Python does not have (ssl, resource)
 * or may not do (start ffmpeg) is missing then, and the rest goes on. For https by other means see outward.lines_by, for sound and pictures media.by:
 * both are said before start.data. Of the page's files only static/wax-design/themes is needed. */
object start {
    fun _open(own: Boolean) {
        try {
            database.connect()
        } catch (e: sqlite3.OperationalError) {
            if (!own || datafolder.refused(config.DATA_DIR, datafolder.ROOM_ANEW) == null) {
                throw e
            }
            datafolder.wait(config.DATA_DIR, opened = false)  // the disk is so full that not even what is there opens
            database.connect()
        }
    }

    /** `own`: this process is the server's, so it may wait for its folder, and start again after a restore. */
    fun data(own: Boolean = true) {
        backup.mayRestart = own
        if (!own && shutil.which(config.FFMPEG) == null) {
            episodewave.can = false  // an episode would be fetched whole for its outline, and then nothing could read it
            config.WAVEFORM = config.WAVEFORM && media.given()
        }
        if (media.kinds().isEmpty()) {  // a decoder that plays neither sound that an M4A holds
            config.AUDIO_EXTENSIONS = (config.AUDIO_EXTENSIONS - ".m4a").toMutableSet()
            config.OTHER_AUDIO = config.OTHER_AUDIO or setOf(".m4a")
        }
        config.OUTSIDE_NEVER = config.OUTSIDE_NEVER || !own  // the port for outside is a server's: never inside another program
        backup.atStart()  // a restore asked for before the restart: its files in place before anything opens them
        backup.beforeNewVersion()  // the data as the last version left it, before this one opens it
        appearance.atStart()  // before the databases are made: is there data already?
        _open(own)
        setup.applySaved()
    }

    fun _podcasts() {
        episodewave.clean()
        podcasts.startBackground()
        tell.startBackground()  // not in Python, and asleep
    }

    fun _devices() {
        renderers.keepSettingsCopy()
        renderers.start()
    }

    // in this order
    val PARTS: MutableMap<String, () -> Any?> = mutableMapOf(
        "debug" to { debugmcp.start() },   // only with DEBUG_MCP in the container's settings
        "backup" to { backup.startBackground() },
        "memory" to { memory.startBackground() },   // not in Python: how much it uses, for the page
        "copies" to { streamed.tidyUp() },   // what the last run left
        "page" to { pagefiles.start() },
        "smaller" to { smaller.start() },
        "metadata" to { metadata.startBackground() },
        "labels" to { labels.startBackground() },   // the label each album came out on first
        "discogs" to { discogs.startBackground() },   // links MusicBrainz does not have, once there is a token
        "loudness" to { loudness.startBackground(levelling::anyEnabled) },   // while volume levelling is on for a device
        "scanner" to { scanner.startBackground() },
        "updates" to { updates.startBackground() },   // GitHub's latest release, once a day (never offline, or with the switch off)
        "autoupdate" to { autoupdate.startBackground() },   // and installed at night, when the owner turned that on
        "podcasts" to { _podcasts() },   // new episodes, once an hour or so (never offline), and what somebody left is tidied up
        "devices" to { _devices() },
        "player" to { player.start() },
        "episodeahead" to { episodeahead.startBackground() },  // the waveform of new ones, before they are played
    )

    fun begin(only: Iterable<String>? = null) {
        val wanted = (only ?: PARTS.keys).toMutableSet()
        val unknown = wanted - PARTS.keys
        if (unknown.isNotEmpty()) {
            throw ValueError("no part of the server: ${", ".join(unknown.sorted())}")
        }
        for ((name, run) in PARTS) {
            if (name in wanted) {
                run()
            }
        }
    }

    /** What a connection asks of its server, for one that came by no port. */
    class _NoPort : Server(
            Pair("127.0.0.1", 0), ::Handler, bindAndActivate = false) {
        init {
            socket_.close()
        }
    }

    /** Answers what is asked on `line` and closes it, in the caller's thread: a line and a thread for each request. Who holds the other end is at home. */
    fun answer(line: socket.socket) {
        _NoPort().processRequestThread(line, Pair("127.0.0.1", 0))
    }

    fun end() {
        memory.end()  // first: a second stop cuts the rest short
        lastAnswers(1.0)
        player.keepPlaces()
        episodeahead.stop()
    }
}
