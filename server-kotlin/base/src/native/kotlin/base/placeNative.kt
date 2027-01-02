package base

/**
 * Python's `__file__`, for what stands beside the server's code (`server/settingslist.json`, `static/`): a name in `server/`. The folder above it
 * is WAX_ROOT, or the nearest one that has those files above the folder the program was started in, or above the program's own.
 */
val __file__: String by lazy {
    fun found(from: Path) = (listOf(from) + from.parents).firstOrNull { (it / "server/settingslist.json").exists() }
    val root = os.environ["WAX_ROOT"]
    val here = Path(sys.executable).parent
    val there = if (root != null) Path(os.path.abspath(root)) else found(Path.cwd()) ?: found(here) ?: here
    (there / "server/code").toString()
}

/** There is no Java here that could be too old. */
@Suppress("UnusedReceiverParameter")
val sys.javaVersionInfo: List<Int> get() = listOf(99, 0, 0)
