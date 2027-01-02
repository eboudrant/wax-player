package server

import base.*

/** Taking turns: whose song comes next while several people add to one queue. One song for each person, round and round, in the order in which
 * they joined. Within one person's songs their own order stays. Who has nothing waiting is passed over. Nothing is kept here. */
object turns {
    val HOUSE = 0  // whoever is at home: they are one person, and the first

    /** The songs that wait, in the order in which they will play. `people`: in the order they joined. `after`: whose song comes before them, or None. */
    fun <T> order(waiting: List<T>, whose: (T) -> Int, people: List<Int>, after: Int?): List<T> {
        val songs: MutableMap<Int, deque<T>> = mutableMapOf()
        for (song in waiting) {
            songs.getOrPut(whose(song)) { deque() }.append(song)
        }
        var round_ = people + songs.keys.filter { p -> p !in people }
        val start = if (after in round_) round_.indexOf(after) + 1 else 0
        round_ = (round_.cut(start) + round_.cut(0, start)).filter { p -> p in songs }
        val out: MutableList<T> = mutableListOf()
        while (round_.isNotEmpty()) {
            out += round_.map { p -> songs[p]!!.popleft() }
            round_ = round_.filter { p -> songs[p]!!.isNotEmpty() }
        }
        return out
    }
}
