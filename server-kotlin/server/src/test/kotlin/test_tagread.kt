/** The reader of tags in Python (server/tagread.py): the same as ffprobe on files of every kind, and an end to whatever a stranger's file asks for. */
package test_tagread

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import testing.*

val SAID = mapOf(
    "title" to "Ágætis 1",
    "artist" to "Mara",
    "album" to "Two rooms",
    "album_artist" to "Various",
    "track" to "3/9",
    "disc" to "2/2",
    "date" to "2019-05-01",
    "genre" to "Jazz",
)
val KINDS = mapOf<String, List<String>>(
    "a.flac" to listOf(),
    "hi.flac" to listOf("-ar", "96000", "-sample_fmt", "s32"),
    "a.mp3" to listOf("-b:a", "128k"),
    "v22.mp3" to listOf("-b:a", "96k", "-ac", "1", "-id3v2_version", "3"),
    "old.mp3" to listOf("-b:a", "128k", "-id3v2_version", "0", "-write_id3v1", "1"),
    "aac.m4a" to listOf("-c:a", "aac"),
    "alac.m4a" to listOf("-c:a", "alac"),
    "a.wav" to listOf("-write_id3v2", "1"),
    "a.aiff" to listOf("-write_id3v2", "1"),
)
val WITH_PICTURE = listOf("a.flac", "a.mp3", "aac.m4a", "alac.m4a", "a.aiff")


fun _be(n: Number, size: Int = 4): ByteArray {
    return n.toBytes(size)
}


fun _seven(n: Int): ByteArray {
    return _bytes(listOf(21, 14, 7, 0).map { k -> n shr k and 127 })
}


// what Python's bytes do and Kotlin's arrays do not
fun _bytes(of: List<Any?>): ByteArray = ByteArray(of.size) { int(of[it]).toByte() }

operator fun ByteArray.times(n: Int): ByteArray = b("").join(List(n) { this })

fun ByteArray.ljust(n: Int, fill: ByteArray): ByteArray = if (size < n) this + ByteArray(n - size) { fill[0] } else this

/** `first[at:at + len(words)] = words` */
fun ByteArray.put(at: Int, words: ByteArray) {
    words.copyInto(this, at)
}

fun ByteArray.index(part: ByteArray): Int = decode("latin-1").indexOf(part.decode("latin-1")).also { if (it < 0) throw ValueError("subsection not found") }

fun ByteArray.replace(old: ByteArray, new: ByteArray): ByteArray = decode("latin-1").replace(old.decode("latin-1"), new.decode("latin-1")).encode("latin-1")

/** As Python writes "utf-16": the mark, then the small end first. */
fun _utf16(x: String): ByteArray = b("\u00ff\u00fe") + x.encode("utf-16le")


class AsFfprobe : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var dir: Path
        lateinit var cover: Path
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("needs ffmpeg", !shutil.which(config.FFMPEG).isNullOrEmpty() && !shutil.which(config.FFPROBE).isNullOrEmpty())
            tmp = tempfile.TemporaryDirectory()
            dir = Path(tmp.name)
            cover = dir / "cover.jpg"
            val make = mutableListOf(config.FFMPEG, "-nostdin", "-v", "error", "-y")
            subprocess.run((make + listOf("-f", "lavfi", "-i", "color=c=orange:s=120x90", "-frames:v", "1", str(cover))), check = true)
            val words = SAID.flatMap { (k, v) -> listOf("-metadata", "${s(k)}=${s(v)}") }
            for ((name, how) in KINDS) {
                val picture = if (name in WITH_PICTURE) listOf("-i", str(cover), "-map", "0:a", "-map", "1:v", "-c:v", "copy", "-disposition:v", "attached_pic") else listOf<String>()
                subprocess.run((make + listOf("-f", "lavfi", "-i", "sine=duration=3.7:sample_rate=44100") + picture + words + how + listOf(str(dir / name))), check = true)
            }
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            tmp.cleanup()
        }
    }

    @Test fun test_the_same_words_the_same_picture() {
        patch(media, "AAC", setOf("aac", "alac")) {  // what ffprobe says of each, also of one that is left out
            for (name in KINDS.keys) {
                subTest(name) {
                    val wanted = tags.parseProbe(media.about(dir / name)!!)  // what ffprobe says of each, also of one that is left out
                    val (said, picture) = tagread.read(dir / name)
                    val got = tags.parseProbe(said)
                    assertAlmostEqual(got.pop("duration") as Double, wanted.pop("duration") as Double, delta = 0.06)
                    assertEqual(got, wanted)
                    assertEqual(picture, if (name in WITH_PICTURE) cover.readBytes() else b(""))
                    assertEqual(tagread.read(dir / name, picture = false), Pair(said, b("")))
                }
            }
        }
    }

    /** A file made by hand: as ffprobe reads it, and `said` is so. */
    fun alike(name: String, content: ByteArray, vararg said: Pair<String, Any?>) {
        val f = dir / name
        f.writeBytes(content)
        val got = tags.parseProbe(tagread.read(f).first); val wanted = tags.parseProbe(media.about(f)!!)
        subTest("said" to said, msg = name) {
            assertAlmostEqual(got.pop("duration") as Double, wanted.pop("duration") as Double, delta = 0.06)
            assertEqual(got, wanted)
            assertEqual(said.associate { (k, _) -> k to got[k] }, said.toMap())
        }
    }

    fun made(vararg how: String): ByteArray {
        val out = dir / "made"
        val make = mutableListOf(config.FFMPEG, "-nostdin", "-v", "error", "-y", "-f", "lavfi", "-i", "sine=duration=2:sample_rate=44100")
        subprocess.run((make + how + listOf(str(out))), check = true)
        return out.readBytes()
    }

    @Test fun test_tags_of_every_age() {
        val sound = made("-b:a", "128k", "-id3v2_version", "0", "-f", "mp3")

        fun tag(kind: Int, vararg frames: Any, flags: Int = 0, plain: Boolean = false): ByteArray {
            var b = b("")
            for (frame in frames) {
                val parts = items(frame)
                val name = parts[0] as ByteArray; val text = parts[1] as ByteArray; val more = parts.drop(2)
                val size = if (kind == 4 && !plain) _seven(len(text)) else _be(len(text), if (kind == 2) 3 else 4)
                b += name + size + (if (kind == 2) b("") else _bytes((listOf<Any?>(0) + (more or { listOf(0) })))) + text
            }
            return b("ID3") + _bytes(listOf(kind, 0, flags)) + _seven(len(b)) + b
        }

        alike(
            "22.mp3",
            tag(2, Pair(b("TT2"), b("\u0000One")), Pair(b("TP1"), b("\u0000Mara")), Pair(b("TRK"), b("\u0000") + b("3/9")), Pair(b("TCO"), b("\u0000(17)"))) + sound, "title" to
            "One", "track_no" to
            3, "genre" to
            "Rock",
        )
        alike("utf16.mp3", tag(3, Pair(b("TIT2"), b("\u0001") + _utf16("Ágætis")), Pair(b("TYER"), b("\u0000") + b("2001"))) + sound, "title" to "Ágætis", "year" to 2001)
        alike("group.mp3", tag(4, Triple(b("TIT2"), b("\u0000\u0000\u0000\u0004\u0003One"), 1), Pair(b("TPE1"), b("\u0003Mara"))) + sound, "title" to "One", "artist" to "Mara")
        val words = _utf16("ÿ".repeat(3))
        alike("apart.mp3", tag(4, Pair(b("TIT2"), b("\u0001") + words.replace(b("\u00ff"), b("\u00ff\u0000"))), flags = 0x80) + sound)
        alike("itunes.mp3", tag(4, Pair(b("TIT2"), b("\u0003") + b("t") * 200), Pair(b("TALB"), b("\u0003Two rooms")), plain = true) + sound, "album" to "Two rooms")
        alike("own.mp3", tag(3, Pair(b("TXXX"), b("\u0000ALBUM ARTIST\u0000Various"))) + sound, "album_artist" to "Various")
        alike("released.mp3", tag(4, Pair(b("TDRL"), b("\u0000") + b("2001"))) + sound)
        val old = b("TAG") + b("One").ljust(30, b("\u0000")) + b("Mara").ljust(30, b("\u0000")) + b("Two rooms").ljust(30, b("\u0000")) + b("1999") + ByteArray(29) + b("\u0007") + _bytes(listOf(131))
        alike("both.mp3", tag(3, Pair(b("PRIV"), b("x\u0000y"))) + sound + old, "title" to "One", "year" to 1999, "track_no" to 7, "genre" to "Indie")
        val late = tagread.read(_file("late.mp3", tag(3, Pair(b("TIT2"), b("\u0000One"))) + ByteArray(500_000) + sound)).first.dict("format")
        assertAlmostEqual(late.num("duration"), 2, delta = 0.06, msg = "room left behind the tag: ffprobe counts it as sound")
        assertEqual(late["tags"], dictOf("title" to "One"))
        val genres = (0 until 192).filter { n -> n != 133 }
        for (n in genres.filterIndexed { i, _ -> i % 9 == 0 } + genres.cut(-3)) {
            alike("genre.mp3", tag(3, Pair(b("TCON"), b("\u0000($n)"))) + sound)
        }
        assertEqual(tags.parseProbe(tagread.read(dir / "genre.mp3").first)["genre"], "Psybient")
    }

    @Test fun test_the_less_usual() {
        val twice = made("-metadata", "artist=A", "-metadata", "genre=Jazz", "-f", "flac")
        alike("twice.flac", twice.replace(b("genre=Jazz"), b("artist=Bcd")), "artist" to "A;Bcd")
        alike("sowt.aiff", made("-c:a", "pcm_s16le", "-f", "aiff"), "codec" to "pcm_s16le")
        alike("float.aif", made("-c:a", "pcm_f32be", "-f", "aiff"), "codec" to "pcm_f32be")
        alike("long.wav", made("-rf64", "always", "-f", "wav"), "codec" to "pcm_s16le")
        alike("many.wav", made("-c:a", "pcm_s24le", "-ac", "6", "-f", "wav"), "bits" to 24, "channels" to 6)
        alike("float.wav", made("-c:a", "pcm_f32le", "-ac", "6", "-f", "wav"), "codec" to "pcm_f32le")
        assertEqual(tagread.read(_file("mp3.m4a", made("-c:a", "libmp3lame", "-f", "mp4"))).first.list<Any?>("streams")[0]["codec_name"], "mp3 in mp4")
        assertEqual(tagread.read(_file("ac3.m4a", made("-c:a", "ac3", "-f", "mp4"))).first.list<Any?>("streams")[0]["codec_name"], "ac-3")
        assertRaises<tagread.No> {
            tagread.read(_file("alaw.wav", made("-c:a", "pcm_alaw", "-f", "wav")))
        }
        val whole = made("-f", "wav")
        val at = whole.index(b("data")) + 4
        val said = tagread.read(_file("cut.wav", whole.cut(0, at) + ByteArray(4) + whole.cut(at + 4))).first
        assertEqual(Pair(said.dict("format")["duration"], said.dict("format")["guessed"]), Pair(0, true), "never finished: the decoder is asked")
    }

    fun _file(name: String, content: ByteArray): Path {
        (dir / name).writeBytes(content)
        return dir / name
    }

    /** Changed by chance, but the same each time: read, or No, and never long. */
    @Test fun test_broken_ones_end_in_nothing() {
        val by = random.Random(1); val broken = dir / "broken"
        for (name in KINDS.keys) {
            val whole = (dir / name).readBytes().cut(0, 60_000)
            for (_ in 0 until 120) {
                val b = whole.cut(0, by.choice(listOf(len(whole), by.randrange(12, 5000)))).copyOf()
                for (_i in 0 until by.randrange(1, 12)) {
                    b[by.randrange(minOf(len(b), 3000))] = by.choice(listOf(0, 255, 127, by.randrange(256))).toByte()
                }
                broken.writeBytes(b)
                val began = time.monotonic()
                try {
                    tags.parseProbe(tagread.read(broken).first)
                } catch (e: tagread.No) {
                    // nothing
                }
                assertLess(time.monotonic() - began, 2, name)
            }
        }
    }
}


fun _box(name: ByteArray, vararg parts: ByteArray): ByteArray {
    val inside = b("").join(parts.asList())
    return _be(8 + len(inside)) + name + inside
}


fun _frame(head: ByteArray = b("\u00ff\u00fb\u0090\u0000"), size: Int = 417): ByteArray {
    return head + ByteArray(size - len(head))
}


fun _tag(kind: Int, body: ByteArray, flags: Int = 0): ByteArray {
    return b("ID3") + _bytes(listOf(kind, 0, flags)) + _seven(len(body)) + body
}


/** A frame of an ID3v2.4 tag. */
fun _said(name: ByteArray, value: ByteArray, flags: Int = 0): ByteArray {
    return name + _seven(len(value)) + _bytes(listOf(0, flags)) + value
}


fun _comm(rate: Int = 44100, frames: Int = 44100, exponent: Int = 16383 + 15, size: Int = 18, kind: ByteArray = b("")): ByteArray {
    val inside = b("\u0000\u0002") + _be(frames) + b("\u0000\u0010") + _be(exponent, 2) + _be(rate.toLong() shl 48, 8) + kind
    return b("COMM") + _be(size) + inside
}


/** Files made byte by byte, for what no program here writes: no ffmpeg needed. */
class ByHand : TestCase() {
    lateinit var file: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        file = Path(tmp.name) / "a"
    }

    fun read(content: ByteArray, picture: Boolean = true): List<Any?> {
        file.writeBytes(content)
        val (said, cover) = tagread.read(file, picture)
        return listOf(said.list<Dict>("streams")[0], said["format"], cover, len(said["streams"]) == 2)
    }

    fun tags(content: ByteArray): Dict {
        return read(content)[1]["tags"] as Dict
    }

    @Test fun test_no_more_is_taken_than_was_asked_for_or_is_there() {
        file.writeBytes(ByteArray(100))
        with_(file.open("rb")) { opened ->
            val f = tagread._File(opened)
            assertEqual(len(f.take(10, 10)), 10)
            for ((n, most) in listOf(Pair(-1, 10), Pair(11, 10), Pair(101, 1000))) {
                assertRaisesRegex<tagread.No>("too large") {
                    f.take(n.toLong(), most)
                }
            }
        }
    }

    @Test fun test_a_size_written_the_old_way_is_seen_by_what_follows_it() {
        fun size(said: Int, after: ByteArray): Long {
            return tagread._size(b("TIT2") + _be(said) + ByteArray(2) + after, 0)
        }

        assertEqual(size(200, ByteArray(200)), 200, "too high a byte for the new way")
        assertEqual(size(256, b("x") * 256), 256, "the old way reaches the end")
        assertEqual(size(256, ByteArray(128) + b("TALB") + ByteArray(200)), 128, "the new way reaches a frame")
        assertEqual(size(256, ByteArray(128) + b("\u0000") + ByteArray(200)), 128, "or empty room")
        assertEqual(size(256, b("x") * 128), 128, "or the end")
        assertEqual(size(256, b("x") * 300), 128, "neither fits: as it should be written")
    }

    @Test fun test_the_parts_of_an_id3_tag_that_change_where_the_words_are() {
        val sound = _frame() * 3
        val one = _said(b("TIT2"), b("\u0000One"))
        assertEqual(tags(_tag(4, _seven(6) + ByteArray(2) + one, 0x40) + sound), dictOf("title" to "One"), "a longer head in 2.4")
        assertEqual(tags(_tag(3, _be(6) + ByteArray(6) + b("TIT2") + _be(4) + ByteArray(2) + b("\u0000One"), 0x40) + sound), dictOf("title" to "One"), "in 2.3")
        assertEqual(tags(_tag(2, b("TT2\u0000\u0000\u0004\u0000One"), 0x40) + sound), dictOf("title" to "One"), "2.2 has none")
        assertEqual(tags(_tag(4, b("ab"), 0x40) + sound), dictOf())
        val parted = _said(b("TIT2"), b("\u0000\u00ff\u0000\u00e9"), 0x02)
        assertEqual(tags(_tag(4, parted) + sound), dictOf("title" to "ÿé"), "zeros put in one frame only")
        assertEqual(tags(_tag(4, _said(b("TIT2"), b("\u0000\u00ff\u0000\u00e9"))) + sound), dictOf("title" to "ÿ"), "none were put in")
    }

    @Test fun test_the_picture_inside_an_id3_tag() {
        val sound = _frame() * 3

        fun cover(body: ByteArray, kind: Int = 4): ByteArray {
            return read(_tag(kind, body) + sound)[2] as ByteArray
        }

        assertEqual(cover(_said(b("APIC"), b("\u0000image/png\u0000\u0003words\u0000PICTURE"))), b("PICTURE"))
        assertEqual(cover(_said(b("APIC"), b("\u0001image/png\u0000\u0003") + _utf16("ab") + b("\u0000\u0000PICTURE"))), b("PICTURE"))
        assertEqual(cover(b("PIC\u0000\u0000\u000e\u0000JPG\u0003words\u0000JPG"), 2), b("JPG"))
        assertEqual(cover(_said(b("APIC"), b("\u0000no end to the kind of picture"))), b(""))
        assertEqual(cover(_said(b("APIC"), b("\u0000a/b\u0000\u0003no end to its words"))), b(""))
        assertEqual(cover(_said(b("APIC"), b("\u0000a/b\u0000\u0003\u0000FRONT")) + _said(b("APIC"), b("\u0000a/b\u0000\u0004\u0000BACK"))), b("FRONT"), "the first one")
        assertEqual(cover(_said(b("APIC"), b("\u0000a/b\u0000\u0003\u0000FRONT"), 0x04)), b(""), "one that is locked away")
    }

    @Test fun test_words_of_their_own_and_numbered_genres() {
        val sound = _frame() * 3

        fun tags(name: ByteArray, value: ByteArray): Dict {
            return this.tags(_tag(4, _said(name, value)) + sound)
        }

        assertEqual(tags(b("TXXX"), b("\u0000album artist")), dictOf(), "a name and no value")
        assertEqual(tags(b("TXXX"), b("\u0000mood\u0000calm")), dictOf())
        assertEqual(tags(b("TCON"), b("\u0000(17)Own")), dictOf("genre" to "Own"))
        assertEqual(tags(b("TCON"), b("\u000017")), dictOf("genre" to "Rock"))
        assertEqual(tags(b("TCON"), b("\u0000(999)")), dictOf("genre" to "(999)"))
        assertEqual(tags(b("TCON"), b("\u000017th century")), dictOf("genre" to "17th century"))
    }

    fun flac(vararg pieces: Pair<Int, ByteArray>, rate: Int = 44100, picture: Boolean = true): List<Any?> {
        val about = ByteArray(10) + (rate.toLong() shl 44 or (1L shl 41) or (15L shl 36) or rate.toLong()).toBytes(8) + ByteArray(16)
        val pieces = listOf(Pair(0, about)) + pieces
        val body = b("").join(pieces.withIndex().map { (n, x_) -> val (kind, b) = x_; _bytes(listOf(kind or (if (n == len(pieces) - 1) 128 else 0))) + _be(len(b), 3) + b })
        return read(b("fLaC") + body, picture)
    }

    @Test fun test_the_words_and_pictures_of_a_flac() {
        fun words(vararg said: ByteArray): ByteArray {
            return ByteArray(4) + said.size.toBytes(4, "little") + b("").join(said.map { w -> len(w).toBytes(4, "little") + w })
        }

        assertEqual(flac(Pair(4, words(b("TITLE=One"), b("noequals"), b("GENRE="), b("ARTIST=A"))))[1]["tags"], dictOf("title" to "One", "artist" to "A"))
        assertEqual(flac(Pair(4, words(b("TITLE=One")).cut(0, -13) + 9.toBytes(4, "little") + b("TITLE=One")))[1]["tags"], dictOf("title" to "One"))
        patch(tagread, "TEXT", 12) {
            assertEqual(flac(Pair(4, words(b("ARTIST=123456"), b("ARTIST=123456"), b("ARTIST=more"), b("ARTIST=last"))))[1]["tags"]["artist"], "12345;12345;more")
        }

        fun picture(data: ByteArray): ByteArray {
            return _be(3) + _be(0) + _be(0) + ByteArray(16) + _be(len(data)) + data
        }

        assertEqual(flac(Pair(6, picture(b("FRONT"))), Pair(6, picture(b("BACK"))))[2], b("FRONT"))
        assertTrue(flac(Pair(6, ByteArray(40)), Pair(6, ByteArray(2)), picture = false)[3], "one of the two is there")
        assertFalse(flac(Pair(6, ByteArray(32)), picture = false)[3], "words and no picture")
        assertTrue(flac(Pair(6, ByteArray(33)), picture = false)[3])
        val (stream, said, _, _) = flac(rate = 1)
        assertEqual(Pair(stream["duration"], said["guessed"]), Pair(1, false))
        assertRaisesRegex<tagread.No>("no sound") {
            flac(rate = 0)
        }
    }

    fun mp3(content: ByteArray): List<Any?> {
        val (stream, said, _, _) = read(content)
        return listOf(stream["sample_rate"], stream["channels"], said["duration"], said["guessed"])
    }

    @Test fun test_the_count_of_pieces_of_an_mp3_is_found_in_each_layout() {
        data class Case(val head: ByteArray, val size: Int, val rate: Int, val channels: Int, val at: Int, val each: Int)
        for ((head, size, rate, channels, at, each) in listOf(
            Case(b("\u00ff\u00fb\u0090\u0000"), 417, 44100, 2, 36, 1152),
            Case(b("\u00ff\u00fb\u0090\u00c0"), 417, 44100, 1, 21, 1152),
            Case(b("\u00ff\u00f3\u0080\u0000"), 208, 22050, 2, 21, 576),
            Case(b("\u00ff\u00f3\u0080\u00c0"), 208, 22050, 1, 13, 576),
        )) {
            val first = (_frame(head, size))
            first.put(at, b("Xing") + _be(1) + _be(100))
            val got = mp3(first + _frame(head, size) * 2)
            assertEqual(got, listOf(rate, channels, truediv(100 * each, rate), false), head)
        }
    }

    @Test fun test_the_silence_at_both_ends_is_taken_off_after_all_that_may_come_before_it() {
        var first = b("")
        for ((flags, before) in listOf(Pair(1, 0), Pair(1 or 2, 4), Pair(1 or 4, 100), Pair(1 or 8, 4))) {
            first = (_frame())
            val words = b("Info") + _be(flags) + _be(100) + ByteArray(before) + b("LAME") + ByteArray(17) + _be(576 shl 12 or 1000, 3)
            first.put(36, words)
            assertAlmostEqual(mp3(first + _frame() * 2)[2] as Double, truediv(115200 - 1576, 44100), msg = flags)
        }
        first.put(36 + 16, b("????"))
        assertAlmostEqual(mp3(first + _frame() * 2)[2] as Double, truediv(115200, 44100), msg = "no program says what to take off")
    }

    @Test fun test_an_mp3_with_no_count_or_the_other_kind_of_count() {
        val first = (_frame())
        first.put(36, b("VBRI"))
        first.put(50, _be(100))
        assertEqual(mp3(first + _frame() * 2).cut(2), Pair(truediv(115200, 44100), false))
        first.put(36, b("Xing") + ByteArray(4))
        assertEqual(mp3(first + _frame() * 2).cut(2), Pair(truediv(3 * 417, 16000), true), "a count that is not there")
    }

    @Test fun test_bytes_that_only_look_like_the_start_of_an_mp3_are_passed_over() {
        val mono = b("\u00ff\u00fb\u0090\u00c0")
        val false_ = b("\u00ff\u00fb\u0090\u0000") + ByteArray(100)
        assertEqual(mp3(false_ + _frame(mono) * 3)[1], 1, "nothing follows where its end would be")
        val other = false_ + ByteArray(313) + b("\u00ff\u00f3") + ByteArray(100)
        assertEqual(mp3(other + _frame(mono) * 3)[1], 1, "a piece of another kind follows")
        assertEqual(mp3(ByteArray(100_000) + _frame(mono) * 3)[1], 1, "much empty room first")
    }

    fun m4a(before: ByteArray = b(""), entry: ByteArray = b("mp4a"), rate: Int = 44100, mdhd: ByteArray = b(""), extra: ByteArray = b(""), ilst: List<Pair<ByteArray, ByteArray>> = listOf(), other: ByteArray = b("")): List<Any?> {
        val esds = _box(b("esds"), ByteArray(4), b("\u0003\u0080\u0019\u0000\u0000\u0000\u0004\u0011"), b("i"))
        val described = ByteArray(16) + b("\u0000\u0002\u0000\u0010") + ByteArray(4) + _be(rate, 2) + ByteArray(2) + (if (extra.isNotEmpty()) extra else esds)
        val mdhd = if (mdhd.isNotEmpty()) mdhd else ByteArray(12) + _be(1000) + _be(2000)
        val sound = _box(
            b("trak"),
            _box(b("mdia"), _box(b("mdhd"), mdhd), _box(b("hdlr"), ByteArray(8), b("soun")), _box(b("minf"), _box(b("stbl"), _box(b("stsd"), ByteArray(8), _box(entry, described))))),
        )
        val atoms = _box(b("udta"), _box(b("meta"), ByteArray(4), _box(b("free")), _box(b("ilst"), *ilst.map { (n, v) -> _box(n, _box(b("data"), ByteArray(8), v)) }.toTypedArray())))
        return read(_box(b("ftyp"), b("M4A ")) + before + _box(b("moov"), other, sound, atoms))
    }

    @Test fun test_what_an_m4a_says_of_its_sound() {
        val (stream, said, _, _) = m4a()
        assertEqual(listOf(stream["codec_name"], stream["channels"], stream["sample_rate"], said["duration"]), listOf("mp3 in mp4", 2, 44100, 2.0))
        assertEqual(m4a(rate = 0)[0]["sample_rate"], 1000, "the rate of its clock")
        val long = b("\u0001") + ByteArray(19) + _be(1000) + _be(3000, 8)
        assertEqual(m4a(mdhd = long)[1]["duration"], 3.0)
        assertEqual(m4a(extra = _box(b("esds"), ByteArray(8)))[0]["codec_name"], "aac", "a description of another shape")
        val alac = m4a(entry = b("alac"), extra = ByteArray(1))[0]
        assertEqual(Pair(alac["codec_name"], "bits_per_raw_sample" in alac), Pair("alac", false))
        assertEqual(m4a(other = _box(b("trak"), _box(b("mdia"), _box(b("hdlr"), ByteArray(8), b("vide")))))[0]["channels"], 2, "the picture's track is not it")
    }

    @Test fun test_an_m4a_is_looked_through_up_to_its_table_and_no_further_than_it_makes_sense() {
        assertEqual(m4a(before = _box(b("mdat"), ByteArray(40)))[0]["channels"], 2)
        assertEqual(read(file.readBytes() + _box(b("moov")) + ByteArray(16))[0]["channels"], 2, "the first table")
        for (bad in listOf(_be(0) + b("mdat"), _be(1) + b("mdat") + _be(4, 8))) {
            assertRaisesRegex<tagread.No>("no sound") {
                m4a(before = bad)
            }
        }
        assertRaisesRegex<tagread.No>("no sound") {
            read(_box(b("ftyp"), b("M4A ")) + _box(b("moov"), _be(4) + b("trak")))
        }
        assertRaisesRegex<tagread.No>("no sound") {
            read(_box(b("ftyp"), b("M4A ")) + _box(b("mdat"), ByteArray(40)))
        }
    }

    @Test fun test_the_numbers_and_the_picture_of_an_m4a() {
        var (_, said, cover, has) = m4a(ilst = listOf(Pair(b("trkn"), b("\u0000\u0000\u0000\u0003\u0000\u0009")), Pair(b("disk"), b("\u0000\u0000\u0000\u0002")), Pair(b("gnre"), b("\u0000\u0012")), Pair(b("covr"), b("JPG")), Pair(b("\u00a9too"), b("x"))))
        assertEqual(Triple(said["tags"], cover, has), Triple(dictOf("track" to "3", "disc" to "2", "genre" to "Rock"), b("JPG"), true))
        val (_, said_, cover_, has_) = m4a(ilst = listOf(Pair(b("trkn"), b("\u0000\u0000\u0000")), Pair(b("disk"), b("")), Pair(b("gnre"), b("\u0012")), Pair(b("covr"), b("")))); said = said_; cover = cover_; has = has_
        assertEqual(Triple(said["tags"], cover, has), Triple(dictOf(), b(""), false))
    }

    fun wav(vararg pieces: ByteArray): List<Any?> {
        return read(b("RIFF") + ByteArray(4) + b("WAVE") + b("").join(pieces.asList()))
    }

    fun fmt(kind: Int = 1, bits: Int = 16, more: ByteArray = b(""), size: Int = 16): ByteArray {
        val inside = struct.pack("<HHIIHH", kind, 2, 44100, 176400, 4, bits) + more
        return b("fmt ") + size.toBytes(4, "little") + inside
    }

    @Test fun test_the_kinds_of_wav() {
        val data = b("data") + 176400.toBytes(4, "little") + ByteArray(176400)
        val stream = wav(fmt(bits = 8), data)[0]
        assertEqual(Pair(stream["codec_name"], stream["duration"]), Pair("pcm_u8le", 1.0))
        val extended = fmt(0xFFFE, more = ByteArray(8) + b("\u0003\u0000"), size = 26)
        assertEqual(wav(extended, data)[0]["codec_name"], "pcm_f16le")
        assertRaisesRegex<tagread.No>("another way") {
            wav(fmt(0xFFFE, more = b("\u0000\u0000")), b("data") + ByteArray(4))
        }
        assertRaisesRegex<tagread.No>("no sound") {
            wav(b("fmt \u0004\u0000\u0000\u0000") + ByteArray(4))
        }
    }

    @Test fun test_a_length_that_does_not_fit_in_a_wav_is_read_beside_it_if_it_is_there() {
        val huge = b("data\u00ff\u00ff\u00ff\u00ff") + ByteArray(352800)
        val long = b("ds64") + 16.toBytes(4, "little") + ByteArray(8) + 176400.toBytes(8, "little")
        assertEqual(wav(long, fmt(), huge)[0]["duration"], 1.0)
        val none = b("ds64") + 8.toBytes(4, "little") + ByteArray(8)
        assertEqual(wav(none, fmt(), huge)[0]["duration"], 2.0, "what is there")
    }

    @Test fun test_the_words_after_the_sound_of_a_wav() {
        fun info(vararg said: Pair<ByteArray, ByteArray>): ByteArray {
            val inside = b("INFO") + b("").join(said.map { (n, v) -> n + len(v).toBytes(4, "little") + v + ByteArray(len(v) and 1) })
            return b("LIST") + len(inside).toBytes(4, "little") + inside
        }

        val data = b("data") + 4.toBytes(4, "little") + ByteArray(4)
        val words = info(Pair(b("INAM"), b("One\u0000")), Pair(b("IART"), "Åsa".encode("latin-1")), Pair(b("ICMT"), b("no")))
        assertEqual(wav(fmt(), data, words)[1]["tags"], dictOf("title" to "One", "artist" to "Åsa"))
        val other = b("LIST") + 8.toBytes(4, "little") + b("adtlINAM")
        val empty = b("LIST") + 4.toBytes(4, "little") + b("INFO")
        val name = b("NAME") + 4.toBytes(4, "little") + b("Two\u0000")
        val tiny = b("id3 ") + 10.toBytes(4, "little") + _tag(3, b(""))
        assertEqual(wav(fmt(), data, other, empty, name, tiny)[1]["tags"], dictOf())
        val one = _tag(3, b("TIT2") + _be(4) + ByteArray(2) + b("\u0000Six"))
        val inside = b("ID3 ") + len(one).toBytes(4, "little") + one
        assertEqual(wav(fmt(), data, inside)[1]["tags"], dictOf("title" to "Six"))
        patch(tagread, "MOST", 20) {
            val longer = _tag(3, b("TIT2") + _be(12) + ByteArray(2) + b("\u0000Six and more"))
            assertEqual(wav(fmt(), data, b("ID3 ") + len(longer).toBytes(4, "little") + longer)[1]["tags"], dictOf())
            assertEqual(wav(fmt(), data, info(Pair(b("INAM"), b("a title that is long"))))[1]["tags"], dictOf())
        }
    }

    fun aiff(vararg pieces: ByteArray, kind: ByteArray = b("AIFF")): List<Any?> {
        return read(b("FORM") + ByteArray(4) + kind + b("").join(pieces.asList()))
    }

    @Test fun test_the_rate_of_an_aiff_must_be_one() {
        val stream = aiff(_comm(), b("NAME") + _be(4) + b("One\u0000"), b("ANNO") + _be(2) + b("no"))
        assertEqual(Triple(stream[0]["sample_rate"], stream[0]["duration"], stream[1]["tags"]), Triple(44100, 1.0, dictOf("title" to "One")))
        assertEqual(aiff(_comm(), b("AUTH") + _be(4) + b("Mara"))[1]["tags"], dictOf("artist" to "Mara"))
        for (exponent in listOf(16382, 16383 + 32)) {
            assertRaisesRegex<tagread.No>("no sound") {
                aiff(_comm(exponent = exponent))
            }
        }
        assertRaisesRegex<tagread.No>("no sound") {
            aiff(b("COMM") + _be(10) + ByteArray(10))
        }
        assertRaisesRegex<tagread.No>("another way") {
            aiff(_comm(size = 22, kind = b("ima4")), kind = b("AIFC"))
        }
    }

    @Test fun test_the_old_tag_at_the_end_of_an_mp3() {
        fun old(title: ByteArray = b("One"), mark: ByteArray = b("\u0000"), track: Int = 7, genre: Int = 17): Dict {
            val t = b("TAG") + title.ljust(30, b("\u0000")) + ByteArray(60) + ByteArray(4) + ByteArray(28) + mark + _bytes(listOf(track, genre))
            return tags(_frame() * 3 + t)
        }

        assertEqual(old(), dictOf("title" to "One", "track" to "7", "genre" to "Rock"))
        assertEqual(old(b(""), b("x"), genre = 255), dictOf(), "the comment reaches into where the number is")
        assertEqual(old(track = 0, genre = 255), dictOf("title" to "One"))
        val t = b("TAG") + b("Old").ljust(125, b("\u0000"))
        assertEqual(tags(_tag(3, b("TIT2") + _be(4) + ByteArray(2) + b("\u0000New")) + _frame() * 3 + t), dictOf("title" to "New"), "it counts only alone")
    }

    @Test fun test_what_is_read_must_be_sound() {
        for (about in listOf(dictOf("sample_rate" to 44100, "channels" to 0), dictOf("sample_rate" to 0, "channels" to 2))) {
            patch(tagread, "_mp3", returnValue = about) { assertRaisesRegex<tagread.No>("no sound") {
                read(ByteArray(100))
            } }
        }
        patch(tagread, "_mp3", returnValue = dictOf("sample_rate" to 1, "channels" to 1, "duration" to -1)) {
            assertEqual(read(ByteArray(100))[1]["duration"], 0)
        }
    }

    @Test fun test_a_last_frame_with_nothing_behind_it_counts_and_empty_room_is_not_searched_without_end() {
        assertEqual(mp3(_frame()).cut(0, 2), Pair(44100, 2))
        patch(tagread, "MOST", 100) { assertRaisesRegex<tagread.No>("no MP3") {
            read(ByteArray(300_000) + _frame() * 3)
        } }
    }
}


/** To the sizes, the pieces and the time. */
class AnEnd : TestCase() {
    lateinit var file: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        file = Path(tmp.name) / "a"
    }

    fun no(vararg pieces: ByteArray, long: Int = 0): String {
        with_(file.open("wb")) { f ->
            f.write(b("").join(pieces.asList()))
            if (long != 0) {
                f.truncate(long.toLong())  // a file with a hole: long, and no place taken
            }
        }
        val began = time.monotonic()
        val e = assertRaises<tagread.No> {
            tagread.read(file)
        }
        assertLess(time.monotonic() - began, tagread.SECONDS + 1)
        return str(e)
    }

    @Test fun test_sizes_that_are_only_said() {
        for ((name, b) in mapOf(
            "flac" to b("fLaC") + b("\u0004\u00ff\u00ff\u00ff") + b("x") * 100,
            "a tag" to b("ID3\u0003\u0000\u0000\u007f\u007f\u007f\u007f") + b("x") * 100,
            "m4a" to _be(24) + b("ftypM4A ") + ByteArray(12) + _be(0x7FFFFFF0) + b("moov") + ByteArray(100),
            "m4a, a long size" to _be(24) + b("ftypM4A ") + ByteArray(12) + _be(1) + b("moov") + _be(1L shl 62, 8) + ByteArray(100),
            "wav" to b("RIFF\u0000\u0000\u0000\u0000WAVE") + b("LIST\u00ff\u00ff\u00ff\u007fINFO"),
        )) {
            subTest(name) {
                no(b)
            }
        }
    }

    @Test fun test_nothing_large_is_taken() {
        val taken = mutableListOf<Int>()
        val real = original(tagread._File::class, "some")
        patch(tagread._File::class, "some", { f: tagread._File, n: Int -> taken.add(n); real(f, n) }) {
            assertEqual(no(_be(24) + b("ftypM4A ") + ByteArray(12) + _be(tagread.INDEX + 100) + b("moov"), long = 2 * tagread.INDEX), "too large")
            assertEqual(
                no(b("fLaC"), *(if (tagread.MOST < (1 shl 24)) arrayOf(b("\u0004") + _be(tagread.MOST - 1, 3)) else arrayOf(b("\u0004\u00ff\u00ff\u00ff"))), long = 10_000), "too large"
            )
        }
        assertLess(taken.max(), 1000)
        patch(tagread, "ALL", 1000) {
            assertEqual(no(b("fLaC") + (b("\u0004") + _be(600, 3) + ByteArray(600)) * 3), "too large")
        }
    }

    @Test fun test_a_large_picture_is_jumped_over() {
        val taken = mutableListOf<Int>()
        val real = original(tagread._File::class, "some")
        val about = ByteArray(10) + (44100L shl 44 or (1L shl 41) or (15L shl 36) or 44100L).toBytes(8) + ByteArray(16)
        file.writeBytes(b("fLaC\u0000") + _be(len(about), 3) + about + b("\u0086") + _be(3_000_000, 3) + ByteArray(3_000_000))
        var said: Dict = dictOf()
        patch(tagread._File::class, "some", { f: tagread._File, n: Int -> taken.add(n); real(f, n) }) {
            val (said_, _) = tagread.read(file, picture = false); said = said_
        }
        assertLess(taken.sum(), 1000)
        assertEqual(len(said["streams"]), 2, "and said to be there")
    }

    @Test fun test_a_gain_written_to_be_tried_over_and_over() {
        fun mp3(words: ByteArray): ByteArray {
            val frame = b("TXXX") + _be(len(words) + 1) + ByteArray(3) + words
            val tag = _bytes(listOf(21, 14, 7, 0).map { n -> len(frame) shr n and 127 })
            return b("ID3\u0003\u0000\u0000") + tag + frame + (b("\u00ff\u00fb\u0090\u0000") + ByteArray(413)) * 5
        }

        file.writeBytes(mp3(b("replaygain_album_gain") + b(".") * 99_000))
        val began = time.monotonic()
        assertEqual(tagread.read(file).first.dict("format")["tags"], dictOf())
        assertLess(time.monotonic() - began, 1)
        for (words in listOf(b("REPLAYGAIN_ALBUM_GAIN\u0000-6.54 dB"), b("replaygain_album_gain\u0000+3 dB"))) {
            file.writeBytes(mp3(words))
            assertIn("dB", tagread.read(file).first.dict("format")["tags"]["replaygain_album_gain"])
        }
    }

    @Test fun test_a_length_that_is_nonsense() {
        for ((samples, wanted) in listOf(Pair((1L shl 32) - 1, 0), Pair(90L, 90))) {  // one a second
            val comm = b("\u0000\u0002") + _be(samples) + b("\u0000\u0010") + b("?\u00ff\u0080") + ByteArray(7)
            file.writeBytes(b("FORM") + _be(100) + b("AIFF") + b("COMM") + _be(18) + comm)
            assertEqual(tagread.read(file).first.dict("format")["duration"], wanted)
        }
        patch(tagread, "_mp3", returnValue = dictOf("sample_rate" to 1, "channels" to 1, "duration" to 1e30)) {
            file.writeBytes(ByteArray(100))
            assertEqual(tagread.read(file).first.dict("format")["duration"], 0)
        }
    }

    @Test fun test_pieces_without_end() {
        assertEqual(no(b("fLaC"), long = 3_000_000), "it does not end")  // each piece is empty
        assertEqual(no(b("RIFF\u0000\u0000\u0000\u0000WAVE"), long = 3_000_000), "it does not end")
        assertEqual(no(_be(24) + b("ftypM4A ") + ByteArray(12) + (_be(8) + b("free")) * 60_000), "it does not end")
        assertEqual(no(_be(24) + b("ftypM4A ") + ByteArray(12) + _be(8 + 8 * 60_000) + b("moov") + (_be(8) + b("free")) * 60_000), "it does not end")
        assertEqual(no(b("ID3\u0003\u0000\u0000\u0000?\u007f\u007f") + (b("TXXX") + ByteArray(6)) * 60_000), "it does not end")
        patch(tagread, "SECONDS", 0.0) {
            assertEqual(no(b("fLaC") + ByteArray(100)), "it does not end")
        }
    }

    @Test fun test_what_is_no_file() {
        assertRaises<tagread.No> {
            tagread.read(file)
        }
        no(b(""))
        no(b("#EXTM3U\u000ahttps://files.example/a.mp3\u000a") * 20)
        no(ByteArray(500_000))
    }
}
