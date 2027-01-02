/** What an episode's file is (server/episodeformat.py): real files made with ffmpeg, an invented podcast, a pretend publisher. */
package test_episodeformat

import base.*
import org.junit.Test
import server.*
import server.episodeformat.Sound
import testing.*

val UNKNOWN = dictOf("codec" to "", "bitrate" to 0, "sample_rate" to 0, "bits" to 0)


/** With a tag that is so long, as one with a picture. */
fun tagged(sound: ByteArray, much: Int): ByteArray {
    return b("ID3\u0004\u0000\u0000") + bytes(listOf(21, 14, 7, 0).map { n -> much shr n and 0x7F }) + ByteArray(much) + sound
}


/** `s[:3]` of what is said of a file. */
fun three(s: Sound) = Triple(s.codec, s.sampleRate, s.bits)


class Formats : TestCase() {
    override fun setUp() {
        skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
        super.setUp()
    }

    fun both(sound: ByteArray, kind: String): Pair<Sound, Sound> {
        return Pair(episodeformat.of(sound.cut(0, podcastrelay.HEAD), kind), episodeformat.ofFile(io.BytesIO(sound), kind))
    }

    @Test fun test_each_kind() {
        for ((how, kind, wanted) in listOf(
            Triple(listOf("-c:a", "libmp3lame", "-id3v2_version", "0", "-f", "mp3"), "audio/mpeg", Triple("mp3", 44100, 0)),
            Triple(listOf("-c:a", "libmp3lame", "-ar", "22050", "-id3v2_version", "0", "-f", "mp3"), "audio/mpeg", Triple("mp3", 22050, 0)),
            Triple(listOf("-ar", "48000", "-f", "adts"), "audio/aac", Triple("aac", 48000, 0)),
            Triple(listOf("-ar", "22050", "-f", "adts"), "audio/aac", Triple("aac", 0, 0)),
            Triple(listOf("-movflags", "faststart", "-f", "ipod"), "audio/mp4", Triple("aac", 44100, 0)),
            Triple(listOf("-c:a", "alac", "-movflags", "faststart", "-f", "ipod"), "audio/mp4", Triple("alac", 44100, 0)),
            Triple(listOf("-sample_fmt", "s32", "-ar", "96000", "-f", "flac"), "audio/flac", Triple("flac", 96000, 24)),
            Triple(listOf("-f", "wav"), "audio/wav", Triple("pcm_s16le", 44100, 16)),
            Triple(listOf("-c:a", "pcm_s24le", "-ar", "96000", "-f", "wav"), "audio/wav", Triple("pcm_s24le", 96000, 24)),
            Triple(listOf("-c:a", "pcm_f32le", "-f", "wav"), "audio/wav", Triple("pcm_f32le", 44100, 32)),
            Triple(listOf("-c:a", "pcm_u8", "-f", "wav"), "audio/wav", Triple("", 0, 0)),
            Triple(listOf("-c:a", "pcm_s24be", "-ar", "48000", "-f", "aiff"), "audio/aiff", Triple("pcm_s24be", 48000, 24)),
        )) {
            subTest(msg = how.joinToString(" ")) {
                val sound = test_episodewave.sound(*how.toTypedArray(), seconds = 1)
                assertEqual(podcastrelay.kind(sound), kind)
                assertEqual(both(sound, kind).toList().map { s -> three(s) }, listOf(wanted, wanted))
            }
        }
    }

    @Test fun test_an_mp4_that_says_it_at_its_end() {
        for (codec in listOf("aac", "alac")) {
            val sound = test_episodewave.sound("-c:a", codec, "-f", "ipod")
            val (first, whole) = both(sound, "audio/mp4")
            assertEqual(Pair(first, three(whole)), Pair(Sound(), Triple(codec, 44100, 0)))
            assertTrue(0 < whole.lead && whole.lead < len(sound) / 2.0)
            val cover = sound + struct.pack(">I4s", 100_008, b("free")) + ByteArray(100_000)
            assertEqual(episodeformat.ofFile(io.BytesIO(cover), "audio/mp4").lead, whole.lead + 100_008)
        }
    }

    @Test fun test_an_mp4_in_many_pieces() {
        val sound = test_episodewave.sound("-movflags", "frag_keyframe+empty_moov", "-frag_duration", "100000", "-f", "ipod")
        assertGreater(sound.count(b("mdat")), 50)
        assertEqual(episodeformat.ofFile(io.BytesIO(sound), "audio/mp4"), Sound("aac", 44100))
    }

    @Test fun test_a_picture_in_front_of_the_sound() {
        val sound = tagged(test_episodewave.sound("-c:a", "libmp3lame", "-id3v2_version", "0", "-f", "mp3", seconds = 1), 90_000)
        assertEqual(both(sound, "audio/mpeg"), Pair(Sound("mp3", 0, 0, 90_010), Sound("mp3", 44100, 0, 90_010)))
        assertEqual(both(tagged(sound, 50), "audio/mpeg"), Pair(Sound("mp3", 0, 0, 90_070), Sound("mp3", 44100, 0, 90_070)))
    }

    @Test fun test_a_tag_in_front_of_something_else() {
        for ((how, wanted) in listOf(Pair(listOf("-ar", "48000", "-f", "adts"), "aac"), Pair(listOf("-f", "flac"), "flac"), Pair(listOf("-c:a", "mp2", "-f", "mp2"), ""))) {
            val sound = tagged(test_episodewave.sound(*how.toTypedArray(), seconds = 1), 300)
            assertEqual(both(sound, "audio/mpeg").toList().map { s -> s.codec }, listOf(wanted) * 2)
        }
    }

    @Test fun test_a_file_that_is_anything() {
        val box = struct.pack(">I4s", 16, b("ftyp")) + ByteArray(8)
        for (start in listOf(b(""), b("ID3"), b("ID3\u0004"), tagged(b(""), 0), tagged(b(""), 1 shl 27), b("fLaC"), b("RIFF1234WAVEfmt "), b("FORM1234AIFFCOMM"), b("\u00ff\u00fb"), box,
                      box + struct.pack(">I4s", 1, b("free")), box + struct.pack(">I4s", 40, b("moov")) + b("stsd"), b("").join(List(90) { box }))) {
            for (rest in (listOf(b(""), ByteArray(60), b("\u00ff".repeat(60))) + (0 until 200).map { _ -> os.urandom(60) })) {
                for (kind in listOf("audio/mpeg", "audio/aac", "audio/mp4", "audio/flac", "audio/wav", "audio/aiff", "", "x")) {
                    for ((codec, rate, bits, lead) in both(start + rest, kind).toList()) {
                        assertIsInstance<String>(codec)
                        assertTrue(rate in 0..episodeformat.MOST_RATE && bits in 0..32 && lead >= 0)
                    }
                }
            }
        }
    }

    @Test fun test_the_average() {
        val hour = 3600
        for ((codec, size, seconds, kbps) in listOf(
            listOf("mp3", 128_000 / 8.0 * hour, hour, 128),
            listOf("mp3", 128_000 / 8.0 * hour, hour + 30, 128),   // told in whole minutes
            listOf("aac", 71_500 / 8.0 * hour, hour, 72),   // it is what it is
            listOf("mp3", 128_000 / 8.0 * hour, hour / 3.0, 0),   // the feed's length is wrong
            listOf("mp3", 320_000 / 8.0 * hour, hour, 320),
            listOf("flac", 912_400 / 8.0 * 100, 100, 912),
            listOf("mp3", 1000, 0, 0),
            listOf("mp3", -5, 10, 0),
            listOf("", 1000, 10, 0),
        )) {
            subTest("size" to size, msg = str(codec)) {
                assertEqual(episodeformat.bitrate(codec as String, long(int(size)), float(seconds)), kbps)
            }
        }
    }
}


class Remembered : test_podcastrelay.Publisher() {
    lateinit var plain: ByteArray
    override fun setUp() {
        skipUnless(shutil.which(config.FFMPEG), "needs ffmpeg")
        super.setUp()
        plain = test_episodewave.sound("-c:a", "libmp3lame", "-b:a", "64k", "-id3v2_version", "0", "-f", "mp3")
        sound = tagged(plain, 5000)
        length(8)
    }

    /** The same in every answer about it. */
    fun told(): Dict {
        val answers = mutableListOf(podcasts.get(1).list<Dict>("items")[0], podcasts.episode(number), podcasts.asTrack(number)!!)
        val each = answers.map { a -> UNKNOWN.keys.associateWith { k -> a.getValue(k) }.toMutableMap() }; val first = each[0]; val others = each.drop(1)
        assertEqual(others, listOf(first, first))
        return first
    }

    fun look(): Any? {
        return podcastrelay.file(number, podcasts.address(number, mine = false), anew = true)
    }

    fun length(seconds: Int) {
        database.lock().hold {
            database.conn().execute("UPDATE u.podcast_episodes SET duration = ?", seconds)
            database.conn().commit()
        }
    }

    fun fetched() {
        patch(episodewave, "PACE", 1e9) { patch(episodewave, "_job", null) {
            episodewave._make(episodewave._Job(number, episodewave._key(number)), episodewave._key(number))
        } }
    }

    /** In private listening the others must not see that somebody opened it: what the relay learns stays in memory. */
    @Test fun test_a_look_is_told_to_nobody_but_who_plays_it() {
        assertEqual(told(), UNKNOWN)
        assertEqual(server.asked_, listOf<Any?>(), "nobody is asked for it")
        look()
        assertEqual(told(), UNKNOWN)
        for ((entry, wanted) in listOf(Pair(player.Entry(1, number, kind = "audio/mpeg"), "mp3"), Pair(player.Entry(2, number), ""))) {
            assertEqual(player._track(number, player._sent(entry))["codec"], wanted, "nor to who has it in a queue")
        }
    }

    @Test fun test_what_plays_is_told_and_not_the_file_of_before() {
        look()
        episodewave.saw(number)
        sound = tagged(plain + plain, 5000)
        look()
        val track = player._track(number, podcastrelay.known(number))
        assertEqual(Pair(track["bitrate"], told()["bitrate"]), Pair(128, 64))
    }

    @Test fun test_two_tags() {
        sound = tagged(tagged(plain, 20_000), 5000)
        look()
        fetched()
        val known = told()
        assertEqual(known["bitrate"], 64)
        episodewave.saw(number)
        assertEqual(told(), known)
    }

    @Test fun test_the_whole_file_is_no_mp3() {
        sound = tagged(test_episodewave.sound("-c:a", "mp2", "-f", "mp2"), 5000)
        look()
        episodewave.saw(number)
        assertEqual(told()["codec"], "mp3")
        fetched()
        assertEqual(told(), UNKNOWN)
    }

    @Test fun test_listened_to() {
        look()
        episodewave.saw(number)
        val known = told()
        assertEqual(known, dictOf("codec" to "mp3", "bitrate" to 64, "sample_rate" to 0, "bits" to 0))
        podcastrelay._known.clear()  // the server started anew
        episodewave.saw(number)
        assertEqual(Pair(told(), len(server.asked_)), Pair(known, 1))
        length(16)  // the feed is corrected
        assertEqual(told()["bitrate"], 32)
    }

    @Test fun test_the_whole_file_says_more_and_that_stays() {
        length(4000)
        look()
        episodewave.saw(number)
        fetched()
        val known = told()
        assertEqual(known, dictOf("codec" to "mp3", "bitrate" to 64, "sample_rate" to 44100, "bits" to 0), "by its real length")
        look()
        episodewave.saw(number)
        assertEqual(told(), known, "the first bytes know less")
    }

    @Test fun test_a_guess_gives_way() {
        sound = tagged(test_episodewave.sound("-ar", "48000", "-f", "adts"), 5000)
        look()
        episodewave.saw(number)
        assertEqual(told()["codec"], "mp3")
        fetched()
        assertEqual(Pair(told()["codec"], told()["sample_rate"]), Pair("aac", 48000))
        episodewave.saw(number)
        assertEqual(told()["codec"], "aac")
    }

    @Test fun test_another_size_is_another_file() {
        look()
        fetched()
        sound = tagged(plain + plain, 5000)
        look()
        episodewave.saw(number)
        assertEqual(Pair(told()["sample_rate"], told()["bitrate"]), Pair(0, 128), "by the feed's length again")
    }

    @Test fun test_another_one_plays_before_the_first_was_read() {
        look()
        val real = original(episodewave, "_measure")

        fun measure(job: episodewave._Job, path: Path, kind: String): Any? {
            sound = tagged(plain + plain, 5000)
            look()
            episodewave.saw(number)
            return real(job, path, kind)
        }

        patch(episodewave, "_measure", ::measure) {
            fetched()
        }
        assertEqual(told()["bitrate"], 128)
    }

    @Test fun test_the_feed_is_read_again() {
        look()
        fetched()
        val known = told()
        database.lock().hold {
            podcasts._store(database.conn(), 1, podcastfeed.read(test_podcastfeed.feed(test_podcastfeed.item(1))), test_podcastfeed.answered(""), 5.0)
            database.conn().commit()
        }
        assertEqual(told(), known)
    }

    @Test fun test_a_publisher_that_does_not_answer() {
        patch(outward, "open", sideEffect = outward.Refused("nothing")) { assertRaises<podcastrelay.Failed> {
            look()
        } }
        episodewave.saw(number)
        assertEqual(told(), UNKNOWN)
    }

    @Test fun test_a_user_db_of_before() {
        database.lock().hold {
            val c = database.conn()
            for ((column, _) in podcasts.FILE_COLUMNS) {
                c.execute("ALTER TABLE u.podcast_episodes DROP COLUMN $column")
            }
            c.commit()
            for (_ in 0 until 2) {
                podcasts.setup(c)
            }
        }
        assertEqual(told(), UNKNOWN)
    }
}
