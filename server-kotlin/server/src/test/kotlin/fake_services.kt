/** Pretend services on the internet, for the tests of what asks them (server/fetching.py): a request is answered from a list, and nothing leaves
 * this computer. Everything else is the real way out, so which address may be asked, where an answer may lead and how much of it is read are
 * looked at as always. */
package fake_services

import base.*
import testing.*

/** What a service says. "Content-Type" to "image/png" is its Content-Type. */
fun reply(status: Int = 200, body: ByteArray = b(""), vararg headers: Pair<String, String>): Triple<Int, ByteArray, Map<String, String>> {
    return Triple(status, body, headers.toMap())
}

fun leadsTo(where: String): Triple<Int, ByteArray, Map<String, String>> {
    return reply(302, headers = arrayOf("Location" to where))
}


/** `with_(Services(reply(200, b("{}")), OSError("cut"))) { s -> }` the first request gets the first of them, and so on: an error is what the line does.
 * `s.asked`: the addresses that were asked, `s.tokens`: the Authorization that each of them got. */
class Services(vararg answers: Any) : With<Services> {
    val answers = answers.toMutableList()
    val asked: MutableList<String> = mutableListOf()
    val tokens: MutableList<String?> = mutableListOf()
    lateinit var _standIn: Patcher<*>

    @Suppress("UNCHECKED_CAST")
    fun _open(req: urllib.request.Request): http.client.HTTPResponse {
        asked.add(req.fullUrl)
        tokens.add(req.getHeader("Authorization") as String?)
        if (answers.isEmpty()) {
            throw AssertionError("one request too many: ${req.fullUrl}")
        }
        val said = answers.removeAt(0)
        if (said is Throwable) {
            throw said
        }
        val (status, body, headers) = said as Triple<Int, ByteArray, Map<String, String>>
        return urllib.response.addinfourl(io.BytesIO(body), headers, req.fullUrl, status)
    }

    override fun enter(): Services {
        // only the line itself, of https and of http (nobody should take that one: then it is in `asked`): everything before and after it is the real way out
        _standIn = patcher(urllib.request.OpenerDirector::class, "ask", { _: Any?, req: urllib.request.Request -> _open(req) })
        _standIn.start()
        return this
    }

    override fun exit(error: Throwable?): Boolean {
        _standIn.stop()
        return false
    }
}
