/** Many connections at the same moment (the covers of a page, several clients): none waits because of the others. */
package test_many_connections

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import server.handler.Server
import testing.*

val AT_ONCE = 60


class ManyConnectionsTest : TestCase() {
    @Test fun test_they_are_let_in_while_the_server_is_busy() {
        with_(Server(Pair("127.0.0.1", 0), ::Handler)) { httpd ->  // it takes none yet: as busy as it can be
            var late = 0
            for (_ in 0 until AT_ONCE) {
                val s = socket.socket()
                addCleanup { s.close() }
                s.settimeout(0.5)
                try {
                    s.connect((httpd as Server).serverAddress)
                } catch (e: OSError) {
                    late += 1
                    break
                }
            }
            assertEqual(late, 0)
        }
    }

    @Test fun test_the_app_uses_it() {
        val said = (Path(__test__).parent.parent / "kotlin/server/src/main/kotlin/main.kt").readText()
        assertIn("Server(Pair(\"0.0.0.0\", config.HTTP_PORT), ::Handler)", said)
        assertNotIn("ThreadingHTTPServer", said)
    }
}
