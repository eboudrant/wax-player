/** The program that starts the server (server.py): its options, and what it does before it listens and after it was stopped. Nothing is started. */
package test_server

import base.*
import org.junit.Test
import server.*
import server.server as wax
import server.upnp.*
import server.upnp.ssdp
import testing.*

val ROOT = Path(__test__).parent.parent


/** Python reads server.py anew each time; here it is an object, and nothing in it changes. */
fun load(): wax = wax


open class Base : TestCase() {
    lateinit var program: wax
    override fun setUp() {
        program = load()
    }

    fun <T> patch(what: Any, name: String, new: T): T {
        val p = patcher(what, name, new)
        val made = p.start()
        addCleanup { p.stop() }
        return made
    }
}


class OptionsTest : Base() {
    @Test fun test_options_become_settings_and_none_of_them_nothing() {
        patchDict(os.environ, clear = true) {
            program.applyArgs(program.parseArgs(listOf()))
            assertEqual(LinkedHashMap(os.environ), dictOf())
            program.applyArgs(program.parseArgs(listOf("--music", "/m/../n", "--data", "d", "--port", "8790", "--offline")))
            assertEqual(LinkedHashMap(os.environ), dictOf("MUSIC_DIR" to "/n", "DATA_DIR" to os.path.abspath("d"), "HTTP_PORT" to "8790", "METADATA_ONLINE" to "0"))
        }
    }

    @Test fun test_the_address_on_the_home_network() {
        for ((found, said) in listOf(Pair(listOf("192.168.1.7", "10.0.0.2"), "192.168.1.7"), Pair(listOf("127.0.0.1"), ""))) {
            patch(ssdp, "lanIps", returnValue = found) {
                assertEqual(program.lanIp(), said)
            }
        }
    }

    @Test fun test_more_files_are_asked_for_when_there_are_few() {
        val endless = resource.RLIM_INFINITY
        for ((now, most, want) in listOf(Triple(256L, endless, Pair(1024L, endless)), Triple(256L, 512L, Pair(512L, 512L)), Triple(256L, 4096L, Pair(1024L, 4096L)), Triple(2048L, endless, null))) {
            patch(resource, "getrlimit", returnValue = Pair(now, most)) { patch(resource, "setrlimit", returnValue = null) { put ->
                program._moreFiles()
                assertEqual(if (put.called) put.callArgs.args[1] else null, want, Pair(now, most))
            } }
        }
        patch(resource, "getrlimit", sideEffect = OSError()) { patch(resource, "setrlimit", returnValue = null) { put ->
            program._moreFiles()
            put.assertNotCalled()
        } }
    }

    @Test fun test_the_log_gets_one_handler() {
        val log = logging.getLogger("wax-player")
        patch(log, "handlers", mutableListOf<logging.Handler>()) { _ -> patch(log, "propagate", true) { _ -> patch(log, "level", log.level) { _ ->
            val out = io.StringIO()
            redirectStdout(out) {
                program._sayInTheLog()
                program._sayInTheLog()
                log.info("told")
            }
            assertEqual(Triple(len(log.handlers), out.getvalue(), log.propagate), Triple(1, "  told\n", false))
        } } }
    }
}


class MainTest : Base() {
    val did = mutableListOf<String>()  // Python: one Mock, its children in the calls' order
    val raises = mutableMapOf<String, Throwable>()  // the side_effect of one of them
    lateinit var signals: Mock
    lateinit var server: Mock
    lateinit var ip: Mock
    lateinit var which: Mock
    lateinit var needed: Mock
    override fun setUp() {
        super.setUp()
        val env = LinkedHashMap(os.environ)  // mock.patch.dict(os.environ)
        addCleanup { os.environ.clear(); os.environ.putAll(env) }
        for ((where, names) in listOf(
            Pair(datafolder, listOf("wait", "place")),
            Pair(serverlog, listOf("start")),
            Pair(start, listOf("data", "begin", "end")),
            Pair(door, listOf("start", "stop")),
            Pair(bonjour, listOf("start", "stop")),
            Pair(launch, listOf("ready")),
        )) {
            for (name in names) {
                val said = "${where::class.simpleName}_$name"
                patch(where, name, Mock(returnValue = if (name == "place") config.DATA_DIR else null, sideEffect = every { _ ->
                    did.add(said)
                    raises[said]?.let { throw it }
                    mock.DEFAULT
                }))
            }
        }
        signals = patch(signal, "signal", Mock())
        // a class cannot be replaced: the real one is made, and where it would take the port it asks the Mock
        server = Mock(name = "Server")
        patch(handler.Server::class, "serverBind", { s: handler.Server -> server(s.serverAddress) })
        patch(handler.Server::class, "serverActivate", Mock())
        patch(handler.Server::class, "serveForever", Mock(sideEffect = KeyboardInterrupt()))
        patch(program, "_moreFiles", Mock())
        patch(program, "_sayInTheLog", Mock())
        ip = patch(program, "lanIp", Mock(returnValue = "192.168.1.7"))
        which = patch(shutil, "which", Mock(returnValue = "/bin/it"))
        needed = patch(setup, "needed", Mock(returnValue = false))
        patch(libraries, "roots", Mock(returnValue = listOf("/music/a", "/music/b").map { d -> libraries.Root("", Path(d), d) }))
        patch(config, "HTTP_PORT", 8799)
        patch(config, "VERSION", "9.9.9")
    }

    fun runMain(argv: List<String> = listOf()): String {
        val out = io.StringIO()
        redirectStdout(out) {
            program.main(argv)
        }
        return out.getvalue()
    }

    fun didWhat(): List<String> {
        return did.filter { c -> c != "datafolder_place" }
    }

    @Test fun test_the_version_and_nothing_else() {
        assertEqual(runMain(listOf("--version")), "wax-player 9.9.9\n")
        assertEqual(didWhat(), listOf<String>())
        signals.assertNotCalled()
        server.assertNotCalled()
    }

    @Test fun test_without_ffmpeg_it_says_so_and_starts_nothing() {
        which.sideEffect = { _: Any? -> null }
        val end = assertRaises<SystemExit> {
            runMain()
        }
        assertEqual(end.code, 1)
        assertNotIn("start_data", didWhat())
        which.sideEffect = { path: Any? -> if (path == config.FFPROBE) null else "/bin/it" }
        val out = io.StringIO()
        redirectStdout(out) { assertRaises<SystemExit> {
            program.main(listOf())
        } }
        assertIn("needs ffprobe (part of FFmpeg)", out.getvalue())
    }

    @Test fun test_a_port_that_is_taken() {
        server.sideEffect = OSError(48, "Address already in use")
        val out = io.StringIO()
        val end = redirectStdout(out) { assertRaises<SystemExit> {
            program.main(listOf())
        } }
        assertEqual(end.code, 1)
        assertIn("cannot listen on port 8799: Address already in use", out.getvalue())
        assertNotIn("launch_ready", didWhat())
    }

    @Test fun test_from_start_to_stop() {
        val said = runMain()
        val order = "datafolder_wait serverlog_start start_data start_begin door_start bonjour_start launch_ready start_end door_stop bonjour_stop"
        assertEqual(didWhat(), order.split())
        assertEqual(server.callArgs.args[0], Pair("0.0.0.0", 8799))
        assertIn("library: /music/a, /music/b", said)
        assertIn("(on your network: http://192.168.1.7:8799)", said)
        assertTrue(said.endsWith("stopped\n"))
        val stop = program::_stop
        assertEqual(signals.callArgsList.map { c -> c.args[1] }, listOf(stop, signal.SIG_DFL, stop))
        assertRaises<KeyboardInterrupt> {
            stop(signal.SIGTERM, null)
        }
    }

    @Test fun test_asked_to_stop_twice_it_still_closes_its_doors() {
        raises["start_end"] = KeyboardInterrupt()
        needed.returnValue = true
        ip.returnValue = ""
        val said = runMain()
        assertEqual(didWhat().cut(-3), listOf("start_end", "door_stop", "bonjour_stop"))
        assertIn("not set up yet", said)
        assertNotIn("on your network", said)
    }
}
