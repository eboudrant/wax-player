/** The one place that looks inside files of music and pictures (server/media.py): what it answers when it cannot, and that nobody else does it. */
package test_media

import base.*
import org.junit.Test
import server.*
import testing.*

val SERVER = Path(__file__).parent.parent / "kotlin/server/src/main/kotlin/server"  // the server's code, here in Kotlin
val TALK_WITH_IT = mutableSetOf("episodewave", "streamed", "smaller", "testsounds", "launch")  // they start a program themselves, each for a reason of its own


class Media : TestCase() {
    fun questions(): Any? {
        val f = Path("/nowhere/a.flac")
        return listOf(media.about(f), media.jpeg(f, 300), media.pixels(f, 8), media.outline(f, 5.0, 10), media.levels(f).toMutableList(), media.loudness(f))
    }

    @Test fun test_whatever_goes_wrong_there_is_nothing() {
        val nothing = listOf(null, null, b(""), listOf<Any?>(), listOf<Any?>(), null)
        patchMultiple(config, "FFMPEG" to "/nowhere/ffmpeg", "FFPROBE" to "/nowhere/ffprobe") {
            assertEqual(questions(), nothing)
            assertFalse(media.readsTags())
        }
        for (wrong in listOf(
            dictOf("side_effect" to subprocess.TimeoutExpired("ffmpeg", 1)),
            dictOf("return_value" to subprocess.CompletedProcess(listOf<Any?>(), 1, b("RMS_level=-3\u000aframe:0\u000a{}"), b("no"))),
            dictOf("return_value" to subprocess.CompletedProcess(listOf<Any?>(), 0, b("odd"), b("odd"))),
        )) {
            subTest(wrong.toString()) { mockPatcher(subprocess, "run", wrong.getOrDefault("return_value", NOT_GIVEN), wrong["side_effect"], null).using {
                assertEqual(questions(), nothing)
            } }
        }
        patchMultiple(config, "FFMPEG" to "/nowhere/ffmpeg") {
            assertEqual(Triple(waveform.compute(Path("a"), 5.0), meters.compute(Path("a"), 5.0), loudness.measureTrack(Path("a"))), Triple(null, null, null))
            assertEqual(covercolors.find("0".repeat(16)), "")
        }
    }

    @Test fun test_no_length_is_not_even_looked_at() {
        patch(subprocess, "run", sideEffect = AssertionError("a program was started")) {
            assertIsNone(waveform.compute(Path("a"), 0.0))
            assertIsNone(meters.compute(Path("a"), 0.0))
        }
    }

    /** Word for word: other words give other numbers, other pictures under another hash, or open what a stranger's file names. */
    @Test fun test_what_each_question_runs() {
        val jpeg = "-map 0:v:0 -frames:v 1 -vf scale=300:300:force_original_aspect_ratio=decrease -map_metadata -1 -q:v 3 -f mjpeg pipe:1"
        val shown = 
            "format=duration,format_name:format_tags:stream=codec_type,codec_name,sample_rate,bits_per_raw_sample,bits_per_sample,channels" +
            ":stream_disposition=attached_pic"
        val outline = 
            "aformat=channel_layouts=mono,aresample=8000,asetnsamples=n=40:p=0," +
            "astats=metadata=1:reset=1:measure_overall=RMS_level:measure_perchannel=none,ametadata=print:file=-"
        val levels = 
            "aformat=sample_rates=44100:channel_layouts=stereo,asetnsamples=n=2205:p=0," +
            "astats=metadata=1:reset=1:measure_overall=none:measure_perchannel=RMS_level+Peak_level,ametadata=print:file=-"
        val f = Path("/m/a b.flac")
        for ((ask, command, seconds, lowered) in listOf<Question>(
            Question({ media.about(f) }, "probe -v quiet -print_format json -show_entries $shown FILE", 60, false),
            Question({ media.jpeg(f, 300) }, "ffmpeg -v error -i FILE $jpeg", 60, false),
            Question({ media.jpeg(f, 300, "png_pipe", 99) }, "ffmpeg -v error -protocol_whitelist file -max_pixels 99 -f png_pipe -i FILE $jpeg", 60, false),
            Question({ media.pixels(f, 8) }, "ffmpeg -v error -i FILE -frames:v 1 -vf scale=8:8:flags=area -f rawvideo -pix_fmt rgb24 pipe:1", 20, false),
            Question({ media.outline(f, 5.0, 1000) }, "ffmpeg -v error -i FILE -af $outline -f null -", 300, false),
            Question({ media.levels(f) }, "/bin/nice -n 10 ffmpeg -nostdin -v error -i FILE -af $levels -f null -", 600, false),
            Question({ media.loudness(f) }, "ffmpeg -hide_banner -nostats -i FILE -map 0:a:0 -af ebur128=framelog=quiet -f null -", 900, os.name == "posix"),
        )) {
            subTest(command.cut(0, 40)) {
                patchMultiple(config, "FFMPEG" to "ffmpeg", "FFPROBE" to "probe") {
                    patch(shutil, "which", returnValue = "/bin/nice") {
                        patch(subprocess, "run", returnValue = subprocess.CompletedProcess(listOf<Any?>(), 1, b(""), b(""))) { run ->
                            ask()
                            val how = run.callArgs.kwargs
                            val words = run.callArgs.args[0]
                            assertEqual(words, command.split(" ").map { w -> if (w == "FILE") str(f) else w })
                            assertEqual(Pair(how["timeout"], truthy(how["preexecFn"])), Pair(seconds, lowered))
                        }
                    }
                }
            }
        }
    }

    @Test fun test_a_loudness_counts_whatever_ffmpeg_ends_with() {
        val said = b("Summary:\u000a\u000a  Integrated loudness:\u000a    I:         -14.2 LUFS\u000a")
        patch(subprocess, "run", returnValue = subprocess.CompletedProcess(listOf<Any?>(), 1, b(""), said)) {
            assertEqual(media.loudness(Path("a")), -14.2)
        }
    }

    @Test fun test_levels_as_ffmpeg_prints_them() {
        val said = mutableListOf("frame:0", "lavfi.astats.1.RMS_level=-20", "lavfi.astats.1.Peak_level=-1", "lavfi.astats.2.RMS_level=x", "lavfi.astats.2.Peak_level=-inf")
        assertEqual(media.levelsIn(said).toList(), listOf(listOf(-20.0, -math.inf, -1.0, -math.inf)))
        assertEqual(media.levelsIn(said.cut(0, 3)).toList(), listOf(listOf(-20.0, -20.0, -1.0, -1.0)), "one channel: both sides")
        assertEqual(media.levelsIn(listOf("lavfi.astats.1.RMS_level=-20")).toList(), listOf<Any?>())
    }

    @Test fun test_nothing_in_the_server_gives_a_decoder() {
        for (f in (listOf(SERVER.parent / "main.kt") + SERVER.rglob("*.kt"))) {  // main.kt is server.py here
            assertIsNone(re.search("""media\.by\(""", f.readText()), f.name)
        }
    }

    @Test fun test_nobody_else_does_it() {
        val starts = re.compile("""\bsubprocess\b|config\.(FFMPEG|FFPROBE)""")
        val found = SERVER.rglob("*.kt").toList().filter { f -> truthy(starts.search(f.readText())) }.map { f -> f.stem }.toMutableSet()
        assertEqual(found - TALK_WITH_IT, mutableSetOf("media", "start"), "start only asks whether it is there")
    }
}


/** What ffprobe and ffmpeg say, pretended. */
class ByPrograms : TestCase() {
    fun says(code: Int = 0, out: ByteArray = b(""), err: ByteArray = b(""), block: () -> Unit) {
        patch(subprocess, "run", returnValue = subprocess.CompletedProcess(listOf<Any?>(), code, out, err)) { block() }
    }

    @Test fun test_an_m4a_is_taken_only_with_a_sound_that_plays() {
        val f = Path("/nowhere/a.m4a")
        for ((codec, taken) in listOf(Pair("aac", true), Pair("alac", false))) {
            val said = dictOf("streams" to mutableListOf(dictOf("codec_type" to "video", "codec_name" to "mjpeg"), dictOf("codec_type" to "audio", "codec_name" to codec)))
            subTest(codec) { says(out = json.dumps(said).encode()) {
                assertEqual(media.about(f), if (taken) said else null)
                assertEqual(media.unplayed(f), if (taken) "" else "ALAC")
            } }
        }
        says(out = b("{}")) {
            assertIsNone(media.about(f))
        }
        says(out = b("")) {
            assertEqual(media.about(Path("/nowhere/a.flac")), dictOf())
        }
    }

    @Test fun test_pixels_of_another_number_are_none() {
        for ((code, out, want) in listOf(Triple(0, ByteArray(12), ByteArray(12)), Triple(0, ByteArray(11), b("")), Triple(1, ByteArray(12), b("")))) {
            says(code, out) {
                assertEqual(media.pixels(Path("a"), 2), want, Pair(code, len(out)))
            }
        }
    }

    @Test fun test_a_loudness_of_silence_is_none() {
        for ((said, want) in listOf(Pair(b("Integrated loudness:\u000a    I: -inf LUFS"), null), Pair(b("Integrated loudness:\u000a    I:  -9.5 LUFS"), -9.5), Pair(b(""), null))) {
            says(err = said) {
                assertEqual(media.loudness(Path("a")), want, said)
            }
        }
    }

    @Test fun test_the_programs_child_gets_a_lower_priority_if_it_may() {
        patch(os, "nice") { nice ->
            media._nice()
            nice.assertCalledOnceWith(10)
        }
        patch(os, "nice", sideEffect = OSError("not allowed")) {
            media._nice()
        }
    }

    @Test fun test_without_nice_the_command_runs_as_it_is() {
        patch(shutil, "which", returnValue = null) {
            assertEqual(media._behind(), listOf<Any?>())
        }
    }

    @Test fun test_levels_of_a_mono_file_are_the_same_on_both_sides() {
        val lines = mutableListOf("lavfi.astats.1.RMS_level=-1", "frame:0", "lavfi.astats.1.RMS_level=-3", "lavfi.astats.1.Peak_level=odd", "other", "frame:1")
        assertEqual(media.levelsIn(lines).toMutableList(), listOf(listOf(-3.0, -3.0, -math.inf, -math.inf), List(4) { -math.inf }))
        assertEqual(media.levelsIn(listOf<String>()).toMutableList(), listOf<Any?>())
    }
}


/** The decoder of another program, that tells what it was asked. */
class Pretend : media.Decoder {
    override val kinds = setOf("aac")

    var asked: MutableList<Any?> = mutableListOf<Any?>()

    override fun seconds(path: String): Any? {
        asked.add("seconds")
        return 9.5
    }

    override fun sound(path: String, seconds: Double, parts: Int): Any? {
        asked.add(listOf("sound", Path(path).name, seconds, parts))
        return media.Sound(
            List(parts.floorDiv(2)) { -20.0 } + List(parts.floorDiv(2)) { -14.0 }, List(int(seconds * media.FRAMES)) { listOf(-20.0, -21.0, -10.0, -11.0) }, -15.5)
    }

    override fun picture(data: ByteArray, size: Int, most: Int): ByteArray {
        asked.add(listOf("picture", data, size, most))
        return b("\u00ff\u00d8small")
    }

    override fun pixels(data: ByteArray, side: Int): ByteArray {
        asked.add(Pair("pixels", side))
        return ByteArray(side * side * 3)
    }
}


/** One of the questions, what it runs, for how long it may, and whether at a low priority. */
data class Question(val ask: () -> Any?, val command: String, val seconds: Int, val lowered: Boolean)


fun flac(seconds: Int = 10, picture: ByteArray = b("")): ByteArray {
    val about = ByteArray(10) + (44100L shl 44 or (1L shl 41) or (15L shl 36) or 44100L * seconds).toBytes(8) + ByteArray(16)
    val art = listOf(3, 0, 0, 1, 1, 24, 0, len(picture)).fold(ByteArray(0)) { all, x -> all + x.toBytes(4) } + picture
    return b("fLaC\u0000") + len(about).toBytes(3) + about + b("\u0086") + len(art).toBytes(3) + art
}


class ByAnother : TestCase() {
    lateinit var dir: Path
    lateinit var own: Pretend
    lateinit var song: Path
    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        dir = Path(tmp.name)
        own = Pretend()
        for ((name, value) in listOf(Pair("_own", null), Pair("_sounds", mutableMapOf<Any?, Any?>()))) {
            val p = patcher(media, camel(name), value)
            p.start()
            addCleanup { p.stop() }
        }
        val p = patcher(subprocess, "run", sideEffect = AssertionError("a program was started"))
        p.start()
        addCleanup { p.stop() }
        media.by(own)
        song = dir / "a.flac"
        song.writeBytes(flac(picture = b("\u0089PNGwhat a file holds")))
    }

    @Test fun test_once() {
        assertRaises<RuntimeError> {
            media.by(own)
        }
        assertTrue(media.readsTags())
    }

    @Test fun test_one_pass_for_all_three() {
        assertEqual(media.about(song)["format"]["duration"], 10)
        assertEqual(waveform.compute(song, 10.0)["points"], listOf(212) * 500 + listOf(255) * 500)
        val levels = meters.compute(song, 10.0)
        assertEqual(Pair(levels["frames"], base64.b64decode(levels["levels"] as String).cut(0, 4)), Pair(200, bytes(listOf(160, 156, 200, 196))))
        assertEqual(loudness.measureTrack(song), -15.5)
        assertEqual(own.asked, listOf(listOf("sound", "a.flac", 10.0, waveform.POINTS)))
        for (n in 0 until media.KEPT) {
            val other = dir / "$n.flac"
            other.writeBytes(flac())
            media.loudness(other)
        }
        media.loudness(song)
        assertEqual(len(own.asked), media.KEPT + 2, "few are remembered")
    }

    @Test fun test_little_is_kept() {
        patch(media, "KEPT_SECONDS", 25.0) {
            for (n in 0 until 3) {
                (dir / "$n.flac").writeBytes(flac())
                media.loudness(dir / "$n.flac")
            }
            assertEqual(len(media._sounds), 2)
        }
        patch(media, "KEPT_SECONDS", 5.0) {
            media.loudness(song)
            media.outline(song, 10.0, 1000)
            assertEqual(Pair(len(media._sounds), len(own.asked)), Pair(1, 4), "the last one stays, however long")
        }
        val kept = next(media._sounds.values.iterator())
        assertEqual(Pair(Double.SIZE_BYTES * kept.outline.size, Double.SIZE_BYTES * kept._levels.size), Pair(8000, 32 * 200))  // a DoubleArray: as array("d")
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun test_an_answer_of_another_shape_is_none() {
        val words = listOf("x") as List<Double>  // past the compiler, as a decoder could that is not made with care
        for (odd in listOf(media.Sound(words, listOf(), null), media.Sound(listOf(1.0), listOf(listOf(1.0, 2.0)), null), media.Sound(listOf(1.0), listOf(), "loud"), listOf("odd"), 5)) {
            media._sounds.clear()
            patch(own, "sound", returnValue = odd) {
                assertEqual(Triple(media.outline(song, 10.0, 1000), media.levels(song).toList(), media.loudness(song)), Triple(listOf<Any?>(), listOf<Any?>(), null))
            }
        }
    }

    @Test fun test_one_that_failed_is_asked_again() {
        patch(own, "sound", sideEffect = OSError("busy")) {
            assertIsNone(media.loudness(song))
        }
        assertEqual(media.loudness(song), -15.5)
    }

    @Test fun test_what_is_known_waits_for_nobody() {
        media.loudness(song)
        media._one.hold {  // another track is being read
            assertEqual(media.loudness(song), -15.5)
        }
    }

    @Test fun test_numbers_that_are_none() {
        val nan = float("nan")
        patch(own, "sound", returnValue = media.Sound(listOf(nan, math.inf, -3.0), listOf(listOf(nan, math.inf, -math.inf, -1.0)), nan)) {
            assertEqual(media.outline(song, 10.0, 1000), listOf(-math.inf, -math.inf, -3.0))
            assertEqual(media.levels(song).toList(), listOf(listOf(-math.inf, -math.inf, -math.inf, -1.0)))
            assertIsNone(media.loudness(song))
            assertIsNotNone(waveform.compute(song, 10.0))
        }
    }

    @Test fun test_a_length_that_is_a_guess() {
        val piece = b("\u00ff\u00fb\u0090\u0000") + ByteArray(413)
        val song = dir / "a.mp3"
        song.writeBytes(List(100) { piece }.fold(ByteArray(0)) { all, x -> all + x })
        assertEqual(media.about(song)["format"]["duration"], 9.5)
        patch(own, "seconds", sideEffect = ValueError()) {
            assertAlmostEqual(float(media.about(song)["format"]["duration"]), 2.6, delta = 0.1)
        }
        for (odd in listOf(float("nan"), math.inf, -1.0, 0, "3", null)) {
            patch(own, "seconds", returnValue = odd) {
                assertAlmostEqual(float(media.about(song)["format"]["duration"]), 2.6, delta = 0.1)
            }
        }
        media.about(this.song)
        assertEqual(own.asked, listOf("seconds"), "not where the file says it")
    }

    @Test fun test_pictures() {
        assertEqual(media.jpeg(song, 300), b("\u00ff\u00d8small"))
        val cover = dir / "cover.PNG"
        cover.writeBytes(b("\u0089PNG"))
        media.jpeg(cover, 90)
        val upload = dir / "tmpabc"
        upload.writeBytes(b("\u0089PNGup"))
        media.jpeg(upload, 90, "png_pipe", 1234)
        assertEqual(
            own.asked,
            listOf(
                listOf("picture", b("\u0089PNGwhat a file holds"), 300, media.MOST_PIXELS),
                listOf("picture", b("\u0089PNG"), 90, media.MOST_PIXELS),
                listOf("picture", b("\u0089PNGup"), 90, 1234),
            ),
        )
        assertEqual(media.pixels(cover, 8), ByteArray(192))
        patch(media, "LARGEST", 3) {
            assertIsNone(media.jpeg(cover, 90))
        }
        assertIsNone(media.jpeg(dir / "gone.png", 90))
        assertEqual(media.pixels(dir / "gone.png", 8), b(""))
    }

    @Test fun test_whatever_it_raises_or_says_there_is_nothing() {
        for (wrong in listOf(dictOf("side_effect" to ValueError("https://pod.example")), dictOf("return_value" to null))) {
            for (name in listOf("sound", "picture", "pixels")) {
                media._sounds.clear()
                mockPatcher(own, camel(name), wrong.getOrDefault("return_value", NOT_GIVEN), wrong["side_effect"], null).using {
                    val said = listOf(
                        media.jpeg(song, 9),
                        media.pixels(song, 9),
                        media.outline(song, 10.0, 1000),
                        media.levels(song).toList(),
                        media.loudness(song),
                    )
                    val nothing = mapOf("picture" to setOf(0), "pixels" to setOf(1), "sound" to setOf(2, 3, 4))[name]
                    assertEqual(said.withIndex().filter { (i, x) -> !truthy(x) }.map { (i, x) -> i }.toSet(), nothing)
                }
            }
        }
        patch(own, "picture", returnValue = b("no JPEG")) { patch(own, "pixels", returnValue = b("few")) {
            assertEqual(Pair(media.jpeg(song, 9), media.pixels(song, 9)), Pair(null, b("")))
        } }
    }

    @Test fun test_a_file_that_is_no_music_or_not_there() {
        val notes = dir / "notes.flac"
        notes.writeBytes(b("not music at all"))
        assertIsNone(media.about(notes))
        assertEqual(Triple(media.outline(notes, 10.0, 1000), media.loudness(notes), media.jpeg(notes, 9)), Triple(listOf<Any?>(), null, null))
        assertEqual(media.outline(dir / "gone.flac", 10.0, 1000), listOf<Any?>())
        assertEqual(own.asked, listOf<Any?>(), "the decoder is not asked about it")
    }

    @Test fun test_a_sound_of_no_kind_is_not_named() {
        val said = dictOf("format" to dictOf("duration" to 3, "tags" to dictOf()), "streams" to mutableListOf(dictOf("codec_type" to "audio", "codec_name" to "")))
        patch(tagread, "read", returnValue = Pair(said, b(""))) {
            assertIsNone(media.about(song))
        }
        assertEqual(media.unplayed(song), "")
    }

    @Test fun test_an_outline_of_no_parts_is_none() {
        patch(own, "sound", returnValue = media.Sound(listOf(), listOf(), -9.0)) {
            assertIsNone(media.loudness(song))
        }
        assertEqual(media._sounds, dictOf())
    }

    @Test fun test_who_waited_for_the_turn_takes_what_the_other_one_read() {
        val meanwhile = media._Kept(media.Sound(listOf(-9.0), listOf(), null), 1.0)
        patch(media, "_known", sideEffect = listOf(null, meanwhile)) {
            assertIs(media._sound(song), meanwhile)
        }
        assertEqual(own.asked, listOf<Any?>())
    }

    @Test fun test_a_kind_it_does_not_play() {
        for ((codec, wanted) in listOf(Pair("aac", true), Pair("alac", false), Pair("mp3", true), Pair("drms", false), Pair("pcm_s16le", true))) {
            val said = dictOf("format" to dictOf("duration" to 3, "tags" to dictOf()), "streams" to mutableListOf(dictOf("codec_type" to "audio", "codec_name" to codec)))
            patch(tagread, "read", returnValue = Pair(said, b(""))) {
                assertEqual(media.about(song) != null, wanted, codec)
                assertEqual(media.unplayed(song), if (wanted) "" else codec.upper())
            }
        }
    }
}


/** `with patcher:` for one that was made before. */
fun <T> Patcher<T>.using(block: () -> Unit) {
    start()
    try {
        block()
    } finally {
        stop()
    }
}
