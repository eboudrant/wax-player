package server

import base.*

/**
 * wax-player: first-run setup
 * The web UI shows a short wizard while the library is empty and setup was never finished: pick the music folder(s),
 * pick the device to play on, and choose whether album info and covers are looked up online. Choices go to
 * data/settings.json (folders and device through their own endpoints); the environment still wins when it sets a value. */
object setup {
    /** At startup: the wizard's online choice, unless METADATA_ONLINE is set in the environment (or data/.env). */
    fun applySaved() {
        val saved = renderers.loadSettings()["metadata_online"]
        if ((saved is Boolean) && "METADATA_ONLINE" !in os.environ) {
            config.METADATA_ONLINE = saved
        }
    }

    fun needed(): Boolean {
        if (truthy(renderers.loadSettings()["setup_done"])) {
            return false
        }
        return eq(database.query("SELECT COUNT(*) AS n FROM tracks")[0]["n"], 0)
    }

    fun state(): Dict {
        return dictOf(
            "needed" to needed(),
            "folders" to libraries.status(),
            "metadata_online" to config.METADATA_ONLINE,
            "metadata_online_locked" to ("METADATA_ONLINE" in os.environ),   // set by the environment: the wizard cannot change it
            "version" to config.VERSION,
        )
    }

    fun finish(metadataOnline: Boolean? = null): Dict {
        val changes: Dict = dictOf("setup_done" to true)
        if ((metadataOnline is Boolean) && "METADATA_ONLINE" !in os.environ) {
            changes["metadata_online"] = metadataOnline
            config.METADATA_ONLINE = metadataOnline
        }
        renderers.saveSettings(*changes.pairs)
        scanner.requestScan()  // the album info pass follows the scan
        if (truthy(config.METADATA_ONLINE)) {
            metadata.requestPass()
        }
        return state()
    }
}
