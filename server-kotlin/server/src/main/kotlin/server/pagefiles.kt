package server

import base.*

/** The page's own files (scripts and styles) say in their address what is in them: /static/js/player.js?v=<of its content>. A browser keeps such a
 * file for a year and does not ask about it again. The page itself (index.html) is asked for at every visit, and a file that changed has another
 * address in it, so a new version is seen at once. A file asked for without that, or with an older one, is asked about each time, as before.
 *
 * A release makes the page once, as it starts: its files do not change while it runs, and nobody waits at a visit for a look at each of them on a disk
 * that slept. A checkout looks each time.
 *
 * Not from the version's number: a checkout has none, and a file that is the same in the next version is not fetched again. */
object pagefiles {
    val _ADDRESS = re.compile("""((?:src|href)="/static/)(?!vendor/)([\w./-]+\.(?:js|css))"""")  // vendor/: their names say their version
    val STYLE = "<link rel=\"stylesheet\" href=\"/static/page-style.css\">"  // Tailwind's CSS, ready made (tools/page_style.js)
    val _making = threading.Lock()
    var _made: MutableMap<Path, String> = mutableMapOf()  // the folder of the page's files -> the page, of a release
    var _known: MutableMap<Path, Pair<Pair<Long, Long>, String>> = sharedMap()  // a file -> its date and size, and what is in it

    /** What is in a file, in 12 letters. */
    fun content(data: ByteArray): String {
        return hashlib.sha256(data).hexdigest().cut(0, 12)
    }

    /** `content` of this file as it is now. "": it cannot be read. */
    fun version(path: Path): String {
        try {
            val st = path.stat()
            val looks = Pair(st.stMtimeNs, st.stSize)
            var known = _known[path]
            if (known == null || known.first != looks) {
                known = Pair(looks, content(path.readBytes())); _known[path] = known
            }
            return known.second
        } catch (e: OSError) {
            return ""
        }
    }

    /** The page of a release, made before somebody asks for it. */
    fun start() {
        if (config.VERSION != "dev") {
            threading.Thread(target = { _ahead() }, name = "page-files", daemon = true).start()
        }
    }

    fun _ahead() {
        try {
            page()
        } catch (e: OSError) {  // who asks for the page is told
            print("  the page could not be read: ${s(e)}")
        }
    }

    /** index.html, with the address of each of its files. */
    fun page(): String {
        if (config.VERSION == "dev") {
            return _make()
        }
        _making.hold {  // somebody who comes while it is made waits for the rest of it only
            if (config.STATIC_DIR !in _made) {
                _made[config.STATIC_DIR] = _make()
            }
            return _made[config.STATIC_DIR]!!
        }
    }

    /** The header that goes with the page: the browser runs our own files and no other script, also none that somebody got into the page as text.
     * What a button does is no script but words that static/js/acts.js reads. All forms are the page's own business: none is ever sent.
     * Tailwind's own script needs more, so not on a developer's computer; at the port for outside always. */
    fun may(outside: Boolean = false): Map<String, String> {
        if (config.STYLE_SCRIPT && !outside) {
            return mapOf()
        }
        return mapOf(
            "Content-Security-Policy" to "script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'" + (if (outside) "; frame-ancestors 'none'" else ""),
        )
    }

    /** The page with Tailwind's own script instead of the ready file, for whoever works on it: `STYLE_SCRIPT=1`. */
    fun _styleByScript(html: String): String {
        val script = (config.STATIC_DIR / "vendor").glob("tailwind-*.js").first().name
        return html.replace(
            STYLE,
            "<script src=\"/static/vendor/$script\"></script>\n  <script src=\"/static/wax-design/tailwind-preset.js\"></script>\n" +
            "  <script>tailwind.config = { darkMode: 'class', presets: [window.waxTailwindPreset] };</script>",
        )
    }

    fun _make(): String {
        fun withVersion(m: re.Match): String {
            val v = version(config.STATIC_DIR / m[2]!!)
            return if (v.isNotEmpty()) "${m[1]}${m[2]}?v=$v\"" else m.group()
        }

        val html = (config.STATIC_DIR / "index.html").readText(encoding = "utf-8")
        return _ADDRESS.sub(::withVersion, if (config.STYLE_SCRIPT) _styleByScript(html) else html)
    }
}
