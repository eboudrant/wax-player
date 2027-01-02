/** New versions installed by themselves (server/autoupdate.py): each condition alone stops it. The clock, GitHub's answers and the launcher
 * are pretended; the kinds of release and their signatures are in test_updates.py and test_launcher.py. */
package test_autoupdate

import base.*
import base.datetime.datetime
import org.junit.Test
import org.junit.runner.RunWith
import server.*
import testing.*

var DAY = 86400


fun at(text: String): Double {
    return datetime.fromisoformat(text).timestamp()
}


open class AutoUpdateTest : TestCase() {
    var night: Double = 0.0
    lateinit var error: String
    var about: Dict? = null
    lateinit var s: Dict
    var plays: Boolean = false
    var scanning: Boolean = false
    var asked: MutableList<Any?> = mutableListOf()
    var checks: Int = 0
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        night = at("2026-12-20 04:05")
        error = ""
        about = dictOf("runtime" to 1, "signed" to true, "urgent" to false, "manual_since" to "0.11.0")
        s = dictOf(
            "current" to "0.11.0", "latest" to "0.11.1", "newer" to true, "needs_image" to false, "skipped" to "", "published" to night - 2 * DAY,
            "can_update" to true, "step" to null, "result" to null,
        )
        plays = false
        scanning = false
        asked = mutableListOf<Any?>()
        checks = 0

        fun check(force: Any?, olderThan: Any?): Any? {
            checks += 1
            return dictOf("error" to error)
        }

        for (p in listOf(patcher(
            config, "DATA_DIR", Path(tmp.name)), patcher(
            config, "VERSION", "0.11.0"), patcher(
            renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json"), patcher(
            launch, "present", { true }), patcher(
            launch, "off", { "" }), patcher(
            launch, "runtime", { 1 }), patcher(
            updates, "enabled", { true }), patcher(
            updates, "check", ::check), patcher(
            updates, "public", { s.toMutableMap() }), patcher(
            updates, "about", { v: Any? -> about }), patcher(
            updates, "requestUpdate", { v: Any?, c: Any? -> asked.add(Pair(v, c)); dictOf() }), patcher(
            player, "anythingPlays", { plays }), patcher(
            scanner, "state", { dictOf("running" to scanning) }), patcher(
            backup, "status", { dictOf("running" to false) }), patcher(
            autoupdate, "_heard", night - DAY), patcher(
            autoupdate, "_night", 0.0), patcher(
            autoupdate, "_again", 0.0),
        )) {
            p.start()
            addCleanup { p.stop() }
        }
        renderers.saveSettings("auto_update" to true)
    }

    fun look(now: Any? = null): String {
        return autoupdate.tonight(float(now ?: night))
    }

    fun assertWaits(reason: String, now: Any? = null) {
        val said = look(now)
        assertIn(reason, said)
        assertEqual(asked, listOf<Any?>(), said)
    }

    // ── it installs ──

    @Test fun test_a_small_release_at_night_once() {
        assertEqual(look(), "installing 0.11.1")
        assertEqual(asked, listOf(Pair("0.11.1", "0.11.1")))
        assertEqual(autoupdate.settings().dict("last")["to"], "0.11.1")
        assertEqual(look(night + 60), "")  // asked once a night, whatever came of it
        assertEqual(Pair(len(asked), checks), Pair(1, 1))
    }

    @Test fun test_an_urgent_release_does_not_wait_a_day() {
        s["published"] = night - 3600
        assertWaits("a day has not passed")
        autoupdate._night = 0.0
        about["urgent"] = true
        assertEqual(look(), "installing 0.11.1")
    }

    @Test fun test_a_day_that_passes_during_the_night() {
        s["published"] = night - DAY + 600
        assertWaits("")
        assertEqual(look(night + 60), "")
        assertEqual(look(night + 660), "installing 0.11.1")
    }

    // ── each of these alone stops it ──

    @Test fun test_off_until_it_is_turned_on() {
        for (value in listOf(false, null, "yes", 1)) {
            renderers.saveSettings("auto_update" to value)
            assertWaits("")
        }
        assertEqual(checks, 0, "nothing is asked of GitHub")
    }

    @Test fun test_no_launcher_no_check_or_no_release() {
        for (what in listOf(patcher(
            launch, "present", { false }), patcher(
            launch, "off", { "root" }), patcher(
            updates, "enabled", { false }), patcher(
            config, "VERSION", "main-1a2b3c4"),
        )) {
            what.start()
            try {
                assertWaits("")
                assertRaises<updates.UpdateError> {
                    autoupdate.save(on = true)
                }
            } finally {
                what.stop()
            }
        }
        assertEqual(checks, 0)
    }

    @Test fun test_not_outside_its_hours() {
        for (t in listOf("2026-12-20 03:59", "2026-12-20 06:00", "2026-12-20 14:00", "2026-12-20 23:59")) {
            assertWaits("", at(t))
        }
        autoupdate.save(at = "23:30")  // past midnight
        assertEqual(look(at("2026-12-21 01:15")), "installing 0.11.1")
    }

    @Test fun test_music_puts_it_off_for_an_hour_then_for_the_next_night() {
        plays = true
        assertWaits("")
        plays = false
        assertWaits("", night + 3000)
        assertEqual(checks, 0)
        assertEqual(look(night + 3700), "installing 0.11.1")
    }

    @Test fun test_a_server_that_just_started_has_not_heard_for_an_hour() {
        patch(autoupdate, "_heard", night - 60) {
            assertWaits("")
        }
    }

    @Test fun test_music_started_while_github_answers() {
        val answers = iter(listOf(false, true))
        patch(player, "anythingPlays", { next(answers) }) {
            assertWaits("")
        }
    }

    @Test fun test_not_during_a_scan() {
        scanning = true
        assertWaits("")
        scanning = false
        assertEqual(look(night + 60), "installing 0.11.1")
    }

    @Test fun test_a_large_change_waits_and_so_does_the_small_fix_after_it() {
        s["latest"] = "0.12.0"
        about["manual_since"] = "0.12.0"
        assertWaits("large")
        autoupdate._night = 0.0
        s["latest"] = "0.12.1"  // urgent or not
        about["urgent"] = true
        assertWaits("large")
        autoupdate._night = 0.0
        s["current"] = "0.12.0"  // taken with the button: from now on the small ones come
        assertEqual(look(), "installing 0.12.1")
    }

    @Test fun test_a_release_that_is_not_signed_or_does_not_say() {
        for (change in listOf(dictOf("signed" to false), dictOf("manual_since" to ""))) {
            autoupdate._night = 0.0
            patchDict(about!!, change) {
                assertWaits("large")
            }
        }
        autoupdate._night = 0.0
        patchDict(s, dictOf("published" to 0.0)) {
            assertWaits("large")
        }
    }

    @Test fun test_a_new_base_a_version_that_failed_one_left_or_left_out() {
        for ((change, why) in listOf(Pair(dictOf("needs_image" to true), "base"), Pair(dictOf("skipped" to "failed"), "failed"), Pair(dictOf("skipped" to "left"), "left"))) {
            autoupdate._night = 0.0
            patchDict(s, change) {
                assertWaits(why)
            }
        }
        autoupdate._night = 0.0
        patchDict(about!!, dictOf("runtime" to 2)) {  // what was kept of it was older
            assertWaits("base")
        }
        autoupdate._night = 0.0
        autoupdate.leave("0.11.1")
        assertWaits("not")
        autoupdate._night = 0.0
        s["latest"] = "0.11.2"  // the next one comes
        assertEqual(look(), "installing 0.11.2")
    }

    @Test fun test_up_to_date_or_another_update_on_its_way() {
        patchDict(s, dictOf("newer" to false)) {
            assertWaits("up to date")
        }
        autoupdate._night = 0.0
        patchDict(s, dictOf("can_update" to false)) {
            assertWaits("on its way")
        }
    }

    @Test fun test_github_does_not_answer_again_in_half_an_hour() {
        error = "timed out"
        assertWaits("GitHub")
        assertWaits("", night + 600)
        assertEqual(checks, 1)
        error = ""
        assertEqual(look(night + 1900), "installing 0.11.1")
    }

    // ── settings, and what the page shows ──

    @Test fun test_settings() {
        autoupdate.save(on = true, at = "02:15")
        assertEqual(Pair(autoupdate.settings()["on"], autoupdate.settings()["time"]), Pair(true, "02:15"))
        for (bad in listOf("2:15", "24:00", "soon", "")) {
            assertRaises<updates.UpdateError> {
                autoupdate.save(at = bad)
            }
        }
        autoupdate.save(on = false)
        assertEqual(Pair(autoupdate.settings()["on"], autoupdate.settings()["time"]), Pair(false, "02:15"))
        assertRaises<updates.UpdateError> {
            autoupdate.leave("0.11.0")
        }
    }

    @Test fun test_the_night_it_is_planned_for() {
        fun planned(now: Any?, vararg about: Pair<String, Any?>): Any? {
            patch(time, "time", { at(now as String) }) {
                val p = autoupdate.public(s.toMutableMap() as Dict, dictOf(*this.about.pairs, *about))
                return Pair(p["why"], if (truthy(p["next"])) datetime.fromtimestamp(p["next"] as Number).isoformat(" ", "minutes") else "")
            }
        }

        s["published"] = at("2026-12-19 18:00")
        assertEqual(planned("2026-12-19 20:00"), Pair("", "2026-12-21 04:00"))  // a day, then the next night
        assertEqual(planned("2026-12-19 20:00", "urgent" to true), Pair("", "2026-12-20 04:00"))
        assertEqual(planned("2026-12-22 20:00"), Pair("", "2026-12-23 04:00"))
        assertEqual(planned("2026-12-22 20:00", "manual_since" to "0.11.1"), Pair("large", ""))
        assertEqual(look(at("2026-12-22 05:00")), "installing 0.11.1")
        assertEqual(planned("2026-12-22 05:01"), Pair("", "2026-12-23 04:00"))  // this night is over
    }

    @Test fun test_the_night_the_clocks_change() {
        // Python skips this without time.tzset, which is there here
        patchDict(os.environ, mapOf("TZ" to "Europe/Paris")) {
            time.tzset()
            try {
                for ((day, after) in listOf(Pair("2027-03-28", 1.5), Pair("2027-10-31", 1.5))) {  // 02:00 is 03:00, and 03:00 is 02:00
                    val start = at("$day 04:00")
                    assertEqual(autoupdate.window(start + after * 3600, "04:00"), start)
                    assertEqual(autoupdate.nextWindow(start - 12 * 3600, "04:00"), start)
                }
            } finally {
                os.environ.pop("TZ", null)
                time.tzset()
            }
        }
    }

    @Test fun test_an_empty_restore_folder_is_no_restore() {
        var tmp: Any? = null
        with_(tempfile.TemporaryDirectory()) { tmp -> patch(config, "DATA_DIR", Path(tmp)) {
            val pending = Path(tmp) / backup.PENDING
            pending.mkdir()
            assertFalse(autoupdate.working())
            (pending / "manifest.json").writeText("{}")
            assertTrue(autoupdate.working())
        } }
    }
}


class AutoUpdateMoreTest : TestCase() {
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val p = patcher(renderers, "SETTINGS_FILE", Path(tmp.name) / "settings.json")
        p.start()
        addCleanup { p.stop() }
    }

    @Test fun test_a_kept_hour_that_is_no_hour_is_the_usual_one() {
        for (bad in listOf("25:00", 4, null)) {
            renderers.saveSettings("auto_update_time" to bad, "auto_update_last" to "x")
            assertEqual(autoupdate.settings(), dictOf("on" to false, "time" to autoupdate.DEFAULT_TIME, "not" to "", "last" to dictOf()))
        }
    }

    @Test fun test_only_the_latest_release_can_be_left_out() {
        patch(updates, "public", returnValue = dictOf("latest" to "0.11.1")) {
            for (bad in listOf("0.11.0", "nonsense")) {
                val e = assertRaises<updates.UpdateError> {
                    autoupdate.leave(bad)
                }
                assertEqual(e.status, 409)
            }
            assertEqual(autoupdate.settings()["not"], "")
            autoupdate.leave("0.11.1")
        }
        assertEqual(autoupdate.settings()["not"], "0.11.1")
    }

    @Test fun test_a_release_is_large_when_it_does_not_say_otherwise() {
        val s = dictOf("needs_image" to false, "skipped" to "", "latest" to "0.12.0", "published" to 100.0, "current" to "0.11.0")
        val about = dictOf("signed" to true, "manual_since" to "0.11.0")
        val now = dictOf("not" to "")
        assertEqual(autoupdate.whyNot(s, about, now), "")
        assertEqual(autoupdate.whyNot(dictOf(*s.pairs, "needs_image" to true), about, now), "base")
        assertEqual(autoupdate.whyNot(dictOf(*s.pairs, "skipped" to "failed"), about, now), "failed")
        assertEqual(autoupdate.whyNot(s, about, dictOf("not" to "0.12.0")), "not")
        for (change in listOf(null, dictOf("signed" to false, "manual_since" to "0.11.0"), dictOf("signed" to true, "manual_since" to ""))) {
            assertEqual(autoupdate.whyNot(s, change as Dict?, now), "large", change)
        }
        assertEqual(autoupdate.whyNot(dictOf(*s.pairs, "published" to 0), about, now), "large")
    }

    @Test fun test_the_thread_looks_each_minute_and_a_bad_night_does_not_end_it() {
        class Stop : BaseException()

        val rounds = mutableListOf<Any?>(); val looks = mutableListOf<Any?>(); val out = io.StringIO()

        fun sleep(s: Double) {
            rounds.add(s)
            if (len(rounds) > 2) {
                throw Stop()
            }
        }

        fun tonight(now: Double): String {
            looks.add(now)
            throw if (len(looks) == 1) ValueError("boom") else OutOfMemoryError("full")  // Python's MemoryError, which is no Exception here
        }

        val loop = patch(launch, "present", returnValue = true) { patch(threading, "Thread", returnValue = threading.Thread({})) { thread ->
            autoupdate.startBackground()
            thread.callArgs.kwargs["target"] as () -> Unit
        } }
        patch(time, "sleep", ::sleep) { patch(autoupdate, "tonight", ::tonight) { redirectStdout(out) {
            assertRaises<Stop> {
                loop()
            }
        } } }
        assertEqual(Pair(rounds, len(looks)), Pair(listOf(60, 60, 60), 2))
        assertIn("automatic updates: boom", out.getvalue())
        assertIn("automatic updates: full", out.getvalue())
    }

    @Test fun test_no_thread_without_a_launcher() {
        patch(launch, "present", returnValue = false) { patch(threading, "Thread") { thread ->
            autoupdate.startBackground()
            thread.assertNotCalled()
        } }
    }
}


/** GitHub answers the question for the latest release, and not what that release says of itself. */
@RunWith(OwnTests::class)
class GitHubSilentTest : AutoUpdateTest() {
    @Test fun test_what_the_release_says_of_itself_cannot_be_read() {
        about = null
        assertEqual(look(), "GitHub did not answer")
        assertEqual(Pair(asked, autoupdate._again), Pair(listOf<Any?>(), night + autoupdate.RETRY))
    }

    @Test fun test_a_release_that_needs_a_newer_base_waits() {
        about!!["runtime"] = 2
        assertWaits("base")
    }

    @Test fun test_somebody_presses_play_while_github_answers() {
        val answers = iter(listOf(false, true))
        patch(player, "anythingPlays", { next(answers) }) {
            assertEqual(look(), "")
        }
        assertEqual(Pair(asked, autoupdate._night), Pair(listOf<Any?>(), 0.0))
    }
}
