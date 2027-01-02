package base

import java.io.File

/**
 * Python's `__file__`, for what stands beside the server's code (`server/settingslist.json`, `static/`): a name in `server/`. The folder above it
 * is WAX_ROOT, or the nearest one above the folder the program was started in that has those files.
 */
val __file__: String by lazy {
    val root = System.getenv("WAX_ROOT") ?: System.getProperty("wax.root")
    val from = File(root ?: ".").absoluteFile.normalize()
    val there = if (root != null) from else generateSequence(from) { it.parentFile }.firstOrNull { File(it, "server/settingslist.json").exists() } ?: from
    File(there, "server/code").path
}

/** The Java this runs on, such as [21, 0, 10]. */
val sys.javaVersionInfo: List<Int> get() = Runtime.version().version()
