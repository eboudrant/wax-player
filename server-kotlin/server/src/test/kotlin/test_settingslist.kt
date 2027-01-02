/** The list of settings for clients (server/settingslist.py): what it offers is what the server takes. */
package test_settingslist

import base.*
import org.junit.Test
import server.*
import server.handler.Handler
import test_shared.SharedTest
import testing.*

val DEVICE = dictOf(
    "udn" to "uuid:1", "name" to "Living Room", "manufacturer" to "Maker", "model" to "One", "max_volume" to 60, "levelling" to false, "idle_sleep" to 20,
    "power" to "on", "meters" to dictOf("delay_ms" to 40, "power_w" to 150, "sensitivity" to 100), "capabilities" to dictOf("volume" to "", "levelling" to ""),
)


fun listed(answer: Any?): Map<Any?, Any?> {
    return items(answer["pages"]).flatMap { p -> items(p["groups"]).flatMap { g -> items(g["settings"]) } }.associateBy { s -> s["id"] }
}


class SettingsListTest : SharedTest() {
    // test_hello_says_who_answers = test_the_server_answers_in_the_shapes_of_api_json = None: not asked again here
    override fun test_the_server_answers_in_the_shapes_of_api_json() {}

    override fun test_hello_says_who_answers() {}

    fun answer(device: Any? = null, atHome: Boolean = true): Any? {
        return settingslist.answer(listOf(dictOf(*DEVICE.pairs, *(device or { dictOf() }).pairs)), "device", atHome)
    }

    @Test fun test_the_choices_are_those_the_server_takes() {
        val allOf = settingslist.PAGES.flatMap { p -> items(p["groups"]).flatMap { g -> items(g["settings"]) } }.associateBy { s -> s["id"] }
        val values = allOf.entries.filter { (_, s) -> s["kind"] == "choice" }.associate { (i, s) -> i to s["choices"].map { c -> c["value"] } }
        assertEqual(
            values,
            dictOf(
                "queue_mode" to player.QUEUE_MODES,
                "idle_sleep" to renderers.IDLE_SLEEP,
                "scan_check" to scanner.CHECK_CHOICES,
                "history_limit" to history.LIMITS_MB,
                "backup_keep" to backup.KEEP_CHOICES,
            ),
        )
        assertEqual(Pair(allOf["meter_sensitivity"]["min"], allOf["meter_sensitivity"]["max"]), renderers.METER_SENSITIVITY)
    }

    @Test fun test_compressed_music_is_where_listening_away_from_home_is() {
        val on = settingslist.PAGES.associate { p -> p["id"] to items(p["groups"]).flatMap { g -> g["settings"].map { s -> s["id"] } } }
        assertEqual(Pair(on["outside"], on["experimental"]), Pair(listOf("small_stream"), listOf<Any?>()))
    }

    /** Each setting, changed to what it is: the server takes it at the address the list gives. */
    @Test fun test_every_value_can_be_sent_back() {
        patch(Handler::class, "_renderers", { _: Any? -> dictOf("renderers" to mutableListOf(DEVICE), "queue_mode" to "device", "queue_auto" to false) }) {
            for (s in listed(ask("GET", "/api/settings")).values) {
                if (!truthy(s["off"])) {
                    ask("POST", s["path"], dictOf(*s["with"].pairs, s["field"] as String to s["value"]))
                }
            }
        }
        assertEqual(renderers.maxVolume("uuid:1"), 60)
        assertEqual(renderers.meterSettings("uuid:1")["delay_ms"], 40)
    }

    @Test fun test_a_change_shows() {
        ask("POST", "/api/settings/scan_check", dictOf("minutes" to 60))
        assertEqual(listed(ask("GET", "/api/settings"))["scan_check"]["value"], 60)
    }

    @Test fun test_what_a_device_cannot_do_is_said() {
        val s = listed(answer(dictOf("power" to "", "capabilities" to dictOf("volume" to "off", "levelling" to "volume"))))
        assertNotIn("idle_sleep", s)
        assertIn("turned off", s["max_volume"]["off"])
        assertIn("volume", s["levelling"]["off"])
        assertEqual(listed(answer())["max_volume"]["off"], "")
    }

    @Test fun test_away_from_home() {
        val away = listed(answer(atHome = false)); val home = listed(answer())
        assertEqual(
            away.keys.filter { i -> away[i]["off"] == settingslist.NOT_HOME }.toMutableSet(), mutableSetOf("history_limit", "max_volume") or home.keys.filter { i -> (i as String).startsWith("backup_") }.toMutableSet(),
        )
        val c = http.client.HTTPConnection(httpd.serverAddress.first, httpd.serverAddress.second, timeout = 10)
        c.request("GET", "/api/settings", headers = dictOf("Cf-Ray" to "1"))
        assertFalse(json.loads(c.getresponse().read())["at_home"])
        c.close()
    }

    @Test fun test_a_smaller_history_asks_first() {
        var limit: Any? = null
        patch(history, "usage", returnValue = dictOf("listens" to 30_000, "limit_mb" to 0)) {
            limit = listed(answer())["history_limit"]
        }
        assertEqual(limit["choices"].map { c -> c["ask"] }.cut(0, 3), listOf("", "This removes your 2,223 oldest listens.", ""))
    }
}


/** The values and the reasons why one is off, with the server's own parts pretended. */
class SettingsValuesTest : TestCase() {
    lateinit var got: Dict

    fun listed(check: Dict? = null, release: Boolean = true, selfUpdate: Boolean = true, night: Boolean = true, available: Boolean = true, device: Dict? = null, atHome: Boolean = true, admin: Boolean = true): Map<Any?, Any?> {
        val u = dictOf("check" to dictOf("on" to true, "offline" to false, "locked" to false, *(check or { dictOf() }).pairs), "self_update" to selfUpdate, "release" to release)
        patch(
            backup, "settings", returnValue = dictOf("local_on" to true, "time" to "03:00", "keep" to 5, "include_library" to false)) { patch(
            updates, "public", returnValue = u) { patch(
            history, "usage", returnValue = dictOf("listens" to 0, "limit_mb" to 0)) { patch(
            scanner, "checkMinutes", returnValue = 0) { patch(
            streamed, "public", returnValue = dictOf("on" to false, "off" to "no ffmpeg")) { patch(
            autoupdate, "settings", returnValue = dictOf("on" to night, "time" to "04:30")) { patch(
            autoupdate, "available", returnValue = available) {
            got = settingslist.answer(listOf(dictOf(*DEVICE.pairs, *(device or { dictOf() }).pairs)), "device", atHome, admin)
            return test_settingslist.listed(got)
        } } } } } } }
    }

    @Test fun test_updates_at_night_with_their_time() {
        var s = listed()
        assertEqual(Triple(s["update_auto"]["value"], s["update_time"]["value"], s["update_auto"]["off"]), Triple(true, "04:30", ""))
        s = listed(night = false)
        assertEqual(Pair(s["update_auto"]["value"], s["update_auto"]["off"]), Pair(false, ""))
        assertNotIn("update_time", s)
    }

    @Test fun test_updates_at_night_need_the_news_of_new_versions() {
        val s = listed(available = false)
        assertFalse(s["update_auto"]["value"])
        assertIn("Tell me about new versions", s["update_auto"]["off"])
        assertNotIn("update_time", s)
    }

    @Test fun test_no_update_at_night_where_the_server_cannot_update_itself() {
        assertNotIn("update_auto", listed(selfUpdate = false))
        assertNotIn("update_auto", listed(release = false))
    }

    @Test fun test_why_there_is_no_look_for_new_versions() {
        assertIn("UPDATE_CHECK=0", listed(check = dictOf("locked" to true, "offline" to true))["update_check"]["off"])
        val s = listed(check = dictOf("offline" to true))["update_check"]
        assertEqual(Pair(s["value"], s["off"]), Pair(false, config.staysOffline("To look for new versions")))
        for ((docker, how) in listOf(true to "set METADATA_ONLINE=1 in its project file.", false to "start it without --offline, and without METADATA_ONLINE=0.")) {
            patch(Path::class, "exists", returnValue = docker) {
                assertEqual(config.staysOffline("To use podcasts"), "This server is set to stay offline. To use podcasts, $how")
            }
        }
        assertFalse(listed(check = dictOf("on" to false))["update_check"]["value"])
    }

    @Test fun test_who_is_no_admin_reads_that_first() {
        val s = listed(admin = false, atHome = false)
        assertEqual(s.values.map { x -> x["off"] }.toMutableSet(), mutableSetOf(settingslist.NOT_ADMIN))
    }

    @Test fun test_a_device_that_says_little() {
        var s = listed(device = dictOf("capabilities" to null, "manufacturer" to "", "model" to "Nine", "power" to ""))
        assertEqual(Pair(s["max_volume"]["off"], s["levelling"]["off"]), Pair("", ""))
        assertIn("Nine", items(got["pages"]).flatMap { p -> p["groups"].map { g -> g["about"] } })
        s = listed(device = dictOf("capabilities" to dictOf("volume" to "", "levelling" to "no_db")))
        assertEqual(s["levelling"]["off"], settingslist.NO_DB)
    }
}
