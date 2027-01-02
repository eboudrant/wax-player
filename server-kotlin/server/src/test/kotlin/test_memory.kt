/** Not in Python. How much memory the server uses (server/memory.kt): noted without waking the disk, and never in the way. */
package test_memory

import base.*
import org.junit.Test
import server.*
import testing.*

class MemoryTest : TestCase() {
    lateinit var data: Path
    val MB = memory.MB
    val T = 1_800_000_000L  // the first second of an hour

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        data = Path(tmp.name)
        for (p in listOf(patcher(config, "DATA_DIR", data), patcher(memory, "PROC", str(data)))) {
            p.start()
            addCleanup { p.stop() }
        }
        proc(resident = 30_000, shared = 5_000, page = 4, swap = 2048)
        begin(T)
        addCleanup { memory._running = false }
    }

    fun proc(resident: Long, shared: Long, page: Long, swap: Long?) {
        (data / "statm").writeText("90000 $resident $shared 100 0 200 0\n")
        (data / "status").writeText("Name:\tserver\nVmRSS:\t  ${resident * page} kB\n" + (if (swap != null) "VmSwap:\t    $swap kB\n" else ""))
    }

    fun <T> at(now: Long, work: () -> T): T = patch(time, "time", { now.toDouble() }) { work() }

    fun begin(now: Long) = at(now) { memory._read(); memory._running = true; memory._written = now; memory._high = false }

    fun lines(): List<String> = (data / memory.FILE).let { f -> if (f.exists()) f.readText().splitlines().filter { l -> l.isNotEmpty() } else listOf() }

    fun told(range: String, now: Long): Dict = at(now) { memory.told(range)!! }

    @Test fun test_what_is_counted() {
        assertEqual(memory.now(), 25_000L * 4096 + 2048 * 1024)
        proc(resident = 10_000, shared = 1_000, page = 16, swap = null)
        assertEqual(memory.now(), 9_000L * 16384)
        (data / "statm").unlink()
        assertIsNone(memory.now())
        (data / "statm").writeText("nonsense")
        assertIsNone(memory.now())
    }

    @Test fun test_the_disk_sleeps_for_an_hour() {
        for (n in 0 until 12) {
            at(T + n * 300) { memory.note(50 * MB, T + n * 300) }
            assertEqual(lines(), listOf<String>())
        }
        at(T + 3600) { memory.note(50 * MB, T + 3600) }
        assertEqual(lines().size, 1 + 13 + 1)  // the start, the numbers, the hour that is over
        assertEqual((data / memory.FILE).stat().stMode and "777".toInt(8), "600".toInt(8))
    }

    @Test fun test_a_high_one_is_written_at_once_and_only_the_first() {
        at(T + 300) { memory.note(memory.HIGH, T + 300) }
        assertEqual(lines().last(), "p ${T + 300} ${memory.HIGH}")
        at(T + 600) { memory.note(memory.HIGH + 1, T + 600) }
        assertEqual(lines().last(), "p ${T + 300} ${memory.HIGH}")
    }

    @Test fun test_an_hour_has_its_lowest_mean_and_highest() {
        for ((n, mb) in listOf(50L, 40L, 90L, 60L).withIndex()) {
            memory.note(mb * MB, T + n * 300)
        }
        memory.note(70 * MB, T + 3600)
        assertEqual(told("week", T + 3700)["points"], listOf(listOf(T, 40 * MB, 60 * MB, 90 * MB), listOf(T + 3600, 70 * MB, 70 * MB, 70 * MB)))
        assertEqual(told("day", T + 3700).list<Any>("points").size, 5)
    }

    @Test fun test_a_start_says_how_the_run_before_ended() {
        assertEqual(told("day", T + 1)["starts"], listOf(dictOf("at" to T, "clean" to null, "updated" to null)))
        memory.note(50 * MB, T + 60)
        at(T + 100) { memory.end() }
        begin(T + 200)
        memory.note(51 * MB, T + 260)
        at(T + 300) { memory.write() }  // and then it is killed
        begin(T + 400)
        assertEqual(told("day", T + 500).list<Dict>("starts").map { x -> x["clean"] }, listOf(null, true, false))
        assertEqual(told("day", T + 500).list<List<Long>>("points").map { p -> p[1] / MB }, listOf(50L, 51L).takeLast(told("day", T + 500).list<Any>("points").size))
    }

    @Test fun test_a_start_with_another_version_says_which_one() {
        patch(config, "VERSION", "27.8.0") { begin(T + 100) }  // nothing was written by the run before
        at(T + 200) { memory.end() }
        patch(config, "VERSION", "27.9.0") { begin(T + 300) }
        at(T + 400) { memory.end() }
        patch(config, "VERSION", "27.9.0") { begin(T + 500) }
        assertEqual(told("day", T + 600).list<Dict>("starts").map { x -> x["updated"] }, listOf(null, versions.name("27.9.0"), null))
    }

    @Test fun test_the_range_as_a_whole() {
        for ((n, mb) in listOf(50L, 40L, 90L).withIndex()) {
            memory.note(mb * MB, T + n * 300)
        }
        val it = told("week", T + 900)
        assertEqual(listOf(it["lowest"], it["mean"], it["highest"]), listOf(40 * MB, 60 * MB, 90 * MB))
        val none = at(T + 30 * 86400) { memory.told("day")!! }
        assertEqual(listOf(none["lowest"], none["mean"], none["highest"], none["points"]), listOf(null, null, null, listOf<Any>()))
    }

    @Test fun test_three_months_are_not_many_points_and_the_file_has_an_end() {
        var t = T
        while (t < T + 100 * 86400L) {
            memory.note((50 + t % 7) * MB, t)
            t += 300
        }
        for (range in memory.RANGES.keys) {
            val it = told(range, t)
            assertLessEqual(it.list<Any>("points").size, 301)
            assertGreater(it.list<Any>("points").size, 150)
        }
        assertLessEqual(lines().size, memory.MOST_LINES)
        assertLess((data / memory.FILE).stat().stSize, 500_000L)
        assertLessEqual(memory._week.size, 2017)
        val before = told("quarter", t)["points"]
        at(t) { memory.end() }
        begin(t)
        assertEqual(told("quarter", t)["points"], before)
    }

    @Test fun test_a_file_that_is_damaged_and_one_that_cannot_be_written() {
        (data / memory.FILE).writeText("p $T ${50 * MB}\nnonsense\np 99999999999 5\nh $T 1 2\np ${T + 300} ${51 * MB}\np 180")
        begin(T + 600)
        assertEqual(told("day", T + 600).list<List<Long>>("points").map { p -> p[1] / MB }, listOf(50L, 51L))
        (data / memory.FILE).unlink(); (data / memory.FILE).mkdir()
        for (n in 0 until 5000L) {
            memory.note(50 * MB, T + 900 + n * 300)
        }
        assertLessEqual(memory._waiting.size, 2100)
    }

    @Test fun test_no_such_range() {
        assertIsNone(memory.told("year"))
    }
}
