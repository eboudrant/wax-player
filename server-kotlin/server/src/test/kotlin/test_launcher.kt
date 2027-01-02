/** launcher/launcher.py (docs/self-update.md): the real launcher in a process of its own, against a pretend GitHub, with a key made for the
 * test and tiny pretend apps. Nothing that is not whole and signed ever runs, and a version that does not start is left again. */
package test_launcher

import base.*
import launcher.launcher
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import ports.freePort
import server.*
import testing.*

val ROOT = Path(__test__).resolve().parent.parent


val APP = """import http.server, json, os, sys, threading, time
VERSION = os.environ["WAX_VERSION"]
MODE = "@MODE@"
if MODE == "no_module":
    import a_module_that_is_not_there
if "--version" in sys.argv:
    print("wax-player", VERSION)
    sys.exit()
fd, port = int(os.environ["WAX_LAUNCHER_FD"]), int(sys.argv[1])
print("hello from", VERSION, flush=True)
if MODE == "crash":
    print("cannot open the library", flush=True)
    sys.exit(1)
class H(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        body = json.dumps({"version": VERSION, "pid": os.getpid()}).encode()
        self.send_response(200); self.send_header("Content-Length", str(len(body))); self.end_headers(); self.wfile.write(body)
    def do_POST(self):
        line = self.rfile.read(int(self.headers["Content-Length"]))
        self.send_response(204); self.end_headers()
        if line == b"again":
            threading.Timer(0.1, os.execv, (sys.executable, sys.orig_argv)).start()
        elif line == b"end":
            os._exit(7)
        else:
            os.write(fd, line)
if MODE == "silent":
    time.sleep(3600)
httpd = http.server.ThreadingHTTPServer(("127.0.0.1", port), H)
os.write(fd, b"ready %d\n" % port)
if MODE == "ends_later":
    threading.Timer(1.0, os._exit, (3,)).start()
httpd.serve_forever()
"""

/** Python's `RUN`, the words `python -c` got there: a launcher with these settings, in a program of its own. */
fun main(args: Array<String>) = sys.main(args) {
    val d = json.loads(sys.argv[1]) as Map<*, *>
    fun seconds(name: String, or: Double) = (d[name] as Number?)?.toDouble() ?: or
    val settings = launcher.Settings(
        uid = int(d["uid"]), gid = int(d["gid"]), args = (d["args"] as List<*>).map { it as String }, image = d["image"] as String,
        app = Path(d["app"] as String), code = Path(d["code"] as String), keys = Path(d["keys"] as String), releases = d["releases"] as String,
        answerSeconds = seconds("answer_seconds", 600.0), settleSeconds = seconds("settle_seconds", 120.0), stopSeconds = seconds("stop_seconds", 8.0),
    )
    sys.exit(launcher.Launcher(settings).run())
}


/** tools/make_release.py, which makes releases and is not the server: it stays Python, and is asked in a program of its own. */
object makeRelease {
    private val CALL = """
import base64, json, sys
from pathlib import Path
sys.path.insert(0, sys.argv[1] + "/tools")
sys.path.insert(0, sys.argv[1])
import make_release as m
what, a = sys.argv[2], json.load(sys.stdin)
b64 = lambda d: {n: base64.b64encode(v).decode() for n, v in d.items()}
if what == "make":
    said = m.make({n: base64.b64decode(v) for n, v in a[0].items()}, a[1], Path(a[2]), a[3], a[4], a[5])
elif what == "sign":
    said = m.sign(Path(a[0]), Path(a[1]))
elif what == "check":
    said = m.check(Path(a[0]), a[1], Path(a[2]), a[3])
elif what == "large_change":
    said = m.large_change(a[0], a[1], None if a[2] is None else Path(a[2]), Path(a[3]))
elif what == "app_files":
    said = b64(m.app_files())
elif what == "runtime_files":
    said = m.runtime_files()
json.dump(said, sys.stdout)
"""

    private fun call(what: String, vararg args: Any?): Any? {
        val ran = subprocess.run(
            listOf("python3", "-B", "-c", CALL, str(ROOT), what), input = json.dumps(args.toList()).encode(), captureOutput = true,
        )
        if (ran.returncode != 0) {
            throw SystemExit(ran.stderr.decode().strip())  // Python's SystemExit: its words are the last there
        }
        return json.loads(ran.stdout.decode())
    }

    val RUNTIME: Path get() = ROOT / "launcher" / "runtime.json"

    fun make(files: Map<String, ByteArray>, version: String, out: Path, runtime: Int, urgent: Boolean = false, manualSince: String = "") {
        call("make", files.mapValues { base64.b64encode(it.value).decode() }, version, str(out), runtime, urgent, manualSince)
    }

    fun sign(out: Path, key: Path) {
        call("sign", str(out), str(key))
    }

    fun check(out: Path, version: String, keys: Path, runtime: Int) {
        call("check", str(out), version, str(keys), runtime)
    }

    fun largeChange(version: String, kind: String, previous: Path?, keys: Path): String =
        call("large_change", version, kind, previous?.let { str(it) }, str(keys)) as String

    fun appFiles(): Map<String, ByteArray> = (call("app_files") as Map<*, *>).entries.associate { it.key as String to base64.b64decode(it.value as String) }

    fun runtimeFiles(): Any? = call("runtime_files")
}


fun app(mode: String = "good"): Map<String, ByteArray> {
    return mapOf("server.py" to APP.replace("@MODE@", mode).encode(), "server/__init__.py" to b(""), "static/js/a.js" to b("1"))
}


/** The pretend GitHub's server, with what Python puts on it. */
class GitHubServer : http.server.ThreadingHTTPServer(Pair("127.0.0.1", 0), ::GitHub) {
    val files: MutableMap<String, Any> = sharedMap()  // path -> bytes, or {"cut": bytes}, {"to": address}, {"slow": bytes, "gate": Event}, "endless"
    val asked: MutableList<Pair<String, String?>> = sharedList()
    override val daemonThreads: Boolean get() = true
}


open class GitHub : http.server.BaseHTTPRequestHandler() {
    override fun logMessage(format: String, vararg args: Any?) {
        // nothing
    }

    override fun doGET() {
        val server = this.server as GitHubServer
        server.asked.add(Pair(path, headers["User-Agent"]))
        val f = server.files[path]
        try {
            if (f == null) {
                sendError(404)
            } else if (f == "endless") {
                sendResponse(200)
                endHeaders()
                while (true) {
                    wfile.write(ByteArray(65536) { 'x'.code.toByte() })
                }
            } else if ((f is Map<*, *>) && "to" in f) {
                sendResponse(302)
                sendHeader("Location", f["to"] as String)
                endHeaders()
            } else {
                val data = (if (f is ByteArray) f else if ("cut" in f as Map<*, *>) f["cut"] else (f as Map<*, *>)["slow"]) as ByteArray
                if ((f is Map<*, *>) && "gate" in f) {
                    (f["gate"] as threading.Event).wait(20)
                }
                sendResponse(200)
                sendHeader("Content-Length", str(len(data)))
                endHeaders()
                wfile.write(if ((f is Map<*, *>) && "cut" in f) data.cut(0, len(data).floorDiv(2)) else data)
            }
        } catch (e: OSError) {
            // nothing
        }
    }
}


fun makeKey(folder: Path, name: String): Path {
    val key = folder / "$name.pem"
    subprocess.run(listOf("openssl", "genrsa", "-out", str(key), "2048"), check = true, captureOutput = true)
    return key
}


class LauncherTest : TestCase() {
    lateinit var t: Path
    lateinit var code: Path
    lateinit var imageApp: Path
    lateinit var github: GitHubServer
    var port = 0
    var process: subprocess.Popen? = null
    var log: File? = null
    val apart = true  // each test stands alone: tools/run_tests.py deals them out

    companion object {
        lateinit var shared: tempfile.TemporaryDirectory
        lateinit var keys: Path
        lateinit var key: Path
        lateinit var otherKey: Path
        @AfterClass @JvmStatic fun tearDownClass() {  // Python: addClassCleanup
            shared.cleanup()
        }

        @BeforeClass @JvmStatic fun setUpClass() {
            shared = tempfile.TemporaryDirectory()
                        val t = Path(shared.name)
            key = makeKey(t, "key"); otherKey = makeKey(t, "other")
            keys = t / "keys"
            keys.mkdir()
            subprocess.run(listOf("openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")), check = true, captureOutput = true)
        }
    }

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        t = Path(tmp.name)
        code = t / "code"
        imageApp = t / "app"
        writeApp(app())
        github = GitHubServer()
        threading.Thread(target = { github.serveForever() }, daemon = true).start()
        addCleanup { github.serverClose() }
        addCleanup { github.shutdown() }
        port = freePort()
        process = null
        addCleanup { kill() }
    }

    // the pretend world

    fun writeApp(files: Map<String, ByteArray>) {
        for ((n, data) in files) {
            val f = imageApp / n
            f.parent.mkdir(parents = true, existOk = true)
            f.writeBytes(data)
        }
    }

    fun release(version: String, files: Map<String, ByteArray>? = null, runtime: Int = 1, key: Path? = null, under: String? = null): Path {
        val out = t / "release-$version"
        shutil.rmtree(out, ignoreErrors = true)
        makeRelease.make(files ?: app(), version, out, runtime)
        makeRelease.sign(out, key ?: LauncherTest.key)
        serve(out, version, under ?: version)
        return out
    }

    fun serve(out: Path, version: String, under: String) {
        for (f in out.iterdir()) {
            github.files["/v$under/${f.name.replace(version, under)}"] = f.readBytes()
        }
    }

    fun launch(vararg settings: Pair<String, Any?>, image: String = "0.10.0", wait: Boolean = true): String? {
        // a launcher gives its server a pipe (`passFds`), which Java cannot: the launcher without Java is tried by launcher/src/native/try_launcher.py
        skipTest("Java can give a program it starts no pipe of its own")
        val s = dictOf(
            "uid" to 1000, "gid" to 1000, "args" to mutableListOf(str(port)), "image" to image, "app" to str(imageApp), "code" to str(code), "keys" to str(keys),
            "releases" to "http://127.0.0.1:${github.serverPort}", "answer_seconds" to 20, "settle_seconds" to 0.8, "stop_seconds" to 3, *settings,
        )
        log = open(t / "log", "ab")
        val opened = log!!
        addCleanup { opened.close() }
        process = subprocess.Popen(ports.program("test_launcher.Test_launcherKt", json.dumps(s)), stdout = log, stderr = log)
        if (wait) {
            return until(::running, "the server answers") as String
        }
        return null
    }

    /** As a power cut: the launcher and the server at once. */
    fun kill() {
        val pid = this.pid()
        val p0 = process
        for (p in listOf(if (p0 != null && p0.poll() == null) p0.pid else null, pid)) {
            if (p != null && p != 0) {
                try {
                    os.kill(p, signal.SIGKILL)
                } catch (e: ProcessLookupError) {
                    // nothing
                }
            }
        }
        if (p0 != null) {
            p0.wait()
        }
    }

    fun stop(): Int {
        process!!.terminate()
        return process!!.wait(10)
    }

    fun status(): Dict {
        try {
            with_(urllib.request.urlopen("http://127.0.0.1:${s(port)}/api/status", timeout = 2)) { r ->
                return json.loads(r.read()) as Dict
            }!!
        } catch (e: Exception) { if (e !is OSError && e !is ValueError && e !is http.client.HTTPException) throw e  // also an answer cut off: the launcher stops the old version at any moment
            return dictOf()
        }
    }

    fun running(): String {
        return status().str("version", "")
    }

    fun pid(): Int {
        return status().int("pid", 0)
    }

    fun ask(line: String) {
        urllib.request.urlopen("http://127.0.0.1:${s(port)}/", data = line.encode(), timeout = 5).close()
    }

    val state: Dict get() {
        return json.loads((code / "state.json").readText()) as Dict
    }

    fun until(what: () -> Any?, why: Any?, seconds: Int = 20): Any? {
        val end = time.monotonic() + seconds
        while (time.monotonic() < end) {
            val got = what()
            if (truthy(got)) {
                return got
            }
            time.sleep(0.05)
        }
        fail("${s(why)}: not within $seconds s\n${(t / "log").readText()}")
    }

    fun outcome(expected: Any?, seconds: Int = 20): Dict {
        until({ (state["result"] as? Map<*, *>)?.get("outcome") == expected }, expected, seconds)
        return state["result"] as Dict
    }

    fun settled() {
        until({ !truthy(state["trial"]) }, "the trial ends")
    }

    fun versions(): Set<Any?> {
        return (code / "versions").iterdir().map { p -> p.name }.toMutableSet()
    }

    fun assertUntouched(pid: Any?, version: String = "0.10.0") {
        assertEqual(this.pid(), pid, "the server was stopped")
        assertEqual(state["current"], version)
        assertEqual(versions(), mutableSetOf<Any?>())
        assertIsNone(state["step"])
    }

    fun refused(says: Any?, version: String = "0.10.1", outcome: String = "failed"): Dict {
        val pid = this.pid(); val before = state["result"]
        ask("update $version\n")
        until({ state["result"] !in listOf(null, before) }, "a result of its own")
        val r = this.outcome(outcome)
        assertIn(says, r["message"])
        assertUntouched(pid)
        return r
    }

    // starting

    @Test fun test_first_start_runs_the_image() {
        assertEqual(launch(), "0.10.0")
        assertEqual(Triple(state["current"], state["image"], state["previous"]), Triple("0.10.0", "0.10.0", ""))
        assertEqual(github.asked, listOf<Any?>(), "nothing is asked of GitHub before an update is asked for")
        // a thread copies its lines: it answers, and could be stopped, before the first is there
        until({ "hello from 0.10.0" in (t / "log").readText() }, "what it says is in our log")
        assertEqual(stop(), 0)
    }

    @Test fun test_off_without_a_key_for_root_and_for_main_images() {
        for ((why, settings) in listOf(Pair("no_key", dictOf("keys" to str(t))), Pair("root", dictOf("uid" to 0)), Pair("not_release", dictOf("image" to "main-abc")))) {
            subTest(msg = why) {
                release("0.10.1")
                val version = launch(*settings.pairs)
                assertEqual(version, settings.get("image", "0.10.0"))
                ask("update 0.10.1\n")
                time.sleep(0.3)
                assertEqual(github.asked, listOf<Any?>())
                assertIn("updates from the page are off ($why)", (t / "log").readText())
                stop()
            }
        }
    }

    @Test fun test_the_servers_end_is_the_containers() {
        launch()
        ask("end")
        assertEqual(process!!.wait(10), 7)
    }

    // an update

    @Test fun test_an_update() {
        for (v in listOf("0.10.1", "0.10.2", "0.11.0")) {
            release(v)
        }
        launch()
        val gate = threading.Event()
        val path = "/v0.10.1/wax-player-0.10.1.zip"
        github.files[path] = dictOf("slow" to github.files[path], "gate" to gate)
        ask("update 0.10.1\n")
        until({ github.asked.any { (p, _) -> p == path } }, "the zip is asked for")
        assertEqual(running(), "0.10.0", "the old version goes on while the new one is downloaded")
        assertEqual(state["step"]["state"], "downloading")
        gate.set()
        val r = outcome("updated")
        assertEqual(Triple(r["from"], r["to"], running()), Triple("0.10.0", "0.10.1", "0.10.1"))
        settled()
        assertEqual(Pair(state["current"], state["previous"]), Pair("0.10.1", "0.10.0"))
        assertEqual(github.asked.map { (_, a) -> a }.toMutableSet(), mutableSetOf("wax-player"), "nothing else is said to GitHub")
        for (v in listOf("0.10.2", "0.11.0")) {
            ask("update $v\n")
            until({ running() == v }, "$v runs")
            settled()
        }
        // the trial's end is noted first, then the older versions are deleted
        until({ "0.10.1" !in versions() }, "the older version is deleted")
        assertEqual(versions(), mutableSetOf("0.10.2", "0.11.0"), "this one and the one before are kept")
        assertEqual((code / "incoming").iterdir().toMutableList(), listOf<Any?>())
        // the container starts again: the same version
        stop()
        assertEqual(launch(), "0.11.0")
    }

    @Test fun test_back_and_forward() {
        release("0.10.1")
        launch()
        ask("update 0.10.1\n")
        outcome("updated")
        settled()
        ask("back 0.9.0\n")
        ask("back 0.10.0\n")
        outcome("went_back")
        settled()
        assertEqual(Triple(running(), state["previous"], state["skipped"]), Triple("0.10.0", "0.10.1", dictOf("0.10.1" to "left")))
        val asked = len(github.asked)
        ask("update 0.10.1\n")
        outcome("updated")
        assertEqual(Triple(running(), state["skipped"], len(github.asked)), Triple("0.10.1", dictOf(), asked), "still there: not downloaded again")
    }

    @Test fun test_a_restore_keeps_the_pipe() {
        release("0.10.1")
        launch()
        ask("again")
        time.sleep(0.5)
        until(::running, "it answers after os.execv")
        ask("update 0.10.1\n")
        outcome("updated")
    }

    @Test fun test_odd_requests() {
        release("0.10.1")
        launch()
        val pid = this.pid()
        for (line in listOf(
            "update 0.10.1; rm -rf /",
            "update latest",
            "update 0.10.0",
            "update 0.9.9",
            "update ../0.10.1",
            "back 0.10.1",
            "x".repeat(5000),
            "",
            "update  0.10.1",
            "ready 99999",
        )) {
            ask(line + "\n" as String)
        }
        time.sleep(0.5)
        assertUntouched(pid)
        assertEqual(github.asked, listOf<Any?>())
        assertNotIn("rm -rf", (t / "log").readText(), "a request is never repeated in the log")
        ask("update 0.10.1\n")
        outcome("updated")
    }

    // downloads that are not right

    @Test fun test_cut_short() {
        for (name in listOf("release.json", "release.json.sig", "wax-player-0.10.1.zip")) {
            subTest(msg = name) {
                release("0.10.1")
                val path = "/v0.10.1/$name"
                github.files[path] = dictOf("cut" to github.files[path])
                shutil.rmtree(code, ignoreErrors = true)
                launch()
                refused("cut short")
                stop()
            }
        }
    }

    @Test fun test_not_there_endless_or_sent_elsewhere() {
        launch()
        refused("no download")
        release("0.10.1")
        github.files["/v0.10.1/release.json"] = "endless"
        refused("bigger than it should be")
        github.files["/v0.10.1/release.json"] = dictOf("to" to "ftp://127.0.0.1/release.json")
        refused("did not answer")
    }

    @Test fun test_wrong_signature() {
        release("0.10.1", key = otherKey)
        launch()
        refused("the signature is not Wax Player's")
        val out = release("0.10.1")
        github.files["/v0.10.1/release.json"] = (out / "release.json").readBytes().replace(b("\u0022runtime\u0022: 1"), b("\u0022runtime\u0022: 2"))
        refused("the signature is not Wax Player's")  // refused before it is read: not "needs a new image"
        assertFalse(github.asked.any { (p, _) -> p.endsWith(".zip") })
    }

    @Test fun test_an_older_release_under_a_new_number() {
        release("0.9.0", under = "0.10.1")
        launch()
        refused("holds another version")
    }

    @Test fun test_a_release_for_a_newer_image() {
        release("0.10.1", runtime = 2)
        launch()
        refused("needs a new image", outcome = "needs_image")
        assertFalse(github.asked.any { (p, _) -> p.endsWith(".zip") })
    }

    @Test fun test_a_zip_that_is_not_the_listed_one() {
        val out = release("0.10.1")
        val other = t / "other"
        makeRelease.make(app() + ("server.py" to b("print('not ours')")), "0.10.1", other, 1)
        for (data in listOf((other / "wax-player-0.10.1.zip").readBytes(), b("\u0000") * (out / "wax-player-0.10.1.zip").stat().stSize)) {
            github.files["/v0.10.1/wax-player-0.10.1.zip"] = data
            shutil.rmtree(code, ignoreErrors = true)
            launch()
            refused("Nothing was changed")
            stop()
        }
    }

    @Test fun test_a_version_that_cannot_load() {
        release("0.10.1", app("no_module"))
        launch()
        refused("did not pass its rehearsal")
    }

    // versions that do not start

    fun rollsBack(mode: String, says: Any?, vararg settings: Pair<String, Any?>): Dict {
        release("0.10.1", app(mode))
        launch(*settings)
        ask("update 0.10.1\n")
        val r = outcome("rolled_back")
        assertIn(says, r["message"])
        until({ running() == "0.10.0" }, "the old version runs again")
        val s = state
        assertEqual(listOf(s["current"], s["previous"], s["trial"], s["skipped"]), listOf("0.10.0", "", null, dictOf("0.10.1" to "failed")))
        return r
    }

    @Test fun test_it_ends_at_its_start() {
        val began = time.monotonic()
        val r = rollsBack("crash", "it ended by itself", "answer_seconds" to 600)
        assertLess(time.monotonic() - began, 15, "back at once, no waiting")
        assertIn("cannot open the library", r["log"])
        stop()
        assertEqual(launch(), "0.10.0")
    }

    @Test fun test_it_never_answers() {
        rollsBack("silent", "it did not answer within", "answer_seconds" to 2)
    }

    @Test fun test_it_ends_a_moment_later() {
        rollsBack("ends_later", "it ended by itself", "settle_seconds" to 30)
    }

    @Test fun test_a_second_update_fails_and_the_first_stays() {
        release("0.10.1")
        release("0.10.2", app("crash"))
        launch()
        ask("update 0.10.1\n")
        outcome("updated")
        settled()
        ask("update 0.10.2\n")
        outcome("rolled_back")
        until({ running() == "0.10.1" }, "0.10.1 runs again")
        assertEqual(state["previous"], "0.10.0", "the one before is still the one before")
    }

    // power cuts and damage

    @Test fun test_killed_while_downloading() {
        release("0.10.1")
        launch()
        val path = "/v0.10.1/wax-player-0.10.1.zip"
        val whole = github.files[path]
        github.files[path] = dictOf("slow" to whole, "gate" to threading.Event())
        ask("update 0.10.1\n")
        until({ github.asked.any { (p, _) -> p == path } }, "the zip is asked for")
        kill()
        github.files[path] = whole
        assertEqual(launch(), "0.10.0")
        assertEqual((code / "incoming").iterdir().toMutableList(), listOf<Any?>())
        assertIsNone(state["step"])
        ask("update 0.10.1\n")
        outcome("updated")
    }

    @Test fun test_killed_on_trial() {
        release("0.10.1", app("silent"))
        launch("answer_seconds" to 600)
        ask("update 0.10.1\n")
        until({ (state["trial"] or { dictOf() })["tries"] == 1 }, "on trial")
        for (_ in 0 until 2) {  // a stop, then once more: the second start is its last chance
            process!!.terminate()
            process!!.wait(10)
            launch("answer_seconds" to 600, wait = false)
            time.sleep(0.8)
        }
        until({ running() == "0.10.0" }, "back after two starts")
        assertEqual(state["result"]["outcome"], "rolled_back")
    }

    fun updated(version: String = "0.10.1") {
        release(version)
        launch()
        ask("update $version\n")
        outcome("updated")
        settled()
        stop()
    }

    @Test fun test_damaged_files_do_not_run() {
        val folder = code / "versions" / "0.10.1"

        fun change() {
            (folder / "server.py").writeText("print('changed')")
        }

        fun add() {
            (folder / "server" / "json.py").writeText("")
        }

        fun link() {
            (folder / "static/js/a.js").unlink()
            (folder / "static/js/a.js").symlinkTo(t / "key")
        }

        for (damage in listOf(::change, ::add, ::link, { (folder / "server/__init__.py").unlink() }, { (folder / "release.json.sig").unlink() })) {
            subTest(msg = damage.toString()) {
                shutil.rmtree(code, ignoreErrors = true)
                updated()
                damage()
                assertEqual(launch(), "0.10.0")
                assertEqual(state["result"]["outcome"], "repaired")
                stop()
            }
        }
    }

    @Test fun test_the_state_is_lost() {
        updated()
        (code / "state.json").writeText("{")
        assertEqual(launch(), "0.10.0")
        stop()
        shutil.rmtree(code)
        assertEqual(launch(), "0.10.0")
    }

    @Test fun test_a_state_that_cannot_be_written() {
        updated()
        (code / "state.tmp").mkdir()  // as a full disk: every write fails
        assertEqual(launch(), "0.10.1", "it runs all the same")
        val pid = this.pid()
        ask("back 0.10.0\n")
        until({ "0.10.1 stays" in (t / "log").readText() }, "it says so")
        assertEqual(this.pid(), pid, "and nothing was stopped")
    }

    @Test fun test_the_images_number_is_the_last_word() {
        updated()
        assertEqual(launch(image = "0.9.0"), "0.9.0", "an older number in the project's file: that version")
        assertEqual(state["previous"], "0.10.1")
        stop()
        assertEqual(launch(image = "0.12.0"), "0.12.0")
        stop()
    }
}


/** The list's names and the zip, without a process. */
class ListTest : TestCase() {
    @Test fun test_only_the_programs_own_fault_gives_its_version_up() {
        for (number in listOf(2, 8, 13, 20, 80)) {
            assertTrue(launcher.cannotRun(OSError(number, "no")), number.toString())
        }
        for (number in listOf(11, 35, 12, 24, 28, 5, null)) {  // EAGAIN (Linux, Mac), ENOMEM, EMFILE, ENOSPC, EIO, unknown
            assertFalse(launcher.cannotRun(OSError(number, "no")), number.toString())
        }
    }

    @Test fun test_names() {
        for (good in listOf("server.py", "server/upnp/ssdp.py", "static/wax-design/themes/warm.css", "static/icons/a@2x.png")) {
            assertTrue(launcher.NAME_RE.fullmatch(good), good)
        }
        for (bad in listOf(
            "/etc/passwd",
            "server/../x",
            "../x",
            "server/.hidden",
            "tests/a.py",
            "server//a",
            "server/",
            "server.py/x",
            "server/a b",
            """server/a\b""",
            "server/a\n",
        )) {
            assertFalse(if (truthy(launcher.NAME_RE.fullmatch(bad))) ".." !in bad else launcher.NAME_RE.fullmatch(bad), bad)
        }
    }

    @Test fun test_a_list_that_is_not_one() {
        val good = dictOf("app" to "wax-player", "version" to "0.10.1", "runtime" to 1, "zip" to dictOf("size" to 1, "sha256" to "0".repeat(64)), "files" to dictOf("server.py" to "0".repeat(64)))
        launcher.readList(json.dumps(good).encode())
        for (change in listOf(
            dictOf("app" to "other"), dictOf("version" to "latest"), dictOf("runtime" to "1"), dictOf("runtime" to true), dictOf("zip" to dictOf("size" to pow(10, 12), "sha256" to "0".repeat(64))), dictOf("files" to dictOf()),
            dictOf("files" to dictOf("server.py" to "x")), dictOf("files" to dictOf("server.py" to "0".repeat(64), "server/../../x" to "0".repeat(64))), dictOf("files" to mutableListOf<Any?>()), dictOf("zip" to null),
        )) {
            assertRaises<launcher.UpdateError> {
                launcher.readList(json.dumps(dictOf(*good.pairs, *change.pairs)).encode())
            }
        }
        for (raw in listOf(b(""), b("[]"), b("{"), b("\u00ff"))) {
            assertRaises<launcher.UpdateError> {
                launcher.readList(raw)
            }
        }
    }

    @Test fun test_the_zips_files_are_the_lists() {
        val sha = launcher.sha256(b("a"))
        for ((names, files) in listOf(
            Pair(listOf("server.py", "server/x.py"), dictOf("server.py" to sha)),
            Pair(listOf("server.py"), dictOf("server.py" to sha, "server/x.py" to sha)),
            Pair(listOf("../server.py"), dictOf("server.py" to sha)),
            Pair(listOf("server.py"), dictOf("server.py" to "0".repeat(64))),
            Pair(listOf("server.py", "server.py"), dictOf("server.py" to sha)),
        )) {
            with_(tempfile.TemporaryDirectory()) { t -> subTest(msg = names.toString()) {
                val z = Path(t) / "a.zip"
                with_(zipfile.ZipFile(z, "w")) { f ->
                    for (n in names) {
                        f.writestr(zipfile.ZipInfo(n), b("a"))  // the same name twice; Python keeps its warning about that quiet
                    }
                }
                val into = Path(t) / "in" / "to"
                into.mkdir(parents = true)
                assertRaises<launcher.UpdateError> {
                    launcher.unpack(z, files, into)
                }
                assertFalse((into.parent / "server.py").exists())
            } }
        }
    }
}


class ReleaseFilesTest : TestCase() {
    @Test fun test_somebody_decided_about_the_runtime() {
        val d = json.loads(makeRelease.RUNTIME.readText()) as Dict
        assertEqual(
            d["files"], makeRelease.runtimeFiles(),
            "\nThe image changed (Dockerfile, docker-entrypoint.sh or launcher.py). Does the app's code now need an image made after this change?\n" +
            "Then raise \"runtime\" in launcher/runtime.json. Or can the app do without it, but a server that runs is worse off? Then raise \"fix\" " +
            "(docs/version-names.md). Either way: python3 tools/make_release.py --runtime-files",
        )
    }

    @Test fun test_the_apps_own_files_make_a_release() {
        skipUnless(if (!shutil.which("git").isNullOrEmpty()) (ROOT / ".git").exists() else shutil.which("git"), "needs the repository")
        with_(tempfile.TemporaryDirectory()) { t ->
            val out = Path(t) / "out"
            val files = makeRelease.appFiles()
            makeRelease.make(files, "9.9.9", out, 1)  // every name is one the launcher takes
            val first = (out / "release.json").readBytes()
            makeRelease.make(files, "9.9.9", out, 1)
            assertEqual((out / "release.json").readBytes(), first, "the same files give the same release")
            assertIn("static/index.html", files)
            assertLess((out / "wax-player-9.9.9.zip").stat().stSize, truediv(launcher.MAX_ZIP, 4))
        }
    }

    @Test fun test_the_last_large_change_is_carried_along() {
        skipUnless(shutil.which("openssl"), "needs openssl")
        with_(tempfile.TemporaryDirectory()) { tmp ->
            val t = Path(tmp)
            val key = makeKey(t, "key"); val keys = t / "keys"
            keys.mkdir()
            subprocess.run(listOf("openssl", "rsa", "-in", str(key), "-pubout", "-out", str(keys / "release-key.pub")), check = true, captureOutput = true)
            var before: Path? = null
            var d: Any? = null
            for ((version, kind, since) in listOf(
                Triple("0.11.0", "normal", "0.11.0"),   // the first one with a kind
                Triple("0.11.1", "normal", "0.11.0"),
                Triple("0.12.0", "manual", "0.12.0"),
                Triple("0.12.1", "urgent", "0.12.0"),   // a small fix does not bring the large change by itself
                Triple("0.13.0", "normal", "0.12.0"),
            )) {
                subTest("version" to version) {
                    val said = makeRelease.largeChange(version, kind, before, keys)
                    assertEqual(said, since)
                    val out = t / version
                    makeRelease.make(app(), version, out, 1, kind == "urgent", said)
                    makeRelease.sign(out, key)
                    d = launcher.readList((out / "release.json").readBytes())
                    assertEqual(Pair(d["urgent"], d["manual_since"]), Pair(kind == "urgent", since))
                    makeRelease.check(out, version, keys, 1)
                    before = out
                }
            }
            assertRaisesRegex<SystemExit>("not later") {
                makeRelease.largeChange("0.12.9", "normal", before, keys)
            }
            (before!! / "release.json").writeBytes((before!! / "release.json").readBytes() + b(" "))
            assertRaisesRegex<SystemExit>("signature") {
                makeRelease.largeChange("0.13.1", "normal", before, keys)
            }
            // 0.10.1 and before say nothing: the next one counts as a large change
            val old = t / "old"
            makeRelease.make(app(), "0.10.1", old, 1)
            d = json.loads((old / "release.json").readText()) as Dict
            d.pop("urgent"); d.pop("manual_since")
            (old / "release.json").writeText(json.dumps(d))
            makeRelease.sign(old, key)
            assertEqual(makeRelease.largeChange("0.10.2", "normal", old, keys), "0.10.2")
        }
    }
}
