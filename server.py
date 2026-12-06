#!/usr/bin/env python3
"""
wax-player: self-hosted music library and UPnP player
Entry point. Run with: python3 server.py
"""

import http.server

from server import config, database, metadata, player, renderers, scanner
from server.handler import Handler


def main():
    database.connect()
    metadata.start_background()
    scanner.start_background()
    renderers.start()
    player.get()
    httpd = http.server.ThreadingHTTPServer(("0.0.0.0", config.HTTP_PORT), Handler)
    httpd.daemon_threads = True
    print(f"\n  wax-player {config.VERSION} is running")
    print(f"    library: {config.MUSIC_DIR}")
    print(f"    data:    {config.DATA_DIR}")
    print(f"    web UI:  http://localhost:{config.HTTP_PORT}\n")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n  stopped")


if __name__ == "__main__":
    main()
