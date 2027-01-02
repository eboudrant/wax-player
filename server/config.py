"""
wax-player: configuration
Paths and settings from environment variables (same pattern as More'Wax: data/.env, then defaults).
"""

import os
import shutil
from pathlib import Path

from server import datafolder

BASE_DIR = Path(__file__).parent.parent
STATIC_DIR = BASE_DIR / "static"
DATA_DIR = datafolder.place()


_from_env_file: list[str] = []  # the names that data/.env gave, not the real environment


def _load_env_file(path: Path):
    """Load a .env file into os.environ (never overrides the real environment)."""
    if not path.exists():
        return
    for line in path.read_text().splitlines():
        line = line.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, _, value = line.partition("=")
        key = key.strip()
        if key not in os.environ:
            os.environ[key] = value.strip().strip('"').strip("'")
            _from_env_file.append(key)


def forget_env_file() -> None:
    """Before this process starts again (backup._restart): its environment stays, and what data/.env said until now would count over what it says then."""
    for key in _from_env_file:
        os.environ.pop(key, None)
    _from_env_file.clear()


DATA_DIR.mkdir(parents=True, exist_ok=True)
_load_env_file(DATA_DIR / ".env")

# Music share, mounted read-only (/volume1/music:/music:ro in the NAS compose file)
MUSIC_DIR = Path(os.environ.get("MUSIC_DIR", "/music"))
# How the music folder is shown in the UI: in Docker the share is mounted at /music, while the owner knows it as
# e.g. /volume1/music (set MUSIC_DIR_DISPLAY in the compose file)
MUSIC_DIR_DISPLAY = os.environ.get("MUSIC_DIR_DISPLAY") or str(MUSIC_DIR)
ART_DIR = DATA_DIR / "art"
DB_FILE = DATA_DIR / "library.db"  # cache of the music files: safe to delete, a scan rebuilds it
USER_DB_FILE = DATA_DIR / "user.db"  # the owner's tags, likes and plays: back this one up
# where backups go unless Settings says otherwise (server/backup.py); on a NAS another share mounted in Docker
BACKUP_DIR = Path(os.environ["BACKUP_DIR"]).expanduser() if os.environ.get("BACKUP_DIR") else DATA_DIR / "backups"
ART_DIR.mkdir(exist_ok=True)

# Release version (set by the Docker build), or "dev" when run from a checkout
VERSION = os.environ.get("WAX_VERSION") or "dev"

# While working on the page: Tailwind's script makes its style, so a new name shows at once (docs/development.md)
STYLE_SCRIPT = os.environ.get("STYLE_SCRIPT", "").strip().lower() in ("1", "true", "yes", "on")

HTTP_PORT = int(os.environ.get("HTTP_PORT", 8780))
# A second port for outside, where everybody signs in (server/door.py): Settings > Wax Everywhere opens it
_outside = os.environ.get("OUTSIDE", "").strip().lower()
OUTSIDE_ASKED = _outside in ("1", "true", "yes", "on")  # what opened the port before Settings > Wax Everywhere did: read once, signin.carry_over
OUTSIDE_NEVER = bool(_outside) and not OUTSIDE_ASKED  # OUTSIDE=0, or a word that is no yes: that port never opens, whatever the switch says
_port = os.environ.get("OUTSIDE_PORT", "").strip()
OUTSIDE_PORT = int(_port) if _port.isdecimal() and 0 < int(_port[:9]) < 65536 else 8782  # a slip here never keeps home from starting

# ffprobe/ffmpeg read tags, durations and cover art (no Python audio libraries, like More'Wax's image path)
FFPROBE = os.environ.get("FFPROBE") or shutil.which("ffprobe") or "ffprobe"
FFMPEG = os.environ.get("FFMPEG") or shutil.which("ffmpeg") or "ffmpeg"

# Parallel ffprobe calls during a scan (I/O bound over SMB/NFS, cheap on the NAS disk)
SCAN_WORKERS = int(os.environ.get("SCAN_WORKERS", 8))
# Rescan the share periodically (minutes, 0 = only at startup and on demand)
SCAN_INTERVAL_MIN = int(os.environ.get("SCAN_INTERVAL_MIN", 60))
# Look for new music between scans (minutes, 0 = off): only the folders' dates, then the files of a folder that changed,
# each one once its copy is done (Settings > Folders and scans changes it; 0, 1, 5, 15 or 60)
SCAN_CHECK_MIN = int(os.environ.get("SCAN_CHECK_MIN", 5))
# Album editorial from MusicBrainz + Wikipedia after each scan (album titles and artists are sent to those services)
METADATA_ONLINE = os.environ.get("METADATA_ONLINE", "1").lower() not in ("0", "false", "no", "off")


def stays_offline(use: str) -> str:
    """Why something cannot be had, and what to do: for a person. `use`: "To use podcasts"."""
    how = "set METADATA_ONLINE=1 in its project file" if Path("/.dockerenv").exists() else "start it without --offline, and without METADATA_ONLINE=0"
    return f"This server is set to stay offline. {use}, {how}."


METADATA_LANG = os.environ.get("METADATA_LANG", "en")  # Wikipedia language, English as the fallback

# Renderers: only devices whose manufacturer/model/name contains this are listed ("" = every MediaRenderer, the default)
RENDERER_FILTER = os.environ.get("RENDERER_FILTER", "")
# Addresses of Cambridge StreamMagic players to ask directly (comma separated), where discovery is blocked. Other players have to answer discovery
RENDERER_HOSTS = os.environ.get("RENDERER_HOSTS", "")
# Host the renderer uses to fetch media and art (default: this machine's LAN IP towards the renderer)
PUBLIC_HOST = os.environ.get("PUBLIC_HOST", "")
# Say on the local network where this server is, for clients to list it (server/bonjour.py)
BONJOUR = os.environ.get("BONJOUR", "1").lower() not in ("0", "false", "no", "off")
# Names of your own that lead to wax-player over plain http (comma separated): server/access.py
ALLOWED_HOSTS = os.environ.get("ALLOWED_HOSTS", "")

# Waveform seek bar: outline of the playing track, computed with ffmpeg on first play and cached in data/waveform
WAVEFORM = os.environ.get("WAVEFORM", "1").lower() not in ("0", "false", "no", "off")
# Seeking by time (DLNA TimeSeekRange, OP=11): a renderer asks for a time and gets the file's bytes from that frame.
# Off: byte seeking only (OP=01), as before, for a renderer that would misbehave.
DLNA_TIME_SEEK = os.environ.get("DLNA_TIME_SEEK", "1").lower() not in ("0", "false", "no", "off")
# Log every media request a renderer makes (Range, TimeSeekRange, user agent): to see how a device seeks.
DEBUG_MEDIA = os.environ.get("DEBUG_MEDIA", "").lower() in ("1", "true", "yes", "on")
# An AI agent with the key may look inside, to find a fault: server/debugmcp.py
_debug = os.environ.get("DEBUG_MCP", "").strip().lower()
DEBUG_MCP_UPDATE = _debug == "update"  # ... and with another key install the latest release
DEBUG_MCP = DEBUG_MCP_UPDATE or _debug in ("1", "true", "yes", "on")

AUDIO_EXTENSIONS = {".flac", ".mp3", ".wav", ".aif", ".aiff", ".m4a"}  # an .m4a only with a sound that is played: media.kinds
# music that is not read: a scan counts these, so that the page can say why an album is not there (server/scanner.py)
OTHER_AUDIO = frozenset(".m4b .m4p .aac .alac .ogg .oga .opus .wma .dsf .dff .ape .wv .mpc .tta .tak .aifc .mp2 .mka .caf".split())
IMAGE_EXTENSIONS = {".jpg", ".jpeg", ".png"}
# Synology and macOS housekeeping folders
SKIP_DIRS = {"#recycle", "@eaDir", "#snapshot", ".AppleDouble", ".Trashes", ".Spotlight-V100", ".fseventsd"}
ART_SIZES = (300, 800)
