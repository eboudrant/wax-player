/** The switch of the port for outside (Settings > Wax Everywhere): it alone opens it, and never without an admin PIN. */
package test_outside_switch

import base.*
import org.junit.Test
import server.*
import testing.*

val NAME = "music.example.com"
val READY = dictOf(
    "host" to NAME,
    "client_id" to "123.apps.googleusercontent.com",
    "client_secret" to "s3cret",
    "people" to mutableListOf(dictOf("address" to "kim@example.com", "profile" to "main")),
)
val AWAY = dictOf("X_Forwarded_For" to "8.8.8.8")


class SwitchTest : test_door.Doors() {
    override fun setUp() {
        super.setUp()
        for (p in listOf(patcher(config, "OUTSIDE_PORT", 0), patcher(door, "LOOK", 0.02), patcher(builtins, "print"))) {
            p.start()
            addCleanup { p.stop() }
        }
        addCleanup { door.stop() }
    }

    val file: Path get() {
        return root / "google-signin.json"
    }

    fun saved(vararg more: Pair<String, Any?>) {
        signin._save("google-signin.json", dictOf(*READY.pairs, *more))
    }

    fun post(path: String, body: Any?, vararg h: Pair<String, Any?>): Pair<Int, Any?> {
        val (status, _, said) = ask(home, "POST", path, json.dumps(body), "Content_Type" to "application/json", *h)
        return Pair(status, json.loads(said))
    }

    fun turn(on: Any?, vararg h: Pair<String, Any?>): Pair<Int, Any?> {
        return post("/api/outside/switch", dictOf("on" to on), *h)
    }

    fun shown(): Any? {
        return json.loads(ask(home, "GET", "/api/outside").third)
    }

    fun closes() {
        val until = time.monotonic() + 5
        while (door.isOpen() && time.monotonic() < until) {
            time.sleep(0.01)
        }
        assertFalse(door.isOpen())
    }

    fun opened() {
        pin()
        saved()
        assertEqual(turn(true).first, 200)
        assertTrue(door.isOpen())
    }

    fun until(seconds: Int = 5, isTrue: () -> Boolean) {
        val end = time.monotonic() + seconds
        while (!isTrue() && time.monotonic() < end) {
            time.sleep(0.01)
        }
        assertTrue(isTrue())
    }

    /** Its thread ends for a reason of its own. */
    fun ends(server: door.DoorServer) {
        patch(server, "serviceActions", sideEffect = OSError("odd")) { patch(threading, "excepthook") {
            until { !server.serves }
        } }
    }

    @Test fun test_a_port_that_stopped_by_itself_is_opened_anew() {
        opened()
        val first = door._server!!
        patch(invitation, "end") { invitations ->
            ends(first)
            until { door.isOpen() }
            assertEqual(invitations.callCount, 1)
        }
        assertIsNot(door._server, first)
        assertEqual(first.fileno(), -1, "closed")
        with_(socket.createConnection(Pair("127.0.0.1", door._server!!.serverAddress.second), timeout = 5)) { c ->
            c.sendall(b("GET /auth/ HTTP/1.0\r\n\r\n"))
            assertIn(b("HTTP/1"), c.recv(100), "it answers")
        }
    }

    @Test fun test_one_that_stops_at_once_each_time_is_tried_less_and_less() {
        opened()
        val made = sharedList<Double>(); val real = original(door.DoorServer::class, "serveForever")

        fun serve(server: door.DoorServer, pollInterval: Number) {
            made.add(time.monotonic())
            real(server, 0.01)
        }

        val said = io.StringIO()
        patch(door.DoorServer::class, "serviceActions", sideEffect = OSError("odd")) { patch(threading, "excepthook") {
            patch(door.DoorServer::class, "serveForever", ::serve) { patch(door, "LONGEST", 0.5) { patch(builtins, "print", sideEffect = every { a -> said.write("${s(a[0])}\n") }) {
                time.sleep(2.5)  // the first one looks up twice a second
                until { !door.isOpen() }  // each try has it open for a moment
                val waits = made.toList().zipWithNext { a, b -> b - a }
                assertTrue(len(made) in 2..8, made)
                assertGreater(waits.last(), waits.first())
                val stopped = said.getvalue().split("stopped by itself").size - 1; val again = said.getvalue().split("open again").size - 1
                assertIn(stopped - again, listOf(0, 1), "said once, and once more only when it was seen open meanwhile")
                assertGreater(stopped, 0)
                door.stop()
            } } }
        } }
    }

    @Test fun test_a_port_that_is_taken_for_a_while() {
        opened()
        val real = original(door.DoorServer::class, "serverBind"); val tries = sharedList<Int>()

        fun taken(server: door.DoorServer): Any? {  // where the class takes its port
            tries.add(1)
            if (len(tries) < 3) {
                throw OSError(48, "taken")
            }
            return real(server)
        }

        patch(door.DoorServer::class, "serverBind", ::taken) {
            ends(door._server!!)
            until { door.isOpen() }
        }
        assertEqual(len(tries), 3)
    }

    /** It stopped by itself, and cannot be opened for now. */
    fun waits(): () -> Unit {
        opened()
        val p = patcher(door.DoorServer::class, "serverBind", sideEffect = OSError(48, "taken"))
        p.start()
        ends(door._server!!)
        until { door._server == null }
        assertFalse(door.isOpen())
        return { p.stop() }
    }

    @Test fun test_the_pin_goes_while_it_waits() {
        val free = waits()
        (root / "admin.json").unlink()
        until { door._looker == null }
        free()
        time.sleep(0.2)
        assertEqual(Triple(door.isOpen(), door._server, signin._settings()["on"]), Triple(false, null, false))
    }

    @Test fun test_the_switch_while_it_waits() {
        val free = waits()
        assertEqual(turn(false).second["open"], false)
        assertIsNone(door._looker)
        free()
        time.sleep(0.2)
        assertFalse(door.isOpen(), "off is off")
        patch(door, "LOOK", 30.0) {  // not by the next look: by the switch
            assertEqual(turn(true).second["open"], true)
        }
    }

    @Test fun test_switched_on_again_while_it_waits_is_open_at_once() {
        val free = waits()
        val looker = door._looker; val real = original(door, "_serve")
        // for the one that waits it is still taken: else it may open the port a moment before the switch does
        val again = patcher(door, "_serve", { quiet: Any? -> if (truthy(quiet)) false else real(false) })
        door._following.hold {  // it does not try meanwhile
            free()
            again.start()
        }
        addCleanup { again.stop() }
        patch(door, "_look") {
            assertEqual(turn(true).second["open"], true)
        }
        assertIsNot(door._looker, looker)
    }

    @Test fun test_closed_with_the_server_while_it_waits() {
        val free = waits()
        door.stop()
        door.stop()
        free()
        time.sleep(0.2)
        assertEqual(Triple(door.isOpen(), door._server, door._looker), Triple(false, null, null))
    }

    @Test fun test_no_thread_to_be_had() {
        pin()
        val real = original(threading.Thread::class, "start")
        for (name in listOf("door", "door-look")) {
            subTest("name" to name) {
                fun start(thread: threading.Thread): Any? {
                    if (thread.name == name) {
                        throw NoThread()
                    }
                    return real(thread)
                }

                patch(threading.Thread::class, "start", ::start) {
                    saved()
                    assertEqual(turn(true).second["open"], false)
                }
                assertIsNone(door._server)
                door.stop()  // comes back
                assertEqual(turn(false).first, 200)
            }
        }
    }

    @Test fun test_what_nobody_foresaw_leaves_no_port_open() {
        pin()
        saved("on" to true, "by" to signin.BY[true])
        val made = sharedList<door.DoorServer>(); val bind = original(door.DoorServer::class, "serverBind"); val real = original(threading.Thread::class, "start")

        fun start(thread: threading.Thread): Any? {
            if (thread.name == "door") {
                throw AssertionError("odd")
            }
            return real(thread)
        }

        patch(door.DoorServer::class, "serverBind", { server: door.DoorServer -> made.add(server); bind(server) }) { patch(threading.Thread::class, "start", ::start) {
            assertRaises<AssertionError> {
                door.follow()
            }
        } }
        assertEqual(made.map { server -> server.fileno() }, listOf(-1), "closed")
        assertEqual(Triple(door.isOpen(), door._server, door._looker), Triple(false, null, null))
        door.follow()
        assertTrue(door.isOpen(), "and it can be opened after it")
    }

    @Test fun test_a_fresh_server_is_closed_whatever_the_file_of_the_project_says() {
        for ((asked, never) in listOf(Pair(false, false), Pair(true, false), Pair(false, true))) {
            patchMultiple(config, "OUTSIDE_ASKED" to asked, "OUTSIDE_NEVER" to never) {
                door.start()
                assertEqual(Triple(door.isOpen(), access.ownDoor, file.exists()), Triple(false, false, false))
                assertEqual(ask(home, "GET", "/api/status", *AWAY.pairs).first, 200, "home as it was")
            }
        }
    }

    @Test fun test_what_the_word_in_the_file_means() {
        for ((word, asked, never) in listOf(
            Triple("", false, false),
            Triple(" ", false, false),
            Triple("1", true, false),
            Triple("True", true, false),
            Triple("on", true, false),
            Triple("0", false, true),
            Triple("off", false, true),
            Triple("disabled", false, true),
        )) {
            val said = os.environ + mapOf("OUTSIDE" to word, "DATA_DIR" to str(root))
            val out = subprocess.run(
                ports.program("test_outside_switch.SaysTheWord"),
                env = said,
                captureOutput = true,
                text = true,
                check = true,
            )
            assertEqual(out.stdout.split(), listOf(str(asked), str(never)), word)
        }
    }

    @Test fun test_first_a_pin() {
        saved()
        assertEqual(shown(), dictOf("on" to false, "pin" to false, "forbidden" to false, "why" to ""), "nobody's address")
        for ((path, body) in listOf(
            Pair("switch", dictOf("on" to true)),
            Pair("address", dictOf("host" to NAME)),
            Pair("client", dictOf("client_id" to "9.apps.googleusercontent.com", "client_secret" to "x")),
            Pair("people", dictOf("address" to "sam@example.com", "profile" to "main")),
            Pair("people/remove", dictOf("address" to "kim@example.com")),
            Pair("browsers/remove", dictOf("id" to "x")),
            Pair("check", dictOf()),
        )) {
            val (status, said) = post("/api/outside/${s(path)}", body)
            assertEqual(Pair(status, said), Pair(409, dictOf("error" to signin.PIN_FIRST)), path)
        }
        assertEqual(signin._settings(), READY, "as it was")
        assertRaises<signin.SetupError> {
            signin.switch(true)
        }
        pin()
        assertEqual(turn(true).second["open"], true)
        assertEqual(shown()["people"][0]["address"], "kim@example.com")
    }

    @Test fun test_off_where_it_never_was_on_writes_nothing() {
        assertEqual(turn(false).first, 200)
        assertFalse(file.exists())
        saved()
        turn(false)
        assertEqual(Pair(signin._settings(), access.ownDoor), Pair(READY, false))
        assertEqual(ask(home, "GET", "/api/status", *AWAY.pairs).first, 200)
    }

    @Test fun test_the_pin_stays_while_it_is_on() {
        opened()
        for (portOpen in listOf(true, false)) {
            if (!portOpen) {
                door.stop()  // as when another program has the port
            }
            val (status, said) = post("/api/admin/pin", dictOf("pin" to "", "current" to "1357"))
            assertEqual(Triple(status, "Settings > Wax Everywhere" in said["error"], admins.locked()), Triple(409, true, true))
        }
        assertEqual(post("/api/admin/pin", dictOf("pin" to "5079", "current" to "1357", "token" to true)).first, 200, "another one is fine")
        signin.switch(false)
        token = admins.unlock("5079")
        assertEqual(post("/api/admin/pin", dictOf("pin" to "", "current" to "5079")).first, 200)
    }

    @Test fun test_the_pins_file_deleted_by_hand_closes_it() {
        patch(door, "_look") {
            opened()
            (root / "admin.json").unlink()
            assertEqual(Pair(signin._settings()["on"], signin.isOn()), Pair(true, false), "before anybody has looked")
        }
        door._look(door._looker!!)
        closes()
        assertEqual(Pair(signin._settings()["on"], shown()["why"]), Pair(false, "pin"))
        assertTrue(access.ownDoor)
        assertEqual(ask(home, "GET", "/api/status", *AWAY.pairs).first, 403, "home's port does not take its place")
        pin("5079")
        door.follow()
        assertEqual(Pair(door.isOpen(), shown()["why"]), Pair(false, "pin"), "not again by itself, and the page says why")
        assertEqual(Pair(turn(true).second["open"], shown()["why"]), Pair(true, ""))
    }

    @Test fun test_a_new_pin_at_once_does_not_leave_it_open() {
        patch(door, "_look") {  // nobody looks in between
            opened()
            (root / "admin.json").unlink()
            pin("5079")
            assertEqual(Pair(signin.isOn(), signin._settings()["on"]), Pair(false, false))
            door.follow()
            assertFalse(door.isOpen())
        }
    }

    @Test fun test_no_new_pin_when_the_switch_cannot_be_turned_off() {
        patch(door, "_look") {
            opened()
            (root / "admin.json").unlink()
            patch(signin, "_save", sideEffect = OSError(28, "No space left on device")) {
                assertEqual(post("/api/admin/pin", dictOf("pin" to "5079")).first, 500)
                assertFalse(admins.locked())
                door.follow()
            }
            assertEqual(Pair(door.isOpen(), signin.isOn()), Pair(false, false))
            file.writeText("{ broken")
            assertEqual(post("/api/admin/pin", dictOf("pin" to "5079")).first, 500)
        }
    }

    @Test fun test_a_pin_that_cannot_be_read_counts_as_one() {
        opened()
        (root / "admin.json").writeText("{ broken")
        assertTrue(signin.isOn())
        time.sleep(0.1)
        assertTrue(door.isOpen())
        assertEqual(turn(false).first, 403)
        (root / "admin.json").unlink()
        closes()
    }

    @Test fun test_a_data_folder_that_is_away_for_a_moment() {
        opened()
        patch(config, "DATA_DIR", root / "away") {
            assertFalse(signin.isOn(), "nobody is signed in")
            door.follow()
            assertTrue(access.ownDoor, "home's port does not open to outside meanwhile")
            assertEqual(post("/api/outside/switch", dictOf("on" to false)).first, 500, "off would not be kept, and it says so")
            assertFalse((root / "away").exists())
        }
        assertTrue(signin._settings()["on"], "nothing was written")
        assertEqual(Pair(door.isOpen(), signin.isOn()), Pair(true, true), "and it goes on")
    }

    @Test fun test_settings_that_are_damaged_while_it_is_open() {
        opened()
        file.writeText("{ broken")
        closes()
    }

    @Test fun test_turned_on_by_an_older_version_in_between() {
        pin()
        saved("on" to false, "by" to signin.BY[false])  // by this one; then back to 26.22, which keeps what it does not know
        saved(*signin._settings().pairs, "on" to true)
        door.start()
        assertEqual(Pair(door.isOpen(), shown()["why"]), Pair(false, "update"))
    }

    @Test fun test_an_update_opens_nothing_by_itself() {
        for ((asked, pin, stays, why) in listOf(listOf(false, true, false, "update"), listOf(false, false, false, "update"), listOf(true, false, false, "update"), listOf(true, true, true, ""))) {
            subTest("asked" to asked, "pin" to pin) { patch(config, "OUTSIDE_ASKED", asked) {
                (root / "admin.json").unlink(missingOk = true)
                file.unlink(missingOk = true)
                token = ""
                if (truthy(pin)) {
                    this.pin()
                }
                saved("on" to true)  // by 26.22
                assertFalse(signin.isOn(), "not before it was looked at")
                door.start()
                assertEqual(listOf(door.isOpen(), signin.isOn(), shown()["on"], shown()["why"]), listOf(stays, stays, stays, why))
                assertEqual(signin._settings()["people"], READY["people"], "what was typed stays")
                assertTrue(access.ownDoor)
            } }
        }
        patch(config, "OUTSIDE_ASKED", false) {
            door.start()
        }
        assertTrue(door.isOpen(), "later the switch alone counts")
    }

    @Test fun test_an_update_that_cannot_write_opens_nothing() {
        pin()
        saved("on" to true)
        patch(config, "OUTSIDE_ASKED", true) { patch(signin, "_save", sideEffect = OSError(30, "Read-only file system")) {
            door.start()
        } }
        assertEqual(Pair(door.isOpen(), access.ownDoor), Pair(false, true))
    }

    @Test fun test_forbidden_by_the_file_of_the_project() {
        opened()
        patch(config, "OUTSIDE_NEVER", true) {
            assertFalse(signin.isOn())
            closes()
            assertEqual(Pair(shown()["on"], shown()["forbidden"]), Pair(true, true))
            assertEqual(turn(false).first, 200, "off works")
            val (status, said) = turn(true)
            assertEqual(Pair(status, "OUTSIDE" in said["error"]), Pair(400, true))
        }
        door.follow()
        assertFalse(door.isOpen(), "and stays off once the line is gone")
    }

    @Test fun test_nobody_is_signed_in_without_a_pin() {
        opened()
        signin._save("signed-in.json", dictOf("sessions" to dictOf(signin._hash("k") to dictOf("address" to "kim@example.com", "mark" to "m", "used" to time.time())), "known" to dictOf()))
        saved("on" to true, "by" to signin.BY[true], "people" to listOf(dictOf("address" to "kim@example.com", "profile" to "main", "number" to "1", "mark" to "m")))
        assertEqual(signin.byKey("k")["profile"], "main")
        (root / "admin.json").unlink()
        assertIsNone(signin.byKey("k"))
    }
}


/** `from server import config; print(config.OUTSIDE_ASKED, config.OUTSIDE_NEVER)`, in a program of its own. */
object SaysTheWord {
    @JvmStatic fun main(args: Array<String>) = print(config.OUTSIDE_ASKED, config.OUTSIDE_NEVER)
}
