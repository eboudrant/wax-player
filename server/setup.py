"""
wax-player: first-run setup
The web UI shows a short wizard while the library is empty and setup was never finished: pick the music folder(s),
pick the device to play on, and choose whether album info and covers are looked up online. Choices go to
data/settings.json (folders and device through their own endpoints); the environment still wins when it sets a value.
"""

from __future__ import annotations

import os

from server import config, database, libraries, metadata, renderers, scanner


def apply_saved() -> None:
    """At startup: the wizard's online choice, unless METADATA_ONLINE is set in the environment (or data/.env)."""
    saved = renderers.load_settings().get("metadata_online")
    if isinstance(saved, bool) and "METADATA_ONLINE" not in os.environ:
        config.METADATA_ONLINE = saved


def needed() -> bool:
    if renderers.load_settings().get("setup_done"):
        return False
    return database.query("SELECT COUNT(*) AS n FROM tracks")[0]["n"] == 0


def state() -> dict:
    return {
        "needed": needed(),
        "folders": libraries.status(),
        "metadata_online": config.METADATA_ONLINE,
        "metadata_online_locked": "METADATA_ONLINE" in os.environ,  # set by the environment: the wizard cannot change it
        "version": config.VERSION,
    }


def finish(metadata_online: bool | None = None) -> dict:
    changes: dict = {"setup_done": True}
    if isinstance(metadata_online, bool) and "METADATA_ONLINE" not in os.environ:
        changes["metadata_online"] = metadata_online
        config.METADATA_ONLINE = metadata_online
    renderers.save_settings(**changes)
    scanner.request_scan()  # the album info pass follows the scan
    if config.METADATA_ONLINE:
        metadata.request_pass()
    return state()
