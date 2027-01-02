/** Not in Python. A playlist for each decade, that follows the library by itself (server/decades.kt). */
package test_decades

import base.*
import org.junit.Test
import server.*
import testing.*

val CASES = json.loads((Path(__test__).parent.parent / "kotlin/shared/cases/decades.json").readText(encoding = "utf-8")) as Dict


class DecadesTest : TestCase() {
    lateinit var c: sqlite3.Connection
    var tracks = 0

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        val root = Path(tmp.name)
        for (p in listOf(patcher(config, "DATA_DIR", root), patcher(renderers, "SETTINGS_FILE", root / "settings.json"))) {
            p.start()
            addCleanup { p.stop() }
        }
        c = database.connect(root / "library.db", root / "user.db")
        addCleanup {
            database.conn().close()
            database._conn = null
            profiles._known = mutableSetOf(profiles.MAIN)
        }
    }

    fun album(id: Int, year: Int, many: Int, artist: String = "Ada Reyes") {
        c.execute("INSERT INTO albums (id, key, title, artist, folder, year, track_count, duration, art_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", id, "$id", "Album $id", artist, "$id", year, many, many * 100.0, "cover$id")
        for (n in 1..many) {
            tracks += 1
            c.execute(
                "INSERT INTO tracks (id, path, folder, mtime, size, title, artist, album, track_no, duration, album_id) VALUES (?, ?, ?, 0, 0, ?, ?, 'x', ?, 100, ?)",
                tracks, "$id/$n.flac", "$id", "Song $id $n", artist, n, id,
            )
        }
        c.commit()
    }

    fun shown(): List<Dict> = decades.listing().list("decades")

    fun refused(status: Int, asked: () -> Any?) {
        assertEqual(assertRaises<playlists.PlaylistError> { asked() }.status, status)
    }

    @Test fun test_the_cases_of_every_client() {
        for (case in CASES.list<Dict>("cases")) {
            subTest("name" to case["name"]) {
                c.execute("DELETE FROM u.playlists"); c.execute("DELETE FROM tracks"); c.execute("DELETE FROM albums")
                for ((n, a) in case.list<List<Any?>>("albums").withIndex()) album(n + 1, int(a[0]), int(a[1]))
                for (of in case.list<Any?>("made")) decades.made(decades.idOf(int(of)))
                assertEqual(shown().map { d -> listOf(d.int("decade"), d["name"], d.int("tracks")) }, case.list<List<Any?>>("shown").map { s -> listOf(int(s[0]), s[1], int(s[2])) })
            }
        }
    }

    @Test fun test_made_once_by_playing_it_and_looked_at_before() {
        album(1, 1994, 6); album(2, 1991, 6, "Zoe Blanc"); album(3, 1991, 2); album(4, 2001, 20)
        val id = decades.idOf(1990)
        assertEqual(id, "decade-1990-main")
        val page = playlists.get(id)
        assertEqual(listOf(page["name"], page.int("tracks"), page["decade"], page["covers"]), listOf("1990s", 14, 1990, listOf("cover2", "cover3", "cover1")))
        assertEqual(page.list<Dict>("items").map { i -> i.int("album_id") }.distinct(), listOf(3, 2, 1))  // by year, then by artist
        assertEqual(page.list<Dict>("items")[0]["year"], 1991)
        assertEqual(playlists.listing()["playlists"], listOf<Any?>())
        assertEqual(playlists.toPlay(id).first, page.list<Dict>("items").map { i -> i.long("id") })
        assertEqual(playlists.toPlay(id, page.list<Dict>("items")[3]["item"]).second, 3)
        decades.made(id); decades.made(id)
        assertEqual(playlists.listing().list<Dict>("playlists").map { p -> listOf(p["id"], p["decade"], p.int("tracks")) }, listOf(listOf(id, 1990, 14)))
        assertEqual(playlists.listing(trackId = 1L)["playlists"], listOf<Any?>())  // nothing can be added to it
        assertEqual(shown().map { d -> d["made"] }, listOf(true, false))
    }

    @Test fun test_it_follows_the_library() {
        album(1, 1994, 12)
        val id = decades.idOf(1990)
        decades.made(id)
        val before = playlists.get(id)
        assertEqual(playlists.get(id)["rev"], before["rev"])
        album(2, 1999, 3)
        val now = playlists.get(id)
        assertEqual(now.int("tracks"), 15)
        assertNotEqual(now["rev"], before["rev"])
        assertEqual(playlists.change(id, "rename", dictOf("name" to "Back then")).long("rev"), now.long("rev") + 1)
        c.execute("DELETE FROM tracks"); c.execute("DELETE FROM albums"); c.commit()
        assertEqual(playlists.get(id)["items"], listOf<Any?>())
        refused(409) { playlists.toPlay(id) }
        assertEqual(shown().map { d -> listOf(d["name"], d.int("tracks")) }, listOf(listOf("1990s", 0)))
    }

    @Test fun test_what_cannot_be_done_with_it_and_what_can() {
        album(1, 1994, 12)
        val id = decades.idOf(1990)
        assertRaises<KeyError> { playlists.change(id, "delete", dictOf()) }  // not made yet
        decades.made(id)
        for (what in listOf("add" to dictOf("track_ids" to listOf(1)), "remove" to dictOf("items" to listOf(1)), "put_back" to dictOf("items" to listOf(1)), "move" to dictOf("items" to listOf(1), "after" to 0))) {
            refused(409) { playlists.change(id, what.first, what.second) }
        }
        refused(409) { playlists.create(dictOf("name" to "Mine", "id" to "decade-1980-main")) }
        playlists.change(id, "rename", dictOf("name" to "Back then"))
        playlists.change(id, "delete", dictOf())
        assertEqual(playlists.listing()["playlists"], listOf<Any?>())
        assertEqual(playlists.get(id)["name"], "1990s")  // its page is there all the same
        decades.made(id)
        assertEqual(playlists.listing().list<Dict>("playlists").map { p -> p["name"] }, listOf("1990s"))
        assertEqual(playlists.change(id, "delete", dictOf()).int("tracks"), 12)
        assertEqual(playlists.change(id, "restore", dictOf())["decade"], 1990)
    }

    @Test fun test_incognito_it_plays_and_nothing_is_kept_and_a_fault_is_not_heard_of() {
        album(1, 1994, 12)
        val id = decades.idOf(1990)
        decades.played(id, true)
        assertEqual(playlists.listing()["playlists"], listOf<Any?>())
        assertEqual(shown()[0]["made"], false)
        c.execute("ALTER TABLE u.playlists RENAME TO away")
        decades.played(id, false)
        c.execute("ALTER TABLE u.away RENAME TO playlists")
        decades.played(id, false)
        assertEqual(shown()[0]["made"], true)
    }

    @Test fun test_a_large_one() {
        for (n in 1..3) album(n, 1990 + n, 2000)
        val id = decades.idOf(1990)
        val page = playlists.get(id)
        assertEqual(listOf(page.int("tracks"), page.list<Dict>("items").size), listOf(6000, decades.MOST_LINES))
        assertEqual(playlists.toPlay(id).first.size, 6000)
        refused(409) { playlists.toPlay(id, most = 5999) }
        assertEqual(playlists.toPlay(id, most = 6000).first.size, 6000)
    }

    @Test fun test_each_profile_has_its_own() {
        album(1, 1994, 12)
        val sam = profiles.add("Sam")
        val mine = decades.idOf(1990)
        decades.made(mine)
        profiles.use(sam) {
            assertRaises<KeyError> { playlists.get(mine) }
            assertRaises<KeyError> { playlists.toPlay(mine) }
            decades.made(mine)
            assertEqual(playlists.listing()["playlists"], listOf<Any?>())
            assertEqual(shown().map { d -> d["made"] }, listOf(false))
            assertEqual(playlists.get(decades.idOf(1990)).int("tracks"), 12)
        }
        for (odd in listOf("decade-1995-main", "decade-1940-main", "decade-0001-main", "decade-1990-")) {
            assertIsNone(decades.ofId(odd), odd)
        }
    }
}
