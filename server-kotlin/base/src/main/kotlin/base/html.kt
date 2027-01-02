/** Python's `html`, `html.parser` and `html.entities`, as CPython 3.14 reads broken pages. */
package base

/** The text of one code point, also beyond the first 65 thousand. */
fun codePointText(n: Int): String =
    if (n in ONES.indices) ONES[n]
    else if (n < 0x10000) n.toChar().toString()
    else
        charArrayOf(
                (0xD800 + (n - 0x10000 shr 10)).toChar(),
                (0xDC00 + (n - 0x10000 and 0x3FF)).toChar(),
            )
            .concatToString()

/** The usual ones, made once. */
private val ONES = Array(0x180) { it.toChar().toString() }

object html {
    fun escape(s: String, quote: Boolean = true): String {
        val out = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        return if (quote) out.replace("\"", "&quot;").replace("'", "&#x27;") else out
    }

    fun unescape(s: String): String =
        if ('&' !in s) s else CHARREF.replace(s) { replaced(it.groupValues[1]) }

    private val CHARREF = Regex("&(#[0-9]+;?|#[xX][0-9a-fA-F]+;?|[^\t\n\u000c <&#;]{1,32};?)")

    private fun replaced(s: String): String {
        if (s[0] != '#') {
            entities.html5[s]?.let {
                return it
            }
            for (x in s.length - 1 downTo 2) entities.html5[s.substring(0, x)]?.let {
                return it + s.substring(x)
            }
            return "&$s"
        }
        val hex = s[1] == 'x' || s[1] == 'X'
        val digits = s.substring(if (hex) 2 else 1).trimEnd(';')
        if (!hex && digits.length > 4300)
            throw ValueError(
                "Exceeds the limit (4300 digits) for integer string conversion: value has ${digits.length} digits; use sys.set_int_max_str_digits() to increase the limit"
            )
        val short = digits.trimStart('0')
        val num =
            if (short.length > 8) Long.MAX_VALUE
            else if (short.isEmpty()) 0 else short.toLong(if (hex) 16 else 10)
        INVALID_CHARREFS[num]?.let {
            return it
        }
        if (num in 0xD800..0xDFFF || num > 0x10FFFF) return "\uFFFD"
        val n = num.toInt()
        if (
            n in 1..8 ||
                n in 0xe..0x1f ||
                n in 0x7f..0x9f ||
                n in 0xfdd0..0xfdef ||
                n == 0xb ||
                n and 0xfffe == 0xfffe
        )
            return ""
        return codePointText(n)
    }

    // 0x80 to 0x9f are read as Windows wrote them
    private val INVALID_CHARREFS: Map<Long, String> =
        mapOf(0L to "\uFFFD", 0x0dL to "\r") +
            "\u20ac\u0081\u201a\u0192\u201e\u2026\u2020\u2021\u02c6\u2030\u0160\u2039\u0152\u008d\u017d\u008f\u0090\u2018\u2019\u201c\u201d\u2022\u2013\u2014\u02dc\u2122\u0161\u203a\u0153\u009d\u017e\u0178"
                .withIndex()
                .associate { (i, c) -> 0x80L + i to c.toString() }

    object entities {
        /** Each named character: "amp;" and, for the old ones, "amp". */
        val html5: Map<String, String> by lazy {
            HTML5_ENTITIES.asSequence()
                .flatMap { it.splitToSequence(',') }
                .filter { it.isNotEmpty() }
                .associate { entry ->
                    val parts = entry.split(" ")
                    parts[0] to parts.drop(1).joinToString("") { codePointText(it.toInt(16)) }
                }
        }
    }

    object parser {
        /**
         * `html.parser.HTMLParser`. A tag's attributes are pairs of name and value; the value is
         * null when none was written.
         *
         * @param convertCharrefs whether `&amp;` and the like come as their characters in
         *   [handleData].
         */
        open class HTMLParser(val convertCharrefs: Boolean = true, val scripting: Boolean = false) {
            var rawdata = ""
            var lasttag = "???"
            var cdataElem: String? = null
            private var interesting = NORMAL
            private var supportCdata = true
            private var escapable = true

            fun reset() {
                rawdata = ""
                lasttag = "???"
                clearCdataMode()
                supportCdata = true
            }

            fun feed(data: String) {
                rawdata += data
                goahead(false)
            }

            fun close() = goahead(true)

            private var starttagText: String? = null

            fun getStarttagText(): String? = starttagText

            fun setCdataMode(elem: String, escapable: Boolean = false) {
                val name = elem.lowercase()
                cdataElem = name
                this.escapable = escapable
                // only the ASCII letters count in either case: IGNORE_CASE would also take the long
                // s for an s
                val letters =
                    name
                        .map { if (it in 'a'..'z') "[$it${it.uppercaseChar()}]" else it.toString() }
                        .joinToString("")
                val end = "</$letters(?=[\t\n\r\u000c />])"
                interesting =
                    if (name == "plaintext") Regex("\\z")
                    else if (escapable && !convertCharrefs) Regex("&|$end") else Regex(end)
            }

            fun clearCdataMode() {
                interesting = NORMAL
                cdataElem = null
                escapable = true
            }

            fun _setSupportCdata(flag: Boolean = true) {
                supportCdata = flag
            }

            private fun data(from: Int, to: Int, raw: String) =
                handleData(
                    if (convertCharrefs && escapable) unescape(raw.substring(from, to))
                    else raw.substring(from, to)
                )

            private fun goahead(end: Boolean) {
                val raw = rawdata
                var i = 0
                val n = raw.length
                while (i < n) {
                    var j: Int
                    if (convertCharrefs && cdataElem == null) {
                        j = raw.indexOf('<', i)
                        if (j < 0) {
                            // a reference that may be cut in half at the end waits for the rest
                            val amp = raw.lastIndexOf('&')
                            if (
                                amp >= maxOf(i, n - 34) &&
                                    (amp until n).none { raw[it] in "\t\n\r\u000c ;" }
                            )
                                break
                            j = n
                        }
                    } else {
                        val match = interesting.find(raw, i)
                        if (match != null) j = match.range.first
                        else {
                            if (cdataElem != null) break
                            j = n
                        }
                    }
                    if (i < j) data(i, j, raw)
                    i = j
                    if (i == n) break
                    if (raw[i] == '<') {
                        var k: Int
                        if (letterAt(raw, i + 1)) k = parseStarttag(i)
                        else if (raw.startsWith("</", i)) k = parseEndtag(i)
                        else if (raw.startsWith("<!--", i)) k = parseComment(i)
                        else if (raw.startsWith("<?", i)) k = parsePi(i)
                        else if (raw.startsWith("<!", i)) k = parseHtmlDeclaration(i)
                        else if (i + 1 < n || end) {
                            handleData("<")
                            k = i + 1
                        } else break
                        if (k < 0) {
                            if (!end) break
                            atTheEnd(raw, i)
                            k = n
                        }
                        i = k
                    } else if (raw.startsWith("&#", i)) {
                        val match = at(CHARREF_END, raw, i)
                        if (match != null) {
                            handleCharref(match.value.substring(2, match.value.length - 1))
                            var k = match.range.last + 1
                            if (raw[k - 1] != ';') k--
                            i = k
                            continue
                        }
                        if (at(INCOMPLETE_CHARREF, raw, i) != null) {
                            if (end) {
                                handleCharref(raw.substring(i + 2))
                                i = n
                                break
                            }
                            break
                        } else if (i + 3 < n) {
                            handleData("&#")
                            i += 2
                        } else break
                    } else if (raw[i] == '&') {
                        val match = at(ENTITYREF, raw, i)
                        if (match != null) {
                            handleEntityref(match.groupValues[1])
                            var k = match.range.last + 1
                            if (raw[k - 1] != ';') k--
                            i = k
                            continue
                        }
                        if (at(INCOMPLETE, raw, i) != null) {
                            if (end) {
                                handleEntityref(raw.substring(i + 1))
                                i = n
                                break
                            }
                            break
                        } else if (i + 1 < n) {
                            handleData("&")
                            i += 1
                        } else break
                    } else throw AssertionError("interesting.search() lied")
                }
                if (end && i < n) {
                    data(i, n, raw)
                    i = n
                }
                rawdata = raw.substring(i)
            }

            /** What was begun with `<` and never ended. */
            private fun atTheEnd(raw: String, i: Int) {
                val n = raw.length
                if (letterAt(raw, i + 1)) {
                    // a start tag that never ends is dropped
                } else if (raw.startsWith("</", i)) {
                    if (i + 2 == n) handleData("</")
                    else if (!letterAt(raw, i + 2)) handleComment(raw.substring(i + 2))
                } else if (raw.startsWith("<!--", i)) {
                    var j = n
                    for (suffix in listOf("--!", "--", "-")) {
                        if (n - suffix.length >= i + 4 && raw.endsWith(suffix)) {
                            j -= suffix.length
                            break
                        }
                    }
                    handleComment(raw.substring(i + 4, j))
                } else if (raw.startsWith("<![CDATA[", i) && supportCdata)
                    unknownDecl(raw.substring(i + 3))
                else if (raw.regionMatches(i, "<!doctype", 0, 9, ignoreCase = true))
                    handleDecl(raw.substring(i + 2))
                else if (raw.startsWith("<!", i)) handleComment(raw.substring(i + 2))
                else if (raw.startsWith("<?", i)) handlePi(raw.substring(i + 2))
                else throw AssertionError("we should not get here!")
            }

            private fun parseHtmlDeclaration(i: Int): Int {
                val raw = rawdata
                if (raw.startsWith("<!--", i)) return parseComment(i)
                if (raw.startsWith("<![CDATA[", i) && supportCdata) {
                    val j = raw.indexOf("]]>", i + 9)
                    if (j < 0) return -1
                    unknownDecl(raw.substring(i + 3, j))
                    return j + 3
                }
                if (raw.regionMatches(i, "<!doctype", 0, 9, ignoreCase = true)) {
                    val gt = raw.indexOf('>', i + 9)
                    if (gt == -1) return -1
                    handleDecl(raw.substring(i + 2, gt))
                    return gt + 1
                }
                return parseBogusComment(i)
            }

            private fun parseComment(i: Int): Int {
                val match =
                    COMMENT_CLOSE.find(rawdata, i + 4)
                        ?: at(COMMENT_ABRUPT, rawdata, i + 4)
                        ?: return -1
                handleComment(rawdata.substring(i + 4, match.range.first))
                return match.range.last + 1
            }

            private fun parseBogusComment(i: Int): Int {
                val pos = rawdata.indexOf('>', i + 2)
                if (pos == -1) return -1
                handleComment(rawdata.substring(i + 2, pos))
                return pos + 1
            }

            private fun parsePi(i: Int): Int {
                val j = rawdata.indexOf('>', i + 2)
                if (j < 0) return -1
                handlePi(rawdata.substring(i + 2, j))
                return j + 1
            }

            private fun parseStarttag(i: Int): Int {
                starttagText = null
                val raw = rawdata
                val endpos = tagEnd(raw, i + 1)
                if (endpos < 0) return endpos
                starttagText = raw.substring(i, endpos)
                val attrs = mutableListOf<Pair<String, String?>>()
                val name = nameEnd(raw, i + 1)
                var k = skipped(raw, name)
                val tag = raw.substring(i + 1, name).lowercase()
                lasttag = tag
                while (k < endpos) {
                    val found = attribute(raw, k) ?: break
                    var value = found.value
                    if (
                        value != null &&
                            value.length >= 1 &&
                            (value.first() == '\'' && value.last() == '\'' ||
                                value.first() == '"' && value.last() == '"')
                    )
                        value = if (value.length < 2) "" else value.substring(1, value.length - 1)
                    if (value != null && value.isNotEmpty()) value = unescapeAttrvalue(value)
                    attrs.add(found.name.lowercase() to value)
                    k = found.end
                }
                val end = raw.substring(minOf(k, endpos), endpos).strip()
                if (end != ">" && end != "/>") {
                    handleData(raw.substring(i, endpos))
                    return endpos
                }
                if (end.endsWith("/>")) handleStartendtag(tag, attrs)
                else {
                    handleStarttag(tag, attrs)
                    if (
                        tag in CDATA_CONTENT_ELEMENTS ||
                            scripting && tag == "noscript" ||
                            tag == "plaintext"
                    )
                        setCdataMode(tag, escapable = false)
                    else if (tag in RCDATA_CONTENT_ELEMENTS) setCdataMode(tag, escapable = true)
                }
                return endpos
            }

            private fun parseEndtag(i: Int): Int {
                val raw = rawdata
                if (raw.indexOf('>', i + 2) < 0) return -1
                if (!letterAt(raw, i + 2))
                    return if (raw.startsWith(">", i + 2)) i + 3 else parseBogusComment(i)
                val j = tagEnd(raw, i + 2)
                if (j < 0) return -1
                handleEndtag(raw.substring(i + 2, nameEnd(raw, i + 2)).lowercase())
                clearCdataMode()
                return j
            }

            open fun handleStartendtag(tag: String, attrs: List<Pair<String, String?>>) {
                handleStarttag(tag, attrs)
                handleEndtag(tag)
            }

            open fun handleStarttag(tag: String, attrs: List<Pair<String, String?>>) {}

            open fun handleEndtag(tag: String) {}

            open fun handleCharref(name: String) {}

            open fun handleEntityref(name: String) {}

            open fun handleData(data: String) {}

            open fun handleComment(data: String) {}

            open fun handleDecl(decl: String) {}

            open fun handlePi(data: String) {}

            open fun unknownDecl(data: String) {}

            // A tag is gone through by hand: Java's regular expressions use up the stack on a long
            // one

            private class Attribute(val name: String, val value: String?, val end: Int)

            private fun letterAt(s: String, i: Int) =
                i < s.length && (s[i] in 'a'..'z' || s[i] in 'A'..'Z')

            private fun blank(c: Char) =
                c == '\t' || c == '\n' || c == '\r' || c == '\u000c' || c == ' '

            private fun blanks(s: String, from: Int): Int {
                var i = from
                while (i < s.length && blank(s[i])) i++
                return i
            }

            private fun blanksAndSlashes(s: String, from: Int): Int {
                var i = from
                while (i < s.length && (blank(s[i]) || s[i] == '/')) i++
                return i
            }

            private fun nameEnd(s: String, from: Int): Int {
                var i = from
                while (i < s.length && !blank(s[i]) && s[i] != '/' && s[i] != '>') i++
                return i
            }

            /** Blanks, and a `/` that does not close the tag. */
            private fun skipped(s: String, from: Int): Int {
                var i = from
                while (
                    i < s.length && (blank(s[i]) || s[i] == '/' && !s.startsWith(">", i + 1))
                ) i++
                return i
            }

            /** Where the attribute's name that begins at `i` ends, or -1 when none begins there. */
            private fun attrName(s: String, i: Int): Int {
                if (
                    i >= s.length ||
                        i == 0 ||
                        !(blank(s[i - 1]) || s[i - 1] in "'\"/") ||
                        blank(s[i]) ||
                        s[i] == '/' ||
                        s[i] == '>'
                )
                    return -1
                var j = i + 1
                while (
                    j < s.length && !blank(s[j]) && s[j] != '/' && s[j] != '=' && s[j] != '>'
                ) j++
                return j
            }

            /**
             * `blanks = blanks value` from `i`: where the value begins and ends, or null when there
             * is none.
             */
            private fun attrValue(s: String, i: Int): Pair<Int, Int>? {
                val equals = blanks(s, i)
                if (equals >= s.length || s[equals] != '=') return null
                val from = blanks(s, equals + 1)
                if (from < s.length && (s[from] == '\'' || s[from] == '"')) {
                    val close = s.indexOf(s[from], from + 1)
                    if (close >= 0) return from to close + 1
                    return if (from > equals + 1) from - 1 to from - 1 else null
                }
                var j = from
                while (j < s.length && s[j] != '>' && !blank(s[j])) j++
                return from to j
            }

            private fun attribute(s: String, i: Int): Attribute? {
                val name = attrName(s, i)
                if (name < 0) return null
                val value = attrValue(s, name)
                return Attribute(
                    s.substring(i, name),
                    value?.let { s.substring(it.first, it.second) },
                    skipped(s, value?.second ?: name),
                )
            }

            /**
             * Where the tag whose name begins at `from` is over, its `>` included, or -1 when it is
             * not yet.
             */
            private fun tagEnd(s: String, from: Int): Int {
                var i = blanksAndSlashes(s, nameEnd(s, from))
                while (true) {
                    val name = attrName(s, i)
                    if (name < 0) break
                    i = blanksAndSlashes(s, attrValue(s, name)?.second ?: name)
                }
                return if (i < s.length && s[i] == '>') i + 1 else -1
            }

            private fun at(pattern: Regex, s: String, i: Int): MatchResult? = pattern.matchAt(s, i)

            private fun unescapeAttrvalue(s: String): String =
                if ('&' !in s) s
                else
                    ATTR_CHARREF.replace(s) {
                        val ref = it.value
                        if (
                            ref.startsWith("&#") ||
                                !ref.endsWith("=") && ref.substring(1) in entities.html5
                        )
                            unescape(ref)
                        else ref
                    }

            companion object {
                val CDATA_CONTENT_ELEMENTS =
                    listOf("script", "style", "xmp", "iframe", "noembed", "noframes")
                val RCDATA_CONTENT_ELEMENTS = listOf("textarea", "title")
                private val NORMAL = Regex("[&<]")
                private val INCOMPLETE = Regex("&[a-zA-Z#]")
                private val ENTITYREF = Regex("&([a-zA-Z][-.a-zA-Z0-9]*)[^a-zA-Z0-9]")
                private val CHARREF_END = Regex("&#(?:[0-9]+|[xX][0-9a-fA-F]+)[^0-9a-fA-F]")
                private val INCOMPLETE_CHARREF = Regex("&#(?:[0-9]|[xX][0-9a-fA-F])")
                private val ATTR_CHARREF =
                    Regex("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z][a-zA-Z0-9]*)[;=]?")
                private val COMMENT_CLOSE = Regex("--!?>")
                private val COMMENT_ABRUPT = Regex("-?>")
            }
        }
    }
}
