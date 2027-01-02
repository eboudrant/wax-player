package server

import base.*

/** How the server asks the services on the internet that it knows by name: MusicBrainz, the cover shops, Discogs, Google, GitHub.
 *
 * One way for all of them, `ask`, with what each has to be sure of:
 * - https, at each step: an answer that leads on somewhere else is looked at before anybody is asked there, and with a list of `hosts` it may lead to
 *   these only. With a token or a secret along, `follow=False`: it goes to the one address that it is meant for;
 * - an end to the size of every answer;
 * - whatever goes wrong on the line is an OSError (`Broken`), so that who asks has one kind to think of. An answer that says no is urllib's HTTPError, read
 *   and closed already: its words are in `body`.
 *
 * Addresses that a person typed or a feed named go out by server/outward.py only, which is far stricter. Devices and other servers at home have
 * ways of their own. */
object fetching {
    var ssl: ssl? = base.ssl  // a Python without it: see outward.lines_by

    val PIECE = 256 * 1024
    val MOST = 8_000_000L  // bytes of an answer, where who asks says nothing smaller

    class TooLong(words: String = "") : ValueError(words)

    /** The answer could not be read, or it leads where it may not. No words of the other side. */
    class Broken(words: String = "") : OSError(words)

    /** https, and at one of these hosts or under it. */
    fun allowed(url: String, hosts: List<String>? = null): Boolean {
        val u: urllib.parse.SplitResult
        val host: String
        try {
            u = urllib.parse.urlsplit(url)
            host = (u.hostname ?: "").lower()
        } catch (e: ValueError) {
            return false
        }
        return u.scheme == "https" && host.isNotEmpty() && (hosts == null || hosts.any { h -> host == h || host.endsWith("." + h) })
    }

    /** Where an answer leads on to, looked at before it is asked. */
    class _Steps(hosts: List<String>?, follow: Boolean) : urllib.request.HTTPRedirectHandler() {
        var hosts = hosts; var follow = follow

        override fun redirectRequest(
            req: urllib.request.Request, fp: http.client.HTTPResponse, code: Int, msg: String, headers: http.client.HTTPMessage, newurl: String,
        ): urllib.request.Request? {
            if (!follow) {
                return null  // said as the HTTPError that it is then
            }
            if (!allowed(newurl, hosts)) {
                fp.close()
                throw Broken("the answer leads to another place")
            }
            return super.redirectRequest(req, fp, code, msg, headers, newurl)
        }
    }

    val _tlsOnce = functools.cache { ->
        ssl!!.createDefaultContext()
    }

    /** The same checks as Python's own, with the certificates read once and not for each question. */
    fun _tls(): ssl.SSLContext = _tlsOnce()

    fun _open(req: urllib.request.Request, timeout: Double, hosts: List<String>?, follow: Boolean): http.client.HTTPResponse {
        val ways = listOf(_Steps(hosts, follow)) + (if (ssl != null) listOf(urllib.request.HTTPSHandler(context = _tls())) else listOf())
        return urllib.request.buildOpener(*ways.toTypedArray()).open(req, timeout = timeout)
    }

    fun _read(answer: http.client.HTTPResponse, most: Long): ByteArray {
        val data = answer.read(int(most + 1))
        if (len(data) > most) {
            throw TooLong("a longer answer than is read")
        }
        if ((answer.length ?: 0) != 0L) {
            throw Broken("the answer broke off")  // less than it said
        }
        return data
    }

    fun _copy(answer: http.client.HTTPResponse, most: Long, to: IO): ByteArray {
        var got = 0L
        while (true) {
            val piece = answer.read(minOf(PIECE.toLong(), most + 1 - got).toInt())
            if (piece.isEmpty()) break
            got += len(piece)
            if (got > most) {
                throw TooLong("a longer answer than is read")
            }
            to.write(piece)
        }
        if ((answer.length ?: 0) != 0L) {
            throw Broken("the answer broke off")
        }
        return b("")
    }

    fun _isLocal(url: String): Boolean {
        return urllib.parse.urlsplit(url).scheme == "http" && urllib.parse.urlsplit(url).hostname == "127.0.0.1"  // a pretend service of the tests
    }

    /** (status, headers, bytes) of an answer that says yes. `to`: a file that its bytes are written into, as they come, and not kept in memory.
     * Not as Python: `own`, an address that the container's project file names (updates.OWN). What is under it may be plain http, and never leads on. */
    fun ask(
        req: urllib.request.Request, timeout: Double = 20.0, most: Long = MOST, hosts: List<String>? = null, follow: Boolean = true, to: IO? = null,
        own: String = "",
    ): Triple<Int, http.client.HTTPMessage, ByteArray> {
        val ours = own.isNotEmpty() && req.fullUrl.startsWith("$own/")
        if (!ours && !allowed(req.fullUrl, hosts) && !_isLocal(req.fullUrl)) {
            throw Broken("not an address that is asked")
        }
        try {
            return with_(_open(req, timeout, hosts, follow && !ours)) { r ->
                Triple(r.status, r.headers, if (to != null) _copy(r, most, to) else _read(r, most))
            }!!
        } catch (e: urllib.error.HTTPError) {
            try {
                e.body = e.read(minOf(most, 1_000_000L).toInt())
            } catch (no: Exception) { if (no !is OSError && no !is ValueError && no !is http.client.HTTPException) throw no
                e.body = b("")
            } finally {
                e.close()
            }
            throw e
        } catch (e: Exception) { if (e !is http.client.HTTPException) throw e
            throw Broken("the answer could not be read (${traceback.typeName(e)})")
        }
    }

    /** JSON. What is none is a ValueError, also when it is brackets without end. */
    fun parsed(data: ByteArray): Any? {
        try {
            return json.loads(data)
        } catch (e: RecursionError) {
            throw ValueError("an answer that cannot be read")
        }
    }
}
