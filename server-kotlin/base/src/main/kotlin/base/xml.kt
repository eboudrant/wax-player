/**
 * Python's `xml`: expat, ElementTree and saxutils. The parser is this file's own: it opens no file
 * and no address, whatever a document asks for, and expands only what the document itself declares
 * as plain text, within a limit.
 */
package base

object xml {
    object parsers {
        object expat {
            open class ExpatError(
                val words: String,
                val code: Int,
                val lineno: Int,
                val offset: Int,
            ) : Exception("$words: line $lineno, column $offset")

            fun ParserCreate(
                encoding: String? = null,
                namespaceSeparator: String? = null,
            ): XMLParserType = XMLParserType(encoding, namespaceSeparator)

            /**
             * Expat's parser, fed in pieces. A handler that throws ends the parsing with what it
             * threw.
             *
             * @param namespaceSeparator when given, names come as the namespace, this, and the
             *   local name.
             */
            class XMLParserType(val encoding: String?, val namespaceSeparator: String?) {
                var StartElementHandler: ((String, MutableMap<String, String>) -> Unit)? = null
                var EndElementHandler: ((String) -> Unit)? = null
                var CharacterDataHandler: ((String) -> Unit)? = null

                /** Name, system id, public id, whether it has declarations of its own. */
                var StartDoctypeDeclHandler: ((String, String?, String?, Int) -> Unit)? = null

                /** Name, whether of a parameter, value, base, system id, public id, notation. */
                var EntityDeclHandler:
                    ((String, Int, String?, String?, String?, String?, String?) -> Unit)? =
                    null

                /**
                 * Context, base, system id, public id. 0 says it failed. Nothing is read for it
                 * here.
                 */
                var ExternalEntityRefHandler: ((String?, String?, String?, String?) -> Any?)? = null
                var bufferText = false
                var bufferSize = 8192

                /**
                 * For ElementTree: a name that is declared elsewhere, or outside, is an error and
                 * not passed over.
                 */
                var refuseSkipped = false

                private val text = StringBuilder()
                private val buf = StringBuilder()
                private var bytes = ByteArray(0)
                private var taken = 0L
                private var reads: Reads? = null
                private var cr = false
                private var over = false
                private var bad = false
                private var deferred = 0
                private var pos = 0
                private var line = 1
                private var column = 0
                private var atStart = true
                private var inCdata = false
                private var inSubset = false
                private var doctypeSeen = false
                private var lenient =
                    false // there are declarations that are not read: an unknown name is then no
                          // error
                private var rootSeen = false
                private val open = mutableListOf<Pair<String, String>>() // as written, as told
                private val spaces = hashMapOf("xml" to XML_SPACE) // what each prefix stands for here
                // for each open element that names any: what its prefixes stood for around it
                private val around = mutableListOf<List<Pair<String, String?>>?>()
                private val entities = mutableMapOf<String, String>()
                private val external = mutableMapOf<String, Pair<String?, String?>>()
                private var expanded = 0L

                fun Parse(data: ByteArray, isfinal: Boolean = false): Int {
                    if (over) fail("parsing finished", 36, buf.length)
                    taken += data.size
                    bytes += data
                    decode(isfinal)
                    if (isfinal || buf.length >= deferred) {
                        run(isfinal && !bad)
                        // a token that is not whole is looked at again only when twice as much is
                        // there, as expat does
                        deferred = if (buf.length > 1024) 2 * buf.length else 0
                    }
                    if (bad) {
                        fail("not well-formed (invalid token)", 4, buf.length)
                    }
                    if (isfinal) over = true
                    flush()
                    return 1
                }

                private fun fail(words: String, code: Int, at: Int): Nothing {
                    over = true
                    text.clear() // expat's pieces that were not handed over are lost with the error
                    var l = line
                    var c = column
                    for (i in 0 until minOf(at, buf.length)) {
                        if (buf[i] == '\n') {
                            l++
                            c = 0
                        } else if (!buf[i].isLowSurrogate()) c++
                    }
                    throw ExpatError(words, code, l, c)
                }

                private fun invalid(at: Int): Nothing =
                    fail("not well-formed (invalid token)", 4, at)

                // ── bytes to characters ──

                private fun decode(isfinal: Boolean) {
                    if (reads == null && !choose(isfinal)) return
                    var at = 0
                    while (at < bytes.size) {
                        val got = next(at)
                        if (got == MORE && !isfinal) break
                        if (got < 0) {
                            bad = true
                            break
                        }
                        val ch = (got shr 8).toChar()
                        // a CR at the end of a piece is told with the next one, which may begin
                        // with its LF
                        if (got shr 8 > 0xFFFF) {
                            if (cr) buf.append('\n')
                            buf.append(codePointText(got shr 8))
                            cr = false
                        } else {
                            if (cr) buf.append('\n')
                            if (ch != '\r' && (ch != '\n' || !cr)) buf.append(ch)
                            cr = ch == '\r'
                        }
                        at += got and 255
                    }
                    bytes = bytes.copyOfRange(at, bytes.size)
                    if (cr && isfinal) {
                        buf.append('\n')
                        cr = false
                    }
                }

                /**
                 * The character at `at` and how many bytes it takes, as `code * 256 + size`; [MORE]
                 * when it is cut off, [WRONG] when it is none.
                 */
                private fun next(at: Int): Int {
                    fun byte(i: Int) = bytes[i].toInt() and 255
                    val first = byte(at)
                    when (reads) {
                        Reads.LATIN1 -> return first * 256 + 1
                        Reads.ASCII -> return if (first < 128) first * 256 + 1 else WRONG
                        Reads.UTF16LE,
                        Reads.UTF16BE -> {
                            val low = if (reads == Reads.UTF16LE) 0 else 1
                            fun unit(i: Int) = byte(i + low) or (byte(i + 1 - low) shl 8)
                            if (at + 2 > bytes.size) return MORE
                            val one = unit(at)
                            if (one !in 0xD800..0xDFFF) return one * 256 + 2
                            if (one >= 0xDC00) return WRONG
                            if (at + 4 > bytes.size) return MORE
                            val two = unit(at + 2)
                            return if (two !in 0xDC00..0xDFFF) WRONG
                            else (0x10000 + (one - 0xD800 shl 10) + (two - 0xDC00)) * 256 + 4
                        }
                        else -> {
                            if (first < 128) return first * 256 + 1
                            val size =
                                if (first in 0xC2..0xDF) 2
                                else if (first in 0xE0..0xEF) 3
                                else if (first in 0xF0..0xF4) 4 else return WRONG
                            var code = first and (0x7F shr size)
                            for (i in 1 until size) {
                                if (at + i >= bytes.size) return MORE
                                val b = byte(at + i)
                                // the second byte tells a form that is too long, half of a pair, or
                                // a code beyond the last
                                val low =
                                    if (i == 1 && first == 0xE0) 0xA0
                                    else if (i == 1 && first == 0xF0) 0x90 else 0x80
                                val high =
                                    if (i == 1 && first == 0xED) 0x9F
                                    else if (i == 1 && first == 0xF4) 0x8F else 0xBF
                                if (b !in low..high) return WRONG
                                code = code shl 6 or (b and 0x3F)
                            }
                            return code * 256 + size
                        }
                    }
                }

                /**
                 * The encoding, from the caller, the first bytes or the declaration. False: more
                 * bytes are needed to tell.
                 */
                private fun choose(isfinal: Boolean): Boolean {
                    val b = bytes
                    fun at(i: Int) = if (i < b.size) b[i].toInt() and 255 else -1
                    if (b.size < 4 && !isfinal) return false
                    var wide: Reads? = null
                    var skip = 0
                    if (at(0) == 0xFE && at(1) == 0xFF) {
                        wide = Reads.UTF16BE
                        skip = 2
                    } else if (at(0) == 0xFF && at(1) == 0xFE) {
                        wide = Reads.UTF16LE
                        skip = 2
                    } else if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) skip = 3
                    else if (at(0) == '<'.code && at(1) == 0) wide = Reads.UTF16LE
                    else if (at(0) == 0 && at(1) == '<'.code) wide = Reads.UTF16BE
                    var how = wide ?: Reads.UTF8
                    if (encoding != null) how = readsAs(encoding)
                    else if (wide == null) {
                        val head =
                            CharArray(maxOf(0, minOf(b.size - skip, 1024))) {
                                    at(skip + it).toChar()
                                }
                                .concatToString()
                        if (head.length < 6 && "<?xml ".startsWith(head) && !isfinal) return false
                        if (head.startsWith("<?xml") && head.length > 5 && head[5] in " \t\r\n") {
                            if ("?>" !in head && !isfinal && head.length < 1024) return false
                            val found = ENCODING.find(head.substringBefore("?>"))
                            if (found != null) {
                                val name = found.groupValues[2]
                                if (name.lowercase().startsWith("utf-16")) {
                                    buf.append(
                                        head.substring(
                                            0,
                                            found.range.first +
                                                found.value.indexOf(found.groupValues[1]) +
                                                1,
                                        )
                                    )
                                    fail(
                                        "encoding specified in XML declaration is incorrect",
                                        19,
                                        buf.length,
                                    )
                                }
                                how = readsAs(name)
                            }
                        }
                    }
                    reads = how
                    bytes = b.copyOfRange(skip, b.size)
                    return true
                }

                private fun readsAs(name: String): Reads {
                    val n = name.lowercase()
                    return when {
                        n == "utf-8" -> Reads.UTF8
                        n == "utf-16" || n == "utf-16le" -> Reads.UTF16LE
                        n == "utf-16be" -> Reads.UTF16BE
                        n.replace('_', '-') in
                            listOf("iso-8859-1", "latin-1", "latin1", "iso8859-1") -> Reads.LATIN1
                        // what Python knows and expat does not is read byte by byte: of UTF-8 that
                        // is its ASCII only
                        n.replace('_', '-') in listOf("us-ascii", "ascii", "utf8", "utf-8", "u8") ->
                            Reads.ASCII
                        n.replace('_', '-') in MANY_BYTES || n.startsWith("utf") ->
                            throw ValueError("multi-byte encodings are not supported")
                        OTHERS.matches(n) -> throw ValueError("encoding is not supported: $name")
                        else -> throw LookupError("unknown encoding: $name")
                    }
                }

                // ── characters to handlers ──

                private fun say(data: String) {
                    val handler = CharacterDataHandler ?: return
                    if (data.isEmpty()) return
                    if (!bufferText) return handler(data)
                    if (text.length + data.length > bufferSize) {
                        flush()
                        if (data.length > bufferSize) return handler(data)
                    }
                    text.append(data)
                }

                private fun flush() {
                    if (text.isEmpty()) return
                    val data = text.toString()
                    text.clear()
                    CharacterDataHandler?.invoke(data)
                }

                private fun consume(to: Int) {
                    if (to > pos) atStart = false
                    pos = to
                }

                private fun run(isfinal: Boolean) {
                    try {
                        while (pos < buf.length) {
                            val went =
                                if (inCdata) cdata()
                                else if (inSubset) subset()
                                else if (buf[pos] == '<') markup()
                                else if (buf[pos] == '&') reference() else chars(isfinal)
                            if (!went) break
                        }
                        if (isfinal) {
                            if (inCdata) fail("unclosed CDATA section", 20, buf.length)
                            if (pos < buf.length && !(buf[pos] == ']' && open.isNotEmpty()))
                                fail("unclosed token", 5, pos)
                            if (!rootSeen || open.isNotEmpty() || inSubset)
                                fail("no element found", 3, buf.length)
                        }
                    } finally {
                        for (i in 0 until pos) {
                            if (buf[i] == '\n') {
                                line++
                                column = 0
                            } else if (!buf[i].isLowSurrogate()) column++
                        }
                        buf.deleteRange(0, pos)
                        pos = 0
                    }
                }

                private fun check(from: Int, to: Int) {
                    var i = from
                    while (i < to) {
                        val c = buf[i]
                        if (c < ' ' && c != '\t' && c != '\n' || c >= '\uFFFE') invalid(i)
                        i++
                    }
                }

                private fun chars(isfinal: Boolean): Boolean {
                    var end = pos
                    while (end < buf.length && buf[end] != '<' && buf[end] != '&') end++
                    val whole = end < buf.length
                    if (open.isEmpty()) {
                        val i = blanks(pos, end)
                        if (i < end) outside(i)
                        consume(end)
                        return true
                    }
                    for (i in pos + 2 until end) if (
                        buf[i] == '>' && buf[i - 1] == ']' && buf[i - 2] == ']'
                    )
                        invalid(i)
                    if (!whole) { // a "]]>" may be cut in two
                        end -= brackets(end)
                        if (end == pos) return false
                    }
                    check(pos, end)
                    say(buf.substring(pos, end))
                    consume(end)
                    return true
                }

                /** How many `]` before `end` may be the beginning of `]]>`: two at most. */
                private fun brackets(end: Int): Int =
                    if (end - 2 >= pos && buf[end - 1] == ']' && buf[end - 2] == ']') 2
                    else if (end > pos && buf[end - 1] == ']') 1 else 0

                /** What stands outside the root element and is no markup, as expat names it. */
                private fun outside(i: Int): Nothing {
                    val c = buf[i]
                    var j = i + 1
                    if (c == '"' || c == '\'') {
                        j = buf.indexOf(c.toString(), j) + 1
                        if (j == 0) fail("unclosed token", 5, i)
                        if (j < buf.length && buf[j] !in " \t\n>%[") invalid(j)
                    } else if (isName(c)) {
                        while (j < buf.length && isName(buf[j])) j++
                        if (j < buf.length && buf[j] !in " \t\n>%[]()|,*+?") invalid(j)
                    } else if (c !in ">[]()|,%") invalid(i)
                    if (rootSeen) fail("junk after document element", 9, i)
                    fail("syntax error", 2, i)
                }

                private fun cdata(): Boolean {
                    val close = buf.indexOf("]]>", pos)
                    val end = if (close >= 0) close else buf.length - brackets(buf.length)
                    check(pos, end)
                    say(buf.substring(pos, end))
                    consume(end)
                    if (close < 0) return false
                    consume(close + 3)
                    inCdata = false
                    return true
                }

                private fun isNameStart(c: Char) =
                    c.isLetter() || c == '_' || c == ':' || c.isSurrogate()

                private fun isName(c: Char) =
                    isNameStart(c) ||
                        c.isDigit() ||
                        c == '.' ||
                        c == '-' ||
                        c == '\u00b7' ||
                        c.category == CharCategory.NON_SPACING_MARK ||
                        c.category == CharCategory.COMBINING_SPACING_MARK

                private fun nameEnd(s: CharSequence, from: Int, to: Int): Int {
                    if (from >= to || !isNameStart(s[from])) return from
                    var i = from + 1
                    while (i < to && isName(s[i])) i++
                    return i
                }

                private fun blanks(from: Int, to: Int): Int {
                    var i = from
                    while (i < to && buf[i] in " \t\n") i++
                    return i
                }

                /**
                 * Where `what` begins: false when what is there is only its beginning. Null:
                 * something else.
                 */
                private fun begins(what: String): Boolean? {
                    val n = minOf(what.length, buf.length - pos)
                    for (i in 0 until n) if (buf[pos + i] != what[i]) return null
                    return n == what.length
                }

                private fun reference(): Boolean {
                    if (open.isEmpty()) invalid(pos)
                    val i = referenceEnd(pos, buf.length)
                    if (i == buf.length) return false
                    if (buf[i] != ';' || i == pos + 1) {
                        invalid(i)
                    }
                    val name = buf.substring(pos + 1, i)
                    val known = character(name, pos)
                    if (known != null) say(known)
                    else if (name in entities) say(expansion(name, pos))
                    else if (refuseSkipped && (name in external || lenient)) {
                        fail("undefined entity &$name;", 11, pos)
                    } else if (name in external) {
                        flush()
                        val (system, public) = external.getValue(name)
                        val answer = ExternalEntityRefHandler?.invoke(name, null, system, public)
                        if (answer != null && answer == 0)
                            fail("error in processing external entity reference", 21, pos)
                    } else if (!lenient) {
                        fail("undefined entity", 11, pos)
                    }
                    consume(i + 1)
                    return true
                }

                /** What `&name;` stands for without any declaration, or null. */
                private fun character(name: String, at: Int): String? {
                    if (!name.startsWith("#")) return PREDEFINED[name]
                    val hex = name.startsWith("#x")
                    val digits = name.substring(if (hex) 2 else 1)
                    if (
                        digits.isEmpty() ||
                            digits.any {
                                it.digitToIntOrNull(if (hex) 16 else 10) == null || it > 'f'
                            }
                    )
                        invalid(at)
                    val n =
                        digits.trimStart('0').let {
                            if (it.length > 8) -1L
                            else if (it.isEmpty()) 0L else it.toLong(if (hex) 16 else 10)
                        }
                    if (
                        !(n == 9L ||
                            n == 10L ||
                            n == 13L ||
                            n in 0x20..0xD7FF ||
                            n in 0xE000..0xFFFD ||
                            n in 0x10000..0x10FFFF)
                    )
                        fail("reference to invalid character number", 14, at)
                    return codePointText(n.toInt())
                }

                private fun expansion(name: String, at: Int): String {
                    val value = entities.getValue(name)
                    // an entity that holds markup
                    // or other entities is not followed
                    if ('<' in value || '&' in value)
                        fail("entity with markup or references is not expanded", 11, at)
                    expanded += value.length
                    if (expanded > 8 * 1024 * 1024 && expanded > 100 * taken)
                        fail(
                            "limit on input amplification factor (from DTD and entities) breached",
                            43,
                            at,
                        )
                    return value
                }

                /** Where the name or number that begins with the `&` at `from` stops. */
                private fun referenceEnd(from: Int, to: Int): Int {
                    var i = from + 1
                    if (i < to && buf[i] == '#') {
                        i++
                        val radix = if (i < to && buf[i] == 'x') 16 else 10
                        if (radix == 16) i++
                        while (
                            i < to && buf[i] <= 'f' && buf[i].digitToIntOrNull(radix) != null
                        ) i++
                    } else while (i < to && isName(buf[i])) i++
                    return i
                }

                private fun markup(): Boolean {
                    if (pos + 1 >= buf.length) return false
                    return when (buf[pos + 1]) {
                        '?' -> instruction()
                        '!' -> declaration()
                        '/' -> endTag()
                        else -> startTag()
                    }
                }

                private fun instruction(): Boolean {
                    val close = buf.indexOf("?>", pos + 2)
                    val named = nameEnd(buf, pos + 2, buf.length)
                    if (named == pos + 2 && named < buf.length) invalid(named)
                    val target = buf.substring(pos + 2, named)
                    if (close < 0) return false
                    if (named != close && buf[named] !in " \t\n") invalid(named)
                    check(pos + 2, close)
                    if (target.lowercase() == "xml") {
                        if (target != "xml") invalid(pos + 2)
                        if (!atStart)
                            fail("XML or text declaration not at start of entity", 17, pos)
                        if (!XML_DECL.matches(buf.substring(named, close)))
                            fail("XML declaration not well-formed", 30, named)
                    }
                    flush()
                    consume(close + 2)
                    return true
                }

                private fun comment(): Boolean {
                    val dashes = buf.indexOf("--", pos + 4)
                    if (dashes < 0 || dashes + 2 >= buf.length) return false
                    check(pos + 4, dashes)
                    if (buf[dashes + 2] != '>') invalid(dashes + 2)
                    consume(dashes + 3)
                    return true
                }

                private fun declaration(): Boolean {
                    begins("<!--")?.let {
                        return if (it) comment() else false
                    }
                    if (buf.startsWith("<![", pos)) {
                        if (open.isEmpty()) invalid(pos + 2)
                        if (buf.length - pos < 9) return false
                        for (i in 3 until 9) if (buf[pos + i] != "<![CDATA["[i]) invalid(pos + i)
                        consume(pos + 9)
                        inCdata = true
                        return true
                    }
                    begins("<!DOCTYPE")?.let {
                        if (!it) return false
                        if (rootSeen || doctypeSeen) invalid(pos + 2)
                        return doctype()
                    }
                    invalid(pos + 2)
                }

                /**
                 * The `>` or `[` that ends what begins at `from`, past what is quoted; -1 when it
                 * is not there yet.
                 */
                private fun past(from: Int, ends: String): Int {
                    var i = from
                    var quote = ' '
                    while (i < buf.length) {
                        val c = buf[i]
                        if (quote != ' ') {
                            if (c == quote) quote = ' '
                        } else if (c == '"' || c == '\'') quote = c else if (c in ends) return i
                        i++
                    }
                    return -1
                }

                private fun doctype(): Boolean {
                    val end = past(pos + 9, "[>")
                    if (end < 0) return false
                    val found =
                        DOCTYPE.matchEntire(buf.substring(pos + 9, end))
                            ?: fail("syntax error", 2, pos)
                    val (name, system1, public, system2) = found.destructured
                    val system =
                        listOf(found.groups[2], found.groups[4]).firstNotNullOfOrNull {
                            it?.value?.cut(1, -1)
                        }
                    val publicId = found.groups[3]?.value?.cut(1, -1)
                    val subset = buf[end] == '['
                    doctypeSeen = true
                    if (system != null) lenient = true
                    flush()
                    consume(end + 1)
                    inSubset = subset
                    StartDoctypeDeclHandler?.invoke(name, system, publicId, if (subset) 1 else 0)
                    return true
                }

                private fun subset(): Boolean {
                    val c = buf[pos]
                    if (c in " \t\n") {
                        consume(blanks(pos, buf.length))
                        return true
                    }
                    if (c == ']') {
                        val end = blanks(pos + 1, buf.length)
                        if (end == buf.length) return false
                        if (buf[end] != '>') fail("syntax error", 2, end)
                        consume(end + 1)
                        inSubset = false
                        return true
                    }
                    if (c == '%') {
                        val end = nameEnd(buf, pos + 1, buf.length)
                        if (end == buf.length) return false
                        if (buf[end] != ';') invalid(end)
                        lenient = true
                        consume(end + 1)
                        return true
                    }
                    if (c != '<' || pos + 1 >= buf.length)
                        return if (c == '<') false else invalid(pos)
                    if (buf[pos + 1] == '?') return instruction()
                    begins("<!--")?.let {
                        return if (it) comment() else false
                    }
                    if (buf[pos + 1] != '!') invalid(pos + 1)
                    val end = past(pos + 2, ">")
                    if (end < 0) return false
                    val said = buf.substring(pos + 2, end)
                    val entity = ENTITY.matchEntire(said)
                    if (entity != null) declare(entity, pos)
                    else if (!OTHER_DECL.containsMatchIn(said)) fail("syntax error", 2, pos)
                    consume(end + 1)
                    return true
                }

                private fun declare(m: MatchResult, at: Int) {
                    val parameter = m.groups[1] != null
                    val name = m.groupValues[2]
                    val literal = m.groups[3]?.value?.cut(1, -1)
                    val public = m.groups[4]?.value?.cut(1, -1)
                    val system = (m.groups[5] ?: m.groups[6])?.value?.cut(1, -1)
                    val notation = m.groups[7]?.value
                    val value = literal?.let {
                        CHARREF.replace(it) { r -> character(r.groupValues[1], at)!! }
                    }
                    if (!parameter && name !in entities && name !in external) {
                        if (entities.size + external.size == MOST_NAMES)
                            fail("too many entities", 1, at)
                        if (value != null) entities[name] = value
                        else if (notation == null) external[name] = system to public
                    }
                    EntityDeclHandler?.invoke(
                        name,
                        if (parameter) 1 else 0,
                        value,
                        null,
                        system,
                        public,
                        notation,
                    )
                }

                private fun endTag(): Boolean {
                    val close = buf.indexOf(">", pos + 2)
                    val named = nameEnd(buf, pos + 2, buf.length)
                    if (named == pos + 2 && named < buf.length) invalid(named)
                    if (close < 0) return false
                    if (blanks(named, close) != close) invalid(blanks(named, close))
                    val name = buf.substring(pos + 2, named)
                    if (open.isEmpty() || open.last().first != name) {
                        if (open.isEmpty()) invalid(pos + 1)
                        fail("mismatched tag", 7, pos + 2)
                    }
                    flush()
                    val told = leave()
                    consume(close + 1)
                    EndElementHandler?.invoke(told)
                    return true
                }

                /** The innermost element ends, and with it what it named. Its name as told. */
                private fun leave(): String {
                    if (namespaceSeparator != null)
                        around.removeLast()?.forEach { (prefix, was) ->
                            if (was == null) spaces.remove(prefix) else spaces[prefix] = was
                        }
                    return open.removeLast().second
                }

                private fun startTag(): Boolean {
                    val named = nameEnd(buf, pos + 1, buf.length)
                    if (named == pos + 1) invalid(named)
                    val close = past(pos + 1, ">")
                    val limit = if (close < 0) buf.length else close
                    var i = named
                    val attrs = LinkedHashMap<String, String>()
                    var empty = false
                    while (i < limit) {
                        val from = blanks(i, limit)
                        if (from == limit) {
                            i = from
                            break
                        }
                        if (buf[from] == '/') {
                            if (from + 1 == buf.length) return false
                            if (buf[from + 1] != '>') invalid(from + 1)
                            empty = true
                            i = from + 1
                            break
                        }
                        if (from == i) invalid(from)
                        val key = nameEnd(buf, from, limit)
                        if (key == from) invalid(from)
                        var at = blanks(key, limit)
                        if (at == buf.length) return false
                        if (buf[at] != '=') invalid(at)
                        at = blanks(at + 1, limit)
                        if (at == buf.length) return false
                        val quote = buf[at]
                        if (quote != '"' && quote != '\'') invalid(at)
                        var end = at + 1
                        while (end < buf.length && buf[end] != quote) {
                            if (buf[end] == '<') invalid(end)
                            end++
                        }
                        if (end == buf.length) return false
                        val name = buf.substring(from, key)
                        if (name in attrs) fail("duplicate attribute", 8, from)
                        if (attrs.size == MOST_NAMES) fail("too many attributes", 1, from)
                        attrs[name] = value(at + 1, end)
                        i = end + 1
                    }
                    if (close < 0) return false
                    if (rootSeen && open.isEmpty()) fail("junk after document element", 9, pos)
                    if (open.size == MOST_DEEP) fail("too many elements in each other", 1, pos)
                    val written = buf.substring(pos + 1, named)
                    var told = written
                    var given: MutableMap<String, String> = attrs
                    if (namespaceSeparator != null) {
                        var own: MutableList<Pair<String, String?>>? = null
                        for ((k, v) in attrs) {
                            if (k != "xmlns" && !k.startsWith("xmlns:")) continue
                            val prefix = if (k == "xmlns") "" else k.substring(6)
                            own = own ?: mutableListOf()
                            own.add(prefix to spaces.put(prefix, v))
                        }
                        around.add(own)
                        if (spaces.size > MOST_NAMES) fail("too many namespaces", 1, pos)
                        told = expand(written, element = true, at = pos)
                        given = LinkedHashMap()
                        for ((k, v) in attrs) {
                            if (k == "xmlns" || k.startsWith("xmlns:")) continue
                            if (given.put(expand(k, element = false, at = pos), v) != null)
                                fail("duplicate attribute", 8, pos)
                        }
                    }
                    flush()
                    rootSeen = true
                    open.add(written to told)
                    consume(close + 1)
                    StartElementHandler?.invoke(told, given)
                    if (empty) {
                        flush()
                        leave()
                        EndElementHandler?.invoke(told)
                    }
                    return true
                }

                private fun expand(name: String, element: Boolean, at: Int): String {
                    val colon = name.indexOf(':')
                    val prefix = if (colon < 0) "" else name.substring(0, colon)
                    if (colon < 0 && !element) return name
                    val space = spaces[prefix]
                    if (space.isNullOrEmpty())
                        return if (colon < 0) name else fail("unbound prefix", 27, at)
                    return space + namespaceSeparator + name.substring(colon + 1)
                }

                /**
                 * An attribute's value: blanks written as they are become spaces, what is referred
                 * to is put in.
                 */
                private fun value(from: Int, to: Int): String {
                    val out = StringBuilder()
                    var i = from
                    while (i < to) {
                        val c = buf[i]
                        if (c == '&') {
                            val j = referenceEnd(i, to)
                            if (j >= to || buf[j] != ';' || j == i + 1) invalid(j)
                            val name = buf.substring(i + 1, j)
                            val known = character(name, i)
                            if (known != null) out.append(known)
                            else if (name in entities) out.append(expansion(name, i))
                            else if (name in external)
                                fail("reference to external entity in attribute", 16, i)
                            else if (!lenient) fail("undefined entity", 11, i)
                            i = j + 1
                            continue
                        }
                        if (c < ' ' && c != '\t' && c != '\n' || c >= '\uFFFE') invalid(i)
                        out.append(if (c == '\t' || c == '\n') ' ' else c)
                        i++
                    }
                    return out.toString()
                }
            }

            private enum class Reads {
                UTF8,
                UTF16LE,
                UTF16BE,
                LATIN1,
                ASCII,
            }

            private const val MORE = -2
            private const val WRONG = -1
            private const val XML_SPACE = "http://www.w3.org/XML/1998/namespace"

            /**
             * How deep elements may stand in each other. Expat has no such end; here it is the one of
             * `json`. A device's description has some 10, a feed some 5.
             */
            private const val MOST_DEEP = 1000

            /**
             * How many attributes an element may have, how many entities a document may declare, and
             * how many prefixes may stand for something at one place. Expat has no such end. Devices
             * and feeds have a few, seldom more than 20.
             */
            private const val MOST_NAMES = 256
            private val PREDEFINED =
                mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")
            private val MANY_BYTES =
                setOf(
                    "shift-jis",
                    "shiftjis",
                    "sjis",
                    "windows-31j",
                    "cp932",
                    "euc-jp",
                    "euc-kr",
                    "gb2312",
                    "gbk",
                    "gb18030",
                    "big5",
                    "big5hkscs",
                    "cp949",
                    "cp950",
                    "johab",
                    "iso-2022-jp",
                    "iso-2022-kr",
                    "hz",
                )
            private val OTHERS =
                Regex("windows-125\\d|cp125\\d|iso-?8859-([1-9]|1[013456])|koi8-[ru]")
            private val ENCODING = Regex("""encoding\s*=\s*(["'])([A-Za-z][A-Za-z0-9._\-]*)\1""")
            private val XML_DECL =
                Regex(
                    """[ \t\n]+version[ \t\n]*=[ \t\n]*("[\w.:\-]+"|'[\w.:\-]+')([ \t\n]+encoding[ \t\n]*=[ \t\n]*("[A-Za-z][\w.\-]*"|'[A-Za-z][\w.\-]*'))?([ \t\n]+standalone[ \t\n]*=[ \t\n]*("(yes|no)"|'(yes|no)'))?[ \t\n]*"""
                )
            private const val LITERAL = """"[^"]*"|'[^']*'"""
            private val DOCTYPE =
                Regex(
                    """[ \t\n]+([^ \t\n\[>"']+)(?:[ \t\n]+(?:SYSTEM[ \t\n]+($LITERAL)|PUBLIC[ \t\n]+($LITERAL)[ \t\n]+($LITERAL)))?[ \t\n]*"""
                )
            private val ENTITY =
                Regex(
                    """ENTITY[ \t\n]+(%[ \t\n]+)?([^ \t\n"'%]+)[ \t\n]+(?:($LITERAL)|(?:PUBLIC[ \t\n]+($LITERAL)[ \t\n]+($LITERAL)|SYSTEM[ \t\n]+($LITERAL))(?:[ \t\n]+NDATA[ \t\n]+([^ \t\n]+))?)[ \t\n]*"""
                )
            private val OTHER_DECL = Regex("""^(ELEMENT|ATTLIST|NOTATION)[ \t\n]""")
            private val CHARREF = Regex("&(#[0-9]+|#x[0-9a-fA-F]+);")
        }
    }

    object etree {
        object ElementTree {
            class ParseError(words: String, val code: Int, val position: Pair<Int, Int>) :
                Exception(words)

            /** An element: its children by iterating over it, its attributes in [attrib]. */
            class Element(
                val tag: String,
                val attrib: MutableMap<String, String> = LinkedHashMap(),
            ) : Iterable<Element> {
                var text: String? = null
                var tail: String? = null
                private val children = mutableListOf<Element>()

                val size: Int
                    get() = children.size

                override fun iterator(): Iterator<Element> = children.iterator()

                operator fun get(index: Int): Element =
                    children[if (index < 0) index + children.size else index]

                fun append(child: Element) {
                    children.add(child)
                }

                fun get(key: String, default: String? = null): String? = attrib[key] ?: default

                /** This element and all under it, in the order of the document. */
                fun iter(tag: String? = null): Sequence<Element> = sequence {
                    val left = ArrayDeque<Element>()
                    left.add(this@Element)
                    while (left.isNotEmpty()) {
                        val e = left.removeLast()
                        if (tag == null || tag == "*" || e.tag == tag) yield(e)
                        for (i in e.children.indices.reversed()) left.add(e.children[i])
                    }
                }

                fun itertext(): Sequence<String> = sequence {
                    val left = ArrayDeque<Any>()
                    left.add(this@Element)
                    while (left.isNotEmpty()) {
                        val e = left.removeLast()
                        if (e is String) yield(e)
                        else if (e is Element) {
                            for (i in e.children.indices.reversed()) {
                                e.children[i].tail?.let { if (it.isNotEmpty()) left.add(it) }
                                left.add(e.children[i])
                            }
                            e.text?.let { if (it.isNotEmpty()) left.add(it) }
                        }
                    }
                }

                fun find(path: String, namespaces: Map<String, String>? = null): Element? =
                    select(path, namespaces).firstOrNull()

                fun findall(
                    path: String,
                    namespaces: Map<String, String>? = null,
                ): MutableList<Element> = select(path, namespaces).toMutableList()

                fun findtext(
                    path: String,
                    default: String? = null,
                    namespaces: Map<String, String>? = null,
                ): String? {
                    val found = find(path, namespaces) ?: return default
                    return found.text ?: ""
                }

                /**
                 * The path language: names, `*`, `.`, `//`, `[@a]`, `[@a='v']`, `[name]`,
                 * `[name='v']`, `[3]`.
                 */
                private fun select(
                    path: String,
                    namespaces: Map<String, String>?,
                ): Sequence<Element> {
                    if (path.startsWith("/"))
                        throw ValueError("cannot use absolute path on element")
                    var found = sequenceOf(this)
                    var deep = false
                    for (step in
                        STEP.findAll(if (path.endsWith("/")) "$path*" else path).map {
                            it.groupValues[1]
                        }) {
                        if (step.isEmpty()) {
                            deep = true
                            continue
                        }
                        val m = PART.matchEntire(step) ?: throw ValueError("invalid path")
                        val name = qualified(m.groupValues[1], namespaces)
                        val all = deep
                        deep = false
                        if (name != ".") {
                            found = found.flatMap { e ->
                                (if (all) e.iter().drop(1) else e.children.asSequence()).filter {
                                    name == "*" || it.tag == name
                                }
                            }
                        }
                        for (p in
                            PREDICATE.findAll(m.groupValues[2]).map {
                                it.groupValues[1].trim()
                            }) found = only(found, p, namespaces)
                    }
                    return found
                }

                private fun only(
                    found: Sequence<Element>,
                    p: String,
                    namespaces: Map<String, String>?,
                ): Sequence<Element> {
                    p.toIntOrNull()?.let {
                        return found.drop(it - 1).take(1)
                    }
                    val m = TEST.matchEntire(p) ?: throw ValueError("invalid predicate")
                    val attribute = m.groupValues[1] == "@"
                    val name = qualified(m.groupValues[2], namespaces)
                    val value = (m.groups[3] ?: m.groups[4])?.value
                    return found.filter { e ->
                        if (attribute)
                            (if (value == null) name in e.attrib else e.attrib[name] == value)
                        else
                            e.children.any {
                                it.tag == name &&
                                    (value == null || it.itertext().joinToString("") == value)
                            }
                    }
                }

                private fun qualified(name: String, namespaces: Map<String, String>?): String {
                    if (name.startsWith("{"))
                        return if (name.startsWith("{}")) name.substring(2) else name
                    val colon = name.indexOf(':')
                    if (colon < 0)
                        return namespaces?.get("")?.let {
                            if (name == "*" || name == ".") name else "{$it}$name"
                        } ?: name
                    val space =
                        namespaces?.get(name.substring(0, colon))
                            ?: throw ValueError(
                                "prefix '${name.substring(0, colon)}' not found in prefix map"
                            )
                    return "{$space}${name.substring(colon + 1)}"
                }

                override fun toString() = "<Element ${repr(tag)}>"

                private companion object {
                    val STEP = Regex("""(?:^|/)((?:\{[^}]*}|\[[^]]*]|[^/\[{])*)""")
                    val PART = Regex("""((?:\{[^}]*})?[^\[{]+)((?:\[[^]]*])*)""")
                    val PREDICATE = Regex("""\[([^]]*)]""")
                    val TEST =
                        Regex("""(@?)((?:\{[^}]*})?[^=\s@{]+)(?:\s*=\s*(?:'([^']*)'|"([^"]*)"))?""")
                }
            }

            fun fromstring(text: ByteArray): Element = parsed(text, null)

            fun fromstring(text: String): Element = parsed(text.encode(), "utf-8")

            private fun parsed(data: ByteArray, encoding: String?): Element {
                val open = mutableListOf<Element>()
                var root: Element? = null
                var last: Element? = null
                var ended = false
                val words = StringBuilder()
                fun name(x: String) = if ('}' in x) "{$x" else x
                fun put() {
                    if (words.isEmpty()) return
                    val to = last!!
                    if (ended) to.tail = words.toString() else to.text = words.toString()
                    words.clear()
                }
                val p = parsers.expat.ParserCreate(encoding, "}")
                p.refuseSkipped = true
                p.StartElementHandler = { tag, attrs ->
                    put()
                    val e =
                        Element(
                            name(tag),
                            attrs.entries.associateTo(LinkedHashMap()) { name(it.key) to it.value },
                        )
                    if (open.isEmpty()) root = e else open.last().append(e)
                    open.add(e)
                    last = e
                    ended = false
                }
                p.EndElementHandler = { _ ->
                    put()
                    last = open.removeLast()
                    ended = true
                }
                p.CharacterDataHandler = { words.append(it) }
                try {
                    p.Parse(data, true)
                } catch (e: parsers.expat.ExpatError) {
                    throw ParseError(e.message!!, e.code, e.lineno to e.offset)
                }
                return root!!
            }
        }
    }

    object sax {
        object saxutils {
            fun escape(data: String, entities: Map<String, String> = emptyMap()): String =
                entities.entries.fold(
                    data.replace("&", "&amp;").replace(">", "&gt;").replace("<", "&lt;")
                ) { s, (k, v) ->
                    s.replace(k, v)
                }

            fun unescape(data: String, entities: Map<String, String> = emptyMap()): String =
                entities.entries
                    .fold(data.replace("&lt;", "<").replace("&gt;", ">")) { s, (k, v) ->
                        s.replace(k, v)
                    }
                    .replace("&amp;", "&")
        }
    }
}
