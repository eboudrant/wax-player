#!/usr/bin/env python3
"""
wax-player: self-hosted music library and UPnP player
Entry point. Run with: python3 server.py [--music DIR] [--data DIR] [--port N] [--offline]
Options are a shortcut for the environment variables of the same settings (see README); they win over data/.env.
On first launch, the web UI opens a setup wizard (music folder, device, online album info).
"""

import argparse
import contextlib
import logging
import os
import shutil
import signal
import sys

NEEDS = (3, 12)  # as pyproject.toml says. This file itself is to be read by an older one too, or nobody is told


def _right_python() -> None:
    """A Mac's own python3 is years older than that, and would stop at the first line it does not know."""
    if sys.version_info >= NEEDS:
        return
    need, have = (".".join(map(str, v)) for v in (NEEDS, sys.version_info[:3]))
    print("\n  Wax Player needs Python %s or later, and this is Python %s (%s)." % (need, have, sys.executable), file=sys.stderr)
    print("    macOS:  brew install python", file=sys.stderr)
    print("    others: https://www.python.org/downloads/\n", file=sys.stderr)
    sys.exit(1)


def parse_args(argv=None) -> argparse.Namespace:
    p = argparse.ArgumentParser(prog="wax-player", description="Self-hosted music library and UPnP/DLNA player.")
    p.add_argument("--music", metavar="DIR", help="music folder to scan (MUSIC_DIR); more folders can be added in Settings")
    p.add_argument("--data", metavar="DIR", help="where the library, your tags, likes and plays are kept (DATA_DIR, default ./data)")
    p.add_argument("--port", metavar="N", type=int, help="web UI and media port (HTTP_PORT, default 8780)")
    p.add_argument("--offline", action="store_true", help="never look up album info and covers online (METADATA_ONLINE=0)")
    p.add_argument("--version", action="store_true", help="print the version and exit")
    return p.parse_args(argv)


def apply_args(args: argparse.Namespace) -> None:
    """Options become environment variables before the server package reads its configuration."""
    if args.music:
        os.environ["MUSIC_DIR"] = os.path.abspath(os.path.expanduser(args.music))
    if args.data:
        os.environ["DATA_DIR"] = os.path.abspath(os.path.expanduser(args.data))
    if args.port:
        os.environ["HTTP_PORT"] = str(args.port)
    if args.offline:
        os.environ["METADATA_ONLINE"] = "0"


def lan_ip() -> str:
    """This machine's address on the home network, '' when there is none."""
    from server.upnp import ssdp

    ip = ssdp.lan_ips()[0]
    return "" if ip.startswith("127.") else ip


def _stop(signum, frame):
    raise KeyboardInterrupt


def _more_files() -> None:
    """macOS lets a program that it starts by itself have 256 files and connections open: a wall of covers can need more."""
    try:
        import resource  # not on Windows

        now, most = resource.getrlimit(resource.RLIMIT_NOFILE)
        if now < 1024:
            resource.setrlimit(resource.RLIMIT_NOFILE, (1024 if most == resource.RLIM_INFINITY else min(1024, most), most))
    except (ImportError, OSError, ValueError):
        pass  # as it was


def _say_in_the_log() -> None:
    """What the parts of the server tell: Python shows nothing below a warning by itself."""
    log = logging.getLogger("wax-player")
    if not log.handlers:
        to = logging.StreamHandler(sys.stdout)
        to.setFormatter(logging.Formatter("  %(message)s"))
        log.addHandler(to)
    log.setLevel(logging.INFO)
    log.propagate = False


def main(argv=None):
    _right_python()
    args = parse_args(argv)
    apply_args(args)
    from server import datafolder, serverlog

    if not args.version:
        signal.signal(signal.SIGTERM, _stop)  # a container's first process is not ended by it otherwise
        datafolder.wait()  # config, the first of these, makes folders there
        serverlog.start(datafolder.place())  # what is said from here on can be saved from the page
        signal.signal(signal.SIGTERM, signal.SIG_DFL)

    from server import bonjour, config, door, launch, libraries, setup, start
    from server.handler import Handler, Server

    if args.version:
        print(f"wax-player {config.VERSION}")
        return
    missing = [name for name, path in (("ffprobe", config.FFPROBE), ("ffmpeg", config.FFMPEG)) if not shutil.which(path)]
    if missing:
        print(f"\n  Wax Player needs {' and '.join(missing)} (part of FFmpeg) to read your music files.")
        print("    macOS:          brew install ffmpeg")
        print("    Debian, Ubuntu: sudo apt install ffmpeg")
        print("    Windows:        winget install ffmpeg\n")
        sys.exit(1)

    _more_files()
    _say_in_the_log()
    start.data()
    start.begin()
    try:
        httpd = Server(("0.0.0.0", config.HTTP_PORT), Handler)
    except OSError as e:
        print(f"\n  cannot listen on port {config.HTTP_PORT}: {e.strerror}. Try another one with --port.\n")
        sys.exit(1)
    ip = lan_ip()
    print(f"\n  Wax Player {config.VERSION} is running")
    folders = ", ".join(r.display for r in libraries.roots())
    print(f"    library: {folders if not setup.needed() else 'not set up yet, open the web UI'}")
    print(f"    data:    {config.DATA_DIR}")
    print(f"    web UI:  http://localhost:{config.HTTP_PORT}" + (f"  (on your network: http://{ip}:{config.HTTP_PORT})" if ip else ""))
    print()
    signal.signal(signal.SIGTERM, _stop)  # Docker's and launchd's stop: at once, not killed after 10 s
    door.start()  # the port for outside, when it is wanted
    bonjour.start()  # clients on the same network list this server
    launch.ready()  # in the image: the launcher may have this version on trial
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        with contextlib.suppress(KeyboardInterrupt):  # asked to stop twice: at once, then
            start.end()
        door.stop()
        bonjour.stop()
        print("\n  stopped")


if __name__ == "__main__":
    main()
