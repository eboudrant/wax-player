/** Version names (server/versions.py, docs/version-names.md), and the number a release may have (tools/make_release.py). */
package test_versions

import base.*
import launcher.launcher
import org.junit.Test
import server.*
import testing.*

val ROOT = Path(__test__).resolve().parent.parent
val RUNTIME = ROOT / "launcher" / "runtime.json"  // as tools/make_release.py has it



class NamesTest : TestCase() {
    @Test fun test_the_year_for_people() {
        for ((number, said) in listOf(
            Pair("26.1.0", "app-2026.1"),
            Pair("26.1.1", "app-2026.1.1"),
            Pair("26.10.0", "app-2026.10"),
            Pair("27.1.12", "app-2027.1.12"),
            Pair("126.2.0", "app-2126.2"),
        )) {
            assertEqual(versions.name(number), said)
        }
    }

    @Test fun test_anything_else_stays() {
        for (v in listOf("0.11.0", "0.9.5", "9.9.9", "dev", "main-3a818a6", "", "26.1", "v26.1.0", "2026.1.0", "26.1.0.1")) {
            assertEqual(versions.name(v), v)
        }
    }

    @Test fun test_in_a_sentence() {
        val said = versions.namesIn("26.1.1 could not be downloaded, so 0.11.0 stays. From 26.1.0 to 26.1.1. At 192.168.1.10, 30.1.1.1.")
        assertEqual(said, "app-2026.1.1 could not be downloaded, so 0.11.0 stays. From app-2026.1 to app-2026.1.1. At 192.168.1.10, 30.1.1.1.")
    }
}


class BaseTest : TestCase() {
    @Test fun test_its_name() {
        assertEqual(Triple(versions.base(1), versions.base(1, "2031.4"), versions.base(0)), Triple("base-2026.1", "base-2026.1", ""))
        assertEqual(Pair(versions.base(99, "2031.4"), versions.base(99)), Pair("base-2031.4", "base-99"), "an image this code does not know")
    }

    /** "runtime" went up: give the new image its name in BASES, the year and the new image of that year (docs/version-names.md). */
    @Test fun test_the_image_of_today_has_one() {
        val runtime = json.loads(RUNTIME.readText())["runtime"]
        assertEqual(versions.BASES.keys.sorted(), (1 until int(runtime) + 1).toMutableList())
        val names = versions.BASES.entries.sortedBy { it.key }.map { (_, n) -> n.split(".").map { int(it) }.toList() }
        assertEqual(names, names.toMutableSet().sortedWith(::compare), "each one after the one before")
        for ((count, n) in versions.BASES.entries) {
            assertRegex(n, """^20\d\d\.\d{1,2}(\.[1-9]\d?)?$""")
            assertRegex(versions.base(count).removePrefix("base-"), updates.BASE_RE.pattern, "release.json: servers read two numbers there")
        }
    }

    /** A fix of the image (docs/version-names.md): "fix" in launcher/runtime.json, and the third number of its name in BASES. */
    @Test fun test_the_image_says_the_fix_the_app_knows() {
        val d = json.loads(RUNTIME.readText()) as Dict
        assertEqual(d["fix"], versions.baseFix(int(d["runtime"])))
    }

    @Test fun test_a_fix_of_the_image() {
        assertEqual(Triple(versions.baseFix(1), versions.baseFix(99), versions.base(1, fix = 2)), Triple(0, 0, "base-2026.1.2"))
        patchDict(versions.BASES, mutableMapOf(1 to "2026.1.3")) {
            assertEqual(Triple(versions.baseFix(1), versions.base(1), versions.base(1, fix = 3)), Triple(3, "base-2026.1", "base-2026.1.3"))
        }
    }
}


class OrderTest : TestCase() {
    @Test fun test_across_the_change_and_the_years() {
        val order = mutableListOf("0.10.1", "0.11.0", "0.11.1", "26.1.0", "26.1.1", "26.1.12", "26.2.0", "26.9.0", "26.10.0", "27.1.0", "27.1.1")
        for (newer in listOf<(String, String) -> Any?>({ b, a -> launcher.newer(b, a) }, { b, a -> updates.newer(b, a) }, { b, a -> backup._newer(b, a) })) {
            for ((a, b) in order.zip(order.cut(1))) {
                assertTrue(if (truthy(newer(b, a))) !truthy(newer(a, b)) else newer(b, a), "$b after $a")
            }
        }
    }
}
