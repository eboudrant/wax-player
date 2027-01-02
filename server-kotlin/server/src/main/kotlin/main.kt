package server

import base.*
import server.handler.Handler
import server.handler.Server
import server.upnp.*
import server.upnp.ssdp

/**
 * wax-player: self-hosted music library and UPnP player
 * Entry point. Run with: python3 server.py [--music DIR] [--data DIR] [--port N] [--offline]
 * Options are a shortcut for the environment variables of the same settings (see README); they win over data/.env.
 * On first launch, the web UI opens a setup wizard (music folder, device, online album info). */
object server {
    val NEEDS = listOf(21)  // as the build says (Java 21 or newer). A Java that is older still does not load these classes, and says so itself

    /** A Java that is older than that would stop at the first class it does not know. */
    fun _rightPython() {
        if (sys.javaVersionInfo[0] >= NEEDS[0]) {
            return
        }
        val (need, have) = listOf(NEEDS, sys.javaVersionInfo.cut(0, 3)).map { v -> ".".join(v.map { str(it) }) }
        print("\n  Wax Player needs Java %s or later, and this is Java %s (%s)." % Triple(need, have, sys.executable), file = sys.stderr)
        print("    macOS:  brew install openjdk", file = sys.stderr)
        print("    others: https://adoptium.net/\n", file = sys.stderr)
        sys.exit(1)
    }

    fun parseArgs(argv: List<String>? = null): argparse.Namespace {
        val p = argparse.ArgumentParser(prog = "wax-player", description = "Self-hosted music library and UPnP/DLNA player.")
        p.addArgument("--music", metavar = "DIR", help = "music folder to scan (MUSIC_DIR); more folders can be added in Settings")
        p.addArgument("--data", metavar = "DIR", help = "where the library, your tags, likes and plays are kept (DATA_DIR, default ./data)")
        p.addArgument("--port", metavar = "N", type = { int(it) }, help = "web UI and media port (HTTP_PORT, default 8780)")
        p.addArgument("--offline", action = "store_true", help = "never look up album info and covers online (METADATA_ONLINE=0)")
        p.addArgument("--version", action = "store_true", help = "print the version and exit")
        return p.parseArgs(argv)
    }

    /** Options become environment variables before the server package reads its configuration. */
    fun applyArgs(args: argparse.Namespace) {
        if (truthy(args["music"])) {
            os.environ["MUSIC_DIR"] = os.path.abspath(os.path.expanduser(args.str("music")))
        }
        if (truthy(args["data"])) {
            os.environ["DATA_DIR"] = os.path.abspath(os.path.expanduser(args.str("data")))
        }
        if (truthy(args["port"])) {
            os.environ["HTTP_PORT"] = str(args["port"])
        }
        if (truthy(args["offline"])) {
            os.environ["METADATA_ONLINE"] = "0"
        }
    }

    /** This machine's address on the home network, '' when there is none. */
    fun lanIp(): String {
        val ip = ssdp.lanIps()[0]
        return if (ip.startsWith("127.")) "" else ip
    }

    fun _stop(signum: Int, frame: Any?): Any? {
        throw KeyboardInterrupt()
    }

    /** macOS lets a program that it starts by itself have 256 files and connections open: a wall of covers can need more. */
    fun _moreFiles() {
        try {
            // not on Windows

            val (now, most) = resource.getrlimit(resource.RLIMIT_NOFILE)
            if (now < 1024) {
                resource.setrlimit(resource.RLIMIT_NOFILE, Pair(if (most == resource.RLIM_INFINITY) 1024L else minOf(1024L, most), most))
            }
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e  // Python also: ImportError, which cannot be here
            // as it was
        }
    }

    /** What the parts of the server tell: Python shows nothing below a warning by itself. */
    fun _sayInTheLog() {
        val log = logging.getLogger("wax-player")
        if (log.handlers.isEmpty()) {
            val to = logging.StreamHandler(sys.stdout)
            to.setFormatter(logging.Formatter("  %(message)s"))
            log.addHandler(to)
        }
        log.setLevel(logging.INFO)
        log.propagate = false
    }

    fun main(argv: List<String>? = null) {
        _rightPython()
        val args = parseArgs(argv)
        applyArgs(args)

        if (!truthy(args["version"])) {
            signal.signal(signal.SIGTERM, ::_stop)  // a container's first process is not ended by it otherwise
            datafolder.wait()  // config, the first of these, makes folders there
            serverlog.start(datafolder.place())  // what is said from here on can be saved from the page
            signal.signal(signal.SIGTERM, signal.SIG_DFL)
        }

        if (truthy(args["version"])) {
            print("wax-player ${s(config.VERSION)}")
            return
        }
        val missing = listOf(Pair("ffprobe", config.FFPROBE), Pair("ffmpeg", config.FFMPEG)).filter { (name, path) -> shutil.which(path) == null }.map { (name, path) -> name }
        if (truthy(missing)) {
            print("\n  Wax Player needs ${" and ".join(missing)} (part of FFmpeg) to read your music files.")
            print("    macOS:          brew install ffmpeg")
            print("    Debian, Ubuntu: sudo apt install ffmpeg")
            print("    Windows:        winget install ffmpeg\n")
            sys.exit(1)
        }

        _moreFiles()
        _sayInTheLog()
        start.data()
        start.begin()
        val httpd: Server
        try {
            httpd = Server(Pair("0.0.0.0", config.HTTP_PORT), ::Handler)
        } catch (e: OSError) {
            print("\n  cannot listen on port ${s(config.HTTP_PORT)}: ${s(e.strerror)}. Try another one with --port.\n")
            memory.end()
            sys.exit(1)
        }
        val ip = lanIp()
        print("\n  Wax Player ${s(config.VERSION)} is running")
        val folders = libraries.roots().map { r -> r.display }.joinToString(", ")
        print("    library: ${if (!setup.needed()) folders else "not set up yet, open the web UI"}")
        print("    data:    ${s(config.DATA_DIR)}")
        print("    web UI:  http://localhost:${s(config.HTTP_PORT)}" + (if (ip.isNotEmpty()) "  (on your network: http://${s(ip)}:${s(config.HTTP_PORT)})" else ""))
        print()
        signal.signal(signal.SIGTERM, ::_stop)  // Docker's and launchd's stop: at once, not killed after 10 s
        door.start()  // the port for outside, when it is wanted
        bonjour.start()  // clients on the same network list this server
        launch.ready()  // in the image: the launcher may have this version on trial
        try {
            httpd.serveForever()
        } catch (e: KeyboardInterrupt) {
            suppress<KeyboardInterrupt> {  // asked to stop twice: at once, then
                start.end()
            }
            door.stop()
            bonjour.stop()
            print("\n  stopped")
        }
    }
}

fun main(args: Array<String>) = sys.main(args) { server.main() }
