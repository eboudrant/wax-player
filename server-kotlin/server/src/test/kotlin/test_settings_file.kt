/** data/settings.json is never lost: a damaged or unreadable file, the copy beside it, a save that is cut. */
package test_settings_file

import base.*
import org.junit.Test
import server.*
import testing.*

class SettingsFileTest : TestCase() {
    lateinit var file: Path
    lateinit var print: Mock
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        file = Path(tmp.name) / "settings.json"
        val known = LinkedHashMap(renderers._known)  // mock.patch.dict
        renderers._known.putAll(dictOf("file" to null, "text" to ""))
        addCleanup { renderers._known.clear(); renderers._known.putAll(known) }
        for (p in listOf(patcher(renderers, "SETTINGS_FILE", file), patcher(renderers, "_later", 0.0))) {
            p.start()
            addCleanup { p.stop() }
        }
        val said = patcher(builtins, "print")
        print = said.start()
        addCleanup { said.stop() }
        renderers.saveSettings("music_dirs" to listOf(dictOf("name" to "", "path" to "/music")), "max_volume" to dictOf("uuid:a" to 40), "queue_mode" to "shared")
    }

    fun restart() {
        renderers._known.putAll(dictOf("file" to null, "text" to ""))
    }

    fun aside(): List<String> {
        return file.parent.glob("settings.json.damaged-*").map { p -> p.name }.toList()
    }

    @Test fun test_a_damaged_file_is_set_aside_and_the_last_good_one_used() {
        for (restart in listOf(false, true)) {
            for (bad in listOf(file.readText().cut(0, -15), "", "[]")) {
                subTest("restart" to restart, "bad" to bad.cut(0, 10)) {
                    for (name in aside()) {
                        (file.parent / name).unlink()
                    }
                    file.writeText(bad)
                    if (restart) {
                        this.restart()
                    }
                    assertEqual(renderers.maxVolume("uuid:a"), 40, "the volume limit holds")
                    assertEqual(len(aside()), 1)
                    assertEqual((file.parent / aside()[0]).readText(), bad, "kept as it was")
                    assertEqual(json.loads(file.readText())["queue_mode"], "shared", "put right on the disk")
                }
            }
        }
    }

    @Test fun test_a_save_over_a_damaged_file_loses_nothing() {
        file.writeText(file.readText().cut(0, -15))
        renderers.saveSettings("theme" to "pixel")
        assertEqual(json.loads(file.readText()).keys.toMutableSet(), mutableSetOf("music_dirs", "max_volume", "queue_mode", "theme"))
    }

    @Test fun test_damaged_without_a_copy() {
        file.writeText("{")
        (file.parent / "settings.json.bak").unlink()
        restart()
        assertEqual(renderers.loadSettings(), dictOf())
        assertEqual(len(aside()), 1, "still there for the owner")
        renderers.saveSettings("theme" to "pixel")
        assertEqual(json.loads(file.readText()), dictOf("theme" to "pixel"))
    }

    @Test fun test_a_file_that_cannot_be_read_is_not_written_over() {
        val before = file.readText()
        (file.parent / "settings.json.bak").unlink()
        restart()
        patch(Path::class, "readText", sideEffect = PermissionError(null, "no")) {
            assertEqual(renderers.loadSettings(), dictOf())
            assertRaises<OSError> {
                renderers.saveSettings("theme" to "pixel")
            }
        }
        assertEqual(file.readText(), before)
        renderers.loadSettings()  // read once: known from here on
        patch(Path::class, "readText", sideEffect = PermissionError(null, "no")) {
            assertEqual(renderers.maxVolume("uuid:a"), 40)
        }
    }

    @Test fun test_a_removed_file_starts_afresh() {
        file.unlink()
        assertEqual(renderers.loadSettings(), dictOf(), "removed on purpose: the copy does not bring it back")
    }

    @Test fun test_a_save_that_fails_leaves_the_file() {
        val before = file.readText()
        patch(os, "fsync", sideEffect = OSError("disk full")) { assertRaises<OSError> {
            renderers.saveSettings("theme" to "pixel")
        } }
        assertEqual(file.readText(), before)
        assertNotIn("theme", renderers.loadSettings())
    }

    @Test fun test_the_first_start_makes_the_copy() {
        val copy = file.parent / "settings.json.bak"
        copy.unlink()
        restart()
        renderers.keepSettingsCopy()
        assertEqual(copy.readText(), file.readText())
    }

    @Test fun test_a_damaged_file_and_a_full_disk() {
        file.writeText("{ broken")
        patch(os, "fsync", sideEffect = OSError(28, "No space left on device")) {
            for (_ in 0 until 20) {
                assertEqual(renderers.maxVolume("uuid:a"), 40)
            }
            assertRaises<OSError> {
                renderers.saveSettings("theme" to "wax")  // not over the damaged one
            }
            assertEqual(file.readText(), "{ broken")
            assertEqual(print.callArgsList.count { c -> "yet" in str(c) }, 2, "said once and at the save, not at each look")
        }
        assertEqual(aside(), listOf<Any?>())
        restart()
        renderers.saveSettings("theme" to "pixel")  // there is room again
        assertEqual(json.loads(file.readText()).keys.toMutableSet(), mutableSetOf("music_dirs", "max_volume", "queue_mode", "theme"))
    }
}
