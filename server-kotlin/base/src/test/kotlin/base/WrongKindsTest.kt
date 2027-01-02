package base

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is not of the kind it is taken for is a TypeError, wherever it lies: never read as if it were. */
class WrongKindsTest {
    private val said = json.loads("""{"items": ["one", 2, null, [], {"id": 5}], "names": {"a": 1, "b": "two", "c": ["x"]}, "numbers": ["x", 2.5, {"y": 1}]}""") as Dict

    private fun refused(what: String, work: () -> Any?) {
        val e = assertThrows(what, TypeError::class.java) { work() }
        assertEquals(what, "TypeError", type(e))
    }

    @Suppress("UNCHECKED_CAST")
    private fun put(into: Any, key: String, value: Any?) = (into as MutableMap<String, Any?>).set(key, value)

    private fun type(e: Throwable) = traceback.formatException(e).last().trim().substringBefore(":")

    @Test
    fun texts_where_maps_are_expected() {
        refused("the first") { said.list<Dict>("items")[0].str("id") }
        refused("a name of it") { val d: Dict = said.list<Dict>("items")[1]; d.size }
        refused("each") { said.list<Dict>("items").map { it["id"] } }
        refused("in a loop") { var n = 0; for (d in said.list<Dict>("items")) n += d.size; n }
        refused("sorted") { said.list<Dict>("items").sortedBy { it.int("id") } }
        refused("a list in it") { val x: List<Int> = said.list<List<Int>>("items")[0]; x.size }
        assertEquals("the one that is right", 5, said.list<Dict>("items")[4].int("id"))
    }

    @Test
    fun numbers_where_texts_are_expected() {
        @Suppress("UNCHECKED_CAST")
        val names = said.dict("names") as Map<String, String>
        refused("its length") { names.getValue("a").length }
        refused("each") { names.values.map { it.length } }
        refused("as pairs") { var all = ""; for ((k, v) in names) all += k + v.uppercase(); all }
        refused("a word of it") { names.map { (_, v) -> v.substring(0, 1) } }
        assertEquals("the one that is right", 3, names.getValue("b").length)
        refused("texts") { said.list<String>("items")[1].length }
        refused("joined") { said.list<String>("numbers").sumOf { it.length } }
        refused("whole numbers") { var n = 0L; for (x in said.list<Long>("numbers")) n += x; n }
    }

    @Test
    fun in_what_base_makes() {
        val row = deque(said.list<Dict>("items"))
        refused("deque") { row.popleft().str("id") }
        refused("deque, its last but one") { row[row.size - 2].size }
        val kept = defaultdict<String, MutableList<String>> { mutableListOf() }
        kept["a"] = said.list("items")
        refused("defaultdict") { kept["a"]!![1].length }
        val order = OrderedDict<String, Dict>()
        put(order, "a", "a text")
        refused("OrderedDict") { order.getValue("a").size }
        refused("pop") { (said.dict("names").toMutableMap() as MutableMap<String, String>).pop("a").length }
        assertTrue("and all goes on", said.list<Any?>("items").size == 5)
    }
}
