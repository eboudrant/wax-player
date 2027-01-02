package server

import base.*

/** The launcher, seen from the server (launcher/launcher.py, docs/self-update.md).
 *
 * In the Docker image the server is started by a launcher that stays root. It gives the server one end of a pipe (its number in
 * WAX_LAUNCHER_FD) for short lines, and answers in a file only it can write (WAX_LAUNCHER_STATE). From a checkout there is neither, and
 * nothing here does anything. The pipe survives the restart of a restore (os.execv), and is not passed on to ffmpeg. */
object launch {
    var KEYS = Path("/opt/wax-launcher")  // in the image, root's: the keys releases are signed with, and runtime.json

    fun _fd(): Int {
        val n = os.environ.get("WAX_LAUNCHER_FD", "")
        return if (n.isdigit()) int(n) else -1
    }

    /** One line to the launcher. False when there is none. */
    fun tell(line: String): Boolean {
        val fd = _fd()
        if (fd < 0) {
            return false
        }
        try {
            os.write(fd, line.encode("ascii") + b("\u000a"))  // short: written whole
        } catch (e: OSError) {
            return false
        }
        return true
    }

    /** The server listens. The launcher asks /api/status on that port when this version is on trial. */
    fun ready(): Boolean {
        return tell("ready ${s(config.HTTP_PORT)}")
    }

    /** This server was started by the launcher: the Docker image, run as the guide says. */
    fun present(): Boolean {
        return _fd() >= 0
    }

    /** Why the launcher cannot update ('' when it can): not_release, root (PUID=0), no_key, code_folder. */
    fun off(): String {
        return os.environ.get("WAX_LAUNCHER_OFF", "")
    }

    /** What the image offers the app's code (launcher/runtime.json): the page gives it a name, versions.base(). */
    fun runtime(): Int {
        val n = os.environ.get("WAX_LAUNCHER_RUNTIME", "")
        return if (n.isdigit()) int(n) else 0
    }

    /** Which fix of that image this one has (launcher/runtime.json, docs/version-names.md): 0 before there were any. */
    fun fix(): Int {
        var n: Any? = null
        try {
            n = (json.loads((KEYS / "runtime.json").readText()) as Dict).getValue("fix")
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is KeyError && e !is TypeError) throw e
            return 0
        }
        return if (n is Int && n > 0) n else 0
    }

    /** `raw` (a release.json) is signed by one of the image's keys, as the launcher checks it. */
    fun signed(raw: ByteArray, signature: ByteArray): Boolean {
        val keys = KEYS.glob("release-key*.pub").sorted()
        if (keys.isEmpty() || signature.isEmpty()) {
            return false
        }
        with_(tempfile.TemporaryDirectory(prefix = "wax-signature-")) { t ->
            val sig = Path(t) / "sig"; val data = Path(t) / "data"
            sig.writeBytes(signature)
            data.writeBytes(raw)
            for (key in keys) {
                var r: Any? = null
                try {
                    r = subprocess.run(
                        listOf("openssl", "dgst", "-sha256", "-verify", str(key), "-signature", str(sig), str(data)), stdin =
                        subprocess.DEVNULL, captureOutput = true, timeout = 30, check = false,
                    )
                } catch (e: Exception) { if (e !is OSError && e !is subprocess.SubprocessError) throw e
                    return false
                }
                if (r.returncode == 0) {
                    return true
                }
            }
        }
        return false
    }

    /** The launcher's answers: image, current, previous, trial, step, skipped, result. {} without one. */
    fun state(): Dict {
        val path = os.environ.get("WAX_LAUNCHER_STATE", "")
        if (path.isEmpty() || !present()) {
            return dictOf()
        }
        var d: Any? = null
        try {
            d = json.loads(Path(path).readText())
        } catch (e: Exception) { if (e !is OSError && e !is ValueError) throw e
            return dictOf()
        }
        return d as? Dict ?: dictOf()
    }
}
