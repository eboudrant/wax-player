package server

import base.*

/** Before the server starts: can it write in its data folder? A NAS often says no at first, and a traceback once a second helps nobody. So it
 * says in the log which folder, which user and what to press, once, and waits: when it may write there, it starts by itself.
 * It changes no permission itself, and is asked before server/config.py is read, which makes folders. */
object datafolder {
    val IMAGE_USER = 999  // docker-entrypoint.sh: when root owns the folder and nobody is named
    var AGAIN = 30.0  // seconds between two looks
    val ROOM = 65_536  // bytes: the start itself writes about as much
    val ROOM_ANEW = 4_000_000  // when the databases are made, or did not open
    val TEST = ".write-test"
    val FULL = listOf(errno.ENOSPC, errno.EDQUOT)
    val SETTINGS = ".env"  // to be read, never written
    val DATABASES = listOf("library.db", "user.db")  // without these there is no start
    val LIBRARY = DATABASES.map { name -> listOf("", "-wal", "-shm").map { end -> name + end }.toList() }[0]
    val OWNERS = DATABASES.map { name -> listOf("", "-wal", "-shm").map { end -> name + end }.toList() }[1]
    // without one of these it starts, and something of it does not work: tests/test_datafolder.py finds a name that is missing here
    var OTHERS = listOf("art", "backups", "calibration", "devicetest", "episode", "episode-meters", "log", "meters", "queues", "smaller", "waveform")
    init {
        OTHERS += (
            LIBRARY + listOf(
            "settings.json",
            "admin.json",
            "debug-mcp.key",
            "debug-mcp-update.key",
            "discogs.json",
            "google-drive.json",
            "google-signin.json",
            "signed-in.json",
            "devices.json",
            "episode-news.json",  // not in Python (server/tell.kt)
            "memory.txt",  // not in Python (server/memory.kt)
            "update-check.json"))
    }

    fun place(): Path {
        return if ("DATA_DIR" in os.environ) Path(os.environ["DATA_DIR"]!!) else Path(__file__).parent.parent / "data"
    }

    /** Why nothing can be written in the folder, tried with a small file that is taken away again. None: it can. */
    fun refused(folder: Path, room: Int = ROOM): OSError? {
        val test = folder / TEST
        try {
            folder.mkdir(parents = true, existOk = true)
            try {
                with_(test.open("wb")) { f ->
                    f.write(ByteArray(room))
                }
            } finally {
                suppress<OSError> {  // it may write there and take nothing away: that will do
                    test.unlink(missingOk = true)
                }
            }
        } catch (e: OSError) {
            return e
        }
        return null
    }

    fun _is(ask: () -> Boolean): Boolean {
        try {
            return ask()
        } catch (e: OSError) {  // it may not even look: Python 3.12 and 3.13 say so
            return true
        }
    }

    /** Those that are there and may not be read, or changed. */
    fun _shut(folder: Path, names: List<String>, write: Boolean = true): List<String> {
        val there = names.filter { n -> _is { (folder / n).exists() } }.map { n -> folder / n }
        return there.filter { f -> !os.access(f, os.R_OK or (if (write) os.W_OK else 0) or (if (_is { f.isDir() }) os.X_OK else 0)) }.map { f -> f.name }
    }

    fun _inAContainer(): Boolean {
        return "WAX_LAUNCHER_FD" in os.environ || Path("/.dockerenv").exists()
    }

    fun _user(): String {
        return if (os.name == "posix") "user ${s(os.getuid())}, group ${s(os.getgid())}" else "the user that started it"
    }

    fun _whatToDo(folder: Path): List<String> {
        if (!_inAContainer()) {
            return listOf("Give that user the right to read and write in ${s(folder)} and in all that is in it.")
        }
        if (os.name == "posix" && os.getuid() == IMAGE_USER) {
            return listOf(
                "$IMAGE_USER is none of your users. Find the numbers of your own user: `id <name>` over SSH says them (uid and gid).",
                "Then write them in the environment list of the project's file, and build and start the project again:",
                "  - PUID=<uid>",
                "  - PGID=<gid>",
                "On a Synology they are often 1026 and 100, but another person's NAS user can have them: the data folder is given to that user.",
            )
        }
        return listOf(
            "The folder on your NAS or computer is the one before \":${s(folder)}\" in the file of the project. On a Synology:",
            "1. Control Panel > Shared Folder: select the shared folder that it is in, often \"docker\". Edit > Permissions: tick Read/Write on your",
            "   own user's row, also when its group has it already. Save.",
            "2. If that is not enough, File Station: right-click the data folder, Properties > Permission. Your own user needs Read & Write there, with",
            "   \"Apply to this folder, sub-folders and files\" ticked.",
            "Elsewhere: give that user the right to read and write there. Do not delete the folder: your likes and history are in it.",
        )
    }

    /** Whether to start, and what to say in the log. `opened`: False when the databases did not open for want of room. */
    fun look(folder: Path, opened: Boolean = true): Pair<Boolean, List<String>> {
        val there = DATABASES.all { n -> _is { (folder / n).exists() } }
        val no = refused(folder, if (there && opened) ROOM else ROOM_ANEW)
        if (no != null) {
            if (no.errno in FULL) {  // with data it may still play what there is, as it always did
                return Pair(there && opened, listOf("The disk with the data folder is full: ${s(folder)}", "Make some room there."))
            }
            if (no.errno in listOf(errno.EACCES, errno.EPERM)) {
                return Pair(false, _told("write in its data folder", folder))
            }
            return Pair(false, listOf("Wax Player cannot write in its data folder: ${s(folder)}", "The system says: ${s(no.strerror or { traceback.typeName(no) })}."))
        }
        var shut = _shut(folder, (listOf(SETTINGS) + LIBRARY), write = false)
        if (shut.isNotEmpty()) {
            return Pair(false, _told("read ${", ".join(shut)} in its data folder", folder))
        }
        shut = _shut(folder, OWNERS)
        if (shut.isNotEmpty()) {
            return Pair(false, _told("change ${", ".join(shut)} in its data folder", folder))
        }
        shut = _shut(folder, OTHERS)
        if (shut.isNotEmpty()) {
            return Pair(true, _told("write in ${", ".join(shut)}, in its data folder", folder))
        }
        return Pair(true, listOf())
    }

    fun _told(what: String, folder: Path): List<String> {
        return (listOf("Wax Player may not $what: ${s(folder)}", "It runs as ${_user()}.") + _whatToDo(folder))
    }

    fun _say(lines: List<String>) {
        print("\n" + lines.map { line -> "  $line" }.joinToString("\n") + "\n", flush = true)
    }

    /** Comes back when the server can start. Each trouble is said once, not at each look. */
    fun wait(folder: Path? = null, opened: Boolean = true, sleep: (Double) -> Unit = { time.sleep(it) }) {
        var folder = folder
        folder = folder or { place() }
        var said: List<String> = listOf()
        try {
            while (true) {
                val (start, lines) = look(folder, opened)
                if (lines.isNotEmpty() && lines != said) {
                    val more = if (start) listOf() else listOf("Nothing was changed. Wax Player looks again every ${f(AGAIN, ".0f")} seconds, and starts by itself then.")
                    _say((lines + more))
                }
                if (start) {
                    if (said.isNotEmpty()) {
                        print("  The data folder is all right now: Wax Player starts", flush = true)
                    }
                    return
                }
                said = lines
                sleep(AGAIN)
            }
        } catch (e: KeyboardInterrupt) {
            print("\n  stopped", flush = true)
            sys.exit(1)
        }
    }
}
