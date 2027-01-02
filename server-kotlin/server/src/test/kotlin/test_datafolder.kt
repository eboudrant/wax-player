/** The data folder is looked at before the start (server/datafolder.py): said once and in plain words, never a loop of tracebacks. */
package test_datafolder

import base.*
import org.junit.Test
import server.*
import testing.*

val ROOT = Path(__test__).parent.parent
val ROOT_USER = os.name == "posix" && os.geteuid() == 0


/** In place of datafolder.refused: refused at the first look, not at the next one. */
fun once(error: OSError): () -> OSError? {
    val looks = listOf(error, null).iterator()
    return { next(looks) }
}


class DataFolder : TestCase() {
    lateinit var data: Path
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory(ignoreCleanupErrors = true)
        addCleanup { tmp.cleanup() }
        data = Path(tmp.name) / "data"
        data.mkdir()
    }

    fun shut(path: Path, mode: Int = "500".toInt(8)) {
        val was = path.stat().stMode
        path.chmod(mode)
        addCleanup { path.chmod(was) }
    }

    /** What is said until it starts. `then`: what happens in each pause; one pause more is a failure. */
    fun wait(vararg then: () -> Any?, opened: Boolean = true): String {
        val steps = then.iterator(); val out = io.StringIO()
        redirectStdout(out) {
            datafolder.wait(data, opened = opened, sleep = { _ -> next(steps)() })
        }
        return out.getvalue()
    }

    @Test fun test_a_folder_that_is_all_right_is_left_as_it_was_and_nothing_is_said() {
        (data / "art").mkdir()
        (data / "user.db").writeBytes(b("mine"))
        assertEqual(wait(), "")
        assertEqual(data.iterdir().map { p -> p.name }.toList().sorted(), listOf("art", "user.db"))
        assertEqual((data / "user.db").readBytes(), b("mine"))
    }

    @Test fun test_a_new_folder_is_made() {
        data = data / "new" / "data"
        assertEqual(wait(), "")
        assertEqual(data.iterdir().toMutableList(), listOf<Any?>())
    }

    @Test fun test_a_folder_that_may_not_be_written_in_is_said_once_and_it_starts_when_it_may() {
        skipIf(ROOT_USER, "root may write everywhere")
        shut(data)
        var said = ""
        patch(datafolder, "_inAContainer", returnValue = true) {
            said = wait({ null }, { null }, { data.chmod("700".toInt(8)) })
        }
        assertEqual(said.count("may not write in its data folder"), 1)
        for (words in listOf(str(data), "user ${s(os.getuid())}, group ${s(os.getgid())}", "Control Panel > Shared Folder", "Nothing was changed", "starts")) {
            assertIn(words, said)
        }
        assertEqual(data.iterdir().toMutableList(), listOf<Any?>())
    }

    @Test fun test_the_databases_in_it_are_looked_at_too() {
        skipIf(ROOT_USER, "root may write everywhere")
        (data / "user.db").writeBytes(b("mine"))
        shut(data / "user.db", "400".toInt(8))
        val said = wait({ (data / "user.db").chmod("600".toInt(8)) })
        assertIn("may not change user.db", said)
    }

    @Test fun test_the_settings_file_is_to_be_read_and_no_more() {
        skipIf(ROOT_USER, "root may read everything")
        val env = data / ".env"
        env.writeText("BONJOUR=0\n")
        shut(env, "400".toInt(8))
        assertEqual(wait(), "")
        env.chmod(0)
        assertIn("may not read .env", wait({ env.chmod("600".toInt(8)) }))
    }

    @Test fun test_a_folder_inside_that_is_shut_is_said_and_it_starts() {
        skipIf(ROOT_USER, "root may write everywhere")
        for (name in listOf("art", "queues", "meters")) {
            (data / name).mkdir()
        }
        shut(data / "art")
        shut(data / "queues")
        val said = wait()
        assertIn("may not write in art, queues, in its data folder", said)
        assertNotIn("looks again", said)
    }

    fun _full(block: () -> Unit) {
        patch(datafolder, "refused", sideEffect = once(OSError(errno.ENOSPC, "No space left on device"))) { _ -> block() }
    }

    @Test fun test_a_full_disk_waits_when_there_is_nothing_yet() {
        var said = ""
        _full {
            said = wait({ null })
        }
        assertIn("is full", said)
        assertIn("looks again", said)
    }

    @Test fun test_a_full_disk_with_data_starts_as_before() {
        for (name in datafolder.DATABASES) {
            (data / name).touch()
        }
        var said = ""
        _full {
            said = wait()
        }
        assertIn("is full", said)
        assertNotIn("looks again", said)
        _full {  // but not when they did not open
            assertIn("looks again", wait({ null }, opened = false))
        }
    }

    @Test fun test_a_disk_that_fails_in_another_way() {
        patch(datafolder, "refused", sideEffect = once(OSError(errno.EROFS, "Read-only file system"))) { _ ->
            assertIn("Read-only file system", wait({ null }))
        }
    }

    @Test fun test_the_real_server_waits_without_a_traceback() {
        skipIf(ROOT_USER, "root may write everywhere")
        shut(data)
        val env = os.environ + ("PYTHONUNBUFFERED" to "1")  // and it ends by itself should it never say it
        val server = subprocess.Popen(
            ports.program("server.MainKt", "--data", str(data), "--offline"), stdout =
            subprocess.PIPE, stderr = subprocess.STDOUT, text = true, env = env,
        )
        val late = threading.Timer(30, { server.kill() })
        late.start()
        var said = ""
        try {
            while (true) {
                if ("looks again" in said) break
                val line = server.stdout.readline()
                if (line.isEmpty()) break
                said += line
            }
            assertIsNone(server.poll())
        } finally {
            late.cancel()
            server.terminate()
            said += server.communicate(timeout = 10).first
        }
        assertIn("may not write in its data folder", said)
        assertIn("stopped", said)
        assertNotIn("Traceback", said)
    }

    @Test fun test_a_library_that_may_only_be_read_starts_as_before() {
        skipIf(ROOT_USER, "root may write everywhere")
        for (name in datafolder.DATABASES) {
            (data / name).touch()
        }
        shut(data / "library.db", "400".toInt(8))
        val said: String
        assertNotIn("looks again", wait().also { said = it })
        assertIn("may not write in library.db", said)
        (data / "library.db").chmod(0)
        assertIn("may not read library.db", wait({ (data / "library.db").chmod("600".toInt(8)) }))
    }

    @Test fun test_where_nothing_may_be_taken_away_it_starts() {
        patch(Path::class, "unlink", sideEffect = PermissionError(errno.EACCES, "no")) { _ ->
            assertEqual(wait(), "")
        }
    }

    @Test fun test_the_images_own_user_is_told_to_name_one() {
        var said = ""
        patch(datafolder, "_inAContainer", returnValue = true) { patch(os, "getuid", returnValue = 999) {
            said = "\n".join(datafolder._whatToDo(data))
        } }
        assertLess(said.indexOf("id <name>"), said.indexOf("PUID=<uid>"))
        assertNotIn("Shared Folder", said)
    }

    @Test fun test_databases_that_do_not_open_for_want_of_room_are_opened_again() {
        val connect = Mock(sideEffect = listOf(sqlite3.OperationalError("database or disk is full"), null))
        patch(config, "DATA_DIR", 
            data) { patch(database, "connect",
            connect) { patch(
            datafolder, "refused", returnValue = OSError(errno.ENOSPC, "full")) { patch(
            datafolder, "wait") { wait ->
            start._open(own = true)
            wait.assertCalledOnceWith(data, false)  // Python: (data, opened=False); a Kotlin call is seen by place
            assertEqual(connect.callCount, 2)
            connect.sideEffect = sqlite3.OperationalError("database or disk is full")
            assertRaises<sqlite3.OperationalError> {  // inside another program: that one is told, and not held up
                start._open(own = false)
            }
            wait.assertCalledOnce()
        } } } }
        connect.sideEffect = sqlite3.OperationalError("something else")
        patch(database, "connect", connect) { assertRaises<sqlite3.OperationalError> {
            start._open(own = true)
        } }
    }

    @Test fun test_every_name_in_the_data_folder_is_known_here() {
        val names = (ROOT / "kotlin/server/src/main/kotlin/server").glob("*.kt").flatMap { f -> re.findall("""DATA_DIR / "([^"${'$'}]+)""""  /* not a name put together, as Python passes its f-strings by */, f.readText()) }.toMutableSet()
        assertGreater(len(names), 10)
        assertEqual(names - (datafolder.OWNERS + datafolder.OTHERS + listOf(datafolder.SETTINGS, "queue.json", "update-nas")).toSet(), mutableSetOf<Any?>())
    }
}


class AnswersTest : TestCase() {
    @Test fun test_a_folder_that_may_not_even_be_looked_at_counts_as_there() {
        fun shut(): Boolean {
            throw PermissionError(13, "no")
        }

        assertTrue(datafolder._is(::shut))
        assertFalse(datafolder._is({ false }))
    }

    @Test fun test_the_advice_is_for_where_the_server_runs() {
        val folder = Path("/somewhere/data")
        patch(datafolder, "_inAContainer", returnValue = false) {
            assertIn("Give that user the right", datafolder._whatToDo(folder)[0])
        }
        patch(datafolder, "_inAContainer", returnValue = true) {
            patch(os, "getuid", returnValue = datafolder.IMAGE_USER) {
                assertIn("PUID", "".join(datafolder._whatToDo(folder)))
            }
            patch(os, "getuid", returnValue = 501) {
                assertIn("File Station", "".join(datafolder._whatToDo(folder)))
            }
        }
    }

    @Test fun test_any_other_trouble_with_the_folder_is_said_and_nothing_starts() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        var start: Any? = null
        var said: Any? = null
        patch(datafolder, "refused", returnValue = OSError(errno.EIO, "Input/output error")) {
            val (start_, said_) = datafolder.look(Path(tmp.name)); start = start_; said = said_
        }
        assertFalse(start)
        assertEqual(said[1], "The system says: Input/output error.")
    }
}
