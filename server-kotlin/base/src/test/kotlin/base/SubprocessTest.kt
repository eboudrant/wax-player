package base

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The expected answers are those of Python 3.14.3. */
class SubprocessTest {
    private fun sh(x: String) = listOf("sh", "-c", x)

    private fun took(work: () -> Unit): Double = time.monotonic().let { began -> work(); time.monotonic() - began }

    @Test
    fun run() {
        val r = subprocess.run(sh("echo one; echo two >&2; exit 3"), captureOutput = true)
        assertEquals(listOf(3, "one\n", "two\n"), listOf(r.returncode, r.stdout.decode(), r.stderr.decode()))
        assertEquals("one\ntwo\n", subprocess.run(sh("echo one; echo two >&2"), stdout = subprocess.PIPE, stderr = subprocess.STDOUT).stdout.decode())
        assertEquals(0, subprocess.run(sh("echo nobody hears this"), stdout = subprocess.DEVNULL).stdout.size)
        assertEquals("", subprocess.run(listOf("cat"), stdin = subprocess.DEVNULL, captureOutput = true).stdout.decode())
        val data = ByteArray(3_000_000) { it.toByte() }
        assertArrayEquals("both ways at once", data, subprocess.run(listOf("cat"), input = data, captureOutput = true).stdout)
        assertEquals("who does not read it is no error", 0, subprocess.run(listOf("true"), input = data).returncode)
    }

    @Test
    fun texts() {
        val r = subprocess.run(sh("printf 'é\\r\\nb\\rc'; cat >&2"), text = true, captureOutput = true, input = "in")
        assertEquals(listOf("é\nb\nc", "in"), listOf(r.stdout, r.stderr))
        assertThrows(UnicodeError::class.java) { subprocess.run(sh("printf '\\377'"), text = true, captureOutput = true) }
    }

    @Test
    fun what_it_is_told_to_expect() {
        val e = assertThrows(subprocess.CalledProcessError::class.java) { subprocess.run(sh("echo x; exit 4"), check = true, captureOutput = true) }
        assertEquals("Command '['sh', '-c', 'echo x; exit 4']' returned non-zero exit status 4.", e.message)
        assertEquals("x\n", (e.output as ByteArray).decode())
        assertEquals("Command 'x' died with <Signals.SIGKILL: 9>.", subprocess.CalledProcessError(-9, "x").message)
        val late = assertThrows(subprocess.TimeoutExpired::class.java) { subprocess.run(sh("echo x; sleep 20"), timeout = 0.3, captureOutput = true) }
        assertEquals("Command '['sh', '-c', 'echo x; sleep 20']' timed out after 0.3 seconds", late.message)
        assertEquals("x\n", (late.output as ByteArray).decode())
        assertTrue((late as Any) is subprocess.SubprocessError)
        assertThrows(ValueError::class.java) { subprocess.run(sh(""), input = ByteArray(0), stdin = subprocess.PIPE) }
        assertThrows(ValueError::class.java) { subprocess.run(sh(""), captureOutput = true, stdout = subprocess.PIPE) }
    }

    @Test
    fun where_and_with_what() {
        val r = subprocess.run(sh("pwd; echo \$A; echo \$HOME"), cwd = "/", env = mapOf("A" to "b", "PATH" to "/bin:/usr/bin"), captureOutput = true)
        assertEquals("/\nb\n\n", r.stdout.decode())
        os.environ["FROM_US"] = "1"
        try {
            assertEquals("1\n", subprocess.run(sh("echo \$FROM_US"), captureOutput = true).stdout.decode())
        } finally {
            os.environ.remove("FROM_US")
        }
    }

    @Test
    fun what_is_not_there() {
        val e = assertThrows(FileNotFoundError::class.java) { subprocess.run(listOf("no-such-program")) }
        assertEquals("[Errno 2] No such file or directory: 'no-such-program'", e.message)
        assertEquals("/no/such", assertThrows(FileNotFoundError::class.java) { subprocess.run(listOf("true"), cwd = "/no/such") }.filename)
        assertEquals("sh", assertThrows(FileNotFoundError::class.java) { subprocess.run(listOf("sh"), env = mapOf("PATH" to "/no/such")) }.filename)
        assertEquals("/etc/hosts", assertThrows(PermissionError::class.java) { subprocess.run(listOf("/etc/hosts")) }.filename)
    }

    @Test
    fun how_it_ended() {
        for ((how, code) in listOf("kill -9 \$\$" to -9, "kill -15 \$\$" to -15, "exit 255" to 255, "exit 1" to 1)) assertEquals(how, code, subprocess.run(sh(how)).returncode)
        val p = subprocess.Popen(listOf("sleep", "20"))
        assertNull(p.poll())
        assertNull(p.returncode)
        assertThrows(subprocess.TimeoutExpired::class.java) { p.wait(0.05) }
        p.terminate()
        assertEquals(listOf(-15, -15, -15), listOf(p.wait(), p.poll(), p.returncode))
        p.kill()
        assertEquals(-9, subprocess.Popen(listOf("sleep", "20")).let { it.kill(); it.wait(timeout = 5) })
    }

    @Test
    fun what_it_says_as_it_comes() {
        val p = subprocess.Popen(sh("echo one; echo two; printf last; exec sleep 20"), stdin = subprocess.DEVNULL, stdout = subprocess.PIPE, stderr = subprocess.DEVNULL)
        time.sleep(0.2) // all of it is there then: `read1` gives what it has, and does not wait for more
        assertEquals("one\n", p.stdout.readline(1000).decode())
        assertEquals("tw", p.stdout.readline(2).decode())
        assertEquals("o\nlast", p.stdout.read1(65536).decode())
        threading.Timer(0.1, p::kill).start()
        assertEquals("the end, once it is killed", 0, p.stdout.read1(10).size)
        p.stdout.close()
        assertEquals(-9, p.wait())
        assertEquals("read of closed file", assertThrows(ValueError::class.java) { p.stdout.read1(1) }.message)
    }

    @Test
    fun what_was_said_before_it_was_killed_is_not_lost() {
        val p = subprocess.Popen(sh("echo one; echo two >&2; exec sleep 20"), stdout = subprocess.PIPE, stderr = subprocess.PIPE)
        time.sleep(0.3)
        p.kill()
        p.wait()
        assertEquals(listOf("one\n", "two\n"), listOf(p.stdout.read().decode(), p.stderr.single().decode()))
        with_(p) {}
    }

    @Test
    fun what_it_is_told() {
        val p = subprocess.Popen(listOf("cat"), stdin = subprocess.PIPE, stdout = subprocess.PIPE)
        p.stdin.write("a".encode())
        p.stdin.flush()
        assertEquals("a", p.stdout.read1(10).decode())
        p.stdin.close()
        assertEquals("write to closed file", assertThrows(ValueError::class.java) { p.stdin.write("a".encode()) }.message)
        assertEquals(listOf("", 0), listOf(p.stdout.read().decode(), p.wait()))
        val gone = subprocess.Popen(listOf("true"), stdin = subprocess.PIPE)
        gone.wait()
        assertThrows(BrokenPipeError::class.java) { repeat(9) { gone.stdin.write(ByteArray(100_000)) } }
        assertEquals("stdout is None", assertThrows(AttributeError::class.java) { gone.stdout }.message)
    }

    @Test
    fun communicate() {
        val p = subprocess.Popen(sh("cat; exec sleep 0.4"), stdin = subprocess.PIPE, stdout = subprocess.PIPE)
        assertThrows(subprocess.TimeoutExpired::class.java) { p.communicate("x".encode(), timeout = 0.1) }
        assertEquals("nothing was lost", "x", p.communicate(timeout = 10).first.decode())
        val t = subprocess.Popen(sh("read a; echo \$a again; echo more"), text = true, stdin = subprocess.PIPE, stdout = subprocess.PIPE)
        t.stdin.write("hey\n")
        assertEquals("hey again\n", t.stdout.readline())
        assertEquals("more\n" to "", t.communicate())
        assertEquals(0, t.returncode)
    }

    @Test
    fun onto_a_file() {
        val f = java.io.File.createTempFile("said", ".txt")
        try {
            val to = open(f.path, "wb")
            subprocess.run(sh("echo one; echo two >&2"), stdout = to, stderr = to)
            subprocess.run(sh("echo three"), stdout = to)
            to.close()
            assertEquals("one\ntwo\nthree\n", f.readText())
        } finally {
            f.delete()
        }
    }

    @Test
    fun what_it_does_before_it_begins() {
        fun nice() = os.nice(7)
        fun of(run: (List<String>) -> subprocess.CompletedProcess) = run(sh("ps -o nice= -p \$\$")).stdout.decode().strip().toInt()
        val now = of { subprocess.run(it, captureOutput = true) }
        assertEquals(now + 7, of { subprocess.run(it, captureOutput = true, preexecFn = ::nice) })
        assertEquals("ours stays", now, of { subprocess.run(it, captureOutput = true) })
        assertNull(subprocess.before)
        assertEquals("no-such-program", assertThrows(FileNotFoundError::class.java) { subprocess.run(listOf("no-such-program"), preexecFn = ::nice) }.filename)
    }

    @Test
    fun what_only_a_program_without_java_can() {
        for (run in listOf<() -> Any?>({ subprocess.run(sh("true"), user = 1) }, { subprocess.Popen(sh("true"), startNewSession = true) }, { subprocess.run(sh("true"), passFds = listOf(5)) }))
            assertEquals("never without it instead", errno.ENOTSUP, assertThrows(OSError::class.java) { run() }.errno)
        val gone = subprocess.Popen(listOf("true")).let { it.wait(); it.pid }
        assertThrows(ProcessLookupError::class.java) { os.kill(gone, 15) }
        assertThrows(ProcessLookupError::class.java) { os.killpg(gone, 9) }
        assertThrows(ChildProcessError::class.java) { os.waitpid(-gone, 0) }
        val p = subprocess.Popen(listOf("sleep", "20"))
        os.kill(p.pid, 15)
        assertEquals(-15, p.wait())
    }

    // ── sys, resource ──

    @Test
    fun what_is_said() {
        val out = io.StringIO()
        val before = sys.stdout
        sys.stdout = out
        try {
            print("a", 1, null, sep = "-", end = "!")
            sys.say("b")
            print("c", file = io.StringIO())
        } finally {
            sys.stdout = before
        }
        assertEquals("a-1-None!b", out.getvalue())
        val p = subprocess.run(listOf(sys.executable, "-cp", System.getProperty("java.class.path"), "base.ThreadingProgram", "bytes"), captureOutput = true)
        assertEquals("one\n\u00ff\ntwo\n", p.stdout.decode("latin-1"))
    }

    @Test
    fun the_error_that_is_handled() {
        assertNull(sys.exception())
        val (a, b) = ValueError("a") to ValueError("b")
        val seen = sys.handling(a) { listOf(sys.exception(), sys.handling(b) { sys.exception() }, sys.exception()) }
        assertEquals(listOf(a, b, a), seen)
        assertNull(sys.exception())
    }

    @Test
    fun the_program_itself() {
        assertEquals(3, assertThrows(SystemExit::class.java) { sys.exit(3) }.code)
        assertTrue(sys.platform in listOf("darwin", "linux"))
        assertTrue(sys.executable.endsWith("java"))
        assertEquals(sys.executable, sys.origArgv[0])
        assertEquals(sys.version, sys.versionInfo.joinToString("."))
        assertEquals(sys.version, platform.pythonVersion())
    }

    @Test
    fun how_many_files() {
        val (now, most) = resource.getrlimit(resource.RLIMIT_NOFILE)
        assertTrue("$now $most", now >= 256 && (most >= now || most == resource.RLIM_INFINITY))
        assertThrows(OSError::class.java) { resource.setrlimit(resource.RLIMIT_NOFILE, 1024 to most) }
        assertThrows(ValueError::class.java) { resource.getrlimit(99) }
    }

    @Test
    fun a_file_for_oneself() {
        val name = java.io.File.createTempFile("lock", "").path
        val f = open(name, "w")
        fcntl.flock(f, fcntl.LOCK_EX or fcntl.LOCK_NB)
        assertThrows(BlockingIOError::class.java) { fcntl.flock(open(name, "w"), fcntl.LOCK_EX or fcntl.LOCK_NB) }
        fcntl.flock(f, fcntl.LOCK_UN)
        open(name, "w").let { fcntl.flock(it, fcntl.LOCK_EX or fcntl.LOCK_NB); fcntl.flock(it, fcntl.LOCK_UN) }
        assertFalse(java.io.File(name).let { it.delete(); it.exists() })
    }
}
