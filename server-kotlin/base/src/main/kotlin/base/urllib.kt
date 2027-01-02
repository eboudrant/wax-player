/**
 * Python's `urllib`: addresses taken apart and put together, and asking there.
 *
 * Only http and https are asked. Python knows ftp, file and data too: here they are a URLError, as any word it does not know. A proxy is taken from
 * `http_proxy`, `https_proxy` and `no_proxy`; Python on macOS would look into the system's settings as well.
 */
package base

object urllib {
    object parse {
        // the kinds that can be told from a page on, that have a host, and that have a part behind a ;
        private val RELATIVE = " ftp http gopher nntp imap wais file https shttp mms prospero rtsp rtsps rtspu sftp svn svn+ssh ws wss".split(" ", -1)
        private val NETLOC = RELATIVE + "telnet snews rsync nfs git git+ssh itms-services".split(" ", -1)
        private val PARAMS = " ftp hdl prospero http imap https shttp rtsp rtsps rtspu sip sips mms sftp tel".split(" ", -1)
        private val KIND = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
        private val SPACE = (0..32).map { it.toChar() }.joinToString("")

        /** What the part between `//` and the path says. */
        interface Netloc {
            val netloc: String
            private val before: String? get() = netloc.rpartition("@").let { (user, at, _) -> if (at.isEmpty()) null else user }
            private val after: Pair<String, String>
                get() {
                    val info = netloc.rpartition("@").third
                    val (_, open, inside) = info.partition("[")
                    if (open.isEmpty()) return info.partition(":").let { it.first to it.third }
                    return inside.partition("]").let { (host, _, rest) -> host to rest.partition(":").third }
                }

            val username: String? get() = before?.partition(":")?.first
            val password: String? get() = before?.partition(":")?.let { (_, colon, p) -> if (colon.isEmpty()) null else p }

            /** In small letters; the interface behind a % as it is. */
            val hostname: String? get() = after.first.ifEmpty { null }?.partition("%")?.let { (host, percent, zone) -> host.lower() + percent + zone }

            /** ValueError when it is no number, or none of a port. */
            val port: Int?
                get() {
                    val p = after.second.ifEmpty { return null }
                    if (p.any { it !in '0'..'9' }) throw ValueError("Port could not be cast to integer value as ${repr(p)}")
                    return p.toLongOrNull()?.takeIf { it <= 65535 }?.toInt() ?: throw ValueError("Port out of range 0-65535")
                }
        }

        data class SplitResult(val scheme: String, override val netloc: String, val path: String, val query: String, val fragment: String) : Netloc {
            fun geturl(): String = urlunsplit(this)
        }

        data class ParseResult(
            val scheme: String, override val netloc: String, val path: String, val params: String, val query: String, val fragment: String,
        ) : Netloc {
            fun geturl(): String = urlunparse(this)
        }

        /** As [SplitResult], with null for what is not there at all: "a?" has an empty query, "a" has none. */
        private class Parts(val scheme: String?, val netloc: String?, val path: String, val query: String?, val fragment: String?)

        private fun clean(x: String) = x.filter { it != '\t' && it != '\r' && it != '\n' }

        private fun split(url: String, scheme: String?, allowFragments: Boolean): Parts {
            var rest = clean(url.lstrip(SPACE))
            var kind = scheme?.let { clean(it.strip(SPACE)) }
            KIND.find(rest)?.let {
                kind = it.groupValues[1].lower()
                rest = rest.drop(it.value.length)
            }
            var netloc: String? = null
            if (rest.startsWith("//")) {
                val end = rest.drop(2).indexOfFirst { it in "/?#" }.let { if (it < 0) rest.length else it + 2 }
                netloc = rest.substring(2, end)
                rest = rest.substring(end)
                if ('[' in netloc != ']' in netloc) throw ValueError("Invalid IPv6 URL")
                if ('[' in netloc) brackets(netloc)
            }
            var fragment: String? = null
            if (allowFragments && '#' in rest) rest.partition("#").let { (a, _, b) -> rest = a; fragment = b }
            var query: String? = null
            if ('?' in rest) rest.partition("?").let { (a, _, b) -> rest = a; query = b }
            letters(netloc ?: "")
            return Parts(kind, netloc, rest, query, fragment)
        }

        /** What stands in brackets is an IPv6 address, or one of a later kind. */
        private fun brackets(netloc: String) {
            val (before, open, inside) = netloc.rpartition("@").third.partition("[")
            val host = if (open.isEmpty()) before.partition(":").first else inside.partition("]").let { (host, _, port) ->
                if (before.isNotEmpty() || port.isNotEmpty() && !port.startsWith(":")) throw ValueError("Invalid IPv6 URL")
                host
            }
            if (host.startsWith("v")) {
                if (!Regex("v[a-fA-F0-9]+\\.[^\n]+").matches(host)) throw ValueError("IPvFuture address is invalid")
            } else if (ipaddress.ipAddress(host).version == 4) {
                throw ValueError("An IPv4 address cannot be in brackets")
            }
        }

        /** Letters that become one of these signs once somebody writes them in the plain way would lead to another place than the one that is read here. */
        private fun letters(netloc: String) {
            if (netloc.all { it < '\u0080' }) return
            val n = netloc.filter { it !in "@:#?" }
            val plain = unicodedata.normalize("NFKC", n)
            if (n != plain && plain.any { it in "/?#@:" }) throw ValueError("netloc '$netloc' contains invalid characters under NFKC normalization")
        }

        fun urlsplit(url: String, scheme: String = "", allowFragments: Boolean = true): SplitResult =
            split(url, scheme, allowFragments).let { SplitResult(it.scheme ?: "", it.netloc ?: "", it.path, it.query ?: "", it.fragment ?: "") }

        fun urlparse(url: String, scheme: String = "", allowFragments: Boolean = true): ParseResult {
            val (kind, netloc, whole, query, fragment) = urlsplit(url, scheme, allowFragments)
            val at = if (kind in PARAMS) whole.indexOf(';', whole.lastIndexOf('/') + 1) else -1
            return ParseResult(kind, netloc, if (at < 0) whole else whole.take(at), if (at < 0) "" else whole.drop(at + 1), query, fragment)
        }

        private fun joined(p: Parts): String {
            var url = if (p.netloc != null && p.path.isNotEmpty() && p.path[0] != '/') "/${p.path}" else p.path
            if (p.netloc != null) url = "//${p.netloc}$url" else if (url.startsWith("//")) url = "//$url"
            if (!p.scheme.isNullOrEmpty()) url = p.scheme + ":" + url
            if (p.query != null) url = url + "?" + p.query
            return if (p.fragment != null) url + "#" + p.fragment else url
        }

        private fun nothing(x: String) = x.ifEmpty { null }

        private fun whole(scheme: String, netloc: String, path: String, params: String, query: String, fragment: String): String {
            val host = netloc.ifEmpty { if (scheme.isNotEmpty() && scheme in NETLOC && (path.isEmpty() || path[0] == '/')) "" else null }
            return joined(Parts(nothing(scheme), host, if (params.isEmpty()) path else "$path;$params", nothing(query), nothing(fragment)))
        }

        fun urlunsplit(components: SplitResult): String = components.let { whole(it.scheme, it.netloc, it.path, "", it.query, it.fragment) }

        fun urlunparse(components: ParseResult): String = components.let { whole(it.scheme, it.netloc, it.path, it.params, it.query, it.fragment) }

        /** Where `url` leads to on a page that has the address `base`. */
        fun urljoin(base: String, url: String, allowFragments: Boolean = true): String {
            if (base.isEmpty()) return url
            if (url.isEmpty()) return base
            val b = split(base, null, allowFragments)
            val u = split(url, null, allowFragments)
            val scheme = u.scheme ?: b.scheme
            if (scheme != b.scheme || !scheme.isNullOrEmpty() && scheme !in RELATIVE) return url
            var netloc = u.netloc
            if (scheme.isNullOrEmpty() || scheme in NETLOC) {
                if (!netloc.isNullOrEmpty()) return joined(Parts(scheme, netloc, u.path, u.query, u.fragment))
                netloc = b.netloc
            }
            if (u.path.isEmpty() && u.query != null) return joined(Parts(scheme, netloc, b.path, u.query, u.fragment))
            if (u.path.isEmpty()) return joined(Parts(scheme, netloc, b.path, b.query, u.fragment ?: b.fragment))
            val here = b.path.split("/").let { if (it.last().isNotEmpty()) it.dropLast(1) else it }
            var all: List<String> = u.path.split("/")
            if (u.path[0] != '/') all = (here + all).let { it.filterIndexed { n, x -> n == 0 || n == it.size - 1 || x.isNotEmpty() } }
            val path = mutableListOf<String>()
            for (part in all) if (part == "..") path.removeLastOrNull() else if (part != ".") path.add(part)
            if (all.last() == "." || all.last() == "..") path.add("")
            return joined(Parts(scheme, netloc, path.joinToString("/").ifEmpty { "/" }, u.query, u.fragment))
        }

        private const val HEX = "0123456789ABCDEF"

        private fun digit(b: Byte) = HEX.indexOf(b.toInt().toChar(), ignoreCase = true)

        fun unquoteToBytes(string: String): ByteArray = bytesOf(string.encode())

        private fun bytesOf(x: ByteArray): ByteArray {
            val out = ByteSink(x.size)
            var i = 0
            while (i < x.size) {
                val a = if (x[i] == 37.toByte() && i + 2 < x.size) digit(x[i + 1]) else -1
                val b = if (a < 0) -1 else digit(x[i + 2])
                if (b >= 0) {
                    out.write(a * 16 + b)
                    i += 3
                } else {
                    out.write(x[i++].toInt())
                }
            }
            return out.bytes()
        }

        /** What a letter beyond ASCII parts is read by itself: "%C3é" is no é. */
        fun unquote(string: String, encoding: String = "utf-8", errors: String = "replace"): String =
            if ('%' !in string) string else Regex("[\u0000-\u007f]+").replace(string) { bytesOf(it.value.encode("ascii")).decode(encoding, errors) }

        fun unquotePlus(string: String, encoding: String = "utf-8", errors: String = "replace"): String = unquote(string.replace('+', ' '), encoding, errors)

        fun parseQsl(
            qs: String?, keepBlankValues: Boolean = false, strictParsing: Boolean = false, encoding: String = "utf-8", errors: String = "replace",
            maxNumFields: Int? = null, separator: String = "&",
        ): MutableList<Pair<String, String>> {
            if (separator.isEmpty()) throw ValueError("Separator must be of type string or bytes.")
            val out = mutableListOf<Pair<String, String>>()
            if (qs.isNullOrEmpty()) return out
            if (maxNumFields != null && maxNumFields < 1 + qs.count(separator)) throw ValueError("Max number of fields exceeded")
            for (field in qs.split(separator, -1)) {
                if (field.isEmpty() && !strictParsing) continue
                val (name, has, value) = field.partition("=")
                if (has.isEmpty() && strictParsing) throw ValueError("bad query field: ${repr(field)}")
                if (value.isNotEmpty() || keepBlankValues) out.add(unquotePlus(name, encoding, errors) to unquotePlus(value, encoding, errors))
            }
            return out
        }

        fun parseQs(
            qs: String?, keepBlankValues: Boolean = false, strictParsing: Boolean = false, encoding: String = "utf-8", errors: String = "replace",
            maxNumFields: Int? = null, separator: String = "&",
        ): MutableMap<String, MutableList<String>> {
            var out = mutableMapOf<String, MutableList<String>>()
            val all = parseQsl(qs, keepBlankValues, strictParsing, encoding, errors, maxNumFields, separator)
            for ((name, value) in all) {
                out.getOrPut(name) { mutableListOf() }.add(value)
                if (out.size > json.MANY && out !is json.Names) out = json.Names(out)  // as an object of JSON with as many
            }
            return out
        }

        /** `safe`: what stays as it is, beside letters, digits and `_.-~`. */
        fun quote(string: ByteArray, safe: String = "/"): String {
            val out = StringBuilder(string.size)
            for (b in string) {
                val c = (b.toInt() and 255).toChar()
                val same = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_.-~" || c < '\u0080' && c in safe
                if (same) out.append(c) else out.append('%').append(HEX[c.code shr 4]).append(HEX[c.code and 15])
            }
            return out.toString()
        }

        fun quote(string: String, safe: String = "/", encoding: String = "utf-8", errors: String = "strict"): String =
            quote(string.encode(encoding, errors), safe)

        fun quotePlus(string: ByteArray, safe: String = ""): String = quote(string, "$safe ").replace(' ', '+')

        fun quotePlus(string: String, safe: String = "", encoding: String = "utf-8", errors: String = "strict"): String =
            quotePlus(string.encode(encoding, errors), safe)

        /** @param query a Map, or a list of Pairs. `doseq`: a value that is a list gives one field for each of its values. */
        fun urlencode(
            query: Any, doseq: Boolean = false, safe: String = "", encoding: String = "utf-8", errors: String = "strict",
            quoteVia: (ByteArray, String) -> String = ::quotePlus,
        ): String {
            fun said(x: Any?) = quoteVia(if (x is ByteArray) x else s(x).encode(encoding, errors), safe)
            val all = if (query is Map<*, *>) query.entries.map { it.key to it.value } else query as? Iterable<*>
            if (all == null || all.any { it !is Pair<*, *> }) throw TypeError("not a valid non-string sequence or mapping object")
            return all.map { it as Pair<*, *> }
                .flatMap { (k, v) -> if (doseq && v is Iterable<*>) v.map { k to it } else listOf(k to v) }
                .joinToString("&") { (k, v) -> "${said(k)}=${said(v)}" }
        }

        internal fun unwrap(url: String): String =
            url.strip()
                .let { if (it.startsWith("<") && it.endsWith(">")) it.cut(1, -1).strip() else it }
                .let { if (it.startsWith("URL:")) it.drop(4).strip() else it }

        internal fun splittype(url: String): Pair<String?, String> {
            val colon = url.indexOf(':')
            return if (colon > 0 && '/' !in url.take(colon)) url.take(colon).lower() to url.drop(colon + 1) else null to url
        }

        internal fun splithost(url: String): Pair<String?, String> {
            if (!url.startsWith("//")) return null to url
            val end = url.drop(2).indexOfFirst { it in "/#?" }.let { if (it < 0) url.length else it + 2 }
            return url.substring(2, end) to url.substring(end).let { if (it.isNotEmpty() && it[0] != '/') "/$it" else it }
        }
    }

    object error {
        /** @param reason what went wrong: an error, or words. */
        open class URLError(open val reason: Any?, filename: String? = null) : OSError(null, s(reason), filename, reason as? Throwable) {
            override val message: String? get() = "<urlopen error ${s(reason)}>"
        }

        /** An answer that says no. It is an answer all the same, and can be read. */
        class HTTPError(val url: String, val code: Int, val msg: String, hdrs: Any?, val fp: IO?) : URLError(msg, url), IO, With<HTTPError> {
            /** Empty when none were given. */
            val headers: http.client.HTTPMessage =
                hdrs as? http.client.HTTPMessage ?: http.client.HTTPMessage().also { m -> (hdrs as? Map<*, *>)?.forEach { (k, v) -> m[s(k)] = s(v) } }
            val hdrs get() = headers
            val status get() = code

            /** Nothing of Python's own: a place for who has read its words already. Python lets anybody put one more thing on an error. */
            @Volatile var body: ByteArray = ByteArray(0)
            override val reason: Any? get() = msg
            override val message: String? get() = "HTTP Error $code: $msg"
            override val closed get() = fp?.closed ?: false

            override fun read(n: Int): ByteArray = fp?.read(n) ?: ByteArray(0)

            override fun read1(n: Int): ByteArray = fp?.read1(n) ?: ByteArray(0)

            override fun readline(limit: Int): ByteArray = fp?.readline(limit) ?: ByteArray(0)

            override fun close() {
                fp?.close()
            }

            fun info() = headers

            fun geturl() = url

            fun getcode() = code

            override fun enter() = this

            override fun exit(error: Throwable?): Boolean {
                close()
                return false
            }
        }
    }

    object response {
        /** An answer made of something that can be read: what [request.urlopen] gives for what was not asked by http, and in tests. */
        fun addinfourl(fp: IO, headers: Any?, url: String, code: Int = 200): http.client.HTTPResponse =
            http.client.HTTPResponse(fp, null).also {
                it.headers = error.HTTPError(url, code, "", headers, null).headers
                it.status = code
                it.url = url
            }
    }

    object request {
        private val version = "Python-urllib/${sys.version.split(".").take(2).joinToString(".")}"

        private fun capitalize(x: String) = x.take(1).upper() + x.drop(1).lower()

        /** "user-agent" is "User-Agent". */
        private fun title(x: String) = Regex("[a-zA-Z]+").replace(x) { capitalize(it.value) }

        fun quote(string: String, safe: String = "/"): String = parse.quote(string, safe)

        fun unquote(string: String): String = parse.unquote(string)

        /** What is asked, and where. The names of `headers` are kept as Python keeps them: "User-agent". */
        open class Request(
            url: String, data: Any? = null, headers: Map<String, Any?> = emptyMap(), originReqHost: String? = null, val unverifiable: Boolean = false,
            method: String? = null,
        ) {
            private val _method = method
            private val _fullUrl: String
            val fragment: String?
            val fullUrl: String get() = if (fragment.isNullOrEmpty()) _fullUrl else "$_fullUrl#$fragment"
            var type: String
                private set
            var host: String?
                private set
            var selector: String
                private set
            val headers = mutableMapOf<String, Any?>()
            val unredirectedHdrs = mutableMapOf<String, Any?>()
            internal var timeout: Number? = null
            internal var redirectDict: MutableMap<String, Int>? = null

            /** The server, when `host` is the proxy on the way there. */
            internal var tunnelHost: String? = null

            var data: Any? = data
                set(x) {
                    if (x != field) removeHeader("Content-length")
                    field = x
                }

            init {
                val (before, sharp, after) = parse.unwrap(url).rpartition("#")
                _fullUrl = if (sharp.isEmpty()) after else before
                fragment = if (sharp.isEmpty()) null else after
                val (type, rest) = parse.splittype(_fullUrl)
                this.type = type ?: throw ValueError("unknown url type: ${repr(fullUrl)}")
                val (host, path) = parse.splithost(rest)
                this.host = host?.let { parse.unquote(it) }
                selector = path
                for ((k, v) in headers) addHeader(k, v)
            }

            val originReqHost = originReqHost ?: Regex(":\\d+$").replace(parse.urlparse(fullUrl).netloc.ifEmpty { s(getHeader("Host", "")) }, "").lower()

            open fun getMethod(): String = _method ?: if (data != null) "POST" else "GET"

            fun addHeader(key: String, value: Any?) {
                headers[capitalize(key)] = value
            }

            /** One that does not go along when the server sends us on to another address. */
            fun addUnredirectedHeader(key: String, value: Any?) {
                unredirectedHdrs[capitalize(key)] = value
            }

            fun hasHeader(headerName: String): Boolean = headerName in headers || headerName in unredirectedHdrs

            fun getHeader(headerName: String, default: Any? = null): Any? = headers.get(headerName, unredirectedHdrs.get(headerName, default))

            fun removeHeader(headerName: String) {
                headers.remove(headerName)
                unredirectedHdrs.remove(headerName)
            }

            fun headerItems(): List<Pair<String, Any?>> = (unredirectedHdrs + headers).toList()

            internal fun setProxy(host: String, type: String) {
                if (this.type == "https" && tunnelHost == null) {
                    tunnelHost = this.host
                } else {
                    this.type = type
                    selector = fullUrl
                }
                this.host = host
            }

            internal val hasProxy get() = selector == fullUrl
        }

        open class BaseHandler {
            lateinit var parent: OpenerDirector
                internal set
        }

        open class HTTPRedirectHandler : BaseHandler() {
            open val maxRepeats: Int get() = 4
            open val maxRedirections: Int get() = 10

            /** What to ask instead. Null: nothing, and the answer that sends us on is an HTTPError. */
            open fun redirectRequest(
                req: Request, fp: http.client.HTTPResponse, code: Int, msg: String, headers: http.client.HTTPMessage, newurl: String,
            ): Request? {
                val m = req.getMethod()
                val may = m in listOf("GET", "HEAD") || code in listOf(301, 302, 303) && m == "POST"
                if (!may) throw error.HTTPError(req.fullUrl, code, msg, headers, fp)
                val kept = req.headers.filterKeys { it.lower() !in listOf("content-length", "content-type") }
                val to = newurl.replace(" ", "%20")
                return Request(to, method = if (m == "HEAD") "HEAD" else "GET", headers = kept, originReqHost = req.originReqHost, unverifiable = true)
            }

            internal fun follow(req: Request, fp: http.client.HTTPResponse): http.client.HTTPResponse? {
                val (code, msg, headers) = Triple(fp.code, fp.reason, fp.headers)
                val to = headers["location"] ?: headers["uri"] ?: return null
                val parts = parse.urlparse(to)
                if (parts.scheme !in listOf("http", "https", "ftp", ""))
                    throw error.HTTPError(to, code, "$msg - Redirection to url '$to' is not allowed", headers, fp)
                val whole = parse.urlunparse(if (parts.path.isEmpty() && parts.netloc.isNotEmpty()) parts.copy(path = "/") else parts)
                val newurl = parse.urljoin(req.fullUrl, parse.quote(whole, PUNCTUATION, "latin-1"))
                val new = redirectRequest(req, fp, code, msg, headers, newurl) ?: return null
                val visited = req.redirectDict ?: mutableMapOf<String, Int>().also { req.redirectDict = it }
                if (visited.get(newurl, 0) >= maxRepeats || visited.size >= maxRedirections) throw error.HTTPError(req.fullUrl, code, LOOP + msg, headers, fp)
                new.redirectDict = visited
                visited[newurl] = visited.get(newurl, 0) + 1
                fp.read()
                fp.close()
                return parent.open(new, timeout = req.timeout)
            }

            private companion object {
                const val PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
                const val LOOP = "The HTTP server returned a redirect error that would lead to an infinite loop.\nThe last 30x error message was:\n"
            }
        }

        /** @param proxies the kind of an address -> who is asked instead. Empty: nobody. Null: as the environment says. */
        open class ProxyHandler(proxies: Map<String, String>? = null) : BaseHandler() {
            val proxies = (proxies ?: getproxies()).mapKeys { it.key.lower() }

            /** True: it goes to another kind of address now, and has to be opened anew. */
            internal fun proxyOpen(req: Request): Boolean {
                val before = req.type
                val (kind, rest) = parse.splittype(proxies[before] ?: return false)
                val whole = rest.startsWith("/")
                if (whole && !rest.startsWith("//")) throw ValueError("proxy URL with no authority: ${repr(proxies[before])}")
                val end = rest.indexOf('/', maxOf(2, rest.indexOf('@')))
                val authority = if (!whole) proxies.getValue(before) else rest.substring(2, if (end < 0) rest.length else end)
                val (who, at, hostport) = authority.rpartition("@")
                if (!req.host.isNullOrEmpty() && proxyBypass(req.host!!)) return false
                val (user, _, password) = who.partition(":")
                if (at.isNotEmpty() && user.isNotEmpty() && password.isNotEmpty()) {
                    val both = "${parse.unquote(user)}:${parse.unquote(password)}"
                    req.addHeader("Proxy-authorization", "Basic " + base64.b64encode(both.encode()).decode("ascii"))
                }
                val now = if (whole && kind != null) kind else before
                req.setProxy(parse.unquote(hostport), now)
                return now != before && before != "https"
            }
        }

        open class HTTPSHandler(context: ssl.SSLContext? = null) : BaseHandler() {
            internal val context: ssl.SSLContext by lazy { context ?: http.client.httpsContext() }
        }

        fun getproxies(): Map<String, String> {
            val out = mutableMapOf<String, String>()
            val all = os.environ.entries.filter { it.key.length > 5 && it.key.lower().endsWith("_proxy") }.map { it.key to it.value }
            fun of(name: String) = name.dropLast(6).lower()
            for ((name, value) in all) if (value.isNotEmpty()) out[of(name)] = value
            if ("REQUEST_METHOD" in os.environ) out.remove("http") // a header of the one who asks could have set it
            for ((name, value) in all.filter { it.first.endsWith("_proxy") }) if (value.isNotEmpty()) out[of(name)] = value else out.remove(of(name))
            return out
        }

        /** `no_proxy` names it. */
        fun proxyBypass(host: String): Boolean {
            val but = getproxies()["no"] ?: return false
            if (but == "*") return true
            val whole = host.lower()
            val name = Regex("(.*):[0-9]+", RegexOption.DOT_MATCHES_ALL).matchEntire(whole)?.groupValues?.get(1) ?: whole
            val all = but.split(",").map { it.strip().lstrip(".").lower() }.filter { it.isNotEmpty() }
            return all.any { it in listOf(name, whole) || name.endsWith(".$it") || whole.endsWith(".$it") }
        }

        /** Asks, and goes where it is sent. */
        open class OpenerDirector {
            val addheaders = mutableListOf("User-agent" to version)
            private var proxy = ProxyHandler(emptyMap())
            private var redirect = HTTPRedirectHandler()
            private var secured = HTTPSHandler()

            /** In the place of the one of its kind that was there. */
            fun addHandler(handler: BaseHandler) {
                when (handler) {
                    is ProxyHandler -> proxy = handler
                    is HTTPRedirectHandler -> redirect = handler
                    is HTTPSHandler -> secured = handler
                    else -> throw TypeError("a handler for proxies, redirects or https, not ${handler::class.simpleName}")
                }
                handler.parent = this
            }

            /** @param fullurl an address, or a [Request]. */
            open fun open(fullurl: Any, data: Any? = null, timeout: Number? = null): http.client.HTTPResponse {
                val req = fullurl as? Request ?: Request(fullurl as String, data)
                if (fullurl is Request && data != null) req.data = data
                req.timeout = timeout
                if (req.type != "http" && req.type != "https") throw error.URLError("unknown url type: ${req.type}")
                prepare(req)
                if (proxy.proxyOpen(req)) return open(req, timeout = timeout)
                val r = ask(req)
                if (r.code in 200..299) return r
                val on = if (r.code in listOf(301, 302, 303, 307, 308)) redirect.follow(req, r) else null
                return on ?: throw error.HTTPError(req.fullUrl, r.code, r.reason, r.headers, r)
            }

            private fun prepare(req: Request) {
                val host = req.host
                if (host.isNullOrEmpty()) throw error.URLError("no host given")
                val data = req.data
                if (data is String) throw TypeError("POST data should be bytes, an iterable of bytes, or a file object. It cannot be of type str.")
                if (data != null) {
                    if (!req.hasHeader("Content-type")) req.addUnredirectedHeader("Content-type", "application/x-www-form-urlencoded")
                    if (!req.hasHeader("Content-length") && !req.hasHeader("Transfer-encoding")) {
                        val n = http.client.contentLength(data, req.getMethod())
                        if (n != null) req.addUnredirectedHeader("Content-length", n.toString()) else req.addUnredirectedHeader("Transfer-encoding", "chunked")
                    }
                }
                val name = if (req.hasProxy) parse.splithost(parse.splittype(req.selector).second).first else host
                if (!req.hasHeader("Host")) req.addUnredirectedHeader("Host", name)
                for ((name, value) in addheaders) if (!req.hasHeader(capitalize(name))) req.addUnredirectedHeader(name, value)
            }

            private fun ask(req: Request): http.client.HTTPResponse {
                val host = req.host!!
                val h =
                    if (req.type == "https") http.client.HTTPSConnection(host, timeout = req.timeout, context = secured.context)
                    else http.client.HTTPConnection(host, timeout = req.timeout)
                val all = req.unredirectedHdrs + req.headers.filterKeys { it !in req.unredirectedHdrs } + ("Connection" to "close")
                val headers = all.mapKeys { title(it.key) }.toMutableMap()
                req.tunnelHost?.let { to ->
                    val who = headers.remove("Proxy-Authorization")
                    h.setTunnel(to, headers = if (who == null) emptyMap() else mapOf("Proxy-Authorization" to s(who)))
                }
                try {
                    try {
                        h.request(req.getMethod(), req.selector, req.data, headers, encodeChunked = req.hasHeader("Transfer-encoding"))
                    } catch (e: OSError) {
                        throw error.URLError(e)
                    }
                    val r = h.getresponse()
                    h.sock?.close() // the answer has it still
                    h.sock = null
                    r.url = req.fullUrl
                    return r
                } catch (e: Throwable) {
                    h.close()
                    throw e
                }
            }
        }

        /** @param handlers each in the place of Python's own one: made already, or a function that makes it (`::NoRedirect`). */
        fun buildOpener(vararg handlers: Any): OpenerDirector {
            val it = OpenerDirector()
            for (h in listOf(ProxyHandler(), HTTPRedirectHandler(), HTTPSHandler())) it.addHandler(h)
            for (h in handlers) it.addHandler(if (h is Function0<*>) h() as BaseHandler else h as BaseHandler)
            return it
        }

        private var opener: OpenerDirector? = null

        fun installOpener(opener: OpenerDirector?) {
            this.opener = opener
        }

        /** @param url an address, or a [Request]. `timeout`: for each wait, not for all of it. */
        fun urlopen(url: Any, data: Any? = null, timeout: Number? = null, context: ssl.SSLContext? = null): http.client.HTTPResponse {
            val by = if (context != null) buildOpener(HTTPSHandler(context)) else opener ?: buildOpener().also { opener = it }
            return by.open(url, data, timeout)
        }
    }
}
