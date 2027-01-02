/** The ports of the tests' own servers (ports.py): one that a running test has picked is nobody else's, also before its server takes it. */
package test_ports

import base.*
import org.junit.Test
import server.*
import testing.*

/** The file `ports.kt`, for `patch`: Python patches the module. */
private val PORTS = Class.forName("ports.PortsKt").kotlin

class PortsTest : TestCase() {
    @Test fun test_a_port_picked_by_another_test_is_not_given_until_that_test_ends() {
        val first = ports.freePort()
        patch(PORTS, "FIRST", first + 1) { patch(PORTS, "LAST", first + 5) {  // four ports to choose from
            val pick = ports.program("test_ports.Test_portsKt", s(ports.FIRST), s(ports.LAST))
            val other = subprocess.Popen(pick, cwd = Path(__test__).parent, stdin = subprocess.PIPE, stdout = subprocess.PIPE, text = true)
            val theirs = other.stdout.readline().split().map { n -> int(n) }.toMutableSet()
            val ours = ports.freePorts(4)
            other.communicate()
            assertTrue(theirs)
            assertFalse(theirs and ours.toMutableSet(), "picked twice")
            assertLessEqual(theirs, (ports.freePorts(4)).toMutableSet(), "let go of at its end")
        } }
    }

    @Test fun test_never_one_the_system_gives_by_itself_nor_one_in_use() {
        with_(socket.socket()) { s ->
            s.bind(Pair("127.0.0.1", ports.freePort()))
            val taken = s.getsockname()[1]
            patch(PORTS, "FIRST", taken) { patch(PORTS, "LAST", taken + 1) {
                assertEqual(ports.freePorts(1), listOf<Any?>())
            } }
        }
        assertLess(ports.LAST, 32768)
    }
}

/** The other test's program: Python's `-c` of the first test. */
fun main(args: Array<String>) = sys.main(args) {
    ports.FIRST = int(sys.argv[1]); ports.LAST = int(sys.argv[2])
    print(*ports.freePorts(3).toTypedArray(), flush = true)
    while (os.read(0, 4096).isNotEmpty()) { }  // until it is closed
}
