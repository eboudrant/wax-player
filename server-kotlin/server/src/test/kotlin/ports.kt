/** Ports for the servers a test starts in a process of its own. The test finds them, and the server takes them a moment later: in between, another
 * test running at the same time (tools/run_tests.py, or a second run on this computer) must not get them.
 *
 * So they come from below the ones a system gives by itself (from 32768 on Linux, 49152 on macOS) to every outgoing connection and every test
 * server on port 0, and each is this process's until it ends: a lock on a file, which the system lets go of whatever happens. */
package ports

import base.*
import org.junit.Test
import server.*
import testing.*

var FIRST = 20000; var LAST = 32000
val _held = mutableListOf<File>()  // the locks, for as long as this process lives


fun _mine(port: Int): Boolean {
    val folder = Path(tempfile.gettempdir()) / "wax-test-ports"
    folder.mkdir(existOk = true)
    val f = open(folder / str(port), "w")
    try {
        fcntl.flock(f, fcntl.LOCK_EX or fcntl.LOCK_NB)
        with_(socket.socket()) { s ->
            s.bind(Pair("127.0.0.1", port))
        }
    } catch (e: OSError) {  // another test's, or some other program's
        f.close()
        return false
    }
    _held.add(f)
    return true
}


fun freePorts(n: Int): List<Int> {
    val found: MutableList<Int> = mutableListOf()
    for (port in random.sample(FIRST until LAST, LAST - FIRST)) {
        if (len(found) == n) {
            break
        }
        if (_mine(int(port))) {
            found.add(port)
        }
    }
    return found
}


fun freePort(): Int {
    return freePorts(1)[0]
}


/** The words that start a `main` of the tests (or `server.MainKt`) in a program of its own: Python's `[sys.executable, ...]`, with this test's Java
 * and classpath. */
fun program(main: String, vararg args: String): List<String> {
    val words = sys.origArgv
    return listOf(sys.executable, "-XX:+EnableDynamicAgentLoading", "-XX:TieredStopAtLevel=1", "-cp", words[words.indexOf("-cp") + 1], main) + args
}
