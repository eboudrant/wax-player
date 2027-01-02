package server

import base.*

/**
 * wax-player: configuration
 * Paths and settings from environment variables (same pattern as More'Wax: data/.env, then defaults). */
object config {
    val BASE_DIR = Path(__file__).parent.parent
    var STATIC_DIR = BASE_DIR / "static"
    var DATA_DIR = datafolder.place()

    val _fromEnvFile: MutableList<String> = mutableListOf()  // the names that data/.env gave, not the real environment

    /** Load a .env file into os.environ (never overrides the real environment). */
    fun _loadEnvFile(path: Path) {
        if (!path.exists()) {
            return
        }
        for (line in path.readText().splitlines()) {
            var line = line.strip()
            if (line.isEmpty() || line.startsWith("#") || "=" !in line) {
                continue
            }
            var (key, _, value) = line.partition("=")
            key = key.strip()
            if (key !in os.environ) {
                os.environ[key] = value.strip().strip("\"").strip("'")
                _fromEnvFile.add(key)
            }
        }
    }

    /** Before this process starts again (backup._restart): its environment stays, and what data/.env said until now would count over what it says then. */
    fun forgetEnvFile() {
        for (key in _fromEnvFile) {
            os.environ.pop(key, null)
        }
        _fromEnvFile.clear()
    }

    init {
        DATA_DIR.mkdir(parents = true, existOk = true)
    }
    init {
        _loadEnvFile(DATA_DIR / ".env")
    }

    // Music share, mounted read-only (/volume1/music:/music:ro in the NAS compose file)
    var MUSIC_DIR = Path(os.environ.get("MUSIC_DIR", "/music"))
    // How the music folder is shown in the UI: in Docker the share is mounted at /music, while the owner knows it as
    // e.g. /volume1/music (set MUSIC_DIR_DISPLAY in the compose file)
    var MUSIC_DIR_DISPLAY = os.environ.get("MUSIC_DIR_DISPLAY") or { str(MUSIC_DIR) }
    var ART_DIR = DATA_DIR / "art"
    var DB_FILE = DATA_DIR / "library.db"  // cache of the music files: safe to delete, a scan rebuilds it
    var USER_DB_FILE = DATA_DIR / "user.db"  // the owner's tags, likes and plays: back this one up
    // where backups go unless Settings says otherwise (server/backup.py); on a NAS another share mounted in Docker
    var BACKUP_DIR = if (!os.environ.get("BACKUP_DIR").isNullOrEmpty()) Path(os.environ["BACKUP_DIR"]!!).expanduser() else DATA_DIR / "backups"
    init {
        ART_DIR.mkdir(existOk = true)
    }

    // Release version (set by the Docker build), or "dev" when run from a checkout
    var VERSION = os.environ.get("WAX_VERSION") or { "dev" }

    // While working on the page: Tailwind's script makes its style, so a new name shows at once (docs/development.md)
    var STYLE_SCRIPT = os.environ.get("STYLE_SCRIPT", "").strip().lower() in listOf("1", "true", "yes", "on")

    var HTTP_PORT = int(os.environ.get("HTTP_PORT", 8780))
    // A second port for outside, where everybody signs in (server/door.py): Settings > Wax Everywhere opens it
    val _outside = os.environ.get("OUTSIDE", "").strip().lower()
    var OUTSIDE_ASKED = _outside in listOf("1", "true", "yes", "on")  // what opened the port before Settings > Wax Everywhere did: read once, signin.carry_over
    var OUTSIDE_NEVER = _outside.isNotEmpty() && !OUTSIDE_ASKED  // OUTSIDE=0, or a word that is no yes: that port never opens, whatever the switch says
    val _port = os.environ.get("OUTSIDE_PORT", "").strip()
    var OUTSIDE_PORT = if (truthy(_port.isdecimal()) && 0 < int(_port.cut(0, 9)) && int(_port.cut(0, 9)) < 65536) int(_port) else 8782  // a slip here never keeps home from starting

    // ffprobe/ffmpeg read tags, durations and cover art (no Python audio libraries, like More'Wax's image path)
    var FFPROBE = os.environ.get("FFPROBE") or { shutil.which("ffprobe") or { "ffprobe" } }
    var FFMPEG = os.environ.get("FFMPEG") or { shutil.which("ffmpeg") or { "ffmpeg" } }

    // Parallel ffprobe calls during a scan (I/O bound over SMB/NFS, cheap on the NAS disk)
    var SCAN_WORKERS = int(os.environ.get("SCAN_WORKERS", 8))
    // Rescan the share periodically (minutes, 0 = only at startup and on demand)
    val SCAN_INTERVAL_MIN = int(os.environ.get("SCAN_INTERVAL_MIN", 60))
    // Look for new music between scans (minutes, 0 = off): only the folders' dates, then the files of a folder that changed,
    // each one once its copy is done (Settings > Folders and scans changes it; 0, 1, 5, 15 or 60)
    val SCAN_CHECK_MIN = int(os.environ.get("SCAN_CHECK_MIN", 5))
    // Album editorial from MusicBrainz + Wikipedia after each scan (album titles and artists are sent to those services)
    @Volatile
    var METADATA_ONLINE = os.environ.get("METADATA_ONLINE", "1").lower() !in listOf("0", "false", "no", "off")

    /** Why something cannot be had, and what to do: for a person. `use`: "To use podcasts". */
    fun staysOffline(use: String): String {
        val how = if (Path("/.dockerenv").exists()) "set METADATA_ONLINE=1 in its project file" else "start it without --offline, and without METADATA_ONLINE=0"
        return "This server is set to stay offline. $use, $how."
    }

    var METADATA_LANG = os.environ.get("METADATA_LANG", "en")  // Wikipedia language, English as the fallback

    // Renderers: only devices whose manufacturer/model/name contains this are listed ("" = every MediaRenderer, the default)
    var RENDERER_FILTER = os.environ.get("RENDERER_FILTER", "")
    // Addresses of Cambridge StreamMagic players to ask directly (comma separated), where discovery is blocked. Other players have to answer discovery
    var RENDERER_HOSTS = os.environ.get("RENDERER_HOSTS", "")
    // Host the renderer uses to fetch media and art (default: this machine's LAN IP towards the renderer)
    var PUBLIC_HOST = os.environ.get("PUBLIC_HOST", "")
    // Say on the local network where this server is, for clients to list it (server/bonjour.py)
    var BONJOUR = os.environ.get("BONJOUR", "1").lower() !in listOf("0", "false", "no", "off")
    // Names of your own that lead to wax-player over plain http (comma separated): server/access.py
    var ALLOWED_HOSTS = os.environ.get("ALLOWED_HOSTS", "")

    // Waveform seek bar: outline of the playing track, computed with ffmpeg on first play and cached in data/waveform
    var WAVEFORM = os.environ.get("WAVEFORM", "1").lower() !in listOf("0", "false", "no", "off")
    // Seeking by time (DLNA TimeSeekRange, OP=11): a renderer asks for a time and gets the file's bytes from that frame.
    // Off: byte seeking only (OP=01), as before, for a renderer that would misbehave.
    var DLNA_TIME_SEEK = os.environ.get("DLNA_TIME_SEEK", "1").lower() !in listOf("0", "false", "no", "off")
    // Log every media request a renderer makes (Range, TimeSeekRange, user agent): to see how a device seeks.
    var DEBUG_MEDIA = os.environ.get("DEBUG_MEDIA", "").lower() in listOf("1", "true", "yes", "on")
    // An AI agent with the key may look inside, to find a fault: server/debugmcp.py
    val _debug = os.environ.get("DEBUG_MCP", "").strip().lower()
    var DEBUG_MCP_UPDATE = _debug == "update"  // ... and with another key install the latest release
    var DEBUG_MCP = DEBUG_MCP_UPDATE || _debug in listOf("1", "true", "yes", "on")

    var AUDIO_EXTENSIONS = mutableSetOf(".flac", ".mp3", ".wav", ".aif", ".aiff", ".m4a")  // an .m4a only with a sound that is played: media.kinds
    // music that is not read: a scan counts these, so that the page can say why an album is not there (server/scanner.py)
    var OTHER_AUDIO = ".m4b .m4p .aac .alac .ogg .oga .opus .wma .dsf .dff .ape .wv .mpc .tta .tak .aifc .mp2 .mka .caf".split().toSet()
    val IMAGE_EXTENSIONS = mutableSetOf(".jpg", ".jpeg", ".png")
    // Synology and macOS housekeeping folders
    val SKIP_DIRS = mutableSetOf("#recycle", "@eaDir", "#snapshot", ".AppleDouble", ".Trashes", ".Spotlight-V100", ".fseventsd")
    val ART_SIZES = listOf(300, 800)
}
