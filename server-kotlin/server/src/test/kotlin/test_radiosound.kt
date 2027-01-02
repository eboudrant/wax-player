/** Not in Python. What a radio station sends (server/radiosound.kt): frames made here, without a program and without a real station. */
package test_radiosound

import base.*
import org.junit.Test
import server.*
import testing.*

/** One frame of MP3: MPEG 1, 128 kbit/s, 44,100 Hz; nothing in it looks like another one. */
fun mp3(bits: Int = 9, rate: Int = 0): ByteArray {
    val size = 144 * radiosound.MP3_1[bits] * 1000 / listOf(44100, 48000, 32000)[rate]
    return bytes(listOf(0xFF, 0xFB, bits shl 4 or (rate shl 2), 0)) + ByteArray(size - 4) { 0x55 }
}

/** One of AAC in ADTS, 48,000 Hz, so many bytes long. */
fun aac(size: Int = 512): ByteArray {
    return bytes(listOf(0xFF, 0xF1, 0x4C, 0x80 or (size shr 11), size shr 3 and 255, size and 7 shl 5 or 0x1F, 0xFC)) + ByteArray(size - 7) { 0x55 }
}

fun times(n: Int, frame: ByteArray): ByteArray = (0 until n).fold(b("")) { all, _ -> all + frame }

/** As it stands between the sound: its length in sixteens, then the words. */
fun said(words: ByteArray): ByteArray {
    val n = (len(words) + 15) / 16
    return bytes(listOf(n)) + words + ByteArray(n * 16 - len(words))
}


class SoundTest : TestCase() {
    @Test fun test_it_begins_in_the_middle_of_a_frame() {
        assertEqual(radiosound.of(mp3().cut(100) + times(4, mp3())), radiosound.Sound("audio/mpeg", 317, 128))
        assertEqual(radiosound.of(aac().cut(12) + times(20, aac())), radiosound.Sound("audio/aac", 500, 192))
        assertEqual(radiosound.of(times(3, mp3(11, 1)))!!.kbps, 192)
    }

    @Test fun test_what_is_no_sound() {
        for (data in listOf(
            b(""), b("<!doctype html><html>") + ByteArray(5000), times(2, mp3()), times(2, aac()), times(3, mp3()).cut(0, -1),  // too few whole ones
            mp3() + aac() + mp3() + aac(), times(2, mp3()) + mp3(9, 1), b("ID3") + ByteArray(2000), b("OggS") + ByteArray(2000), b("fLaC") + ByteArray(2000),
            ByteArray(70_000) { 0xFF.toByte() }, ByteArray(radiosound.LOOK) + times(5, mp3()),
        )) {
            assertIsNone(radiosound.of(data), repr(data.cut(0, 20)))
        }
    }

    @Test fun test_a_header_that_cannot_be() {
        for (head in listOf(listOf(0xFF, 0xFB, 0xF0), listOf(0xFF, 0xFB, 0x00), listOf(0xFF, 0xFB, 0x9C), listOf(0xFF, 0xEB, 0x90), listOf(0xFF, 0xFD, 0x90), listOf(0xFF, 0xF1, 0x7C), listOf(0xFF, 0xF1, 0x4C))) {
            assertIsNone(radiosound._frame(bytes(head) + ByteArray(20), 0), head)
        }
    }

    @Test fun test_any_bytes() {
        val some = random.Random(7)
        for (n in 0 until 200) {
            val data = ByteArray(some.randrange(3000)) { some.randrange(256).toByte() }
            radiosound.of(data)
            radiosound.title(data)
        }
    }
}


class TitlesTest : TestCase() {
    @Test fun test_the_same_however_it_is_cut() {
        val sound = ByteArray(3000) { i -> (i % 251).toByte() }
        val stream = sound.cut(0, 1000) + said(b("StreamTitle='One - Two';StreamUrl='https://radio.example/x';")) + sound.cut(1000, 2000) + bytes(listOf(0)) + sound.cut(2000) + said(b("StreamTitle='';"))
        for (step in listOf(1, 7, 1000, 1001, 5000)) {
            val titles = radiosound.Titles(1000); var got = b(""); val seen: MutableList<String> = mutableListOf()
            for (at in 0 until len(stream) step step) {
                got += titles.sound(stream.cut(at, at + step))
                if (seen.lastOrNull() != titles.title) {
                    seen.add(titles.title)
                }
            }
            assertTrue(got.contentEquals(sound), step)
            assertEqual(seen.filter { t -> t.isNotEmpty() }, if (step < 5000) listOf("One - Two") else listOf<String>(), step)
            assertEqual(titles.title, "", "the station took it back")
        }
    }

    @Test fun test_what_a_title_says() {
        for ((words, title) in listOf(
            Pair("StreamTitle='It's Late';", "It's Late"), Pair("StreamTitle='No end", "No end"), Pair("StreamTitle='No end'", "No end"), Pair("StreamUrl='x';", null), Pair("", null),
            Pair("StreamTitle='  a \t\n b\u202E\u2066c\uFEFF ';", "a b c"), Pair("StreamTitle='<b>é 🎵</b>';", "<b>é 🎵</b>"),
        )) {
            assertEqual(radiosound.title(words.encode()), title, words)
        }
        assertEqual(radiosound.title(b("StreamTitle='") + bytes(listOf(0xE9)) + b("';")), "é", "an old station's letters")
        assertEqual(len(radiosound.title(b("StreamTitle='") + "x".repeat(4000).encode() + b("';"))!!), radiosound.TITLE)
    }

    @Test fun test_how_far_apart() {
        for ((words, n) in listOf<Pair<String?, Int?>>(Pair(null, 0), Pair("", 0), Pair("0", 0), Pair(" 16000 ", 16000), Pair("255", null), Pair("1000001", null), Pair("-5", null), Pair("99999999999", null), Pair("x", null))) {
            assertEqual(radiosound.every(words), n, words)
        }
    }
}
