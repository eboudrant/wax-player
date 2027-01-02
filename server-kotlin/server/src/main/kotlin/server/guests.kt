package server

import base.*
import server.upnp.*
import server.upnp.device.UpnpError

/**
 * wax-player: what a guest of a jam (server/jam.py) may ask, and the whole of what they are answered. The list at the door is server/door.py GUEST
 * Every answer is made here field by field, from none of the answers of the page. A guest hears titles, artists and who added what: no path, number,
 * album, like, device or other person of the house, and no sound at all. A song, a line of the queue and a cover have a random word
 * (jam.Words) for as long as the jam lasts.
 * What does not work is told in one of jam.WORDS, never in an error's own words. */
object guests {
    var MOST_NEXT = 50  // songs that are shown
    val MOST_FOUND = 30
    val SHORTEST = 2; var LONGEST = 100  // letters of a search
    val FRESH = 1.0  // seconds that all guests are shown one look at the queue
    var PATIENCE = 1.0  // seconds for that look: the player may be busy with its device
    val EACH_SKIP = 10.0  // seconds between two, whoever skips
    val _looking = threading.Lock()

    /** Whose jam it is, for who has the code. Nothing of it is told before. */
    fun look(code: Any?): Dict {
        return dictOf("host" to jam.comesIn(code).host)
    }

    fun _line(j: jam.Jam, e: player.Entry, private: Boolean): Dict {
        val said = dictOf("item" to j.words.word("item", e.entry), "by" to e.guest, "title" to "", "artist" to "", "cover" to "")
        if (podcasts.isOne(e.track)) {  // what somebody follows is theirs
            return dictOf(*said.pairs, "title" to "A podcast")
        }
        if (private && e.guest == turns.HOUSE) {
            return dictOf(*said.pairs, "title" to "A song")
        }
        val t = database.getTrack(e.track)
        if (t.isNullOrEmpty()) {
            return dictOf(*said.pairs, "title" to "A song")
        }
        val album = database.query("SELECT art_hash FROM albums WHERE id = ?", t["album_id"])
        val artHash = if (album.isNotEmpty()) album[0]["art_hash"] else ""
        return dictOf(*said.pairs, "title" to (t["title"] or { "" }), "artist" to (t["artist"] or { "" }), "cover" to (if (truthy(artHash)) j.words.word("cover", artHash) else ""))
    }

    /** (pl.lock held) What plays and what waits. */
    fun _look(j: jam.Jam, pl: player.Player): Dict {
        if (pl.device == null || browser.isBrowser(pl.device)) {
            return dictOf("now" to null, "playing" to false, "next" to mutableListOf<Any?>())
        }
        if (pl.external) {
            return dictOf("now" to dictOf("item" to "", "by" to turns.HOUSE, "title" to "Something else plays", "artist" to "", "cover" to ""), "playing" to pl.sounds(), "next" to mutableListOf<Any?>())
        }
        val private = pl.privateFor(j.by)
        val here = if (0 <= pl.index && pl.index < len(pl.queue) && !pl.ended) pl.index else null
        val waits = pl.queue.cut(pl.index + 1).cut(0, MOST_NEXT)
        return dictOf(
            "now" to (if (here != null) _line(j, pl.queue[here], private) else null),
            "playing" to (pl.transport in listOf("PLAYING", "TRANSITIONING") && !pl.ended),
            "next" to waits.map { e -> _line(j, e, private) },
        )
    }

    /** One look for all of them. While the player is busy, or its queue on the way to another device, the one before. */
    fun _view(j: jam.Jam, pl: player.Player?): Dict {
        val before = j.view; val changes = j.changes
        if (before != null && before.second == changes && time.monotonic() - before.first < FRESH) {
            return before.third
        }
        val last = if (before != null) before.third else dictOf("now" to null, "playing" to false, "next" to mutableListOf<Any?>())
        if (pl == null || !(if (before != null) _looking.acquire(blocking = false) else _looking.acquire(timeout = PATIENCE))) {
            return last
        }
        try {
            if (!pl.lock.acquire(timeout = PATIENCE)) {
                return last
            }
            val seen = try {
                _look(j, pl)
            } finally {
                pl.lock.release()
            }
            j.words.keep((listOf(seen.dictOrNull("now")) + seen.list<Dict>("next")).filterNotNull().flatMap { line -> listOf("cover", "item").map { k -> line.str(k) }.filter { it.isNotEmpty() } }.toMutableSet())
            j.view = Triple(time.monotonic(), changes, seen)
            return seen
        } finally {
            _looking.release()
        }
    }

    fun now(g: jam.Guest): Dict {
        val (j, pl) = jam.of(g)
        val seen = _view(j, pl)
        val people = mutableListOf(dictOf("number" to turns.HOUSE, "name" to j.host, "letter" to jam.letter(j.host), "color" to "host"))
        people += jam.people(j).map { p -> dictOf("number" to p.number, "name" to p.name, "letter" to jam.letter(p.name), "color" to p.color) }
        return dictOf(
            "host" to j.host,
            "you" to g.number,
            "people" to people,
            *seen.pairs,
            "may_skip" to j.maySkip,
            "ends_in" to maxOf(0L, round(jam.LASTS - (time.monotonic() - j.began))),
        )
    }

    fun maySearch(g: jam.Guest): jam.Jam {
        val (j, _pl) = jam.of(g)
        if (!(g.searches.oneMore() && j.searches.oneMore())) {
            throw jam.Refused("later")
        }
        return j
    }

    /** By title, artist and album, as the page's own search: never by folder, tag, label or like. Nothing is suggested: without words, no songs. */
    fun search(j: jam.Jam, text: String): Dict {
        var text = text
        text = " ".join(text.split()).cut(0, LONGEST)
        if (len(text) < SHORTEST) {
            return dictOf("songs" to mutableListOf<Any?>())
        }
        return _songs(j, database.searchTracks(text, MOST_FOUND))
    }

    fun _songs(j: jam.Jam, tracks: List<Dict>): Dict {
        return dictOf(
            "songs" to
                tracks.map { t -> dictOf("song" to j.words.word("song", t["id"]), "title" to (t["title"] or { "" }), "artist" to (t["artist"] or { "" }), "cover" to (if (truthy(t["art_hash"])) j.words.word("cover", t["art_hash"]) else "")) },
        )
    }

    /** The small picture, of what they were shown. */
    fun cover(g: jam.Guest, word: String): Path? {
        val (j, _pl) = jam.of(g)
        val known = j.words.of("cover", word)
        return if (truthy(known)) art.artPath("${s(known)}-${config.ART_SIZES.min()}.jpg") else null
    }

    fun _player(g: jam.Guest, why: String): Pair<jam.Jam, player.Player> {
        val (j, pl) = jam.of(g)
        if (pl == null || pl.testing || pl.calibrating) {
            throw jam.Refused(why)
        }
        return Pair(j, pl)
    }

    fun add(g: jam.Guest, word: Any?): Dict {
        val (j, pl) = _player(g, "song")
        if (!(g.adds.oneMore() && j.adds.oneMore())) {
            throw jam.Refused("later")
        }
        val track = j.words.of("song", word)
        if (track == null) {
            throw jam.Refused("song")
        }
        val entry = try {
            pl.guestAdds(long(track), g.number, j.by, jam.MOST_WAITING)
        } catch (e: UpnpError) {
            throw jam.Refused("song")
        }
        if (entry == null) {
            throw jam.Refused("many")
        }
        g.added += 1
        j.changes += 1
        return dictOf("ok" to true, "item" to j.words.word("item", entry))
    }

    fun take(g: jam.Guest, item: Any?): Dict {
        val (j, pl) = _player(g, "item")
        if (!(g.adds.oneMore() && j.adds.oneMore())) {
            throw jam.Refused("later")
        }
        val entry = j.words.of("item", item)
        if (entry == null || !pl.guestTakesBack(long(entry), g.number)) {
            throw jam.Refused("item")
        }
        j.changes += 1
        return dictOf("ok" to true)
    }

    fun skip(g: jam.Guest, item: Any?): Dict {
        val (j, pl) = _player(g, "skip")
        val entry = j.words.of("item", item)
        val times = if (entry == null) null else jam.oneSkips(j, EACH_SKIP)
        if (entry == null || times == null) {
            throw jam.Refused("skip")
        }
        var done = false
        try {
            done = pl.guestSkips(long(entry))
        } catch (e: UpnpError) {
            // nothing
        } finally {
            if (!done) {
                jam.noneSkipped(j, times)
            }
        }
        if (!done) {
            throw jam.Refused("skip")
        }
        j.changes += 1
        return dictOf("ok" to true)
    }
}
