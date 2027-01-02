/** What the server tells the launcher and reads from it (server/launch.py), without a launcher: a pipe, a folder and a pretend openssl. */
package test_launch

import base.*
import org.junit.Test
import server.*
import testing.*

open class Base : TestCase() {
    lateinit var root: Path
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        root = Path(tmp.name)
        val env = LinkedHashMap(os.environ)  // mock.patch.dict(os.environ)
        addCleanup { os.environ.clear(); os.environ.putAll(env) }
        for (name in listOf("WAX_LAUNCHER_FD", "WAX_LAUNCHER_STATE", "WAX_LAUNCHER_OFF", "WAX_LAUNCHER_RUNTIME")) {
            os.environ.pop(name, null)
        }
        val keys = patcher(launch, "KEYS", root)
        keys.start()
        addCleanup { keys.stop() }
    }
}


class PipeTest : Base() {
    @Test fun test_without_a_launcher_nothing_is_said() {
        for (value in listOf(null, "", "-1", "one")) {
            if (value != null) {
                os.environ["WAX_LAUNCHER_FD"] = value
            }
            // here it is everybody's os.write: nobody else writes by number meanwhile
            patch(os, "write") { write ->
                assertEqual(Triple(launch.present(), launch.tell("ready 1"), launch.ready()), Triple(false, false, false), value)
                write.assertNotCalled()
            }
        }
    }

    @Test fun test_a_line_goes_down_the_pipe() {
        val (read, write) = os.pipe()
        addCleanup { os.close(read) }
        addCleanup { os.close(write) }
        os.environ["WAX_LAUNCHER_FD"] = str(write)
        patch(config, "HTTP_PORT", 8799) {
            assertTrue(launch.present())
            assertTrue(launch.ready())
        }
        assertEqual(os.read(read, 100), b("ready 8799\u000a"))
    }

    @Test fun test_a_launcher_that_went_away() {
        os.environ["WAX_LAUNCHER_FD"] = "7"
        patch(os, "write", sideEffect = BrokenPipeError()) {
            assertFalse(launch.tell("back 1.0.0"))
        }
    }
}


class ImageTest : Base() {
    @Test fun test_why_it_cannot_update_and_what_the_image_offers() {
        assertEqual(Pair(launch.off(), launch.runtime()), Pair("", 0))
        os.environ.putAll(mapOf("WAX_LAUNCHER_OFF" to "no_key", "WAX_LAUNCHER_RUNTIME" to "3"))
        assertEqual(Pair(launch.off(), launch.runtime()), Pair("no_key", 3))
        os.environ["WAX_LAUNCHER_RUNTIME"] = "3; rm"
        assertEqual(launch.runtime(), 0)
    }

    @Test fun test_which_fix_the_image_has() {
        assertEqual(launch.fix(), 0, "no file")
        for ((text, want) in listOf(Pair("{\"fix\": 2}", 2), Pair("{\"fix\": -1}", 0), Pair("{\"fix\": \"2\"}", 0), Pair("{\"fix\": true}", 0), Pair("{}", 0), Pair("[1]", 0), Pair("no", 0))) {
            (root / "runtime.json").writeText(text)
            assertEqual(launch.fix(), want, text)
        }
    }

    @Test fun test_the_answers_of_the_launcher() {
        val state = root / "state.json"
        os.environ["WAX_LAUNCHER_STATE"] = str(state)
        state.writeText("{\"current\": \"1.0.0\"}")
        assertEqual(launch.state(), dictOf(), "no launcher: a file that somebody left says nothing")
        os.environ["WAX_LAUNCHER_FD"] = "7"
        assertEqual(launch.state(), dictOf("current" to "1.0.0"))
        for (text in listOf("[1]", "half {", "")) {
            state.writeText(text)
            assertEqual(launch.state(), dictOf(), text)
        }
        state.unlink()
        assertEqual(launch.state(), dictOf())
        os.environ.pop("WAX_LAUNCHER_STATE")
        assertEqual(launch.state(), dictOf())
    }
}


class SignedTest : Base() {
    fun keys(vararg names: String) {
        for (name in names) {
            (root / name).writeText("key")
        }
    }

    fun openssl(vararg codes: Any?, block: (Mock) -> Unit) {
        patch(subprocess, "run", sideEffect = codes.map { c -> if (c is Int) subprocess.CompletedProcess(listOf<Any?>(), c) else c }, block = block)
    }

    @Test fun test_never_without_a_key_or_a_signature() {
        openssl(0) { run ->
            assertFalse(launch.signed(b("{}"), b("sig")))
            keys("release-key.pub")
            assertFalse(launch.signed(b("{}"), b("")))
            run.assertNotCalled()
        }
    }

    @Test fun test_one_of_the_keys_is_enough_and_openssl_gets_what_was_signed() {
        keys("release-key.pub", "release-key2.pub")
        val seen = mutableListOf<Any?>()

        fun run(a: List<Any?>): Any? {
            val command = (a[0] as List<*>).map { it as String }
            val sig = command[command.size - 2]; val data = command.last()
            seen.add(Triple(Path(command[4]).name, Path(sig).readBytes(), Path(data).readBytes()))
            return subprocess.CompletedProcess(command, if ("key2" in command[4]) 0 else 1)
        }

        patch(subprocess, "run", sideEffect = every(::run)) {
            assertTrue(launch.signed(b("{release}"), b("sig")))
        }
        assertEqual(seen, listOf(Triple("release-key.pub", b("sig"), b("{release}")), Triple("release-key2.pub", b("sig"), b("{release}"))))
    }

    @Test fun test_not_signed_when_openssl_says_no_or_cannot_be_asked() {
        keys("release-key.pub", "release-key2.pub")
        for (answers in listOf(Pair(1, 1), Pair(OSError("no openssl"), 0), Pair(subprocess.TimeoutExpired("openssl", 30), 0))) {
            subTest("answers" to answers) { openssl(answers.first, answers.second) {
                assertFalse(launch.signed(b("{}"), b("sig")))
            } }
        }
    }
}
