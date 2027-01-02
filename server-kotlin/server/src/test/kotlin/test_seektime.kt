/** Seeking by time: the byte where a time starts, in FLAC (a long silence in the middle, like a hidden track), MP3, WAV, AIFF. */
package test_seektime

import base.*
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import server.*
import server.handler.Handler
import testing.*

var FFMPEG = shutil.which("ffmpeg")


fun _make(path: Path, filters: String, vararg args: String) {
    subprocess.run((listOf(FFMPEG, "-v", "error", "-y", "-f", "lavfi", "-i", filters) + args + listOf(str(path))), check = true)
}


// 5 s of noise, 40 s of silence, 5 s of noise: the silence takes almost no bytes, so a guess from the file size is wrong
val HIDDEN_TRACK = "anoisesrc=d=5:a=0.5[a];anullsrc=r=44100:cl=mono,atrim=0:40[b];anoisesrc=d=5:a=0.5[c];[a][b][c]concat=n=3:v=0:a=1"


class SeekTimeTest : TestCase() {
    companion object {
        lateinit var tmp: tempfile.TemporaryDirectory
        lateinit var flac: Path
        lateinit var flacNoTable: Path
        lateinit var mp3Cbr: Path
        lateinit var mp3Vbr: Path
        lateinit var wav: Path
        lateinit var aiff: Path
        @BeforeClass @JvmStatic fun setUpClass() {
            org.junit.Assume.assumeTrue("ffmpeg needed to make test files", FFMPEG != null)
            tmp = tempfile.TemporaryDirectory()
            val d = Path(tmp.name)
            flac = d / "hidden.flac"
            subprocess.run(listOf(FFMPEG, "-v", "error", "-y", "-filter_complex", HIDDEN_TRACK, "-ar", "44100", str(flac)), check = true)
            flacNoTable = d / "no-table.flac"
            subprocess.run(listOf(FFMPEG, "-v", "error", "-y", "-i", str(flac), "-c", "copy", "-write_seektable", "0", str(flacNoTable)), check = false)
            mp3Cbr = d / "cbr.mp3"; mp3Vbr = d / "vbr.mp3"
            _make(mp3Cbr, "sine=frequency=440:duration=20", "-b:a", "128k")
            _make(mp3Vbr, "anoisesrc=d=20:a=0.3", "-q:a", "2")
            wav = d / "a.wav"; aiff = d / "a.aiff"
            _make(wav, "sine=frequency=440:duration=10", "-ac", "2")
            _make(aiff, "sine=frequency=440:duration=10", "-ac", "2", "-c:a", "pcm_s24be")
        }

        @AfterClass @JvmStatic fun tearDownClass() {
            tmp.cleanup()
        }
    }

    @Test fun test_flac_lands_on_the_frame_of_that_time() {
        val size = flac.stat().stSize
        for (t in listOf(0.0, 3.0, 20.0, 46.0, 49.5)) {
            val (offset, at) = seektime.byteAt(flac, t)
            assertLessEqual(at, t + 0.001)
            assertGreater(at, t - 0.2, "${s(t)}s: the frame that holds it")
            with_(flac.open("rb")) { fh ->
                fh.seek(offset)
                assertEqual(fh.read(2).cut(0, 1), b("\u00ff"), "a frame header")
            }
        }
        // a guess from the file size would land in the last noise for 25 s (the middle of the silence): far too late
        val (mid, _) = seektime.byteAt(flac, 25.0)
        assertLess(mid, size * 0.6)
    }

    @Test fun test_flac_without_a_seek_table() {
        if (!flacNoTable.exists()) {
            skipTest("this ffmpeg cannot write a FLAC without a seek table")
        }
        val (offset, at) = seektime.byteAt(flacNoTable, 46.0)
        assertAlmostEqual(at, 46.0, delta = 0.2)
    }

    @Test fun test_mp3() {
        var offset: Long
        for ((f, dur) in listOf(Pair(mp3Cbr, 20.0), Pair(mp3Vbr, 20.0))) {
            val size = f.stat().stSize
            var last = 0L
            for (t in listOf(2, 10, 18)) {
                val (offset_, _) = seektime.byteAt(f, t.toDouble(), dur); offset = offset_
                assertGreater(offset, last, f.name)
                assertLess(offset, size)
                var head = ByteArray(0)
                with_(f.open("rb")) { fh ->
                    fh.seek(offset)
                    head = fh.read(2)
                }
                assertEqual(Pair(head.at(0), head.at(1) and 0xE0), Pair(0xFF, 0xE0), "${s(f.name)} ${t}s: a frame sync")
                last = offset
            }
        }
        val (offset_, _) = seektime.byteAt(mp3Cbr, 10.0, 20.0); offset = offset_
        assertAlmostEqual(truediv(offset, mp3Cbr.stat().stSize), 0.5, delta = 0.05, msg = "constant bitrate: half way")
    }

    @Test fun test_wav_and_aiff_are_exact() {
        for ((f, frameBytes) in listOf(Pair(wav, 4), Pair(aiff, 6))) {  // stereo 16 bit, stereo 24 bit
            val (data, at0) = seektime.byteAt(f, 0.0)
            val (offset, at) = seektime.byteAt(f, 2.5)
            assertEqual(Pair(at0, at), Pair(0.0, 2.5), f.name)
            assertEqual(offset - data, int(2.5 * 44100) * frameBytes, f.name)
        }
    }

    /** The Evo picks a seek's byte itself and gets lost in a long silence: the next request is answered from the
     * frame of the time wax-player asked for. */
    @Test fun test_a_lost_byte_request_after_a_seek_is_corrected() {
        val (lost, _) = seektime.byteAt(flac, 46.0)  // where the renderer's pick lands: the last noise
        seektime.hint(7, 25.0)  // wax-player asked for 25 s, in the silence
        val start = Handler()._correctedStart(flac, 7, lost, 50.0)
        val (exact, at) = seektime.byteAt(flac, 25.0)
        assertEqual(start, exact)
        assertAlmostEqual(at, 25.0, delta = 0.2)
        assertEqual(Handler()._correctedStart(flac, 7, lost, 50.0), lost, "once: later requests are the renderer's")
        val (near, _) = seektime.byteAt(flac, 46.5)
        seektime.hint(7, 47.0)
        assertEqual(Handler()._correctedStart(flac, 7, near, 50.0), near, "close enough: left as it is")
        seektime.hint(7, 25.0)
        assertEqual(Handler()._correctedStart(flac, 8, lost, 50.0), lost, "another track: not touched")
        seektime._hints.clear()
    }

    @Test fun test_other_files() {
        assertRaises<seektime.SeekError> {
            seektime.byteAt(Path(__test__).parent / "test_seektime.py", 1.0)  // a file that is there and is no music
        }
    }
}


/** No audio files needed: the seek's hint between the player and the media server, FLAC frame headers. */
class HintAndFrameTest : TestCase() {
    override fun tearDown() {
        seektime._hints.clear()
    }

    @Test fun test_a_hint_is_taken_once_expires_and_can_be_dropped() {
        seektime.hint(5, 30.0)
        assertEqual(seektime.takeHint(5), 30.0)
        assertIsNone(seektime.takeHint(5), "once")
        seektime.hint(5, 30.0)
        patch(time, "time", returnValue = time.time() + seektime.HINT_SECONDS + 1) {
            assertIsNone(seektime.takeHint(5), "too old: the request is not the seek's")
        }
        seektime.hint(5, 30.0)
        seektime.dropHint(5)
        assertIsNone(seektime.takeHint(5), "dropped: the seek was refused")
    }

    companion object {
        /** A FLAC frame header: 4096 samples, 44.1 kHz, stereo, 16 bit, frame `number` (< 128), or sample `number` with
         * the variable block size bit. */
        fun _frameHeader(number: Int, variable: Boolean = false): ByteArray {
            val head = bytes(listOf(0xFF, if (variable) 0xF9 else 0xF8, 0xC9, 0x18, number))
            return head + bytes(listOf(seektime._crc8(head)))
        }
    }

    /** A FLAC of 100 frames, with `inside` in the audio bytes of the frames in `where`, and where each frame starts.
     * Frames are numbered from 0, or, with a variable block size, by their first sample (blocks of one sample, so the
     * numbers stay under 128). */
    fun _flacWith(inside: ByteArray, where: IntRange, variable: Boolean = false): Pair<ByteArray, List<Int>> {
        val frames = 100
        val count = if (variable) 1 else 4096
        var info = struct.pack(">HH", if (variable) 16 else count, 4096) + ByteArray(6)
        info += ((44100L shl 44) or (1L shl 41) or (15L shl 36) or (frames * count).toLong()).toBytes(8, "big") + ByteArray(16)
        var data = b("fLaC") + bytes(listOf(0x80, 0, 0, len(info))) + info; val starts = mutableListOf<Int>()
        for (n in 0 until frames) {
            starts.add(len(data))
            if (variable) {
                val head = bytes(listOf(0xFF, 0xF9, 0x69, 0x18, n, 0))  // the block size, less one, in a byte of its own
                data += head + bytes(listOf(seektime._crc8(head)))
            } else {
                data += _frameHeader(n)
            }
            data += ByteArray(4000) + (if (n in where) inside else b("")) + ByteArray(4000)
        }
        return Pair(data, starts)
    }

    fun _assertEverySeekLands(data: ByteArray, starts: List<Int>, count: Int = 4096) {
        for ((n, start) in starts.withIndex()) {
            val found = seektime._flacByteAt(io.BytesIO(data), long(len(data)), (n + 0.5) * count / 44100)
            assertEqual(found, Pair(start.toLong(), truediv(n * count, 44100)), "frame $n")
        }
    }

    /** Noise can spell a frame header, its CRC-8 too. One with the variable block size bit names a sample: 4 here, so
     * it looked like a frame before any time asked for, and a seek to 3 s played from there, as if it were 0 s. */
    @Test fun test_audio_bytes_that_look_like_a_frame_of_the_other_kind() {
        _flacWith(_frameHeader(4, variable = true), 0 until 100).let { (d, s) -> _assertEverySeekLands(d, s) }
    }

    @Test fun test_audio_bytes_that_look_like_a_frame_of_the_same_kind() {
        for ((number, where) in listOf(Pair(0, 40 until 100), Pair(4, 40 until 100), Pair(50, 60 until 100), Pair(98, 0 until 60), Pair(99, 0 until 60))) {
            subTest("number" to number) {
                _flacWith(_frameHeader(number), where).let { (d, s) -> _assertEverySeekLands(d, s) }
            }
        }
    }

    @Test fun test_a_variable_block_size_stream() {
        for (inside in listOf(b(""), _frameHeader(0), _frameHeader(4, variable = true))) {
            subTest("inside" to inside) {
                _flacWith(inside, 0 until 100, variable = true).let { (d, s) -> _assertEverySeekLands(d, s, count = 1) }
            }
        }
    }

    @Test fun test_the_block_size_in_a_header() {
        for ((code, more, samples) in listOf(Triple(1, b(""), 192), Triple(2, b(""), 576), Triple(5, b(""), 4608), Triple(6, b("\u000f"), 16), Triple(7, b("\u000f\u00ff"), 4096), Triple(8, b(""), 256), Triple(15, b(""), 32768))) {
            val head = bytes(listOf(0xFF, 0xF9, code shl 4 or 9, 0x18, 0xC2, 0x80)) + more  // sample 128, in two bytes
            val buf = head + bytes(listOf(seektime._crc8(head))) + ByteArray(8)
            assertEqual(seektime._flacFrameAt(buf, 0, 4096), 128, "code $code")
            assertEqual(seektime._flacBlockSamples(buf, 0), samples, "code $code")
        }
    }

    @Test fun test_fixed_blocksize_frames_count_in_whole_blocks() {
        assertEqual(seektime._flacFrameAt(_frameHeader(100) + ByteArray(8), 0, 4096), 409600)
    }

    @Test fun test_a_header_past_the_last_sample_is_a_false_sync() {
        val buf = ByteArray(10) + _frameHeader(100) + ByteArray(100) + _frameHeader(101) + ByteArray(100)
        assertEqual(seektime._flacFirstFrameAfter(io.BytesIO(buf), 0, long(len(buf)), 4096), Pair(10, 409600))
        assertIsNone(seektime._flacFirstFrameAfter(io.BytesIO(buf), 0, long(len(buf)), 4096, total = 1000L))
    }

    @Test fun test_a_header_cut_before_its_check_byte_is_none() {
        val head = bytes(listOf(0xFF, 0xF8, 0x79, 0x18, 1, 0x0F))  // a block size of two bytes, of which one is there
        assertIsNone(seektime._flacFrameAt(head, 0, 4096))
    }

    fun _info(rate: Int, maxbs: Int): ByteArray {
        val info = struct.pack(">HH", 16, maxbs) + ByteArray(6) + ((rate.toLong() shl 44) or (1L shl 41) or (15L shl 36)).toBytes(8, "big") + ByteArray(16)
        return b("fLaC") + bytes(listOf(0x80, 0, 0, len(info))) + info
    }

    @Test fun test_a_flac_without_a_rate_or_without_a_block_size_is_not_sought() {
        for ((rate, maxbs) in listOf(Pair(0, 4096), Pair(44100, 0))) {
            assertRaisesRegex<seektime.SeekError>("without a sample rate") {
                seektime._flacByteAt(io.BytesIO(_info(rate, maxbs)), 100, 1.0)
            }
        }
        with_(tempfile.TemporaryDirectory()) { d ->
            val f = Path(d) / "a.flac"
            for ((rate, maxbs, found) in listOf(Triple(0, 4096, Pair(0L, 0L)), Triple(44100, 0, null))) {
                f.writeBytes(_info(rate, maxbs))
                patch(seektime, "_flacFirstFrameAfter", returnValue = found) {
                    assertIsNone(seektime.timeOfByte(f, 0), Pair(rate, maxbs))
                }
            }
        }
    }

    @Test fun test_the_walk_forward_stops_at_a_frame_that_does_not_go_forward() {
        val data = _info(10, 4096) + ByteArray(100)
        val first = long(len(data) - 100)
        for ((nxt, want) in listOf(
            Pair(listOf(Pair(first + 5, 10L), null), Pair(first + 5, 1.0)), Pair(listOf(Pair(first + 5, 0L)), Pair(first, 0.0)), Pair(listOf(Pair(first + 5, 99L)), Pair(first, 0.0)))) {
            patch(seektime, "_flacFirstFrameAfter", sideEffect = nxt) {
                assertEqual(seektime._flacByteAt(io.BytesIO(data), first, 2.0), want, nxt)
            }
        }
    }

    @Test fun test_a_damaged_file_is_a_seek_error() {
        with_(tempfile.TemporaryDirectory()) { d ->
            val f = Path(d) / "cut.flac"
            f.writeBytes(b("fLaC") + bytes(listOf(0x80, 0, 0, 34)) + b("\u0010"))  // STREAMINFO cut after one byte
            assertRaises<seektime.SeekError> {
                seektime.byteAt(f, 10.0)
            }
            assertRaises<seektime.SeekError> {
                seektime.timeOfByte(f, 100)
            }
        }
    }
}


/** WAV, AIFF, MP3 and damaged files written byte for byte. */
class MadeByHandTest : TestCase() {
    // an MPEG-1 layer III frame of 128 kbit/s at 44.1 kHz: 417 bytes
    val FRAME = b("\u00ff\u00fb\u0090\u0000") + ByteArray(413)
    lateinit var dir: Path

    override fun setUp() {
        val tmp = tempfile.TemporaryDirectory()
        addCleanup { tmp.cleanup() }
        dir = Path(tmp.name)
    }

    fun file(name: String, data: ByteArray): Path {
        val f = dir / name
        f.writeBytes(data)
        return f
    }

    fun refused(name: String, data: ByteArray, words: String) {
        subTest("name" to name, "words" to words) { assertRaisesRegex<seektime.SeekError>(words) {
            seektime.byteAt(file(name, data), 1.0, 10.0)
        } }
    }

    fun chunk(cid: ByteArray, data: ByteArray, order: String = "<"): ByteArray {
        return cid + struct.pack(order + "I", len(data)) + data + ByteArray(len(data) % 2)
    }

    /** `data * n`. */
    private fun many(data: ByteArray, n: Int): ByteArray = ByteArray(len(data) * n) { i -> data[i % len(data)] }

    val RIFF = b("RIFF\u0000\u0000\u0000\u0000WAVE"); val FORM = b("FORM\u0000\u0000\u0000\u0000AIFF")

    @Test fun test_what_cannot_be_sought_says_why() {
        refused("a.flac", b("RIFF") + ByteArray(20), "not a FLAC file")
        refused("b.flac", b("fLaC") + bytes(listOf(1, 0, 0, 0)), "metadata cut short")
        refused("c.flac", b("fLaC") + bytes(listOf(0x81, 0, 0, 0)), "without a sample rate")
        refused("a.mp3", ByteArray(3000), "no MP3 frame")
        refused("a.wav", RIFF, "no data chunk")
        refused("b.wav", RIFF + chunk(b("data"), ByteArray(8)), "WAV without a format")
        refused("c.wav", RIFF + chunk(b("fmt "), ByteArray(4)), "cannot be read for seeking")
        refused("a.aiff", FORM, "no sound data chunk")
        refused("b.aif", FORM + chunk(b("SSND"), ByteArray(16), ">"), "AIFF without a format")
        refused("a.m4a", ByteArray(20), "no time seek for .m4a")
    }

    @Test fun test_a_short_mp3_ends_where_the_file_does() {
        val f = file("a.mp3", b("\u00ff\u00fb\u0010\u0000") + ByteArray(100) + b("\u00ff\u00fb\u0010\u0000"))
        patch(seektime, "_mp3Frame", sideEffect = { buf: ByteArray, i: Int -> if (i in listOf(0, 104)) Triple(104, 44100, 1152) else null }) {
            assertEqual(seektime.byteAt(f, 0.0, 10.0).first, 0)
        }
    }

    @Test fun test_a_table_of_contents_that_is_cut_off_is_none() {
        assertIsNone(seektime._xingToc(b("Xing") + 4L.toBytes(4, "big") + ByteArray(99), 0))
    }

    @Test fun test_a_format_with_half_of_it_missing() {
        for ((name, channels, align) in listOf(Triple("rate", 0, 2), Triple("align", 10, 0))) {
            val fmt = struct.pack("<HHIIHH", 1, 1, channels, 0, align, 16)
            refused("$name.wav", RIFF + chunk(b("fmt "), fmt) + chunk(b("data"), ByteArray(8)), "WAV without a format")
        }
        val rate = bytes(listOf(0x40, 0x02, 0xA0)) + ByteArray(7)
        val head = FORM + chunk(b("COMM"), struct.pack(">hIh", 0, 50, 16) + rate, ">")
        refused("c.aiff", head + chunk(b("SSND"), ByteArray(16), ">"), "AIFF without a format")
        assertGreaterEqual(seektime._ieeeExtended(ByteArray(2) + bytes(listOf(0x80, 0, 0, 0, 0, 0, 0, 0))), 0.0)
    }

    @Test fun test_wav_past_other_chunks_and_never_past_the_end() {
        val fmt = struct.pack("<HHIIHH", 1, 1, 10, 20, 2, 16)
        val head = RIFF + chunk(b("LIST"), b("odd")) + chunk(b("fmt "), fmt)
        val f = file("a.wav", head + chunk(b("data"), ByteArray(100)))
        val data = len(head) + 8
        assertEqual(seektime.byteAt(f, 2.0), Pair(data + 40, 2.0))
        assertEqual(seektime.byteAt(f, 100.0), Pair(data + 98, 4.9), "the last sample")
    }

    @Test fun test_aiff_with_an_offset_and_a_chunk_before() {
        val rate = bytes(listOf(0x40, 0x02, 0xA0)) + ByteArray(7)  // 10 Hz as an 80-bit number
        val head = FORM + chunk(b("NAME"), b("odd"), ">") + chunk(b("COMM"), struct.pack(">hIh", 1, 50, 16) + rate, ">")
        val f = file("a.aiff", head + chunk(b("SSND"), struct.pack(">II", 4, 0) + ByteArray(104), ">"))
        val data = len(head) + 16
        assertEqual(seektime.byteAt(f, 2.0), Pair(data + 4 + 40, 2.0))
        assertEqual(seektime.byteAt(f, 100.0), Pair(data + 4 + 98, 4.9))
        assertEqual(seektime._ieeeExtended(ByteArray(10)), 0.0)
    }

    @Test fun test_mp3_past_its_tags_by_proportion() {
        val tag = b("ID3\u0003\u0000\u0000\u0000\u0000\u0001\u0000") + ByteArray(128)
        val f = file("a.mp3", tag + many(FRAME, 100) + b("TAG") + ByteArray(125))
        for ((seconds, duration, frame) in listOf(Triple(0.0, 10.0, 0), Triple(5.0, 10.0, 50), Triple(99.0, 10.0, 99), Triple(-3.0, 10.0, 0), Triple(5.0, 0.0, 0))) {
            subTest("seconds" to seconds, "duration" to duration) {
                val (offset, at) = seektime.byteAt(f, seconds, duration)
                assertEqual(at, seconds)
                assertEqual((offset - len(tag)).mod(417), 0, "the start of a frame")
                assertLessEqual(kotlin.math.abs((offset - len(tag)).floorDiv(417) - frame), 1)
            }
        }
    }

    @Test fun test_mp3_with_a_table_of_contents() {
        // the table says that half the time is already three quarters of the way
        val toc = bytes((0 until 100).map { i -> if (i < 50) (i * 192).floorDiv(50) else 192 + ((i - 50) * 63).floorDiv(50) })
        for ((flags, before) in listOf(Pair(4, b("")), Pair(7, ByteArray(8)))) {
            val head = b("Xing") + flags.toLong().toBytes(4, "big") + before + toc
            val f = file("$flags.mp3", FRAME.cut(0, 36) + head + FRAME.cut(36 + len(head)) + many(FRAME, 99))
            val (half, _) = seektime.byteAt(f, 5.0, 10.0)
            assertAlmostEqual(truediv(half, f.stat().stSize), 0.75, delta = 0.02, msg = str(flags))
            assertGreaterEqual(seektime.byteAt(f, 10.0, 10.0).first, half)
        }
        val none = file("none.mp3", FRAME.cut(0, 36) + b("Info") + ByteArray(8) + FRAME.cut(48) + many(FRAME, 99))
        assertAlmostEqual(truediv(seektime.byteAt(none, 5.0, 10.0).first, none.stat().stSize), 0.5, delta = 0.02, msg = "a header without a table")
    }

    @Test fun test_no_frame_where_the_guess_lands() {
        val f = file("a.mp3", many(FRAME, 2) + ByteArray(100_000))
        assertEqual(seektime.byteAt(f, 5.0, 10.0), Pair(f.stat().stSize.floorDiv(2), 5))
    }

    @Test fun test_a_flac_that_does_not_say_its_length() {
        val (data, starts) = HintAndFrameTest()._flacWith(b(""), 0 until 0)
        val unknown = data.cut(0, 21) + bytes(listOf(data.at(21) and 0xF0)) + ByteArray(4) + data.cut(26)
        assertEqual(seektime._flacInfo(io.BytesIO(unknown)).total, 0)
        val f = file("a.flac", unknown)
        assertEqual(seektime.byteAt(f, truediv(10 * 4096, 44100) + 0.01), Pair(starts[10], truediv(10 * 4096, 44100)))
        assertIn(seektime.byteAt(f, 999.0).first, starts.cut(-2), "near the end: nothing says where the last frame ends")
    }

    @Test fun test_headers_that_are_none() {
        for (bad in listOf(
            b("\u00ff\u00fb"),
            b("\u0000\u00fb\u0090\u0000"),
            b("\u00ff\u001b\u0090\u0000"),
            b("\u00ff\u00eb\u0090\u0000"),
            b("\u00ff\u00fb\u00f0\u0000"),
            b("\u00ff\u00fb\u0000\u0000"),
            b("\u00ff\u00fb\u009c\u0000"),
            b("\u00ff\u00fd\u0090\u0000"),
        )) {
            assertIsNone(seektime._mp3Frame(bad, 0), bad)
        }
        assertEqual(seektime._mp3Frame(b("\u00ff\u00f3\u0090\u0000"), 0), Triple(261, 22050, 576), "MPEG-2")
        val good = HintAndFrameTest._frameHeader(3) + ByteArray(8)
        assertEqual(seektime._flacFrameAt(good, 0, 16), 48)
        for ((at, value) in listOf(Pair(0, 0), Pair(1, 0xF0), Pair(2, 0x09), Pair(2, 0xCF), Pair(3, 0xB8), Pair(3, 0x19), Pair(4, 0x80), Pair(4, 0xFF), Pair(5, good.at(5) xor 1))) {
            val bad = good.copyOf()
            bad[at] = value.toByte()
            assertIsNone(seektime._flacFrameAt(bad, 0, 16), Pair(at, value))
        }
        assertIsNone(seektime._flacFrameAt(good.cut(0, 5), 0, 16))
        assertIsNone(seektime._utf8Number(b("\u00c2\u0000"), 0), "not a following byte")
        assertIsNone(seektime._utf8Number(b("\u00c2"), 0), "cut short")
    }

    @Test fun test_the_time_of_a_byte_is_flacs_alone() {
        val (data, starts) = HintAndFrameTest()._flacWith(b(""), 0 until 0)
        val f = file("a.flac", data)
        assertAlmostEqual(seektime.timeOfByte(f, long(starts[3] + 1))!!, truediv(4 * 4096, 44100))
        assertEqual(seektime.timeOfByte(f, 0), 0.0, "before the audio: its first frame")
        assertIsNone(seektime.timeOfByte(f, long(len(data))))
        assertIsNone(seektime.timeOfByte(file("a.mp3", FRAME), 10))
        assertIsNone(seektime.timeOfByte(file("b.flac", b("fLaC") + bytes(listOf(0x81, 0, 0, 0))), 10))
        assertEqual(seektime._flacByteAt(io.BytesIO(data), long(len(data)), 999.0).first, starts.last(), "past the end: the last frame")
    }
}
