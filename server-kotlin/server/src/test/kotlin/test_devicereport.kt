/** A device test's report: what is in it and what never is (server/devicereport.py), and the program that checks and files reports on
 * GitHub (tools/device_reports.py) against a pretend GitHub. The program is Python: its own tests are not here (not-converted.txt). */
package test_devicereport

import base.*
import org.junit.Test
import server.*
import server.upnp.device.Device
import testing.*

val ROOT = Path(__test__).resolve().parent.parent
val REPO = ROOT / "tools" / "certified-repo"  // the files of eboudrant/wax-player-certified


val PREFIX = "Device report:"  // tools/device_reports.py's, which is not converted


fun tested(vararg over: Pair<String, Any?>): Dict {
    return dictOf(
        "test" to 1, "at" to 1, "app" to "26.9.0", "maker" to "Fernhill Audio", "model" to "Stream 2", "number" to "17", "firmware" to "v1.4", "verdict" to "pass",
        "steps" to devicetest.STEPS.associateWith { "ok" }.toMutableMap(), "formats" to mutableListOf("flac", "mp3", "wav"), "counts" to "seconds", *over,
    )
}


fun body(report: Any?, note: String = ""): String {
    val text = if (report is String) report else json.dumps(report)
    return "### Report\r\n\r\n```json\r\n${s(text)}\r\n```\r\n\r\n### Anything to add?\r\n\r\n${note.ifEmpty { "_No response_" }}"
}


class ReportTest : TestCase() {
    @Test fun test_nothing_personal() {
        val r = devicereport.make(
            tested("maker" to
                "Kodi Foundation", "model" to
                "Kodi (Kim's room)", "number" to
                "uuid:01234567-89ab-cdef-0123-456789abcdef 10.0.0.9", "firmware" to
                "1.2 RINCON_B8E93781F2A401400 b8:e9:37:81:f2:a4",
            ), deviceName =
            "Kim's room",
        )
        assertEqual(Triple(r["model"], r["number"], r["firmware"]), Triple("Kodi", "", "1.2"))
        assertEqual(r.keys.toMutableSet(), devicereport.FIELDS.toMutableSet(), "the hour of the test is not in it either")
    }

    @Test fun test_the_form_is_filled_in_and_read_back() {
        val r = devicereport.make(tested("maker" to "Hegel & Søn", "model" to "H120+"))
        val url = urllib.parse.urlparse(devicereport.link(r))
        val q = urllib.parse.parseQs(url.query).entries.associate { (k, v) -> k to v[0] }
        val form = (REPO / ".github" / "ISSUE_TEMPLATE" / q.getValue("template")).readText()
        assertEqual(re.findall("""^    id: (\w+)""", form, re.M).toMutableSet(), mutableSetOf("report", "note"))
        assertTrue(q.getValue("title").startsWith(PREFIX))
        assertIn("title: \"$PREFIX \"", form)
        assertEqual(devicereport.read(body(q["report"])), r)
        assertEqual(q["report"], devicereport.text(r), "sent as it was shown")
        assertIn("\n  \"steps\": {\n    \"flac\": \"ok\",\n", q["report"])
        assertLess(len(devicereport.link(r)), 2000)
    }

    @Test fun test_one_key_for_one_model() {
        val same = listOf(Pair("Fernhill Audio", "Stream 2"), Pair("FERNHILL  audio", "stream-2"), Triple("Fernhíll Audio", "Stream 2", "9")).map { n -> items(n).let { devicereport.key(it[0] as String, it[1] as String, if (it.size > 2) it[2] as String else "") } }.toMutableSet()
        assertEqual(same, mutableSetOf("fernhill-audio/stream-2"))
        assertNotEqual(devicereport.key("Fernhill Audio", "Stream 20"), "fernhill-audio/stream-2")
        patch(devicereport, "SPLIT", mutableSetOf("fernhill-audio/stream-2")) {
            assertEqual(devicereport.key("Fernhill Audio", "Stream 2", "9"), "fernhill-audio/stream-2/9")
        }
    }

    @Test fun test_anything_else_is_refused() {
        val good = devicereport.make(tested())
        val bad = mutableListOf(
            dictOf(*good.pairs, "extra" to 1),
            good.filter { (k, v) -> k != "model" }.associate { (k, v) -> k to v }.toMutableMap(),
            dictOf(*good.pairs, "model" to "@someone"),
            dictOf(*good.pairs, "model" to "x -->"),
            dictOf(*good.pairs, "model" to "[a](https://x.example)"),
            dictOf(*good.pairs, "maker" to ""),
            dictOf(*good.pairs, "model" to "x".repeat(61)),
            dictOf(*good.pairs, "model" to "a\nb"),
            dictOf(*good.pairs, "test" to true),
            dictOf(*good.pairs, "verdict" to "limits"),
            dictOf(*good.pairs, "steps" to dictOf(*good["steps"].pairs, "flac" to "<b>")),
            dictOf(*good.pairs, "steps" to dictOf(*good["steps"].pairs, "flac" to mutableListOf("ok"))),
            dictOf(*good.pairs, "formats" to mutableListOf("flac", dictOf())),
            dictOf(*good.pairs, "formats" to "flac"),
            dictOf(*good.pairs, "counts" to "x"),
            listOf<Any?>(),
        )
        for (r in bad) {
            subTest("r" to r) { assertRaises<devicereport.ReportError> {
                devicereport.check(r)
            } }
        }
        for (text in listOf("", "hello", body("{"), body("[".repeat(3000)), body("x".repeat(5000)), json.dumps(good))) {
            subTest(text.cut(0, 20)) { assertRaises<devicereport.ReportError> {
                devicereport.read(text)
            } }
        }
    }

    @Test fun test_a_maker_nobody_split_keeps_one_key_and_a_split_one_without_a_number_too() {
        patch(devicereport, "SPLIT", mutableSetOf("fernhill-audio/stream-2")) {
            assertEqual(devicereport.key("Fernhill Audio", "Stream 2"), "fernhill-audio/stream-2", "no number to add")
        }
    }

    @Test fun test_the_firmware_a_person_typed_is_used_only_when_the_device_says_none() {
        assertEqual(devicereport.make(tested("firmware" to ""), "v9 uuid:abc")["firmware"], "v9", "cleaned like every word")
        assertEqual(devicereport.make(tested(), "v9")["firmware"], "v1.4")
    }

    @Test fun test_more_that_is_no_report() {
        val good = devicereport.make(tested())
        val bad = mutableListOf(
            dictOf(*good.pairs, "report" to devicereport.VERSION + 1),
            dictOf(*good.pairs, "test" to 0),
            dictOf(*good.pairs, "test" to 100),
            dictOf(*good.pairs, "model" to 5),
            dictOf(*good.pairs, "model" to " Stream 2"),
            dictOf(*good.pairs, "steps" to devicetest.STEPS.toMutableList()),
            dictOf(*good.pairs, "steps" to dictOf(*good["steps"].pairs, "extra" to "ok")),
            dictOf(*good.pairs, "formats" to mutableListOf("flac", "flac")),
        )
        for (r in bad) {
            subTest("r" to r) { assertRaises<devicereport.ReportError> {
                devicereport.check(r)
            } }
        }
    }
}


/** What the page is given before anything is sent. */
class ForPageTest : TestCase() {
    fun page(name: String = "Living room", firmware: String = "", vararg over: Pair<String, Any?>): Dict {
        val dev = Device(location = "", udn = "uuid:one", name = name, manufacturer = "", model = "", deviceType = "")
        val kept = tested(*over)
        patch(devicetest, "last", returnValue = kept) { patch(renderers, "get", returnValue = if (name.isNotEmpty()) dev else null) {
            return devicereport.forPage("uuid:one", firmware)
        } }
    }

    @Test fun test_the_text_and_the_link_are_of_the_same_report() {
        val got = page("Kim's Stream", over = arrayOf("model" to "Stream 2 (Kim's Stream)"))
        val sent = devicereport.make(tested())
        assertEqual(Pair(got["text"], got["url"]), Pair(devicereport.text(sent), devicereport.link(sent)))
        assertEqual(listOf(got["ask_firmware"], got["firmware"], got["volume_off"], got["name_in_model"]), listOf(false, "v1.4", false, false))
    }

    @Test fun test_firmware_is_asked_for_when_the_device_does_not_say_it() {
        var got: Any? = null
        patch(devicetest, "last", returnValue = tested("firmware" to "")) { patch(renderers, "get", returnValue = null) {
            got = devicereport.forPage("uuid:one", "v2")
        } }
        assertEqual(Pair(got["ask_firmware"], got["firmware"]), Pair(true, "v2"))
    }

    @Test fun test_a_volume_turned_off_is_pointed_out() {
        assertTrue(page(over = arrayOf("steps" to dictOf(*devicetest.STEPS.associateWith { "ok" }.pairs, "volume" to "off")))["volume_off"])
    }

    @Test fun test_the_person_is_told_when_the_device_name_is_still_in_the_model() {
        assertTrue(page("stream")["name_in_model"])
        assertFalse(page("Str")["name_in_model"], "too short to mean anything")
        assertFalse(page("")["name_in_model"], "the device is gone")
    }

    @Test fun test_a_device_that_was_not_tested_has_no_report() {
        patch(devicetest, "last", returnValue = null) { assertRaisesRegex<devicereport.ReportError>("test the device first") {
            devicereport.forPage("uuid:one")
        } }
    }
}


class WorkflowTest : TestCase() {
    @Test fun test_it_never_puts_an_issues_words_in_a_command() {
        val text = (REPO / ".github" / "workflows" / "reports.yml").readText()
        assertEqual(re.findall("""\$\{\{\s*(.*?)\s*\}\}""", text), listOf("github.token"))
        assertEqual(re.findallGroups("""^  (\w+): (read|write)$""", text, re.M), listOf(listOf("contents", "write"), listOf("issues", "write")))
        assertEqual(len(text.split("ref: main")) - 1, 2)
        assertIn("persist-credentials: false", text)
    }
}
