/**
 * Python's `mimetypes`, `difflib`, `argparse`, `logging`, `traceback` and `email`, as far as the
 * server uses them. Nothing here is Java's.
 */
package base

object mimetypes {
    private val typesMap: MutableMap<String, String> by lazy {
        BUILTIN.asSequence()
            .flatMap { it.splitToSequence(',') }
            .filter { it.isNotEmpty() }
            .associateTo(LinkedHashMap()) { it.substringBefore(' ') to it.substringAfter(' ') }
    }
    private val suffixMap =
        mapOf(
            ".svgz" to ".svg.gz",
            ".tgz" to ".tar.gz",
            ".taz" to ".tar.gz",
            ".tz" to ".tar.gz",
            ".tbz2" to ".tar.bz2",
            ".txz" to ".tar.xz",
        )
    private val encodingsMap =
        mapOf(".gz" to "gzip", ".Z" to "compress", ".bz2" to "bzip2", ".xz" to "xz", ".br" to "br")

    fun addType(type: String, ext: String) {
        if (ext.isNotEmpty() && !ext.startsWith("."))
            throw ValueError("extension must start with '.'")
        typesMap[ext] = type
    }

    /**
     * (type, encoding) of a path or an address. Python's own table only: the system's files are not
     * read.
     */
    fun guessType(url: String, strict: Boolean = true): Pair<String?, String?> {
        var path = url
        val scheme = SCHEME.find(url)
        if (scheme != null) {
            path = url.substring(scheme.value.length)
            if (scheme.groupValues[1].lowercase() == "data") {
                val comma = path.indexOf(',')
                if (comma < 0) return null to null
                val semi = path.substring(0, comma).indexOf(';')
                var type = path.substring(0, if (semi >= 0) semi else comma)
                if ('=' in type || '/' !in type) type = "text/plain"
                return type to null
            }
            if (path.startsWith("//")) {
                val end = path.indexOfAny(charArrayOf('/', '?', '#'), 2)
                path = if (end < 0) "" else path.substring(end)
            }
            path = path.substringBefore('#').substringBefore('?')
        }
        var (base, ext) = splitext(path)
        while (ext.lowercase() in suffixMap) splitext(base + suffixMap.getValue(ext.lowercase()))
            .let { (b, e) ->
                base = b
                ext = e
            }
        val encoding = encodingsMap[ext]
        if (encoding != null) ext = splitext(base).second
        return typesMap[ext.lowercase()] to encoding
    }

    private fun splitext(p: String): Pair<String, String> {
        val name = p.lastIndexOf('/') + 1
        val dot = p.lastIndexOf('.')
        if (dot < name || (name until dot).all { p[it] == '.' }) return p to ""
        return p.substring(0, dot) to p.substring(dot)
    }

    private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.\\-]+):")
    private val BUILTIN =
        listOf(
            ".js text/javascript,.mjs text/javascript,.epub application/epub+zip,.gz application/gzip,.json application/json,",
            ".webmanifest application/manifest+json,.doc application/msword,.dot application/msword,.wiz application/msword,.nq application/n-quads,",
            ".nt application/n-triples,.bin application/octet-stream,.a application/octet-stream,.dll application/octet-stream,",
            ".exe application/octet-stream,.o application/octet-stream,.obj application/octet-stream,.so application/octet-stream,.oda application/oda,",
            ".ogx application/ogg,.pdf application/pdf,.p7c application/pkcs7-mime,.ps application/postscript,.ai application/postscript,",
            ".eps application/postscript,.trig application/trig,.m3u application/vnd.apple.mpegurl,.m3u8 application/vnd.apple.mpegurl,",
            ".xls application/vnd.ms-excel,.xlb application/vnd.ms-excel,.eot application/vnd.ms-fontobject,.ppt application/vnd.ms-powerpoint,",
            ".pot application/vnd.ms-powerpoint,.ppa application/vnd.ms-powerpoint,.pps application/vnd.ms-powerpoint,.pwz application/vnd.ms-powerpoint,",
            ".odg application/vnd.oasis.opendocument.graphics,.odp application/vnd.oasis.opendocument.presentation,",
            ".ods application/vnd.oasis.opendocument.spreadsheet,.odt application/vnd.oasis.opendocument.text,",
            ".pptx application/vnd.openxmlformats-officedocument.presentationml.presentation,",
            ".xlsx application/vnd.openxmlformats-officedocument.spreadsheetml.sheet,",
            ".docx application/vnd.openxmlformats-officedocument.wordprocessingml.document,.rar application/vnd.rar,.wasm application/wasm,",
            ".7z application/x-7z-compressed,.bcpio application/x-bcpio,.cpio application/x-cpio,.csh application/x-csh,",
            ".deb application/x-debian-package,.dvi application/x-dvi,.gtar application/x-gtar,.hdf application/x-hdf,.h5 application/x-hdf5,",
            ".latex application/x-latex,.mif application/x-mif,.cdf application/x-netcdf,.nc application/x-netcdf,.p12 application/x-pkcs12,",
            ".php application/x-httpd-php,.pfx application/x-pkcs12,.ram application/x-pn-realaudio,.pyc application/x-python-code,",
            ".pyo application/x-python-code,.rpm application/x-rpm,.sh application/x-sh,.shar application/x-shar,.swf application/x-shockwave-flash,",
            ".sv4cpio application/x-sv4cpio,.sv4crc application/x-sv4crc,.tar application/x-tar,.tcl application/x-tcl,.tex application/x-tex,",
            ".texi application/x-texinfo,.texinfo application/x-texinfo,.roff application/x-troff,.t application/x-troff,.tr application/x-troff,",
            ".man application/x-troff-man,.me application/x-troff-me,.ms application/x-troff-ms,.ustar application/x-ustar,",
            ".src application/x-wais-source,.xsl application/xml,.rdf application/xml,.wsdl application/xml,.xpdl application/xml,.yaml application/yaml,",
            ".yml application/yaml,.zip application/zip,.3gp audio/3gpp,.3gpp audio/3gpp,.3g2 audio/3gpp2,.3gpp2 audio/3gpp2,.aac audio/aac,",
            ".adts audio/aac,.loas audio/aac,.ass audio/aac,.au audio/basic,.snd audio/basic,.flac audio/flac,.mka audio/matroska,.m4a audio/mp4,",
            ".mp3 audio/mpeg,.mp2 audio/mpeg,.ogg audio/ogg,.opus audio/opus,.aif audio/x-aiff,.aifc audio/x-aiff,.aiff audio/x-aiff,",
            ".ra audio/x-pn-realaudio,.wav audio/vnd.wave,.otf font/otf,.ttf font/ttf,.weba audio/webm,.woff font/woff,.woff2 font/woff2,",
            ".avif image/avif,.bmp image/bmp,.emf image/emf,.fits image/fits,.g3 image/g3fax,.gif image/gif,.ief image/ief,.jp2 image/jp2,",
            ".jpg image/jpeg,.jpe image/jpeg,.jpeg image/jpeg,.jpm image/jpm,.jpx image/jpx,.heic image/heic,.heif image/heif,.png image/png,",
            ".svg image/svg+xml,.t38 image/t38,.tiff image/tiff,.tif image/tiff,.tfx image/tiff-fx,.ico image/vnd.microsoft.icon,.webp image/webp,",
            ".wmf image/wmf,.ras image/x-cmu-raster,.pnm image/x-portable-anymap,.pbm image/x-portable-bitmap,.pgm image/x-portable-graymap,",
            ".ppm image/x-portable-pixmap,.rgb image/x-rgb,.xbm image/x-xbitmap,.xpm image/x-xpixmap,.xwd image/x-xwindowdump,.eml message/rfc822,",
            ".mht message/rfc822,.mhtml message/rfc822,.nws message/rfc822,.gltf model/gltf+json,.glb model/gltf-binary,.stl model/stl,.css text/css,",
            ".csv text/csv,.html text/html,.htm text/html,.md text/markdown,.markdown text/markdown,.n3 text/n3,.txt text/plain,.bat text/plain,",
            ".c text/plain,.h text/plain,.ksh text/plain,.pl text/plain,.srt text/plain,.rtx text/richtext,.rtf text/rtf,.tsv text/tab-separated-values,",
            ".vtt text/vtt,.py text/x-python,.rst text/x-rst,.etx text/x-setext,.sgm text/x-sgml,.sgml text/x-sgml,.vcf text/x-vcard,.xml text/xml,",
            ".mkv video/matroska,.mk3d video/matroska-3d,.mp4 video/mp4,.mpeg video/mpeg,.m1v video/mpeg,.mpa video/mpeg,.mpe video/mpeg,.mpg video/mpeg,",
            ".ogv video/ogg,.mov video/quicktime,.qt video/quicktime,.webm video/webm,.avi video/vnd.avi,.m4v video/x-m4v,.wmv video/x-ms-wmv,",
            ".movie video/x-sgi-movie,",
        )
}

object difflib {
    /**
     * `difflib.SequenceMatcher` of two texts, their characters one by one, with Python's rule for
     * characters that are very common.
     */
    class SequenceMatcher(
        val isjunk: ((String) -> Boolean)? = null,
        a: String = "",
        b: String = "",
        val autojunk: Boolean = true,
    ) {
        private val a = pointsOf(a)
        private val b = pointsOf(b)
        private val b2j = HashMap<Int, MutableList<Int>>()
        private val bjunk = HashSet<Int>()
        private var blocks: List<Triple<Int, Int, Int>>? = null

        init {
            for ((i, c) in this.b.withIndex()) b2j.getOrPut(c) { mutableListOf() }.add(i)
            if (isjunk != null) {
                for (c in b2j.keys) if (isjunk.invoke(codePointText(c))) bjunk.add(c)
                for (c in bjunk) b2j.remove(c)
            }
            val n = this.b.size
            if (autojunk && n >= 200) {
                val most = n / 100 + 1
                for (c in b2j.filterValues { it.size > most }.keys.toList()) b2j.remove(c)
            }
        }


        fun findLongestMatch(
            alo: Int = 0,
            ahi: Int = a.size,
            blo: Int = 0,
            bhi: Int = b.size,
        ): Triple<Int, Int, Int> {
            var besti = alo
            var bestj = blo
            var bestsize = 0
            var j2len = HashMap<Int, Int>()
            for (i in alo until ahi) {
                val next = HashMap<Int, Int>()
                for (j in b2j[a[i]].orEmpty()) {
                    if (j < blo) continue
                    if (j >= bhi) break
                    val k = (j2len[j - 1] ?: 0) + 1
                    next[j] = k
                    if (k > bestsize) {
                        besti = i - k + 1
                        bestj = j - k + 1
                        bestsize = k
                    }
                }
                j2len = next
            }
            fun grow(junk: Boolean) {
                while (
                    besti > alo &&
                        bestj > blo &&
                        (b[bestj - 1] in bjunk) == junk &&
                        a[besti - 1] == b[bestj - 1]
                ) {
                    besti--
                    bestj--
                    bestsize++
                }
                while (
                    besti + bestsize < ahi &&
                        bestj + bestsize < bhi &&
                        (b[bestj + bestsize] in bjunk) == junk &&
                        a[besti + bestsize] == b[bestj + bestsize]
                ) bestsize++
            }
            grow(false)
            grow(true)
            return Triple(besti, bestj, bestsize)
        }

        fun getMatchingBlocks(): List<Triple<Int, Int, Int>> {
            blocks?.let {
                return it
            }
            val queue = mutableListOf(listOf(0, a.size, 0, b.size))
            val found = mutableListOf<Triple<Int, Int, Int>>()
            while (queue.isNotEmpty()) {
                val (alo, ahi, blo, bhi) = queue.removeAt(queue.lastIndex)
                val x = findLongestMatch(alo, ahi, blo, bhi)
                val (i, j, k) = x
                if (k == 0) continue
                found.add(x)
                if (alo < i && blo < j) queue.add(listOf(alo, i, blo, j))
                if (i + k < ahi && j + k < bhi) queue.add(listOf(i + k, ahi, j + k, bhi))
            }
            found.sortWith(compareBy({ it.first }, { it.second }, { it.third }))
            val out = mutableListOf<Triple<Int, Int, Int>>()
            var i1 = 0
            var j1 = 0
            var k1 = 0
            for ((i2, j2, k2) in found) {
                if (i1 + k1 == i2 && j1 + k1 == j2) k1 += k2
                else {
                    if (k1 != 0) out.add(Triple(i1, j1, k1))
                    i1 = i2
                    j1 = j2
                    k1 = k2
                }
            }
            if (k1 != 0) out.add(Triple(i1, j1, k1))
            out.add(Triple(a.size, b.size, 0))
            blocks = out
            return out
        }

        fun ratio(): Double {
            val matches = getMatchingBlocks().sumOf { it.third }
            val length = a.size + b.size
            return if (length != 0) 2.0 * matches / length else 1.0
        }
    }
}

/**
 * `argparse` for options only: `--name`, `-n`, a value or `store_true`. The help is laid out for 80
 * columns.
 */
object argparse {
    /** What was given, by name in camelCase: `args.strOrNull("music")`, `args.flag("offline")`. */
    class Namespace(val dict: Dict = dictOf()) : MutableMap<String, Any?> by dict {
        override fun toString() =
            "Namespace(" + dict.entries.joinToString { "${it.key}=${repr(it.value)}" } + ")"
    }

    class ArgumentError(words: String) : Exception(words)

    private class Option(
        val flags: List<String>,
        val dest: String,
        val metavar: String,
        val type: ((String) -> Any?)?,
        val takesValue: Boolean,
        val help: String?,
        val default: Any?,
    ) {
        val name = flags.joinToString("/")
    }

    class ArgumentParser(prog: String? = null, val description: String? = null) {
        val prog = prog ?: sys.argv.firstOrNull()?.substringAfterLast('/') ?: ""
        private val options = mutableListOf<Option>()

        init {
            options.add(
                Option(
                    listOf("-h", "--help"),
                    "help",
                    "",
                    null,
                    false,
                    "show this help message and exit",
                    null,
                )
            )
        }

        fun addArgument(
            vararg flags: String,
            metavar: String? = null,
            type: ((String) -> Any?)? = null,
            action: String = "store",
            help: String? = null,
            default: Any? = null,
            dest: String? = null,
        ) {
            if (flags.any { !it.startsWith("-") })
                throw ValueError(
                    "only options are here, no positional arguments: ${flags.joinToString()}"
                )
            if (action != "store" && action != "store_true")
                throw ValueError("unknown action ${repr(action)}")
            val long = (flags.firstOrNull { it.startsWith("--") } ?: flags[0]).trimStart('-')
            val camel =
                long.split('-').let { parts ->
                    parts[0] +
                        parts.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
                }
            val name = dest ?: camel
            val takes = action == "store"
            options.add(
                Option(
                    flags.toList(),
                    name,
                    metavar ?: long.replace('-', '_').uppercase(),
                    type,
                    takes,
                    help,
                    if (takes) default else default ?: false,
                )
            )
        }

        fun parseArgs(args: List<String>? = null): Namespace {
            val given = args ?: sys.argv.drop(1)
            val out = Namespace()
            for (o in options.drop(1)) out[o.dest] = o.default
            val extras = mutableListOf<String>()
            try {
                var i = 0
                while (i < given.size) {
                    val arg = given[i++]
                    if (arg == "--") {
                        extras.add(arg)
                        extras.addAll(given.subList(i, given.size))
                        break
                    }
                    if (!arg.startsWith("-") || arg.length < 2) {
                        extras.add(arg)
                        continue
                    }
                    var flag = arg
                    var value: String? = null
                    var option = options.firstOrNull { arg in it.flags }
                    if (option == null && '=' in arg) {
                        flag = arg.substringBefore('=')
                        value = arg.substringAfter('=')
                        option = options.firstOrNull { flag in it.flags }
                    }
                    if (option == null && arg.startsWith("--")) {
                        // a long option may be cut short, as long as only one begins so
                        val like = options.flatMap { o ->
                            o.flags.filter { it.startsWith(flag) }.map { it to o }
                        }
                        if (like.size > 1)
                            throw ArgumentError(
                                "ambiguous option: $arg could match ${like.joinToString { it.first }}"
                            )
                        option = like.firstOrNull()?.second
                    }
                    if (option == null && !arg.startsWith("--")) {
                        option = options.firstOrNull { arg.substring(0, 2) in it.flags }
                        if (option != null) value = arg.substring(2).removePrefix("=")
                        if (option?.dest == "help") value = null
                    }
                    if (option == null) {
                        extras.add(arg)
                        continue
                    }
                    if (option.dest == "help" && value == null) {
                        printHelp()
                        throw SystemExit(0)
                    }
                    if (!option.takesValue) {
                        if (value != null)
                            throw ArgumentError(
                                "argument ${option.name}: ignored explicit argument ${repr(value)}"
                            )
                        out[option.dest] = true
                        continue
                    }
                    if (value == null) {
                        val next = given.getOrNull(i)
                        if (
                            next == null ||
                                next.length > 1 &&
                                    next.startsWith("-") &&
                                    !NEGATIVE.matches(next) &&
                                    ' ' !in next
                        )
                            throw ArgumentError("argument ${option.name}: expected one argument")
                        value = next
                        i++
                    }
                    val type = option.type
                    out[option.dest] =
                        if (type == null) value
                        else
                            try {
                                type(value)
                            } catch (e: Exception) {
                                if (e !is ValueError && e !is TypeError) throw e
                                // the type's name as Python says it: the function itself has none
                                // here
                                val kind = (type as? kotlin.reflect.KFunction<*>)?.name ?: "int"
                                throw ArgumentError(
                                    "argument ${option.name}: invalid $kind value: ${repr(value)}"
                                )
                            }
                }
                if (extras.isNotEmpty())
                    throw ArgumentError("unrecognized arguments: ${extras.joinToString(" ")}")
            } catch (e: ArgumentError) {
                error(e.message!!)
            }
            return out
        }

        fun error(message: String): Nothing {
            sys.say(formatUsage(), sys.stderr)
            sys.say("$prog: error: $message\n", sys.stderr)
            throw SystemExit(2)
        }

        fun formatUsage(): String {
            val head = "usage: $prog "
            val out = StringBuilder(head)
            var length = head.length
            var first = true
            for (o in options) {
                val part = "[" + o.flags[0] + (if (o.takesValue) " " + o.metavar else "") + "]"
                if (!first && length + 1 + part.length > WIDTH) {
                    out.append('\n').append(" ".repeat(head.length))
                    length = head.length
                } else if (!first) {
                    out.append(' ')
                    length++
                }
                out.append(part)
                length += part.length
                first = false
            }
            return out.append('\n').toString()
        }

        fun formatHelp(): String {
            val out = StringBuilder(formatUsage())
            if (!description.isNullOrEmpty())
                out.append('\n').append(wrap(description, WIDTH).joinToString("\n")).append('\n')
            out.append("\noptions:\n")
            val shown = options.map { o ->
                o.flags.joinToString(", ") { if (o.takesValue) "$it ${o.metavar}" else it }
            }
            val column = minOf(shown.maxOf { it.length } + 4, 24)
            for ((o, left) in options.zip(shown)) {
                if (o.help.isNullOrEmpty()) {
                    out.append("  ").append(left).append('\n')
                    continue
                }
                val lines = wrap(o.help, WIDTH - column)
                if (left.length + 4 <= column)
                    out.append("  ").append(left.padEnd(column - 2)).append(lines[0]).append('\n')
                else
                    out.append("  ")
                        .append(left)
                        .append('\n')
                        .append(" ".repeat(column))
                        .append(lines[0])
                        .append('\n')
                for (line in lines.drop(1)) out.append(" ".repeat(column)).append(line).append('\n')
            }
            return out.toString()
        }

        fun printHelp(file: Any? = null) = sys.say(formatHelp(), file ?: sys.stdout)

        private fun wrap(text: String, width: Int): List<String> {
            val lines = mutableListOf<String>()
            var line = ""
            for (word in text.split()) {
                if (line.isNotEmpty() && line.length + 1 + word.length > width) {
                    lines.add(line)
                    line = ""
                }
                line = if (line.isEmpty()) word else "$line $word"
            }
            lines.add(line)
            return lines
        }
    }

    private const val WIDTH = 78
    private val NEGATIVE = Regex("""-\d+|-\d*\.\d+""")
}

object logging {
    const val NOTSET = 0
    const val DEBUG = 10
    const val INFO = 20
    const val WARNING = 30
    const val ERROR = 40
    const val CRITICAL = 50

    private val names =
        mapOf(
            NOTSET to "NOTSET",
            DEBUG to "DEBUG",
            INFO to "INFO",
            WARNING to "WARNING",
            ERROR to "ERROR",
            CRITICAL to "CRITICAL",
        )

    fun getLevelName(level: Int): String = names[level] ?: "Level $level"

    fun levelOf(level: Any): Int =
        level as? Int
            ?: names.entries.firstOrNull { it.value == level }?.key
            ?: throw ValueError("Unknown level: ${repr(level)}")

    class LogRecord(val name: String, val levelno: Int, val msg: Any?, val args: List<Any?>) {
        val levelname: String
            get() = getLevelName(levelno)

        fun getMessage(): String = if (args.isEmpty()) s(msg) else percent(s(msg), args)
    }

    class Formatter(val fmt: String = "%(message)s") {
        fun format(record: LogRecord): String =
            FIELD.replace(fmt) {
                val value: Any? =
                    when (it.groupValues[1]) {
                        "message" -> record.getMessage()
                        "levelname" -> record.levelname
                        "levelno" -> record.levelno
                        "name" -> record.name
                        else ->
                            throw ValueError(
                                "Formatting field not found in record: '${it.groupValues[1]}'"
                            )
                    }
                percent("%" + it.groupValues[2], listOf(value))
            }

        private companion object {
            val FIELD = Regex("""%\((\w+)\)([-#0 +]*\d*(?:\.\d+)?[sdr])""")
        }
    }

    abstract class Handler(var level: Int = NOTSET) {
        private var formatter: Formatter? = null

        fun setFormatter(fmt: Formatter) {
            formatter = fmt
        }

        fun setLevel(level: Any) {
            this.level = levelOf(level)
        }

        fun format(record: LogRecord): String = (formatter ?: Formatter()).format(record)

        abstract fun emit(record: LogRecord)

        fun handle(record: LogRecord) = emit(record)

        /** A line that cannot be made is told, and the program goes on. */
        fun handleError(record: LogRecord, error: Exception) {
            sys.say(
                "--- Logging error ---\n${traceback.typeName(error)}: ${s(error)}\nMessage: ${repr(record.msg)}\nArguments: ${repr(record.args)}\n",
                sys.stderr,
            )
        }
    }

    class StreamHandler(stream: Any? = null) : Handler() {
        val stream: Any? = stream ?: sys.stderr

        override fun emit(record: LogRecord) {
            try {
                sys.say(format(record) + "\n", stream)
            } catch (e: Exception) {
                handleError(record, e)
            }
        }
    }

    open class Logger(val name: String, level: Any = NOTSET) {
        var level = levelOf(level)
        var parent: Logger? = null
        var handlers = mutableListOf<Handler>()
        var propagate = true

        fun setLevel(level: Any) {
            this.level = levelOf(level)
        }

        fun addHandler(handler: Handler) {
            if (handler !in handlers) handlers.add(handler)
        }

        fun removeHandler(handler: Handler) {
            handlers.remove(handler)
        }

        fun getEffectiveLevel(): Int =
            generateSequence(this) { it.parent }.firstOrNull { it.level != NOTSET }?.level ?: NOTSET

        fun isEnabledFor(level: Int): Boolean = level >= getEffectiveLevel()

        fun log(level: Int, msg: Any?, vararg args: Any?) {
            if (!isEnabledFor(level)) return
            val record = LogRecord(name, level, msg, args.toList())
            var found = false
            var at: Logger? = this
            while (at != null) {
                for (handler in at.handlers.toList()) {
                    found = true
                    if (level >= handler.level) handler.handle(record)
                }
                at = if (at.propagate) at.parent else null
            }
            if (!found && level >= WARNING) sys.say(record.getMessage() + "\n", sys.stderr)
        }

        fun debug(msg: Any?, vararg args: Any?) = log(DEBUG, msg, *args)

        fun info(msg: Any?, vararg args: Any?) = log(INFO, msg, *args)

        fun warning(msg: Any?, vararg args: Any?) = log(WARNING, msg, *args)

        fun error(msg: Any?, vararg args: Any?) = log(ERROR, msg, *args)
    }

    val root = Logger("root", WARNING)
    private val loggers = LinkedHashMap<String, Logger>()

    fun getLogger(name: String? = null): Logger {
        if (name.isNullOrEmpty() || name == "root") return root
        loggers[name]?.let {
            return it
        }
        val made = Logger(name)
        loggers[name] = made
        // the nearest that is there above it, and those below it that hang higher up now hang here
        var above: String = name
        var parent = root
        while ('.' in above) {
            above = above.substringBeforeLast('.')
            val there = loggers[above] ?: continue
            parent = there
            break
        }
        made.parent = parent
        for (other in loggers.values) {
            if (other.name.startsWith("$name.") && other.parent?.name?.startsWith("$name.") != true)
                other.parent = made
        }
        return made
    }

    /** `msg % args` with `%s`, `%r`, `%d`, `%i`, `%f`, `%x` and `%%`, their width and digits. */
    private fun percent(msg: String, args: List<Any?>): String {
        var next = 0
        val out =
            PERCENT.replace(msg) {
                val (flags, width, digits, kind) = it.destructured
                if (kind == "%") return@replace "%"
                if (next >= args.size) throw TypeError("not enough arguments for format string")
                val arg = args[next++]
                var text =
                    when (kind) {
                        "s" -> s(arg)
                        "r" -> repr(arg)
                        "d",
                        "i" -> {
                            if (arg !is Number && arg !is Boolean)
                                throw TypeError(
                                    "%$kind format: a real number is required, not ${traceback.kindName(arg)}"
                                )
                            long(arg).toString()
                        }
                        "x",
                        "X" ->
                            long(arg).toString(16).let { h ->
                                if (kind == "X") h.uppercase() else h
                            }
                        else -> f(float(arg), ".${digits.ifEmpty { "6" }}f")
                    }
                if (kind in "sr" && digits.isNotEmpty()) text = text.cut(0, digits.toInt())
                if ('+' in flags && kind in "dif" && !text.startsWith("-")) text = "+$text"
                val w = width.toIntOrNull() ?: 0
                if ('-' in flags) text.padEnd(w)
                else if ('0' in flags && kind !in "sr")
                    (if (text.startsWith("-")) "-" + text.substring(1).padStart(w - 1, '0')
                    else text.padStart(w, '0'))
                else text.padStart(w)
            }
        if (next < args.size)
            throw TypeError("not all arguments converted during string formatting")
        return out
    }

    private val PERCENT = Regex("""%([-#0 +]*)(\d*)(?:\.(\d+))?([sdirfxX%])""")
}

/** Where the error was: for `error.__traceback__`, which is the error itself here. */
val Throwable.__traceback__: Throwable
    get() = this

object traceback {
    /** A place in the code: the file's name, the line and the function. */
    data class FrameSummary(val filename: String, val lineno: Int, val name: String)

    /** A call: in whose code it is, and where. */
    private class Call(val place: String, val path: String, line: Int) {
        val at = FrameSummary(path.substringAfterLast('/'), line, function(place))

        fun same(other: Call) = place == other.place && at == other.at

        /**
         * Python has this in C, and no line for it.
         *
         * Without Java the path tells it. The name does not: a function that the compiler has drawn into another one goes by that one's name.
         */
        val isLibrary get() = if ('/' in path) OURS.containsMatchIn(path) else LIBRARY.any { place.startsWith(it) }
    }

    private val OURS = Regex("""(?:^|/)base/src/(?:main|native)/""")

    /** Where Kotlin's own library was written. Such a place tells nobody anything. */
    private val KOTLINS = Regex("""^\.?/?(?:kotlin-native|libraries)/""")

    private val LIBRARY = listOf("base.", "kotlin.", "kotlinx.", "java.", "javax.", "jdk.", "sun.")

    /**
     * From the function that caught the error down to the place where it was raised.
     *
     * The platform tells all calls, those above the one that caught it too. But whoever asks stands below that one still: what both have in common
     * from the outermost call on, line for line, is above it. When `try` and the asking are in one line, the last they have in common is the one.
     *
     * @param limit above 0 the outermost ones only, below 0 the innermost ones only.
     */
    fun extractTb(tb: Throwable?, limit: Int? = null): MutableList<FrameSummary> {
        if (tb == null) return mutableListOf()
        val calls = calls(tb.stackTraceToString()).asReversed()
        val here = calls(Throwable().stackTraceToString()).asReversed()
        var above = 0
        while (above < calls.size - 1 && above < here.size && calls[above].same(here[above])) above++
        if (above > 0 && above < here.size && calls[above].place != here[above].place) above--
        var frames = calls.drop(above)
        if (frames.any { !it.isLibrary }) frames = frames.dropLastWhile { it.isLibrary }
        val found = frames.map { it.at }
        return (if (limit == null) found else if (limit >= 0) found.take(limit) else found.takeLast(-limit)).toMutableList()
    }

    /** The calls of one error as its platform writes them, innermost first; those of its causes are left out. */
    fun frames(trace: String): List<FrameSummary> = calls(trace).map { it.at }

    private fun calls(trace: String): List<Call> {
        val out = mutableListOf<Call>()
        for (line in trace.lineSequence()) {
            if (line.startsWith("Caused by:") || line.startsWith("\tSuppressed:")) break
            val (place, file, number) = (JAVA_FRAME.find(line) ?: NATIVE_FRAME.find(line) ?: continue).destructured
            val own = place.substringAfterLast('.')
            if (own.startsWith("access$") || own.endsWith("\$default") || KOTLINS.containsMatchIn(file)) continue // the compiler's: nobody wrote such a function
            out.add(Call(place, file, number.toInt()))
        }
        return out
    }

    /** The function's own name: a block in a function is written with the function's name. */
    private fun function(full: String): String {
        val parts = full.substringBefore('(').removeSuffix("#internal").replace('#', '.').split('.')
        val last = parts.last().replace(BRIDGE, "")
        if ('$' in last) return last.substringBefore('$').ifEmpty { "<lambda>" }
        if (last == "invoke" || last == "invokeSuspend")
            return parts[parts.size - 2].split('$').let { it.getOrNull(1)?.takeIf { x -> x.toIntOrNull() == null } ?: it[0] }.ifEmpty { "<lambda>" }
        return if (last == "<clinit>" || last == "<init>") "<module>" else last
    }

    private val JAVA_FRAME = Regex("""^\s*at (?:[^/ ]*/)?([^ (]+)\(([^():]+):(\d+)\)""")
    private val NATIVE_FRAME = Regex("""kfun:([^ (]+).*?\(([^():]+\.kt):(\d+)(?::\d+)?\)""")

    /** What the compiler puts before a function that it made for another kind of call. */
    private val BRIDGE = Regex("""^\$?<bridge-[^>]*>""")

    /** `type(error).__name__`, with Python's names for the errors that are Kotlin's here. */
    fun typeName(error: Throwable): String =
        when (val name = error::class.simpleName ?: "Exception") {
            "IllegalArgumentException",
            "NumberFormatException" -> "ValueError"
            "NoSuchElementException" -> "KeyError"
            "ClassCastException" -> "TypeError"
            "NullPointerException" -> "AttributeError"
            "IndexOutOfBoundsException",
            "ArrayIndexOutOfBoundsException",
            "StringIndexOutOfBoundsException" -> "IndexError"
            "ArithmeticException" -> "ZeroDivisionError"
            "RuntimeException",
            "NoThread" -> "RuntimeError"
            else -> name
        }

    fun kindName(x: Any?): String =
        when (x) {
            null -> "NoneType"
            is String -> "str"
            is Map<*, *> -> "dict"
            is List<*> -> "list"
            is Boolean -> "bool"
            is Int, is Long -> "int"
            is Double -> "float"
            is Number -> "int" // one that fits no Long
            is ByteArray -> "bytes"
            is Set<*> -> "set"
            is Pair<*, *>, is Triple<*, *, *> -> "tuple"
            // what only has another name here: the narrow ones first, as Kotlin has them below one another
            is JSONDecodeError -> "JSONDecodeError"
            is UnicodeError -> "UnicodeError"
            is NumberFormatException -> "ValueError"
            is Throwable ->
                when (x::class) {
                    IllegalArgumentException::class -> "ValueError"
                    NoSuchElementException::class -> "KeyError"
                    ClassCastException::class -> "TypeError"
                    NullPointerException::class -> "AttributeError"
                    ArithmeticException::class -> "ZeroDivisionError"
                    RuntimeException::class -> "RuntimeError"
                    AssertionError::class -> "AssertionError"
                    else -> if (x is IndexOutOfBoundsException) "IndexError" else x::class.simpleName ?: "Exception"
                }
            else -> x::class.simpleName ?: "object"
        }

    /**
     * The lines of a traceback, with the errors it came from first, each entry ending in a line
     * end.
     */
    fun formatException(error: Throwable): MutableList<String> {
        val out = mutableListOf<String>()
        fun add(e: Throwable, seen: MutableList<Throwable>) {
            seen.add(e)
            val cause = e.cause
            if (cause != null && cause !in seen) {
                add(cause, seen)
                out.add(
                    "\nThe above exception was the direct cause of the following exception:\n\n"
                )
            }
            out.add("Traceback (most recent call last):\n")
            for (frame in extractTb(e)) out.add(
                "  File \"${frame.filename}\", line ${frame.lineno}, in ${frame.name}\n"
            )
            val words = s(e)
            out.add(typeName(e) + (if (words.isEmpty()) "" else ": $words") + "\n")
        }
        add(error, mutableListOf())
        return out
    }

    /** Without Python's "the error being handled": it is given here. */
    fun printExc(error: Throwable, file: Any? = null) =
        sys.say(formatException(error).joinToString(""), file ?: sys.stderr)

    /** The same of an error that nobody is left to catch: where it cannot be written either, it is lost, and the program goes on or ends as it would have. */
    internal fun lastWords(error: Throwable) {
        try {
            printExc(error)
        } catch (e: Throwable) {
            // nobody is there to tell
        }
    }
}

object email {
    object errors {
        open class MessageDefect(val line: String = "") {
            override fun toString() = line
        }

        class MissingHeaderBodySeparatorDefect(line: String = "") : MessageDefect(line)

        class FirstHeaderLineIsContinuationDefect(line: String = "") : MessageDefect(line)

        class MisplacedEnvelopeHeaderDefect(line: String = "") : MessageDefect(line)

        class InvalidHeaderDefect(line: String = "") : MessageDefect(line)

        class NoBoundaryInMultipartDefect(line: String = "") : MessageDefect(line)

        class StartBoundaryNotFoundDefect(line: String = "") : MessageDefect(line)

        class CloseBoundaryNotFoundDefect(line: String = "") : MessageDefect(line)

        class InvalidMultipartContentTransferEncodingDefect(line: String = "") : MessageDefect(line)

        class MultipartInvariantViolationDefect(line: String = "") : MessageDefect(line)
    }

    object message {
        /** Headers, whose names are taken in either case, and what came below them. */
        open class Message {
            private val headers = mutableListOf<Pair<String, String>>()
            val defects = mutableListOf<errors.MessageDefect>()
            private var payload: Any? = null

            /** Adds a header: one of the same name stays. */
            operator fun set(name: String, value: String) {
                headers.add(name to value)
            }

            operator fun get(name: String): String? =
                headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

            fun get(name: String, failobj: String): String = get(name) ?: failobj

            fun getAll(name: String, failobj: List<String>? = null): List<String>? =
                headers
                    .filter { it.first.equals(name, ignoreCase = true) }
                    .map { it.second }
                    .ifEmpty { failobj }

            fun remove(name: String) {
                headers.removeAll { it.first.equals(name, ignoreCase = true) }
            }

            operator fun contains(name: String): Boolean = get(name) != null

            fun keys(): List<String> = headers.map { it.first }

            fun values(): List<String> = headers.map { it.second }

            fun items(): List<Pair<String, String>> = headers.toList()

            val size: Int
                get() = headers.size

            fun getPayload(): Any? = payload

            fun setPayload(payload: Any?) {
                this.payload = payload
            }
        }
    }

    /**
     * The headers up to the first empty line, and the rest as the payload. A line that is no header
     * ends them early, which is noted.
     */
    fun messageFromString(
        s: String,
        _class: () -> message.Message = { message.Message() },
    ): message.Message {
        val msg = _class()
        val lines = LINE.findAll(s).map { it.value }.filter { it.isNotEmpty() }.toList()
        var i = 0
        val headers = mutableListOf<String>()
        while (i < lines.size) {
            val line = lines[i]
            if (!HEADER.containsMatchIn(line)) {
                if (line[0] == '\r' || line[0] == '\n') i++
                else msg.defects.add(errors.MissingHeaderBodySeparatorDefect())
                break
            }
            headers.add(line)
            i++
        }
        var name = ""
        var back = ""
        val value = StringBuilder()
        fun put() {
            if (name.isNotEmpty()) msg[name] = value.toString().trimStart(' ', '\t', '\r', '\n').trimEnd('\r', '\n')
            name = ""
            value.clear()
        }
        for ((n, line) in headers.withIndex()) {
            if (line[0] == ' ' || line[0] == '\t') {
                if (name.isEmpty())
                    msg.defects.add(errors.FirstHeaderLineIsContinuationDefect(line))
                else value.append(line)
                continue
            }
            put()
            if (line.startsWith("From ")) {
                // the last one is taken for the start of the body
                if (n != 0 && n == headers.lastIndex) back = line
                else if (n != 0) msg.defects.add(errors.MisplacedEnvelopeHeaderDefect(line))
                continue
            }
            val colon = line.indexOf(':')
            if (colon == 0) msg.defects.add(errors.InvalidHeaderDefect("Missing header name."))
            if (colon <= 0) continue
            name = line.substring(0, colon)
            value.append(line.substring(colon + 1))
        }
        put()
        msg.setPayload(back + lines.drop(i).joinToString(""))
        return msg
    }

    private val LINE = Regex("[^\r\n]*(\r\n|\r|\n)?")
    private val HEADER = Regex("^(From |[\u0021-\u0039\u003b-\u007e]*:|[\t ])")
}
